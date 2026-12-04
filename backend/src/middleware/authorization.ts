import { createMiddleware } from 'hono/factory';
import type { AppEnv } from '../app-env';
import { LIMITS } from '../config';
import { Errors } from '../utils/errors';

const RANK = { user: 0, moderator: 1, admin: 2 } as const;

/** Role check enforced on the server. Roles live in the database, never in the client. */
export const requireRole = (role: 'moderator' | 'admin') =>
  createMiddleware<AppEnv>(async (c, next) => {
    const user = c.get('auth')?.user;
    if (!user || RANK[user.role] < RANK[role]) throw Errors.forbidden();
    return next();
  });

/** Sensitive operations require a sign-in within the last few minutes (PRD §13.1). */
export function assertRecentAuth(authTimeSeconds: number) {
  if (Date.now() / 1000 - authTimeSeconds > LIMITS.recentAuthSeconds) throw Errors.recentLogin();
}
