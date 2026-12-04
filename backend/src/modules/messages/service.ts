import { z } from 'zod';
import { LIMITS, RATE_LIMITS } from '../../config';
import type { Db } from '../../database/db';
import { consumeRateLimit } from '../../middleware/rate-limit';
import { isTrustedGifUrl } from '../../services/gif';
import { notify } from '../../services/notifications';
import { MEDIA_JSON } from '../../services/privacy';
import { iso, type RawMedia } from '../../services/presenter';
import type { Scope } from '../../services/scope';
import { ApiError, Errors } from '../../utils/errors';
import { cleanText, plainPreview } from '../../utils/text';

export const sendMessageSchema = z.object({
  client_message_id: z.string().min(8).max(64).regex(/^[A-Za-z0-9_-]+$/),
  message_type: z.enum(['text', 'image', 'video', 'file', 'gif']).default('text'),
  content: z.string().max(4000).default(''),
  attachment_ids: z.array(z.string().uuid()).max(10).default([]),
  reply_to_message_id: z.string().uuid().nullable().optional(),
  gif_url: z.string().url().max(1000).nullable().optional(),
  client_created_at: z.string().datetime({ offset: true }).nullable().optional(),
});
export type SendMessageInput = z.infer<typeof sendMessageSchema>;

export const MESSAGE_COLUMNS = `
  m.id, m.client_message_id, m.conversation_id, m.sender_id, m.sequence, m.message_type, m.content, m.gif_url,
  m.status, m.client_created_at, m.edited_at, m.deleted_at, m.created_at, m.updated_at, m.reply_to_message_id,
  COALESCE((SELECT json_agg(${MEDIA_JSON('md')} ORDER BY ma.position)
              FROM message_attachments ma JOIN media md ON md.id = ma.media_id WHERE ma.message_id = m.id), '[]'::json) AS attachments,
  CASE WHEN rm.id IS NULL THEN NULL ELSE json_build_object(
    'id', rm.id, 'sender_id', rm.sender_id, 'message_type', rm.message_type, 'status', rm.status,
    'content', CASE WHEN rm.status = 'active' THEN left(rm.content, 200) ELSE '' END) END AS reply_to`;
export const MESSAGE_FROM = `FROM messages m LEFT JOIN messages rm ON rm.id = m.reply_to_message_id`;

export async function presentMessage(s: Scope, r: any) {
  const deleted = r.status !== 'active';
  return {
    id: r.id,
    client_message_id: r.client_message_id,
    conversation_id: r.conversation_id,
    sender_id: r.sender_id,
    sequence: r.sequence,
    message_type: r.message_type,
    content: deleted ? '' : r.content,
    gif_url: deleted ? null : r.gif_url,
    attachments: deleted ? [] : await s.presenter.mediaList(r.attachments as RawMedia[]),
    reply_to: r.reply_to,
    is_deleted: deleted,
    client_created_at: iso(r.client_created_at),
    edited_at: iso(r.edited_at),
    deleted_at: iso(r.deleted_at),
    created_at: iso(r.created_at),
    updated_at: iso(r.updated_at),
  };
}

export async function loadMessage(db: Db, id: string) {
  return db.one<any>(`SELECT ${MESSAGE_COLUMNS} ${MESSAGE_FROM} WHERE m.id = $1`, [id]);
}

export interface Membership {
  conversation_id: string;
  peer_id: string | null;
  muted: boolean;
}

/** Validates that `userId` participates in the conversation and returns the other participant. */
export async function requireMembership(db: Db, conversationId: string, userId: string): Promise<Membership> {
  const rows = await db.query<{ user_id: string; muted: boolean }>(
    `SELECT user_id, muted FROM conversation_members WHERE conversation_id = $1`, [conversationId]);
  const mine = rows.find((r) => r.user_id === userId);
  if (!mine) throw Errors.notFound('This conversation is not available.');
  return { conversation_id: conversationId, peer_id: rows.find((r) => r.user_id !== userId)?.user_id ?? null, muted: mine.muted };
}

export function messagePreview(type: string, content: string): string {
  switch (type) {
    case 'image': return content ? `📷 ${plainPreview(content, 80)}` : '📷 Photo';
    case 'video': return content ? `🎬 ${plainPreview(content, 80)}` : '🎬 Video';
    case 'file': return content ? `📎 ${plainPreview(content, 80)}` : '📎 File';
    case 'gif': return 'GIF';
    default: return plainPreview(content, 100);
  }
}

/**
 * Message sending protocol (PRD §8.3). The sender is the authenticated user — never a client field.
 * Persist first, then publish real-time events, then (maybe) push. Idempotent per client_message_id.
 */
export async function sendMessage(s: Scope, senderId: string, conversationId: string, raw: SendMessageInput) {
  const input = sendMessageSchema.parse(raw);
  const content = cleanText(input.content);
  const attachmentIds = [...new Set(input.attachment_ids)];
  if (input.message_type === 'text' && !content && attachmentIds.length === 0) throw Errors.validation('Message cannot be empty.');
  if (input.message_type === 'gif' && !input.gif_url && attachmentIds.length === 0) throw Errors.validation('GIF is missing.');
  if (input.gif_url && !isTrustedGifUrl(input.gif_url)) throw Errors.validation('This GIF link is not supported.');
  if (['image', 'video', 'file'].includes(input.message_type) && attachmentIds.length === 0) throw Errors.validation('Attachment is missing.');

  const db = s.db;
  const membership = await requireMembership(db, conversationId, senderId);

  // Duplicate (retry) — return the stored message without side effects.
  const existing = await db.one<{ id: string }>(
    `SELECT id FROM messages WHERE conversation_id = $1 AND sender_id = $2 AND client_message_id = $3`,
    [conversationId, senderId, input.client_message_id],
  );
  if (existing) return { message: await presentMessage(s, await loadMessage(db, existing.id)), duplicate: true };

  const check = await db.one<any>(
    `SELECT su.status AS sender_status, pu.status AS peer_status, ps.message_permission,
            EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $1 AND b.blocked_id = $2) OR (b.blocker_id = $2 AND b.blocked_id = $1)) AS blocked,
            EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = $2 AND f.following_id = $1 AND f.status = 'accepted') AS peer_follows_sender,
            EXISTS (SELECT 1 FROM messages pm WHERE pm.conversation_id = $3 AND pm.sender_id = $2) AS peer_has_replied
       FROM users su LEFT JOIN users pu ON pu.id = $2 LEFT JOIN user_settings ps ON ps.user_id = $2
      WHERE su.id = $1`,
    [senderId, membership.peer_id, conversationId],
  );
  if (!check || check.sender_status !== 'active') throw Errors.disabled();
  if (!membership.peer_id || check.peer_status !== 'active') throw Errors.forbidden('This account is no longer available.');
  if (check.blocked) throw new ApiError(403, 'PERMISSION_DENIED', "You can't message this account.");
  if (!check.peer_has_replied) {
    if (check.message_permission === 'nobody') throw Errors.forbidden('This account is not accepting messages.');
    if (check.message_permission === 'followers' && !check.peer_follows_sender) {
      throw Errors.forbidden('This account only accepts messages from people they follow.');
    }
  }

  const policy = RATE_LIMITS.message;
  await consumeRateLimit(db, `message:u:${senderId}`, policy.limit, policy.windowSeconds);
  if (content) {
    const repeats = await db.one<{ n: number }>(
      `SELECT count(*)::int AS n FROM messages WHERE sender_id = $1 AND content = $2 AND created_at > now() - interval '1 minute'`,
      [senderId, content],
    );
    if ((repeats?.n ?? 0) >= LIMITS.repeatedMessageLimit) throw Errors.rateLimited(60);
  }

  if (attachmentIds.length) {
    const media = await db.query<{ id: string }>(
      `SELECT id FROM media WHERE id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid) AND owner_id = $2 AND status = 'ready'
         AND purpose IN ('chat_image', 'chat_video', 'chat_gif', 'chat_file')
         AND NOT EXISTS (SELECT 1 FROM message_attachments ma WHERE ma.media_id = media.id)`,
      [JSON.stringify(attachmentIds), senderId],
    );
    if (media.length !== attachmentIds.length) throw new ApiError(400, 'UPLOAD_FAILED', 'An attachment is not ready. Please upload it again.');
  }
  if (input.reply_to_message_id) {
    const r = await db.one(`SELECT 1 FROM messages WHERE id = $1 AND conversation_id = $2`, [input.reply_to_message_id, conversationId]);
    if (!r) throw Errors.validation('The message you replied to is not available.');
  }

  type TxResult = { id: string; duplicate: boolean };
  let result: TxResult;
  try {
    result = await db.tx<TxResult>(async (tx) => {
      const seq = await tx.one<{ seq: number }>(
        `UPDATE conversations SET last_message_sequence = last_message_sequence + 1, last_message_at = now()
          WHERE id = $1 RETURNING last_message_sequence AS seq`,
        [conversationId],
      );
      const inserted = await tx.one<{ id: string }>(
        `INSERT INTO messages (conversation_id, sender_id, client_message_id, sequence, message_type, content, gif_url, reply_to_message_id, client_created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
         ON CONFLICT (conversation_id, sender_id, client_message_id) DO NOTHING RETURNING id`,
        [conversationId, senderId, input.client_message_id, seq!.seq, input.message_type, content, input.gif_url ?? null,
          input.reply_to_message_id ?? null, input.client_created_at ?? null],
      );
      if (!inserted) throw new DuplicateSignal();
      for (let i = 0; i < attachmentIds.length; i++) {
        await tx.query(`INSERT INTO message_attachments (message_id, media_id, position) VALUES ($1, $2, $3)`, [inserted.id, attachmentIds[i], i]);
      }
      await tx.query(`UPDATE conversations SET last_message_id = $2 WHERE id = $1`, [conversationId, inserted.id]);
      await tx.query(
        `UPDATE conversation_members SET read_sequence = GREATEST(read_sequence, $3), delivered_sequence = GREATEST(delivered_sequence, $3)
          WHERE conversation_id = $1 AND user_id = $2`,
        [conversationId, senderId, seq!.seq],
      );
      await tx.query(`UPDATE conversation_members SET archived = false WHERE conversation_id = $1 AND archived`, [conversationId]);
      return { id: inserted.id, duplicate: false };
    });
  } catch (e) {
    if (!(e instanceof DuplicateSignal)) throw e;
    const again = await db.one<{ id: string }>(
      `SELECT id FROM messages WHERE conversation_id = $1 AND sender_id = $2 AND client_message_id = $3`,
      [conversationId, senderId, input.client_message_id],
    );
    if (!again) throw new ApiError(409, 'MESSAGE_FAILED', 'Please retry sending this message.', { retryable: true });
    result = { id: again.id, duplicate: true };
  }

  const message = await presentMessage(s, await loadMessage(db, result.id));
  if (result.duplicate) return { message, duplicate: true };

  const event = { type: 'message.new', conversation_id: conversationId, message };
  const [peer] = await Promise.all([s.realtime.publish(membership.peer_id, event), s.realtime.publish(senderId, event)]);

  const peerMembership = await db.one<{ muted: boolean }>(
    `SELECT muted FROM conversation_members WHERE conversation_id = $1 AND user_id = $2`, [conversationId, membership.peer_id]);
  // Suppress push when the recipient is looking at this conversation or has muted it (PRD §15.3).
  if (peer.viewingConversationId !== conversationId && !peerMembership?.muted) {
    const sender = await db.one<{ display_name: string }>(`SELECT display_name FROM profiles WHERE user_id = $1`, [senderId]);
    await notify(s, {
      recipientId: membership.peer_id, actorId: senderId, event: 'new_message', targetType: 'conversation', targetId: conversationId,
      collapseByTarget: true,
      data: { conversation_id: conversationId },
      push: {
        title: sender?.display_name ?? 'New message',
        body: messagePreview(input.message_type, content),
        privateBody: 'New message',
        collapseKey: `conv-${conversationId}`,
      },
    });
  }
  return { message, duplicate: false };
}

class DuplicateSignal extends Error {}

/** Advances monotonic receipt cursors (PRD §8.4) and informs the other participant. */
export async function advanceCursor(s: Scope, userId: string, conversationId: string, kind: 'read' | 'delivered', upTo: number) {
  const membership = await requireMembership(s.db, conversationId, userId);
  const row = await s.db.one<{ read_sequence: number; delivered_sequence: number; last: number }>(
    `UPDATE conversation_members cm
        SET delivered_sequence = GREATEST(cm.delivered_sequence, LEAST($3, c.last_message_sequence)),
            read_sequence = CASE WHEN $4 THEN GREATEST(cm.read_sequence, LEAST($3, c.last_message_sequence)) ELSE cm.read_sequence END
       FROM conversations c
      WHERE cm.conversation_id = $1 AND cm.user_id = $2 AND c.id = cm.conversation_id
      RETURNING cm.read_sequence, cm.delivered_sequence, c.last_message_sequence AS last`,
    [conversationId, userId, upTo, kind === 'read'],
  );
  if (!row) throw Errors.notFound();
  if (kind === 'read') {
    await s.db.query(
      `UPDATE notifications SET read_at = now() WHERE recipient_id = $1 AND event_type = 'new_message' AND target_id = $2 AND read_at IS NULL`,
      [userId, conversationId],
    );
  }
  if (membership.peer_id) {
    const settings = await s.db.one<{ read_receipts: boolean }>(`SELECT read_receipts FROM user_settings WHERE user_id = $1`, [userId]);
    s.background(
      s.realtime.publish(membership.peer_id, {
        type: 'receipt.updated',
        conversation_id: conversationId,
        user_id: userId,
        delivered_sequence: row.delivered_sequence,
        read_sequence: settings?.read_receipts === false ? null : row.read_sequence,
      }),
    );
  }
  s.background(s.realtime.publish(userId, { type: 'conversation.read', conversation_id: conversationId, read_sequence: row.read_sequence }));
  return { read_sequence: row.read_sequence, delivered_sequence: row.delivered_sequence };
}
