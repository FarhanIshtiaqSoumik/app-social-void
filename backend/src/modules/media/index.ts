import { Hono } from 'hono';
import { z } from 'zod';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { enforceRateLimit } from '../../middleware/rate-limit';
import { param, parseBody, parseQuery } from '../../middleware/validation';
import { MEDIA_POLICIES, MEDIA_URL_TTL, type MediaPurpose } from '../../config';
import type { Db } from '../../database/db';
import { isTrustedGifUrl } from '../../services/gif';
import { iso } from '../../services/presenter';
import { me, scope, type Scope } from '../../services/scope';
import { sign, verify } from '../../services/signing';
import { readLimited, safeFetch, validatePublicHttpsUrl } from '../../services/url-safety';
import { ApiError, Errors } from '../../utils/errors';
import { ok } from '../../utils/response';

export const media = new Hono<AppEnv>();

const PURPOSES = Object.keys(MEDIA_POLICIES) as [MediaPurpose, ...MediaPurpose[]];

const intentSchema = z.object({
  purpose: z.enum(PURPOSES),
  mime_type: z.string().min(3).max(120).transform((s) => s.toLowerCase().split(';')[0].trim()),
  size_bytes: z.number().int().min(1),
  filename: z.string().max(255).optional(),
  width: z.number().int().min(1).max(20000).optional(),
  height: z.number().int().min(1).max(20000).optional(),
  duration_ms: z.number().int().min(0).max(24 * 3600_000).optional(),
});

function sanitizeFilename(name: string | undefined): string | null {
  if (!name) return null;
  const cleaned = name.replace(/[\\/\u0000-\u001f"<>|:*?]/g, '_').replace(/^\.+/, '').trim().slice(0, 200);
  return cleaned || null;
}

/** Step 1 of the upload lifecycle: server validation + an unguessable key + a short-lived signed upload URL. */
media.post('/media/upload-intent', authenticate(), async (c) => {
  const user = me(c);
  const body = await parseBody(c, intentSchema);
  const policy = MEDIA_POLICIES[body.purpose];
  if (!policy.mimeTypes.includes(body.mime_type)) throw new ApiError(415, 'MEDIA_UNSUPPORTED', 'This file type is not supported here.');
  if (body.size_bytes > policy.maxBytes) {
    throw new ApiError(413, 'MEDIA_TOO_LARGE', `This file is too large. The limit is ${Math.round(policy.maxBytes / 1024 / 1024)} MB.`, {
      details: { max_bytes: policy.maxBytes },
    });
  }
  await enforceRateLimit(c, 'upload');
  const s = scope(c);
  const objectId = crypto.randomUUID();
  const key = `${policy.access}/${body.purpose}/${user.id}/${objectId}`;
  const row = await s.db.one<{ id: string }>(
    `INSERT INTO media (owner_id, object_key, purpose, access_class, mime_type, declared_size, width, height, duration_ms, original_filename)
     VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) RETURNING id`,
    [user.id, key, body.purpose, policy.access, body.mime_type, body.size_bytes, body.width ?? null, body.height ?? null,
      body.duration_ms ?? null, sanitizeFilename(body.filename)],
  );
  const exp = Math.floor(Date.now() / 1000) + MEDIA_URL_TTL.uploadSeconds;
  const sig = await sign(s.env.MEDIA_SIGNING_SECRET, `upload:${row!.id}:${exp}`);
  return ok(c, {
    media_id: row!.id,
    upload_url: `${s.baseUrl}/api/v1/media/${row!.id}/upload?exp=${exp}&sig=${sig}`,
    method: 'PUT',
    headers: { 'Content-Type': body.mime_type },
    expires_at: new Date(exp * 1000).toISOString(),
    max_bytes: policy.maxBytes,
  }, 201);
});

/** Step 2: the client PUTs the bytes to the signed URL; the Worker streams them into R2. */
media.put('/media/:id/upload', async (c) => {
  const id = param(c, 'id');
  const q = parseQuery(c, z.object({ exp: z.coerce.number().int(), sig: z.string().min(10).max(64) }));
  const s = scope(c);
  if (q.exp < Date.now() / 1000) throw new ApiError(403, 'UPLOAD_FAILED', 'The upload link expired. Please try again.', { retryable: true });
  if (!(await verify(s.env.MEDIA_SIGNING_SECRET, `upload:${id}:${q.exp}`, q.sig))) throw Errors.forbidden();
  const m = await s.db.one<{ object_key: string; mime_type: string; declared_size: number; status: string; purpose: MediaPurpose }>(
    `SELECT object_key, mime_type, declared_size, status, purpose FROM media WHERE id = $1`, [id]);
  if (!m || m.status !== 'pending') throw Errors.notFound();
  const length = Number(c.req.header('content-length') ?? '-1');
  const policy = MEDIA_POLICIES[m.purpose];
  if (!Number.isFinite(length) || length <= 0) throw Errors.validation('Content-Length is required.');
  if (length > policy.maxBytes || length > m.declared_size + 1024) throw new ApiError(413, 'MEDIA_TOO_LARGE', 'This file is larger than declared.');
  const contentType = (c.req.header('content-type') ?? '').toLowerCase().split(';')[0].trim();
  if (contentType !== m.mime_type) throw new ApiError(415, 'MEDIA_UNSUPPORTED', 'The file type does not match the upload request.');
  const body = c.req.raw.body;
  if (!body) throw Errors.validation('Empty upload.');
  const { readable, writable } = new FixedLengthStream(length);
  const pipe = body.pipeTo(writable);
  await s.env.MEDIA_BUCKET.put(m.object_key, readable, { httpMetadata: { contentType: m.mime_type } });
  await pipe;
  return ok(c, { uploaded: true, size_bytes: length });
});

function startsWith(bytes: Uint8Array, sig: number[], offset = 0) {
  return sig.every((b, i) => bytes[offset + i] === b);
}

/** Validates the real file signature instead of trusting the extension or declared type (PRD §12.3). */
export function signatureMatches(mime: string, head: Uint8Array): boolean {
  const ascii = (o: number, n: number) => String.fromCharCode(...head.slice(o, o + n));
  switch (mime) {
    case 'image/jpeg': return startsWith(head, [0xff, 0xd8, 0xff]);
    case 'image/png': return startsWith(head, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    case 'image/gif': return ascii(0, 4) === 'GIF8';
    case 'image/webp': return ascii(0, 4) === 'RIFF' && ascii(8, 4) === 'WEBP';
    case 'video/mp4': case 'video/quicktime': case 'video/3gpp': case 'audio/mp4': return ascii(4, 4) === 'ftyp';
    case 'video/webm': return startsWith(head, [0x1a, 0x45, 0xdf, 0xa3]);
    case 'application/pdf': return ascii(0, 5) === '%PDF-';
    case 'application/zip':
    case 'application/vnd.openxmlformats-officedocument.wordprocessingml.document':
    case 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet':
    case 'application/vnd.openxmlformats-officedocument.presentationml.presentation':
      return startsWith(head, [0x50, 0x4b, 0x03, 0x04]) || startsWith(head, [0x50, 0x4b, 0x05, 0x06]);
    case 'application/msword': case 'application/vnd.ms-excel': case 'application/vnd.ms-powerpoint':
      return startsWith(head, [0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1]);
    case 'audio/mpeg': return ascii(0, 3) === 'ID3' || (head[0] === 0xff && (head[1] & 0xe0) === 0xe0);
    case 'audio/ogg': return ascii(0, 4) === 'OggS';
    case 'text/plain': case 'text/csv': case 'application/json':
      // Text must not contain NUL bytes or start like an executable.
      return !head.includes(0) && ascii(0, 2) !== 'MZ' && ascii(1, 3) !== 'ELF';
    default: return false;
  }
}

/** Step 3: verify the object exists, matches the declared size and has a valid signature. */
media.post('/media/:id/complete', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const body = await parseBody(c, z.object({
    thumbnail_media_id: z.string().uuid().nullable().optional(),
    width: z.number().int().min(1).max(20000).optional(),
    height: z.number().int().min(1).max(20000).optional(),
    duration_ms: z.number().int().min(0).optional(),
  }));
  const s = scope(c);
  const m = await s.db.one<any>(`SELECT * FROM media WHERE id = $1`, [id]);
  if (!m) throw Errors.notFound();
  if (m.owner_id !== user.id) throw Errors.forbidden();
  if (m.status === 'ready') return ok(c, await mediaView(s, m));
  if (m.status !== 'pending') throw new ApiError(400, 'UPLOAD_FAILED', 'This upload failed. Please upload the file again.');
  const head = await s.env.MEDIA_BUCKET.get(m.object_key, { range: { offset: 0, length: 64 } });
  if (!head) throw new ApiError(409, 'UPLOAD_FAILED', 'The upload has not finished yet.', { retryable: true });
  const bytes = new Uint8Array(await head.arrayBuffer());
  const size = head.size;
  const policy = MEDIA_POLICIES[m.purpose as MediaPurpose];
  if (size > policy.maxBytes || !signatureMatches(m.mime_type, bytes)) {
    await s.env.MEDIA_BUCKET.delete(m.object_key);
    await s.db.query(`UPDATE media SET status = 'failed' WHERE id = $1`, [id]);
    throw new ApiError(415, 'MEDIA_UNSUPPORTED', 'This file is not a valid ' + m.mime_type + ' file.');
  }
  let thumb: string | null = null;
  if (body.thumbnail_media_id) {
    const t = await s.db.one(`SELECT 1 FROM media WHERE id = $1 AND owner_id = $2 AND purpose = 'thumbnail' AND status = 'ready'`, [body.thumbnail_media_id, user.id]);
    if (!t) throw Errors.validation('The thumbnail is not available.');
    thumb = body.thumbnail_media_id;
  }
  const updated = await s.db.one<any>(
    `UPDATE media SET status = 'ready', size_bytes = $2, completed_at = now(), thumbnail_media_id = COALESCE($3, thumbnail_media_id),
            width = COALESCE($4, width), height = COALESCE($5, height), duration_ms = COALESCE($6, duration_ms)
      WHERE id = $1 RETURNING *`,
    [id, size, thumb, body.width ?? null, body.height ?? null, body.duration_ms ?? null],
  );
  return ok(c, await mediaView(s, updated));
});

async function mediaView(s: Scope, m: any) {
  return {
    ...(await s.presenter.media(m)),
    purpose: m.purpose,
    status: m.status,
    created_at: iso(m.created_at),
  };
}

/** Server-side authorisation for reading a media object. */
export async function canAccessMedia(db: Db, viewerId: string, mediaId: string): Promise<any | null> {
  const m = await db.one<any>(`SELECT * FROM media WHERE id = $1 AND status = 'ready'`, [mediaId]);
  if (!m) return null;
  if (m.owner_id === viewerId) return m;
  const parentIds = [m.id];
  const parent = await db.query<{ id: string }>(`SELECT id FROM media WHERE thumbnail_media_id = $1`, [m.id]);
  parentIds.push(...parent.map((p) => p.id));
  const ids = JSON.stringify(parentIds);
  const allowed = await db.one<{ ok: boolean }>(
    `SELECT (
       EXISTS (SELECT 1 FROM profiles pr JOIN users u ON u.id = pr.user_id
                WHERE (pr.avatar_media_id = $2::uuid OR pr.banner_media_id = $2::uuid) AND u.status = 'active'
                  AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.blocker_id = u.id AND b.blocked_id = $1))
       OR EXISTS (SELECT 1 FROM post_media pm JOIN posts p ON p.id = pm.post_id JOIN users au ON au.id = p.author_id JOIN profiles ap ON ap.user_id = p.author_id
                   WHERE pm.media_id IN (SELECT jsonb_array_elements_text($3::jsonb)::uuid) AND p.status = 'active' AND au.status = 'active'
                     AND NOT EXISTS (SELECT 1 FROM blocks bl WHERE (bl.blocker_id = $1 AND bl.blocked_id = p.author_id) OR (bl.blocker_id = p.author_id AND bl.blocked_id = $1))
                     AND ((p.visibility = 'public' AND NOT ap.is_private)
                          OR (p.visibility IN ('public', 'followers') AND EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = $1 AND f.following_id = p.author_id AND f.status = 'accepted'))))
       OR EXISTS (SELECT 1 FROM message_attachments ma JOIN messages msg ON msg.id = ma.message_id
                    JOIN conversation_members cm ON cm.conversation_id = msg.conversation_id AND cm.user_id = $1
                   WHERE ma.media_id IN (SELECT jsonb_array_elements_text($3::jsonb)::uuid) AND msg.status = 'active')
     ) AS ok`,
    [viewerId, m.id, ids],
  );
  return allowed?.ok ? m : null;
}

media.get('/media/:id', authenticate(), async (c) => {
  const s = scope(c);
  const m = await canAccessMedia(s.db, me(c).id, param(c, 'id'));
  if (!m) throw Errors.notFound();
  return ok(c, await mediaView(s, m));
});

media.get('/media/:id/download', authenticate(), async (c) => {
  const s = scope(c);
  const m = await canAccessMedia(s.db, me(c).id, param(c, 'id'));
  if (!m) throw Errors.notFound();
  const ttl = m.access_class === 'public' ? MEDIA_URL_TTL.publicSeconds : 15 * 60;
  const exp = Math.floor(Date.now() / 1000) + ttl;
  const sig = await sign(s.env.MEDIA_SIGNING_SECRET, `content:${m.id}:${exp}`);
  return ok(c, {
    url: `${s.baseUrl}/api/v1/media/${m.id}/content?exp=${exp}&sig=${sig}&download=1`,
    expires_at: new Date(exp * 1000).toISOString(),
    filename: m.original_filename,
    mime_type: m.mime_type,
    size_bytes: m.size_bytes,
  });
});

/** Streams an object to holders of a valid, unexpired signed URL. Supports Range for video seeking. */
media.get('/media/:id/content', async (c) => {
  const id = param(c, 'id');
  const q = parseQuery(c, z.object({ exp: z.coerce.number().int(), sig: z.string().min(10).max(64), download: z.string().optional() }));
  const s = scope(c);
  if (q.exp < Date.now() / 1000) throw new ApiError(403, 'DOWNLOAD_FAILED', 'This link expired.', { details: { reason: 'expired' } });
  if (!(await verify(s.env.MEDIA_SIGNING_SECRET, `content:${id}:${q.exp}`, q.sig))) throw Errors.forbidden();
  const m = await s.db.one<any>(`SELECT object_key, mime_type, access_class, original_filename, purpose FROM media WHERE id = $1 AND status = 'ready'`, [id]);
  if (!m) throw Errors.notFound();
  const rangeHeader = c.req.header('range');
  let range: R2Range | undefined;
  const match = rangeHeader ? /^bytes=(\d*)-(\d*)$/.exec(rangeHeader) : null;
  if (match && (match[1] || match[2])) {
    if (match[1]) {
      const offset = Number(match[1]);
      range = match[2] ? { offset, length: Number(match[2]) - offset + 1 } : { offset };
    } else {
      range = { suffix: Number(match[2]) };
    }
  }
  const obj = await s.env.MEDIA_BUCKET.get(m.object_key, range ? { range } : undefined);
  if (!obj) throw Errors.notFound();
  const headers = new Headers();
  headers.set('content-type', m.mime_type);
  headers.set('x-content-type-options', 'nosniff');
  headers.set('cache-control', m.access_class === 'public' ? 'private, max-age=86400' : 'private, max-age=3600');
  headers.set('accept-ranges', 'bytes');
  headers.set('content-security-policy', "default-src 'none'; sandbox");
  if (q.download || m.purpose === 'chat_file') {
    const name = (m.original_filename ?? 'file').replace(/[^\w.\- ]/g, '_');
    headers.set('content-disposition', `attachment; filename="${name}"`);
  }
  if (obj.etag) headers.set('etag', obj.httpEtag);
  const bodyObj = obj as R2ObjectBody;
  if (range && obj.range) {
    const r = obj.range as { offset?: number; length?: number; suffix?: number };
    const start = r.offset ?? (r.suffix !== undefined ? obj.size - r.suffix : 0);
    const len = r.length ?? (obj.size - start);
    headers.set('content-range', `bytes ${start}-${start + len - 1}/${obj.size}`);
    headers.set('content-length', String(len));
    return new Response(bodyObj.body, { status: 206, headers });
  }
  headers.set('content-length', String(obj.size));
  return new Response(bodyObj.body, { status: 200, headers });
});

media.delete('/media/:id', authenticate(), async (c) => {
  const user = me(c);
  const id = param(c, 'id');
  const s = scope(c);
  const m = await s.db.one<any>(
    `SELECT m.object_key, m.owner_id,
            EXISTS (SELECT 1 FROM post_media WHERE media_id = m.id) OR EXISTS (SELECT 1 FROM message_attachments WHERE media_id = m.id) AS attached
       FROM media m WHERE m.id = $1`, [id]);
  if (!m) throw Errors.notFound();
  if (m.owner_id !== user.id) throw Errors.forbidden();
  if (m.attached) throw Errors.conflict('Delete the post or message that uses this file instead.');
  await s.db.query(`UPDATE profiles SET avatar_media_id = CASE WHEN avatar_media_id = $1 THEN NULL ELSE avatar_media_id END,
                           banner_media_id = CASE WHEN banner_media_id = $1 THEN NULL ELSE banner_media_id END WHERE user_id = $2`, [id, user.id]);
  await s.db.query(`DELETE FROM media WHERE id = $1`, [id]);
  s.background(s.env.MEDIA_BUCKET.delete(m.object_key));
  return ok(c, { deleted: true });
});

// ------------------------------------------------------------------------------------------------
// GIF resolver
// ------------------------------------------------------------------------------------------------

async function verifyGifUrl(s: Scope, fetchImpl: typeof fetch, url: string): Promise<boolean> {
  const res = await safeFetch(url, fetchImpl, { headers: { range: 'bytes=0-15' } }, false);
  if (!res || (res.status !== 200 && res.status !== 206)) return false;
  const bytes = await readLimited(res, 10 * 1024 * 1024);
  return !!bytes && signatureMatches('image/gif', bytes.slice(0, 16));
}

media.post('/media/resolve-gif', authenticate(), async (c) => {
  const user = me(c);
  const body = await parseBody(c, z.object({ url: z.string().max(2000), context: z.enum(['post', 'chat']).default('chat') }));
  await enforceRateLimit(c, 'gifResolve');
  const s = scope(c);
  const fetchImpl = c.get('services').fetchImpl;
  const failed = () => ok(c, { resolved: false, original_url: body.url });
  const url = validatePublicHttpsUrl(body.url.trim());
  if (!url) return failed();
  const host = url.hostname.toLowerCase();

  try {
    // GIPHY share links → canonical media URL.
    if (host === 'giphy.com' || host === 'www.giphy.com') {
      const m = /^\/(?:gifs|stickers|embed)\/(?:[^/]*-)?([A-Za-z0-9]+)\/?/.exec(url.pathname);
      if (!m) return failed();
      const gif = `https://media.giphy.com/media/${m[1]}/giphy.gif`;
      return (await verifyGifUrl(s, fetchImpl, gif)) ? ok(c, { resolved: true, kind: 'url', gif_url: gif, provider: 'giphy' }) : failed();
    }
    if (isTrustedGifUrl(url.toString())) {
      return (await verifyGifUrl(s, fetchImpl, url.toString()))
        ? ok(c, { resolved: true, kind: 'url', gif_url: url.toString(), provider: host.includes('tenor') ? 'tenor' : 'giphy' })
        : failed();
    }
    // Tenor share pages → read the page (fixed host, bounded size) and pick its GIF media URL.
    if (host === 'tenor.com' || host === 'www.tenor.com') {
      const res = await safeFetch(url.toString(), fetchImpl, {}, false);
      if (!res || !res.ok) return failed();
      const html = await readLimited(res, 768 * 1024);
      if (!html) return failed();
      const text = new TextDecoder().decode(html);
      const found = /https:\/\/media\d?\.tenor\.com\/[A-Za-z0-9_\-/.]+?\.gif/.exec(text)?.[0]?.replace(/media\d\.tenor\.com/, 'media.tenor.com');
      if (!found || !isTrustedGifUrl(found)) return failed();
      return (await verifyGifUrl(s, fetchImpl, found)) ? ok(c, { resolved: true, kind: 'url', gif_url: found, provider: 'tenor' }) : failed();
    }
    // Any other direct GIF: fetch safely and re-host in R2 so clients never load arbitrary hosts.
    const res = await safeFetch(url.toString(), fetchImpl);
    if (!res || !res.ok) return failed();
    const type = (res.headers.get('content-type') ?? '').toLowerCase();
    if (!type.startsWith('image/gif')) return failed();
    const purpose: MediaPurpose = body.context === 'post' ? 'post_gif' : 'chat_gif';
    const policy = MEDIA_POLICIES[purpose];
    const bytes = await readLimited(res, policy.maxBytes);
    if (!bytes || !signatureMatches('image/gif', bytes.slice(0, 16))) return failed();
    const key = `${policy.access}/${purpose}/${user.id}/${crypto.randomUUID()}`;
    await s.env.MEDIA_BUCKET.put(key, bytes, { httpMetadata: { contentType: 'image/gif' } });
    const row = await s.db.one<any>(
      `INSERT INTO media (owner_id, object_key, purpose, access_class, mime_type, declared_size, size_bytes, status, completed_at)
       VALUES ($1, $2, $3, $4, 'image/gif', $5, $5, 'ready', now()) RETURNING *`,
      [user.id, key, purpose, policy.access, bytes.byteLength],
    );
    return ok(c, { resolved: true, kind: 'media', media: await mediaView(s, row), provider: 'direct' });
  } catch {
    return failed();
  }
});
