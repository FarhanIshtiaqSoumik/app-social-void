package com.socialvoid.app.feature.discover

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.PostChange
import com.socialvoid.app.core.network.PersonResult
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.network.TrendingResults
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.networkOnly
import com.socialvoid.app.feature.post.PostActions
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TrendingState(
    val type: String = "posts",
    val data: Map<String, TrendingResults> = emptyMap(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: AppError? = null,
)

@HiltViewModel
class TrendingViewModel @Inject constructor(sessions: SessionManager, toasts: ToastManager, private val savedState: SavedStateHandle) : SessionViewModel(sessions) {
    val actions = PostActions(viewModelScope, repos, toasts)
    private val _state = MutableStateFlow(TrendingState(type = savedState["type"] ?: "posts"))
    val state: StateFlow<TrendingState> = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            repos.posts.changes.collect { change ->
                _state.update { s ->
                    s.copy(data = s.data.mapValues { (_, r) ->
                        when (change) {
                            is PostChange.Updated -> r.copy(posts = r.posts.map { if (it.id == change.post.id) change.post else it })
                            is PostChange.Removed -> r.copy(posts = r.posts.filterNot { it.id == change.postId })
                            is PostChange.AuthorBlocked -> r.copy(posts = r.posts.filterNot { it.author.id == change.userId }, people = r.people.filterNot { it.user.id == change.userId })
                            else -> r
                        }
                    })
                }
            }
        }
    }

    fun select(type: String) {
        _state.update { it.copy(type = type) }
        savedState["type"] = type
        if (type !in _state.value.data) load()
    }

    fun load(force: Boolean = false) {
        val type = _state.value.type
        _state.update { it.copy(loading = type !in it.data, refreshing = force, error = null) }
        viewModelScope.launch {
            try {
                val r = repos.discovery.trending(type, force)
                _state.update { it.copy(data = it.data + (type to r), loading = false, refreshing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, refreshing = false, error = e.toAppError()) }
            }
        }
    }
}

@HiltViewModel
class HashtagViewModel @Inject constructor(sessions: SessionManager, toasts: ToastManager, savedState: SavedStateHandle) : SessionViewModel(sessions) {
    val tag = savedState.toRoute<Route.Hashtag>().tag.removePrefix("#").lowercase()
    val actions = PostActions(viewModelScope, repos, toasts)
    val list = PagedList<Post>(viewModelScope, { it.id }, networkOnly { repos.posts.hashtag(tag, null) }, { c -> repos.posts.hashtag(tag, c) })
        .also { actions.bind(it); it.load() }
}

@HiltViewModel
class SavedViewModel @Inject constructor(sessions: SessionManager, toasts: ToastManager) : SessionViewModel(sessions) {
    val actions = PostActions(viewModelScope, repos, toasts)
    val list = PagedList<Post>(viewModelScope, { it.id }, networkOnly { repos.posts.saved(null) }, { c -> repos.posts.saved(c) })
        .also { l ->
            actions.bind(l)
            l.load()
            // Unsaving removes the post from this list.
            viewModelScope.launch { repos.posts.changes.collect { if (it is PostChange.Updated && !it.post.saved) l.remove(it.post.id) } }
        }
}

data class NewChatState(val query: String = "", val loading: Boolean = false, val people: List<PersonResult> = emptyList(), val error: AppError? = null, val starting: String? = null)

@HiltViewModel
class NewChatViewModel @Inject constructor(sessions: SessionManager, private val toasts: ToastManager) : SessionViewModel(sessions) {
    private val _state = MutableStateFlow(NewChatState())
    val state: StateFlow<NewChatState> = _state.asStateFlow()
    private var job: Job? = null
    private var seq = 0

    init { loadSuggestions() }

    /** Without a query, suggest people I follow. */
    private fun loadSuggestions() {
        val mySeq = ++seq
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val page = repos.profiles.following(myUserId, null)
                if (mySeq == seq) _state.update {
                    it.copy(loading = false, people = page.items.filterNot { f -> f.user.isDeleted }.map { f -> PersonResult(f.user, myFollowStatus = f.myFollowStatus) })
                }
            } catch (e: Throwable) {
                if (mySeq == seq) _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        job?.cancel()
        if (q.isBlank()) { loadSuggestions(); return }
        val mySeq = ++seq
        job = viewModelScope.launch {
            delay(400)
            _state.update { it.copy(loading = true, error = null) }
            try {
                val r = repos.discovery.search(q.trim(), "people")
                if (mySeq == seq) _state.update { it.copy(loading = false, people = r.people.filterNot { p -> p.user.id == myUserId }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (mySeq == seq) _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    fun start(userId: String, onReady: (String) -> Unit) {
        if (_state.value.starting != null) return
        _state.update { it.copy(starting = userId) }
        viewModelScope.launch {
            try { onReady(repos.chat.start(userId).id) } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { _state.update { it.copy(starting = null) } }
        }
    }
}
