import { createMiddleware } from 'hono/factory';
import type { AppEnv } from '../app-env';
import { Errors } from '../utils/errors';

/**
 * Replays the stored response when a mutation is retried with the same Idempotency-Key, so that
 * network retries never create duplicate posts, comments or reports (PRD §10.8).
 */
export const idempotent = createMiddleware<AppEnv>(async (c, next) => {
  const key = c.req.header('idempotency-key');
  const user = c.get('auth')?.user;
  if (!key || !user) return next();
  if (key.length < 8 || key.length > 100) throw Errors.validation('Invalid Idempotency-Key.');
  const route = `${c.req.method} ${c.req.routePath}`;
  const db = c.get('db');
  const existing = await db.one<{ route: string; response_status: number; response_body: unknown }>(
    `SELECT route, response_status, response_body FROM idempotency_keys WHERE user_id = $1 AND key = $2`,
    [user.id, key],
  );
  if (existing) {
    if (existing.route !== route) throw Errors.conflict('This request key was already used for another operation.');
    return c.json(existing.response_body as object, existing.response_status as any, { 'Idempotent-Replay': 'true' });
  }
  await next();
  const status = c.res.status;
  if (status >= 200 && status < 300) {
    try {
      const body = await c.res.clone().json();
      await db.query(
        `INSERT INTO idempotency_keys (user_id, key, route, response_status, response_body)
         VALUES ($1, $2, $3, $4, $5::jsonb) ON CONFLICT (user_id, key) DO NOTHING`,
        [user.id, key, route, status, JSON.stringify(body)],
      );
    } catch {
      /* storing the replay record is best-effort */
    }
  }
});
