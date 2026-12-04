package com.socialvoid.app.feature.profile

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.network.FollowListItem
import com.socialvoid.app.core.network.FollowRequestItem
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.networkOnly
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class FollowListViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    val route = savedState.toRoute<Route.FollowList>()
    val busy = MutableStateFlow<Set<String>>(emptySet())
    val list = PagedList<FollowListItem>(
        viewModelScope, { it.user.id },
        first = networkOnly { if (route.following) repos.profiles.following(route.userId, null) else repos.profiles.followers(route.userId, null) },
        next = { c -> if (route.following) repos.profiles.following(route.userId, c) else repos.profiles.followers(route.userId, c) },
    ).also { it.load() }

    fun toggleFollow(item: FollowListItem) {
        if (item.user.id in busy.value) return
        busy.update { it + item.user.id }
        viewModelScope.launch {
            try {
                val status = if (item.myFollowStatus == "none") repos.profiles.follow(item.user.id) else repos.profiles.unfollow(item.user.id)
                list.replace(item.copy(myFollowStatus = status))
            } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { busy.update { it - item.user.id } }
        }
    }
}

@HiltViewModel
class FollowRequestsViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
) : SessionViewModel(sessions) {
    val busy = MutableStateFlow<Set<String>>(emptySet())
    val list = PagedList<FollowRequestItem>(
        viewModelScope, { it.id },
        first = networkOnly { repos.profiles.followRequests(null) },
        next = { c -> repos.profiles.followRequests(c) },
    ).also { it.load() }

    /** Accept/reject use the follow-request id (not the user id). */
    fun respond(item: FollowRequestItem, accept: Boolean) {
        if (item.id in busy.value) return
        busy.update { it + item.id }
        viewModelScope.launch {
            try {
                if (accept) repos.profiles.accept(item.id) else repos.profiles.reject(item.id)
                list.remove(item.id)
                val a = session.account.value
                sessions.updateAccount(a.copy(pendingFollowRequests = (a.pendingFollowRequests - 1).coerceAtLeast(0)))
                if (accept) toasts.success("@${item.user.username} can now see your posts")
            } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { busy.update { it - item.id } }
        }
    }
}
