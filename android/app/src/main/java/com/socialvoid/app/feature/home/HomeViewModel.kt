package com.socialvoid.app.feature.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.network.NetworkMonitor
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.feature.post.PostActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    sessions: SessionManager,
    toasts: ToastManager,
    val network: NetworkMonitor,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    val actions = PostActions(viewModelScope, repos, toasts)
    private val _scope = MutableStateFlow(savedState.get<String>("scope") ?: "all")
    val scope: StateFlow<String> = _scope
    val account = session.account

    private val lists = mapOf(
        "all" to makeList("all"),
        "following" to makeList("following"),
    )

    private fun makeList(scope: String) = PagedList<Post>(
        viewModelScope, { it.id },
        first = { repos.posts.feed(scope, null) },
        next = { cursor -> repos.posts.feed(scope, cursor).value },
    ).also { actions.bind(it, acceptCreated = true) }

    fun list(scope: String) = lists.getValue(scope)

    init { list(_scope.value).load() }

    fun selectScope(value: String) {
        _scope.value = value
        savedState["scope"] = value
        val l = list(value)
        if (!l.state.value.loaded && !l.state.value.loading) l.load()
    }

    fun refresh() = list(_scope.value).load(refresh = true)
}
