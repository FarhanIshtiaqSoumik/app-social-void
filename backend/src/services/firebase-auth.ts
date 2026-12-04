import { createRemoteJWKSet, jwtVerify, errors as joseErrors } from 'jose';
import { Errors } from '../utils/errors';

export interface FirebaseClaims {
  uid: string;
  email: string | null;
  emailVerified: boolean;
  signInProvider: string;
  identities: Record<string, string[]>;
  authTime: number; // seconds since epoch
  issuedAt: number;
}

const JWKS_URL = new URL('https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com');
let jwks: ReturnType<typeof createRemoteJWKSet> | null = null;

/**
 * Verifies a Firebase Authentication ID token: RS256 signature against Google's published keys,
 * issuer, audience, expiry and auth_time (PRD §13.1).
 */
export async function verifyFirebaseToken(token: string, projectId: string): Promise<FirebaseClaims> {
  if (!projectId) throw Errors.unavailable('Authentication is not configured on the server.');
  jwks ??= createRemoteJWKSet(JWKS_URL, { cooldownDuration: 30_000, cacheMaxAge: 6 * 3600_000 });
  try {
    const { payload } = await jwtVerify(token, jwks, {
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
      algorithms: ['RS256'],
      clockTolerance: 30,
    });
    const now = Math.floor(Date.now() / 1000);
    const authTime = Number(payload.auth_time);
    if (!payload.sub || typeof payload.sub !== 'string' || payload.sub.length > 128) throw Errors.authInvalid();
    if (!Number.isFinite(authTime) || authTime > now + 30) throw Errors.authInvalid();
    const firebase = (payload.firebase ?? {}) as { sign_in_provider?: string; identities?: Record<string, string[]> };
    return {
      uid: payload.sub,
      email: typeof payload.email === 'string' ? payload.email.toLowerCase() : null,
      emailVerified: payload.email_verified === true,
      signInProvider: firebase.sign_in_provider ?? 'unknown',
      identities: firebase.identities ?? {},
      authTime,
      issuedAt: Number(payload.iat ?? 0),
    };
  } catch (err) {
    if (err instanceof joseErrors.JWTExpired) throw Errors.authExpired();
    if (err instanceof joseErrors.JOSEError) throw Errors.authInvalid();
    throw err;
  }
}

/**
 * Google and GitHub identities are verified by the provider; email/password accounts must verify
 * their address through Firebase's verification link.
 */
export function isIdentityVerified(claims: FirebaseClaims): boolean {
  if (claims.emailVerified) return true;
  return claims.signInProvider === 'google.com' || claims.signInProvider === 'github.com';
}
