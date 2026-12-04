/**
 * Server-side request forgery protection for the GIF resolver (PRD §7.7, §13.7).
 * The resolver must never act as an open proxy: only HTTPS, public hostnames, public IPs,
 * bounded redirects, bounded size and bounded time.
 */

function ipv4ToInt(ip: string): number | null {
  const parts = ip.split('.');
  if (parts.length !== 4) return null;
  let n = 0;
  for (const p of parts) {
    if (!/^\d{1,3}$/.test(p)) return null;
    const v = Number(p);
    if (v > 255) return null;
    n = n * 256 + v;
  }
  return n >>> 0;
}

const V4_BLOCKS: [string, number][] = [
  ['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8], ['169.254.0.0', 16], ['172.16.0.0', 12],
  ['192.0.0.0', 24], ['192.0.2.0', 24], ['192.88.99.0', 24], ['192.168.0.0', 16], ['198.18.0.0', 15],
  ['198.51.100.0', 24], ['203.0.113.0', 24], ['224.0.0.0', 4], ['240.0.0.0', 4],
];

export function isPrivateIPv4(ip: string): boolean {
  const n = ipv4ToInt(ip);
  if (n === null) return true;
  return V4_BLOCKS.some(([base, bits]) => {
    const b = ipv4ToInt(base)!;
    const mask = bits === 0 ? 0 : (~0 << (32 - bits)) >>> 0;
    return (n & mask) === (b & mask);
  });
}

export function isPrivateIPv6(ip: string): boolean {
  const v = ip.toLowerCase().replace(/^\[|\]$/g, '');
  if (v === '::' || v === '::1') return true;
  const mapped = /^::ffff:(\d+\.\d+\.\d+\.\d+)$/.exec(v);
  if (mapped) return isPrivateIPv4(mapped[1]);
  return /^(fc|fd|fe8|fe9|fea|feb|ff)/.test(v) || v.startsWith('64:ff9b:') || v.startsWith('2001:db8') || v.startsWith('2001:0db8') || v.startsWith('::');
}

export function isIpLiteral(host: string): boolean {
  return ipv4ToInt(host) !== null || host.includes(':') || /^\[.*\]$/.test(host);
}

/** Static checks that need no network access. */
export function validatePublicHttpsUrl(raw: string): URL | null {
  let u: URL;
  try {
    u = new URL(raw);
  } catch {
    return null;
  }
  if (u.protocol !== 'https:') return null;
  if (u.username || u.password) return null;
  if (u.port && u.port !== '443') return null;
  const host = u.hostname.toLowerCase();
  if (!host || host === 'localhost' || host.endsWith('.localhost') || host.endsWith('.local') || host.endsWith('.internal')) return null;
  if (!host.includes('.')) return null;
  if (isIpLiteral(host)) {
    if (host.includes(':') ? isPrivateIPv6(host) : isPrivateIPv4(host)) return null;
  }
  return u;
}

/** Resolves the hostname through DNS-over-HTTPS and rejects names pointing at private ranges. */
export async function resolvesToPublicIps(host: string, fetchImpl: typeof fetch): Promise<boolean> {
  if (isIpLiteral(host)) return true; // already validated statically
  const lookups = await Promise.all(
    ['A', 'AAAA'].map(async (type) => {
      try {
        const res = await fetchImpl(`https://cloudflare-dns.com/dns-query?name=${encodeURIComponent(host)}&type=${type}`, {
          headers: { accept: 'application/dns-json' },
          signal: AbortSignal.timeout(3000),
        });
        if (!res.ok) return null;
        const json = (await res.json()) as { Answer?: { type: number; data: string }[] };
        return (json.Answer ?? []).filter((a) => a.type === 1 || a.type === 28).map((a) => a.data);
      } catch {
        return null;
      }
    }),
  );
  if (lookups.some((l) => l === null)) return false;
  const ips = lookups.flat() as string[];
  if (ips.length === 0) return false;
  return ips.every((ip) => (ip.includes(':') ? !isPrivateIPv6(ip) : !isPrivateIPv4(ip)));
}

/** Reads at most `maxBytes` from a response body; returns null if the limit is exceeded. */
export async function readLimited(res: Response, maxBytes: number): Promise<Uint8Array | null> {
  const declared = Number(res.headers.get('content-length') ?? '0');
  if (declared > maxBytes) return null;
  if (!res.body) return new Uint8Array();
  const reader = res.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > maxBytes) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const c of chunks) {
    out.set(c, offset);
    offset += c.byteLength;
  }
  return out;
}

/** Fetches a URL with manual, re-validated redirects (max 3) and a timeout. */
export async function safeFetch(raw: string, fetchImpl: typeof fetch, init: RequestInit = {}, checkDns = true): Promise<Response | null> {
  let current = raw;
  for (let hop = 0; hop < 4; hop++) {
    const url = validatePublicHttpsUrl(current);
    if (!url) return null;
    if (checkDns && !(await resolvesToPublicIps(url.hostname, fetchImpl))) return null;
    const res = await fetchImpl(url.toString(), {
      ...init,
      redirect: 'manual',
      signal: AbortSignal.timeout(6000),
      headers: { 'user-agent': 'SocialVoid-GifResolver/1.0', ...(init.headers ?? {}) },
    });
    if (res.status >= 300 && res.status < 400) {
      const loc = res.headers.get('location');
      if (!loc) return null;
      current = new URL(loc, url).toString();
      continue;
    }
    return res;
  }
  return null;
}
