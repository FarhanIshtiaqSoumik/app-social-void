package com.socialvoid.app.feature.post

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.data.PostDraft
import com.socialvoid.app.core.media.MediaPolicy
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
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
import java.util.UUID
import javax.inject.Inject

data class ComposerState(
    val loading: Boolean = false,
    val content: String = "",
    val visibility: String = "public",
    val attachments: List<Uri> = emptyList(),
    val gifUrl: String? = null,
    val resolvingGif: Boolean = false,
    val publishing: Boolean = false,
    val progress: Map<Int, Float> = emptyMap(),
    val error: String? = null,
    val done: Boolean = false,
    val isEdit: Boolean = false,
) {
    val canPublish: Boolean get() = !publishing && !loading && content.length <= MAX_POST &&
        (content.isNotBlank() || attachments.isNotEmpty() || gifUrl != null)
}

const val MAX_POST = 5000
const val MAX_ATTACHMENTS = 10

@HiltViewModel
class ComposerViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    private val uploader: MediaUploader,
    private val savedState: SavedStateHandle,
) : SessionViewModel(sessions) {
    private val editId = savedState.toRoute<Route.Composer>().editPostId
    private val clientPostId: String = savedState["client_post_id"] ?: UUID.randomUUID().toString().also { savedState["client_post_id"] = it }
    private val _state = MutableStateFlow(ComposerState(isEdit = editId != null))
    val state: StateFlow<ComposerState> = _state.asStateFlow()
    private var saveJob: Job? = null

    init {
        viewModelScope.launch {
            if (editId != null) {
                _state.update { it.copy(loading = true) }
                try {
                    val post = repos.posts.post(editId)
                    _state.update { it.copy(loading = false, content = post.content, visibility = post.visibility, gifUrl = post.gifUrl) }
                } catch (e: Throwable) {
                    _state.update { it.copy(loading = false, error = e.toAppError().message) }
                }
            } else {
                // Restore after process death first, then the saved draft.
                val restored = savedState.get<String>("content")
                val draft = repos.posts.loadDraft()
                if (restored != null) {
                    _state.update { it.copy(content = restored, visibility = savedState["visibility"] ?: "public", attachments = draft?.attachments?.map(Uri::parse) ?: emptyList(), gifUrl = savedState["gif"]) }
                } else if (draft != null) {
                    _state.update { it.copy(content = draft.content, visibility = draft.visibility, attachments = draft.attachments.map(Uri::parse), gifUrl = draft.gifUrl) }
                    if (draft.content.isNotBlank() || draft.attachments.isNotEmpty()) toasts.info("Draft restored")
                }
            }
        }
    }

    private fun persist() {
        if (editId != null) return
        val s = _state.value
        savedState["content"] = s.content
        savedState["visibility"] = s.visibility
        savedState["gif"] = s.gifUrl
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(600)
            if (s.content.isBlank() && s.attachments.isEmpty() && s.gifUrl == null) repos.posts.clearDraft()
            else repos.posts.saveDraft(PostDraft(s.content, s.visibility, s.attachments.map { it.toString() }, s.gifUrl, clientPostId))
        }
    }

    fun setContent(value: String) { _state.update { it.copy(content = value.take(MAX_POST + 200), error = null) }; persist() }
    fun setVisibility(value: String) { _state.update { it.copy(visibility = value) }; persist() }

    fun addAttachments(uris: List<Uri>) {
        viewModelScope.launch {
            val room = MAX_ATTACHMENTS - _state.value.attachments.size
            if (room <= 0) { toasts.error("You can attach up to $MAX_ATTACHMENTS files."); return@launch }
            val accepted = mutableListOf<Uri>()
            for (uri in uris.take(room)) {
                try {
                    val info = uploader.describe(uri)
                    val purpose = MediaPolicy.purposeFor(info.mime, chat = false)
                    if (info.mime !in MediaPolicy.allowed(purpose)) { toasts.error("This file type isn't supported."); continue }
                    // Images are re-encoded if too large; other types must fit the limit as-is.
                    if (!info.mime.startsWith("image/") && info.size > MediaPolicy.maxBytes(purpose)) {
                        toasts.error("${info.name ?: "File"} is larger than ${MediaPolicy.maxBytes(purpose) / (1024 * 1024)} MB.")
                        continue
                    }
                    accepted += uploader.persistLocally(uri)
                } catch (e: Throwable) {
                    toasts.error("Couldn't read that file.")
                }
            }
            if (uris.size > room) toasts.info("Only the first $room files were added.")
            _state.update { it.copy(attachments = it.attachments + accepted, gifUrl = if (accepted.isNotEmpty()) null else it.gifUrl) }
            persist()
        }
    }

    fun removeAttachment(uri: Uri) {
        uploader.deleteLocalCopy(uri)
        _state.update { it.copy(attachments = it.attachments - uri) }
        persist()
    }

    /** GIF links are validated and resolved by the backend (SSRF-safe allowlist). */
    fun attachGif(url: String) {
        if (url.isBlank()) return
        _state.update { it.copy(resolvingGif = true) }
        viewModelScope.launch {
            try {
                val res = repos.discovery.resolveGif(url.trim(), "post")
                val resolved = res.gifUrl
                if (!res.resolved || resolved == null) toasts.error("That link isn't a supported GIF.")
                else _state.update { it.copy(gifUrl = resolved, attachments = emptyList()) }
            } catch (e: Throwable) {
                toasts.error(e.toAppError())
            } finally {
                _state.update { it.copy(resolvingGif = false) }
                persist()
            }
        }
    }

    fun removeGif() { _state.update { it.copy(gifUrl = null) }; persist() }

    fun publish() {
        val s = _state.value
        if (!s.canPublish) return
        _state.update { it.copy(publishing = true, error = null, progress = emptyMap()) }
        viewModelScope.launch {
            try {
                if (editId != null) {
                    repos.posts.update(editId, s.content.trim(), s.visibility)
                    toasts.success("Post updated")
                } else {
                    repos.posts.create(s.content.trim(), s.visibility, s.attachments, s.gifUrl, clientPostId) { i, p ->
                        _state.update { it.copy(progress = it.progress + (i to p)) }
                    }
                    s.attachments.forEach(uploader::deleteLocalCopy)
                    repos.posts.clearDraft()
                    savedState.remove<String>("content")
                    savedState.remove<String>("client_post_id")
                    toasts.success("Posted")
                }
                _state.update { it.copy(publishing = false, done = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toAppError()
                // Draft and attachments stay intact; the same client id makes retry safe.
                _state.update { it.copy(publishing = false, error = err.message) }
            }
        }
    }

    fun discard() {
        viewModelScope.launch {
            _state.value.attachments.forEach(uploader::deleteLocalCopy)
            repos.posts.clearDraft()
            savedState.remove<String>("content")
            _state.update { it.copy(done = true) }
        }
    }
}
