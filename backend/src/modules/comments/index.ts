import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { idempotent } from '../../middleware/idempotency';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { pageQuery, param, parseBody, parseQuery } from '../../middleware/validation';
import { LIMITS } from '../../config';
import { notify } from '../../services/notifications';
import { notBlockedSql, USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { decodeCursor, encodeCursor } from '../../services/signing';
import { Errors } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText, plainPreview } from '../../utils/text';
import { displayName, loadVisiblePost, notifyMentions } from '../posts';
import { REACTIONS, reactionState, removeReaction, setReaction } from '../reactions';

export const comments = new Hono<AppEnv>();

const COMMENT_COLUMNS = `
  c.id, c.post_id, c.author_id, c.parent_comment_id, c.content, c.reaction_count, c.reply_count, c.is_pinned,
  c.status, c.edited_at, c.created_at,
  ${USER_JSON('u', 'pr')} AS author,
  CASE WHEN ru.id IS NULL THEN NULL ELSE json_build_object('id', ru.id, 'username', ru.username) END AS reply_to_user,
  (SELECT r.reaction FROM reactions r WHERE r.user_id = $1 AND r.target_type = 'comment' AND r.target_id = c.id) AS my_reaction`;
const COMMENT_FROM = `FROM comments c JOIN users u ON u.id = c.author_id JOIN profiles pr ON pr.user_id = u.id
  LEFT JOIN users ru ON ru.id = c.reply_to_user_id AND ru.status = 'active'`;

async function presentComment(s: Scope, r: any, viewerId: string, postOwnerId: string) {
  const deleted = r.status !== 'active';
  return {
    id: r.id,
    post_id: r.post_id,
    parent_comment_id: r.parent_comment_id,
    author: deleted ? await s.presenter.user(null) : await s.presenter.user(r.author),
    reply_to_user: deleted ? null : r.reply_to_user,
    content: deleted ? '' : r.content,
    is_deleted: deleted,
    reaction_count: r.reaction_count,
    reply_count: r.reply_count,
    is_pinned: r.is_pinned,
    my_reaction: r.my_reaction,
    is_own: r.author_id === viewerId,
    can_pin: postOwnerId === viewerId && !r.parent_comment_id && !deleted,
    can_delete: !deleted && (r.author_id === viewerId || postOwnerId === viewerId),
    edited_at: iso(r.edited_at),
    created_at: iso(r.created_at),
  };
}

/** Loads a comment whose post is visible to the viewer. */
async function loadComment(s: Scope, viewerId: string, commentId: string) {
  const c = await s.db.one<{ id: string; post_id: string; author_id: string; parent_comment_id: string | null; status: string; is_pinned: boolean; reply_count: number }>(
    `SELECT id, post_id, author_id, parent_comment_id, status, is_pinned, reply_count FROM comments WHERE id = $1`, [commentId]);
  if (!c) throw Errors.notFound('This comment is not available.');
  const post = await loadVisiblePost(s, viewerId, c.post_id);
  return { comment: c, post };
}

comments.get('/posts/:id/comments', authenticate(), async (c) => {
  const user = me(c);
  const postId = param(c, 'id');
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  const post = await loadVisiblePost(s, user.id, postId);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<any>(
    `SELECT ${COMMENT_COLUMNS} ${COMMENT_FROM}
      WHERE c.post_id = $2 AND c.parent_comment_id IS NULL AND NOT c.is_pinned
        AND (c.status = 'active' OR c.reply_count > 0)
        AND u.status IN ('active', 'deleted') AND ${notBlockedSql('$1', 'c.author_id')}
        AND ($3::timestamptz IS NULL OR (c.created_at, c.id) < ($3::timestamptz, $4::uuid))
      ORDER BY c.created_at DESC, c.id DESC LIMIT $5`,
    [user.id, postId, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  let pinned: any = null;
  if (!cur) {
    const p = await s.db.one<any>(
      `SELECT ${COMMENT_COLUMNS} ${COMMENT_FROM} WHERE c.post_id = $2 AND c.is_pinned AND c.status = 'active' AND ${notBlockedSql('$1', 'c.author_id')}`,
      [user.id, postId],
    );
    pinned = p ? await presentComment(s, p, user.id, post.author_id) : null;
  }
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    pinned,
    items: await Promise.all(page.map((r) => presentComment(s, r, user.id, post.author_id))),
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.id]) : null,
  });
});

comments.get('/comments/:id/replies', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  const { post } = await loadComment(s, user.id, id);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<any>(
    `SELECT ${COMMENT_COLUMNS} ${COMMENT_FROM}
      WHERE c.parent_comment_id = $2 AND c.status = 'active' AND ${notBlockedSql('$1', 'c.author_id')}
        AND ($3::timestamptz IS NULL OR (c.created_at, c.id) > ($3::timestamptz, $4::uuid))
      ORDER BY c.created_at ASC, c.id ASC LIMIT $5`,
    [user.id, id, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    items: await Promise.all(page.map((r) => presentComment(s, r, user.id, post.author_id))),
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.id]) : null,
  });
});

const commentSchema = z.object({ content: z.string().min(1).max(2000) });

async function createComment(c: any, postId: string, parent: { id: string; author_id: string } | null, replyToUserId: string | null) {
  const user = me(c);
  const s = scope(c);
  const body = await parseBody(c, commentSchema);
  const content = cleanText(body.content);
  if (!content) throw Errors.validation('Comment cannot be empty.');
  await enforceRateLimit(c, 'comment');
  const post = await loadVisiblePost(s, user.id, postId);
  const row = await s.db.one<{ id: string }>(
    `INSERT INTO comments (post_id, author_id, parent_comment_id, reply_to_user_id, content) VALUES ($1, $2, $3, $4, $5) RETURNING id`,
    [postId, user.id, parent?.id ?? null, replyToUserId, content],
  );
  const name = await displayName(s.db, user.id);
  const preview = plainPreview(content);
  if (parent) {
    const recipients = new Set([parent.author_id, ...(replyToUserId ? [replyToUserId] : [])]);
    for (const r of recipients) {
      await notify(s, {
        recipientId: r, actorId: user.id, event: 'reply', targetType: 'comment', targetId: row!.id, data: { post_id: postId },
        push: { title: `${name} replied to you`, body: preview, privateBody: 'You have a new reply.' },
      });
    }
    if (!recipients.has(post.author_id)) {
      await notify(s, {
        recipientId: post.author_id, actorId: user.id, event: 'comment', targetType: 'comment', targetId: row!.id, data: { post_id: postId },
        push: { title: `${name} commented on your post`, body: preview, privateBody: 'You have a new comment.' },
      });
    }
  } else {
    await notify(s, {
      recipientId: post.author_id, actorId: user.id, event: 'comment', targetType: 'comment', targetId: row!.id, data: { post_id: postId },
      push: { title: `${name} commented on your post`, body: preview, privateBody: 'You have a new comment.' },
    });
  }
  await notifyMentions(s, user.id, name, content, { type: 'comment', id: row!.id, postId });
  const full = await s.db.one<any>(`SELECT ${COMMENT_COLUMNS} ${COMMENT_FROM} WHERE c.id = $2`, [user.id, row!.id]);
  return ok(c, await presentComment(s, full, user.id, post.author_id), 201);
}

comments.post('/posts/:id/comments', authenticate(), idempotent, (c) => createComment(c, param(c, 'id'), null, null));

comments.post('/comments/:id/replies', authenticate(), idempotent, async (c) => {
  const user = me(c);
  const s = scope(c);
  const { comment } = await loadComment(s, user.id, param(c, 'id'));
  if (comment.status !== 'active') throw Errors.notFound('This comment is not available.');
  // One real reply depth: replying to a reply attaches to the root and addresses the reply's author.
  if (comment.parent_comment_id) {
    const root = await s.db.one<{ id: string; author_id: string }>(`SELECT id, author_id FROM comments WHERE id = $1`, [comment.parent_comment_id]);
    if (!root) throw Errors.notFound();
    return createComment(c, comment.post_id, root, comment.author_id === user.id ? null : comment.author_id);
  }
  return createComment(c, comment.post_id, { id: comment.id, author_id: comment.author_id }, null);
});

comments.patch('/comments/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, commentSchema);
  const s = scope(c);
  const { comment, post } = await loadComment(s, user.id, id);
  if (comment.author_id !== user.id) throw Errors.forbidden('Only the author can edit this comment.');
  if (comment.status !== 'active') throw Errors.notFound();
  const content = cleanText(body.content);
  if (!content) throw Errors.validation('Comment cannot be empty.');
  await s.db.query(`UPDATE comments SET content = $2, edited_at = now(), updated_at = now() WHERE id = $1`, [id, content]);
  const full = await s.db.one<any>(`SELECT ${COMMENT_COLUMNS} ${COMMENT_FROM} WHERE c.id = $2`, [user.id, id]);
  return ok(c, await presentComment(s, full, user.id, post.author_id));
});

comments.delete('/comments/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const { comment, post } = await loadComment(s, user.id, id);
  if (comment.author_id !== user.id && post.author_id !== user.id) throw Errors.forbidden();
  if (comment.reply_count > 0) {
    await s.db.query(`UPDATE comments SET status = 'deleted', content = '', is_pinned = false, updated_at = now() WHERE id = $1`, [id]);
  } else {
    await s.db.query(`DELETE FROM comments WHERE id = $1`, [id]);
  }
  return ok(c, { deleted: true, id });
});

comments.post('/comments/:id/reactions', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ reaction: z.enum(REACTIONS).default('like') }));
  await enforceRateLimit(c, 'reaction');
  const s = scope(c);
  const { comment } = await loadComment(s, user.id, id);
  if (comment.status !== 'active') throw Errors.notFound();
  await setReaction(s, user.id, 'comment', id, body.reaction);
  return ok(c, await reactionState(s, user.id, 'comment', id));
});

comments.delete('/comments/:id/reactions', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  await removeReaction(s, user.id, 'comment', id);
  return ok(c, await reactionState(s, user.id, 'comment', id));
});

comments.post('/posts/:id/pinned-comment', authenticate(), async (c) => {
  const user = me(c);
  const postId = param(c, 'id');
  const body = await parseBody(c, z.object({ comment_id: z.string().uuid() }));
  const s = scope(c);
  const post = await loadVisiblePost(s, user.id, postId);
  if (post.author_id !== user.id) throw Errors.forbidden('Only the post owner can pin comments.');
  await s.db.tx(async (db) => {
    await db.query(`SELECT id FROM posts WHERE id = $1 FOR UPDATE`, [postId]);
    const target = await db.one(
      `SELECT 1 FROM comments WHERE id = $1 AND post_id = $2 AND parent_comment_id IS NULL AND status = 'active'`, [body.comment_id, postId]);
    if (!target) throw Errors.notFound('This comment cannot be pinned.');
    await db.query(`UPDATE comments SET is_pinned = false WHERE post_id = $1 AND is_pinned`, [postId]);
    await db.query(`UPDATE comments SET is_pinned = true WHERE id = $1`, [body.comment_id]);
  });
  return ok(c, { pinned_comment_id: body.comment_id });
});

comments.delete('/posts/:id/pinned-comment', authenticate(), async (c) => {
  const user = me(c);
  const postId = param(c, 'id');
  const s = scope(c);
  const post = await loadVisiblePost(s, user.id, postId);
  if (post.author_id !== user.id) throw Errors.forbidden('Only the post owner can unpin comments.');
  await s.db.query(`UPDATE comments SET is_pinned = false WHERE post_id = $1 AND is_pinned`, [postId]);
  return ok(c, { pinned_comment_id: null });
});
