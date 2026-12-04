import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { idempotent } from '../../middleware/idempotency';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { pageQuery, param, parseBody, parseQuery } from '../../middleware/validation';
import { LIMITS } from '../../config';
import type { Db } from '../../database/db';
import { isTrustedGifUrl } from '../../services/gif';
import { notify } from '../../services/notifications';
import { postVisibleSql, USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { decodeCursor, encodeCursor } from '../../services/signing';
import { ApiError, Errors } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText, extractHashtags, extractMentions, plainPreview } from '../../utils/text';
import { REACTIONS, reactionState, removeReaction, setReaction } from '../reactions';
import { deleteObjects } from '../users';
import { POST_COLUMNS, POST_FROM, presentPost, presentPosts, type RawPost } from './queries';

export const posts = new Hono<AppEnv>();

/** Loads a post if (and only if) the viewer may see it. */
export async function loadVisiblePost(s: Scope, viewerId: string, postId: string): Promise<RawPost> {
  const row = await s.db.one<RawPost>(`SELECT ${POST_COLUMNS} ${POST_FROM} WHERE p.id = $2 AND ${postVisibleSql('$1')}`, [viewerId, postId]);
  if (!row) throw Errors.notFound('This post is not available.');
  return row;
}

async function syncHashtags(db: Db, postId: string, content: string) {
  await db.query(`DELETE FROM post_hashtags WHERE post_id = $1`, [postId]);
  const tags = extractHashtags(content);
  for (const tag of tags) {
    const h = await db.one<{ id: string }>(
      `INSERT INTO hashtags (normalized_name) VALUES ($1) ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name RETURNING id`,
      [tag],
    );
    await db.query(`INSERT INTO post_hashtags (post_id, hashtag_id) VALUES ($1, $2) ON CONFLICT DO NOTHING`, [postId, h!.id]);
  }
}

/** Notifies mentioned users, respecting blocks and each user's mention permission. */
export async function notifyMentions(s: Scope, authorId: string, authorName: string, content: string, target: { type: 'post' | 'comment'; id: string; postId: string }) {
  const names = extractMentions(content);
  if (!names.length) return;
  const rows = await s.db.query<{ id: string; mention_permission: string; follows_author: boolean }>(
    `SELECT u.id, st.mention_permission,
            EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = u.id AND f.following_id = $1 AND f.status = 'accepted') AS follows_author
       FROM users u JOIN user_settings st ON st.user_id = u.id
      WHERE u.username IN (SELECT jsonb_array_elements_text($2::jsonb)) AND u.status = 'active' AND u.id <> $1`,
    [authorId, JSON.stringify(names)],
  );
  for (const r of rows) {
    if (r.mention_permission === 'nobody' || (r.mention_permission === 'followers' && !r.follows_author)) continue;
    await notify(s, {
      recipientId: r.id, actorId: authorId, event: 'mention', targetType: target.type, targetId: target.id,
      data: { post_id: target.postId },
      push: { title: `${authorName} mentioned you`, body: plainPreview(content), privateBody: 'You were mentioned in a post.' },
    });
  }
}

export async function displayName(db: Db, userId: string): Promise<string> {
  const r = await db.one<{ display_name: string }>(`SELECT display_name FROM profiles WHERE user_id = $1`, [userId]);
  return r?.display_name ?? 'Someone';
}

// ------------------------------------------------------------------------------------------------
// Feed
// ------------------------------------------------------------------------------------------------

posts.get('/feed', authenticate(), async (c) => {
  const viewer = me(c);
  const q = parseQuery(c, pageQuery.extend({ scope: z.enum(['all', 'following']).optional() }));
  const s = scope(c);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const followingOnly = q.scope === 'following';
  const rows = await s.db.query<RawPost>(
    `SELECT ${POST_COLUMNS} ${POST_FROM}
      WHERE ${postVisibleSql('$1')}
        AND NOT EXISTS (SELECT 1 FROM hidden_posts hp WHERE hp.user_id = $1 AND hp.post_id = p.id)
        AND ($5::boolean = false OR p.author_id = $1 OR EXISTS (
              SELECT 1 FROM follows ff WHERE ff.follower_id = $1 AND ff.following_id = p.author_id AND ff.status = 'accepted'))
        AND ($2::timestamptz IS NULL OR (p.created_at, p.id) < ($2::timestamptz, $3::uuid))
      ORDER BY p.created_at DESC, p.id DESC
      LIMIT $4`,
    [viewer.id, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1, followingOnly],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  const next = rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.id]) : null;
  return ok(c, { items: await presentPosts(s, page, viewer.id), next_cursor: next });
});

// ------------------------------------------------------------------------------------------------
// Create / read / edit / delete
// ------------------------------------------------------------------------------------------------

const createPostSchema = z.object({
  content: z.string().max(5000).default(''),
  visibility: z.enum(['public', 'followers', 'private']).default('public'),
  media_ids: z.array(z.string().uuid()).max(10).default([]),
  gif_url: z.string().url().max(1000).nullable().optional(),
  client_post_id: z.string().min(8).max(64).optional(),
});

posts.post('/posts', authenticate(), idempotent, async (c) => {
  const user = me(c);
  const body = await parseBody(c, createPostSchema);
  const s = scope(c);
  const content = cleanText(body.content);
  if (!content && body.media_ids.length === 0 && !body.gif_url) throw Errors.validation('Write something or attach media to post.');
  if (body.gif_url && !isTrustedGifUrl(body.gif_url)) throw Errors.validation('This GIF link is not supported.', { fields: { gif_url: ['unsupported'] } });

  if (body.client_post_id) {
    const existing = await s.db.one<{ id: string }>(`SELECT id FROM posts WHERE author_id = $1 AND client_post_id = $2`, [user.id, body.client_post_id]);
    if (existing) return ok(c, await presentPost(s, await loadVisiblePost(s, user.id, existing.id), user.id));
  }
  await enforceRateLimit(c, 'createPost');

  if (content && body.media_ids.length === 0) {
    const dup = await s.db.one(
      `SELECT 1 FROM posts WHERE author_id = $1 AND content = $2 AND status = 'active' AND created_at > now() - make_interval(secs => $3)`,
      [user.id, content, LIMITS.duplicatePostWindowSeconds],
    );
    if (dup) throw new ApiError(409, 'DUPLICATE_CONTENT', 'You just posted this.');
  }

  const mediaIds = [...new Set(body.media_ids)];
  const postId = await s.db.tx(async (db) => {
    if (mediaIds.length) {
      const media = await db.query<{ id: string; purpose: string }>(
        `SELECT m.id, m.purpose FROM media m
          WHERE m.id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid) AND m.owner_id = $2 AND m.status = 'ready'
            AND m.purpose IN ('post_image', 'post_video', 'post_gif')
            AND NOT EXISTS (SELECT 1 FROM post_media pm WHERE pm.media_id = m.id)`,
        [JSON.stringify(mediaIds), user.id],
      );
      if (media.length !== mediaIds.length) throw Errors.validation('Some attachments are not ready or not available. Please re-upload them.');
      if (media.filter((m) => m.purpose === 'post_video').length > 1) throw Errors.validation('A post can include one video.');
    }
    const post = await db.one<{ id: string }>(
      `INSERT INTO posts (author_id, content, visibility, gif_url, client_post_id) VALUES ($1, $2, $3, $4, $5) RETURNING id`,
      [user.id, content, body.visibility, body.gif_url ?? null, body.client_post_id ?? null],
    );
    for (let i = 0; i < mediaIds.length; i++) {
      await db.query(`INSERT INTO post_media (post_id, media_id, position) VALUES ($1, $2, $3)`, [post!.id, mediaIds[i], i]);
    }
    await syncHashtags(db, post!.id, content);
    return post!.id;
  });

  if (body.visibility !== 'private') {
    await notifyMentions(s, user.id, await displayName(s.db, user.id), content, { type: 'post', id: postId, postId });
  }
  return ok(c, await presentPost(s, await loadVisiblePost(s, user.id, postId), user.id), 201);
});

posts.get('/posts/:id', authenticate(), async (c) => {
  const user = me(c);
  const s = scope(c);
  return ok(c, await presentPost(s, await loadVisiblePost(s, user.id, param(c, 'id')), user.id));
});

posts.patch('/posts/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({
    content: z.string().max(5000).optional(),
    visibility: z.enum(['public', 'followers', 'private']).optional(),
    gif_url: z.string().url().max(1000).nullable().optional(),
  }).strict());
  const s = scope(c);
  await enforceRateLimit(c, 'editPost');
  if (body.gif_url && !isTrustedGifUrl(body.gif_url)) throw Errors.validation('This GIF link is not supported.');
  await s.db.tx(async (db) => {
    const post = await db.one<{ author_id: string; content: string; media_count: number; gif_url: string | null }>(
      `SELECT author_id, content, gif_url, (SELECT count(*)::int FROM post_media WHERE post_id = p.id) AS media_count
         FROM posts p WHERE id = $1 AND status = 'active' FOR UPDATE`, [id]);
    if (!post) throw Errors.notFound('This post is not available.');
    if (post.author_id !== user.id) throw Errors.forbidden('Only the author can edit this post.');
    const content = body.content !== undefined ? cleanText(body.content) : post.content;
    const gif = body.gif_url !== undefined ? body.gif_url : post.gif_url;
    if (!content && post.media_count === 0 && !gif) throw Errors.validation('A post cannot be empty.');
    await db.query(
      `UPDATE posts SET content = $2, visibility = COALESCE($3, visibility), gif_url = $4,
              edited_at = CASE WHEN content <> $2 OR gif_url IS DISTINCT FROM $4 THEN now() ELSE edited_at END, updated_at = now()
        WHERE id = $1`,
      [id, content, body.visibility ?? null, gif],
    );
    if (body.content !== undefined) await syncHashtags(db, id, content);
  });
  return ok(c, await presentPost(s, await loadVisiblePost(s, user.id, id), user.id));
});

posts.delete('/posts/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const post = await s.db.one<{ author_id: string }>(`SELECT author_id FROM posts WHERE id = $1 AND status <> 'deleted'`, [id]);
  if (!post) throw Errors.notFound('This post is not available.');
  if (post.author_id !== user.id) throw Errors.forbidden('Only the author can delete this post.');
  const keys = await s.db.tx(async (db) => {
    const media = await db.query<{ id: string; object_key: string }>(
      `SELECT m.id, m.object_key FROM media m JOIN post_media pm ON pm.media_id = m.id WHERE pm.post_id = $1
       UNION SELECT t.id, t.object_key FROM media t JOIN media m ON m.thumbnail_media_id = t.id JOIN post_media pm ON pm.media_id = m.id WHERE pm.post_id = $1`,
      [id],
    );
    await db.query(`DELETE FROM posts WHERE id = $1`, [id]);
    if (media.length) await db.query(`DELETE FROM media WHERE id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid)`, [JSON.stringify(media.map((m) => m.id))]);
    return media.map((m) => m.object_key);
  });
  s.background(deleteObjects(s, keys));
  return ok(c, { deleted: true, id });
});

// ------------------------------------------------------------------------------------------------
// Reactions, saves, hides, shares
// ------------------------------------------------------------------------------------------------

posts.post('/posts/:id/reactions', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ reaction: z.enum(REACTIONS).default('like') }));
  await enforceRateLimit(c, 'reaction');
  const s = scope(c);
  const post = await loadVisiblePost(s, user.id, id);
  const created = await setReaction(s, user.id, 'post', id, body.reaction);
  if (created) {
    await notify(s, {
      recipientId: post.author_id, actorId: user.id, event: 'post_reaction', targetType: 'post', targetId: id,
      data: { post_id: id, reaction: body.reaction },
      push: { title: 'New reaction', body: `${await displayName(s.db, user.id)} reacted to your post.`, collapseKey: `react-${id}` },
    });
  }
  return ok(c, await reactionState(s, user.id, 'post', id));
});

posts.delete('/posts/:id/reactions', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  await removeReaction(s, user.id, 'post', id);
  return ok(c, await reactionState(s, user.id, 'post', id));
});

posts.get('/posts/:id/reactions', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  await loadVisiblePost(s, user.id, id);
  const rows = await s.db.query<any>(
    `SELECT r.reaction, r.created_at, ${USER_JSON('u', 'p')} AS user
       FROM reactions r JOIN users u ON u.id = r.user_id JOIN profiles p ON p.user_id = u.id
      WHERE r.target_type = 'post' AND r.target_id = $1 AND u.status = 'active'
        AND NOT EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $2 AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = $2))
      ORDER BY r.created_at DESC LIMIT 200`,
    [id, user.id],
  );
  return ok(c, { items: await Promise.all(rows.map(async (r) => ({ reaction: r.reaction, created_at: iso(r.created_at), user: await s.presenter.user(r.user) }))) });
});

posts.post('/posts/:id/save', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  await loadVisiblePost(s, user.id, id);
  await s.db.query(`INSERT INTO saved_posts (user_id, post_id) VALUES ($1, $2) ON CONFLICT DO NOTHING`, [user.id, id]);
  return ok(c, { saved: true });
});

posts.delete('/posts/:id/save', authenticate(), async (c) => {
  await c.get('db').query(`DELETE FROM saved_posts WHERE user_id = $1 AND post_id = $2`, [me(c).id, param(c, 'id')]);
  return ok(c, { saved: false });
});

posts.post('/posts/:id/hide', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  await c.get('db').query(`INSERT INTO hidden_posts (user_id, post_id) SELECT $1, id FROM posts WHERE id = $2 ON CONFLICT DO NOTHING`, [user.id, id]);
  return ok(c, { hidden: true });
});

posts.post('/posts/:id/share', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const post = await loadVisiblePost(s, user.id, id);
  // Count at most one share per user per post per day.
  const day = Math.floor(Date.now() / 86_400_000);
  const first = await s.db.one<{ count: number }>(
    `INSERT INTO rate_limit_counters (bucket_key, window_start, count, expires_at) VALUES ($1, to_timestamp($2), 1, to_timestamp($2) + interval '1 day')
     ON CONFLICT (bucket_key, window_start) DO UPDATE SET count = rate_limit_counters.count + 1 RETURNING count`,
    [`share:${user.id}:${id}`, day * 86400],
  );
  if (first?.count === 1 && post.author_id !== user.id) await s.db.query(`UPDATE posts SET share_count = share_count + 1 WHERE id = $1`, [id]);
  return ok(c, { share_url: `${s.baseUrl}/p/${id}` });
});

posts.get('/saved', authenticate(), async (c) => {
  const user = me(c);
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<RawPost & { saved_at: Date }>(
    `SELECT ${POST_COLUMNS}, sv.created_at AS saved_at ${POST_FROM}
       JOIN saved_posts sv ON sv.post_id = p.id AND sv.user_id = $1
      WHERE ${postVisibleSql('$1')}
        AND ($2::timestamptz IS NULL OR (sv.created_at, p.id) < ($2::timestamptz, $3::uuid))
      ORDER BY sv.created_at DESC, p.id DESC LIMIT $4`,
    [user.id, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    items: await presentPosts(s, page, user.id),
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.saved_at).toISOString(), last.id]) : null,
  });
});

posts.get('/hashtags/:tag/posts', authenticate(), async (c) => {
  const user = me(c);
  const tag = c.req.param('tag').replace(/^#/, '').toLowerCase();
  if (!/^[a-z0-9_]{1,50}$/.test(tag)) throw Errors.notFound();
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<RawPost>(
    `SELECT ${POST_COLUMNS} ${POST_FROM}
       JOIN post_hashtags ph ON ph.post_id = p.id JOIN hashtags h ON h.id = ph.hashtag_id AND h.normalized_name = $2
      WHERE ${postVisibleSql('$1')}
        AND ($3::timestamptz IS NULL OR (p.created_at, p.id) < ($3::timestamptz, $4::uuid))
      ORDER BY p.created_at DESC, p.id DESC LIMIT $5`,
    [user.id, tag, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    hashtag: tag,
    items: await presentPosts(s, page, user.id),
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.id]) : null,
  });
});
