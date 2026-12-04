package com.socialvoid.app.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// Property names are converted to snake_case by the JSON naming strategy (see NetworkModule).

@Serializable
data class ApiMeta(val requestId: String? = null, val timestamp: String? = null)

@Serializable
data class ApiErrorBody(
    val code: String = "UNKNOWN_ERROR",
    val message: String = "",
    val details: JsonObject? = null,
    val retryable: Boolean = false,
)

@Serializable
data class ApiEnvelope<T>(
    val success: Boolean = false,
    val data: T? = null,
    val error: ApiErrorBody? = null,
    val meta: ApiMeta? = null,
)

@Serializable
data class Page<T>(val items: List<T> = emptyList(), val nextCursor: String? = null)

// ---------------------------------------------------------------- users & accounts

@Serializable
data class UserSummary(
    val id: String = "",
    val username: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    val accentColor: String = "#E53935",
    val isDeleted: Boolean = false,
)

@Serializable
data class Identity(val email: String? = null, val emailVerified: Boolean = false, val signInProvider: String? = null)

@Serializable
data class OwnProfile(
    val displayName: String = "",
    val bio: String = "",
    val avatarUrl: String? = null,
    val avatarMediaId: String? = null,
    val bannerUrl: String? = null,
    val bannerMediaId: String? = null,
    val accentColor: String = "#E53935",
    val website: String = "",
    val customStatus: String = "",
    val isPrivate: Boolean = false,
    val followerCount: Int = 0,
    val followingCount: Int = 0,
    val postCount: Int = 0,
    val version: Int = 1,
)

@Serializable
data class LinkedProvider(val id: String = "", val provider: String = "", val createdAt: String? = null)

@Serializable
data class Account(
    val id: String,
    val email: String? = null,
    val emailVerified: Boolean = false,
    val username: String,
    val role: String = "user",
    val status: String = "active",
    val createdAt: String? = null,
    val usernameChangedAt: String? = null,
    val sessionId: String? = null,
    val profile: OwnProfile = OwnProfile(),
    val settings: Settings = Settings(),
    val linkedProviders: List<LinkedProvider> = emptyList(),
    val unreadNotifications: Int = 0,
    val pendingFollowRequests: Int = 0,
) {
    val summary: UserSummary
        get() = UserSummary(id, username, profile.displayName.ifBlank { username }, profile.avatarUrl, profile.accentColor)
    val isModerator: Boolean get() = role == "moderator" || role == "admin"
}

@Serializable
data class MeResponse(val registered: Boolean = false, val identity: Identity? = null, val account: Account? = null)

@Serializable
data class RegisterRequest(val username: String, val displayName: String)

@Serializable
data class UsernameCheck(val username: String = "", val available: Boolean = false, val reason: String? = null)

@Serializable
data class UpdateAccountRequest(val username: String)

@Serializable
data class SessionInfo(
    val id: String,
    val deviceName: String? = null,
    val platform: String? = null,
    val appVersion: String? = null,
    val country: String? = null,
    val createdAt: String? = null,
    val lastActiveAt: String? = null,
    val current: Boolean = false,
)

@Serializable
data class ItemsResponse<T>(val items: List<T> = emptyList())

@Serializable
data class CountResponse(val revoked: Int = 0)

@Serializable
data class DeleteAccountRequest(val confirmation: String = "DELETE")

@Serializable
data class EventPreference(val eventType: String, val pushEnabled: Boolean = true, val inAppEnabled: Boolean = true)

@Serializable
data class Settings(
    val theme: String = "system",
    val messagePermission: String = "everyone",
    val mentionPermission: String = "everyone",
    val showOnline: Boolean = true,
    val readReceipts: Boolean = true,
    val notificationPreviews: Boolean = true,
    val pushEnabled: Boolean = true,
    val inAppEnabled: Boolean = true,
    val quietHoursEnabled: Boolean = false,
    val quietStartMinute: Int = 22 * 60,
    val quietEndMinute: Int = 7 * 60,
    val tzOffsetMinutes: Int = 0,
    val mediaAutoDownload: String = "wifi",
    val events: List<EventPreference> = emptyList(),
)

@Serializable
data class FcmTokenRequest(val token: String, val appVersion: String? = null)

@Serializable
data class Presence(val state: String = "hidden", val lastSeenAt: String? = null)

@Serializable
data class DraftContent(val text: String = "", val visibility: String = "public", val gifUrl: String? = null)

@Serializable
data class DraftBody(val content: DraftContent = DraftContent(), val updatedAt: String? = null)

@Serializable
data class FcmTokenRemoval(val token: String)

// ---------------------------------------------------------------- profiles

@Serializable
data class Relationship(
    val blockedByMe: Boolean = false,
    val blocksMe: Boolean = false,
    val following: String = "none",
    val followsMe: Boolean = false,
)

@Serializable
data class Profile(
    val user: UserSummary,
    val bio: String = "",
    val bannerUrl: String? = null,
    val website: String = "",
    val customStatus: String = "",
    val isPrivate: Boolean = false,
    val followerCount: Int = 0,
    val followingCount: Int = 0,
    val postCount: Int = 0,
    val joinedAt: String? = null,
    val isSelf: Boolean = false,
    val canViewContent: Boolean = true,
    val relationship: Relationship = Relationship(),
    val pinnedPostId: String? = null,
    val version: Int? = null,
)

@Serializable
data class FollowListItem(val user: UserSummary, val myFollowStatus: String = "none", val isSelf: Boolean = false)

@Serializable
data class FollowRequestItem(val id: String = "", val user: UserSummary, val createdAt: String? = null)

@Serializable
data class FollowStatus(val status: String = "none")

@Serializable
data class UpdateProfileRequest(
    val displayName: String? = null,
    val bio: String? = null,
    val avatarMediaId: String? = null,
    val bannerMediaId: String? = null,
    val accentColor: String? = null,
    val website: String? = null,
    val customStatus: String? = null,
    val isPrivate: Boolean? = null,
    val version: Int? = null,
)

// ---------------------------------------------------------------- media

@Serializable
data class Media(
    val id: String,
    val url: String,
    val thumbnailUrl: String? = null,
    val mimeType: String = "",
    val kind: String = "image",
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val filename: String? = null,
    val status: String? = null,
)

@Serializable
data class UploadIntentRequest(
    val purpose: String,
    val mimeType: String,
    val sizeBytes: Long,
    val filename: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
)

@Serializable
data class UploadIntent(
    val mediaId: String,
    val uploadUrl: String,
    val method: String = "PUT",
    val headers: Map<String, String> = emptyMap(),
    val expiresAt: String? = null,
    val maxBytes: Long = 0,
)

@Serializable
data class CompleteUploadRequest(val width: Int? = null, val height: Int? = null, val durationMs: Long? = null)

@Serializable
data class DownloadLink(val url: String, val expiresAt: String? = null, val filename: String? = null, val mimeType: String? = null, val sizeBytes: Long? = null)

@Serializable
data class ResolveGifRequest(val url: String, val context: String)

@Serializable
data class ResolvedGif(
    val resolved: Boolean = false,
    val kind: String? = null,
    val gifUrl: String? = null,
    val media: Media? = null,
    val provider: String? = null,
    val originalUrl: String? = null,
)

// ---------------------------------------------------------------- posts & comments

@Serializable
data class ReactionCount(val reaction: String, val count: Int)

@Serializable
data class Post(
    val id: String,
    val author: UserSummary,
    val content: String = "",
    val visibility: String = "public",
    val gifUrl: String? = null,
    val media: List<Media> = emptyList(),
    val reactionCount: Int = 0,
    val commentCount: Int = 0,
    val shareCount: Int = 0,
    val reactionSummary: List<ReactionCount> = emptyList(),
    val myReaction: String? = null,
    val saved: Boolean = false,
    val pinned: Boolean = false,
    val isOwn: Boolean = false,
    val editedAt: String? = null,
    val createdAt: String? = null,
    val shareUrl: String? = null,
)

@Serializable
data class CreatePostRequest(
    val content: String,
    val visibility: String,
    val mediaIds: List<String> = emptyList(),
    val gifUrl: String? = null,
    val clientPostId: String,
)

@Serializable
data class UpdatePostRequest(val content: String? = null, val visibility: String? = null)

@Serializable
data class ReactionRequest(val reaction: String)

@Serializable
data class ReactionState(val reactionCount: Int = 0, val myReaction: String? = null, val reactionSummary: List<ReactionCount> = emptyList())

@Serializable
data class ReactionListItem(val reaction: String, val createdAt: String? = null, val user: UserSummary)

@Serializable
data class ShareResponse(val shareUrl: String = "")

@Serializable
data class Comment(
    val id: String,
    val postId: String,
    val parentCommentId: String? = null,
    val author: UserSummary,
    val replyToUser: UserSummary? = null,
    val content: String = "",
    val isDeleted: Boolean = false,
    val reactionCount: Int = 0,
    val replyCount: Int = 0,
    val isPinned: Boolean = false,
    val myReaction: String? = null,
    val isOwn: Boolean = false,
    val canPin: Boolean = false,
    val canDelete: Boolean = false,
    val editedAt: String? = null,
    val createdAt: String? = null,
)

@Serializable
data class CommentPage(val items: List<Comment> = emptyList(), val nextCursor: String? = null, val pinned: Comment? = null)

@Serializable
data class CommentRequest(val content: String)

@Serializable
data class PinCommentRequest(val commentId: String)

@Serializable
data class HashtagCount(val name: String, val postCount: Int = 0, val people: Int = 0)

// ---------------------------------------------------------------- search & trending

@Serializable
data class PersonResult(val user: UserSummary, val isPrivate: Boolean = false, val followerCount: Int = 0, val myFollowStatus: String = "none", val newFollowers: Int = 0)

@Serializable
data class SearchResults(
    val query: String = "",
    val people: List<PersonResult> = emptyList(),
    val hashtags: List<HashtagCount> = emptyList(),
    val posts: List<Post> = emptyList(),
)

@Serializable
data class TrendingResults(
    val type: String = "posts",
    val posts: List<Post> = emptyList(),
    val hashtags: List<HashtagCount> = emptyList(),
    val people: List<PersonResult> = emptyList(),
)

// ---------------------------------------------------------------- notifications

@Serializable
data class AppNotification(
    val id: String,
    val eventType: String,
    val targetType: String? = null,
    val targetId: String? = null,
    val data: JsonObject = JsonObject(emptyMap()),
    val actor: UserSummary? = null,
    val createdAt: String? = null,
    val readAt: String? = null,
)

@Serializable
data class NotificationPage(val items: List<AppNotification> = emptyList(), val unreadCount: Int = 0, val nextCursor: String? = null)

@Serializable
data class UnreadCount(val unreadCount: Int = 0)

// ---------------------------------------------------------------- moderation

@Serializable
data class ReportRequest(val targetType: String, val targetId: String, val reason: String, val details: String = "")

@Serializable
data class MessageReportRequest(val reason: String, val details: String = "")

@Serializable
data class BlockedItem(val user: UserSummary, val blockedAt: String? = null)

// ---------------------------------------------------------------- conversations & messages

@Serializable
data class LastMessage(
    val id: String,
    val senderId: String,
    val isOwn: Boolean = false,
    val preview: String = "",
    val messageType: String = "text",
    val sequence: Long = 0,
    val createdAt: String? = null,
)

@Serializable
data class Conversation(
    val id: String,
    val type: String = "direct",
    val peer: UserSummary = UserSummary(),
    val lastMessage: LastMessage? = null,
    val lastMessageSequence: Long = 0,
    val lastActivityAt: String? = null,
    val unreadCount: Int = 0,
    val muted: Boolean = false,
    val archived: Boolean = false,
    val pinned: Boolean = false,
    val readSequence: Long = 0,
    val clearedSequence: Long = 0,
    val peerDeliveredSequence: Long = 0,
    val peerReadSequence: Long? = null,
    val blockedByMe: Boolean = false,
    val blocksMe: Boolean = false,
    val canSend: Boolean = true,
)

@Serializable
data class StartConversationRequest(val userId: String)

@Serializable
data class ReplyPreview(val id: String, val senderId: String, val messageType: String = "text", val status: String = "active", val content: String = "")

@Serializable
data class Message(
    val id: String,
    val clientMessageId: String,
    val conversationId: String,
    val senderId: String,
    val sequence: Long,
    val messageType: String = "text",
    val content: String = "",
    val gifUrl: String? = null,
    val attachments: List<Media> = emptyList(),
    val replyTo: ReplyPreview? = null,
    val isDeleted: Boolean = false,
    val clientCreatedAt: String? = null,
    val editedAt: String? = null,
    val deletedAt: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val duplicate: Boolean = false,
)

@Serializable
data class MessagePage(
    val items: List<Message> = emptyList(),
    val hasMore: Boolean = false,
    val lastMessageSequence: Long = 0,
    val peerReadSequence: Long? = null,
    val peerDeliveredSequence: Long = 0,
    val serverTime: String? = null,
)

@Serializable
data class SendMessageRequest(
    val clientMessageId: String,
    val messageType: String = "text",
    val content: String = "",
    val attachmentIds: List<String> = emptyList(),
    val replyToMessageId: String? = null,
    val gifUrl: String? = null,
    val clientCreatedAt: String? = null,
)

@Serializable
data class EditMessageRequest(val content: String)

@Serializable
data class CursorRequest(val upToSequence: Long)

@Serializable
data class CursorResponse(val readSequence: Long = 0, val deliveredSequence: Long = 0)

@Serializable
data class FlagRequest(val value: Boolean)

@Serializable
data class OkResponse(val ok: Boolean = true)
