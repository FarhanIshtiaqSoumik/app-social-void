import type { Context } from 'hono';
import { z, type ZodTypeAny } from 'zod';
import type { AppEnv } from '../app-env';
import { Errors } from '../utils/errors';

const MAX_JSON_BYTES = 64 * 1024;

export async function parseBody<S extends ZodTypeAny>(c: Context<AppEnv>, schema: S): Promise<z.infer<S>> {
  const length = Number(c.req.header('content-length') ?? '0');
  if (length > MAX_JSON_BYTES) throw Errors.validation('The request is too large.');
  let raw: unknown;
  try {
    const text = await c.req.text();
    if (text.length > MAX_JSON_BYTES) throw Errors.validation('The request is too large.');
    raw = text ? JSON.parse(text) : {};
  } catch (e) {
    if (e instanceof Error && e.message.includes('too large')) throw e;
    throw Errors.validation('The request body must be valid JSON.');
  }
  const result = schema.safeParse(raw);
  if (!result.success) throw Errors.validation('The supplied data is invalid.', { fields: result.error.flatten().fieldErrors });
  return result.data;
}

export function parseQuery<S extends ZodTypeAny>(c: Context<AppEnv>, schema: S): z.infer<S> {
  const result = schema.safeParse(c.req.query());
  if (!result.success) throw Errors.validation('The supplied query is invalid.', { fields: result.error.flatten().fieldErrors });
  return result.data;
}

export const uuidParam = z.string().uuid();

export function param(c: Context<AppEnv>, name: string): string {
  const value = c.req.param(name);
  const parsed = uuidParam.safeParse(value);
  if (!parsed.success) throw Errors.notFound();
  return parsed.data;
}

export const pageQuery = z.object({
  cursor: z.string().max(500).optional(),
  limit: z.coerce.number().int().min(1).max(50).optional(),
});
