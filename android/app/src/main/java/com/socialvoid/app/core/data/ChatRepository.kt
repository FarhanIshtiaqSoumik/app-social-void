package com.socialvoid.app.core.data

import android.net.Uri
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.Backoff
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.database.MessageEntity
import com.socialvoid.app.core.database.PendingActionEntity
import com.socialvoid.app.core.media.MediaPolicy
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.network.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.time.Instant
import java.util.UUID

/** Local transport state of a message (separate from server receipts). */
enum class LocalState { SENT, PENDING, UPLOADING, SENDING, FAILED }

/** A message as shown in the UI, combining server data and local state. */
data class ChatMessage(
    val clientMessageId: String,
    val serverId: String?,
    val conversationId: String,
    val senderId: String,
    val sequence: Long?,
    val type: String,
    val content: String,
    val gifUrl: String?,
    val attachments: List<Media>,
    val pendingAttachments: List<String>,
    val replyTo: ReplyPreview?,
    val replyToMessageId: String?,
    val isDeleted: Boolean,
    val createdAt: String?,
    val editedAt: String?,
    val localState: LocalState,
    val failure: String?,
)

@Serializable
private data class PendingUpload(val uri: String, val mediaId: String? = null)

@Serializable
data class SendMessagePayload(val conversationId: String, val clientMessageId: String)

class ChatRepository(private val ctx: AccountContext, private val uploader: MediaUploader) {
    private val api get() = ctx.api
    private val dao get() = ctx.db.messages()
    private val sendMutex = Mutex()
    private val listSerializer = Page.serializer(Conversation.serializer())
    private val uploadsSerializer = ListSerializer(PendingUpload.serializer())
    private val mediaSerializer = ListSerializer(Media.serializer())

    // ------------------------------------------------------------------ conversations

    suspend fun conversations(cursor: String?, archived: Boolean): Loaded<Page<Conversation>> {
        val key = "conversations:${if (archived) "archived" else "inbox"}"
        return try {
            val page = apiCall { api.conversations(cursor, archived) }
            if (cursor == null) ctx.writeCache(key, listSerializer, page)
            Loaded(page, false)
        } catch (e: Throwable) {
            val err = e.toAppError()
            val cached = if (cursor == null) ctx.readCache(key, listSerializer) else null
            if (cached != null && err.retryable) Loaded(cached, true, err) else throw err
        }
    }

    suspend fun cachedConversations(): Page<Conversation>? = ctx.readCache("conversations:inbox", listSerializer)

    suspend fun conversation(id: String): Loaded<Conversation> {
        return try {
            val c = apiCall { api.conversation(id) }
            ctx.writeCache("conversation:$id", Conversation.serializer(), c)
            Loaded(c, false)
        } catch (e: Throwable) {
            val err = e.toAppError()
            val cached = ctx.readCache("conversation:$id", Conversation.serializer())
            if (cached != null && err.retryable) Loaded(cached, true, err) else throw err
        }
    }

    suspend fun start(userId: String): Conversation = apiCall { api.startConversation(StartConversationRequest(userId)) }
    suspend fun setMuted(id: String, value: Boolean) = apiCall { api.mute(id, FlagRequest(value)) }
    suspend fun setArchived(id: String, value: Boolean) = apiCall { api.archive(id, FlagRequest(value)) }
    suspend fun setPinned(id: String, value: Boolean) = apiCall { api.pin(id, FlagRequest(value)) }

    suspend fun clear(id: String) {
        apiCall { api.clear(id) }
        withContext(Dispatchers.IO) { dao.deleteConversation(id) }
    }

    // ------------------------------------------------------------------ messages

    fun observeMessages(conversationId: String, limit: Int): Flow<List<ChatMessage>> =
        dao.observeLatest(conversationId, limit).map { list -> list.map { it.toChat() } }

    /** Fetches everything after the newest stored sequence (reconnect / open sync, PRD §8.5). */
    suspend fun syncNewer(conversationId: String): MessagePage? {
        var after = withContext(Dispatchers.IO) { dao.maxSequence(conversationId) }
        var last: MessagePage? = null
        if (after == null) {
            val page = apiCall { api.messages(conversationId, limit = 50) }
            store(page.items)
            return page
        }
        repeat(10) {
            val page = apiCall { api.messages(conversationId, afterSequence = after, limit = 100) }
            store(page.items)
            last = page
            if (!page.hasMore || page.items.isEmpty()) return page
            after = page.items.maxOf { it.sequence }
        }
        return last
    }

    /** Edits and deletions since a moment (applied to already stored messages). */
    suspend fun syncChanges(conversationId: String, sinceIso: String) {
        val page = apiCall { api.messages(conversationId, changedSince = sinceIso, limit = 100) }
        store(page.items)
    }

    /** Loads an older page; returns false when the beginning was reached. */
    suspend fun loadOlder(conversationId: String): Boolean {
        val before = withContext(Dispatchers.IO) { dao.minSequence(conversationId) } ?: return false
        if (before <= 1) return false
        val page = apiCall { api.messages(conversationId, beforeSequence = before, limit = 50) }
        store(page.items)
        return page.hasMore
    }

    suspend fun store(messages: List<Message>) = withContext(Dispatchers.IO) {
        if (messages.isEmpty()) return@withContext
        dao.upsertServer(messages.map { it.toEntity() })
    }

    /** Applies a realtime `message.new` / `message.updated` event. */
    suspend fun applyEvent(body: JsonObject): Message? {
        val obj = body["message"] as? JsonObject ?: return null
        val message = try { NetworkJson.json.decodeFromJsonElement<Message>(obj) } catch (_: Exception) { return null }
        store(listOf(message))
        return message
    }

    /**
     * Sends a message optimistically: it appears immediately as PENDING, attachments upload, then
     * the server confirms it. The same client_message_id is reused for every retry (PRD §8.3).
     */
    suspend fun send(
        conversationId: String,
        text: String,
        attachments: List<Uri>,
        gifUrl: String?,
        replyTo: ChatMessage?,
    ): String {
        val clientId = "m_" + UUID.randomUUID().toString().replace("-", "")
        val persisted = attachments.map { uploader.persistLocally(it).toString() }
        val type = when {
            gifUrl != null -> "gif"
            persisted.isEmpty() -> "text"
            else -> {
                val mime = uploader.describe(Uri.parse(persisted.first())).mime
                when {
                    mime == "image/gif" -> "gif"
                    mime.startsWith("image/") -> "image"
                    mime.startsWith("video/") -> "video"
                    else -> "file"
                }
            }
        }
        val entity = MessageEntity(
            clientMessageId = clientId,
            serverId = null,
            conversationId = conversationId,
            senderId = ctx.userId,
            sequence = null,
            sortKey = PENDING_BASE + System.currentTimeMillis(),
            messageType = type,
            content = text,
            gifUrl = gifUrl,
            attachmentsJson = "[]",
            replyJson = replyTo?.let {
                NetworkJson.json.encodeToString(ReplyPreview.serializer(), ReplyPreview(it.serverId ?: "", it.senderId, it.type, "active", it.content.take(200)))
            },
            replyToMessageId = replyTo?.serverId,
            isDeleted = false,
            createdAt = Instant.now().toString(),
            editedAt = null,
            localState = if (persisted.isEmpty()) LocalState.PENDING.name else LocalState.UPLOADING.name,
            pendingUploadsJson = if (persisted.isEmpty()) null else NetworkJson.json.encodeToString(uploadsSerializer, persisted.map { PendingUpload(it) }),
        )
        withContext(Dispatchers.IO) {
            dao.insert(entity)
            ctx.db.pendingActions().enqueue(
                PendingActionEntity(
                    opId = clientId, accountId = ctx.userId, type = ACTION_SEND_MESSAGE,
                    payload = NetworkJson.json.encodeToString(SendMessagePayload.serializer(), SendMessagePayload(conversationId, clientId)),
                ),
            )
        }
        return clientId
    }

    /**
     * Delivers one pending message. Returns normally on success or permanent failure (message
     * marked FAILED), throws a retryable [AppError] so the queue can back off.
     */
    suspend fun deliver(clientMessageId: String) = sendMutex.withLock {
        val entity = withContext(Dispatchers.IO) { dao.byClientId(clientMessageId) } ?: return@withLock
        if (entity.localState == LocalState.SENT.name) return@withLock
        try {
            var uploads = entity.pendingUploadsJson?.let { NetworkJson.json.decodeFromString(uploadsSerializer, it) } ?: emptyList()
            if (uploads.any { it.mediaId == null }) {
                withContext(Dispatchers.IO) { dao.setState(clientMessageId, LocalState.UPLOADING.name, null) }
                uploads = uploads.map { u ->
                    if (u.mediaId != null) u else {
                        val uri = Uri.parse(u.uri)
                        val media = uploader.upload(api, uri, MediaPolicy.purposeFor(uploader.describe(uri).mime, chat = true))
                        val updated = u.copy(mediaId = media.id)
                        // Remember finished uploads so a retry doesn't upload them again.
                        val current = withContext(Dispatchers.IO) { dao.byClientId(clientMessageId) } ?: return@withLock
                        val list = (current.pendingUploadsJson?.let { NetworkJson.json.decodeFromString(uploadsSerializer, it) } ?: emptyList())
                            .map { if (it.uri == u.uri) updated else it }
                        withContext(Dispatchers.IO) { dao.insert(current.copy(pendingUploadsJson = NetworkJson.json.encodeToString(uploadsSerializer, list))) }
                        updated
                    }
                }
            }
            withContext(Dispatchers.IO) { dao.setState(clientMessageId, LocalState.SENDING.name, null) }
            val message = apiCall {
                api.sendMessage(
                    entity.conversationId,
                    SendMessageRequest(
                        clientMessageId = clientMessageId,
                        messageType = entity.messageType,
                        content = entity.content,
                        attachmentIds = uploads.mapNotNull { it.mediaId },
                        replyToMessageId = entity.replyToMessageId,
                        gifUrl = entity.gifUrl,
                        clientCreatedAt = entity.createdAt,
                    ),
                )
            }
            store(listOf(message))
            uploads.forEach { uploader.deleteLocalCopy(Uri.parse(it.uri)) }
            withContext(Dispatchers.IO) { ctx.db.pendingActions().remove(clientMessageId) }
        } catch (e: Throwable) {
            val err = e.toAppError()
            if (err.retryable) {
                withContext(Dispatchers.IO) {
                    dao.setState(clientMessageId, LocalState.PENDING.name, err.message)
                }
                throw err
            }
            withContext(Dispatchers.IO) {
                dao.setState(clientMessageId, LocalState.FAILED.name, err.message)
                ctx.db.pendingActions().remove(clientMessageId)
            }
        }
    }

    /** Manual retry of a FAILED message (same client_message_id, so never duplicated). */
    suspend fun retry(clientMessageId: String) {
        val entity = withContext(Dispatchers.IO) { dao.byClientId(clientMessageId) } ?: return
        withContext(Dispatchers.IO) {
            dao.setState(clientMessageId, LocalState.PENDING.name, null)
            ctx.db.pendingActions().enqueue(
                PendingActionEntity(
                    opId = clientMessageId, accountId = ctx.userId, type = ACTION_SEND_MESSAGE,
                    payload = NetworkJson.json.encodeToString(SendMessagePayload.serializer(), SendMessagePayload(entity.conversationId, clientMessageId)),
                ),
            )
        }
    }

    suspend fun discard(clientMessageId: String) = withContext(Dispatchers.IO) {
        dao.byClientId(clientMessageId)?.pendingUploadsJson?.let { json ->
            NetworkJson.json.decodeFromString(uploadsSerializer, json).forEach { uploader.deleteLocalCopy(Uri.parse(it.uri)) }
        }
        dao.delete(clientMessageId)
        ctx.db.pendingActions().remove(clientMessageId)
    }

    suspend fun edit(message: ChatMessage, content: String) {
        val id = message.serverId ?: throw AppError.of(ErrorCode.MESSAGE_FAILED, "This message hasn't been sent yet.")
        store(listOf(apiCall { api.editMessage(id, EditMessageRequest(content)) }))
    }

    suspend fun delete(message: ChatMessage) {
        val id = message.serverId ?: return discard(message.clientMessageId)
        store(listOf(apiCall { api.deleteMessage(id) }))
    }

    suspend fun report(message: ChatMessage, reason: String, details: String) {
        val id = message.serverId ?: return
        apiCall { api.reportMessage(id, MessageReportRequest(reason, details)) }
    }

    suspend fun markRead(conversationId: String, upTo: Long) = apiCall { api.markRead(conversationId, CursorRequest(upTo)) }
    suspend fun markDelivered(conversationId: String, upTo: Long) = apiCall { api.markDelivered(conversationId, CursorRequest(upTo)) }

    suspend fun unsent(): List<MessageEntity> = withContext(Dispatchers.IO) { dao.unsent() }

    private fun Message.toEntity() = MessageEntity(
        clientMessageId = clientMessageId,
        serverId = id,
        conversationId = conversationId,
        senderId = senderId,
        sequence = sequence,
        sortKey = sequence,
        messageType = messageType,
        content = content,
        gifUrl = gifUrl,
        attachmentsJson = NetworkJson.json.encodeToString(mediaSerializer, attachments),
        replyJson = replyTo?.let { NetworkJson.json.encodeToString(ReplyPreview.serializer(), it) },
        replyToMessageId = replyTo?.id,
        isDeleted = isDeleted,
        createdAt = createdAt,
        editedAt = editedAt,
        localState = LocalState.SENT.name,
    )

    private fun MessageEntity.toChat() = ChatMessage(
        clientMessageId = clientMessageId,
        serverId = serverId,
        conversationId = conversationId,
        senderId = senderId,
        sequence = sequence,
        type = messageType,
        content = content,
        gifUrl = gifUrl,
        attachments = try { NetworkJson.json.decodeFromString(mediaSerializer, attachmentsJson) } catch (_: Exception) { emptyList() },
        pendingAttachments = pendingUploadsJson?.let { j ->
            try { NetworkJson.json.decodeFromString(uploadsSerializer, j).map { it.uri } } catch (_: Exception) { emptyList() }
        } ?: emptyList(),
        replyTo = replyJson?.let { try { NetworkJson.json.decodeFromString(ReplyPreview.serializer(), it) } catch (_: Exception) { null } },
        replyToMessageId = replyToMessageId,
        isDeleted = isDeleted,
        createdAt = createdAt,
        editedAt = editedAt,
        localState = LocalState.entries.firstOrNull { it.name == localState } ?: LocalState.SENT,
        failure = failure,
    )

    companion object {
        const val ACTION_SEND_MESSAGE = "SEND_MESSAGE"
        const val PENDING_BASE = 1_000_000_000_000_000L

        fun nextRetryAt(attempt: Int, error: AppError): Long = System.currentTimeMillis() + Backoff.delayMs(attempt, error.retryAfterSeconds)
    }
}
