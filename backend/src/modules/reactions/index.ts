import type { Scope } from '../../services/scope';
import { Errors } from '../../utils/errors';

export const REACTIONS = ['like', 'love', 'haha', 'wow', 'sad', 'angry'] as const;
export type Reaction = (typeof REACTIONS)[number];

/**
 * Sets the viewer's reaction on a target. One reaction per user per target is enforced by a unique
 * constraint, so double taps / retries can never create duplicates. Returns true if newly created.
 */
export async function setReaction(s: Scope, userId: string, targetType: 'post' | 'comment', targetId: string, reaction: Reaction) {
  const row = await s.db.one<{ inserted: boolean }>(
    `INSERT INTO reactions (user_id, target_type, target_id, reaction) VALUES ($1, $2, $3, $4)
     ON CONFLICT (user_id, target_type, target_id) DO UPDATE SET reaction = EXCLUDED.reaction
     RETURNING (xmax = 0) AS inserted`,
    [userId, targetType, targetId, reaction],
  );
  if (!row) throw Errors.notFound();
  return row.inserted;
}

export async function removeReaction(s: Scope, userId: string, targetType: 'post' | 'comment', targetId: string) {
  await s.db.query(`DELETE FROM reactions WHERE user_id = $1 AND target_type = $2 AND target_id = $3`, [userId, targetType, targetId]);
}

export async function reactionState(s: Scope, userId: string, targetType: 'post' | 'comment', targetId: string) {
  const table = targetType === 'post' ? 'posts' : 'comments';
  const row = await s.db.one<{ reaction_count: number; my_reaction: string | null }>(
    `SELECT t.reaction_count, (SELECT reaction FROM reactions WHERE user_id = $1 AND target_type = $2 AND target_id = t.id) AS my_reaction
       FROM ${table} t WHERE t.id = $3`,
    [userId, targetType, targetId],
  );
  return { reaction_count: row?.reaction_count ?? 0, my_reaction: row?.my_reaction ?? null };
}
