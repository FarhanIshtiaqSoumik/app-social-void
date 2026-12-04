const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F\u202A-\u202E\u2066-\u2069]/g;

/** Removes control and bidi-override characters; keeps newlines and tabs. */
export function cleanText(input: string): string {
  return input.replace(CONTROL_CHARS, '').replace(/\r\n?/g, '\n').trim();
}

export function extractHashtags(content: string): string[] {
  const tags = new Set<string>();
  const re = /(^|[^\p{L}\p{N}_&/])#([A-Za-z0-9_]{1,50})(?![A-Za-z0-9_])/gu;
  let m: RegExpExecArray | null;
  while ((m = re.exec(content)) && tags.size < 10) {
    if (!/^\d+$/.test(m[2])) tags.add(m[2].toLowerCase());
  }
  return [...tags];
}

export function extractMentions(content: string): string[] {
  const names = new Set<string>();
  const re = /(^|[^\p{L}\p{N}_@.])@([A-Za-z0-9_.]{3,30})/gu;
  let m: RegExpExecArray | null;
  while ((m = re.exec(content)) && names.size < 10) names.add(m[2].toLowerCase().replace(/\.+$/, ''));
  return [...names].filter((n) => n.length >= 3);
}

export const USERNAME_RE = /^[a-z0-9_.]{3,30}$/;
const RESERVED = new Set([
  'admin', 'administrator', 'root', 'support', 'help', 'socialvoid', 'social_void', 'void', 'moderator', 'mod',
  'system', 'api', 'settings', 'deleted', 'null', 'undefined', 'me', 'official', 'security', 'staff',
]);

export function normalizeUsername(input: string): string {
  return input.trim().replace(/^@/, '').toLowerCase();
}

export function usernameProblem(username: string): string | null {
  if (!USERNAME_RE.test(username)) return 'Usernames are 3–30 characters: letters, numbers, underscores and dots.';
  if (/^\.|\.$|\.\./.test(username)) return 'Usernames cannot start or end with a dot or contain two dots in a row.';
  if (RESERVED.has(username)) return 'This username is reserved.';
  return null;
}

export function isSafeWebUrl(value: string): boolean {
  if (!value) return true;
  try {
    const u = new URL(value);
    return (u.protocol === 'https:' || u.protocol === 'http:') && !!u.hostname && !u.username && !u.password;
  } catch {
    return false;
  }
}

/** Strips the supported Markdown markers to build a plain-text preview (for push notifications). */
export function plainPreview(markdown: string, max = 100): string {
  const text = markdown
    .replace(/```[\s\S]*?```/g, '[code]')
    .replace(/`([^`]*)`/g, '$1')
    .replace(/\*\*|__|~~|\*|_/g, '')
    .replace(/^>\s?/gm, '')
    .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replace(/\s+/g, ' ')
    .trim();
  return text.length > max ? text.slice(0, max - 1) + '…' : text;
}
