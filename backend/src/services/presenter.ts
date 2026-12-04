import { MEDIA_URL_TTL } from '../config';
import { sign } from './signing';

export interface RawUser {
  id: string;
  username: string;
  display_name: string | null;
  avatar_media_id: string | null;
  accent_color?: string | null;
  status?: string;
  is_private?: boolean;
}

export interface RawMedia {
  id: string;
  mime_type: string;
  purpose: string;
  access_class: 'public' | 'private';
  width?: number | null;
  height?: number | null;
  duration_ms?: number | null;
  size_bytes?: number | null;
  thumbnail_media_id?: string | null;
  original_filename?: string | null;
}

export interface UserSummary {
  id: string;
  username: string;
  display_name: string;
  avatar_url: string | null;
  accent_color: string;
  is_deleted: boolean;
}

export interface MediaView {
  id: string;
  url: string;
  thumbnail_url: string | null;
  mime_type: string;
  kind: 'image' | 'video' | 'gif' | 'file';
  width: number | null;
  height: number | null;
  duration_ms: number | null;
  size_bytes: number | null;
  filename: string | null;
}

export function mediaKind(mime: string, purpose: string): MediaView['kind'] {
  if (mime === 'image/gif') return 'gif';
  if (purpose === 'chat_file') return 'file';
  if (mime.startsWith('image/')) return 'image';
  if (mime.startsWith('video/')) return 'video';
  return 'file';
}

/** Expiry rounded to a bucket so URLs stay stable (and cacheable) for a while. */
export function bucketedExpiry(ttlSeconds: number, nowSeconds = Math.floor(Date.now() / 1000)): number {
  return nowSeconds - (nowSeconds % ttlSeconds) + 2 * ttlSeconds;
}

/** Converts raw database rows into client-facing shapes and signs short-lived media URLs. */
export class Presenter {
  constructor(private readonly secret: string, private readonly baseUrl: string) {}

  async mediaUrl(mediaId: string, access: 'public' | 'private'): Promise<string> {
    const exp = bucketedExpiry(access === 'public' ? MEDIA_URL_TTL.publicSeconds : MEDIA_URL_TTL.privateSeconds);
    const sig = await sign(this.secret, `content:${mediaId}:${exp}`);
    return `${this.baseUrl}/api/v1/media/${mediaId}/content?exp=${exp}&sig=${sig}`;
  }

  async user(raw: RawUser | null | undefined): Promise<UserSummary> {
    if (!raw || raw.status === 'deleted') {
      return { id: raw?.id ?? '', username: 'deleted', display_name: 'Deleted user', avatar_url: null, accent_color: '#8E8E93', is_deleted: true };
    }
    return {
      id: raw.id,
      username: raw.username,
      display_name: raw.display_name ?? raw.username,
      avatar_url: raw.avatar_media_id ? await this.mediaUrl(raw.avatar_media_id, 'public') : null,
      accent_color: raw.accent_color ?? '#E53935',
      is_deleted: false,
    };
  }

  async media(raw: RawMedia): Promise<MediaView> {
    return {
      id: raw.id,
      url: await this.mediaUrl(raw.id, raw.access_class),
      thumbnail_url: raw.thumbnail_media_id ? await this.mediaUrl(raw.thumbnail_media_id, raw.access_class) : null,
      mime_type: raw.mime_type,
      kind: mediaKind(raw.mime_type, raw.purpose),
      width: raw.width ?? null,
      height: raw.height ?? null,
      duration_ms: raw.duration_ms ?? null,
      size_bytes: raw.size_bytes ?? null,
      filename: raw.original_filename ?? null,
    };
  }

  async mediaList(list: RawMedia[] | null | undefined): Promise<MediaView[]> {
    return Promise.all((list ?? []).map((m) => this.media(m)));
  }
}

export const iso = (d: Date | string | null | undefined): string | null =>
  d == null ? null : d instanceof Date ? d.toISOString() : new Date(d).toISOString();
