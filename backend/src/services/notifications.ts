import type { NotificationEvent } from '../config';
import type { Scope } from './scope';
import { isBlockedEitherWay } from './privacy';

export interface NotifyInput {
  recipientId: string;
  actorId: string | null;
  event: NotificationEvent;
  targetType?: 'post' | 'comment' | 'user' | 'conversation' | 'message' | null;
  targetId?: string | null;
  data?: Record<string, string>;
  push?: { title: string; body: string; privateBody?: string; collapseKey?: string };
  /** For chat messages: collapse into one unread notification per conversation. */
  collapseByTarget?: boolean;
}

interface RecipientPrefs {
  status: string;
  push_enabled: boolean;
  in_app_enabled: boolean;
  notification_previews: boolean;
  quiet_hours_enabled: boolean;
  quiet_start_minute: number;
  quiet_end_minute: number;
  tz_offset_minutes: number;
  event_push: boolean | null;
  event_in_app: boolean | null;
}

export function inQuietHours(p: Pick<RecipientPrefs, 'quiet_hours_enabled' | 'quiet_start_minute' | 'quiet_end_minute' | 'tz_offset_minutes'>, now = new Date()): boolean {
  if (!p.quiet_hours_enabled) return false;
  const utcMinute = now.getUTCHours() * 60 + now.getUTCMinutes();
  const local = (((utcMinute + p.tz_offset_minutes) % 1440) + 1440) % 1440;
  const { quiet_start_minute: s, quiet_end_minute: e } = p;
  if (s === e) return false;
  return s < e ? local >= s && local < e : local >= s || local < e;
}

/**
 * Notification generation (database record) and delivery (FCM push) are separate steps (PRD §15).
 * Suppresses self-notifications, blocked relationships and disabled categories; respects quiet hours.
 */
export async function notify(s: Scope, input: NotifyInput): Promise<void> {
  if (input.actorId && input.actorId === input.recipientId) return;
  if (input.actorId && (await isBlockedEitherWay(s.db, input.actorId, input.recipientId))) return;

  const prefs = await s.db.one<RecipientPrefs>(
    `SELECT u.status, st.push_enabled, st.in_app_enabled, st.notification_previews, st.quiet_hours_enabled,
            st.quiet_start_minute, st.quiet_end_minute, st.tz_offset_minutes,
            np.push_enabled AS event_push, np.in_app_enabled AS event_in_app
       FROM users u
       JOIN user_settings st ON st.user_id = u.id
       LEFT JOIN notification_preferences np ON np.user_id = u.id AND np.event_type = $2
      WHERE u.id = $1`,
    [input.recipientId, input.event === 'moderation' ? 'security' : input.event],
  );
  if (!prefs || prefs.status !== 'active') return;

  const inAppAllowed = input.event === 'security' || input.event === 'moderation' || (prefs.in_app_enabled && prefs.event_in_app !== false);
  let notificationId: string | null = null;
  if (inAppAllowed) {
    const data = JSON.stringify(input.data ?? {});
    let row: { id: string } | null = null;
    if (input.collapseByTarget && input.targetId) {
      row = await s.db.one<{ id: string }>(
        `UPDATE notifications SET created_at = now(), actor_id = $3, data = $4::jsonb
          WHERE id = (SELECT id FROM notifications WHERE recipient_id = $1 AND event_type = $2 AND target_id = $5 AND read_at IS NULL
                       ORDER BY created_at DESC LIMIT 1)
          RETURNING id`,
        [input.recipientId, input.event, input.actorId, data, input.targetId],
      );
    }
    row ??= await s.db.one<{ id: string }>(
      `INSERT INTO notifications (recipient_id, actor_id, event_type, target_type, target_id, data)
       VALUES ($1, $2, $3, $4, $5, $6::jsonb) RETURNING id`,
      [input.recipientId, input.actorId, input.event, input.targetType ?? null, input.targetId ?? null, data],
    );
    notificationId = row?.id ?? null;
    s.background(s.realtime.publish(input.recipientId, { type: 'notification.new', event_type: input.event }));
  }

  const pushAllowed =
    input.push && s.push.enabled && prefs.push_enabled && prefs.event_push !== false && !inQuietHours(prefs);
  if (!pushAllowed || !input.push) return;

  const devices = await s.db.query<{ id: string; fcm_token: string }>(
    `SELECT id, fcm_token FROM devices WHERE user_id = $1 ORDER BY updated_at DESC LIMIT 10`,
    [input.recipientId],
  );
  if (devices.length === 0) return;
  const body = prefs.notification_previews || !input.push.privateBody ? input.push.body : input.push.privateBody;
  const payload = {
    title: input.push.title,
    body,
    collapseKey: input.push.collapseKey,
    data: {
      event_type: input.event,
      target_type: input.targetType ?? '',
      target_id: input.targetId ?? '',
      recipient_id: input.recipientId,
      notification_id: notificationId ?? '',
      ...(input.data ?? {}),
    },
  };
  s.background(
    (async () => {
      for (const d of devices) {
        const result = await s.push.send(d.fcm_token, payload);
        if (result === 'invalid_token') {
          await s.db.query(`DELETE FROM devices WHERE id = $1`, [d.id]);
        }
      }
    })(),
  );
}
