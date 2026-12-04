package com.socialvoid.app.feature.profile

import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.PostChange
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.network.Presence
import com.socialvoid.app.core.network.Profile
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.networkOnly
import com.socialvoid.app.feature.post.PostActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileState(
    val profile: Profile? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    val stale: Boolean = false,
    val followBusy: Boolean = false,
    val presence: Presence? = null,
)

/** Shared by other people's profiles and "My profile". [handle] is a username or user id. */
open class ProfileViewModelBase(
    sessions: SessionManager,
    private val toasts: ToastManager,
    private val handleProvider: () -> String,
) : SessionViewModel(sessions) {
    val actions = PostActions(viewModelScope, repos, toasts)
    private val _state = MutableStateFlow(ProfileState())
    val state: StateFlow<ProfileState> = _state.asStateFlow()
    private var postsList: PagedList<Post>? = null
    private val _posts = MutableStateFlow<PagedList<Post>?>(null)
    val posts: StateFlow<PagedList<Post>?> = _posts.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = it.profile == null, error = null) }
        viewModelScope.launch {
            try {
                val res = repos.profiles.profile(handleProvider())
                val p = res.value
                _state.update { it.copy(profile = p, loading = false, stale = res.fromCache) }
                if (p.canViewContent) ensurePosts(p.user.id, refresh = postsList != null)
                if (!p.isSelf && p.canViewContent && !res.fromCache) loadPresence(p.user.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    private fun ensurePosts(userId: String, refresh: Boolean) {
        val list = postsList ?: PagedList<Post>(
            viewModelScope, { it.id },
            first = networkOnly { repos.posts.profilePosts(userId, null) },
            next = { cursor -> repos.posts.profilePosts(userId, cursor) },
        ).also { l ->
            postsList = l
            _posts.value = l
            actions.bind(l, acceptCreated = userId == myUserId)
        }
        list.load(refresh = refresh)
    }

    private fun loadPresence(userId: String) = viewModelScope.launch {
        try { _state.update { it.copy(presence = repos.profiles.presence(userId)) } } catch (_: Throwable) {}
    }

    fun toggleFollow() {
        val p = _state.value.profile ?: return
        if (_state.value.followBusy) return
        _state.update { it.copy(followBusy = true) }
        viewModelScope.launch {
            try {
                val following = p.relationship.following
                val status = if (following == "none") repos.profiles.follow(p.user.id) else repos.profiles.unfollow(p.user.id)
                val delta = when {
                    following == "accepted" && status != "accepted" -> -1
                    following != "accepted" && status == "accepted" -> 1
                    else -> 0
                }
                _state.update { it.copy(profile = p.copy(relationship = p.relationship.copy(following = status), followerCount = p.followerCount + delta)) }
                if (status == "pending") toasts.info("Follow request sent")
                // Content visibility may have changed (private accounts).
                if (delta != 0) load()
            } catch (e: Throwable) {
                toasts.error(e.toAppError())
            } finally {
                _state.update { it.copy(followBusy = false) }
            }
        }
    }

    fun block() = viewModelScope.launch {
        val p = _state.value.profile ?: return@launch
        try {
            repos.profiles.block(p.user.id)
            repos.posts.emit(PostChange.AuthorBlocked(p.user.id))
            toasts.success("Blocked @${p.user.username}")
            load()
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun unblock() = viewModelScope.launch {
        val p = _state.value.profile ?: return@launch
        try {
            repos.profiles.unblock(p.user.id)
            toasts.success("Unblocked @${p.user.username}")
            load()
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun removeFollower() = viewModelScope.launch {
        val p = _state.value.profile ?: return@launch
        try {
            repos.profiles.removeFollower(p.user.id)
            toasts.success("Removed @${p.user.username} from your followers")
            load()
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun report(reason: String, details: String) = viewModelScope.launch {
        val p = _state.value.profile ?: return@launch
        try {
            repos.profiles.report(p.user.id, reason, details)
            toasts.success("Thanks — our moderators will review this account.")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    /** Opens (or creates) the direct conversation with this user. */
    fun startChat(onReady: (String) -> Unit) = viewModelScope.launch {
        val p = _state.value.profile ?: return@launch
        try { onReady(repos.chat.start(p.user.id).id) } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }
}
