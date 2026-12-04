package com.socialvoid.app.feature.chat

import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.network.Conversation
import com.socialvoid.app.core.network.LastMessage
import com.socialvoid.app.core.network.Message
import com.socialvoid.app.core.network.NetworkJson
import com.socialvoid.app.core.network.NetworkMonitor
import com.socialvoid.app.core.realtime.ConnectionState
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.components.MarkdownParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import javax.inject.Inject

fun messagePreview(type: String, content: String): String {
    val text = MarkdownParser.plain(content).replace('\n', ' ').take(100)
    return when (type) {
        "image" -> if (text.isNotBlank()) "📷 $text" else "📷 Photo"
        "video" -> if (text.isNotBlank()) "🎬 $text" else "🎬 Video"
        "file" -> if (text.isNotBlank()) "📎 $text" else "📎 File"
        "gif" -> "GIF"
        else -> text
    }
}

@HiltViewModel
class ChatListViewModel @Inject constructor(sessions: SessionManager, toasts: ToastManager, network: NetworkMonitor) :
    ChatListViewModelBase(sessions, toasts, network, archived = false)

@HiltViewModel
class ArchivedChatsViewModel @Inject constructor(sessions: SessionManager, toasts: ToastManager, network: NetworkMonitor) :
    ChatListViewModelBase(sessions, toasts, network, archived = true)

open class ChatListViewModelBase(
    sessions: SessionManager,
    private val toasts: ToastManager,
    val network: NetworkMonitor,
    val archived: Boolean,
) : SessionViewModel(sessions) {
    val connection: StateFlow<ConnectionState> = session.realtime.state
    val list = PagedList<Conversation>(
        viewModelScope, { it.id },
        first = { repos.chat.conversations(null, archived) },
        next = { c -> repos.chat.conversations(c, archived).value },
    )
    private var refreshJob: Job? = null

    init {
        list.load()
        viewModelScope.launch {
            session.realtime.events.collect { e ->
                when (e.type) {
                    "message.new" -> e.obj("message")?.let { applyMessage(it) }
                    "conversation.read" -> {
                        val id = e.string("conversation_id") ?: return@collect
                        val seq = e.long("read_sequence") ?: return@collect
                        list.update { l -> l.map { if (it.id == id) it.copy(readSequence = seq, unreadCount = (it.lastMessageSequence - seq).toInt().coerceAtLeast(0)) else it } }
                    }
                    "receipt.updated" -> {
                        val id = e.string("conversation_id") ?: return@collect
                        if (e.string("user_id") == myUserId) return@collect
                        list.update { l ->
                            l.map {
                                if (it.id == id) it.copy(
                                    peerDeliveredSequence = e.long("delivered_sequence") ?: it.peerDeliveredSequence,
                                    peerReadSequence = e.long("read_sequence") ?: it.peerReadSequence,
                                ) else it
                            }
                        }
                    }
                    "conversation.updated", "block.changed", "connection.ready" -> scheduleRefresh()
                }
            }
        }
    }

    private fun applyMessage(obj: JsonObject) {
        val m = try { NetworkJson.json.decodeFromJsonElement<Message>(obj) } catch (_: Exception) { return }
        val existing = list.state.value.items.firstOrNull { it.id == m.conversationId }
        if (existing == null) { scheduleRefresh(); return }
        val own = m.senderId == myUserId
        val updated = existing.copy(
            lastMessage = LastMessage(m.id, m.senderId, own, messagePreview(m.messageType, m.content), m.messageType, m.sequence, m.createdAt),
            lastMessageSequence = maxOf(existing.lastMessageSequence, m.sequence),
            lastActivityAt = m.createdAt,
            unreadCount = if (own) existing.unreadCount else existing.unreadCount + 1,
        )
        list.update { l -> listOf(updated) + l.filterNot { it.id == updated.id } }
        list.update { l -> l.sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.lastActivityAt ?: "" }) }
    }

    private fun scheduleRefresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { delay(800); list.load(refresh = true) }
    }

    fun refresh() = list.load(refresh = true)

    private fun mutate(c: Conversation, optimistic: Conversation, call: suspend () -> Conversation, removeAfter: Boolean = false, message: String? = null) {
        list.replace(optimistic)
        viewModelScope.launch {
            try {
                val res = call()
                if (removeAfter) list.remove(c.id) else list.replace(res)
                message?.let { toasts.success(it) }
            } catch (e: Throwable) {
                list.replace(c)
                toasts.error(e.toAppError())
            }
        }
    }

    fun togglePin(c: Conversation) = mutate(c, c.copy(pinned = !c.pinned), { repos.chat.setPinned(c.id, !c.pinned) })
    fun toggleMute(c: Conversation) = mutate(c, c.copy(muted = !c.muted), { repos.chat.setMuted(c.id, !c.muted) }, message = if (c.muted) "Unmuted" else "Muted")
    fun toggleArchive(c: Conversation) = mutate(c, c.copy(archived = !c.archived), { repos.chat.setArchived(c.id, !c.archived) }, removeAfter = true, message = if (c.archived) "Moved to inbox" else "Archived")
    fun markRead(c: Conversation) {
        if (c.unreadCount == 0) return
        list.replace(c.copy(unreadCount = 0, readSequence = c.lastMessageSequence))
        viewModelScope.launch { runCatching { repos.chat.markRead(c.id, c.lastMessageSequence) } }
    }
}
