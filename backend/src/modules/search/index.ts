import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { parseQuery } from '../../middleware/validation';
import { TRENDING } from '../../config';
import { notBlockedSql, postVisibleSql, USER_JSON } from '../../services/privacy';
import { me, scope } from '../../services/scope';
import { ok } from '../../utils/response';
import { POST_COLUMNS, POST_FROM, presentPosts, type RawPost } from '../posts/queries';

export const search = new Hono<AppEnv>();

/** Escapes LIKE wildcards so user input is matched literally. */
export const likeEscape = (s: string) => s.replace(/[\\%_]/g, (m) => '\\' + m);

/** Builds a safe prefix tsquery from free text (only letters/numbers survive). */
export function toPrefixQuery(text: string): string | null {
  const words = text.toLowerCase().match(/[\p{L}\p{N}_]+/gu)?.slice(0, 6) ?? [];
  if (!words.length) return null;
  return words.map((w) => `${w}:*`).join(' & ');
}

search.get('/search', authenticate(), async (c) => {
  const user = me(c);
  const q = parseQuery(c, z.object({
    q: z.string().trim().min(1).max(100),
    type: z.enum(['all', 'people', 'posts', 'hashtags']).default('all'),
    limit: z.coerce.number().int().min(1).max(30).optional(),
  }));
  await enforceRateLimit(c, 'search');
  const s = scope(c);
  const limit = q.limit ?? 15;
  const raw = q.q.replace(/^[@#]/, '').toLowerCase();
  const like = likeEscape(raw);
  const result: Record<string, unknown> = { query: q.q };

  if (q.type === 'all' || q.type === 'people') {
    const people = await s.db.query<any>(
      `SELECT ${USER_JSON('u', 'p')} AS user, p.is_private, p.follower_count,
              (SELECT status FROM follows f WHERE f.follower_id = $1 AND f.following_id = u.id) AS my_follow_status
         FROM users u JOIN profiles p ON p.user_id = u.id
        WHERE u.status = 'active' AND u.id <> $1 AND ${notBlockedSql('$1', 'u.id')}
          AND (u.username LIKE $2 || '%' ESCAPE '\\' OR lower(p.display_name) LIKE $2 || '%' ESCAPE '\\' OR lower(p.display_name) LIKE '% ' || $2 || '%' ESCAPE '\\')
        ORDER BY (u.username = $3) DESC, (u.username LIKE $2 || '%' ESCAPE '\\') DESC, p.follower_count DESC, u.username
        LIMIT $4`,
      [user.id, like, raw, limit],
    );
    result.people = await Promise.all(people.map(async (r) => ({
      user: await s.presenter.user(r.user), is_private: r.is_private, follower_count: r.follower_count, my_follow_status: r.my_follow_status ?? 'none',
    })));
  }
  if (q.type === 'all' || q.type === 'hashtags') {
    const tags = await s.db.query<{ name: string; post_count: number }>(
      `SELECT h.normalized_name AS name, count(ph.post_id)::int AS post_count
         FROM hashtags h LEFT JOIN post_hashtags ph ON ph.hashtag_id = h.id
        WHERE h.normalized_name LIKE $1 || '%' ESCAPE '\\'
        GROUP BY h.id ORDER BY (h.normalized_name = $2) DESC, count(ph.post_id) DESC LIMIT $3`,
      [like, raw, limit],
    );
    result.hashtags = tags;
  }
  if (q.type === 'all' || q.type === 'posts') {
    const tsq = toPrefixQuery(q.q);
    const posts = tsq
      ? await s.db.query<RawPost>(
          `SELECT ${POST_COLUMNS} ${POST_FROM}
            WHERE p.content_tsv @@ to_tsquery('simple', $2) AND ${postVisibleSql('$1')}
            ORDER BY ts_rank(p.content_tsv, to_tsquery('simple', $2)) DESC, p.created_at DESC LIMIT $3`,
          [user.id, tsq, limit],
        )
      : [];
    result.posts = await presentPosts(s, posts, user.id);
  }
  return ok(c, result);
});

/**
 * Trending (PRD §19.3): time-decayed engagement using unique participants, comments, reactions and
 * shares; excludes removed content, private audiences, heavily reported posts and blocked authors.
 */
search.get('/trending', authenticate(), async (c) => {
  const user = me(c);
  const q = parseQuery(c, z.object({ type: z.enum(['posts', 'hashtags', 'topics', 'people']).default('posts') }));
  const s = scope(c);
  const w = TRENDING.weights;
  const window = `${TRENDING.windowHours} hours`;
  if (q.type === 'posts') {
    const rows = await s.db.query<RawPost & { score: number }>(
      `WITH candidates AS (
         SELECT p.id,
                (  $2::float * (SELECT count(DISTINCT r.user_id) FROM reactions r WHERE r.target_type = 'post' AND r.target_id = p.id AND r.user_id <> p.author_id)
                 + $3::float * (SELECT count(DISTINCT cm.author_id) FROM comments cm WHERE cm.post_id = p.id AND cm.status = 'active' AND cm.author_id <> p.author_id)
                 + $4::float * (SELECT count(DISTINCT x.uid) FROM (
                       SELECT r.user_id AS uid FROM reactions r WHERE r.target_type = 'post' AND r.target_id = p.id
                       UNION SELECT cm.author_id FROM comments cm WHERE cm.post_id = p.id) x WHERE x.uid <> p.author_id)
                 + $5::float * p.share_count
                ) / power(1 + extract(epoch FROM now() - p.created_at) / 3600.0, $6::float) AS score
           FROM posts p JOIN profiles ap0 ON ap0.user_id = p.author_id
          WHERE p.created_at > now() - $7::interval AND p.status = 'active' AND p.visibility = 'public' AND NOT ap0.is_private
            AND (SELECT count(*) FROM reports rp WHERE rp.target_type = 'post' AND rp.target_id = p.id AND rp.status IN ('open', 'reviewing')) < $8
          ORDER BY p.created_at DESC LIMIT 500)
       SELECT ${POST_COLUMNS}, cand.score ${POST_FROM} JOIN candidates cand ON cand.id = p.id
        WHERE cand.score > 0 AND ${postVisibleSql('$1')}
          AND NOT EXISTS (SELECT 1 FROM hidden_posts hp WHERE hp.user_id = $1 AND hp.post_id = p.id)
        ORDER BY cand.score DESC LIMIT 30`,
      [user.id, w.reactions, w.comments, w.participants, w.shares, TRENDING.decayAlpha, window, TRENDING.minReportsToExclude],
    );
    return ok(c, { type: 'posts', posts: await presentPosts(s, rows, user.id) });
  }
  if (q.type === 'hashtags' || q.type === 'topics') {
    // hashtags: ranked by distinct people using them; topics: ranked by engagement velocity on their posts.
    const rows = await s.db.query<{ name: string; post_count: number; people: number; engagement: number }>(
      `SELECT h.normalized_name AS name, count(DISTINCT p.id)::int AS post_count, count(DISTINCT p.author_id)::int AS people,
              COALESCE(sum((p.reaction_count + 2 * p.comment_count + 3 * p.share_count)
                           / power(1 + extract(epoch FROM now() - p.created_at) / 3600.0, $2::float)), 0)::float AS engagement
         FROM post_hashtags ph
         JOIN hashtags h ON h.id = ph.hashtag_id
         JOIN posts p ON p.id = ph.post_id
         JOIN profiles ap ON ap.user_id = p.author_id
        WHERE ph.created_at > now() - $1::interval AND p.status = 'active' AND p.visibility = 'public' AND NOT ap.is_private
          AND ${notBlockedSql('$3', 'p.author_id')}
        GROUP BY h.id
       HAVING count(DISTINCT p.author_id) >= 1
        ORDER BY ${q.type === 'hashtags' ? 'count(DISTINCT p.author_id) DESC, count(DISTINCT p.id) DESC' : 'engagement DESC'}
        LIMIT 30`,
      [window, TRENDING.decayAlpha, user.id],
    );
    return ok(c, { type: q.type, hashtags: rows });
  }
  const people = await s.db.query<any>(
    `SELECT ${USER_JSON('u', 'p')} AS user, p.follower_count, count(f.id)::int AS new_followers,
            (SELECT status FROM follows mf WHERE mf.follower_id = $1 AND mf.following_id = u.id) AS my_follow_status
       FROM follows f JOIN users u ON u.id = f.following_id JOIN profiles p ON p.user_id = u.id
      WHERE f.status = 'accepted' AND f.created_at > now() - $2::interval AND u.status = 'active' AND u.id <> $1
        AND ${notBlockedSql('$1', 'u.id')}
      GROUP BY u.id, p.user_id ORDER BY count(f.id) DESC, p.follower_count DESC LIMIT 20`,
    [user.id, window],
  );
  return ok(c, {
    type: 'people',
    people: await Promise.all(people.map(async (r) => ({
      user: await s.presenter.user(r.user), follower_count: r.follower_count, new_followers: r.new_followers, my_follow_status: r.my_follow_status ?? 'none',
    }))),
  });
});
