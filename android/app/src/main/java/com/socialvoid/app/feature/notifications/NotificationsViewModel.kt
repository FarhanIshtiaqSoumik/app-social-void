package com.socialvoid.app.feature.notifications

import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.network.AppNotification
import com.socialvoid.app.core.network.Page
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.data.Loaded
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
) : SessionViewModel(sessions) {
    private val _unread = MutableStateFlow(session.account.value.unreadNotifications)
    val unread: StateFlow<Int> = _unread.asStateFlow()

    val list = PagedList<AppNotification>(
        viewModelScope, { it.id },
        first = {
            val r = repos.discovery.notifications(null)
            if (!r.fromCache) _unread.value = r.value.unreadCount
            Loaded(Page(r.value.items, r.value.nextCursor), r.fromCache, r.error)
        },
        next = { c -> repos.discovery.notifications(c).value.let { Page(it.items, it.nextCursor) } },
    ).also { it.load() }

    init {
        // Mirror the count into the session so the drawer badge stays in sync.
        viewModelScope.launch { _unread.collect { sessions.adjustUnreadNotifications(it) } }
        viewModelScope.launch {
            session.realtime.events.collect { e -> if (e.type == "notification.new") list.load(refresh = true) }
        }
    }

    fun open(n: AppNotification) {
        if (n.readAt != null) return
        val now = Instant.now().toString()
        list.update { items -> items.map { if (it.id == n.id) it.copy(readAt = now) else it } }
        _unread.value = (_unread.value - 1).coerceAtLeast(0)
        viewModelScope.launch {
            try { _unread.value = repos.discovery.markNotificationRead(n.id) } catch (_: Throwable) { /* best-effort; stays read locally */ }
        }
    }

    fun markAllRead() {
        val now = Instant.now().toString()
        val before = list.state.value.items
        list.update { items -> items.map { if (it.readAt == null) it.copy(readAt = now) else it } }
        val prev = _unread.value
        _unread.value = 0
        viewModelScope.launch {
            try {
                repos.discovery.markAllNotificationsRead()
            } catch (e: Throwable) {
                list.update { before }
                _unread.value = prev
                toasts.error(e.toAppError())
            }
        }
    }
}
