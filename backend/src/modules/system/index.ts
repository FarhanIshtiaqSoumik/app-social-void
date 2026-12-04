import { Hono } from 'hono';
import type { AppEnv } from '../../app-env';
import type { Db } from '../../database/db';
import type { Env } from '../../env';
import { ok } from '../../utils/response';

export const system = new Hono<AppEnv>();

/** Health check used by the deployment workflow. Reports dependencies without exposing internals. */
system.get('/health', async (c) => {
  const checks: Record<string, string> = {
    worker: 'ok',
    auth_config: c.env.FIREBASE_PROJECT_ID ? 'ok' : 'missing',
    signing_secret: c.env.MEDIA_SIGNING_SECRET && c.env.MEDIA_SIGNING_SECRET.length >= 32 ? 'ok' : 'missing',
    push: c.env.FCM_SERVICE_ACCOUNT_JSON ? 'configured' : 'disabled',
    storage: c.env.MEDIA_BUCKET ? 'ok' : 'missing',
    realtime: c.env.USER_HUB ? 'ok' : 'missing',
  };
  let database = 'unconfigured';
  if (c.env.DATABASE_URL) {
    try {
      const row = await c.get('db').one<{ v: string | null }>(
        `SELECT (SELECT max(version) FROM schema_migrations) AS v`);
      database = row?.v ? 'ok' : 'not_migrated';
      checks.schema_version = row?.v ?? 'none';
    } catch {
      database = 'unavailable';
    }
  }
  checks.database = database;
  const healthy = Object.entries(checks).every(([k, v]) => !['missing', 'unavailable', 'unconfigured', 'not_migrated'].includes(v) || k === 'push');
  return c.json({ success: healthy, data: { status: healthy ? 'ok' : 'degraded', checks, environment: c.env.ENVIRONMENT },
    meta: { request_id: c.get('requestId'), timestamp: new Date().toISOString() } }, healthy ? 200 : 503);
});

system.get('/', (c) => ok(c, { name: 'Social Void API', version: 'v1' }));

/**
 * Daily maintenance (Cron Trigger). Runs once a day so the free database can still sleep most of
 * the time — never use this as a keep-alive.
 */
export async function runMaintenance(env: Env, db: Db) {
  await db.query(`DELETE FROM rate_limit_counters WHERE expires_at < now()`);
  await db.query(`DELETE FROM idempotency_keys WHERE created_at < now() - interval '2 days'`);
  await db.query(`DELETE FROM notifications WHERE created_at < now() - interval '120 days' AND read_at IS NOT NULL`);
  await db.query(`UPDATE users SET status = 'active', suspended_until = NULL WHERE status = 'suspended' AND suspended_until < now()`);
  // Abandoned uploads (never completed, or failed validation).
  const stale = await db.query<{ id: string; object_key: string }>(
    `SELECT id, object_key FROM media WHERE (status = 'pending' AND created_at < now() - interval '1 day') OR status = 'failed' LIMIT 500`);
  if (stale.length) {
    await env.MEDIA_BUCKET.delete(stale.map((s) => s.object_key));
    await db.query(`DELETE FROM media WHERE id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid)`, [JSON.stringify(stale.map((s) => s.id))]);
  }
  // Unattached chat/post uploads older than a week (user abandoned the draft).
  const orphans = await db.query<{ id: string; object_key: string }>(
    `SELECT m.id, m.object_key FROM media m
      WHERE m.status = 'ready' AND m.created_at < now() - interval '7 days'
        AND m.purpose IN ('post_image', 'post_video', 'post_gif', 'chat_image', 'chat_video', 'chat_gif', 'chat_file')
        AND NOT EXISTS (SELECT 1 FROM post_media WHERE media_id = m.id)
        AND NOT EXISTS (SELECT 1 FROM message_attachments WHERE media_id = m.id) LIMIT 500`);
  if (orphans.length) {
    await env.MEDIA_BUCKET.delete(orphans.map((s) => s.object_key));
    await db.query(`DELETE FROM media WHERE id IN (SELECT jsonb_array_elements_text($1::jsonb)::uuid)`, [JSON.stringify(orphans.map((s) => s.id))]);
  }
}
