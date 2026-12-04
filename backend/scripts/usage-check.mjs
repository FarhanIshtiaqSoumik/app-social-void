// Daily free-tier usage check (PRD §20/§23): compares yesterday's Cloudflare usage and the current
// database/storage size with the free-plan limits and raises alerts at 70 %, 85 % and 95 %.
// Runs from GitHub Actions right after the Worker's daily maintenance cron, so it does not wake the
// sleeping database at an extra time (no keep-alive behaviour).
//
// Env: CLOUDFLARE_API_TOKEN (needs "Account Analytics: Read"), CLOUDFLARE_ACCOUNT_ID, DATABASE_URL, TARGET.
import postgres from 'postgres';
import { appendFile } from 'node:fs/promises';

const LIMITS = {
  workerRequests: Number(process.env.LIMIT_WORKER_REQUESTS ?? 100_000), // per day
  doRequests: Number(process.env.LIMIT_DO_REQUESTS ?? 100_000), // per day
  r2Bytes: Number(process.env.LIMIT_R2_BYTES ?? 10 * 1024 ** 3),
  dbBytes: Number(process.env.LIMIT_DB_BYTES ?? 5 * 1024 ** 3),
  dbConnections: Number(process.env.LIMIT_DB_CONNECTIONS ?? 20),
};
const LEVELS = [
  [95, 'CRITICAL'],
  [85, 'HIGH'],
  [70, 'WARNING'],
];

const target = process.env.TARGET ?? 'production';
const rows = [];
const notes = [];

function record(name, used, limit, unit = '') {
  if (used == null) return;
  const pct = limit > 0 ? (used / limit) * 100 : 0;
  const level = LEVELS.find(([t]) => pct >= t)?.[1] ?? 'OK';
  rows.push({ name, used, limit, pct, level, unit });
}

const fmt = (n, unit) => (unit === 'bytes' ? `${(n / 1024 ** 3).toFixed(2)} GB` : Math.round(n).toLocaleString('en-US'));

async function cloudflare() {
  const token = process.env.CLOUDFLARE_API_TOKEN;
  const account = process.env.CLOUDFLARE_ACCOUNT_ID;
  if (!token || !account) return notes.push('Cloudflare token/account not set — skipped Cloudflare usage.');
  const day = new Date(Date.now() - 86_400_000).toISOString().slice(0, 10); // yesterday (UTC day = quota window)
  const query = `query($a: String!, $d: Date!) {
    viewer { accounts(filter: { accountTag: $a }) {
      workers: workersInvocationsAdaptive(limit: 1000, filter: { date: $d }) { sum { requests } }
      dos: durableObjectsInvocationsAdaptiveGroups(limit: 1000, filter: { date: $d }) { sum { requests } }
      r2: r2StorageAdaptiveGroups(limit: 100, filter: { date: $d }) { max { payloadSize metadataSize } dimensions { bucketName } }
    } }
  }`;
  const res = await fetch('https://api.cloudflare.com/client/v4/graphql', {
    method: 'POST',
    headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' },
    body: JSON.stringify({ query, variables: { a: account, d: day } }),
  });
  const body = await res.json().catch(() => ({}));
  if (!res.ok || body.errors?.length) {
    const msg = body.errors?.map((e) => e.message).join('; ') ?? `HTTP ${res.status}`;
    return notes.push(`Cloudflare analytics unavailable (${msg}). Give the API token "Account Analytics: Read" to enable these checks.`);
  }
  const acc = body.data?.viewer?.accounts?.[0];
  if (!acc) return notes.push('Cloudflare returned no data for this account.');
  const sum = (list) => (list ?? []).reduce((n, g) => n + (g.sum?.requests ?? 0), 0);
  record(`Worker requests (${day}, whole account)`, sum(acc.workers), LIMITS.workerRequests);
  record(`Durable Object requests (${day})`, sum(acc.dos), LIMITS.doRequests);
  const bytes = (acc.r2 ?? []).reduce((n, g) => n + (g.max?.payloadSize ?? 0) + (g.max?.metadataSize ?? 0), 0);
  record('R2 storage (all buckets)', bytes, LIMITS.r2Bytes, 'bytes');
}

async function database() {
  const url = process.env.DATABASE_URL;
  if (!url) return notes.push('DATABASE_URL not set — skipped database checks.');
  const sql = postgres(url, { ssl: /sslmode=disable/.test(url) ? false : 'require', max: 1, connect_timeout: 90, idle_timeout: 5, prepare: false });
  try {
    const [{ size }] = await sql`select pg_database_size(current_database())::bigint as size`;
    const [{ conns }] = await sql`select count(*)::int as conns from pg_stat_activity where datname = current_database()`;
    record('Database size', Number(size), LIMITS.dbBytes, 'bytes');
    record('Database connections (now)', conns, LIMITS.dbConnections);
  } catch (e) {
    notes.push(`Database check failed: ${e.message}`);
  } finally {
    await sql.end({ timeout: 5 });
  }
}

await cloudflare();
await database();

const lines = [
  `### Free-tier usage — \`${target}\``,
  '',
  '| Resource | Used | Limit | % | Status |',
  '|---|---:|---:|---:|---|',
  ...rows.map((r) => `| ${r.name} | ${fmt(r.used, r.unit)} | ${fmt(r.limit, r.unit)} | ${r.pct.toFixed(1)}% | ${r.level} |`),
  '',
  ...notes.map((n) => `> ${n}`),
];
console.log(lines.join('\n'));
if (process.env.GITHUB_STEP_SUMMARY) await appendFile(process.env.GITHUB_STEP_SUMMARY, lines.join('\n') + '\n');

const alerts = rows.filter((r) => r.level !== 'OK');
for (const r of alerts) {
  console.log(`::error title=${r.level}: ${r.name} at ${r.pct.toFixed(0)}%::${target}: ${fmt(r.used, r.unit)} of ${fmt(r.limit, r.unit)} used. See documentation/OPERATIONS.md for what to do.`);
}
for (const n of notes) console.log(`::warning::${n}`);
// A failed run makes GitHub email/notify the repository owner — that is the alert channel.
process.exit(alerts.length ? 1 : 0);
