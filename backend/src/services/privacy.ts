import type { Db } from '../database/db';

export interface Relationship {
  blocked_by_me: boolean;
  blocks_me: boolean;
  following: 'none' | 'pending' | 'accepted';
  follows_me: boolean;
}

export async function relationship(db: Db, viewerId: string, targetId: string): Promise<Relationship> {
  if (viewerId === targetId) return { blocked_by_me: false, blocks_me: false, following: 'none', follows_me: false };
  const row = await db.one<{ blocked_by_me: boolean; blocks_me: boolean; following: string | null; follows_me: boolean }>(
    `SELECT EXISTS (SELECT 1 FROM blocks WHERE blocker_id = $1 AND blocked_id = $2) AS blocked_by_me,
            EXISTS (SELECT 1 FROM blocks WHERE blocker_id = $2 AND blocked_id = $1) AS blocks_me,
            (SELECT status FROM follows WHERE follower_id = $1 AND following_id = $2) AS following,
            EXISTS (SELECT 1 FROM follows WHERE follower_id = $2 AND following_id = $1 AND status = 'accepted') AS follows_me`,
    [viewerId, targetId],
  );
  return {
    blocked_by_me: !!row?.blocked_by_me,
    blocks_me: !!row?.blocks_me,
    following: (row?.following as Relationship['following']) ?? 'none',
    follows_me: !!row?.follows_me,
  };
}

export async function isBlockedEitherWay(db: Db, a: string, b: string): Promise<boolean> {
  const row = await db.one<{ blocked: boolean }>(
    `SELECT EXISTS (SELECT 1 FROM blocks WHERE (blocker_id = $1 AND blocked_id = $2) OR (blocker_id = $2 AND blocked_id = $1)) AS blocked`,
    [a, b],
  );
  return !!row?.blocked;
}

/** SQL predicate: no block in either direction between the viewer and `userColumn`. */
export function notBlockedSql(viewer: string, userColumn: string): string {
  return `NOT EXISTS (SELECT 1 FROM blocks bl WHERE (bl.blocker_id = ${viewer} AND bl.blocked_id = ${userColumn})
                                         OR (bl.blocker_id = ${userColumn} AND bl.blocked_id = ${viewer}))`;
}

/**
 * SQL predicate deciding whether the viewer may see post `p` (author `au`, profile `ap`).
 * `viewer` is a placeholder such as `$1` — never user input.
 */
export function postVisibleSql(viewer: string): string {
  return `p.status = 'active' AND au.status = 'active'
    AND ${notBlockedSql(viewer, 'p.author_id')}
    AND (p.author_id = ${viewer}
         OR (p.visibility = 'public' AND NOT ap.is_private)
         OR (p.visibility IN ('public', 'followers') AND EXISTS (
               SELECT 1 FROM follows fv WHERE fv.follower_id = ${viewer} AND fv.following_id = p.author_id AND fv.status = 'accepted')))`;
}

/** Whether the viewer may see a profile's content (posts, follower lists). */
export async function canViewProfileContent(db: Db, viewerId: string, ownerId: string): Promise<boolean> {
  if (viewerId === ownerId) return true;
  const row = await db.one<{ ok: boolean }>(
    `SELECT (u.status = 'active'
             AND ${notBlockedSql('$1', 'u.id')}
             AND (NOT p.is_private OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = $1 AND f.following_id = u.id AND f.status = 'accepted'))) AS ok
       FROM users u JOIN profiles p ON p.user_id = u.id WHERE u.id = $2`,
    [viewerId, ownerId],
  );
  return !!row?.ok;
}

export const USER_JSON = (u: string, p: string) =>
  `json_build_object('id', ${u}.id, 'username', ${u}.username, 'display_name', ${p}.display_name,
     'avatar_media_id', ${p}.avatar_media_id, 'accent_color', ${p}.accent_color, 'status', ${u}.status)`;

export const MEDIA_JSON = (m: string) =>
  `json_build_object('id', ${m}.id, 'mime_type', ${m}.mime_type, 'purpose', ${m}.purpose, 'access_class', ${m}.access_class,
     'width', ${m}.width, 'height', ${m}.height, 'duration_ms', ${m}.duration_ms, 'size_bytes', ${m}.size_bytes,
     'thumbnail_media_id', ${m}.thumbnail_media_id, 'original_filename', ${m}.original_filename)`;
