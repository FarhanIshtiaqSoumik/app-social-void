import postgres from 'postgres';

export type Row = Record<string, any>;

/**
 * Minimal database interface used by the whole backend. All queries are parameterised
 * ($1, $2 …) — user input is never concatenated into SQL.
 */
export interface Db {
  query<T = Row>(text: string, params?: unknown[]): Promise<T[]>;
  one<T = Row>(text: string, params?: unknown[]): Promise<T | null>;
  tx<T>(fn: (db: Db) => Promise<T>): Promise<T>;
  close(): Promise<void>;
}

/** Encode a JS array for use as `$n::jsonb` parameter (avoids driver-specific array handling). */
export const jsonArray = (values: unknown[]) => JSON.stringify(values);

type Sql = postgres.Sql<Record<string, never>> | postgres.TransactionSql<Record<string, never>>;

function wrap(sql: Sql, root: postgres.Sql<Record<string, never>> | null): Db {
  const db: Db = {
    async query<T>(text: string, params: unknown[] = []) {
      const rows = await sql.unsafe(text, params as any[]);
      return Array.from(rows) as unknown as T[];
    },
    async one<T>(text: string, params: unknown[] = []) {
      const rows = await db.query<T>(text, params);
      return rows[0] ?? null;
    },
    async tx<T>(fn: (db: Db) => Promise<T>) {
      if (!root) return fn(db); // already inside a transaction
      return (await root.begin(async (tx) => fn(wrap(tx, null)))) as T;
    },
    async close() {
      if (root) await root.end({ timeout: 2 });
    },
  };
  return db;
}

/**
 * Creates a lazily-connected client for a single request. The connection is opened on the first
 * query and closed by the caller (ctx.waitUntil(db.close())).
 */
export function createPostgresDb(databaseUrl: string): Db {
  if (!databaseUrl) throw new Error('DATABASE_URL missing');
  const ssl = /sslmode=disable/.test(databaseUrl) ? false : 'require';
  const sql = postgres(databaseUrl, {
    max: 1,
    prepare: false,
    ssl,
    connect_timeout: 15,
    idle_timeout: 5,
    fetch_types: false,
    onnotice: () => {},
  });
  return wrap(sql, sql);
}
