import type { Context } from 'hono';
import type { AppEnv } from '../app-env';

export function meta(c: Context<AppEnv>, extra: Record<string, unknown> = {}) {
  return { request_id: c.get('requestId'), timestamp: new Date().toISOString(), ...extra };
}

export function ok<T>(c: Context<AppEnv>, data: T, status: 200 | 201 = 200, extraMeta: Record<string, unknown> = {}) {
  return c.json({ success: true, data, meta: meta(c, extraMeta) }, status);
}

export interface Page<T> {
  items: T[];
  next_cursor: string | null;
}
