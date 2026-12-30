package com.past9.phoneaos.server

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Immutable UI-facing state of one remote browser frame stream. Never carries the bearer token or grant id. */
sealed class RemoteStreamState {
    data object Idle : RemoteStreamState()
    data object Connecting : RemoteStreamState()
    data class Live(val readOnly: Boolean, val frame: RemoteStreamFrame?) : RemoteStreamState()
    data class Closed(val code: Int?, val reason: String?) : RemoteStreamState()
}

/** One validated JPEG frame with the sequence number and pixel bounds reported by the server. */
data class RemoteStreamFrame(
    val seq: Long,
    val width: Int,
    val height: Int,
    val jpeg: ByteArray,
) {
    val sizeBytes: Int get() = jpeg.size
    override fun equals(other: Any?): Boolean =
        other is RemoteStreamFrame && seq == other.seq && width == other.width && height == other.height && jpeg.contentEquals(other.jpeg)
    override fun hashCode(): Int {
        var h = jpeg.contentHashCode()
        h = 31 * h + seq.hashCode()
        h = 31 * h + width
        h = 31 * h + height
        return h
    }
}

/** Acknowledgement returned by the host only after it accepted a grant-bound input action. */
data class RemoteInputAck(val grantId: String, val actionType: String, val receivedAtMs: Long = 0)

/**
 * Local guard shared by the registry and the WebSocket stream: only the bounded human-input action DSL is
 * forwarded, only while an unexpired grant exists for this exact session and matches the grant id.
 */
object RemoteBrowserInputPolicy {
    val ALLOWED_TYPES: Set<String> = setOf("click", "type", "key", "pointer", "scroll", "mouseMove", "mouseDown", "mouseUp")
    val FORBIDDEN_TYPES: Set<String> = setOf("script", "evaluate", "download", "uploadFile", "fileChooser", "input", "focus")

    fun check(action: JSONObject): ServerException? {
        val type = action.optString("type").trim()
        return when {
            type.isEmpty() -> ServerException("invalid_input", "Input action type is required.")
            type in FORBIDDEN_TYPES -> ServerException("input_rejected", "That remote input action is not allowed.")
            type !in ALLOWED_TYPES -> ServerException("invalid_input", "Unsupported remote input action.")
            else -> null
        }
    }

    fun requireAction(action: JSONObject) {
        check(action)?.let { throw it }
    }

    fun requireGrant(sessionId: String, grantId: String, clock: () -> Long = { System.currentTimeMillis() }) {
        val id = sessionId.trim()
        val grant = grantId.trim()
        if (id.isEmpty() || grant.isEmpty()) {
            throw ServerException("input_grant_required", "No active takeover grant for this session; input was rejected.")
        }
        val active = RemoteTakeoverGrants.active(id, clock())
            ?: throw ServerException("input_grant_required", "No active takeover grant for this session; input was rejected.")
        if (active.grantId != grant) {
            throw ServerException("binding_mismatch", "Input grant does not match the active takeover for this session.")
        }
    }
}

/** Transport-neutral contract for one remote browser stream. */
interface RemoteBrowserStream {
    val state: StateFlow<RemoteStreamState>
    fun connect(sessionId: String)
    fun disconnect()
    suspend fun sendInput(grantId: String, action: JSONObject): RemoteInputAck
}

/** Process-local registry of the live stream for each session; the backend forwards input through it. */
object RemoteBrowserStreamRegistry {
    private val streams = ConcurrentHashMap<String, RemoteBrowserStream>()

    fun attach(sessionId: String, stream: RemoteBrowserStream) {
        streams[sessionId.trim()] = stream
    }

    suspend fun sendInput(sessionId: String, grantId: String, action: JSONObject): Result<Unit> = runCatching {
        val id = sessionId.trim()
        RemoteBrowserInputPolicy.requireAction(action)
        val stream = streams[id] ?: throw ServerException("input_stream_unavailable", "No active stream is attached to forward input.")
        if (stream.state.value !is RemoteStreamState.Live) {
            if (stream.state.value is RemoteStreamState.Closed) RemoteTakeoverGrants.clear(id)
            throw ServerException("input_stream_unavailable", "The browser stream is not connected.")
        }
        RemoteBrowserInputPolicy.requireGrant(id, grantId)
        stream.sendInput(grantId.trim(), action)
        Unit
    }

    fun detach(sessionId: String) {
        streams.remove(sessionId.trim())
    }

    fun attached(sessionId: String): RemoteBrowserStream? = streams[sessionId.trim()]

    fun clearForTest() = streams.clear()
}

/** URL rules for the browser stream; mirrors ServerClient's HTTPS requirement with a loopback exception for tests. */
object RemoteBrowserStreamUrls {
    fun cleanBase(base: String): String {
        val u = base.trim().trimEnd('/')
        val parsed = try { URI(u) } catch (_: Exception) { null }
        val scheme = parsed?.scheme?.lowercase()
        val host = parsed?.host?.lowercase()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1"
        if (parsed == null || host.isNullOrBlank() || parsed.userInfo != null || parsed.fragment != null ||
            (scheme != "https" && !(scheme == "http" && local))) {
            throw ServerException("invalid_input", "The server address must use https:// (http:// is allowed only for loopback tests).")
        }
        return u
    }

    fun streamUrl(base: String, sessionId: String): String {
        val clean = cleanBase(base)
        val lower = clean.lowercase()
        val ws = when {
            lower.startsWith("https://") -> "wss://" + clean.substring(8)
            lower.startsWith("http://") -> "ws://" + clean.substring(7)
            else -> throw ServerException("invalid_input", "The server address must use https://.")
        }
        val id = URLEncoder.encode(sessionId.trim(), "UTF-8").replace("+", "%20")
        return "$ws/v1/browser/sessions/$id/stream"
    }
}

/**
 * Authenticated WebSocket client for `/v1/browser/sessions/:id/stream`. It parses ready/frame/input_ack/error/pong,
 * keeps the latest bounded JPEG frame and forwards granted human input. The bearer token is sent only in the
 * Authorization header (never in the URL, state, reasons or logs).
 */
class OkHttpRemoteBrowserStream(
    private val client: OkHttpClient,
    private val baseUrl: String,
    private val token: String,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pingIntervalMs: Long = 15_000,
    private val ackTimeoutMs: Long = 15_000,
) : RemoteBrowserStream {
    private val _state = MutableStateFlow<RemoteStreamState>(RemoteStreamState.Idle)
    override val state: StateFlow<RemoteStreamState> = _state.asStateFlow()

    /** Last ignored/invalid frame or server error code, safe for a status label (never carries input or tokens). */
    val lastError = MutableStateFlow<String?>(null)
    @Volatile var currentSessionId: String? = null; private set

    private data class PendingInput(val grantId: String, val actionType: String, val answer: CompletableDeferred<RemoteInputAck>)

    @Volatile private var socket: WebSocket? = null
    @Volatile private var closedByClient = false
    @Volatile private var serverCloseCode: Int? = null
    @Volatile private var serverCloseReason: String? = null
    @Volatile private var pinger: Timer? = null
    private val lock = Any()
    private val pending = ArrayDeque<PendingInput>()
    private var lastSeq = -1L

    override fun connect(sessionId: String) {
        val id = sessionId.trim()
        if (id.isEmpty()) {
            clearGrantForSession()
            _state.value = RemoteStreamState.Closed(null, "invalid_session")
            return
        }
        synchronized(lock) {
            if (_state.value is RemoteStreamState.Connecting || _state.value is RemoteStreamState.Live) return
            closedByClient = false
            serverCloseCode = null
            serverCloseReason = null
            lastSeq = -1L
            lastError.value = null
            currentSessionId = id
            _state.value = RemoteStreamState.Connecting
            val wsUrl = try {
                RemoteBrowserStreamUrls.streamUrl(baseUrl, id)
            } catch (_: Exception) {
                clearGrantForSession()
                _state.value = RemoteStreamState.Closed(null, "invalid_server_url")
                return
            }
            if (token.isBlank()) {
                clearGrantForSession()
                _state.value = RemoteStreamState.Closed(null, "unauthorized")
                return
            }
            val request = try {
                Request.Builder().url(wsUrl).header("Authorization", "Bearer $token").build()
            } catch (_: Exception) {
                clearGrantForSession()
                _state.value = RemoteStreamState.Closed(null, "invalid_server_url")
                return
            }
            try {
                socket = client.newWebSocket(request, listener)
            } catch (_: Exception) {
                clearGrantForSession()
                _state.value = RemoteStreamState.Closed(null, "connect_failed")
            }
        }
    }

    private fun clearGrantForSession() {
        val sid = currentSessionId ?: return
        RemoteTakeoverGrants.clear(sid)
    }

    override fun disconnect() {
        closedByClient = true
        clearGrantForSession()
        stopPinger()
        val ws = synchronized(lock) {
            val s = socket
            socket = null
            s
        }
        try { ws?.close(1000, "client_closed") } catch (_: Exception) {}
        try { ws?.cancel() } catch (_: Exception) {}
        failPending("input_stream_unavailable")
        if (_state.value !is RemoteStreamState.Closed) {
            _state.value = RemoteStreamState.Closed(1000, "client_closed")
        }
    }

    override suspend fun sendInput(grantId: String, action: JSONObject): RemoteInputAck {
        RemoteBrowserInputPolicy.requireAction(action)
        val grant = grantId.trim()
        if (grant.isEmpty()) throw ServerException("input_grant_required", "No active takeover grant for this session; input was rejected.")
        val ws = socket
        if (_state.value !is RemoteStreamState.Live || ws == null) {
            if (_state.value is RemoteStreamState.Closed) clearGrantForSession()
            throw ServerException("input_stream_unavailable", "The browser stream is not connected.")
        }
        val session = currentSessionId
            ?: throw ServerException("input_stream_unavailable", "The browser stream is not bound to a session.")
        RemoteBrowserInputPolicy.requireGrant(session, grant, clock)
        val actionType = action.optString("type").trim()
        val pendingInput = PendingInput(grant, actionType, CompletableDeferred())
        synchronized(lock) { pending.addLast(pendingInput) }
        val msg = JSONObject().put("type", "input").put("grantId", grant).put("action", JSONObject(action.toString()))
        val sent = try { ws.send(msg.toString()) } catch (_: Exception) { false }
        if (!sent) {
            synchronized(lock) { pending.remove(pendingInput) }
            throw ServerException("input_stream_unavailable", "The browser stream is closing.")
        }
        val ack = try {
            withTimeoutOrNull(ackTimeoutMs) { pendingInput.answer.await() }
        } finally {
            synchronized(lock) { pending.remove(pendingInput) }
        }
        return ack ?: throw ServerException("input_timeout", "The host did not acknowledge the input in time.")
    }

    /** Application-level keepalive the server understands as activity; returns false when not live. */
    fun ping(): Boolean {
        if (_state.value !is RemoteStreamState.Live) return false
        return try { socket?.send(JSONObject().put("type", "ping").toString()) ?: false } catch (_: Exception) { false }
    }

    private fun failPending(code: String) {
        val list = synchronized(lock) { pending.toList().also { pending.clear() } }
        list.forEach { it.answer.completeExceptionally(ServerException(code, "The browser stream is unavailable.")) }
    }

    private fun stopPinger() {
        try { pinger?.cancel() } catch (_: Exception) {}
        pinger = null
    }

    private fun startPinger(ws: WebSocket) {
        if (pingIntervalMs <= 0) return
        stopPinger()
        val timer = Timer("remote-browser-stream-ping", true)
        pinger = timer
        try {
            timer.scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    if (_state.value !is RemoteStreamState.Live) return
                    try { ws.send(JSONObject().put("type", "ping").toString()) } catch (_: Exception) {}
                }
            }, pingIntervalMs, pingIntervalMs)
        } catch (_: Exception) { pinger = null }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (closedByClient) {
                try { webSocket.close(1000, "client_closed") } catch (_: Exception) {}
                return
            }
            socket = webSocket
            startPinger(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleMessage(text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            serverCloseCode = code
            serverCloseReason = reason
            try { webSocket.close(1000, null) } catch (_: Exception) {}
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            stopPinger()
            if (socket === webSocket) socket = null
            clearGrantForSession()
            failPending("input_stream_unavailable")
            val finalCode = serverCloseCode ?: code
            val storedReason = serverCloseReason
            val finalReason = when {
                closedByClient -> "client_closed"
                !storedReason.isNullOrBlank() -> storedReason.trim().take(160)
                reason.isNotBlank() -> reason.trim().take(160)
                finalCode == 4401 -> "unauthorized"
                finalCode == 4408 -> "idle_timeout"
                else -> "stream_closed"
            }
            if (_state.value !is RemoteStreamState.Closed) {
                _state.value = RemoteStreamState.Closed(finalCode, finalReason)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            stopPinger()
            if (socket === webSocket) socket = null
            clearGrantForSession()
            failPending("input_stream_unavailable")
            if (_state.value !is RemoteStreamState.Closed) {
                val reason = when {
                    closedByClient -> "client_closed"
                    response?.code == 401 -> "unauthorized"
                    else -> "stream_unavailable"
                }
                _state.value = RemoteStreamState.Closed(response?.code, reason)
            }
        }
    }

    private fun handleMessage(text: String) {
        val msg = try { JSONObject(text) } catch (_: Exception) {
            lastError.value = "invalid_json"
            return
        }
        when (msg.optString("type")) {
            "ready" -> {
                val requested = currentSessionId
                val readySession = msg.optString("sessionId").trim()
                val readOnlyRaw = msg.opt("readOnly")
                val seqRaw = msg.opt("seq")
                val seqValid = seqRaw is Number && seqRaw.toLong() >= 0L && seqRaw.toDouble() == seqRaw.toLong().toDouble()
                if (requested == null || readySession != requested || readOnlyRaw !is Boolean || !seqValid) {
                    val reason = if (requested == null || readySession != requested) "session_mismatch" else "invalid_ready"
                    lastError.value = reason
                    socket?.close(1008, reason)
                    _state.update { s -> if (s is RemoteStreamState.Closed) s else RemoteStreamState.Closed(1008, reason) }
                    return
                }
                val readOnly = readOnlyRaw
                _state.update { s ->
                    val existing = (s as? RemoteStreamState.Live)?.frame
                    if (s is RemoteStreamState.Closed) s else RemoteStreamState.Live(readOnly, existing)
                }
            }
            "frame" -> handleFrame(msg)
            "input_ack" -> {
                val grantId = msg.optString("grantId").trim()
                val actionType = msg.optString("actionType").trim()
                if (grantId.isEmpty() || actionType.isEmpty()) return
                val ack = RemoteInputAck(grantId, actionType, clock())
                val target = synchronized(lock) {
                    val match = pending.firstOrNull { it.grantId == grantId && it.actionType == actionType }
                    if (match != null) pending.remove(match)
                    match
                }
                if (target != null) {
                    target.answer.complete(ack)
                    lastError.value = null
                }
            }
            "error" -> {
                val code = msg.optString("code").ifBlank { "stream_error" }
                lastError.value = code
                val grantId = msg.optString("grantId").trim()
                val actionType = msg.optString("actionType").trim()
                val targets = synchronized(lock) {
                    val selected = when {
                        grantId.isNotEmpty() -> pending.filter {
                            it.grantId == grantId && (actionType.isEmpty() || it.actionType == actionType)
                        }
                        actionType.isNotEmpty() -> pending.filter { it.actionType == actionType }
                        else -> pending.toList()
                    }
                    pending.removeAll(selected.toSet())
                    selected
                }
                targets.forEach { it.answer.completeExceptionally(ServerException(code, "The host rejected the input.")) }
            }
            "pong" -> {}
            else -> {}
        }
    }

    private fun handleFrame(msg: JSONObject) {
        val raw = msg.opt("data")
        if (raw !is String || raw.isEmpty()) {
            lastError.value = "invalid_frame"
            return
        }
        if (raw.length > MAX_FRAME_BYTES * 2 + 16) {
            lastError.value = "frame_too_large"
            return
        }
        if (raw.length % 4 != 0 || !BASE64_FRAME.matches(raw)) {
            lastError.value = "invalid_frame"
            return
        }
        val bytes = try {
            Base64.getDecoder().decode(raw)
        } catch (_: Exception) {
            lastError.value = "invalid_frame"
            return
        }
        if (bytes.isEmpty() || Base64.getEncoder().encodeToString(bytes) != raw) {
            lastError.value = "invalid_frame"
            return
        }
        if (bytes.size > MAX_FRAME_BYTES) {
            lastError.value = "frame_too_large"
            return
        }
        val decodedDims = jpegDimensions(bytes)
        if (decodedDims == null) {
            lastError.value = "invalid_frame"
            return
        }
        val width = msg.optInt("width", 0)
        val height = msg.optInt("height", 0)
        if (width <= 0 || height <= 0 || width > MAX_WIDTH || height > MAX_HEIGHT) {
            lastError.value = "invalid_resolution"
            return
        }
        if (width != decodedDims.first || height != decodedDims.second) {
            lastError.value = "invalid_frame"
            return
        }
        val imageType = msg.optString("imageType").ifBlank { msg.optString("mime") }
        if (imageType.isNotBlank() && imageType.lowercase() !in setOf("jpeg", "jpg", "image/jpeg")) {
            lastError.value = "invalid_frame"
            return
        }
        val seq = msg.optLong("seq", -1L)
        if (seq < 0 || seq <= lastSeq) return
        val live = _state.value as? RemoteStreamState.Live ?: return
        lastSeq = seq
        _state.value = live.copy(frame = RemoteStreamFrame(seq, width, height, bytes))
        lastError.value = null
    }

    /** True only for a complete JPEG byte stream: SOI (FF D8) followed by EOI (FF D9). */
    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[bytes.size - 2] == 0xFF.toByte() && bytes[bytes.size - 1] == 0xD9.toByte()

    /**
     * Decodes width and height from the first JPEG Start-Of-Frame segment, so the client never trusts
     * server-claimed dimensions that disagree with the actual image bytes. Returns null for malformed input.
     */
    private fun jpegDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (!isJpeg(bytes)) return null
        var i = 2
        while (i + 3 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) { i++; continue }
            var marker = i + 1
            while (marker < bytes.size && bytes[marker] == 0xFF.toByte()) marker++
            if (marker + 1 >= bytes.size) return null
            val m = bytes[marker].toInt() and 0xFF
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { i = marker + 1; continue }
            if (m == 0xD9 || m == 0xDA) return null
            if (marker + 2 >= bytes.size) return null
            val len = ((bytes[marker + 1].toInt() and 0xFF) shl 8) or (bytes[marker + 2].toInt() and 0xFF)
            if (len < 2) return null
            val end = marker + 1 + len
            if (end > bytes.size) return null
            if (m in setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)) {
                if (len < 7 || marker + 7 >= bytes.size) return null
                val h = ((bytes[marker + 4].toInt() and 0xFF) shl 8) or (bytes[marker + 5].toInt() and 0xFF)
                val w = ((bytes[marker + 6].toInt() and 0xFF) shl 8) or (bytes[marker + 7].toInt() and 0xFF)
                return if (w > 0 && h > 0) w to h else null
            }
            i = end
        }
        return null
    }

    companion object {
        const val MAX_FRAME_BYTES = 256 * 1024
        const val MAX_WIDTH = 1920
        const val MAX_HEIGHT = 1080
        private val BASE64_FRAME = Regex("^[A-Za-z0-9+/]+={0,2}$")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
