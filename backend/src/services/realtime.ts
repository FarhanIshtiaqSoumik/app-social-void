import type { Env } from '../env';

export interface RealtimeEvent {
  type: string;
  [key: string]: unknown;
}

export interface PublishResult {
  connections: number;
  viewingConversationId: string | null;
}

export interface RealtimePublisher {
  publish(userId: string, event: RealtimeEvent): Promise<PublishResult>;
  disconnectAll(userId: string, reason: string): Promise<void>;
}

/** Sends events to a user's UserHub Durable Object, which fans them out to that user's sockets. */
export function createRealtimePublisher(env: Env): RealtimePublisher {
  const stub = (userId: string) => env.USER_HUB.get(env.USER_HUB.idFromName(userId));
  return {
    async publish(userId, event) {
      try {
        const res = await stub(userId).fetch('https://hub/internal/publish', {
          method: 'POST',
          headers: { 'content-type': 'application/json', 'x-user-id': userId },
          body: JSON.stringify(event),
        });
        if (!res.ok) return { connections: 0, viewingConversationId: null };
        return (await res.json()) as PublishResult;
      } catch {
        // The database remains the source of truth; clients recover missed events on sync.
        return { connections: 0, viewingConversationId: null };
      }
    },
    async disconnectAll(userId, reason) {
      try {
        await stub(userId).fetch('https://hub/internal/disconnect', {
          method: 'POST',
          headers: { 'content-type': 'application/json', 'x-user-id': userId },
          body: JSON.stringify({ reason }),
        });
      } catch {
        /* best effort */
      }
    },
  };
}

export const noopRealtime: RealtimePublisher = {
  publish: async () => ({ connections: 0, viewingConversationId: null }),
  disconnectAll: async () => {},
};
