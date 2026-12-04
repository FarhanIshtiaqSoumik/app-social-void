import { PGlite } from '@electric-sql/pglite';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Services } from '../src/app-env';
import { createApp } from '../src/app';
import type { Db } from '../src/database/db';
import type { Env } from '../src/env';
import type { FirebaseClaims } from '../src/services/firebase-auth';
import type { PushMessage } from '../src/services/fcm';
import type { RealtimeEvent } from '../src/services/realtime';

type Q = Pick<PGlite, 'query'>;

function wrap(pg: Q, root: PGlite | null): Db {
  const db: Db = {
    async query<T>(text: string, params: unknown[] = []) {
      const res = await pg.query(text, params as any[]);
      return res.rows as T[];
    },
    async one<T>(text: string, params: unknown[] = []) {
      return ((await db.query<T>(text, params))[0] ?? null) as T | null;
    },
    async tx<T>(fn: (db: Db) => Promise<T>) {
      if (!root) return fn(db);
      return root.transaction(async (tx) => fn(wrap(tx as unknown as Q, null)));
    },
    async close() {},
  };
  return db;
}

/** Minimal in-memory R2 bucket. */
export class MemoryBucket {
  objects = new Map<string, { data: Uint8Array; contentType?: string }>();
  async put(key: string, value: ReadableStream | Uint8Array | ArrayBuffer | string, opts?: { httpMetadata?: { contentType?: string } }) {
    let data: Uint8Array;
    if (value instanceof Uint8Array) data = value;
    else if (typeof value === 'string') data = new TextEncoder().encode(value);
    else if (value instanceof ArrayBuffer) data = new Uint8Array(value);
    else data = new Uint8Array(await new Response(value).arrayBuffer());
    this.objects.set(key, { data, contentType: opts?.httpMetadata?.contentType });
    return { key, size: data.byteLength };
  }
  async get(key: string, opts?: { range?: { offset?: number; length?: number; suffix?: number } }) {
    const o = this.objects.get(key);
    if (!o) return null;
    let slice = o.data;
    const r = opts?.range;
    if (r) {
      const start = r.suffix !== undefined ? o.data.byteLength - r.suffix : r.offset ?? 0;
      const end = r.length !== undefined ? start + r.length : o.data.byteLength;
      slice = o.data.slice(start, end);
    }
    return {
      size: o.data.byteLength,
      etag: 'e', httpEtag: '"e"', range: r,
      body: new Response(slice).body,
      arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
    };
  }
  async delete(keys: string | string[]) {
    for (const k of Array.isArray(keys) ? keys : [keys]) this.objects.delete(k);
  }
}

export interface Harness {
  pg: PGlite;
  db: Db;
  bucket: MemoryBucket;
  events: { userId: string; event: RealtimeEvent }[];
  pushes: { token: string; message: PushMessage }[];
  viewing: Map<string, string>;
  request(path: string, init?: { method?: string; body?: unknown; token?: string; device?: string; headers?: Record<string, string> }): Promise<{ status: number; json: any; headers: Headers }>;
  signUp(name: string, opts?: { email?: string }): Promise<{ token: string; id: string; username: string }>;
}

export const env = (bucket: MemoryBucket): Env => ({
  MEDIA_BUCKET: bucket as unknown as R2Bucket,
  USER_HUB: {} as DurableObjectNamespace,
  ENVIRONMENT: 'test',
  FIREBASE_PROJECT_ID: 'social-void-test',
  ADMIN_EMAILS: 'admin@example.com',
  PUBLIC_BASE_URL: 'https://api.test',
  DATABASE_URL: 'pglite://memory',
  MEDIA_SIGNING_SECRET: 'test-secret-that-is-long-enough-1234567890',
  FCM_SERVICE_ACCOUNT_JSON: undefined,
});

const DEVICE = '11111111-1111-4111-8111-111111111111';

export async function createHarness(): Promise<Harness> {
  const pg = new PGlite();
  await pg.exec(readFileSync(join(__dirname, '..', 'migrations', '0001_initial_schema.sql'), 'utf8'));
  await pg.exec(`CREATE TABLE IF NOT EXISTS schema_migrations (version text PRIMARY KEY, checksum text, applied_at timestamptz DEFAULT now());
                 INSERT INTO schema_migrations (version, checksum) VALUES ('0001', 'x') ON CONFLICT DO NOTHING;`);
  const db = wrap(pg, pg);
  const bucket = new MemoryBucket();
  const events: Harness['events'] = [];
  const pushes: Harness['pushes'] = [];
  const viewing = new Map<string, string>();
  const tokens = new Map<string, FirebaseClaims>();
  const services: Services = {
    createDb: () => db,
    async verifyToken(token) {
      const claims = tokens.get(token);
      if (!claims) throw Object.assign(new Error('bad'), {});
      return claims;
    },
    realtime: () => ({
      async publish(userId, event) {
        events.push({ userId, event });
        return { connections: viewing.has(userId) ? 1 : 0, viewingConversationId: viewing.get(userId) ?? null };
      },
      async disconnectAll() {},
    }),
    push: () => ({
      enabled: true,
      async send(token, message) {
        pushes.push({ token, message });
        return 'ok';
      },
    }),
    fetchImpl: (async () => new Response('blocked in tests', { status: 599 })) as typeof fetch,
  };
  const app = createApp(services);
  const e = env(bucket);
  let n = 0;

  const request: Harness['request'] = async (path, init = {}) => {
    const headers: Record<string, string> = { 'x-device-id': init.device ?? DEVICE, ...(init.headers ?? {}) };
    if (init.token) headers.authorization = `Bearer ${init.token}`;
    let body: BodyInit | undefined;
    if (init.body instanceof Uint8Array) body = init.body;
    else if (init.body !== undefined) {
      headers['content-type'] = 'application/json';
      body = JSON.stringify(init.body);
    }
    const res = await app.request(`https://api.test${path}`, { method: init.method ?? 'GET', headers, body }, e);
    const text = await res.text();
    let json: any = null;
    try { json = JSON.parse(text); } catch { json = text; }
    return { status: res.status, json, headers: res.headers };
  };

  return {
    pg, db, bucket, events, pushes, viewing, request,
    async signUp(name, opts = {}) {
      n++;
      const token = `token-${name}-${n}`;
      tokens.set(token, {
        uid: `uid-${name}-${n}`, email: opts.email ?? `${name}${n}@example.com`, emailVerified: true,
        signInProvider: 'password', identities: { email: [`${name}${n}@example.com`] },
        authTime: Math.floor(Date.now() / 1000) - 10, issuedAt: Math.floor(Date.now() / 1000),
      });
      const res = await request('/api/v1/users/me/register', { method: 'POST', token, body: { username: `${name}${n}`, display_name: name } });
      if (res.status >= 300) throw new Error(`signUp failed ${res.status} ${JSON.stringify(res.json)}`);
      return { token, id: res.json.data.account.id, username: `${name}${n}` };
    },
  };
}
