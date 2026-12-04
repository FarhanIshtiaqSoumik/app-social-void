import type { Context } from 'hono';
import type { AppEnv, AuthUser } from '../app-env';
import type { Db } from '../database/db';
import type { Env } from '../env';
import { Presenter } from './presenter';
import type { RealtimePublisher } from './realtime';
import type { PushSender } from './fcm';

/** Everything a module needs to do work for a single request. */
export interface Scope {
  db: Db;
  env: Env;
  presenter: Presenter;
  realtime: RealtimePublisher;
  push: PushSender;
  background(task: Promise<unknown>): void;
  baseUrl: string;
}

const BG = Symbol('bg');
const SCOPE = Symbol('scope');

export function baseUrl(c: Context<AppEnv>): string {
  return (c.env.PUBLIC_BASE_URL || new URL(c.req.url).origin).replace(/\/$/, '');
}

export function scope(c: Context<AppEnv>): Scope {
  const cached = (c as any)[SCOPE] as Scope | undefined;
  if (cached) return cached;
  const services = c.get('services');
  const url = baseUrl(c);
  const s: Scope = {
    db: c.get('db'),
    env: c.env,
    presenter: new Presenter(c.env.MEDIA_SIGNING_SECRET, url),
    realtime: services.realtime(c.env),
    push: services.push(c.env),
    background: (task) => backgroundTasks(c).push(task.catch(() => undefined)),
    baseUrl: url,
  };
  (c as any)[SCOPE] = s;
  return s;
}

export function backgroundTasks(c: Context<AppEnv>): Promise<unknown>[] {
  const holder = c as any;
  holder[BG] ??= [];
  return holder[BG];
}

/** Waits for all background tasks, including ones scheduled by other background tasks. */
export async function drainBackground(tasks: Promise<unknown>[]): Promise<void> {
  let done = 0;
  while (done < tasks.length) {
    const batch = tasks.slice(done);
    done = tasks.length;
    await Promise.allSettled(batch);
  }
}

export function me(c: Context<AppEnv>): AuthUser {
  const u = c.get('auth')?.user;
  if (!u) throw new Error('unauthenticated');
  return u;
}
