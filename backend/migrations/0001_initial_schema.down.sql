-- Rollback for 0001_initial_schema. DESTROYS ALL DATA. Never run automatically in production.
DROP TABLE IF EXISTS account_deletions, rate_limit_counters, idempotency_keys, drafts, moderation_actions,
    reports, notifications, message_edits, message_attachments CASCADE;
ALTER TABLE IF EXISTS conversations DROP CONSTRAINT IF EXISTS conversations_last_message_fk;
DROP TABLE IF EXISTS messages, conversation_members, conversations, blocks, follows, hidden_posts, saved_posts,
    reactions, comments, post_hashtags, hashtags, post_media CASCADE;
ALTER TABLE IF EXISTS profiles DROP CONSTRAINT IF EXISTS profiles_pinned_post_fk;
DROP TABLE IF EXISTS posts, profiles, media, devices, sessions, notification_preferences, user_settings,
    linked_accounts, users CASCADE;
DROP FUNCTION IF EXISTS sv_validate_comment_parent, sv_limit_direct_members, sv_posts_count, sv_comments_count,
    sv_reactions_count, sv_cleanup_reactions, sv_follows_count CASCADE;
