// Applies pending SQL migrations from ./migrations to the database in DATABASE_URL.
// - Each migration runs inside a transaction and is recorded in schema_migrations.
// - Files ending in .down.sql are rollback scripts and are never applied automatically.
// - Never drops or recreates the database.
import postgres from 'postgres';
import { readdir, readFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const url = process.env.DATABASE_URL;
if (!url) {
  console.error('DATABASE_URL is not set. Skipping migrations.');
  process.exit(process.env.REQUIRE_DATABASE === '1' ? 1 : 0);
}

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'migrations');
const files = (await readdir(dir)).filter((f) => f.endsWith('.sql') && !f.endsWith('.down.sql')).sort();

const ssl = /sslmode=disable/.test(url) ? false : 'require';
const sql = postgres(url, { ssl, max: 1, connect_timeout: 60, idle_timeout: 5, prepare: false, onnotice: () => {} });

async function connectWithRetry(attempts = 8) {
  for (let i = 1; i <= attempts; i++) {
    try {
      await sql`select 1`;
      return;
    } catch (err) {
      const wait = Math.min(30, 2 ** i);
      console.log(`Database not reachable yet (attempt ${i}/${attempts}): ${err.message}. Retrying in ${wait}s (it may be waking up).`);
      if (i === attempts) throw err;
      await new Promise((r) => setTimeout(r, wait * 1000));
    }
  }
}

try {
  await connectWithRetry();
  await sql`CREATE TABLE IF NOT EXISTS schema_migrations (
    version text PRIMARY KEY,
    checksum text NOT NULL,
    applied_at timestamptz NOT NULL DEFAULT now()
  )`;
  const applied = new Map((await sql`SELECT version, checksum FROM schema_migrations`).map((r) => [r.version, r.checksum]));
  let count = 0;
  for (const file of files) {
    const body = await readFile(path.join(dir, file), 'utf8');
    const checksum = createHash('sha256').update(body).digest('hex');
    if (applied.has(file)) {
      if (applied.get(file) !== checksum) {
        console.warn(`WARNING: ${file} was modified after being applied. Create a new migration instead of editing old ones.`);
      }
      continue;
    }
    console.log(`Applying ${file} ...`);
    await sql.begin(async (tx) => {
      await tx.unsafe(body);
      await tx`INSERT INTO schema_migrations (version, checksum) VALUES (${file}, ${checksum})`;
    });
    count++;
  }
  console.log(count === 0 ? 'Database is up to date.' : `Applied ${count} migration(s).`);
} catch (err) {
  console.error('Migration failed:', err.message);
  process.exitCode = 1;
} finally {
  await sql.end({ timeout: 5 });
}
