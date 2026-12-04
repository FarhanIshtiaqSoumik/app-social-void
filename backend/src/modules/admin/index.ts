import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { requireRole } from '../../middleware/authorization';
import { param, parseBody, parseQuery } from '../../middleware/validation';
import { notify } from '../../services/notifications';
import { USER_JSON } from '../../services/privacy';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { Errors } from '../../utils/errors';
import { ok } from '../../utils/response';

/**
 * Moderation workflow (PRD §14.3). Every route requires a moderator/admin role stored in the
 * database and every action is written to moderation_actions (auditable and reversible).
 */
export const admin = new Hono<AppEnv>();
admin.use('/admin/*', authenticate(), requireRole('moderator'));

async function contentPreview(s: Scope, type: string, id: string) {
  switch (type) {
    case 'post': {
      const r = await s.db.one<any>(`SELECT content, status, created_at FROM posts WHERE id = $1`, [id]);
      return r ? { text: r.content, status: r.status, created_at: iso(r.created_at) } : null;
    }
    case 'comment': {
      const r = await s.db.one<any>(`SELECT content, status, created_at FROM comments WHERE id = $1`, [id]);
      return r ? { text: r.content, status: r.status, created_at: iso(r.created_at) } : null;
    }
    case 'message': {
      // Moderators only see a message after it has been reported by a participant.
      const r = await s.db.one<any>(`SELECT content, status, created_at FROM messages WHERE id = $1`, [id]);
      return r ? { text: r.content, status: r.status, created_at: iso(r.created_at) } : null;
    }
    default:
      return null;
  }
}

admin.get('/admin/reports', async (c) => {
  const q = parseQuery(c, z.object({ status: z.enum(['open', 'reviewing', 'resolved', 'dismissed']).default('open') }));
  const s = scope(c);
  const rows = await s.db.query<any>(
    `SELECT r.id, r.target_type, r.target_id, r.reason, r.details, r.status, r.resolution, r.created_at, r.reviewed_at,
            ${USER_JSON('ru', 'rp')} AS reporter,
            CASE WHEN tu.id IS NULL THEN NULL ELSE ${USER_JSON('tu', 'tp')} END AS target_user,
            (SELECT count(*)::int FROM reports o WHERE o.target_type = r.target_type AND o.target_id = r.target_id) AS total_reports
       FROM reports r
       JOIN users ru ON ru.id = r.reporter_id JOIN profiles rp ON rp.user_id = ru.id
       LEFT JOIN users tu ON tu.id = r.target_user_id LEFT JOIN profiles tp ON tp.user_id = tu.id
      WHERE r.status = $1 ORDER BY r.created_at ASC LIMIT 100`,
    [q.status],
  );
  return ok(c, {
    items: await Promise.all(rows.map(async (r) => ({
      id: r.id, target_type: r.target_type, target_id: r.target_id, reason: r.reason, details: r.details, status: r.status,
      resolution: r.resolution, created_at: iso(r.created_at), reviewed_at: iso(r.reviewed_at), total_reports: r.total_reports,
      reporter: await s.presenter.user(r.reporter),
      target_user: r.target_user ? await s.presenter.user(r.target_user) : null,
      content: await contentPreview(s, r.target_type, r.target_id),
    }))),
  });
});

admin.get('/admin/users/:id', async (c) => {
  const id = param(c, 'id');
  const s = scope(c);
  const user = await s.db.one<any>(
    `SELECT u.id, u.username, u.role, u.status, u.suspended_until, u.created_at, p.display_name, p.avatar_media_id,
            (SELECT count(*)::int FROM reports r WHERE r.target_user_id = u.id) AS reports_received,
            (SELECT count(*)::int FROM posts WHERE author_id = u.id) AS posts
       FROM users u JOIN profiles p ON p.user_id = u.id WHERE u.id = $1`, [id]);
  if (!user) throw Errors.notFound();
  const history = await s.db.query<any>(
    `SELECT id, action, reason, target_type, target_id, expires_at, reversed_at, created_at FROM moderation_actions
      WHERE target_user_id = $1 ORDER BY created_at DESC LIMIT 100`, [id]);
  return ok(c, {
    user: { ...(await s.presenter.user(user)), role: user.role, status: user.status, suspended_until: iso(user.suspended_until),
      created_at: iso(user.created_at), reports_received: user.reports_received, posts: user.posts },
    history: history.map((h) => ({ ...h, expires_at: iso(h.expires_at), reversed_at: iso(h.reversed_at), created_at: iso(h.created_at) })),
  });
});

const resolveSchema = z.object({
  action: z.enum(['dismiss', 'warn', 'remove_content', 'suspend_temporary', 'suspend_permanent']),
  reason: z.string().max(500).default(''),
  suspend_days: z.number().int().min(1).max(365).optional(),
});

admin.post('/admin/reports/:id/resolve', async (c) => {
  const moderator = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, resolveSchema);
  const s = scope(c);
  const report = await s.db.one<any>(`SELECT * FROM reports WHERE id = $1`, [id]);
  if (!report) throw Errors.notFound();
  const targetUser: string | null = report.target_user_id;
  if (targetUser === moderator.id) throw Errors.forbidden('You cannot moderate reports about yourself.');
  await s.db.tx(async (db) => {
    let expires: Date | null = null;
    if (body.action === 'remove_content') {
      if (report.target_type === 'post') await db.query(`UPDATE posts SET status = 'removed', updated_at = now() WHERE id = $1`, [report.target_id]);
      else if (report.target_type === 'comment') await db.query(`UPDATE comments SET status = 'removed', is_pinned = false WHERE id = $1`, [report.target_id]);
      else if (report.target_type === 'message') await db.query(`UPDATE messages SET status = 'deleted', content = '', deleted_at = now(), updated_at = now() WHERE id = $1`, [report.target_id]);
      else throw Errors.validation('This report target has no removable content.');
    }
    if ((body.action === 'suspend_temporary' || body.action === 'suspend_permanent') && targetUser) {
      const target = await db.one<{ role: string }>(`SELECT role FROM users WHERE id = $1`, [targetUser]);
      if (target?.role === 'admin' || (target?.role === 'moderator' && moderator.role !== 'admin')) throw Errors.forbidden();
      expires = body.action === 'suspend_temporary' ? new Date(Date.now() + (body.suspend_days ?? 7) * 86_400_000) : null;
      await db.query(`UPDATE users SET status = 'suspended', suspended_until = $2, updated_at = now() WHERE id = $1`, [targetUser, expires]);
    }
    await db.query(
      `UPDATE reports SET status = $2, resolution = $3, reviewed_by = $4, reviewed_at = now()
        WHERE (id = $1) OR (target_type = $5 AND target_id = $6 AND status IN ('open', 'reviewing') AND $2 = 'resolved')`,
      [id, body.action === 'dismiss' ? 'dismissed' : 'resolved', body.action, moderator.id, report.target_type, report.target_id],
    );
    await db.query(
      `INSERT INTO moderation_actions (moderator_id, target_user_id, report_id, action, target_type, target_id, reason, expires_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
      [moderator.id, targetUser, id, body.action, report.target_type, report.target_id, body.reason, expires],
    );
  });
  if (targetUser && body.action !== 'dismiss') {
    await notify(s, {
      recipientId: targetUser, actorId: null, event: 'moderation', data: { action: body.action },
      push: { title: 'Account notice', body: body.action === 'warn' ? 'Your account received a warning for violating our terms.' : 'A moderation action was applied to your account.' },
    });
    if (body.action.startsWith('suspend')) s.background(s.realtime.disconnectAll(targetUser, 'suspended'));
  }
  return ok(c, { resolved: true });
});

admin.post('/admin/users/:id/unsuspend', async (c) => {
  const moderator = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ reason: z.string().max(500).default('') }));
  const s = scope(c);
  await s.db.tx(async (db) => {
    await db.query(`UPDATE users SET status = 'active', suspended_until = NULL, updated_at = now() WHERE id = $1 AND status = 'suspended'`, [id]);
    await db.query(`UPDATE moderation_actions SET reversed_at = now(), reversed_by = $2 WHERE target_user_id = $1 AND action LIKE 'suspend%' AND reversed_at IS NULL`, [id, moderator.id]);
    await db.query(`INSERT INTO moderation_actions (moderator_id, target_user_id, action, reason) VALUES ($1, $2, 'unsuspend', $3)`, [moderator.id, id, body.reason]);
  });
  return ok(c, { status: 'active' });
});

admin.post('/admin/content/:type/:id/restore', async (c) => {
  const moderator = me(c);
  const type = c.req.param('type');
  const id = param(c, 'id');
  const s = scope(c);
  if (type === 'post') await s.db.query(`UPDATE posts SET status = 'active' WHERE id = $1 AND status = 'removed'`, [id]);
  else if (type === 'comment') await s.db.query(`UPDATE comments SET status = 'active' WHERE id = $1 AND status = 'removed'`, [id]);
  else throw Errors.validation('Only posts and comments can be restored.');
  await s.db.query(`INSERT INTO moderation_actions (moderator_id, action, target_type, target_id) VALUES ($1, 'restore_content', $2, $3)`, [moderator.id, type, id]);
  return ok(c, { restored: true });
});

admin.post('/admin/users/:id/role', requireRole('admin'), async (c) => {
  const moderator = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({ role: z.enum(['user', 'moderator', 'admin']) }));
  const s = scope(c);
  if (id === moderator.id) throw Errors.forbidden('You cannot change your own role.');
  await s.db.query(`UPDATE users SET role = $2, updated_at = now() WHERE id = $1`, [id, body.role]);
  await s.db.query(`INSERT INTO moderation_actions (moderator_id, target_user_id, action, reason) VALUES ($1, $2, 'set_role', $3)`, [moderator.id, id, body.role]);
  return ok(c, { role: body.role });
});
