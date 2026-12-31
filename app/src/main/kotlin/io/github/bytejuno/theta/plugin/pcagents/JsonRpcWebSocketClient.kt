package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class JsonRpcNotification(
    val method: String,
    val params: JsonObject,
)

data class JsonRpcServerRequest(
    val id: JsonElement,
    val method: String,
    val params: JsonObject,
)

class JsonRpcException(
    val code: Int,
    override val message: String,
    val data: JsonElement? = null,
) : IOException("JSON-RPC error $code: $message")

/**
 * Shared OkHttp-backed bidirectional JSON-RPC 2.0 WebSocket client with:
 * - Bearer Authorization header on upgrade
 * - Automatic reconnect with exponential backoff
 * - Synchronous ordered listener hooks (so replay bursts arrive before RPC responses resolve)
 * - In-flight request timeout & clean failure propagation
 */
class JsonRpcWebSocketClient(
    private val url: String,
    private val bearerToken: String,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val autoReconnect: Boolean = true,
    private val onConnected: (suspend (JsonRpcWebSocketClient) -> Unit)? = null,
    private val onDisconnected: (() -> Unit)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val closedByUser = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)

    private val notificationListeners = CopyOnWriteArrayList<(JsonRpcNotification) -> Unit>()
    private val serverRequestListeners = CopyOnWriteArrayList<(JsonRpcServerRequest) -> Unit>()

    private val _notifications = MutableSharedFlow<JsonRpcNotification>(extraBufferCapacity = 512)
    val notifications: SharedFlow<JsonRpcNotification> = _notifications.asSharedFlow()

    private val _serverRequests = MutableSharedFlow<JsonRpcServerRequest>(extraBufferCapacity = 128)
    val serverRequests: SharedFlow<JsonRpcServerRequest> = _serverRequests.asSharedFlow()

    private val _connectionState = MutableStateFlow(WsConnectionState.DISCONNECTED)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    var lastError: String? = null
        private set

    fun addNotificationListener(listener: (JsonRpcNotification) -> Unit): () -> Unit {
        notificationListeners.add(listener)
        return { notificationListeners.remove(listener) }
    }

    fun addServerRequestListener(listener: (JsonRpcServerRequest) -> Unit): () -> Unit {
        serverRequestListeners.add(listener)
        return { serverRequestListeners.remove(listener) }
    }

    fun connect() {
        closedByUser.set(false)
        if (activeSocket != null && _connectionState.value == WsConnectionState.CONNECTED) return
        if (_connectionState.value == WsConnectionState.CONNECTING) return
        openSocket(isReconnect = false)
    }

    private fun openSocket(isReconnect: Boolean) {
        if (closedByUser.get()) return
        _connectionState.value = if (isReconnect) WsConnectionState.RECONNECTING else WsConnectionState.CONNECTING
        val reqBuilder = Request.Builder().url(url)
        if (bearerToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $bearerToken")
        }
        val socket = httpClient.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closedByUser.get()) {
                        webSocket.close(1000, "closed")
                        return
                    }
                    activeSocket = webSocket
                    lastError = null
                    reconnectAttempts.set(0)
                    _connectionState.value = WsConnectionState.CONNECTED
                    val cb = onConnected
                    if (cb != null) {
                        scope.launch(Dispatchers.IO) {
                            runCatching { cb(this@JsonRpcWebSocketClient) }
                                .onFailure { err ->
                                    lastError = err.message ?: err.javaClass.simpleName
                                }
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (activeSocket === webSocket && !closedByUser.get()) handleIncomingMessage(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (activeSocket != null && activeSocket !== webSocket) return
                    activeSocket = null
                    onDisconnected?.invoke()
                    failPending(IOException("WebSocket closed ($code): $reason"))
                    if (closedByUser.get()) {
                        _connectionState.value = WsConnectionState.DISCONNECTED
                    } else {
                        scheduleReconnect("Closed ($code): $reason")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (activeSocket != null && activeSocket !== webSocket) return
                    activeSocket = null
                    onDisconnected?.invoke()
                    val detail = response?.let { "HTTP ${it.code} ${it.message}" } ?: (t.message ?: t.javaClass.simpleName)
                    lastError = detail
                    failPending(IOException("WebSocket failure: $detail", t))
                    if (closedByUser.get()) {
                        _connectionState.value = WsConnectionState.DISCONNECTED
                    } else if (response?.code == 401 || response?.code == 403) {
                        // Auth failure won't self-heal with retries; surface FAILED cleanly.
                        _connectionState.value = WsConnectionState.FAILED
                    } else {
                        scheduleReconnect(detail)
                    }
                }
            },
        )
        activeSocket = socket
    }

    private fun scheduleReconnect(reason: String) {
        lastError = reason
        if (!autoReconnect || closedByUser.get()) {
            _connectionState.value = WsConnectionState.FAILED
            return
        }
        _connectionState.value = WsConnectionState.RECONNECTING
        val attempt = reconnectAttempts.incrementAndGet()
        val delayMs = minOf(15_000L, 1_000L shl minOf(attempt - 1, 4))
        reconnectJob?.cancel()
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (!closedByUser.get()) openSocket(isReconnect = true)
        }
    }

    private fun handleIncomingMessage(text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val method = obj["method"]?.jsonPrimitive?.contentOrNull
        val idElem = obj["id"]
        val hasId = idElem != null && idElem !is kotlinx.serialization.json.JsonNull

        if (method != null && hasId) {
            val params = obj["params"] as? JsonObject ?: buildJsonObject {}
            val req = JsonRpcServerRequest(id = idElem, method = method, params = params)
            for (listener in serverRequestListeners) {
                runCatching { listener(req) }
            }
            _serverRequests.tryEmit(req)
            return
        }

        if (method != null) {
            val params = obj["params"] as? JsonObject ?: buildJsonObject {}
            val note = JsonRpcNotification(method = method, params = params)
            for (listener in notificationListeners) {
                runCatching { listener(note) }
            }
            _notifications.tryEmit(note)
            return
        }

        if (hasId) {
            val key = idKey(idElem)
            val deferred = pending.remove(key) ?: return
            val errorObj = obj["error"] as? JsonObject
            if (errorObj != null) {
                val code = errorObj["code"]?.jsonPrimitive?.intOrNull ?: -32000
                val message = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown RPC error"
                deferred.completeExceptionally(JsonRpcException(code, message, errorObj["data"]))
            } else {
                deferred.complete(obj["result"] as? JsonObject ?: buildJsonObject {
                    obj["result"]?.let { put("value", it) }
                })
            }
        }
    }

    suspend fun request(
        method: String,
        params: JsonObject = buildJsonObject {},
        timeoutMs: Long = 20_000L,
    ): JsonObject = enqueue(method, params, timeoutMs).invoke()

    /** Fail synchronously on a closed socket. The returned response must be awaited once. */
    internal fun enqueue(method: String, params: JsonObject, timeoutMs: Long): suspend () -> JsonObject {
        val socket = activeSocket ?: throw IOException("WebSocket not connected ($url)")
        if (_connectionState.value != WsConnectionState.CONNECTED) {
            throw IOException("WebSocket not ready (${_connectionState.value})")
        }
        val id = nextId.getAndIncrement()
        val key = id.toString()
        val deferred = CompletableDeferred<JsonObject>()
        pending[key] = deferred
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val sent = socket.send(frame.toString())
        if (!sent) {
            pending.remove(key)
            throw IOException("Failed to enqueue WebSocket frame for $method")
        }
        return {
            try {
                withTimeout(timeoutMs) { deferred.await() }
            } finally {
                pending.remove(key, deferred)
            }
        }
    }

    fun notify(method: String, params: JsonObject? = null): Boolean {
        val socket = activeSocket ?: return false
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }
        return socket.send(frame.toString())
    }

    fun respond(id: JsonElement, result: JsonElement): Boolean {
        val socket = activeSocket ?: return false
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
        return socket.send(frame.toString())
    }

    fun respondError(id: JsonElement, code: Int, message: String): Boolean {
        val socket = activeSocket ?: return false
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        }
        return socket.send(frame.toString())
    }

    fun close() {
        closedByUser.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        val socket = activeSocket
        activeSocket = null
        socket?.close(1000, "closed")
        failPending(IOException("Client closed"))
        _connectionState.value = WsConnectionState.DISCONNECTED
    }

    private fun failPending(cause: Throwable) {
        val keys = pending.keys.toList()
        for (k in keys) {
            pending.remove(k)?.completeExceptionally(cause)
        }
    }

    companion object {
        fun idKey(id: JsonElement): String = when (id) {
            is JsonPrimitive -> id.content
            else -> id.toString()
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
