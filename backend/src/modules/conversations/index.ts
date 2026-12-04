import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { param, parseBody, parseQuery } from '../../middleware/validation';
import { LIMITS } from '../../config';
import { USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { decodeCursor, encodeCursor } from '../../services/signing';
import { ApiError, Errors } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText } from '../../utils/text';
import {
  advanceCursor, loadMessage, MESSAGE_COLUMNS, MESSAGE_FROM, messagePreview, presentMessage, requireMembership,
  sendMessage, sendMessageSchema,
} from '../messages/service';
import { deleteObjects } from '../users';

export const conversations = new Hono<AppEnv>();

const CONVERSATION_SELECT = `
  SELECT c.id, c.type, c.last_message_sequence, c.last_message_at, c.created_at,
         cm.muted, cm.archived, cm.pinned, cm.read_sequence, cm.delivered_sequence, cm.cleared_sequence,
         om.read_sequence AS peer_read_sequence, om.delivered_sequence AS peer_delivered_sequence,
         ${USER_JSON('ou', 'op')} AS peer,
         ost.read_receipts AS peer_read_receipts,
         EXISTS (SELECT 1 FROM blocks b WHERE b.blocker_id = $1 AND b.blocked_id = ou.id) AS blocked_by_me,
         EXISTS (SELECT 1 FROM blocks b WHERE b.blocker_id = ou.id AND b.blocked_id = $1) AS blocks_me,
         CASE WHEN lm.id IS NULL OR lm.sequence <= cm.cleared_sequence THEN NULL ELSE json_build_object(
           'id', lm.id, 'sender_id', lm.sender_id, 'message_type', lm.message_type, 'status', lm.status,
           'content', CASE WHEN lm.status = 'active' THEN left(lm.content, 300) ELSE '' END,
           'sequence', lm.sequence, 'created_at', lm.created_at) END AS last_message,
         (SELECT count(*)::int FROM messages um
           WHERE um.conversation_id = c.id AND um.sequence > GREATEST(cm.read_sequence, cm.cleared_sequence)
             AND um.sender_id <> $1 AND um.status = 'active') AS unread_count
    FROM conversation_members cm
    JOIN conversations c ON c.id = cm.conversation_id
    LEFT JOIN conversation_members om ON om.conversation_id = c.id AND om.user_id <> $1
    LEFT JOIN users ou ON ou.id = om.user_id
    LEFT JOIN profiles op ON op.user_id = ou.id
    LEFT JOIN user_settings ost ON ost.user_id = ou.id
    LEFT JOIN messages lm ON lm.id = c.last_message_id
   WHERE cm.user_id = $1`;

async function presentConversation(s: Scope, r: any, viewerId: string) {
  const last = r.last_message;
  return {
    id: r.id,
    type: r.type,
    peer: await s.presenter.user(r.peer),
    last_message: last
      ? {
          id: last.id,
          sender_id: last.sender_id,
          is_own: last.sender_id === viewerId,
          preview: last.status === 'active' ? messagePreview(last.message_type, last.content) : 'Message deleted',
          message_type: last.message_type,
          sequence: last.sequence,
          created_at: iso(last.created_at),
        }
      : null,
    last_message_sequence: r.last_message_sequence,
    last_activity_at: iso(r.last_message_at ?? r.created_at),
    unread_count: r.unread_count,
    muted: r.muted,
    archived: r.archived,
    pinned: r.pinned,
    read_sequence: r.read_sequence,
    cleared_sequence: r.cleared_sequence,
    peer_delivered_sequence: r.peer_delivered_sequence ?? 0,
    peer_read_sequence: r.peer_read_receipts === false ? null : r.peer_read_sequence ?? 0,
    blocked_by_me: r.blocked_by_me,
    blocks_me: r.blocks_me,
    can_send: !r.blocked_by_me && !r.blocks_me && r.peer?.status === 'active',
  };
}

conversations.get('/conversations', authenticate(), async (c) => {
  const user = me(c);
  const q = parseQuery(c, z.object({
    cursor: z.string().max(500).optional(),
    limit: z.coerce.number().int().min(1).max(50).optional(),
    archived: z.enum(['true', 'false']).optional(),
  }));
  const s = scope(c);
  const limit = q.limit ?? 30;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const archived = q.archived === 'true';
  // First page: pinned conversations first; then everything by most recent activity.
  const pinned = !cur && !archived
    ? await s.db.query<any>(`${CONVERSATION_SELECT} AND cm.pinned AND NOT cm.archived AND c.last_message_sequence > cm.cleared_sequence
         ORDER BY COALESCE(c.last_message_at, c.created_at) DESC LIMIT 20`, [user.id])
    : [];
  const rows = await s.db.query<any>(
    `${CONVERSATION_SELECT} AND NOT cm.pinned AND cm.archived = $2 AND c.last_message_sequence > cm.cleared_sequence
       AND ($3::timestamptz IS NULL OR (COALESCE(c.last_message_at, c.created_at), c.id) < ($3::timestamptz, $4::uuid))
     ORDER BY COALESCE(c.last_message_at, c.created_at) DESC, c.id DESC LIMIT $5`,
    [user.id, archived, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  const items = await Promise.all([...pinned, ...page].map((r) => presentConversation(s, r, user.id)));
  return ok(c, {
    items,
    next_cursor: rows.length > limit && last
      ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.last_message_at ?? last.created_at).toISOString(), last.id])
      : null,
  });
});

conversations.post('/conversations', authenticate(), async (c) => {
  const user = me(c);
  const body = await parseBody(c, z.object({ user_id: z.string().uuid() }));
  if (body.user_id === user.id) throw Errors.validation('You cannot message yourself.');
  const s = scope(c);
  const peer = await s.db.one<any>(
    `SELECT u.status,
            EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $1 AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = $1)) AS blocked
       FROM users u WHERE u.id = $2`, [user.id, body.user_id]);
  if (!peer || peer.status !== 'active') throw Errors.notFound('This account is not available.');
  const key = [user.id, body.user_id].sort().join(':');
  let conv = await s.db.one<{ id: string }>(`SELECT id FROM conversations WHERE direct_key = $1`, [key]);
  if (!conv) {
    if (peer.blocked) throw new ApiError(403, 'PERMISSION_DENIED', "You can't message this account.");
    await enforceRateLimit(c, 'newConversation');
    conv = await s.db.tx(async (db) => {
      const created = await db.one<{ id: string }>(
        `INSERT INTO conversations (type, direct_key) VALUES ('direct', $1) ON CONFLICT (direct_key) DO NOTHING RETURNING id`, [key]);
      if (!created) return (await db.one<{ id: string }>(`SELECT id FROM conversations WHERE direct_key = $1`, [key]))!;
      await db.query(`INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1, $2), ($1, $3)`, [created.id, user.id, body.user_id]);
      return created;
    });
  }
  const row = await s.db.one<any>(`${CONVERSATION_SELECT} AND c.id = $2`, [user.id, conv.id]);
  return ok(c, await presentConversation(s, row, user.id));
});

conversations.get('/conversations/:id', authenticate(), async (c) => {
  const user = me(c);
  const s = scope(c);
  const row = await s.db.one<any>(`${CONVERSATION_SELECT} AND c.id = $2`, [user.id, param(c, 'id')]);
  if (!row) throw Errors.notFound('This conversation is not available.');
  return ok(c, await presentConversation(s, row, user.id));
});

conversations.get('/conversations/:id/messages', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const q = parseQuery(c, z.object({
    before_sequence: z.coerce.number().int().min(1).optional(),
    after_sequence: z.coerce.number().int().min(0).optional(),
    changed_since: z.string().datetime({ offset: true }).optional(),
    limit: z.coerce.number().int().min(1).max(LIMITS.messagePageMax).optional(),
  }));
  const s = scope(c);
  await requireMembership(s.db, id, user.id);
  const member = await s.db.one<{ cleared_sequence: number }>(
    `SELECT cleared_sequence FROM conversation_members WHERE conversation_id = $1 AND user_id = $2`, [id, user.id]);
  const floor = member?.cleared_sequence ?? 0;
  const limit = q.limit ?? 50;
  let rows: any[];
  if (q.changed_since) {
    rows = await s.db.query(
      `SELECT ${MESSAGE_COLUMNS} ${MESSAGE_FROM} WHERE m.conversation_id = $1 AND m.sequence > $2::int AND m.updated_at > $3::timestamptz
        AND (m.edited_at IS NOT NULL OR m.deleted_at IS NOT NULL) ORDER BY m.updated_at ASC LIMIT $4`,
      [id, floor, q.changed_since, limit],
    );
  } else if (q.after_sequence !== undefined) {
    rows = await s.db.query(
      `SELECT ${MESSAGE_COLUMNS} ${MESSAGE_FROM} WHERE m.conversation_id = $1 AND m.sequence > GREATEST($2::int, $3::int) ORDER BY m.sequence ASC LIMIT $4`,
      [id, floor, q.after_sequence, limit + 1],
    );
  } else {
    rows = await s.db.query(
      `SELECT ${MESSAGE_COLUMNS} ${MESSAGE_FROM} WHERE m.conversation_id = $1 AND m.sequence > $2
          AND ($3::int IS NULL OR m.sequence < $3::int) ORDER BY m.sequence DESC LIMIT $4`,
      [id, floor, q.before_sequence ?? null, limit + 1],
    );
    rows.reverse();
  }
  const hasMore = rows.length > limit;
  if (hasMore) {
    if (q.after_sequence !== undefined) rows = rows.slice(0, limit);
    else rows = rows.slice(rows.length - limit);
  }
  const conv = await s.db.one<any>(`${CONVERSATION_SELECT} AND c.id = $2`, [user.id, id]);
  return ok(c, {
    items: await Promise.all(rows.map((r) => presentMessage(s, r))),
    has_more: hasMore,
    last_message_sequence: conv?.last_message_sequence ?? 0,
    peer_read_sequence: conv?.peer_read_receipts === false ? null : conv?.peer_read_sequence ?? 0,
    peer_delivered_sequence: conv?.peer_delivered_sequence ?? 0,
    server_time: new Date().toISOString(),
  });
});

conversations.post('/conversations/:id/messages', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, sendMessageSchema);
  const result = await sendMessage(scope(c), user.id, id, body);
  return ok(c, { ...result.message, duplicate: result.duplicate }, result.duplicate ? 200 : 201);
});

async function loadOwnMessage(s: Scope, userId: string, id: string) {
  const msg = await s.db.one<{ id: string; sender_id: string; conversation_id: string; status: string; content: string; message_type: string; created_at: Date }>(
    `SELECT id, sender_id, conversation_id, status, content, message_type, created_at FROM messages WHERE id = $1`, [id]);
  if (!msg) throw Errors.notFound('This message is not available.');
  const membership = await requireMembership(s.db, msg.conversation_id, userId);
  return { msg, membership };
}

conversations.patch('/messages/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ content: z.string().min(1).max(4000) }));
  const s = scope(c);
  const { msg, membership } = await loadOwnMessage(s, user.id, id);
  if (msg.sender_id !== user.id) throw Errors.forbidden('You can only edit your own messages.');
  if (msg.status !== 'active') throw Errors.notFound('This message was deleted.');
  if (!['text', 'image', 'video', 'file'].includes(msg.message_type)) throw Errors.validation('This message cannot be edited.');
  const content = cleanText(body.content);
  if (!content && msg.message_type === 'text') throw Errors.validation('Message cannot be empty.');
  if (content !== msg.content) {
    await s.db.tx(async (db) => {
      await db.query(`INSERT INTO message_edits (message_id, previous_content) VALUES ($1, $2)`, [id, msg.content]);
      await db.query(`UPDATE messages SET content = $2, edited_at = now(), updated_at = now() WHERE id = $1`, [id, content]);
    });
  }
  const view = await presentMessage(s, await loadMessage(s.db, id));
  const event = { type: 'message.updated', conversation_id: msg.conversation_id, message: view };
  s.background(Promise.all([s.realtime.publish(user.id, event), membership.peer_id ? s.realtime.publish(membership.peer_id, event) : null]));
  return ok(c, view);
});

conversations.delete('/messages/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const { msg, membership } = await loadOwnMessage(s, user.id, id);
  if (msg.sender_id !== user.id) throw Errors.forbidden('You can only delete your own messages.');
  let keys: string[] = [];
  if (msg.status === 'active') {
    keys = await s.db.tx(async (db) => {
      const media = await db.query<{ id: string; object_key: string }>(
        `SELECT md.id, md.object_key FROM message_attachments ma JOIN media md ON md.id = ma.media_id WHERE ma.message_id = $1`, [id]);
      await db.query(`DELETE FROM message_edits WHERE message_id = $1`, [id]);
      await db.query(`UPDATE messages SET status = 'deleted', content = '', gif_url = NULL, deleted_at = now(), updated_at = now() WHERE id = $1`, [id]);
      if (media.length) await db.query(`DELETE FROM media WHERE id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid)`, [JSON.stringify(media.map((m) => m.id))]);
      return media.map((m) => m.object_key);
    });
  }
  s.background(deleteObjects(s, keys));
  const view = await presentMessage(s, await loadMessage(s.db, id));
  const event = { type: 'message.updated', conversation_id: msg.conversation_id, message: view };
  s.background(Promise.all([s.realtime.publish(user.id, event), membership.peer_id ? s.realtime.publish(membership.peer_id, event) : null]));
  return ok(c, view);
});

async function ackMessage(c: any, kind: 'read' | 'delivered') {
  const user = me(c);
  const s = scope(c);
  const msg = await s.db.one<{ conversation_id: string; sequence: number }>(`SELECT conversation_id, sequence FROM messages WHERE id = $1`, [param(c, 'id')]);
  if (!msg) throw Errors.notFound();
  return ok(c, await advanceCursor(s, user.id, msg.conversation_id, kind, msg.sequence));
}
conversations.post('/messages/:id/read', authenticate(), (c) => ackMessage(c, 'read'));
conversations.post('/messages/:id/delivered', authenticate(), (c) => ackMessage(c, 'delivered'));

const cursorSchema = z.object({ up_to_sequence: z.number().int().min(0) });
conversations.post('/conversations/:id/read', authenticate(), async (c) => {
  const body = await parseBody(c, cursorSchema);
  return ok(c, await advanceCursor(scope(c), me(c).id, param(c, 'id'), 'read', body.up_to_sequence));
});
conversations.post('/conversations/:id/delivered', authenticate(), async (c) => {
  const body = await parseBody(c, cursorSchema);
  return ok(c, await advanceCursor(scope(c), me(c).id, param(c, 'id'), 'delivered', body.up_to_sequence));
});

async function setFlag(c: any, column: 'muted' | 'archived' | 'pinned') {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ value: z.boolean().default(true) }));
  const s = scope(c);
  await requireMembership(s.db, id, user.id);
  if (column === 'pinned' && body.value) {
    const count = await s.db.one<{ n: number }>(`SELECT count(*)::int AS n FROM conversation_members WHERE user_id = $1 AND pinned`, [user.id]);
    if ((count?.n ?? 0) >= 10) throw Errors.validation('You can pin up to 10 conversations.');
  }
  await s.db.query(`UPDATE conversation_members SET ${column} = $3 WHERE conversation_id = $1 AND user_id = $2`, [id, user.id, body.value]);
  const row = await s.db.one<any>(`${CONVERSATION_SELECT} AND c.id = $2`, [user.id, id]);
  const view = await presentConversation(s, row, user.id);
  s.background(s.realtime.publish(user.id, { type: 'conversation.updated', conversation: view }));
  return ok(c, view);
}
conversations.post('/conversations/:id/mute', authenticate(), (c) => setFlag(c, 'muted'));
conversations.post('/conversations/:id/archive', authenticate(), (c) => setFlag(c, 'archived'));
conversations.post('/conversations/:id/pin', authenticate(), (c) => setFlag(c, 'pinned'));

conversations.post('/conversations/:id/clear', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  await requireMembership(s.db, id, user.id);
  await s.db.query(
    `UPDATE conversation_members cm SET cleared_sequence = c.last_message_sequence, read_sequence = GREATEST(cm.read_sequence, c.last_message_sequence)
       FROM conversations c WHERE c.id = cm.conversation_id AND cm.conversation_id = $1 AND cm.user_id = $2`, [id, user.id]);
  return ok(c, { cleared: true });
});
