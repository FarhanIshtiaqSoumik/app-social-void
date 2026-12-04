package com.socialvoid.app.core.data

import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.database.PendingActionEntity
import com.socialvoid.app.core.network.CursorRequest
import com.socialvoid.app.core.network.NetworkJson
import com.socialvoid.app.core.network.ReactionRequest
import com.socialvoid.app.core.network.apiCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable data class ReactionPayload(val postId: String, val reaction: String? = null)
@Serializable data class ReadPayload(val conversationId: String, val upTo: Long)

/**
 * The pending-action queue (PRD §18.3): actions that must reach the server eventually are stored
 * in Room with retry metadata and processed in order, with 2/5/10/20s→60s backoff and Retry-After.
 */
class PendingActions(private val ctx: AccountContext, private val repos: Repositories) {
    private val dao get() = ctx.db.pendingActions()

    suspend fun enqueueReaction(postId: String, reaction: String?) = withContext(Dispatchers.IO) {
        dao.enqueue(
            PendingActionEntity(
                opId = "react:$postId", accountId = ctx.userId, type = TYPE_REACT_POST,
                payload = NetworkJson.json.encodeToString(ReactionPayload.serializer(), ReactionPayload(postId, reaction)),
            ),
        )
    }

    suspend fun enqueueRead(conversationId: String, upTo: Long) = withContext(Dispatchers.IO) {
        dao.enqueue(
            PendingActionEntity(
                opId = "read:$conversationId", accountId = ctx.userId, type = TYPE_MARK_READ,
                payload = NetworkJson.json.encodeToString(ReadPayload.serializer(), ReadPayload(conversationId, upTo)),
            ),
        )
    }

    /** Processes due actions. Returns the earliest next retry time, or null when the queue is empty. */
    suspend fun processDue(): Long? {
        val due = withContext(Dispatchers.IO) { dao.due(System.currentTimeMillis()) }
        for (action in due) {
            try {
                execute(action)
                withContext(Dispatchers.IO) { dao.remove(action.opId) }
            } catch (e: Throwable) {
                val err = e.toAppError()
                if (err.retryable) {
                    withContext(Dispatchers.IO) {
                        dao.reschedule(action.opId, err.code.name, ChatRepository.nextRetryAt(action.retryCount, err))
                    }
                    // Keep message order: stop at the first failing message.
                    if (action.type == ChatRepository.ACTION_SEND_MESSAGE) break
                } else {
                    withContext(Dispatchers.IO) { dao.remove(action.opId) }
                }
            }
        }
        return withContext(Dispatchers.IO) { dao.nextDue() }
    }

    private suspend fun execute(action: PendingActionEntity) {
        when (action.type) {
            ChatRepository.ACTION_SEND_MESSAGE -> {
                val p = NetworkJson.json.decodeFromString(SendMessagePayload.serializer(), action.payload)
                repos.chat.deliver(p.clientMessageId)
            }
            TYPE_REACT_POST -> {
                val p = NetworkJson.json.decodeFromString(ReactionPayload.serializer(), action.payload)
                if (p.reaction == null) apiCall { ctx.api.unreactPost(p.postId) } else apiCall { ctx.api.reactToPost(p.postId, ReactionRequest(p.reaction)) }
            }
            TYPE_MARK_READ -> {
                val p = NetworkJson.json.decodeFromString(ReadPayload.serializer(), action.payload)
                apiCall { ctx.api.markRead(p.conversationId, CursorRequest(p.upTo)) }
            }
            else -> throw AppError.of(com.socialvoid.app.core.common.ErrorCode.SYNC_FAILED, "Unknown action")
        }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) { dao.count() }

    companion object {
        const val TYPE_REACT_POST = "REACT_POST"
        const val TYPE_MARK_READ = "MARK_READ"
    }
}
