import { DurableObject } from 'cloudflare:workers';
import type { Env } from '../env';
import { createPostgresDb, type Db } from '../database/db';
import { LIMITS, RATE_LIMITS } from '../config';
import { createFcmSender } from '../services/fcm';
import { Presenter } from '../services/presenter';
import type { PublishResult, RealtimeEvent, RealtimePublisher } from '../services/realtime';
import type { Scope } from '../services/scope';
import { drainBackground } from '../services/scope';
import { sendMessage, sendMessageSchema } from '../modules/messages/service';
import { ApiError, mapDatabaseError } from '../utils/errors';

interface SocketState {
  sessionId: string;
  connectedAt: number;
  viewing: string | null;
  baseUrl: string;
  typingWindowStart: number;
  typingCount: number;
}

const MAX_FRAME_BYTES = 16 * 1024;
const REAUTH_AFTER_MS = 55 * 60_000;
const STALE_AFTER_MS = 100_000;
const ALARM_INTERVAL_MS = 60_000;

/**
 * One Durable Object per user. It holds that user's WebSocket connections (using the hibernation
 * API so idle sockets cost nothing), fans out events, relays typing indicators and maintains
 * expiring presence. PostgreSQL stays the permanent store — this object never owns a message.
 */
export class UserHub extends DurableObject<Env> {
  private userId: string | null = null;
  private peerCache = new Map<string, { peerId: string | null; blocked: boolean; expires: number }>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // Heartbeats are answered without waking the object (PRD §20.4: avoid wasting requests).
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
    this.ctx.blockConcurrencyWhile(async () => {
      this.userId = (await this.ctx.storage.get<string>('userId')) ?? null;
    });
  }

  override async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const userId = request.headers.get('x-user-id');
    if (!userId) return new Response('missing user', { status: 400 });
    if (this.userId !== userId) {
      this.userId = userId;
      await this.ctx.storage.put('userId', userId);
    }
    switch (url.pathname) {
      case '/connect':
        return this.acceptConnection(request);
      case '/internal/publish':
        return Response.json(this.broadcast((await request.json()) as RealtimeEvent));
      case '/internal/disconnect': {
        for (const ws of this.ctx.getWebSockets()) ws.close(4001, 'signed_out');
        await this.setPresence(false);
        return Response.json({ ok: true });
      }
      default:
        return new Response('not found', { status: 404 });
    }
  }

  private async acceptConnection(request: Request): Promise<Response> {
    if (request.headers.get('upgrade')?.toLowerCase() !== 'websocket') return new Response('expected websocket', { status: 426 });
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair) as [WebSocket, WebSocket];
    const state: SocketState = {
      sessionId: request.headers.get('x-session-id') ?? '',
      connectedAt: Date.now(),
      viewing: null,
      baseUrl: request.headers.get('x-base-url') ?? '',
      typingWindowStart: Date.now(),
      typingCount: 0,
    };
    this.ctx.acceptWebSocket(server, [state.sessionId]);
    server.serializeAttachment(state);

    // Limit concurrent sockets per user: close the oldest ones.
    const sockets = this.ctx.getWebSockets();
    if (sockets.length > LIMITS.maxSocketsPerUser) {
      const sorted = sockets
        .map((ws) => ({ ws, s: ws.deserializeAttachment() as SocketState }))
        .sort((a, b) => a.s.connectedAt - b.s.connectedAt);
      for (const { ws } of sorted.slice(0, sockets.length - LIMITS.maxSocketsPerUser)) ws.close(4008, 'too_many_connections');
    }
    server.send(JSON.stringify({ type: 'connection.ready', server_time: new Date().toISOString() }));
    await this.setPresence(true);
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(Date.now() + ALARM_INTERVAL_MS);
    return new Response(null, { status: 101, webSocket: client });
  }

  private broadcast(event: RealtimeEvent): PublishResult {
    const payload = JSON.stringify(event);
    let connections = 0;
    let viewing: string | null = null;
    const revoked = event.type === 'session.revoked' ? new Set((event.session_ids as string[]) ?? []) : null;
    for (const ws of this.ctx.getWebSockets()) {
      const st = ws.deserializeAttachment() as SocketState;
      try {
        ws.send(payload);
        connections++;
        if (st.viewing && st.viewing === event.conversation_id) viewing = st.viewing;
        if (revoked?.has(st.sessionId)) ws.close(4001, 'session_revoked');
      } catch {
        /* socket already closing */
      }
    }
    return { connections, viewingConversationId: viewing };
  }

  override async webSocketMessage(ws: WebSocket, raw: string | ArrayBuffer): Promise<void> {
    if (typeof raw !== 'string' || raw.length > MAX_FRAME_BYTES) {
      ws.close(1009, 'frame_too_large');
      return;
    }
    let msg: any;
    try {
      msg = JSON.parse(raw);
    } catch {
      ws.send(JSON.stringify({ type: 'error', error: { code: 'VALIDATION_ERROR', message: 'Invalid frame.' } }));
      return;
    }
    const state = ws.deserializeAttachment() as SocketState;
    switch (msg?.type) {
      case 'viewing': {
        state.viewing = typeof msg.conversation_id === 'string' ? msg.conversation_id : null;
        ws.serializeAttachment(state);
        return;
      }
      case 'typing':
        return this.relayTyping(ws, state, msg);
      case 'message.send':
        return this.handleSend(ws, state, msg);
      default:
        ws.send(JSON.stringify({ type: 'error', error: { code: 'VALIDATION_ERROR', message: 'Unknown frame type.' } }));
    }
  }

  private async relayTyping(ws: WebSocket, state: SocketState, msg: any) {
    const conversationId = typeof msg.conversation_id === 'string' ? msg.conversation_id : null;
    if (!conversationId || !this.userId || !/^[0-9a-f-]{36}$/i.test(conversationId)) return;
    const now = Date.now();
    if (now - state.typingWindowStart > 60_000) {
      state.typingWindowStart = now;
      state.typingCount = 0;
    }
    state.typingCount++;
    ws.serializeAttachment(state);
    if (state.typingCount > RATE_LIMITS.typing.limit) return; // silently drop excess typing events
    const peer = await this.resolvePeer(conversationId);
    if (!peer || !peer.peerId || peer.blocked) return;
    const stub = this.env.USER_HUB.get(this.env.USER_HUB.idFromName(peer.peerId));
    await stub.fetch('https://hub/internal/publish', {
      method: 'POST',
      headers: { 'x-user-id': peer.peerId, 'content-type': 'application/json' },
      body: JSON.stringify({ type: 'typing', conversation_id: conversationId, user_id: this.userId, is_typing: msg.is_typing !== false }),
    });
  }

  /** Membership + block check for typing relays, cached briefly to avoid a query per keystroke burst. */
  private async resolvePeer(conversationId: string) {
    const cached = this.peerCache.get(conversationId);
    if (cached && cached.expires > Date.now()) return cached;
    const db = createPostgresDb(this.env.DATABASE_URL);
    try {
      const rows = await db.query<{ user_id: string; blocked: boolean }>(
        `SELECT cm.user_id,
                EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = $2 AND b.blocked_id = cm.user_id) OR (b.blocker_id = cm.user_id AND b.blocked_id = $2)) AS blocked
           FROM conversation_members cm WHERE cm.conversation_id = $1`,
        [conversationId, this.userId],
      );
      if (!rows.some((r) => r.user_id === this.userId)) {
        const denied = { peerId: null, blocked: true, expires: Date.now() + 300_000 };
        this.peerCache.set(conversationId, denied);
        return denied;
      }
      const peer = rows.find((r) => r.user_id !== this.userId);
      const entry = { peerId: peer?.user_id ?? null, blocked: !!peer?.blocked, expires: Date.now() + 300_000 };
      this.peerCache.set(conversationId, entry);
      return entry;
    } catch {
      return null;
    } finally {
      this.ctx.waitUntil(db.close());
    }
  }

  /** WebSocket send path. Uses exactly the same validation and idempotency as the HTTP endpoint. */
  private async handleSend(ws: WebSocket, state: SocketState, msg: any) {
    const clientMessageId = typeof msg?.payload?.client_message_id === 'string' ? msg.payload.client_message_id : null;
    const conversationId = typeof msg?.conversation_id === 'string' ? msg.conversation_id : '';
    if (!this.userId) return;
    const db = createPostgresDb(this.env.DATABASE_URL);
    const tasks: Promise<unknown>[] = [];
    const scope = this.scope(db, state.baseUrl, tasks);
    try {
      const parsed = sendMessageSchema.safeParse(msg?.payload);
      if (!parsed.success || !/^[0-9a-f-]{36}$/i.test(conversationId)) throw new ApiError(400, 'VALIDATION_ERROR', 'The message is invalid.');
      // Make sure this session has not been revoked since the socket was opened.
      const session = await db.one<{ revoked_at: Date | null; status: string }>(
        `SELECT s.revoked_at, u.status FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.id = $1 AND s.user_id = $2`,
        [state.sessionId, this.userId],
      );
      if (!session || session.revoked_at || session.status !== 'active') {
        ws.close(4001, 'session_revoked');
        return;
      }
      const result = await sendMessage(scope, this.userId, conversationId, parsed.data);
      ws.send(JSON.stringify({ type: 'message.ack', client_message_id: clientMessageId, conversation_id: conversationId, message: result.message, duplicate: result.duplicate }));
    } catch (err) {
      const e = err instanceof ApiError ? err : mapDatabaseError(err) ?? new ApiError(500, 'MESSAGE_FAILED', 'Message could not be sent.', { retryable: true });
      ws.send(JSON.stringify({
        type: 'message.error', client_message_id: clientMessageId, conversation_id: conversationId,
        error: { code: e.code, message: e.message, retryable: e.options.retryable ?? false, retry_after_seconds: e.options.retryAfterSeconds ?? null },
      }));
    } finally {
      this.ctx.waitUntil(drainBackground(tasks).then(() => db.close()));
    }
  }

  private scope(db: Db, baseUrl: string, tasks: Promise<unknown>[]): Scope {
    const env = this.env;
    const self = this;
    const realtime: RealtimePublisher = {
      async publish(userId, event) {
        if (userId === self.userId) return self.broadcast(event);
        try {
          const res = await env.USER_HUB.get(env.USER_HUB.idFromName(userId)).fetch('https://hub/internal/publish', {
            method: 'POST', headers: { 'x-user-id': userId, 'content-type': 'application/json' }, body: JSON.stringify(event),
          });
          return (await res.json()) as PublishResult;
        } catch {
          return { connections: 0, viewingConversationId: null };
        }
      },
      async disconnectAll() {},
    };
    const url = (env.PUBLIC_BASE_URL || baseUrl).replace(/\/$/, '');
    return {
      db, env, realtime, baseUrl: url,
      presenter: new Presenter(env.MEDIA_SIGNING_SECRET, url),
      push: createFcmSender(env.FCM_SERVICE_ACCOUNT_JSON),
      background: (t) => tasks.push(t.catch(() => undefined)),
    };
  }

  override async webSocketClose(ws: WebSocket, code: number): Promise<void> {
    try {
      ws.close(code === 1005 ? 1000 : code, 'closed');
    } catch {
      /* already closed */
    }
    await this.afterDisconnect();
  }

  override async webSocketError(): Promise<void> {
    await this.afterDisconnect();
  }

  private async afterDisconnect() {
    const open = this.ctx.getWebSockets().filter((ws) => ws.readyState === WebSocket.OPEN);
    if (open.length === 0) await this.setPresence(false);
  }

  /** Expiring presence: online status lapses automatically if refreshes stop (PRD §8.7). */
  private async setPresence(online: boolean) {
    if (!this.userId) return;
    const db = createPostgresDb(this.env.DATABASE_URL);
    try {
      await db.query(
        online
          ? `UPDATE users SET presence_expires_at = now() + make_interval(secs => $2), last_seen_at = now() WHERE id = $1`
          : `UPDATE users SET presence_expires_at = NULL, last_seen_at = now() WHERE id = $1 AND $2::int IS NOT NULL`,
        [this.userId, LIMITS.presenceTtlSeconds],
      );
    } catch {
      /* database may be asleep; presence simply expires */
    } finally {
      this.ctx.waitUntil(db.close());
    }
  }

  override async alarm(): Promise<void> {
    const now = Date.now();
    for (const ws of this.ctx.getWebSockets()) {
      const st = ws.deserializeAttachment() as SocketState;
      const lastPing = this.ctx.getWebSocketAutoResponseTimestamp(ws)?.getTime() ?? st.connectedAt;
      if (now - st.connectedAt > REAUTH_AFTER_MS) ws.close(4002, 'reauthenticate');
      else if (now - Math.max(lastPing, st.connectedAt) > STALE_AFTER_MS) ws.close(4000, 'heartbeat_timeout');
    }
    const open = this.ctx.getWebSockets().filter((ws) => ws.readyState === WebSocket.OPEN);
    if (open.length > 0) {
      await this.setPresence(true);
      await this.ctx.storage.setAlarm(now + ALARM_INTERVAL_MS);
    } else {
      await this.setPresence(false);
    }
  }
}
