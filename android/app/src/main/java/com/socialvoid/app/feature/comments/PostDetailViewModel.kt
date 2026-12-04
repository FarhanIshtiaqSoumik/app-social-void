package com.socialvoid.app.feature.comments

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.PostChange
import com.socialvoid.app.core.network.Comment
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.network.ReactionListItem
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.feature.post.PostActions
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class RepliesState(val items: List<Comment> = emptyList(), val nextCursor: String? = null, val loading: Boolean = false, val loaded: Boolean = false)

data class PostDetailState(
    val post: Post? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    val removed: Boolean = false,
    val comments: List<Comment> = emptyList(),
    val pinned: Comment? = null,
    val commentsCursor: String? = null,
    val commentsLoading: Boolean = false,
    val commentsError: AppError? = null,
    val replies: Map<String, RepliesState> = emptyMap(),
    val replyingTo: Comment? = null,
    val editing: Comment? = null,
    val sending: Boolean = false,
    val reactions: List<ReactionListItem>? = null,
)

@HiltViewModel
class PostDetailViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    private val route = savedState.toRoute<Route.PostDetail>()
    val postId = route.postId
    val actions = PostActions(viewModelScope, repos, toasts)
    private val _state = MutableStateFlow(PostDetailState())
    val state: StateFlow<PostDetailState> = _state.asStateFlow()
    /** Draft comment survives rotation and process death. */
    val draft = MutableStateFlow(savedState.get<String>("draft") ?: "")
    private var pendingKey: String? = savedState["pending_key"]

    init {
        load()
        viewModelScope.launch {
            repos.posts.changes.collect { change ->
                when (change) {
                    is PostChange.Updated -> if (change.post.id == postId) _state.update { it.copy(post = change.post) }
                    is PostChange.Removed -> if (change.postId == postId) _state.update { it.copy(removed = true) }
                    is PostChange.AuthorBlocked -> if (_state.value.post?.author?.id == change.userId) _state.update { it.copy(removed = true) }
                    else -> {}
                }
            }
        }
    }

    fun load() {
        _state.update { it.copy(loading = it.post == null, error = null) }
        viewModelScope.launch {
            try {
                val post = repos.posts.post(postId)
                _state.update { it.copy(post = post, loading = false) }
                loadComments(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    fun loadComments(reset: Boolean = false) {
        val s = _state.value
        if (s.commentsLoading) return
        if (!reset && s.commentsCursor == null) return
        _state.update { it.copy(commentsLoading = true, commentsError = null) }
        viewModelScope.launch {
            try {
                val page = repos.posts.comments(postId, if (reset) null else s.commentsCursor)
                _state.update {
                    val base = if (reset) emptyList() else it.comments
                    val known = base.map { c -> c.id }.toHashSet()
                    it.copy(
                        comments = base + page.items.filter { c -> c.id !in known }, pinned = if (reset) page.pinned else it.pinned,
                        commentsCursor = page.nextCursor, commentsLoading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(commentsLoading = false, commentsError = e.toAppError()) }
            }
        }
    }

    fun toggleReplies(comment: Comment) {
        val current = _state.value.replies[comment.id]
        if (current?.loaded == true && current.nextCursor == null) {
            _state.update { it.copy(replies = it.replies - comment.id) }
            return
        }
        loadReplies(comment.id)
    }

    fun loadReplies(commentId: String) {
        val current = _state.value.replies[commentId] ?: RepliesState()
        if (current.loading) return
        _state.update { it.copy(replies = it.replies + (commentId to current.copy(loading = true))) }
        viewModelScope.launch {
            try {
                val page = repos.posts.replies(commentId, current.nextCursor)
                _state.update {
                    val existing = it.replies[commentId]?.items.orEmpty()
                    val known = existing.map { c -> c.id }.toHashSet()
                    it.copy(replies = it.replies + (commentId to RepliesState(existing + page.items.filter { c -> c.id !in known }, page.nextCursor, false, true)))
                }
            } catch (e: Throwable) {
                _state.update { it.copy(replies = it.replies + (commentId to current.copy(loading = false))) }
                toasts.error(e.toAppError())
            }
        }
    }

    fun setDraft(text: String) { draft.value = text.take(2000); savedState["draft"] = draft.value }
    fun replyTo(comment: Comment?) = _state.update { it.copy(replyingTo = comment, editing = null) }
    fun startEdit(comment: Comment) { _state.update { it.copy(editing = comment, replyingTo = null) }; setDraft(comment.content) }
    fun cancelEdit() { _state.update { it.copy(editing = null) }; setDraft("") }

    fun send() {
        val text = draft.value.trim()
        val s = _state.value
        if (text.isEmpty() || s.sending) return
        _state.update { it.copy(sending = true) }
        // Reuse the same idempotency key until the comment succeeds, so retries never duplicate.
        val key = pendingKey ?: UUID.randomUUID().toString().also { pendingKey = it; savedState["pending_key"] = it }
        viewModelScope.launch {
            try {
                val editing = s.editing
                if (editing != null) {
                    val updated = repos.posts.editComment(editing.id, text)
                    replaceComment(updated)
                    _state.update { it.copy(editing = null) }
                } else {
                    val parent = s.replyingTo
                    if (parent == null) {
                        val created = repos.posts.comment(postId, text, key)
                        _state.update { it.copy(comments = listOf(created) + it.comments.filterNot { c -> c.id == created.id }) }
                    } else {
                        val rootId = parent.parentCommentId ?: parent.id
                        val created = repos.posts.reply(parent.id, text, key)
                        _state.update {
                            val r = it.replies[rootId] ?: RepliesState(loaded = true)
                            it.copy(
                                replies = it.replies + (rootId to r.copy(items = r.items.filterNot { c -> c.id == created.id } + created, loaded = true)),
                                comments = it.comments.map { c -> if (c.id == rootId) c.copy(replyCount = c.replyCount + 1) else c },
                                replyingTo = null,
                            )
                        }
                    }
                    _state.value.post?.let { p -> repos.posts.emit(PostChange.Updated(p.copy(commentCount = p.commentCount + 1))) }
                }
                pendingKey = null
                savedState.remove<String>("pending_key")
                setDraft("")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toasts.error(e.toAppError())
            } finally {
                _state.update { it.copy(sending = false) }
            }
        }
    }

    private fun replaceComment(updated: Comment) = _state.update { s ->
        s.copy(
            comments = s.comments.map { if (it.id == updated.id) updated else it },
            pinned = if (s.pinned?.id == updated.id) updated else s.pinned,
            replies = s.replies.mapValues { (_, r) -> r.copy(items = r.items.map { if (it.id == updated.id) updated else it }) },
        )
    }

    fun react(comment: Comment, reaction: String?) {
        val optimistic = comment.copy(
            myReaction = reaction,
            reactionCount = comment.reactionCount + (if (reaction != null && comment.myReaction == null) 1 else if (reaction == null && comment.myReaction != null) -1 else 0),
        )
        replaceComment(optimistic)
        viewModelScope.launch {
            try { replaceComment(repos.posts.reactComment(comment, reaction)) } catch (e: Throwable) {
                replaceComment(comment)
                toasts.error(e.toAppError())
            }
        }
    }

    fun delete(comment: Comment) = viewModelScope.launch {
        try {
            repos.posts.deleteComment(comment.id)
            _state.update { s ->
                s.copy(
                    comments = s.comments.filterNot { it.id == comment.id },
                    pinned = if (s.pinned?.id == comment.id) null else s.pinned,
                    replies = s.replies.mapValues { (_, r) -> r.copy(items = r.items.filterNot { it.id == comment.id }) },
                )
            }
            _state.value.post?.let { p -> repos.posts.emit(PostChange.Updated(p.copy(commentCount = (p.commentCount - 1).coerceAtLeast(0)))) }
            toasts.success("Comment deleted")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun pin(comment: Comment) = viewModelScope.launch {
        try {
            repos.posts.pinComment(postId, comment.id)
            loadComments(reset = true)
            toasts.success("Comment pinned")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun unpin() = viewModelScope.launch {
        try {
            repos.posts.unpinComment(postId)
            loadComments(reset = true)
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun report(comment: Comment, reason: String, details: String) = viewModelScope.launch {
        try {
            repos.posts.report("comment", comment.id, reason, details)
            toasts.success("Thanks — our moderators will review this comment.")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun showReactions() = viewModelScope.launch {
        try { _state.update { it.copy(reactions = repos.posts.reactions(postId)) } } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun hideReactions() = _state.update { it.copy(reactions = null) }
}
