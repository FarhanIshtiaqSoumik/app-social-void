import { describe, expect, it } from 'vitest';
import { signatureMatches } from '../src/modules/media';
import { likeEscape, toPrefixQuery } from '../src/modules/search';
import { isTrustedGifUrl } from '../src/services/gif';
import { sign, verify } from '../src/services/signing';
import { isPrivateIPv4, isPrivateIPv6, validatePublicHttpsUrl } from '../src/services/url-safety';
import { cleanText, extractHashtags, extractMentions, isSafeWebUrl, normalizeUsername, usernameProblem } from '../src/utils/text';

describe('url safety', () => {
  it('blocks private, loopback, link-local and metadata ranges', () => {
    for (const ip of ['10.1.2.3', '127.0.0.1', '169.254.169.254', '172.16.0.1', '192.168.1.1', '100.64.0.1', '0.0.0.0', '224.0.0.1']) {
      expect(isPrivateIPv4(ip)).toBe(true);
    }
    expect(isPrivateIPv4('8.8.8.8')).toBe(false);
    expect(isPrivateIPv6('::1')).toBe(true);
    expect(isPrivateIPv6('fd00::1')).toBe(true);
    expect(isPrivateIPv6('::ffff:127.0.0.1')).toBe(true);
    expect(isPrivateIPv6('2606:4700::1111')).toBe(false);
  });
  it('accepts only clean public https URLs', () => {
    expect(validatePublicHttpsUrl('https://example.com/a.gif')).not.toBeNull();
    for (const bad of ['http://example.com', 'https://localhost/x', 'https://a:b@example.com', 'https://example.com:8443/', 'https://10.0.0.1/', 'ftp://example.com', 'https://intranet/']) {
      expect(validatePublicHttpsUrl(bad)).toBeNull();
    }
  });
  it('trusts only known GIF CDNs', () => {
    expect(isTrustedGifUrl('https://media.giphy.com/media/abc/giphy.gif')).toBe(true);
    expect(isTrustedGifUrl('http://media.giphy.com/media/abc/giphy.gif')).toBe(false);
    expect(isTrustedGifUrl('https://media.giphy.com.evil.com/a.gif')).toBe(false);
  });
});

describe('file signatures', () => {
  it('validates magic bytes rather than declared types', () => {
    expect(signatureMatches('image/png', new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))).toBe(true);
    expect(signatureMatches('image/png', new Uint8Array([0xff, 0xd8, 0xff, 0xe0]))).toBe(false);
    expect(signatureMatches('image/gif', new TextEncoder().encode('GIF89a'))).toBe(true);
    expect(signatureMatches('application/pdf', new TextEncoder().encode('%PDF-1.7'))).toBe(true);
    expect(signatureMatches('text/plain', new TextEncoder().encode('MZ\u0090\u0000'))).toBe(false);
    expect(signatureMatches('application/x-msdownload', new Uint8Array([0x4d, 0x5a]))).toBe(false);
  });
});

describe('text helpers', () => {
  it('normalises and validates usernames', () => {
    expect(normalizeUsername('  @Alice_01 ')).toBe('alice_01');
    expect(usernameProblem('ab')).not.toBeNull();
    expect(usernameProblem('valid_name')).toBeNull();
  });
  it('extracts hashtags and mentions', () => {
    expect(extractHashtags('Hello #Void and #void #Life')).toEqual(expect.arrayContaining(['void', 'life']));
    expect(extractMentions('hi @bob and @carol.x')).toEqual(expect.arrayContaining(['bob']));
  });
  it('strips control characters and rejects unsafe links', () => {
    expect(cleanText(' a\u0000b ')).not.toContain('\u0000');
    expect(isSafeWebUrl('javascript:alert(1)')).toBe(false);
    expect(isSafeWebUrl('https://example.com')).toBe(true);
  });
  it('escapes search input', () => {
    expect(likeEscape('50%_off')).toBe('50\\%\\_off');
    expect(toPrefixQuery("void' & life | !")).toBe('void:* & life:*');
    expect(toPrefixQuery('&&&')).toBeNull();
  });
});

describe('signing', () => {
  it('detects tampering', async () => {
    const sig = await sign('secret-secret-secret-secret-secret', 'content:1:2');
    expect(await verify('secret-secret-secret-secret-secret', 'content:1:2', sig)).toBe(true);
    expect(await verify('secret-secret-secret-secret-secret', 'content:1:3', sig)).toBe(false);
  });
});
