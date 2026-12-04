package com.socialvoid.app.feature.post

import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.PostChange
import com.socialvoid.app.core.data.Repositories
import com.socialvoid.app.core.data.isOfflineLike
import com.socialvoid.app.core.data.withOptimisticReaction
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.ToastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Post interactions shared by every list that shows posts (feed, profile, saved, search…). */
class PostActions(
    private val scope: CoroutineScope,
    private val repos: Repositories,
    private val toasts: ToastManager,
) {
    private val inFlightReactions = mutableSetOf<String>()

    /** Keeps [list] in sync with post changes made anywhere in the app. */
    fun bind(list: PagedList<Post>, acceptCreated: Boolean = false) {
        scope.launch {
            repos.posts.changes.collect { change ->
                when (change) {
                    is PostChange.Updated -> list.replace(change.post)
                    is PostChange.Removed -> list.remove(change.postId)
                    is PostChange.AuthorBlocked -> list.update { l -> l.filterNot { it.author.id == change.userId } }
                    is PostChange.Created -> if (acceptCreated) list.prepend(change.post)
                }
            }
        }
    }

    /** Optimistic reaction with rollback (PRD §16.3). Offline reactions are queued. */
    fun react(post: Post, reaction: String?) {
        if (!inFlightReactions.add(post.id)) return
        val optimistic = post.withOptimisticReaction(reaction)
        repos.posts.emit(PostChange.Updated(optimistic))
        scope.launch {
            try {
                repos.posts.react(post, reaction)
            } catch (e: Throwable) {
                val err = e.toAppError()
                if (err.isOfflineLike()) {
                    repos.pending.enqueueReaction(post.id, reaction)
                    toasts.info("You're offline — your reaction will be sent when you reconnect.")
                } else {
                    repos.posts.emit(PostChange.Updated(post))
                    toasts.error(err)
                }
            } finally {
                inFlightReactions.remove(post.id)
            }
        }
    }

    fun toggleSave(post: Post) {
        val target = !post.saved
        repos.posts.emit(PostChange.Updated(post.copy(saved = target)))
        scope.launch {
            try {
                repos.posts.setSaved(post, target)
                toasts.success(if (target) "Saved" else "Removed from saved")
            } catch (e: Throwable) {
                repos.posts.emit(PostChange.Updated(post))
                toasts.error(e.toAppError())
            }
        }
    }

    fun hide(post: Post) = scope.launch {
        try {
            repos.posts.hide(post.id)
            toasts.info("Post hidden. You won't see it in your feed.")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun delete(post: Post, onDone: () -> Unit = {}) = scope.launch {
        try {
            repos.posts.delete(post.id)
            toasts.success("Post deleted")
            onDone()
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun share(post: Post, launchShare: (String) -> Unit) = scope.launch {
        try { launchShare(repos.posts.share(post)) } catch (e: Throwable) {
            // Sharing still works with the canonical link if counting failed.
            launchShare(post.shareUrl ?: com.socialvoid.app.core.config.AppConfig.postLink(post.id))
        }
    }

    fun report(post: Post, reason: String, details: String) = scope.launch {
        try {
            repos.posts.report("post", post.id, reason, details)
            toasts.success("Thanks — our moderators will review this post.")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun blockAuthor(post: Post) = scope.launch {
        try {
            repos.profiles.block(post.author.id)
            repos.posts.emit(PostChange.AuthorBlocked(post.author.id))
            toasts.success("Blocked @${post.author.username}")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }
}

/** Callbacks a post card needs; implemented by screens. */
interface PostCallbacks {
    fun onReact(post: Post, reaction: String?)
    fun onSave(post: Post)
    fun onHide(post: Post)
    fun onDelete(post: Post)
    fun onReport(post: Post, reason: String, details: String)
    fun onBlock(post: Post)
    fun onShare(post: Post)
}

fun PostActions.callbacks(shareHandler: (Post) -> Unit): PostCallbacks = object : PostCallbacks {
    override fun onReact(post: Post, reaction: String?) = react(post, reaction)
    override fun onSave(post: Post) = toggleSave(post)
    override fun onHide(post: Post) { hide(post) }
    override fun onDelete(post: Post) { delete(post) }
    override fun onReport(post: Post, reason: String, details: String) { report(post, reason, details) }
    override fun onBlock(post: Post) { blockAuthor(post) }
    override fun onShare(post: Post) = shareHandler(post)
}
