import { createMiddleware } from 'hono/factory';
import type { AppEnv, AuthUser } from '../app-env';
import { isIdentityVerified } from '../services/firebase-auth';
import { Errors } from '../utils/errors';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function bearerToken(header: string | undefined | null): string | null {
  if (!header) return null;
  const m = /^Bearer\s+([A-Za-z0-9\-_.]+)$/.exec(header.trim());
  return m ? m[1] : null;
}

interface UserSessionRow extends AuthUser {
  session_id: string | null;
  session_revoked_at: Date | null;
  session_auth_time: Date | null;
  session_last_active: Date | null;
  auth_time_revoked: boolean;
}

/**
 * Authenticates the request with a Firebase ID token and resolves the Social Void account and the
 * device session. Every check here is server-side; nothing from the client is trusted (PRD §13).
 */
export const authenticate = (options: { allowUnregistered?: boolean } = {}) =>
  createMiddleware<AppEnv>(async (c, next) => {
    const token = bearerToken(c.req.header('authorization'));
    if (!token) throw Errors.authRequired();
    const deviceId = (c.req.header('x-device-id') ?? '').toLowerCase();
    if (!UUID_RE.test(deviceId)) throw Errors.validation('A valid device identifier is required.');

    const claims = await c.get('services').verifyToken(token, c.env);
    if (!isIdentityVerified(claims)) throw Errors.emailNotVerified();

    const db = c.get('db');
    const authTime = new Date(claims.authTime * 1000);
    const row = await db.one<UserSessionRow>(
      `SELECT u.id, u.firebase_uid, u.email, u.email_verified, u.username, u.role, u.status, u.suspended_until, u.created_at,
              s.id AS session_id, s.revoked_at AS session_revoked_at, s.auth_time AS session_auth_time,
              s.last_active_at AS session_last_active,
              EXISTS (SELECT 1 FROM sessions r WHERE r.user_id = u.id AND r.revoked_at IS NOT NULL AND r.auth_time = $3) AS auth_time_revoked
         FROM users u
         LEFT JOIN sessions s ON s.user_id = u.id AND s.device_id = $2
        WHERE u.firebase_uid = $1`,
      [claims.uid, deviceId, authTime],
    );

    if (!row) {
      if (!options.allowUnregistered) throw Errors.registrationRequired();
      c.set('auth', { claims, user: null, sessionId: null, deviceId });
      return next();
    }

    if (row.status === 'deleted' || row.status === 'deleting') throw Errors.disabled();
    if (row.status === 'suspended') {
      if (row.suspended_until && row.suspended_until.getTime() < Date.now()) {
        await db.query(`UPDATE users SET status = 'active', suspended_until = NULL, updated_at = now() WHERE id = $1`, [row.id]);
        row.status = 'active';
        row.suspended_until = null;
      } else {
        throw Errors.suspended(row.suspended_until);
      }
    }
    if (row.auth_time_revoked) throw Errors.sessionRevoked();

    let sessionId = row.session_id;
    if (sessionId && row.session_revoked_at) throw Errors.sessionRevoked();
    const deviceName = (c.req.header('x-device-name') ?? 'Android device').slice(0, 100);
    const appVersion = (c.req.header('x-app-version') ?? '').slice(0, 40) || null;
    const country = (c.req.raw as any).cf?.country ?? null;
    if (!sessionId) {
      const created = await db.one<{ id: string }>(
        `INSERT INTO sessions (user_id, device_id, auth_time, device_name, app_version, country)
         VALUES ($1, $2, $3, $4, $5, $6)
         ON CONFLICT (user_id, device_id) DO UPDATE SET last_active_at = now()
         RETURNING id`,
        [row.id, deviceId, authTime, deviceName, appVersion, country],
      );
      sessionId = created!.id;
    } else if (
      row.session_auth_time?.getTime() !== authTime.getTime() ||
      !row.session_last_active || Date.now() - row.session_last_active.getTime() > 5 * 60_000
    ) {
      await db.query(
        `UPDATE sessions SET auth_time = $2, last_active_at = now(), app_version = COALESCE($3, app_version), device_name = $4 WHERE id = $1`,
        [sessionId, authTime, appVersion, deviceName],
      );
    }

    // Bootstrap administrators from the ADMIN_EMAILS server variable (never from the client).
    const admins = (c.env.ADMIN_EMAILS ?? '').split(',').map((e) => e.trim().toLowerCase()).filter(Boolean);
    if (claims.email && claims.emailVerified && admins.includes(claims.email) && row.role !== 'admin') {
      await db.query(`UPDATE users SET role = 'admin', updated_at = now() WHERE id = $1`, [row.id]);
      row.role = 'admin';
    }

    const user: AuthUser = {
      id: row.id,
      firebase_uid: row.firebase_uid,
      email: row.email,
      email_verified: row.email_verified,
      username: row.username,
      role: row.role,
      status: row.status,
      suspended_until: row.suspended_until,
      created_at: row.created_at,
    };
    c.set('auth', { claims, user, sessionId, deviceId });
    return next();
  });

/** Returns the authenticated, registered user or throws. */
export function currentUser(c: { get(key: 'auth'): { user: AuthUser | null } }): AuthUser {
  const user = c.get('auth')?.user;
  if (!user) throw Errors.registrationRequired();
  return user;
}
