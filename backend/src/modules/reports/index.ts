import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { param, parseBody } from '../../middleware/validation';
import { me, scope, type Scope } from '../../services/scope';
import { ApiError, Errors } from '../../utils/errors';
import { ok } from '../../utils/response';
import { cleanText } from '../../utils/text';

export const reports = new Hono<AppEnv>();

const reportSchema = z.object({
  target_type: z.enum(['user', 'post', 'comment', 'message', 'media']),
  target_id: z.string().uuid(),
  reason: z.enum(['spam', 'harassment', 'impersonation', 'inappropriate', 'privacy', 'other']),
  details: z.string().max(1000).default(''),
});

/** Resolves who owns the reported item and checks the reporter can actually see it. */
async function resolveTarget(s: Scope, reporterId: string, type: string, id: string): Promise<string> {
  let row: { owner: string } | null = null;
  switch (type) {
    case 'user':
      row = await s.db.one(`SELECT id AS owner FROM users WHERE id = $1 AND status <> 'deleted'`, [id]);
      break;
    case 'post':
      row = await s.db.one(`SELECT author_id AS owner FROM posts WHERE id = $1 AND status <> 'deleted'`, [id]);
      break;
    case 'comment':
      row = await s.db.one(`SELECT author_id AS owner FROM comments WHERE id = $1 AND status <> 'deleted'`, [id]);
      break;
    case 'message':
      row = await s.db.one(
        `SELECT m.sender_id AS owner FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $2
          WHERE m.id = $1`, [id, reporterId]);
      break;
    case 'media':
      row = await s.db.one(`SELECT owner_id AS owner FROM media WHERE id = $1`, [id]);
      break;
  }
  if (!row) throw Errors.notFound('This content is no longer available.');
  if (row.owner === reporterId) throw Errors.validation('You cannot report your own content.');
  return row.owner;
}

export async function createReport(c: any, input: z.infer<typeof reportSchema>) {
  const user = me(c);
  const s = scope(c);
  const owner = await resolveTarget(s, user.id, input.target_type, input.target_id);
  const existing = await s.db.one(
    `SELECT 1 FROM reports WHERE reporter_id = $1 AND target_type = $2 AND target_id = $3 AND status IN ('open', 'reviewing')`,
    [user.id, input.target_type, input.target_id],
  );
  if (existing) throw new ApiError(409, 'ALREADY_REPORTED', 'You already reported this. Our moderators will review it.');
  await enforceRateLimit(c, 'report');
  const row = await s.db.one<{ id: string }>(
    `INSERT INTO reports (reporter_id, target_type, target_id, target_user_id, reason, details) VALUES ($1, $2, $3, $4, $5, $6)
     ON CONFLICT DO NOTHING RETURNING id`,
    [user.id, input.target_type, input.target_id, owner, input.reason, cleanText(input.details)],
  );
  if (!row) throw new ApiError(409, 'ALREADY_REPORTED', 'You already reported this.');
  return ok(c, { id: row.id, status: 'open' }, 201);
}

reports.post('/reports', authenticate(), async (c) => createReport(c, await parseBody(c, reportSchema)));

reports.post('/messages/:id/report', authenticate(), async (c) => {
  const body = await parseBody(c, reportSchema.pick({ reason: true, details: true }));
  return createReport(c, { ...body, target_type: 'message', target_id: param(c, 'id') });
});
