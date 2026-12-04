import { Hono } from 'hono';
import type { AppEnv } from '../../app-env';

export const share = new Hono<AppEnv>();

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Landing page for shared links. It never shows post or profile content (no privacy leaks); it
 * only offers to open the item in the app, where the backend checks access again.
 */
function page(title: string, deepLink: string) {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>${title} · Social Void</title>
<style>body{margin:0;font-family:system-ui,-apple-system,Roboto,sans-serif;background:#111;color:#fff;display:flex;min-height:100vh;align-items:center;justify-content:center}
main{text-align:center;padding:32px;max-width:420px}h1{font-size:28px;margin:0 0 8px}p{color:#bbb;line-height:1.5}
a{display:inline-block;margin-top:20px;background:#E53935;color:#fff;text-decoration:none;padding:14px 28px;border-radius:14px;font-weight:600}
.logo{width:64px;height:64px;border-radius:18px;background:#E53935;margin:0 auto 20px;display:flex;align-items:center;justify-content:center;font-size:30px;font-weight:800}</style></head>
<body><main><div class="logo">V</div><h1>${title}</h1><p>Open this in the Social Void app to view it. Content is only shown to people who are allowed to see it.</p>
<a href="${deepLink}">Open in Social Void</a></main></body></html>`;
}

share.get('/p/:id', (c) => {
  const id = c.req.param('id');
  if (!UUID_RE.test(id)) return c.text('Not found', 404);
  return c.html(page('Shared post', `socialvoid://post/${id}`), 200, { 'cache-control': 'public, max-age=3600', 'x-frame-options': 'DENY' });
});

share.get('/u/:username', (c) => {
  const username = c.req.param('username').toLowerCase();
  if (!/^[a-z0-9_.]{3,30}$/.test(username)) return c.text('Not found', 404);
  return c.html(page(`@${username}`, `socialvoid://profile/${username}`), 200, { 'cache-control': 'public, max-age=3600', 'x-frame-options': 'DENY' });
});
