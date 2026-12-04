package com.socialvoid.app.core.ui

import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.Loaded
import com.socialvoid.app.core.network.Page
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PagedState<T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    /** Error of the first page (full-screen error when there is nothing to show). */
    val error: AppError? = null,
    val moreError: AppError? = null,
    /** True when items are from the local cache because the network failed. */
    val stale: Boolean = false,
) {
    val endReached: Boolean get() = loaded && nextCursor == null
    val isEmpty: Boolean get() = loaded && items.isEmpty() && error == null
}

/**
 * Cursor-paginated list with refresh, load-more, stale-cache fallback and request de-duplication
 * (only one first-page load and one load-more in flight; stale responses are dropped).
 */
class PagedList<T>(
    private val scope: CoroutineScope,
    private val idOf: (T) -> String,
    private val first: suspend () -> Loaded<Page<T>>,
    private val next: suspend (cursor: String) -> Page<T>,
) {
    private val _state = MutableStateFlow(PagedState<T>())
    val state: StateFlow<PagedState<T>> = _state.asStateFlow()
    private var firstJob: Job? = null
    private var moreJob: Job? = null
    private var generation = 0

    fun load(refresh: Boolean = false) {
        firstJob?.cancel()
        moreJob?.cancel()
        val gen = ++generation
        _state.update { it.copy(loading = !refresh && it.items.isEmpty(), refreshing = refresh, error = null, moreError = null) }
        firstJob = scope.launch {
            try {
                val res = first()
                if (gen != generation) return@launch
                _state.update {
                    it.copy(
                        items = res.value.items.distinctBy(idOf), nextCursor = if (res.fromCache) null else res.value.nextCursor,
                        loaded = true, loading = false, refreshing = false, stale = res.fromCache,
                        error = if (res.fromCache && res.value.items.isEmpty()) res.error else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation) return@launch
                _state.update { it.copy(loading = false, refreshing = false, loaded = true, error = if (it.items.isEmpty()) e.toAppError() else null, moreError = if (it.items.isEmpty()) null else e.toAppError()) }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val cursor = s.nextCursor ?: return
        if (moreJob?.isActive == true || s.loading || s.refreshing) return
        val gen = generation
        _state.update { it.copy(loadingMore = true, moreError = null) }
        moreJob = scope.launch {
            try {
                val page = next(cursor)
                if (gen != generation) return@launch
                _state.update { st ->
                    val known = st.items.map(idOf).toHashSet()
                    st.copy(items = st.items + page.items.filter { idOf(it) !in known }, nextCursor = page.nextCursor, loadingMore = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation) return@launch
                _state.update { it.copy(loadingMore = false, moreError = e.toAppError()) }
            }
        }
    }

    fun update(transform: (List<T>) -> List<T>) = _state.update { it.copy(items = transform(it.items)) }
    fun replace(item: T) = update { list -> list.map { if (idOf(it) == idOf(item)) item else it } }
    fun remove(id: String) = update { list -> list.filterNot { idOf(it) == id } }
    fun prepend(item: T) = update { list -> listOf(item) + list.filterNot { idOf(it) == idOf(item) } }
}

fun <T> networkOnly(block: suspend () -> Page<T>): suspend () -> Loaded<Page<T>> = { Loaded(block(), fromCache = false) }
