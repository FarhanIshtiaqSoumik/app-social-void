/** HMAC-SHA256 helpers for signed media URLs, upload tokens and opaque pagination cursors. */
const encoder = new TextEncoder();
const keyCache = new Map<string, Promise<CryptoKey>>();

function key(secret: string): Promise<CryptoKey> {
  let k = keyCache.get(secret);
  if (!k) {
    k = crypto.subtle.importKey('raw', encoder.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']);
    keyCache.set(secret, k);
  }
  return k;
}

export function base64url(bytes: ArrayBuffer | Uint8Array): string {
  const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = '';
  for (let i = 0; i < arr.length; i++) s += String.fromCharCode(arr[i]);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64url(s: string): Uint8Array {
  const b64 = s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4);
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export async function sign(secret: string, message: string): Promise<string> {
  const sig = await crypto.subtle.sign('HMAC', await key(secret), encoder.encode(message));
  return base64url(sig).slice(0, 43);
}

export async function verify(secret: string, message: string, signature: string): Promise<boolean> {
  const expected = await sign(secret, message);
  if (expected.length !== signature.length) return false;
  let diff = 0;
  for (let i = 0; i < expected.length; i++) diff |= expected.charCodeAt(i) ^ signature.charCodeAt(i);
  return diff === 0;
}

/** Opaque, tamper-proof pagination cursor. */
export async function encodeCursor(secret: string, values: (string | number)[]): Promise<string> {
  const payload = base64url(encoder.encode(JSON.stringify(values)));
  return `${payload}.${(await sign(secret, 'cursor:' + payload)).slice(0, 16)}`;
}

export async function decodeCursor(secret: string, cursor: string | undefined | null): Promise<(string | number)[] | null> {
  if (!cursor) return null;
  const [payload, sig] = cursor.split('.');
  if (!payload || !sig) return null;
  const expected = (await sign(secret, 'cursor:' + payload)).slice(0, 16);
  if (expected !== sig) return null;
  try {
    const parsed = JSON.parse(new TextDecoder().decode(fromBase64url(payload)));
    return Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

export async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', encoder.encode(input));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
}
