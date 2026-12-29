package com.past9.phoneaos.server

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One validated JPEG/PNG frame received over the authenticated remote-browser stream. */
data class RemoteBrowserFrame(
    val dataUrl: String,
    val width: Int,
    val height: Int,
    val compressed: Boolean,
    val seq: Int,
    val capturedAt: Long?,
    val viewportWidth: Int? = null,
    val viewportHeight: Int? = null,
) {
    companion object {
        const val MAX_DATA_CHARS = 400_000
        const val MAX_WIDTH = 1920
        const val MAX_HEIGHT = 1080

        /** Parses a server `frame` message; malformed, oversized or non-image payloads are rejected. */
        fun parse(message: JSONObject): RemoteBrowserFrame? {
            if (message.optString("type") != "frame") return null
            val data = message.optString("data")
            if (data.isEmpty() || data.length > MAX_DATA_CHARS) return null
            val lower = data.take(32).lowercase()
            if (!lower.startsWith("data:image/jpeg;base64,") && !lower.startsWith("data:image/png;base64,")) return null
            val width = message.optInt("width", 0)
            val height = message.optInt("height", 0)
            if (width <= 0 || height <= 0 || width > MAX_WIDTH || height > MAX_HEIGHT) return null
            val seq = message.optInt("seq", 0)
            if (seq < 0) return null
            val captured = message.optLong("capturedAt", 0L).takeIf { it > 0L }
            val viewportWidth = message.optInt("viewportWidth", 0).takeIf { it in 1..4096 }
            val viewportHeight = message.optInt("viewportHeight", 0).takeIf { it in 1..4096 }
            return RemoteBrowserFrame(data, width, height, message.optBoolean("compressed", false), seq, captured, viewportWidth, viewportHeight)
        }
    }
}

/** Callbacks are delivered from OkHttp threads; callers must marshal UI updates to their main thread. */
interface RemoteBrowserStreamEvents {
    fun onReady(readOnly: Boolean, expiresAtMs: Long? = null)
    fun onFrame(frame: RemoteBrowserFrame)
    fun onInputAck(ok: Boolean, errorCode: String?, errorMessage: String?)
    fun onClosed(code: Int, reason: String, errorCode: String?)
    fun onError(code: String, message: String)
}

/**
 * Authenticated WebSocket client for `/v1/browser/sessions/:id/stream`. The bearer token stays in the
 * Authorization header (never in logs or events) and the server enforces owner/session authorization,
 * frame limits/rate and takeover-grant validation for input.
 */
class RemoteBrowserStreamClient(
    private val link: ServerLink,
    val sessionId: String,
    private val events: RemoteBrowserStreamEvents,
    baseClient: OkHttpClient = defaultHttpClient(),
) {
    private val http: OkHttpClient = baseClient.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "remote-browser-stream-ping").apply { isDaemon = true }
    }
    @Volatile private var socket: WebSocket? = null
    @Volatile private var pingTask: ScheduledFuture<*>? = null
    private val closed = AtomicBoolean(false)
    val connected: Boolean get() = socket != null && !closed.get()

    fun connect(): JSONObject {
        val base = link.url ?: return error("server_not_configured", "No personal server is configured.")
        val token = link.token ?: return error("server_not_configured", "No personal server is configured.")
        if (sessionId.isBlank()) return error("invalid_input", "session_id is required.")
        val wsUrl = runCatching { streamUrl(base, sessionId) }.getOrElse {
            return error("invalid_input", it.message ?: "Invalid server address.")
        }
        val request = Request.Builder().url(wsUrl).header("Authorization", "Bearer $token").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed.get()) { webSocket.close(1000, "closed"); return }
                startPing(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 450_000) return
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (o.optString("type")) {
                    "ready" -> {
                        val expires = runCatching { java.time.Instant.parse(o.optString("expiresAt")).toEpochMilli() }.getOrNull()
                        events.onReady(o.optBoolean("readOnly", true), expires)
                    }
                    "frame" -> RemoteBrowserFrame.parse(o)?.let(events::onFrame)
                    "input_ack" -> events.onInputAck(true, null, null)
                    "error" -> {
                        val code = o.optString("code").ifBlank { "stream_error" }
                        val message = o.optString("message").ifBlank { "Remote browser stream error." }
                        events.onInputAck(false, code, message)
                        events.onError(code, message)
                    }
                    "closed" -> {
                        val code = o.optString("code").ifBlank { "stream_closed" }
                        events.onClosed(o.optInt("closeCode", 1000), o.optString("reason"), code)
                    }
                    "pong" -> Unit
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                handleClosed(code, reason, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleClosed(code, reason, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = when (response?.code) {
                    401 -> "unauthorized"
                    403 -> "forbidden"
                    404 -> "not_found"
                    426 -> "stream_required"
                    else -> "network_error"
                }
                val message = if (code == "network_error") "Couldn't reach the remote browser stream." else "Remote browser stream rejected ($code)."
                handleClosed(response?.code ?: 1006, t.message.orEmpty().take(120), code)
                events.onError(code, message)
            }
        })
        return JSONObject().put("ok", true).put("sessionId", sessionId)
    }

    fun sendInput(grantId: String, action: JSONObject): JSONObject {
        val ws = socket
        if (ws == null || closed.get()) {
            return JSONObject().put("ok", false).put("error", "input_stream_unavailable")
                .put("message", "No active stream is attached to forward input.")
        }
        val payload = JSONObject().put("type", "input").put("grantId", grantId).put("action", action).toString()
        return if (ws.send(payload)) JSONObject().put("ok", true)
        else JSONObject().put("ok", false).put("error", "input_stream_unavailable").put("message", "The remote browser stream is not connected.")
    }

    fun sendPing(): Boolean = socket?.send(JSONObject().put("type", "ping").toString()) ?: false

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pingTask?.cancel(false); pingTask = null
        runCatching { socket?.close(1000, "client_closed") }
        socket = null
        scheduler.shutdownNow()
    }

    private fun handleClosed(code: Int, reason: String, errorCode: String?) {
        if (!closed.compareAndSet(false, true)) return
        pingTask?.cancel(false); pingTask = null
        socket = null
        scheduler.shutdownNow()
        if (code == 4401) RemoteTakeoverGrants.clear(sessionId)
        events.onClosed(code, reason, errorCode ?: if (code == 4401) "session_revoked" else null)
    }

    private fun startPing(ws: WebSocket) {
        pingTask?.cancel(false)
        pingTask = scheduler.scheduleAtFixedRate({
            if (!closed.get()) ws.send(JSONObject().put("type", "ping").toString())
        }, 10, 10, TimeUnit.SECONDS)
    }

    private fun error(code: String, message: String): JSONObject {
        events.onError(code, message)
        return JSONObject().put("ok", false).put("error", code).put("message", message)
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()

        /** Builds ws(s)://.../v1/browser/sessions/:id/stream after the same https/loopback-only validation as ServerClient. */
        fun streamUrl(base: String, sessionId: String): String {
            val cleaned = base.trim().trimEnd('/')
            val parsed = try { URI(cleaned) } catch (_: Exception) { null }
            val scheme = parsed?.scheme?.lowercase()
            val host = parsed?.host?.lowercase()
            val local = host == "localhost" || host == "127.0.0.1" || host == "::1"
            if (parsed == null || host.isNullOrBlank() || parsed.userInfo != null || parsed.fragment != null ||
                (scheme != "https" && !(scheme == "http" && local))) {
                throw ServerException("invalid_input", "The server address must use https:// (http:// is allowed only for loopback tests).")
            }
            val wsScheme = if (scheme == "https") "wss" else "ws"
            val port = if (parsed.port > 0) ":${parsed.port}" else ""
            val hostPart = if (host.contains(":")) "[$host]" else host
            val prefix = (parsed.rawPath ?: "").trimEnd('/')
            val id = URLEncoder.encode(sessionId, "UTF-8").replace("+", "%20")
            return "$wsScheme://$hostPart$port$prefix/v1/browser/sessions/$id/stream"
        }
    }
}

/** Registry of live stream clients per session; production takeover input is forwarded only to a connected stream. */
object RemoteBrowserStreams {
    private val clients = ConcurrentHashMap<String, RemoteBrowserStreamClient>()

    fun register(client: RemoteBrowserStreamClient) {
        clients.put(client.sessionId, client)?.close()
    }

    fun unregister(client: RemoteBrowserStreamClient) {
        clients.remove(client.sessionId, client)
    }

    fun connected(sessionId: String): Boolean = clients[sessionId]?.connected == true

    fun sendInput(sessionId: String, grantId: String, action: JSONObject): JSONObject {
        val client = clients[sessionId]
            ?: return JSONObject().put("ok", false).put("error", "input_stream_unavailable")
                .put("message", "Open the session stream before sending takeover input.")
        return client.sendInput(grantId, action)
    }

    fun close(sessionId: String) {
        clients.remove(sessionId)?.close()
    }

    fun clearAll() {
        clients.keys.toList().forEach { clients.remove(it)?.close() }
    }
}
