import { Hono } from 'hono';
import { secureHeaders } from 'hono/secure-headers';
import type { AppEnv, Services } from './app-env';
import { createPostgresDb } from './database/db';
import { toErrorResponse } from './middleware/error-handler';
import { createFcmSender } from './services/fcm';
import { verifyFirebaseToken } from './services/firebase-auth';
import { createRealtimePublisher } from './services/realtime';
import { backgroundTasks, drainBackground } from './services/scope';
import { Errors } from './utils/errors';
import { admin } from './modules/admin';
import { blocks } from './modules/blocks';
import { comments } from './modules/comments';
import { conversations } from './modules/conversations';
import { media } from './modules/media';
import { notifications } from './modules/notifications';
import { posts } from './modules/posts';
import { profiles } from './modules/profiles';
import { realtime } from './modules/realtime';
import { reports } from './modules/reports';
import { search } from './modules/search';
import { share } from './modules/share';
import { system } from './modules/system';
import { users } from './modules/users';

export const defaultServices: Services = {
  createDb: (env) => createPostgresDb(env.DATABASE_URL),
  verifyToken: (token, env) => verifyFirebaseToken(token, env.FIREBASE_PROJECT_ID),
  realtime: (env) => createRealtimePublisher(env),
  push: (env) => createFcmSender(env.FCM_SERVICE_ACCOUNT_JSON),
  fetchImpl: (...args) => fetch(...args),
};

export function createApp(services: Services = defaultServices) {
  const app = new Hono<AppEnv>();

  app.use('*', secureHeaders({ crossOriginResourcePolicy: false }));
  app.use('*', async (c, next) => {
    c.set('requestId', crypto.randomUUID());
    c.set('services', services);
    let db: ReturnType<Services['createDb']> | null = null;
    // Lazily connect: requests that never touch the database never open a connection.
    c.set('db', {
      query: (t, p) => (db ??= services.createDb(c.env)).query(t, p),
      one: (t, p) => (db ??= services.createDb(c.env)).one(t, p),
      tx: (fn) => (db ??= services.createDb(c.env)).tx(fn),
      close: async () => { if (db) await db.close(); },
    } as ReturnType<Services['createDb']>);
    try {
      await next();
    } finally {
      const tasks = backgroundTasks(c);
      const finish = drainBackground(tasks).then(() => (db ? db.close() : undefined)).catch(() => undefined);
      try {
        c.executionCtx.waitUntil(finish);
      } catch {
        await finish; // no execution context (tests)
      }
    }
  });

  app.onError((err, c) => toErrorResponse(err, c));
  app.notFound((c) => toErrorResponse(Errors.notFound('This endpoint does not exist.'), c));

  const api = new Hono<AppEnv>();
  for (const module of [system, users, profiles, posts, comments, blocks, reports, conversations, media, notifications, search, realtime, admin]) {
    api.route('/', module);
  }
  app.route('/api/v1', api);
  app.route('/', share);
  return app;
}
