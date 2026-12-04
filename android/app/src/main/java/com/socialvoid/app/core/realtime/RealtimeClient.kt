package com.socialvoid.app.core.realtime

import com.socialvoid.app.core.common.Backoff
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.network.NetworkJson
import com.socialvoid.app.core.network.TokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

enum class ConnectionState { IDLE, CONNECTING, CONNECTED, RECONNECTING, OFFLINE }

/** A server event received over the WebSocket. */
data class RealtimeEvent(val type: String, val body: JsonObject) {
    fun string(key: String): String? = (body[key] as? JsonPrimitive)?.content
    fun long(key: String): Long? = (body[key] as? JsonPrimitive)?.content?.toLongOrNull()
    fun obj(key: String): JsonObject? = body[key] as? JsonObject
}

/**
 * One WebSocket per active account to the user's Durable Object (PRD §8.1–8.2):
 *  - connects only while the app is in the foreground (saves free-tier requests),
 *  - text heartbeat every 35s answered by the server without waking it,
 *  - exponential reconnect with jitter, immediate reconnect when the network returns,
 *  - emits `connection.ready` after every (re)connect so repositories can resync from cursors.
 */
class RealtimeClient(
    baseClient: OkHttpClient,
    private val tokens: TokenSource,
    private val deviceId: () -> String,
    private val scope: CoroutineScope,
) {
    private val client = baseClient.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()
    private val _state = MutableStateFlow(ConnectionState.IDLE)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var wanted = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var viewing: String? = null
    private var attempt = 0
    private var connectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var forceRefreshToken = false
    private val typingSentAt = mutableMapOf<String, Long>()

    fun start() {
        if (wanted) return
        wanted = true
        connectNow()
    }

    fun stop() {
        wanted = false
        connectJob?.cancel()
        heartbeatJob?.cancel()
        socket?.close(1000, "background")
        socket = null
        _state.value = ConnectionState.IDLE
    }

    /** Called when connectivity returns: skip any pending backoff. */
    fun onNetworkAvailable() {
        if (wanted && socket == null) {
            attempt = 0
            connectNow()
        }
    }

    fun onNetworkLost() {
        if (wanted) _state.value = ConnectionState.OFFLINE
    }

    private fun connectNow(delayMs: Long = 0) {
        connectJob?.cancel()
        connectJob = scope.launch(Dispatchers.IO) {
            if (delayMs > 0) delay(delayMs)
            if (!wanted) return@launch
            _state.value = if (attempt == 0) ConnectionState.CONNECTING else ConnectionState.RECONNECTING
            val token = tokens.token(forceRefreshToken)
            forceRefreshToken = false
            if (token == null) {
                scheduleReconnect()
                return@launch
            }
            val request = Request.Builder()
                .url(AppConfig.webSocketUrl)
                .header("Authorization", "Bearer $token")
                .header("X-Device-Id", deviceId())
                .header("X-App-Version", AppConfig.versionName)
                .build()
            socket = client.newWebSocket(request, listener)
        }
    }

    private fun scheduleReconnect() {
        socket = null
        heartbeatJob?.cancel()
        if (!wanted) return
        _state.value = ConnectionState.RECONNECTING
        val wait = Backoff.reconnectDelayMs(attempt++)
        connectNow(wait)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempt = 0
            lastFrameAt = System.currentTimeMillis()
            _state.value = ConnectionState.CONNECTED
            viewing?.let { sendViewing(it) }
            startHeartbeat(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            lastFrameAt = System.currentTimeMillis()
            if (text == "pong") return
            val obj = try { NetworkJson.json.parseToJsonElement(text).jsonObject } catch (_: Exception) { return }
            val type = (obj["type"] as? JsonPrimitive)?.content ?: return
            _events.tryEmit(RealtimeEvent(type, obj))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket !== webSocket && socket != null) return
            when (code) {
                4001 -> { // session revoked / account signed out elsewhere
                    wanted = false
                    socket = null
                    _state.value = ConnectionState.IDLE
                    _events.tryEmit(RealtimeEvent("session.revoked", buildJsonObject { put("type", "session.revoked") }))
                }
                4002 -> { // token too old: reconnect with a fresh token
                    forceRefreshToken = true
                    attempt = 0
                    socket = null
                    connectNow(250)
                }
                else -> scheduleReconnect()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (socket !== webSocket && socket != null) return
            if (response?.code == 401) forceRefreshToken = true
            scheduleReconnect()
        }
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && socket === ws) {
                delay(HEARTBEAT_MS)
                if (System.currentTimeMillis() - lastFrameAt > STALE_MS) {
                    ws.cancel() // triggers onFailure → reconnect
                    return@launch
                }
                ws.send("ping")
            }
        }
    }

    /** Tells the server which conversation is on screen (suppresses pushes for it). */
    fun setViewing(conversationId: String?) {
        viewing = conversationId
        sendViewing(conversationId)
    }

    private fun sendViewing(conversationId: String?) {
        val frame = buildJsonObject {
            put("type", "viewing")
            if (conversationId != null) put("conversation_id", conversationId)
        }
        socket?.send(frame.toString())
    }

    /** Typing events are throttled to one per 3 seconds per conversation (PRD §8.6, §20.4). */
    fun typing(conversationId: String, isTyping: Boolean) {
        val now = System.currentTimeMillis()
        if (isTyping) {
            val last = typingSentAt[conversationId] ?: 0
            if (now - last < 3_000) return
            typingSentAt[conversationId] = now
        } else {
            typingSentAt.remove(conversationId)
        }
        val frame = buildJsonObject {
            put("type", "typing")
            put("conversation_id", conversationId)
            put("is_typing", isTyping)
        }
        socket?.send(frame.toString())
    }

    companion object {
        const val HEARTBEAT_MS = 35_000L
        const val STALE_MS = 80_000L
    }
}
