package com.socialvoid.app.core.data

import android.net.Uri
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.media.MediaPolicy
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.network.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.util.UUID

/** A change to a post that every screen showing it should apply (keeps feeds consistent). */
sealed interface PostChange {
    data class Updated(val post: Post) : PostChange
    data class Removed(val postId: String) : PostChange
    data class AuthorBlocked(val userId: String) : PostChange
    data class Created(val post: Post) : PostChange
}

class PostRepository(private val ctx: AccountContext, private val uploader: MediaUploader) {
    private val api get() = ctx.api
    private val _changes = MutableSharedFlow<PostChange>(extraBufferCapacity = 32)
    val changes: SharedFlow<PostChange> = _changes.asSharedFlow()
    private val pageSerializer = Page.serializer(Post.serializer())

    fun emit(change: PostChange) { _changes.tryEmit(change) }

    /** First page comes from cache when offline; later pages always from the network. */
    suspend fun feed(scope: String, cursor: String?): Loaded<Page<Post>> {
        val key = "feed:$scope"
        return try {
            val page = apiCall { api.feed(scope, cursor) }
            if (cursor == null) ctx.writeCache(key, pageSerializer, page)
            Loaded(page, fromCache = false)
        } catch (e: Throwable) {
            val err = e.toAppError()
            val cached = if (cursor == null) ctx.readCache(key, pageSerializer) else null
            if (cached != null && err.retryable) Loaded(cached, fromCache = true, error = err) else throw err
        }
    }

    suspend fun cachedFeed(scope: String): Page<Post>? = ctx.readCache("feed:$scope", pageSerializer)

    suspend fun post(id: String): Post = apiCall { api.post(id) }.also { emit(PostChange.Updated(it)) }
    suspend fun profilePosts(userId: String, cursor: String?) = apiCall { api.profilePosts(userId, cursor) }
    suspend fun saved(cursor: String?) = apiCall { api.saved(cursor) }
    suspend fun hashtag(tag: String, cursor: String?) = apiCall { api.hashtagPosts(tag, cursor) }
    suspend fun reactions(postId: String) = apiCall { api.postReactions(postId) }.items

    /**
     * Publishing lifecycle (PRD §7.3): upload all attachments first, then publish once with a
     * stable client id + idempotency key so retries never duplicate the post.
     */
    suspend fun create(
        content: String,
        visibility: String,
        attachments: List<Uri>,
        gifUrl: String?,
        clientPostId: String,
        onProgress: (index: Int, progress: Float) -> Unit = { _, _ -> },
    ): Post {
        val mediaIds = attachments.mapIndexed { i, uri ->
            val info = uploader.describe(uri)
            uploader.upload(api, uri, MediaPolicy.purposeFor(info.mime, chat = false)) { p -> onProgress(i, p) }.id
        }
        val post = apiCall { api.createPost(CreatePostRequest(content, visibility, mediaIds, gifUrl, clientPostId), clientPostId) }
        ctx.dropCache("feed:")
        emit(PostChange.Created(post))
        return post
    }

    suspend fun update(id: String, content: String?, visibility: String?): Post =
        apiCall { api.updatePost(id, UpdatePostRequest(content, visibility)) }.also { emit(PostChange.Updated(it)) }

    suspend fun delete(id: String) {
        apiCall { api.deletePost(id) }
        emit(PostChange.Removed(id))
    }

    suspend fun react(post: Post, reaction: String?): Post {
        val state = if (reaction == null) apiCall { api.unreactPost(post.id) } else apiCall { api.reactToPost(post.id, ReactionRequest(reaction)) }
        val updated = post.copy(reactionCount = state.reactionCount, myReaction = state.myReaction, reactionSummary = state.reactionSummary)
        emit(PostChange.Updated(updated))
        return updated
    }

    suspend fun setSaved(post: Post, saved: Boolean): Post {
        if (saved) apiCall { api.savePost(post.id) } else apiCall { api.unsavePost(post.id) }
        return post.copy(saved = saved).also { emit(PostChange.Updated(it)) }
    }

    suspend fun hide(postId: String) {
        apiCall { api.hidePost(postId) }
        emit(PostChange.Removed(postId))
    }

    suspend fun share(post: Post): String {
        val res = apiCall { api.sharePost(post.id) }
        emit(PostChange.Updated(post.copy(shareCount = post.shareCount + 1)))
        return res.shareUrl
    }

    suspend fun report(targetType: String, targetId: String, reason: String, details: String) {
        apiCall { api.report(ReportRequest(targetType, targetId, reason, details)) }
    }

    // ---- comments
    suspend fun comments(postId: String, cursor: String?) = apiCall { api.comments(postId, cursor) }
    suspend fun replies(commentId: String, cursor: String?) = apiCall { api.replies(commentId, cursor) }
    suspend fun comment(postId: String, content: String, key: String = UUID.randomUUID().toString()) =
        apiCall { api.createComment(postId, CommentRequest(content), key) }
    suspend fun reply(commentId: String, content: String, key: String = UUID.randomUUID().toString()) =
        apiCall { api.createReply(commentId, CommentRequest(content), key) }
    suspend fun editComment(id: String, content: String) = apiCall { api.updateComment(id, CommentRequest(content)) }
    suspend fun deleteComment(id: String) { apiCall { api.deleteComment(id) } }
    suspend fun reactComment(comment: Comment, reaction: String?): Comment {
        val state = if (reaction == null) apiCall { api.unreactComment(comment.id) } else apiCall { api.reactToComment(comment.id, ReactionRequest(reaction)) }
        return comment.copy(reactionCount = state.reactionCount, myReaction = state.myReaction)
    }
    suspend fun pinComment(postId: String, commentId: String) { apiCall { api.pinComment(postId, PinCommentRequest(commentId)) } }
    suspend fun unpinComment(postId: String) { apiCall { api.unpinComment(postId) } }

    // ---- drafts (stored locally per account; PRD §7.3)
    suspend fun saveDraft(draft: PostDraft) = withContext(Dispatchers.IO) {
        ctx.db.drafts().put(com.socialvoid.app.core.database.DraftEntity("post", NetworkJson.json.encodeToString(PostDraft.serializer(), draft)))
    }

    suspend fun loadDraft(): PostDraft? = withContext(Dispatchers.IO) {
        ctx.db.drafts().get("post")?.let { try { NetworkJson.json.decodeFromString(PostDraft.serializer(), it.json) } catch (_: Exception) { null } }
    }

    suspend fun clearDraft() = withContext(Dispatchers.IO) { ctx.db.drafts().delete("post") }
}

@kotlinx.serialization.Serializable
data class PostDraft(
    val content: String = "",
    val visibility: String = "public",
    val attachments: List<String> = emptyList(),
    val gifUrl: String? = null,
    val clientPostId: String = UUID.randomUUID().toString(),
)

/** Optimistically applies a reaction change for instant feedback (rolled back on failure). */
fun Post.withOptimisticReaction(reaction: String?): Post {
    val had = myReaction != null
    val count = reactionCount + when {
        !had && reaction != null -> 1
        had && reaction == null -> -1
        else -> 0
    }
    return copy(myReaction = reaction, reactionCount = count.coerceAtLeast(0))
}

fun AppError.isOfflineLike(): Boolean = code == com.socialvoid.app.core.common.ErrorCode.NETWORK_ERROR || code == com.socialvoid.app.core.common.ErrorCode.NETWORK_TIMEOUT
