/** Hosts whose GIF media we display directly (well-known GIF CDNs). Everything else is re-hosted in R2. */
export const TRUSTED_GIF_HOSTS = ['media.giphy.com', 'i.giphy.com', 'media0.giphy.com', 'media1.giphy.com', 'media2.giphy.com',
  'media3.giphy.com', 'media4.giphy.com', 'media.tenor.com', 'c.tenor.com'];

export function isTrustedGifUrl(value: string | null | undefined): boolean {
  if (!value) return false;
  try {
    const u = new URL(value);
    return u.protocol === 'https:' && TRUSTED_GIF_HOSTS.includes(u.hostname) && !u.username && !u.password && !u.port;
  } catch {
    return false;
  }
}
