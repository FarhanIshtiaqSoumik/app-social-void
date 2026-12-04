package com.socialvoid.app.feature.discover

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.network.SearchResults
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.feature.post.PostActions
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

data class SearchState(
    val query: String = "",
    val type: String = "all",
    val loading: Boolean = false,
    val results: SearchResults? = null,
    val error: AppError? = null,
)

/**
 * Debounced search (400 ms) with stale-result protection: every query gets a sequence number and
 * only the newest response is applied (PRD §16.6).
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    sessions: SessionManager,
    toasts: ToastManager,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    val actions = PostActions(viewModelScope, repos, toasts)
    private val _state = MutableStateFlow(SearchState(query = savedState["q"] ?: "", type = savedState["type"] ?: "all"))
    val state: StateFlow<SearchState> = _state.asStateFlow()
    private var job: Job? = null
    private var seq = 0

    init {
        if (_state.value.query.isNotBlank()) search(immediate = true)
        viewModelScope.launch {
            repos.posts.changes.collect { change ->
                if (change is com.socialvoid.app.core.data.PostChange.Updated) _state.update { s ->
                    s.copy(results = s.results?.let { r -> r.copy(posts = r.posts.map { if (it.id == change.post.id) change.post else it }) })
                }
            }
        }
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q.take(100)) }
        savedState["q"] = q
        search()
    }

    fun setType(type: String) {
        _state.update { it.copy(type = type) }
        savedState["type"] = type
        search(immediate = true)
    }

    fun search(immediate: Boolean = false) {
        job?.cancel()
        val q = _state.value.query.trim()
        val type = _state.value.type
        if (q.isEmpty()) { _state.update { it.copy(results = null, loading = false, error = null) }; return }
        val mySeq = ++seq
        job = viewModelScope.launch {
            if (!immediate) delay(400)
            _state.update { it.copy(loading = true, error = null) }
            try {
                val r = repos.discovery.search(q, type)
                if (mySeq == seq) _state.update { it.copy(results = r, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (mySeq == seq) _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }
}
