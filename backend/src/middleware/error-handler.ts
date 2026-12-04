import type { Context } from 'hono';
import { HTTPException } from 'hono/http-exception';
import { ZodError } from 'zod';
import type { AppEnv } from '../app-env';
import { ApiError, mapDatabaseError } from '../utils/errors';
import { meta } from '../utils/response';

/** Converts any thrown error into the standard error envelope (PRD §10.1). Never leaks internals. */
export function toErrorResponse(err: unknown, c: Context<AppEnv>) {
  let apiError: ApiError;
  if (err instanceof ApiError) {
    apiError = err;
  } else if (err instanceof ZodError) {
    apiError = new ApiError(400, 'VALIDATION_ERROR', 'The supplied data is invalid.', {
      details: { fields: err.flatten().fieldErrors },
    });
  } else if (err instanceof HTTPException) {
    apiError = new ApiError(err.status, err.status === 405 ? 'METHOD_NOT_ALLOWED' : 'VALIDATION_ERROR', 'The request could not be processed.');
  } else {
    apiError = mapDatabaseError(err) ?? new ApiError(500, 'UNKNOWN_ERROR', 'Something went wrong. Please try again.', { retryable: true });
  }

  const severity = apiError.status >= 500 ? 'error' : apiError.status === 429 ? 'warn' : 'info';
  // Sanitised log line: no tokens, no message content, no personal data.
  console.log(
    JSON.stringify({
      level: severity,
      request_id: c.get('requestId'),
      method: c.req.method,
      route: c.req.routePath,
      status: apiError.status,
      code: apiError.code,
      ...(apiError.status >= 500 && !(err instanceof ApiError) ? { cause: (err as Error)?.name ?? 'Error', pg: (err as any)?.code } : {}),
    }),
  );

  const extraMeta: Record<string, unknown> = {};
  if (apiError.options.retryAfterSeconds) extraMeta.retry_after_seconds = apiError.options.retryAfterSeconds;
  const body = {
    success: false,
    error: {
      code: apiError.code,
      message: apiError.message,
      details: apiError.options.details ?? {},
      retryable: apiError.options.retryable ?? false,
    },
    meta: meta(c, extraMeta),
  };
  const headers: Record<string, string> = {};
  if (apiError.options.retryAfterSeconds) headers['Retry-After'] = String(apiError.options.retryAfterSeconds);
  return c.json(body, apiError.status as any, headers);
}
