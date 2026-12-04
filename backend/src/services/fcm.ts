import { importPKCS8, SignJWT } from 'jose';

export interface PushMessage {
  title: string;
  body: string;
  data: Record<string, string>;
  collapseKey?: string;
}

export type PushResult = 'ok' | 'invalid_token' | 'error';

export interface PushSender {
  readonly enabled: boolean;
  send(token: string, message: PushMessage): Promise<PushResult>;
}

interface ServiceAccount {
  project_id: string;
  client_email: string;
  private_key: string;
  private_key_id?: string;
}

let cachedToken: { value: string; expiresAt: number; email: string } | null = null;

async function accessToken(sa: ServiceAccount, fetchImpl: typeof fetch): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  if (cachedToken && cachedToken.email === sa.client_email && cachedToken.expiresAt - 120 > now) return cachedToken.value;
  const key = await importPKCS8(sa.private_key, 'RS256');
  const assertion = await new SignJWT({ scope: 'https://www.googleapis.com/auth/firebase.messaging' })
    .setProtectedHeader({ alg: 'RS256', typ: 'JWT', ...(sa.private_key_id ? { kid: sa.private_key_id } : {}) })
    .setIssuer(sa.client_email)
    .setSubject(sa.client_email)
    .setAudience('https://oauth2.googleapis.com/token')
    .setIssuedAt(now)
    .setExpirationTime(now + 3600)
    .sign(key);
  const res = await fetchImpl('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }),
  });
  if (!res.ok) throw new Error(`FCM auth failed with status ${res.status}`);
  const json = (await res.json()) as { access_token: string; expires_in: number };
  cachedToken = { value: json.access_token, expiresAt: now + json.expires_in, email: sa.client_email };
  return json.access_token;
}

/** Firebase Cloud Messaging HTTP v1 sender. Push is best-effort (PRD §4.6). */
export function createFcmSender(serviceAccountJson: string | undefined, fetchImpl: typeof fetch = fetch): PushSender {
  let sa: ServiceAccount | null = null;
  try {
    if (serviceAccountJson) {
      const parsed = JSON.parse(serviceAccountJson) as ServiceAccount;
      if (parsed.client_email && parsed.private_key && parsed.project_id) sa = parsed;
    }
  } catch {
    sa = null;
  }
  if (!sa) return { enabled: false, send: async () => 'error' };
  const account = sa;
  return {
    enabled: true,
    async send(token, message) {
      try {
        const bearer = await accessToken(account, fetchImpl);
        const res = await fetchImpl(`https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`, {
          method: 'POST',
          headers: { authorization: `Bearer ${bearer}`, 'content-type': 'application/json' },
          body: JSON.stringify({
            message: {
              token,
              data: { ...message.data, title: message.title, body: message.body },
              android: { priority: 'HIGH', ttl: '86400s', ...(message.collapseKey ? { collapse_key: message.collapseKey } : {}) },
            },
          }),
        });
        if (res.ok) return 'ok';
        const text = await res.text();
        if (res.status === 404 || (res.status === 400 && /UNREGISTERED|registration token|INVALID_ARGUMENT/i.test(text))) {
          return 'invalid_token';
        }
        return 'error';
      } catch {
        return 'error';
      }
    },
  };
}
