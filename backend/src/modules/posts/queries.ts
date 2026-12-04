import { MEDIA_JSON, USER_JSON } from '../../services/privacy';
import { iso, type RawMedia, type RawUser } from '../../services/presenter';
import type { Scope } from '../../services/scope';

/** Full post projection for viewer `$1`. Requires aliases p (posts), au (users), ap (profiles). */
export const POST_COLUMNS = `
  p.id, p.author_id, p.content, p.visibility, p.gif_url, p.reaction_count, p.comment_count, p.share_count,
  p.edited_at, p.created_at, p.status,
  ${USER_JSON('au', 'ap')} AS author,
  COALESCE((SELECT json_agg(${MEDIA_JSON('m')} ORDER BY pm.position)
              FROM post_media pm JOIN media m ON m.id = pm.media_id WHERE pm.post_id = p.id AND m.status = 'ready'), '[]'::json) AS media,
  (SELECT r.reaction FROM reactions r WHERE r.user_id = $1 AND r.target_type = 'post' AND r.target_id = p.id) AS my_reaction,
  EXISTS (SELECT 1 FROM saved_posts sp WHERE sp.user_id = $1 AND sp.post_id = p.id) AS saved,
  (ap.pinned_post_id IS NOT DISTINCT FROM p.id) AS pinned,
  COALESCE((SELECT json_agg(json_build_object('reaction', rc.reaction, 'count', rc.n) ORDER BY rc.n DESC)
              FROM (SELECT reaction, count(*)::int AS n FROM reactions WHERE target_type = 'post' AND target_id = p.id GROUP BY reaction) rc), '[]'::json) AS reaction_summary`;

export const POST_FROM = `FROM posts p JOIN users au ON au.id = p.author_id JOIN profiles ap ON ap.user_id = p.author_id`;

export interface RawPost {
  id: string;
  author_id: string;
  content: string;
  visibility: string;
  gif_url: string | null;
  reaction_count: number;
  comment_count: number;
  share_count: number;
  edited_at: Date | null;
  created_at: Date;
  author: RawUser;
  media: RawMedia[];
  my_reaction: string | null;
  saved: boolean;
  pinned: boolean;
  reaction_summary: { reaction: string; count: number }[];
}

export async function presentPost(s: Scope, row: RawPost, viewerId: string) {
  return {
    id: row.id,
    author: await s.presenter.user(row.author),
    content: row.content,
    visibility: row.visibility,
    gif_url: row.gif_url,
    media: await s.presenter.mediaList(row.media),
    reaction_count: row.reaction_count,
    comment_count: row.comment_count,
    share_count: row.share_count,
    reaction_summary: row.reaction_summary ?? [],
    my_reaction: row.my_reaction,
    saved: row.saved,
    pinned: row.pinned,
    is_own: row.author_id === viewerId,
    edited_at: iso(row.edited_at),
    created_at: iso(row.created_at),
    share_url: `${s.baseUrl}/p/${row.id}`,
  };
}

export async function presentPosts(s: Scope, rows: RawPost[], viewerId: string) {
  return Promise.all(rows.map((r) => presentPost(s, r, viewerId)));
}
