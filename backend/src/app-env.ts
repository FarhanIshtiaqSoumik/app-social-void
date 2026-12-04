import type { Env } from './env';
import type { Db } from './database/db';
import type { FirebaseClaims } from './services/firebase-auth';
import type { RealtimePublisher } from './services/realtime';
import type { PushSender } from './services/fcm';

export interface AuthUser {
  id: string;
  firebase_uid: string;
  email: string | null;
  email_verified: boolean;
  username: string;
  role: 'user' | 'moderator' | 'admin';
  status: 'active' | 'suspended' | 'deleting' | 'deleted';
  suspended_until: Date | null;
  created_at: Date;
}

export interface AuthContext {
  claims: FirebaseClaims;
  user: AuthUser | null;
  sessionId: string | null;
  deviceId: string;
}

/** External services, injectable so tests can replace them. */
export interface Services {
  createDb(env: Env): Db;
  verifyToken(token: string, env: Env): Promise<FirebaseClaims>;
  realtime(env: Env): RealtimePublisher;
  push(env: Env): PushSender;
  fetchImpl: typeof fetch;
}

export interface AppEnv {
  Bindings: Env;
  Variables: {
    requestId: string;
    db: Db;
    auth: AuthContext;
    services: Services;
  };
}
