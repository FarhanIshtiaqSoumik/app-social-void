import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { pageQuery, param, parseBody, parseQuery } from '../../middleware/validation';
import { LIMITS } from '../../config';
import { decodeCursor, encodeCursor } from '../../services/signing';
import { canViewProfileContent, postVisibleSql, relationship, USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope } from '../../services/scope';
import { notify } from '../../services/notifications';
import { Errors } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText, isSafeWebUrl } from '../../utils/text';
import { POST_COLUMNS, POST_FROM, presentPosts, type RawPost } from '../posts/queries';
import { accountView } from '../users';

export const profiles = new Hono<AppEnv>();

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

profiles.get('/profiles/:handle', authenticate(), async (c) => {
  const viewer = me(c);
  const handle = c.req.param('handle').replace(/^@/, '').toLowerCase();
  if (handle.length > 64) throw Errors.notFound();
  const s = scope(c);
  const row = await s.db.one<any>(
    `SELECT u.id, u.username, u.status, u.created_at, u.role,
            p.display_name, p.bio, p.avatar_media_id, p.banner_media_id, p.accent_color, p.website, p.custom_status,
            p.is_private, p.follower_count, p.following_count, p.post_count, p.pinned_post_id, p.version
       FROM users u JOIN profiles p ON p.user_id = u.id
      WHERE ${UUID_RE.test(handle) ? 'u.id = $1::uuid' : 'u.username = $1'}`,
    [handle],
  );
  if (!row || row.status === 'deleted' || row.status === 'deleting') throw Errors.notFound('This account is not available.');
  const rel = await relationship(s.db, viewer.id, row.id);
  if (rel.blocks_me) throw Errors.notFound('This account is not available.');
  if (row.status === 'suspended' && viewer.id !== row.id) throw Errors.notFound('This account is not available.');
  const isSelf = viewer.id === row.id;
  const canView = isSelf || (!rel.blocked_by_me && (!row.is_private || rel.following === 'accepted'));
  return ok(c, {
    user: await s.presenter.user(row),
    bio: row.bio,
    banner_url: row.banner_media_id ? await s.presenter.mediaUrl(row.banner_media_id, 'public') : null,
    website: row.website,
    custom_status: row.custom_status,
    is_private: row.is_private,
    follower_count: row.follower_count,
    following_count: row.following_count,
    post_count: row.post_count,
    joined_at: iso(row.created_at),
    is_self: isSelf,
    can_view_content: canView,
    relationship: rel,
    pinned_post_id: canView ? row.pinned_post_id : null,
    version: isSelf ? row.version : null,
  });
});

const profileSchema = z
  .object({
    display_name: z.string().min(1).max(50),
    bio: z.string().max(300),
    avatar_media_id: z.string().uuid().nullable(),
    banner_media_id: z.string().uuid().nullable(),
    accent_color: z.string().regex(/^#[0-9A-Fa-f]{6}$/),
    website: z.string().max(200),
    custom_status: z.string().max(80),
    is_private: z.boolean(),
    pinned_post_id: z.string().uuid().nullable(),
    version: z.number().int().positive(),
  })
  .partial()
  .strict();

profiles.patch('/profiles/me', authenticate(), async (c) => {
  const user = me(c);
  await enforceRateLimit(c, 'profileUpdate');
  const body = await parseBody(c, profileSchema);
  const s = scope(c);
  const updates: Record<string, unknown> = {};
  if (body.display_name !== undefined) {
    const v = cleanText(body.display_name);
    if (!v) throw Errors.validation('Display name cannot be empty.');
    updates.display_name = v;
  }
  if (body.bio !== undefined) updates.bio = cleanText(body.bio);
  if (body.custom_status !== undefined) updates.custom_status = cleanText(body.custom_status);
  if (body.accent_color !== undefined) updates.accent_color = body.accent_color.toUpperCase();
  if (body.is_private !== undefined) updates.is_private = body.is_private;
  if (body.website !== undefined) {
    const w = body.website.trim();
    const normalized = w && !/^https?:\/\//i.test(w) ? `https://${w}` : w;
    if (!isSafeWebUrl(normalized)) throw Errors.validation('Please enter a valid website address.', { fields: { website: ['invalid'] } });
    updates.website = normalized;
  }
  for (const [field, purpose] of [['avatar_media_id', 'avatar'], ['banner_media_id', 'banner']] as const) {
    const id = body[field];
    if (id === undefined) continue;
    if (id !== null) {
      const m = await s.db.one(`SELECT 1 FROM media WHERE id = $1 AND owner_id = $2 AND purpose = $3 AND status = 'ready'`, [id, user.id, purpose]);
      if (!m) throw Errors.validation('The selected image is not available.', { fields: { [field]: ['invalid'] } });
    }
    updates[field] = id;
  }
  if (body.pinned_post_id !== undefined) {
    if (body.pinned_post_id !== null) {
      const p = await s.db.one(`SELECT 1 FROM posts WHERE id = $1 AND author_id = $2 AND status = 'active'`, [body.pinned_post_id, user.id]);
      if (!p) throw Errors.notFound();
    }
    updates.pinned_post_id = body.pinned_post_id;
  }

  await s.db.tx(async (db) => {
    const current = await db.one<{ version: number; is_private: boolean }>(
      `SELECT version, is_private FROM profiles WHERE user_id = $1 FOR UPDATE`, [user.id]);
    if (body.version !== undefined && current && current.version !== body.version) {
      throw Errors.conflict('Your profile was changed on another device. Review the latest version and try again.', {
        current_version: current.version,
      });
    }
    const entries = Object.entries(updates);
    if (entries.length) {
      const sets = entries.map(([k], i) => `${k} = $${i + 2}`).join(', ');
      await db.query(`UPDATE profiles SET ${sets}, version = version + 1, updated_at = now() WHERE user_id = $1`, [
        user.id, ...entries.map(([, v]) => v),
      ]);
    }
    // Going public approves pending follow requests.
    if (current?.is_private && updates.is_private === false) {
      await db.query(`UPDATE follows SET status = 'accepted', accepted_at = now() WHERE following_id = $1 AND status = 'pending'`, [user.id]);
    }
  });
  return ok(c, await accountView(s, user.id, c.get('auth').sessionId));
});

// ------------------------------------------------------------------------------------------------
// Profile posts, followers, following
// ------------------------------------------------------------------------------------------------

profiles.get('/profiles/:id/posts', authenticate(), async (c) => {
  const viewer = me(c);
  const ownerId = param(c, 'id');
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  if (!(await canViewProfileContent(s.db, viewer.id, ownerId))) throw Errors.forbidden('This account is private.');
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<RawPost & { created_at: Date }>(
    `SELECT ${POST_COLUMNS} ${POST_FROM}
      WHERE p.author_id = $2 AND ${postVisibleSql('$1')}
        AND ($3::timestamptz IS NULL OR (p.created_at, p.id) < ($3::timestamptz, $4::uuid))
      ORDER BY p.created_at DESC, p.id DESC LIMIT $5`,
    [viewer.id, ownerId, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  const next = rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [last.created_at.toISOString(), last.id]) : null;
  return ok(c, { items: await presentPosts(s, page, viewer.id), next_cursor: next });
});

async function followList(c: any, direction: 'followers' | 'following') {
  const viewer = me(c);
  const ownerId = param(c, 'id');
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  if (!(await canViewProfileContent(s.db, viewer.id, ownerId))) throw Errors.forbidden('This account is private.');
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const otherCol = direction === 'followers' ? 'f.follower_id' : 'f.following_id';
  const ownerCol = direction === 'followers' ? 'f.following_id' : 'f.follower_id';
  const rows = await s.db.query<any>(
    `SELECT f.id AS follow_id, f.created_at, ${USER_JSON('u', 'p')} AS user,
            (SELECT status FROM follows mf WHERE mf.follower_id = $1 AND mf.following_id = u.id) AS my_follow_status
       FROM follows f JOIN users u ON u.id = ${otherCol} JOIN profiles p ON p.user_id = u.id
      WHERE ${ownerCol} = $2 AND f.status = 'accepted' AND u.status = 'active'
        AND NOT EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $1 AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = $1))
        AND ($3::timestamptz IS NULL OR (f.created_at, f.id) < ($3::timestamptz, $4::uuid))
      ORDER BY f.created_at DESC, f.id DESC LIMIT $5`,
    [viewer.id, ownerId, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    items: await Promise.all(page.map(async (r) => ({
      user: await s.presenter.user(r.user),
      my_follow_status: r.my_follow_status ?? 'none',
      is_self: r.user.id === viewer.id,
    }))),
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.follow_id]) : null,
  });
}

profiles.get('/profiles/:id/followers', authenticate(), (c) => followList(c, 'followers'));
profiles.get('/profiles/:id/following', authenticate(), (c) => followList(c, 'following'));

// ------------------------------------------------------------------------------------------------
// Follow / unfollow / requests
// ------------------------------------------------------------------------------------------------

profiles.post('/profiles/:id/follow', authenticate(), async (c) => {
  const viewer = me(c);
  const targetId = param(c, 'id');
  if (targetId === viewer.id) throw Errors.validation('You cannot follow yourself.');
  await enforceRateLimit(c, 'follow');
  const s = scope(c);
  const target = await s.db.one<{ is_private: boolean; status: string; display_name: string }>(
    `SELECT p.is_private, u.status, p.display_name FROM users u JOIN profiles p ON p.user_id = u.id WHERE u.id = $1`, [targetId]);
  if (!target || target.status !== 'active') throw Errors.notFound('This account is not available.');
  const rel = await relationship(s.db, viewer.id, targetId);
  if (rel.blocks_me) throw Errors.notFound('This account is not available.');
  if (rel.blocked_by_me) throw Errors.forbidden('Unblock this account to follow it.');
  if (rel.following !== 'none') return ok(c, { status: rel.following });

  const status = target.is_private ? 'pending' : 'accepted';
  const row = await s.db.one<{ id: string; status: string }>(
    `INSERT INTO follows (follower_id, following_id, status, accepted_at) VALUES ($1, $2, $3, CASE WHEN $3 = 'accepted' THEN now() END)
     ON CONFLICT (follower_id, following_id) DO NOTHING RETURNING id, status`,
    [viewer.id, targetId, status],
  );
  if (row) {
    const actor = await s.db.one<{ display_name: string }>(`SELECT display_name FROM profiles WHERE user_id = $1`, [viewer.id]);
    const name = actor?.display_name ?? viewer.username;
    await notify(s, {
      recipientId: targetId, actorId: viewer.id, event: status === 'pending' ? 'follow_request' : 'new_follower',
      targetType: 'user', targetId: viewer.id,
      push: status === 'pending'
        ? { title: 'New follow request', body: `${name} wants to follow you.` }
        : { title: 'New follower', body: `${name} started following you.` },
    });
  }
  return ok(c, { status: row?.status ?? status });
});

profiles.delete('/profiles/:id/follow', authenticate(), async (c) => {
  const viewer = me(c);
  const targetId = param(c, 'id');
  await c.get('db').query(`DELETE FROM follows WHERE follower_id = $1 AND following_id = $2`, [viewer.id, targetId]);
  return ok(c, { status: 'none' });
});

profiles.delete('/profiles/me/followers/:id', authenticate(), async (c) => {
  const viewer = me(c);
  const followerId = param(c, 'id');
  await c.get('db').query(`DELETE FROM follows WHERE follower_id = $1 AND following_id = $2`, [followerId, viewer.id]);
  return ok(c, { removed: true });
});

profiles.get('/profiles/me/follow-requests', authenticate(), async (c) => {
  const viewer = me(c);
  const s = scope(c);
  const rows = await s.db.query<any>(
    `SELECT f.id, f.created_at, ${USER_JSON('u', 'p')} AS user
       FROM follows f JOIN users u ON u.id = f.follower_id JOIN profiles p ON p.user_id = u.id
      WHERE f.following_id = $1 AND f.status = 'pending' AND u.status = 'active'
      ORDER BY f.created_at DESC LIMIT 200`,
    [viewer.id],
  );
  return ok(c, {
    items: await Promise.all(rows.map(async (r) => ({ id: r.id, created_at: iso(r.created_at), user: await s.presenter.user(r.user) }))),
  });
});

profiles.post('/profiles/me/follow-requests/:id/accept', authenticate(), async (c) => {
  const viewer = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const row = await s.db.one<{ follower_id: string }>(
    `UPDATE follows SET status = 'accepted', accepted_at = now() WHERE id = $1 AND following_id = $2 AND status = 'pending' RETURNING follower_id`,
    [id, viewer.id],
  );
  if (!row) throw Errors.notFound('This request is no longer available.');
  const actor = await s.db.one<{ display_name: string }>(`SELECT display_name FROM profiles WHERE user_id = $1`, [viewer.id]);
  await notify(s, {
    recipientId: row.follower_id, actorId: viewer.id, event: 'follow_accepted', targetType: 'user', targetId: viewer.id,
    push: { title: 'Follow request accepted', body: `${actor?.display_name ?? viewer.username} accepted your follow request.` },
  });
  return ok(c, { status: 'accepted' });
});

profiles.post('/profiles/me/follow-requests/:id/reject', authenticate(), async (c) => {
  const viewer = me(c);
  const id = param(c, 'id');
  const rows = await c.get('db').query(`DELETE FROM follows WHERE id = $1 AND following_id = $2 AND status = 'pending' RETURNING id`, [id, viewer.id]);
  if (!rows.length) throw Errors.notFound('This request is no longer available.');
  return ok(c, { status: 'rejected' });
});
