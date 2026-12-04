import type { Context } from 'hono';
import type { AppEnv } from '../app-env';
import { RATE_LIMITS, type RateLimitName } from '../config';
import type { Db } from '../database/db';
import { Errors } from '../utils/errors';

const NEW_ACCOUNT_STRICT: RateLimitName[] = ['createPost', 'follow', 'newConversation', 'comment'];

/** Fixed-window counter stored in PostgreSQL. Returns remaining requests or throws RATE_LIMITED. */
export async function consumeRateLimit(db: Db, key: string, limit: number, windowSeconds: number): Promise<number> {
  const now = Math.floor(Date.now() / 1000);
  const windowStart = now - (now % windowSeconds);
  const windowEnd = windowStart + windowSeconds;
  const row = await db.one<{ count: number }>(
    `INSERT INTO rate_limit_counters (bucket_key, window_start, count, expires_at)
     VALUES ($1, to_timestamp($2), 1, to_timestamp($3))
     ON CONFLICT (bucket_key, window_start) DO UPDATE SET count = rate_limit_counters.count + 1
     RETURNING count`,
    [key, windowStart, windowEnd],
  );
  const count = row?.count ?? 1;
  if (count > limit) throw Errors.rateLimited(Math.max(1, windowEnd - now));
  return limit - count;
}

/**
 * Applies a named policy. Dimensions: operation + user ID (+ optional target), and the client IP
 * for unauthenticated operations. New accounts (< 24h) get half the allowance for spam-prone actions.
 */
export async function enforceRateLimit(c: Context<AppEnv>, name: RateLimitName, target?: string) {
  const policy = RATE_LIMITS[name];
  const user = c.get('auth')?.user;
  let limit = policy.limit;
  if (user && NEW_ACCOUNT_STRICT.includes(name) && Date.now() - new Date(user.created_at).getTime() < 24 * 3600_000) {
    limit = Math.max(1, Math.ceil(limit / 2));
  }
  const identity = user ? `u:${user.id}` : `fb:${c.get('auth')?.claims.uid ?? 'anon'}`;
  const key = `${name}:${identity}${target ? ':' + target : ''}`;
  await consumeRateLimit(c.get('db'), key, limit, policy.windowSeconds);
  if (!user) {
    const ip = c.req.header('cf-connecting-ip');
    if (ip) await consumeRateLimit(c.get('db'), `${name}:ip:${ip}`, limit * 5, policy.windowSeconds);
  }
}
