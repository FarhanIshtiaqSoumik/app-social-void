import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { assertRecentAuth } from '../../middleware/authorization';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { param, parseBody, parseQuery } from '../../middleware/validation';
import type { Db } from '../../database/db';
import type { FirebaseClaims } from '../../services/firebase-auth';
import { notify } from '../../services/notifications';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { sha256Hex } from '../../services/signing';
import { Errors, ApiError } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText, normalizeUsername, usernameProblem } from '../../utils/text';

export const users = new Hono<AppEnv>();

type Provider = 'password' | 'google.com' | 'github.com';

/** Provider identities contained in a verified Firebase token. */
export function providerIdentities(claims: FirebaseClaims): { provider: Provider; uid: string }[] {
  const out: { provider: Provider; uid: string }[] = [];
  for (const p of ['google.com', 'github.com'] as const) {
    const ids = claims.identities[p];
    if (Array.isArray(ids) && ids[0]) out.push({ provider: p, uid: String(ids[0]) });
  }
  if (claims.signInProvider === 'password' || (claims.identities.email && out.length === 0)) {
    out.push({ provider: 'password', uid: claims.uid });
  }
  return out;
}

export async function accountView(s: Scope, userId: string, sessionId: string | null) {
  const row = await s.db.one<any>(
    `SELECT u.id, u.email, u.email_verified, u.username, u.role, u.status, u.created_at, u.username_changed_at,
            p.display_name, p.bio, p.avatar_media_id, p.banner_media_id, p.accent_color, p.website, p.custom_status,
            p.is_private, p.follower_count, p.following_count, p.post_count, p.version,
            to_json(st.*) AS settings,
            COALESCE((SELECT json_agg(json_build_object('id', la.id, 'provider', la.provider, 'created_at', la.created_at) ORDER BY la.created_at)
                        FROM linked_accounts la WHERE la.user_id = u.id), '[]'::json) AS providers,
            (SELECT count(*)::int FROM notifications n WHERE n.recipient_id = u.id AND n.read_at IS NULL) AS unread_notifications,
            (SELECT count(*)::int FROM follows f WHERE f.following_id = u.id AND f.status = 'pending') AS pending_follow_requests
       FROM users u JOIN profiles p ON p.user_id = u.id
       LEFT JOIN user_settings st ON st.user_id = u.id
      WHERE u.id = $1`,
    [userId],
  );
  if (!row) throw Errors.notFound();
  const settings = { ...(row.settings ?? {}) };
  delete settings.user_id;
  return {
    id: row.id,
    email: row.email,
    email_verified: row.email_verified,
    username: row.username,
    role: row.role,
    status: row.status,
    created_at: iso(row.created_at),
    username_changed_at: iso(row.username_changed_at),
    session_id: sessionId,
    profile: {
      display_name: row.display_name,
      bio: row.bio,
      avatar_url: row.avatar_media_id ? await s.presenter.mediaUrl(row.avatar_media_id, 'public') : null,
      avatar_media_id: row.avatar_media_id,
      banner_url: row.banner_media_id ? await s.presenter.mediaUrl(row.banner_media_id, 'public') : null,
      banner_media_id: row.banner_media_id,
      accent_color: row.accent_color,
      website: row.website,
      custom_status: row.custom_status,
      is_private: row.is_private,
      follower_count: row.follower_count,
      following_count: row.following_count,
      post_count: row.post_count,
      version: row.version,
    },
    settings,
    linked_providers: row.providers,
    unread_notifications: row.unread_notifications,
    pending_follow_requests: row.pending_follow_requests,
  };
}

// ------------------------------------------------------------------------------------------------
// Registration and current account
// ------------------------------------------------------------------------------------------------

users.get('/users/me', authenticate({ allowUnregistered: true }), async (c) => {
  const auth = c.get('auth');
  const identity = {
    email: auth.claims.email,
    email_verified: auth.claims.emailVerified,
    sign_in_provider: auth.claims.signInProvider,
  };
  if (!auth.user) return ok(c, { registered: false, identity, account: null });
  return ok(c, { registered: true, identity, account: await accountView(scope(c), auth.user.id, auth.sessionId) });
});

users.get('/users/check-username', authenticate({ allowUnregistered: true }), async (c) => {
  const { username } = parseQuery(c, z.object({ username: z.string().max(40) }));
  const normalized = normalizeUsername(username);
  const problem = usernameProblem(normalized);
  if (problem) return ok(c, { username: normalized, available: false, reason: problem });
  const self = c.get('auth').user;
  const taken = await c.get('db').one(`SELECT 1 FROM users WHERE username = $1 AND ($2::uuid IS NULL OR id <> $2::uuid)`, [
    normalized,
    self?.id ?? null,
  ]);
  return ok(c, { username: normalized, available: !taken, reason: taken ? 'This username is already taken.' : null });
});

const registerSchema = z.object({
  username: z.string().min(3).max(40),
  display_name: z.string().min(1).max(50),
});

users.post('/users/me/register', authenticate({ allowUnregistered: true }), async (c) => {
  const auth = c.get('auth');
  const s = scope(c);
  // Idempotent: repeating registration returns the existing account.
  if (auth.user) return ok(c, { registered: true, account: await accountView(s, auth.user.id, auth.sessionId) });

  await enforceRateLimit(c, 'register');
  const body = await parseBody(c, registerSchema);
  const username = normalizeUsername(body.username);
  const problem = usernameProblem(username);
  if (problem) throw Errors.validation(problem, { fields: { username: [problem] } });
  const displayName = cleanText(body.display_name);
  if (!displayName) throw Errors.validation('Please enter a display name.', { fields: { display_name: ['Required'] } });

  const claims = auth.claims;
  const identities = providerIdentities(claims);

  const result = await s.db.tx(async (db) => {
    const existing = await db.one<{ id: string }>(`SELECT id FROM users WHERE firebase_uid = $1 FOR UPDATE`, [claims.uid]);
    if (existing) return existing.id;
    if (await db.one(`SELECT 1 FROM users WHERE username = $1`, [username])) {
      throw new ApiError(409, 'USERNAME_TAKEN', 'This username is already taken.', { details: { fields: { username: ['taken'] } } });
    }
    if (claims.email && (await db.one(`SELECT 1 FROM users WHERE email = $1 AND status <> 'deleted'`, [claims.email]))) {
      throw new ApiError(409, 'RESOURCE_CONFLICT',
        'An account with this email already exists. Sign in with your original method, then link this provider in Settings.',
        { details: { reason: 'email_conflict' } });
    }
    for (const id of identities) {
      if (await db.one(`SELECT 1 FROM linked_accounts WHERE provider = $1 AND provider_uid = $2`, [id.provider, id.uid])) {
        throw new ApiError(409, 'RESOURCE_CONFLICT', 'This sign-in method is already linked to another account.', {
          details: { reason: 'provider_conflict' },
        });
      }
    }
    const user = await db.one<{ id: string }>(
      `INSERT INTO users (firebase_uid, email, email_verified, username) VALUES ($1, $2, $3, $4) RETURNING id`,
      [claims.uid, claims.email, claims.emailVerified, username],
    );
    const uid = user!.id;
    await db.query(`INSERT INTO profiles (user_id, display_name) VALUES ($1, $2)`, [uid, displayName]);
    await db.query(`INSERT INTO user_settings (user_id) VALUES ($1)`, [uid]);
    for (const id of identities) {
      await db.query(`INSERT INTO linked_accounts (user_id, provider, provider_uid) VALUES ($1, $2, $3)`, [uid, id.provider, id.uid]);
    }
    return uid;
  });

  const deviceName = (c.req.header('x-device-name') ?? 'Android device').slice(0, 100);
  const session = await s.db.one<{ id: string }>(
    `INSERT INTO sessions (user_id, device_id, auth_time, device_name, app_version)
     VALUES ($1, $2, $3, $4, $5)
     ON CONFLICT (user_id, device_id) DO UPDATE SET auth_time = EXCLUDED.auth_time, revoked_at = NULL, last_active_at = now()
     RETURNING id`,
    [result, auth.deviceId, new Date(claims.authTime * 1000), deviceName, c.req.header('x-app-version') ?? null],
  );
  return ok(c, { registered: true, account: await accountView(s, result, session!.id) }, 201);
});

const updateAccountSchema = z.object({ username: z.string().min(3).max(40) });

users.patch('/users/me', authenticate(), async (c) => {
  const user = me(c);
  const body = await parseBody(c, updateAccountSchema);
  const username = normalizeUsername(body.username);
  const s = scope(c);
  if (username !== user.username) {
    const problem = usernameProblem(username);
    if (problem) throw Errors.validation(problem, { fields: { username: [problem] } });
    await enforceRateLimit(c, 'usernameChange');
    try {
      await s.db.query(`UPDATE users SET username = $2, username_changed_at = now(), updated_at = now() WHERE id = $1`, [user.id, username]);
    } catch (e: any) {
      if (e?.code === '23505') throw new ApiError(409, 'USERNAME_TAKEN', 'This username is already taken.');
      throw e;
    }
    await notify(s, {
      recipientId: user.id, actorId: null, event: 'security', data: { change: 'username' },
      push: { title: 'Username changed', body: `Your username is now @${username}.` },
    });
  }
  return ok(c, await accountView(s, user.id, c.get('auth').sessionId));
});

// ------------------------------------------------------------------------------------------------
// Linked providers
// ------------------------------------------------------------------------------------------------

users.post('/users/me/link-provider', authenticate(), async (c) => {
  const user = me(c);
  const s = scope(c);
  const identities = providerIdentities(c.get('auth').claims);
  for (const id of identities) {
    const owner = await s.db.one<{ user_id: string }>(
      `SELECT user_id FROM linked_accounts WHERE provider = $1 AND provider_uid = $2`, [id.provider, id.uid]);
    if (owner && owner.user_id !== user.id) {
      throw new ApiError(409, 'RESOURCE_CONFLICT', 'This sign-in method is already linked to another account.', {
        details: { reason: 'provider_conflict' },
      });
    }
    if (!owner) {
      await s.db.query(`INSERT INTO linked_accounts (user_id, provider, provider_uid) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING`, [
        user.id, id.provider, id.uid,
      ]);
      await notify(s, {
        recipientId: user.id, actorId: null, event: 'security', data: { change: 'provider_linked', provider: id.provider },
        push: { title: 'Sign-in method added', body: `${id.provider} can now be used to sign in to your account.` },
      });
    }
  }
  return ok(c, await accountView(s, user.id, c.get('auth').sessionId));
});

users.delete('/users/me/link-provider/:id', authenticate(), async (c) => {
  const user = me(c);
  assertRecentAuth(c.get('auth').claims.authTime);
  const id = param(c, 'id');
  const s = scope(c);
  await s.db.tx(async (db) => {
    const rows = await db.query<{ id: string }>(`SELECT id FROM linked_accounts WHERE user_id = $1 FOR UPDATE`, [user.id]);
    if (!rows.some((r) => r.id === id)) throw Errors.notFound();
    if (rows.length <= 1) throw Errors.conflict('You need at least one sign-in method.');
    await db.query(`DELETE FROM linked_accounts WHERE id = $1 AND user_id = $2`, [id, user.id]);
  });
  await notify(s, {
    recipientId: user.id, actorId: null, event: 'security', data: { change: 'provider_unlinked' },
    push: { title: 'Sign-in method removed', body: 'A sign-in method was removed from your account.' },
  });
  return ok(c, await accountView(s, user.id, c.get('auth').sessionId));
});

// ------------------------------------------------------------------------------------------------
// Sessions
// ------------------------------------------------------------------------------------------------

users.get('/users/me/sessions', authenticate(), async (c) => {
  const user = me(c);
  const rows = await c.get('db').query<any>(
    `SELECT id, device_name, platform, app_version, country, created_at, last_active_at
       FROM sessions WHERE user_id = $1 AND revoked_at IS NULL ORDER BY last_active_at DESC LIMIT 50`,
    [user.id],
  );
  const current = c.get('auth').sessionId;
  return ok(c, {
    items: rows.map((r) => ({
      id: r.id, device_name: r.device_name, platform: r.platform, app_version: r.app_version, country: r.country,
      created_at: iso(r.created_at), last_active_at: iso(r.last_active_at), current: r.id === current,
    })),
  });
});

async function revokeSessions(s: Scope, userId: string, where: string, params: unknown[]) {
  const revoked = await s.db.query<{ id: string }>(
    `UPDATE sessions SET revoked_at = now() WHERE user_id = $1 AND revoked_at IS NULL AND ${where} RETURNING id`,
    [userId, ...params],
  );
  if (revoked.length) {
    await s.db.query(`DELETE FROM devices WHERE user_id = $1 AND session_id IN (SELECT jsonb_array_elements_text($2::jsonb)::uuid)`, [
      userId, JSON.stringify(revoked.map((r) => r.id)),
    ]);
    s.background(s.realtime.publish(userId, { type: 'session.revoked', session_ids: revoked.map((r) => r.id) }));
  }
  return revoked.length;
}

users.delete('/users/me/sessions/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const count = await revokeSessions(s, user.id, 'id = $2', [id]);
  if (count === 0) throw Errors.notFound();
  if (id !== c.get('auth').sessionId) {
    await notify(s, {
      recipientId: user.id, actorId: null, event: 'security', data: { change: 'session_revoked' },
      push: { title: 'Device signed out', body: 'A device was signed out of your Social Void account.' },
    });
  }
  return ok(c, { revoked: count });
});

users.post('/users/me/sessions/revoke-others', authenticate(), async (c) => {
  const user = me(c);
  const count = await revokeSessions(scope(c), user.id, 'id <> $2', [c.get('auth').sessionId]);
  return ok(c, { revoked: count });
});

// ------------------------------------------------------------------------------------------------
// Account deletion & data export
// ------------------------------------------------------------------------------------------------

users.post('/users/me/delete-request', authenticate(), async (c) => {
  const user = me(c);
  assertRecentAuth(c.get('auth').claims.authTime);
  await parseBody(c, z.object({ confirmation: z.literal('DELETE') }));
  const s = scope(c);
  const keys = await deleteAccount(s, user.id);
  s.background(deleteObjects(s, keys));
  s.background(s.realtime.disconnectAll(user.id, 'account_deleted'));
  return ok(c, { deleted: true });
});

/** Account deletion lifecycle (PRD §9.5). Returns R2 object keys to remove afterwards. */
export async function deleteAccount(s: Scope, userId: string): Promise<string[]> {
  const refHash = await sha256Hex(`${userId}:${s.env.MEDIA_SIGNING_SECRET}`);
  return s.db.tx(async (db: Db) => {
    await db.query(`UPDATE users SET status = 'deleting', updated_at = now() WHERE id = $1`, [userId]);
    const audit = await db.one<{ id: string }>(`INSERT INTO account_deletions (user_ref_hash) VALUES ($1) RETURNING id`, [refHash]);
    await db.query(`UPDATE sessions SET revoked_at = now() WHERE user_id = $1 AND revoked_at IS NULL`, [userId]);
    const media = await db.query<{ object_key: string }>(`SELECT object_key FROM media WHERE owner_id = $1`, [userId]);
    await db.query(`UPDATE profiles SET pinned_post_id = NULL WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM posts WHERE author_id = $1`, [userId]);
    await db.query(`DELETE FROM comments WHERE author_id = $1 AND parent_comment_id IS NOT NULL`, [userId]);
    await db.query(`DELETE FROM comments WHERE author_id = $1`, [userId]);
    await db.query(`DELETE FROM reactions WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM follows WHERE follower_id = $1 OR following_id = $1`, [userId]);
    await db.query(`DELETE FROM blocks WHERE blocker_id = $1 OR blocked_id = $1`, [userId]);
    await db.query(`DELETE FROM devices WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM notifications WHERE recipient_id = $1 OR actor_id = $1`, [userId]);
    await db.query(`DELETE FROM notification_preferences WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM drafts WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM saved_posts WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM hidden_posts WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM idempotency_keys WHERE user_id = $1`, [userId]);
    await db.query(`DELETE FROM reports WHERE reporter_id = $1`, [userId]);
    await db.query(`DELETE FROM linked_accounts WHERE user_id = $1`, [userId]);
    // Messages already delivered: content is removed and authorship shows as "Deleted user".
    await db.query(`DELETE FROM message_edits WHERE message_id IN (SELECT id FROM messages WHERE sender_id = $1)`, [userId]);
    await db.query(
      `UPDATE messages SET content = '', gif_url = NULL, status = 'deleted', deleted_at = now(), updated_at = now() WHERE sender_id = $1`,
      [userId],
    );
    await db.query(`DELETE FROM media WHERE owner_id = $1`, [userId]);
    await db.query(
      `UPDATE profiles SET display_name = 'Deleted user', bio = '', avatar_media_id = NULL, banner_media_id = NULL,
              website = '', custom_status = '', is_private = true, updated_at = now() WHERE user_id = $1`,
      [userId],
    );
    await db.query(`DELETE FROM user_settings WHERE user_id = $1`, [userId]);
    await db.query(
      `UPDATE users SET status = 'deleted', email = NULL, email_verified = false, role = 'user',
              username = 'deleted_' || substr(replace(id::text, '-', ''), 1, 16),
              firebase_uid = 'deleted:' || id::text, presence_expires_at = NULL, updated_at = now()
        WHERE id = $1`,
      [userId],
    );
    await db.query(`UPDATE account_deletions SET completed_at = now() WHERE id = $1`, [audit!.id]);
    return media.map((m) => m.object_key);
  });
}

export async function deleteObjects(s: Scope, keys: string[]) {
  for (let i = 0; i < keys.length; i += 500) {
    await s.env.MEDIA_BUCKET.delete(keys.slice(i, i + 500));
  }
}

users.get('/users/me/export', authenticate(), async (c) => {
  const user = me(c);
  await enforceRateLimit(c, 'export');
  const db = c.get('db');
  const s = scope(c);
  const [account, posts, comments, reactions, following, followers, blocks, saved, messages, sessions, media] = await Promise.all([
    accountView(s, user.id, c.get('auth').sessionId),
    db.query(`SELECT id, content, visibility, gif_url, created_at, edited_at FROM posts WHERE author_id = $1 AND status <> 'deleted' ORDER BY created_at`, [user.id]),
    db.query(`SELECT id, post_id, parent_comment_id, content, created_at FROM comments WHERE author_id = $1 AND status = 'active' ORDER BY created_at`, [user.id]),
    db.query(`SELECT target_type, target_id, reaction, created_at FROM reactions WHERE user_id = $1`, [user.id]),
    db.query(`SELECT u.username, f.status, f.created_at FROM follows f JOIN users u ON u.id = f.following_id WHERE f.follower_id = $1`, [user.id]),
    db.query(`SELECT u.username, f.status, f.created_at FROM follows f JOIN users u ON u.id = f.follower_id WHERE f.following_id = $1`, [user.id]),
    db.query(`SELECT u.username, b.created_at FROM blocks b JOIN users u ON u.id = b.blocked_id WHERE b.blocker_id = $1`, [user.id]),
    db.query(`SELECT post_id, created_at FROM saved_posts WHERE user_id = $1`, [user.id]),
    db.query(
      `SELECT conversation_id, id, message_type, content, created_at, edited_at FROM messages
        WHERE sender_id = $1 AND status = 'active' ORDER BY created_at LIMIT 10000`, [user.id]),
    db.query(`SELECT device_name, platform, app_version, created_at, last_active_at, revoked_at FROM sessions WHERE user_id = $1`, [user.id]),
    db.query<any>(`SELECT id, purpose, access_class, mime_type, size_bytes, created_at FROM media WHERE owner_id = $1 AND status = 'ready'`, [user.id]),
  ]);
  const mediaWithUrls = await Promise.all(
    media.map(async (m: any) => ({ ...m, download_url: await s.presenter.mediaUrl(m.id, m.access_class) })),
  );
  return ok(c, {
    exported_at: new Date().toISOString(),
    format_version: 1,
    account, posts, comments, reactions, following, followers, blocked_accounts: blocks, saved_posts: saved,
    sent_messages: messages, sessions, media: mediaWithUrls,
  });
});

// ------------------------------------------------------------------------------------------------
// Presence
// ------------------------------------------------------------------------------------------------

users.get('/users/:id/presence', authenticate(), async (c) => {
  const viewer = me(c);
  const id = param(c, 'id');
  const row = await c.get('db').one<any>(
    `SELECT u.presence_expires_at, u.last_seen_at, u.status, st.show_online,
            EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $1 AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = $1)) AS blocked,
            vs.show_online AS viewer_shows_online
       FROM users u
       LEFT JOIN user_settings st ON st.user_id = u.id
       LEFT JOIN user_settings vs ON vs.user_id = $1
      WHERE u.id = $2`,
    [viewer.id, id],
  );
  if (!row || row.status !== 'active') throw Errors.notFound();
  // Reciprocal privacy: hidden users cannot see others' presence either.
  if (row.blocked || !row.show_online || row.viewer_shows_online === false) return ok(c, { state: 'hidden', last_seen_at: null });
  const now = Date.now();
  if (row.presence_expires_at && new Date(row.presence_expires_at).getTime() > now) return ok(c, { state: 'online', last_seen_at: iso(row.last_seen_at) });
  const lastSeen = row.last_seen_at ? new Date(row.last_seen_at).getTime() : 0;
  const state = lastSeen && now - lastSeen < 15 * 60_000 ? 'recently_active' : 'offline';
  return ok(c, { state, last_seen_at: iso(row.last_seen_at) });
});

// ------------------------------------------------------------------------------------------------
// Settings
// ------------------------------------------------------------------------------------------------

const settingsSchema = z
  .object({
    theme: z.enum(['system', 'light', 'dark']),
    message_permission: z.enum(['everyone', 'followers', 'nobody']),
    mention_permission: z.enum(['everyone', 'followers', 'nobody']),
    show_online: z.boolean(),
    read_receipts: z.boolean(),
    notification_previews: z.boolean(),
    push_enabled: z.boolean(),
    in_app_enabled: z.boolean(),
    quiet_hours_enabled: z.boolean(),
    quiet_start_minute: z.number().int().min(0).max(1439),
    quiet_end_minute: z.number().int().min(0).max(1439),
    tz_offset_minutes: z.number().int().min(-840).max(840),
    media_auto_download: z.enum(['always', 'wifi', 'never']),
  })
  .partial()
  .strict();

const SETTINGS_COLUMNS = Object.keys(settingsSchema.shape);

async function settingsView(db: Db, userId: string) {
  const row = await db.one<any>(`SELECT * FROM user_settings WHERE user_id = $1`, [userId]);
  const prefs = await db.query<any>(`SELECT event_type, push_enabled, in_app_enabled FROM notification_preferences WHERE user_id = $1`, [userId]);
  const events = ['new_follower', 'follow_request', 'follow_accepted', 'post_reaction', 'comment', 'reply', 'mention', 'new_message', 'security'].map(
    (e) => {
      const p = prefs.find((x) => x.event_type === e);
      return { event_type: e, push_enabled: p ? p.push_enabled : true, in_app_enabled: p ? p.in_app_enabled : true };
    },
  );
  const { user_id: _u, updated_at, ...rest } = row ?? {};
  return { ...rest, updated_at: iso(updated_at), events };
}

users.get('/settings', authenticate(), async (c) => ok(c, await settingsView(c.get('db'), me(c).id)));
users.get('/settings/notifications', authenticate(), async (c) => ok(c, await settingsView(c.get('db'), me(c).id)));

async function updateSettings(c: any) {
  const user = me(c);
  const body = await parseBody(c, settingsSchema.extend({
    events: z.array(z.object({
      event_type: z.enum(['new_follower', 'follow_request', 'follow_accepted', 'post_reaction', 'comment', 'reply', 'mention', 'new_message', 'security']),
      push_enabled: z.boolean(),
      in_app_enabled: z.boolean(),
    })).max(20).optional(),
  }).strict());
  const db: Db = c.get('db');
  await db.tx(async (tx) => {
    const entries = Object.entries(body).filter(([k]) => SETTINGS_COLUMNS.includes(k));
    if (entries.length) {
      const sets = entries.map(([k], i) => `${k} = $${i + 2}`).join(', ');
      await tx.query(`UPDATE user_settings SET ${sets}, updated_at = now() WHERE user_id = $1`, [user.id, ...entries.map(([, v]) => v)]);
    }
    for (const e of body.events ?? []) {
      // Security notifications always stay in-app.
      await tx.query(
        `INSERT INTO notification_preferences (user_id, event_type, push_enabled, in_app_enabled) VALUES ($1, $2, $3, $4)
         ON CONFLICT (user_id, event_type) DO UPDATE SET push_enabled = EXCLUDED.push_enabled, in_app_enabled = EXCLUDED.in_app_enabled`,
        [user.id, e.event_type, e.push_enabled, e.event_type === 'security' ? true : e.in_app_enabled],
      );
    }
  });
  return ok(c, await settingsView(db, user.id));
}

users.patch('/settings', authenticate(), updateSettings);
users.patch('/settings/notifications', authenticate(), updateSettings);

// ------------------------------------------------------------------------------------------------
// Devices (FCM tokens)
// ------------------------------------------------------------------------------------------------

users.put('/devices/fcm-token', authenticate(), async (c) => {
  const user = me(c);
  await enforceRateLimit(c, 'fcmToken');
  const body = await parseBody(c, z.object({ token: z.string().min(10).max(4096), app_version: z.string().max(40).optional() }));
  await c.get('db').query(
    `INSERT INTO devices (user_id, session_id, fcm_token, app_version) VALUES ($1, $2, $3, $4)
     ON CONFLICT (user_id, fcm_token) DO UPDATE SET session_id = EXCLUDED.session_id, app_version = EXCLUDED.app_version, updated_at = now()`,
    [user.id, c.get('auth').sessionId, body.token, body.app_version ?? null],
  );
  return ok(c, { registered: true });
});

users.delete('/devices/fcm-token', authenticate(), async (c) => {
  const user = me(c);
  const body = await parseBody(c, z.object({ token: z.string().min(10).max(4096) }));
  await c.get('db').query(`DELETE FROM devices WHERE user_id = $1 AND fcm_token = $2`, [user.id, body.token]);
  return ok(c, { registered: false });
});

// ------------------------------------------------------------------------------------------------
// Drafts (server copy of the post editor draft, so drafts follow the account across devices)
// ------------------------------------------------------------------------------------------------

users.get('/drafts/post', authenticate(), async (c) => {
  const row = await c.get('db').one<any>(`SELECT content, updated_at FROM drafts WHERE user_id = $1 AND type = 'post'`, [me(c).id]);
  return ok(c, row ? { content: row.content, updated_at: iso(row.updated_at) } : null);
});

users.put('/drafts/post', authenticate(), async (c) => {
  const body = await parseBody(c, z.object({
    content: z.object({ text: z.string().max(5000), visibility: z.enum(['public', 'followers', 'private']), gif_url: z.string().max(1000).nullable().optional() }),
  }));
  const row = await c.get('db').one<any>(
    `INSERT INTO drafts (user_id, type, content) VALUES ($1, 'post', $2::jsonb)
     ON CONFLICT (user_id, type) DO UPDATE SET content = EXCLUDED.content, updated_at = now() RETURNING updated_at`,
    [me(c).id, JSON.stringify(body.content)],
  );
  return ok(c, { content: body.content, updated_at: iso(row?.updated_at) });
});

users.delete('/drafts/post', authenticate(), async (c) => {
  await c.get('db').query(`DELETE FROM drafts WHERE user_id = $1 AND type = 'post'`, [me(c).id]);
  return ok(c, { deleted: true });
});

