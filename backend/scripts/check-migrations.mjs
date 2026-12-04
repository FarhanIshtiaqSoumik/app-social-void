// Validates that every migration applies cleanly on a fresh PostgreSQL (PGlite, in-memory)
// and that each rollback script fully reverses its migration.
import { PGlite } from '@electric-sql/pglite';
import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'migrations');
const all = (await readdir(dir)).sort();
const ups = all.filter((f) => f.endsWith('.sql') && !f.endsWith('.down.sql'));
const db = new PGlite();
for (const f of ups) {
  await db.exec(await readFile(path.join(dir, f), 'utf8'));
  console.log(`✓ ${f} applies`);
}
for (const f of [...ups].reverse()) {
  const down = f.replace(/\.sql$/, '.down.sql');
  if (!all.includes(down)) throw new Error(`Missing rollback script ${down}`);
  await db.exec(await readFile(path.join(dir, down), 'utf8'));
  console.log(`✓ ${down} rolls back`);
}
const left = await db.query(`SELECT tablename FROM pg_tables WHERE schemaname = 'public'`);
if (left.rows.length) throw new Error('Tables left after rollback: ' + left.rows.map((r) => r.tablename).join(', '));
for (const f of ups) await db.exec(await readFile(path.join(dir, f), 'utf8'));
console.log('✓ migrations re-apply after rollback');
await db.close();
