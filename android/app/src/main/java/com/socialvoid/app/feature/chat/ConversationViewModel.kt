package com.socialvoid.app.feature.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.ChatMessage
import com.socialvoid.app.core.data.LocalState
import com.socialvoid.app.core.data.PostChange
import com.socialvoid.app.core.data.isOfflineLike
import com.socialvoid.app.core.media.MediaPolicy
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.network.Conversation
import com.socialvoid.app.core.network.NetworkMonitor
import com.socialvoid.app.core.network.Presence
import com.socialvoid.app.core.push.Notifications
import com.socialvoid.app.core.realtime.ConnectionState
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.sync.SyncScheduler
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ConversationState(
    val conversation: Conversation? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    val stale: Boolean = false,
    val loadingOlder: Boolean = false,
    val reachedStart: Boolean = false,
    val peerTyping: Boolean = false,
    val presence: Presence? = null,
    val replyTo: ChatMessage? = null,
    val editing: ChatMessage? = null,
    val attachments: List<Uri> = emptyList(),
    val syncing: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ConversationViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    private val uploader: MediaUploader,
    private val scheduler: SyncScheduler,
    val network: NetworkMonitor,
    @ApplicationContext private val context: Context,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    val conversationId = savedState.toRoute<Route.Conversation>().conversationId
    private val _state = MutableStateFlow(ConversationState())
    val state: StateFlow<ConversationState> = _state.asStateFlow()
    val connection: StateFlow<ConnectionState> = session.realtime.state
    val draft = MutableStateFlow(savedState.get<String>("draft") ?: "")
    private val limit = MutableStateFlow(60)
    private var typingTimeout: Job? = null
    private var lastReadSent = 0L

    val messages: StateFlow<List<ChatMessage>> = limit
        .flatMapLatest { repos.chat.observeMessages(conversationId, it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        Notifications.cancelConversation(context, conversationId)
        load()
        viewModelScope.launch {
            session.realtime.events.collect { e ->
                when (e.type) {
                    "typing" -> if (e.string("conversation_id") == conversationId && e.string("user_id") != myUserId) {
                        val typing = e.body["is_typing"]?.toString() != "false"
                        _state.update { it.copy(peerTyping = typing) }
                        typingTimeout?.cancel()
                        if (typing) typingTimeout = launch { delay(6_000); _state.update { it.copy(peerTyping = false) } }
                    }
                    "message.new" -> if (e.obj("message")?.get("conversation_id")?.toString()?.trim('"') == conversationId) {
                        _state.update { it.copy(peerTyping = false) }
                    }
                    "receipt.updated" -> if (e.string("conversation_id") == conversationId && e.string("user_id") != myUserId) {
                        _state.update { s ->
                            s.copy(conversation = s.conversation?.let { c ->
                                c.copy(
                                    peerDeliveredSequence = maxOf(c.peerDeliveredSequence, e.long("delivered_sequence") ?: 0),
                                    peerReadSequence = e.long("read_sequence")?.let { r -> maxOf(c.peerReadSequence ?: 0, r) } ?: c.peerReadSequence,
                                )
                            })
                        }
                    }
                    "conversation.updated", "block.changed" -> refreshConversation()
                    // After a reconnect, fetch anything missed while disconnected (PRD §8.5).
                    "connection.ready" -> sync()
                }
            }
        }
    }

    fun load() {
        _state.update { it.copy(loading = it.conversation == null, error = null) }
        viewModelScope.launch {
            try {
                val res = repos.chat.conversation(conversationId)
                _state.update { it.copy(conversation = res.value, loading = false, stale = res.fromCache) }
                if (!res.fromCache) {
                    sync()
                    loadPresence()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    private fun refreshConversation() = viewModelScope.launch {
        try { _state.update { it.copy(conversation = repos.chat.conversation(conversationId).value) } } catch (_: Throwable) {}
    }

    private fun loadPresence() = viewModelScope.launch {
        val peer = _state.value.conversation?.peer ?: return@launch
        if (peer.isDeleted) return@launch
        try { _state.update { it.copy(presence = repos.profiles.presence(peer.id)) } } catch (_: Throwable) {}
    }

    fun sync() {
        if (_state.value.syncing) return
        _state.update { it.copy(syncing = true) }
        viewModelScope.launch {
            try {
                val page = repos.chat.syncNewer(conversationId)
                if (page != null) {
                    _state.update { s ->
                        s.copy(conversation = s.conversation?.copy(
                            peerReadSequence = page.peerReadSequence ?: s.conversation.peerReadSequence,
                            peerDeliveredSequence = maxOf(page.peerDeliveredSequence, s.conversation.peerDeliveredSequence),
                        ))
                    }
                }
            } catch (_: Throwable) {
                // Shown through the connection banner; cached messages stay visible.
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    fun loadOlder() {
        val s = _state.value
        if (s.loadingOlder || s.reachedStart) return
        _state.update { it.copy(loadingOlder = true) }
        viewModelScope.launch {
            try {
                limit.value += 50
                val more = repos.chat.loadOlder(conversationId)
                _state.update { it.copy(loadingOlder = false, reachedStart = !more) }
            } catch (e: Throwable) {
                _state.update { it.copy(loadingOlder = false) }
                if (!e.toAppError().isOfflineLike()) toasts.error(e.toAppError())
            }
        }
    }

    /** Called when the screen is visible and the newest messages are on screen. */
    fun markReadUpTo(sequence: Long) {
        if (sequence <= lastReadSent) return
        val c = _state.value.conversation ?: return
        if (sequence <= c.readSequence) return
        lastReadSent = sequence
        viewModelScope.launch {
            try {
                repos.chat.markRead(conversationId, sequence)
            } catch (e: Throwable) {
                if (e.toAppError().isOfflineLike()) repos.pending.enqueueRead(conversationId, sequence)
            }
        }
    }

    fun onVisible(visible: Boolean) {
        session.realtime.setViewing(if (visible) conversationId else null)
        if (visible) Notifications.cancelConversation(context, conversationId)
    }

    fun setDraft(text: String) {
        draft.value = text.take(4000)
        savedState["draft"] = draft.value
        if (text.isNotBlank() && _state.value.editing == null) session.realtime.typing(conversationId, true)
    }

    fun replyTo(m: ChatMessage?) = _state.update { it.copy(replyTo = m, editing = null) }
    fun startEdit(m: ChatMessage) { _state.update { it.copy(editing = m, replyTo = null) }; draft.value = m.content }
    fun cancelEdit() { _state.update { it.copy(editing = null) }; setDraft("") }

    fun addAttachments(uris: List<Uri>) {
        viewModelScope.launch {
            val accepted = uris.take(10 - _state.value.attachments.size).filter { uri ->
                try {
                    val info = uploader.describe(uri)
                    val purpose = MediaPolicy.purposeFor(info.mime, chat = true)
                    when {
                        info.mime !in MediaPolicy.allowed(purpose) -> { toasts.error("This file type isn't supported."); false }
                        !info.mime.startsWith("image/") && info.size > MediaPolicy.maxBytes(purpose) -> {
                            toasts.error("${info.name ?: "File"} is larger than ${MediaPolicy.maxBytes(purpose) / (1024 * 1024)} MB."); false
                        }
                        else -> true
                    }
                } catch (_: Throwable) { toasts.error("Couldn't read that file."); false }
            }
            _state.update { it.copy(attachments = it.attachments + accepted) }
        }
    }

    fun removeAttachment(uri: Uri) = _state.update { it.copy(attachments = it.attachments - uri) }

    fun send(gifUrl: String? = null) {
        val s = _state.value
        val text = draft.value.trim()
        val editing = s.editing
        if (editing != null) {
            if (text.isEmpty() || text == editing.content) { cancelEdit(); return }
            viewModelScope.launch {
                try { repos.chat.edit(editing, text); cancelEdit() } catch (e: Throwable) { toasts.error(e.toAppError()) }
            }
            return
        }
        if (text.isEmpty() && s.attachments.isEmpty() && gifUrl == null) return
        if (s.conversation?.canSend == false) return
        val attachments = s.attachments
        val reply = s.replyTo
        _state.update { it.copy(attachments = emptyList(), replyTo = null) }
        setDraft("")
        session.realtime.typing(conversationId, false)
        viewModelScope.launch {
            try {
                val clientId = repos.chat.send(conversationId, text, attachments, gifUrl, reply)
                deliverNow(clientId)
            } catch (e: Throwable) {
                toasts.error(e.toAppError())
            }
        }
    }

    /** Fast path while the screen is open; WorkManager takes over on failure / process death. */
    private suspend fun deliverNow(clientId: String) {
        try {
            repos.chat.deliver(clientId)
        } catch (e: Throwable) {
            val err = e.toAppError()
            scheduler.schedule(myUserId, delayMs = (err.retryAfterSeconds ?: 2) * 1000)
        }
    }

    fun sendGif(url: String) {
        viewModelScope.launch {
            try {
                val res = repos.discovery.resolveGif(url.trim(), "chat")
                val gif = res.gifUrl
                if (!res.resolved || gif == null) toasts.error("That link isn't a supported GIF.") else send(gifUrl = gif)
            } catch (e: Throwable) { toasts.error(e.toAppError()) }
        }
    }

    fun retry(m: ChatMessage) = viewModelScope.launch {
        repos.chat.retry(m.clientMessageId)
        deliverNow(m.clientMessageId)
    }

    fun discard(m: ChatMessage) = viewModelScope.launch { repos.chat.discard(m.clientMessageId) }

    fun delete(m: ChatMessage) = viewModelScope.launch {
        try { repos.chat.delete(m) } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun report(m: ChatMessage, reason: String, details: String) = viewModelScope.launch {
        try {
            repos.chat.report(m, reason, details)
            toasts.success("Thanks — our moderators will review this message.")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun download(mediaId: String, onUrl: (String, String?) -> Unit) = viewModelScope.launch {
        try {
            val link = repos.discovery.downloadLink(mediaId)
            onUrl(link.url, link.filename)
        } catch (e: Throwable) { toasts.error(AppError.of(ErrorCode.DOWNLOAD_FAILED)) }
    }

    fun toggleMute() = viewModelScope.launch {
        val c = _state.value.conversation ?: return@launch
        try {
            val r = repos.chat.setMuted(c.id, !c.muted)
            _state.update { it.copy(conversation = r) }
            toasts.success(if (r.muted) "Notifications muted" else "Notifications on")
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun toggleArchive(onDone: () -> Unit) = viewModelScope.launch {
        val c = _state.value.conversation ?: return@launch
        try { repos.chat.setArchived(c.id, !c.archived); toasts.success(if (c.archived) "Moved to inbox" else "Archived"); onDone() } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun clearHistory() = viewModelScope.launch {
        try { repos.chat.clear(conversationId); toasts.success("Chat cleared on this account") } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun block() = viewModelScope.launch {
        val c = _state.value.conversation ?: return@launch
        try {
            repos.profiles.block(c.peer.id)
            repos.posts.emit(PostChange.AuthorBlocked(c.peer.id))
            toasts.success("Blocked @${c.peer.username}")
            refreshConversation()
        } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    fun unblock() = viewModelScope.launch {
        val c = _state.value.conversation ?: return@launch
        try { repos.profiles.unblock(c.peer.id); refreshConversation() } catch (e: Throwable) { toasts.error(e.toAppError()) }
    }

    override fun onCleared() {
        session.realtime.typing(conversationId, false)
        super.onCleared()
    }

}
