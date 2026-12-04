-- Social Void — initial PostgreSQL schema
-- Requires PostgreSQL 13+ (gen_random_uuid is built in). No extensions are required.

-- ============================================================================================
-- Users, identity and settings
-- ============================================================================================

CREATE TABLE users (
    id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    firebase_uid         text NOT NULL UNIQUE,
    email                text,
    email_verified       boolean NOT NULL DEFAULT false,
    username             text NOT NULL UNIQUE,
    role                 text NOT NULL DEFAULT 'user',
    status               text NOT NULL DEFAULT 'active',
    suspended_until      timestamptz,
    username_changed_at  timestamptz,
    presence_expires_at  timestamptz,
    last_seen_at         timestamptz,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT users_role_check CHECK (role IN ('user', 'moderator', 'admin')),
    CONSTRAINT users_status_check CHECK (status IN ('active', 'suspended', 'deleting', 'deleted')),
    CONSTRAINT users_username_format CHECK (username ~ '^[a-z0-9_.]{3,30}$' OR status = 'deleted'),
    CONSTRAINT users_email_lower CHECK (email IS NULL OR email = lower(email))
);

CREATE INDEX idx_users_username_prefix ON users (username text_pattern_ops);
CREATE INDEX idx_users_email ON users (email) WHERE email IS NOT NULL;

CREATE TABLE linked_accounts (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    provider      text NOT NULL,
    provider_uid  text NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT linked_accounts_provider_check CHECK (provider IN ('password', 'google.com', 'github.com')),
    CONSTRAINT linked_accounts_provider_identity_unique UNIQUE (provider, provider_uid)
);
CREATE INDEX idx_linked_accounts_user ON linked_accounts (user_id);

CREATE TABLE user_settings (
    user_id                uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    theme                  text NOT NULL DEFAULT 'system',
    message_permission     text NOT NULL DEFAULT 'everyone',
    mention_permission     text NOT NULL DEFAULT 'everyone',
    show_online            boolean NOT NULL DEFAULT true,
    read_receipts          boolean NOT NULL DEFAULT true,
    notification_previews  boolean NOT NULL DEFAULT true,
    push_enabled           boolean NOT NULL DEFAULT true,
    in_app_enabled         boolean NOT NULL DEFAULT true,
    quiet_hours_enabled    boolean NOT NULL DEFAULT false,
    quiet_start_minute     smallint NOT NULL DEFAULT 1320,
    quiet_end_minute       smallint NOT NULL DEFAULT 420,
    tz_offset_minutes      smallint NOT NULL DEFAULT 0,
    media_auto_download    text NOT NULL DEFAULT 'wifi',
    updated_at             timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT user_settings_theme_check CHECK (theme IN ('system', 'light', 'dark')),
    CONSTRAINT user_settings_message_permission_check CHECK (message_permission IN ('everyone', 'followers', 'nobody')),
    CONSTRAINT user_settings_mention_permission_check CHECK (mention_permission IN ('everyone', 'followers', 'nobody')),
    CONSTRAINT user_settings_quiet_range CHECK (quiet_start_minute BETWEEN 0 AND 1439 AND quiet_end_minute BETWEEN 0 AND 1439),
    CONSTRAINT user_settings_tz_range CHECK (tz_offset_minutes BETWEEN -840 AND 840),
    CONSTRAINT user_settings_media_check CHECK (media_auto_download IN ('always', 'wifi', 'never'))
);

CREATE TABLE notification_preferences (
    user_id         uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    event_type      text NOT NULL,
    push_enabled    boolean NOT NULL DEFAULT true,
    in_app_enabled  boolean NOT NULL DEFAULT true,
    PRIMARY KEY (user_id, event_type),
    CONSTRAINT notification_preferences_event_check CHECK (event_type IN (
        'new_follower', 'follow_request', 'follow_accepted', 'post_reaction', 'comment',
        'reply', 'mention', 'new_message', 'security'))
);

CREATE TABLE sessions (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device_id       uuid NOT NULL,
    auth_time       timestamptz NOT NULL,
    device_name     text NOT NULL DEFAULT 'Android device',
    platform        text NOT NULL DEFAULT 'android',
    app_version     text,
    country         text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    last_active_at  timestamptz NOT NULL DEFAULT now(),
    revoked_at      timestamptz,
    CONSTRAINT sessions_device_name_len CHECK (char_length(device_name) <= 100),
    CONSTRAINT sessions_user_device_unique UNIQUE (user_id, device_id)
);
CREATE INDEX idx_sessions_user ON sessions (user_id, last_active_at DESC);
CREATE INDEX idx_sessions_revoked_auth ON sessions (user_id, auth_time) WHERE revoked_at IS NOT NULL;

CREATE TABLE devices (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    session_id   uuid REFERENCES sessions (id) ON DELETE SET NULL,
    fcm_token    text NOT NULL,
    platform     text NOT NULL DEFAULT 'android',
    app_version  text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT devices_user_token_unique UNIQUE (user_id, fcm_token),
    CONSTRAINT devices_token_len CHECK (char_length(fcm_token) BETWEEN 10 AND 4096)
);
CREATE INDEX idx_devices_token ON devices (fcm_token);

-- ============================================================================================
-- Media
-- ============================================================================================

CREATE TABLE media (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id            uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    object_key          text NOT NULL UNIQUE,
    purpose             text NOT NULL,
    access_class        text NOT NULL,
    mime_type           text NOT NULL,
    declared_size       integer NOT NULL,
    size_bytes          integer,
    status              text NOT NULL DEFAULT 'pending',
    width               integer,
    height              integer,
    duration_ms         integer,
    thumbnail_media_id  uuid REFERENCES media (id) ON DELETE SET NULL,
    original_filename   text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    completed_at        timestamptz,
    CONSTRAINT media_purpose_check CHECK (purpose IN ('avatar', 'banner', 'post_image', 'post_video', 'post_gif',
        'chat_image', 'chat_video', 'chat_gif', 'chat_file', 'thumbnail')),
    CONSTRAINT media_access_check CHECK (access_class IN ('public', 'private')),
    CONSTRAINT media_status_check CHECK (status IN ('pending', 'ready', 'failed')),
    CONSTRAINT media_declared_size_nonneg CHECK (declared_size >= 0),
    CONSTRAINT media_size_nonneg CHECK (size_bytes IS NULL OR size_bytes >= 0),
    CONSTRAINT media_dimensions_nonneg CHECK ((width IS NULL OR width >= 0) AND (height IS NULL OR height >= 0)),
    CONSTRAINT media_filename_len CHECK (original_filename IS NULL OR char_length(original_filename) <= 255)
);
CREATE INDEX idx_media_owner ON media (owner_id, created_at DESC);
CREATE INDEX idx_media_pending ON media (created_at) WHERE status = 'pending';

-- ============================================================================================
-- Profiles
-- ============================================================================================

CREATE TABLE profiles (
    user_id          uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    display_name     text NOT NULL,
    bio              text NOT NULL DEFAULT '',
    avatar_media_id  uuid REFERENCES media (id) ON DELETE SET NULL,
    banner_media_id  uuid REFERENCES media (id) ON DELETE SET NULL,
    accent_color     text NOT NULL DEFAULT '#E53935',
    website          text NOT NULL DEFAULT '',
    custom_status    text NOT NULL DEFAULT '',
    is_private       boolean NOT NULL DEFAULT false,
    follower_count   integer NOT NULL DEFAULT 0,
    following_count  integer NOT NULL DEFAULT 0,
    post_count       integer NOT NULL DEFAULT 0,
    pinned_post_id   uuid,
    version          integer NOT NULL DEFAULT 1,
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT profiles_display_name_len CHECK (char_length(display_name) BETWEEN 1 AND 50),
    CONSTRAINT profiles_bio_len CHECK (char_length(bio) <= 300),
    CONSTRAINT profiles_accent_format CHECK (accent_color ~ '^#[0-9A-Fa-f]{6}$'),
    CONSTRAINT profiles_website_len CHECK (char_length(website) <= 200),
    CONSTRAINT profiles_status_len CHECK (char_length(custom_status) <= 80),
    CONSTRAINT profiles_counts_nonneg CHECK (follower_count >= 0 AND following_count >= 0 AND post_count >= 0)
);
CREATE INDEX idx_profiles_display_name ON profiles (lower(display_name) text_pattern_ops);

-- ============================================================================================
-- Posts, hashtags, comments, reactions
-- ============================================================================================

CREATE TABLE posts (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    author_id       uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    content         text NOT NULL DEFAULT '',
    visibility      text NOT NULL DEFAULT 'public',
    gif_url         text,
    reaction_count  integer NOT NULL DEFAULT 0,
    comment_count   integer NOT NULL DEFAULT 0,
    share_count     integer NOT NULL DEFAULT 0,
    status          text NOT NULL DEFAULT 'active',
    client_post_id  text,
    edited_at       timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    content_tsv     tsvector GENERATED ALWAYS AS (to_tsvector('simple', coalesce(content, ''))) STORED,
    CONSTRAINT posts_visibility_check CHECK (visibility IN ('public', 'followers', 'private')),
    CONSTRAINT posts_status_check CHECK (status IN ('active', 'removed', 'deleted')),
    CONSTRAINT posts_content_len CHECK (char_length(content) <= 5000),
    CONSTRAINT posts_gif_len CHECK (gif_url IS NULL OR char_length(gif_url) <= 1000),
    CONSTRAINT posts_counts_nonneg CHECK (reaction_count >= 0 AND comment_count >= 0 AND share_count >= 0),
    CONSTRAINT posts_client_id_unique UNIQUE (author_id, client_post_id)
);
CREATE INDEX idx_posts_created ON posts (created_at DESC, id DESC);
CREATE INDEX idx_posts_author ON posts (author_id, created_at DESC);
CREATE INDEX idx_posts_tsv ON posts USING GIN (content_tsv);

ALTER TABLE profiles
    ADD CONSTRAINT profiles_pinned_post_fk FOREIGN KEY (pinned_post_id) REFERENCES posts (id) ON DELETE SET NULL;

CREATE TABLE post_media (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    post_id   uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    media_id  uuid NOT NULL REFERENCES media (id) ON DELETE CASCADE,
    position  smallint NOT NULL,
    CONSTRAINT post_media_position_unique UNIQUE (post_id, position),
    CONSTRAINT post_media_media_unique UNIQUE (post_id, media_id),
    CONSTRAINT post_media_position_range CHECK (position BETWEEN 0 AND 9)
);
CREATE INDEX idx_post_media_media ON post_media (media_id);

CREATE TABLE hashtags (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    normalized_name  text NOT NULL UNIQUE,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT hashtags_name_format CHECK (normalized_name ~ '^[a-z0-9_]{1,50}$')
);
CREATE INDEX idx_hashtags_prefix ON hashtags (normalized_name text_pattern_ops);

CREATE TABLE post_hashtags (
    post_id     uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    hashtag_id  uuid NOT NULL REFERENCES hashtags (id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (post_id, hashtag_id)
);
CREATE INDEX idx_post_hashtags_tag ON post_hashtags (hashtag_id, created_at DESC);

CREATE TABLE comments (
    id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    post_id            uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    author_id          uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    parent_comment_id  uuid REFERENCES comments (id) ON DELETE CASCADE,
    reply_to_user_id   uuid REFERENCES users (id) ON DELETE SET NULL,
    content            text NOT NULL,
    reaction_count     integer NOT NULL DEFAULT 0,
    reply_count        integer NOT NULL DEFAULT 0,
    is_pinned          boolean NOT NULL DEFAULT false,
    status             text NOT NULL DEFAULT 'active',
    edited_at          timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT comments_status_check CHECK (status IN ('active', 'removed', 'deleted')),
    CONSTRAINT comments_content_len CHECK (char_length(content) <= 2000),
    CONSTRAINT comments_not_self_parent CHECK (parent_comment_id IS NULL OR parent_comment_id <> id),
    CONSTRAINT comments_counts_nonneg CHECK (reaction_count >= 0 AND reply_count >= 0),
    CONSTRAINT comments_pinned_root CHECK (NOT is_pinned OR parent_comment_id IS NULL)
);
CREATE INDEX idx_comments_post ON comments (post_id, created_at DESC);
CREATE INDEX idx_comments_parent ON comments (parent_comment_id, created_at ASC);
CREATE UNIQUE INDEX idx_comments_one_pinned_per_post ON comments (post_id) WHERE is_pinned;

-- A reply must reference a root comment of the same post (one real reply depth, no cycles).
CREATE FUNCTION sv_validate_comment_parent() RETURNS trigger AS $$
DECLARE
    parent_post uuid;
    parent_parent uuid;
BEGIN
    IF NEW.parent_comment_id IS NULL THEN
        RETURN NEW;
    END IF;
    SELECT post_id, parent_comment_id INTO parent_post, parent_parent FROM comments WHERE id = NEW.parent_comment_id;
    IF parent_post IS NULL THEN
        RAISE EXCEPTION 'parent comment does not exist' USING ERRCODE = '23503';
    END IF;
    IF parent_post <> NEW.post_id THEN
        RAISE EXCEPTION 'parent comment belongs to another post' USING ERRCODE = '23514';
    END IF;
    IF parent_parent IS NOT NULL THEN
        RAISE EXCEPTION 'replies must reference a root comment' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_comments_validate_parent
    BEFORE INSERT OR UPDATE OF parent_comment_id, post_id ON comments
    FOR EACH ROW EXECUTE FUNCTION sv_validate_comment_parent();

CREATE TABLE reactions (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    target_type  text NOT NULL,
    target_id    uuid NOT NULL,
    reaction     text NOT NULL DEFAULT 'like',
    created_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT reactions_target_check CHECK (target_type IN ('post', 'comment')),
    CONSTRAINT reactions_reaction_check CHECK (reaction IN ('like', 'love', 'haha', 'wow', 'sad', 'angry')),
    CONSTRAINT reactions_user_target_unique UNIQUE (user_id, target_type, target_id)
);
CREATE INDEX idx_reactions_target ON reactions (target_type, target_id, created_at DESC);

CREATE TABLE saved_posts (
    user_id     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    post_id     uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, post_id)
);
CREATE INDEX idx_saved_posts_user ON saved_posts (user_id, created_at DESC);

CREATE TABLE hidden_posts (
    user_id     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    post_id     uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, post_id)
);

-- ============================================================================================
-- Social graph
-- ============================================================================================

CREATE TABLE follows (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    follower_id   uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    following_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status        text NOT NULL DEFAULT 'accepted',
    created_at    timestamptz NOT NULL DEFAULT now(),
    accepted_at   timestamptz,
    CONSTRAINT follows_status_check CHECK (status IN ('pending', 'accepted')),
    CONSTRAINT follows_not_self CHECK (follower_id <> following_id),
    CONSTRAINT follows_unique UNIQUE (follower_id, following_id)
);
CREATE INDEX idx_follows_follower ON follows (follower_id, status);
CREATE INDEX idx_follows_following ON follows (following_id, status);

CREATE TABLE blocks (
    blocker_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT blocks_not_self CHECK (blocker_id <> blocked_id)
);
CREATE INDEX idx_blocks_blocked ON blocks (blocked_id);

-- ============================================================================================
-- Messaging
-- ============================================================================================

CREATE TABLE conversations (
    id                     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    type                   text NOT NULL DEFAULT 'direct',
    direct_key             text UNIQUE,
    last_message_sequence  integer NOT NULL DEFAULT 0,
    last_message_id        uuid,
    last_message_at        timestamptz,
    created_at             timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT conversations_type_check CHECK (type IN ('direct')),
    CONSTRAINT conversations_direct_key CHECK (type <> 'direct' OR direct_key IS NOT NULL),
    CONSTRAINT conversations_sequence_nonneg CHECK (last_message_sequence >= 0)
);

CREATE TABLE conversation_members (
    conversation_id     uuid NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    joined_at           timestamptz NOT NULL DEFAULT now(),
    muted               boolean NOT NULL DEFAULT false,
    archived            boolean NOT NULL DEFAULT false,
    pinned              boolean NOT NULL DEFAULT false,
    delivered_sequence  integer NOT NULL DEFAULT 0,
    read_sequence       integer NOT NULL DEFAULT 0,
    cleared_sequence    integer NOT NULL DEFAULT 0,
    PRIMARY KEY (conversation_id, user_id),
    CONSTRAINT conversation_members_cursors_nonneg CHECK (delivered_sequence >= 0 AND read_sequence >= 0 AND cleared_sequence >= 0)
);
CREATE INDEX idx_conversation_members_user ON conversation_members (user_id, conversation_id);

-- The initial product supports direct conversations with exactly two participants.
CREATE FUNCTION sv_limit_direct_members() RETURNS trigger AS $$
DECLARE
    member_count integer;
    conv_type text;
BEGIN
    SELECT type INTO conv_type FROM conversations WHERE id = NEW.conversation_id;
    IF conv_type = 'direct' THEN
        SELECT count(*) INTO member_count FROM conversation_members WHERE conversation_id = NEW.conversation_id;
        IF member_count >= 2 THEN
            RAISE EXCEPTION 'direct conversations have exactly two participants' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_conversation_members_limit
    BEFORE INSERT ON conversation_members
    FOR EACH ROW EXECUTE FUNCTION sv_limit_direct_members();

CREATE TABLE messages (
    id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id      uuid NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    sender_id            uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_message_id    text NOT NULL,
    sequence             integer NOT NULL,
    message_type         text NOT NULL DEFAULT 'text',
    content              text NOT NULL DEFAULT '',
    gif_url              text,
    reply_to_message_id  uuid REFERENCES messages (id) ON DELETE SET NULL,
    status               text NOT NULL DEFAULT 'active',
    client_created_at    timestamptz,
    edited_at            timestamptz,
    deleted_at           timestamptz,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT messages_type_check CHECK (message_type IN ('text', 'image', 'video', 'file', 'gif', 'system')),
    CONSTRAINT messages_status_check CHECK (status IN ('active', 'deleted')),
    CONSTRAINT messages_content_len CHECK (char_length(content) <= 4000),
    CONSTRAINT messages_client_id_len CHECK (char_length(client_message_id) BETWEEN 8 AND 64),
    CONSTRAINT messages_sequence_positive CHECK (sequence > 0),
    CONSTRAINT messages_sequence_unique UNIQUE (conversation_id, sequence),
    CONSTRAINT messages_client_id_unique UNIQUE (conversation_id, sender_id, client_message_id)
);
CREATE INDEX idx_messages_conversation ON messages (conversation_id, sequence DESC);
CREATE INDEX idx_messages_updated ON messages (conversation_id, updated_at);

ALTER TABLE conversations
    ADD CONSTRAINT conversations_last_message_fk FOREIGN KEY (last_message_id) REFERENCES messages (id) ON DELETE SET NULL;

CREATE TABLE message_attachments (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    message_id  uuid NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    media_id    uuid NOT NULL REFERENCES media (id) ON DELETE CASCADE,
    position    smallint NOT NULL DEFAULT 0,
    CONSTRAINT message_attachments_unique UNIQUE (message_id, media_id),
    CONSTRAINT message_attachments_position_range CHECK (position BETWEEN 0 AND 9)
);
CREATE INDEX idx_message_attachments_media ON message_attachments (media_id);

CREATE TABLE message_edits (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    message_id        uuid NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    previous_content  text NOT NULL,
    edited_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_message_edits_message ON message_edits (message_id, edited_at DESC);

-- ============================================================================================
-- Notifications, reports, moderation
-- ============================================================================================

CREATE TABLE notifications (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    actor_id      uuid REFERENCES users (id) ON DELETE CASCADE,
    event_type    text NOT NULL,
    target_type   text,
    target_id     uuid,
    data          jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at    timestamptz NOT NULL DEFAULT now(),
    read_at       timestamptz,
    CONSTRAINT notifications_event_check CHECK (event_type IN (
        'new_follower', 'follow_request', 'follow_accepted', 'post_reaction', 'comment',
        'reply', 'mention', 'new_message', 'security', 'moderation'))
);
CREATE INDEX idx_notifications_recipient ON notifications (recipient_id, created_at DESC);
CREATE INDEX idx_notifications_unread ON notifications (recipient_id) WHERE read_at IS NULL;

CREATE TABLE reports (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    target_type  text NOT NULL,
    target_id    uuid NOT NULL,
    target_user_id uuid REFERENCES users (id) ON DELETE SET NULL,
    reason       text NOT NULL,
    details      text NOT NULL DEFAULT '',
    status       text NOT NULL DEFAULT 'open',
    resolution   text,
    reviewed_by  uuid REFERENCES users (id) ON DELETE SET NULL,
    reviewed_at  timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT reports_target_check CHECK (target_type IN ('user', 'post', 'comment', 'message', 'media')),
    CONSTRAINT reports_reason_check CHECK (reason IN ('spam', 'harassment', 'impersonation', 'inappropriate', 'privacy', 'other')),
    CONSTRAINT reports_status_check CHECK (status IN ('open', 'reviewing', 'resolved', 'dismissed')),
    CONSTRAINT reports_details_len CHECK (char_length(details) <= 1000)
);
CREATE UNIQUE INDEX idx_reports_one_open_per_target ON reports (reporter_id, target_type, target_id)
    WHERE status IN ('open', 'reviewing');
CREATE INDEX idx_reports_queue ON reports (status, created_at);
CREATE INDEX idx_reports_target ON reports (target_type, target_id);

CREATE TABLE moderation_actions (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    moderator_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    target_user_id  uuid REFERENCES users (id) ON DELETE SET NULL,
    report_id       uuid REFERENCES reports (id) ON DELETE SET NULL,
    action          text NOT NULL,
    target_type     text,
    target_id       uuid,
    reason          text NOT NULL DEFAULT '',
    expires_at      timestamptz,
    reversed_at     timestamptz,
    reversed_by     uuid REFERENCES users (id) ON DELETE SET NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT moderation_actions_action_check CHECK (action IN ('dismiss', 'warn', 'remove_content',
        'restore_content', 'suspend_temporary', 'suspend_permanent', 'unsuspend', 'set_role'))
);
CREATE INDEX idx_moderation_actions_user ON moderation_actions (target_user_id, created_at DESC);

-- ============================================================================================
-- Drafts, idempotency, rate limiting, deletion audit
-- ============================================================================================

CREATE TABLE drafts (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    type        text NOT NULL,
    content     jsonb NOT NULL DEFAULT '{}'::jsonb,
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT drafts_type_check CHECK (type IN ('post')),
    CONSTRAINT drafts_user_type_unique UNIQUE (user_id, type)
);

CREATE TABLE idempotency_keys (
    user_id          uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    key              text NOT NULL,
    route            text NOT NULL,
    response_status  integer NOT NULL,
    response_body    jsonb NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, key),
    CONSTRAINT idempotency_key_len CHECK (char_length(key) BETWEEN 8 AND 100)
);
CREATE INDEX idx_idempotency_created ON idempotency_keys (created_at);

CREATE TABLE rate_limit_counters (
    bucket_key    text NOT NULL,
    window_start  timestamptz NOT NULL,
    count         integer NOT NULL DEFAULT 0,
    expires_at    timestamptz NOT NULL,
    PRIMARY KEY (bucket_key, window_start)
);
CREATE INDEX idx_rate_limit_expires ON rate_limit_counters (expires_at);

CREATE TABLE account_deletions (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_ref_hash  text NOT NULL,
    requested_at   timestamptz NOT NULL DEFAULT now(),
    completed_at   timestamptz
);

-- ============================================================================================
-- Counter maintenance triggers (keep denormalised counts consistent inside each transaction)
-- ============================================================================================

CREATE FUNCTION sv_posts_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NEW.status = 'active' THEN
        UPDATE profiles SET post_count = post_count + 1 WHERE user_id = NEW.author_id;
    ELSIF TG_OP = 'DELETE' AND OLD.status = 'active' THEN
        UPDATE profiles SET post_count = GREATEST(post_count - 1, 0) WHERE user_id = OLD.author_id;
    ELSIF TG_OP = 'UPDATE' AND OLD.status IS DISTINCT FROM NEW.status THEN
        IF OLD.status = 'active' THEN
            UPDATE profiles SET post_count = GREATEST(post_count - 1, 0) WHERE user_id = NEW.author_id;
        ELSIF NEW.status = 'active' THEN
            UPDATE profiles SET post_count = post_count + 1 WHERE user_id = NEW.author_id;
        END IF;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_posts_count AFTER INSERT OR UPDATE OF status OR DELETE ON posts
    FOR EACH ROW EXECUTE FUNCTION sv_posts_count();

CREATE FUNCTION sv_comments_count() RETURNS trigger AS $$
DECLARE
    delta integer := 0;
    rec comments;
BEGIN
    IF TG_OP = 'INSERT' THEN
        rec := NEW;
        IF NEW.status = 'active' THEN delta := 1; END IF;
    ELSIF TG_OP = 'DELETE' THEN
        rec := OLD;
        IF OLD.status = 'active' THEN delta := -1; END IF;
    ELSE
        rec := NEW;
        IF OLD.status = 'active' AND NEW.status <> 'active' THEN delta := -1;
        ELSIF OLD.status <> 'active' AND NEW.status = 'active' THEN delta := 1;
        END IF;
    END IF;
    IF delta <> 0 THEN
        UPDATE posts SET comment_count = GREATEST(comment_count + delta, 0) WHERE id = rec.post_id;
        IF rec.parent_comment_id IS NOT NULL THEN
            UPDATE comments SET reply_count = GREATEST(reply_count + delta, 0) WHERE id = rec.parent_comment_id;
        END IF;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_comments_count AFTER INSERT OR UPDATE OF status OR DELETE ON comments
    FOR EACH ROW EXECUTE FUNCTION sv_comments_count();

CREATE FUNCTION sv_reactions_count() RETURNS trigger AS $$
DECLARE
    delta integer;
    rec reactions;
BEGIN
    IF TG_OP = 'INSERT' THEN rec := NEW; delta := 1; ELSE rec := OLD; delta := -1; END IF;
    IF rec.target_type = 'post' THEN
        UPDATE posts SET reaction_count = GREATEST(reaction_count + delta, 0) WHERE id = rec.target_id;
    ELSE
        UPDATE comments SET reaction_count = GREATEST(reaction_count + delta, 0) WHERE id = rec.target_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_reactions_count AFTER INSERT OR DELETE ON reactions
    FOR EACH ROW EXECUTE FUNCTION sv_reactions_count();

CREATE FUNCTION sv_cleanup_reactions() RETURNS trigger AS $$
BEGIN
    DELETE FROM reactions WHERE target_type = TG_ARGV[0] AND target_id = OLD.id;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_posts_cleanup_reactions AFTER DELETE ON posts
    FOR EACH ROW EXECUTE FUNCTION sv_cleanup_reactions('post');
CREATE TRIGGER trg_comments_cleanup_reactions AFTER DELETE ON comments
    FOR EACH ROW EXECUTE FUNCTION sv_cleanup_reactions('comment');

CREATE FUNCTION sv_follows_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP IN ('UPDATE', 'DELETE') AND OLD.status = 'accepted' THEN
        UPDATE profiles SET follower_count = GREATEST(follower_count - 1, 0) WHERE user_id = OLD.following_id;
        UPDATE profiles SET following_count = GREATEST(following_count - 1, 0) WHERE user_id = OLD.follower_id;
    END IF;
    IF TG_OP IN ('UPDATE', 'INSERT') AND NEW.status = 'accepted' THEN
        UPDATE profiles SET follower_count = follower_count + 1 WHERE user_id = NEW.following_id;
        UPDATE profiles SET following_count = following_count + 1 WHERE user_id = NEW.follower_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_follows_count AFTER INSERT OR UPDATE OF status OR DELETE ON follows
    FOR EACH ROW EXECUTE FUNCTION sv_follows_count();
