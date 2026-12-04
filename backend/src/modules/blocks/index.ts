import { Hono } from 'hono';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { param } from '../../middleware/validation';
import { USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope } from '../../services/scope';
import { Errors } from '../../utils/errors';
import { ok } from '../../utils/response';

export const blocks = new Hono<AppEnv>();

/**
 * Blocking (PRD §14.1): removes follow relationships and pending requests in both directions.
 * The blocked user is never notified. Unblocking does not restore follows.
 */
blocks.post('/blocks/:userId', authenticate(), async (c) => {
  const user = me(c);
  const target = param(c, 'userId');
  if (target === user.id) throw Errors.validation('You cannot block yourself.');
  await enforceRateLimit(c, 'block');
  const s = scope(c);
  const exists = await s.db.one(`SELECT 1 FROM users WHERE id = $1`, [target]);
  if (!exists) throw Errors.notFound();
  await s.db.tx(async (db) => {
    await db.query(`INSERT INTO blocks (blocker_id, blocked_id) VALUES ($1, $2) ON CONFLICT DO NOTHING`, [user.id, target]);
    await db.query(
      `DELETE FROM follows WHERE (follower_id = $1 AND following_id = $2) OR (follower_id = $2 AND following_id = $1)`, [user.id, target]);
    await db.query(
      `DELETE FROM notifications WHERE (recipient_id = $1 AND actor_id = $2) OR (recipient_id = $2 AND actor_id = $1)`, [user.id, target]);
  });
  s.background(s.realtime.publish(user.id, { type: 'block.changed', user_id: target, blocked: true }));
  return ok(c, { blocked: true });
});

blocks.delete('/blocks/:userId', authenticate(), async (c) => {
  const user = me(c);
  const target = param(c, 'userId');
  await c.get('db').query(`DELETE FROM blocks WHERE blocker_id = $1 AND blocked_id = $2`, [user.id, target]);
  return ok(c, { blocked: false });
});

blocks.get('/blocks', authenticate(), async (c) => {
  const user = me(c);
  const s = scope(c);
  const rows = await s.db.query<any>(
    `SELECT b.created_at, ${USER_JSON('u', 'p')} AS user
       FROM blocks b JOIN users u ON u.id = b.blocked_id JOIN profiles p ON p.user_id = u.id
      WHERE b.blocker_id = $1 ORDER BY b.created_at DESC LIMIT 500`,
    [user.id],
  );
  return ok(c, { items: await Promise.all(rows.map(async (r) => ({ blocked_at: iso(r.created_at), user: await s.presenter.user(r.user) }))) });
});
