import { Hono } from 'hono';
import type { AppEnv } from '../../app-env';
import { authenticate } from '../../middleware/authentication';
import { me } from '../../services/scope';
import { baseUrl } from '../../services/scope';
import { Errors } from '../../utils/errors';

export const realtime = new Hono<AppEnv>();

/**
 * WebSocket entry point (WSS in production). The request is authenticated with the Firebase ID
 * token in the Authorization header, then handed to the caller's own UserHub Durable Object.
 * Browser origins are rejected: only the native app connects here (PRD §13.5).
 */
realtime.get('/realtime', authenticate(), async (c) => {
  if (c.req.header('upgrade')?.toLowerCase() !== 'websocket') throw Errors.validation('Expected a WebSocket upgrade.');
  if (c.req.header('origin')) throw Errors.forbidden();
  const user = me(c);
  const headers = new Headers(c.req.raw.headers);
  headers.delete('authorization');
  headers.set('x-user-id', user.id);
  headers.set('x-session-id', c.get('auth').sessionId ?? '');
  headers.set('x-base-url', baseUrl(c));
  const stub = c.env.USER_HUB.get(c.env.USER_HUB.idFromName(user.id));
  return stub.fetch(new Request('https://hub/connect', { method: 'GET', headers }));
});
