import { Hono } from 'hono';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { pageQuery, param, parseQuery } from '../../middleware/validation';
import { LIMITS } from '../../config';
import { USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope } from '../../services/scope';
import { decodeCursor, encodeCursor } from '../../services/signing';
import { Errors } from '../../utils/errors';
import { ok } from '../../utils/response';

export const notifications = new Hono<AppEnv>();

notifications.get('/notifications', authenticate(), async (c) => {
  const user = me(c);
  const q = parseQuery(c, pageQuery);
  const s = scope(c);
  const limit = q.limit ?? LIMITS.pageSizeDefault;
  const cur = await decodeCursor(s.env.MEDIA_SIGNING_SECRET, q.cursor);
  const rows = await s.db.query<any>(
    `SELECT n.id, n.event_type, n.target_type, n.target_id, n.data, n.created_at, n.read_at,
            CASE WHEN a.id IS NULL THEN NULL ELSE ${USER_JSON('a', 'ap')} END AS actor
       FROM notifications n
       LEFT JOIN users a ON a.id = n.actor_id LEFT JOIN profiles ap ON ap.user_id = a.id
      WHERE n.recipient_id = $1
        AND (n.actor_id IS NULL OR NOT EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $1 AND b.blocked_id = n.actor_id) OR (b.blocker_id = n.actor_id AND b.blocked_id = $1)))
        AND ($2::timestamptz IS NULL OR (n.created_at, n.id) < ($2::timestamptz, $3::uuid))
      ORDER BY n.created_at DESC, n.id DESC LIMIT $4`,
    [user.id, cur ? cur[0] : null, cur ? cur[1] : null, limit + 1],
  );
  const unread = await s.db.one<{ n: number }>(`SELECT count(*)::int AS n FROM notifications WHERE recipient_id = $1 AND read_at IS NULL`, [user.id]);
  const page = rows.slice(0, limit);
  const last = page[page.length - 1];
  return ok(c, {
    items: await Promise.all(page.map(async (r) => ({
      id: r.id,
      event_type: r.event_type,
      target_type: r.target_type,
      target_id: r.target_id,
      data: r.data ?? {},
      actor: r.actor ? await s.presenter.user(r.actor) : null,
      created_at: iso(r.created_at),
      read_at: iso(r.read_at),
    }))),
    unread_count: unread?.n ?? 0,
    next_cursor: rows.length > limit && last ? await encodeCursor(s.env.MEDIA_SIGNING_SECRET, [new Date(last.created_at).toISOString(), last.id]) : null,
  });
});

notifications.post('/notifications/read-all', authenticate(), async (c) => {
  await c.get('db').query(`UPDATE notifications SET read_at = now() WHERE recipient_id = $1 AND read_at IS NULL`, [me(c).id]);
  return ok(c, { unread_count: 0 });
});

notifications.post('/notifications/:id/read', authenticate(), async (c) => {
  const user = me(c);
  const rows = await c.get('db').query(
    `UPDATE notifications SET read_at = COALESCE(read_at, now()) WHERE id = $1 AND recipient_id = $2 RETURNING id`, [param(c, 'id'), user.id]);
  if (!rows.length) throw Errors.notFound();
  const unread = await c.get('db').one<{ n: number }>(`SELECT count(*)::int AS n FROM notifications WHERE recipient_id = $1 AND read_at IS NULL`, [user.id]);
  return ok(c, { unread_count: unread?.n ?? 0 });
});
