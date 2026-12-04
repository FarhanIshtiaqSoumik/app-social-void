export type ErrorCode =
  | 'NETWORK_ERROR' | 'NETWORK_TIMEOUT' | 'SERVER_UNAVAILABLE' | 'DATABASE_UNAVAILABLE'
  | 'AUTH_INVALID' | 'AUTH_EXPIRED' | 'AUTH_REQUIRED' | 'AUTH_PROVIDER_ERROR' | 'AUTH_RECENT_LOGIN_REQUIRED'
  | 'SESSION_REVOKED' | 'EMAIL_NOT_VERIFIED' | 'REGISTRATION_REQUIRED' | 'ACCOUNT_SUSPENDED' | 'ACCOUNT_DISABLED'
  | 'VALIDATION_ERROR' | 'PERMISSION_DENIED' | 'RESOURCE_NOT_FOUND' | 'RESOURCE_CONFLICT'
  | 'USERNAME_TAKEN' | 'RATE_LIMITED' | 'UPLOAD_FAILED' | 'DOWNLOAD_FAILED' | 'MEDIA_UNSUPPORTED' | 'MEDIA_TOO_LARGE'
  | 'MESSAGE_FAILED' | 'MESSAGE_DUPLICATE' | 'DUPLICATE_CONTENT' | 'ALREADY_REPORTED' | 'METHOD_NOT_ALLOWED'
  | 'UNKNOWN_ERROR';

/** An error that is safe to show to API clients. Never put SQL, stack traces or secrets in here. */
export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: ErrorCode,
    message: string,
    public readonly options: { details?: Record<string, unknown>; retryable?: boolean; retryAfterSeconds?: number } = {},
  ) {
    super(message);
  }
}

export const Errors = {
  validation: (message = 'The supplied data is invalid.', details?: Record<string, unknown>) =>
    new ApiError(400, 'VALIDATION_ERROR', message, { details }),
  authRequired: () => new ApiError(401, 'AUTH_REQUIRED', 'Please sign in to continue.'),
  authInvalid: () => new ApiError(401, 'AUTH_INVALID', 'Your session is invalid. Please sign in again.'),
  authExpired: () => new ApiError(401, 'AUTH_EXPIRED', 'Your session has expired.', { retryable: true }),
  sessionRevoked: () => new ApiError(401, 'SESSION_REVOKED', 'This session was signed out. Please sign in again.'),
  recentLogin: () => new ApiError(403, 'AUTH_RECENT_LOGIN_REQUIRED', 'Please confirm your identity again to continue.'),
  emailNotVerified: () => new ApiError(403, 'EMAIL_NOT_VERIFIED', 'Please verify your email address first.'),
  registrationRequired: () => new ApiError(403, 'REGISTRATION_REQUIRED', 'Please finish creating your account.'),
  suspended: (until?: Date | null) =>
    new ApiError(403, 'ACCOUNT_SUSPENDED', until ? 'Your account is temporarily suspended.' : 'Your account is suspended.', {
      details: until ? { suspended_until: until.toISOString() } : undefined,
    }),
  disabled: () => new ApiError(403, 'ACCOUNT_DISABLED', 'This account is no longer active.'),
  forbidden: (message = 'You do not have permission to do that.') => new ApiError(403, 'PERMISSION_DENIED', message),
  notFound: (message = 'This content is not available.') => new ApiError(404, 'RESOURCE_NOT_FOUND', message),
  conflict: (message = 'This change conflicts with the current state.', details?: Record<string, unknown>) =>
    new ApiError(409, 'RESOURCE_CONFLICT', message, { details }),
  rateLimited: (retryAfterSeconds: number) =>
    new ApiError(429, 'RATE_LIMITED', 'Too many requests. Please try again shortly.', { retryable: true, retryAfterSeconds }),
  dbUnavailable: () =>
    new ApiError(503, 'DATABASE_UNAVAILABLE', 'The service is waking up. Please try again in a moment.', {
      retryable: true,
      retryAfterSeconds: 5,
    }),
  unavailable: (message = 'The service is temporarily unavailable.') =>
    new ApiError(503, 'SERVER_UNAVAILABLE', message, { retryable: true, retryAfterSeconds: 10 }),
};

/** Map low-level database/driver errors to safe API errors. */
export function mapDatabaseError(err: unknown): ApiError | null {
  const e = err as { code?: string; message?: string; errno?: string };
  const code = e?.code ?? '';
  const msg = String(e?.message ?? '');
  if (code === '23505') return Errors.conflict('This already exists.');
  if (code === '23503') return Errors.notFound('A referenced item no longer exists.');
  if (code === '23514' || code === '22001' || code === '22P02' || code === '23502') return Errors.validation();
  if (code === '40001' || code === '40P01') return new ApiError(409, 'RESOURCE_CONFLICT', 'Please retry.', { retryable: true });
  if (
    code === 'CONNECT_TIMEOUT' || code === 'CONNECTION_CLOSED' || code === 'CONNECTION_ENDED' || code === 'CONNECTION_DESTROYED' ||
    code === 'ECONNREFUSED' || code === 'ECONNRESET' || code === '57P01' || code === '57P03' || code === '53300' ||
    /connect|socket|network|timed? ?out|ENOTFOUND|stream was closed/i.test(msg)
  ) {
    return Errors.dbUnavailable();
  }
  return null;
}
