import { createApp } from './app';
import type { Env } from './env';
import { createPostgresDb } from './database/db';
import { runMaintenance } from './modules/system';

export { UserHub } from './realtime/user-hub';

const app = createApp();

export default {
  fetch: app.fetch,
  async scheduled(_controller: ScheduledController, env: Env, ctx: ExecutionContext) {
    if (!env.DATABASE_URL) return;
    const db = createPostgresDb(env.DATABASE_URL);
    ctx.waitUntil(runMaintenance(env, db).catch((e) => console.log(JSON.stringify({ level: 'error', job: 'maintenance', error: String(e?.code ?? e?.name) }))).finally(() => db.close()));
  },
} satisfies ExportedHandler<Env>;
