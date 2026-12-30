package com.past9.phoneaos

import com.past9.phoneaos.server.OkHttpRemoteBrowserStream
import com.past9.phoneaos.server.RemoteBrowserStreamRegistry
import com.past9.phoneaos.server.RemoteBrowserStreamUrls
import com.past9.phoneaos.server.RemoteStreamState
import com.past9.phoneaos.server.RemoteTakeoverGrants
import com.past9.phoneaos.server.ServerException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Task 5 stream client: URL/auth rules, ready/frame parsing, grant-tagged input, ack, close. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteBrowserStreamTest {
    private lateinit var server: MockWebServer
    private val received = Collections.synchronizedList(mutableListOf<String>())
    private val streams = mutableListOf<OkHttpRemoteBrowserStream>()

    /** Minimal complete JPEG-looking byte stream: SOI + APP0 + SOF0 (width 4, height 3) + EOI. */
    private val jpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08, 0x00, 0x03, 0x00, 0x04,
        0x03, 0x01, 0x11, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
        0xFF.toByte(), 0xD9.toByte(),
    )

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    @Before fun setUp() {
        received.clear()
        RemoteBrowserStreamRegistry.clearForTest()
        RemoteTakeoverGrants.clearAll()
        server = MockWebServer()
        server.start()
    }

    @After fun tearDown() {
        streams.forEach { runCatching { it.disconnect() } }
        streams.clear()
        RemoteBrowserStreamRegistry.clearForTest()
        RemoteTakeoverGrants.clearAll()
        runCatching { server.shutdown() }
    }

    private fun awaitUntil(what: String, timeoutMs: Long = 5000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(10)
        }
        assertTrue("timed out waiting for $what", cond())
    }

    private fun serverThatCloses(code: Int, reason: String): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
            webSocket.close(code, reason)
        }
    }

    @Test fun streamUrlRequiresHttpsExceptLoopbackAndNeverEmbedsCredentials() {
        assertEquals("wss://srv.example/v1/browser/sessions/bs1/stream", RemoteBrowserStreamUrls.streamUrl("https://srv.example/", "bs1"))
        assertEquals("ws://127.0.0.1:8080/v1/browser/sessions/bs1/stream", RemoteBrowserStreamUrls.streamUrl("http://127.0.0.1:8080", "bs1"))
        val plain = runCatching { RemoteBrowserStreamUrls.streamUrl("http://srv.example", "bs1") }.exceptionOrNull()
        assertTrue(plain is ServerException); assertEquals("invalid_input", (plain as ServerException).code)
        val userinfo = runCatching { RemoteBrowserStreamUrls.streamUrl("https://user:pass@srv.example", "bs1") }.exceptionOrNull()
        assertTrue(userinfo is ServerException)
        val fragment = runCatching { RemoteBrowserStreamUrls.streamUrl("https://srv.example/#frag", "bs1") }.exceptionOrNull()
        assertTrue(fragment is ServerException)
    }

    @Test fun connectsWithBearerHeaderParsesFrameAckAndSendsInputOnlyWhileLive() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", true).put("seq", 0)
                    .put("maxFrameBytes", 256 * 1024).put("maxWidth", 1920).put("maxHeight", 1080).put("idleTimeoutMs", 30_000)
                    .put("message", "Read-only stream by default").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 7).put("data", b64(jpegBytes))
                    .put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                received += text
                val msg = JSONObject(text)
                when (msg.optString("type")) {
                    "input" -> webSocket.send(JSONObject().put("type", "input_ack").put("grantId", msg.optString("grantId"))
                        .put("actionType", msg.optJSONObject("action")?.optString("type").orEmpty()).toString())
                    "ping" -> webSocket.send(JSONObject().put("type", "pong").put("at", "2026-12-24T00:00:00Z").toString())
                }
            }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "secret-token-canary", pingIntervalMs = 0)
        streams += stream
        val before = runCatching { stream.sendInput("big1", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(before is ServerException); assertEquals("input_stream_unavailable", (before as ServerException).code)

        stream.connect("bs1")
        val request = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(request)
        assertEquals("/v1/browser/sessions/bs1/stream", request!!.path)
        assertEquals("Bearer secret-token-canary", request.getHeader("Authorization"))
        assertFalse("token must stay out of the URL", request.path!!.contains("secret-token-canary"))

        awaitUntil("stream live and frame received") {
            val st = stream.state.value
            st is RemoteStreamState.Live && st.frame != null
        }
        val st = stream.state.value as RemoteStreamState.Live
        assertTrue(st.readOnly)
        val frame = st.frame!!
        assertEquals(7L, frame.seq)
        assertTrue(jpegBytes.contentEquals(frame.jpeg))
        assertEquals(4, frame.width); assertEquals(3, frame.height)

        val blank = runCatching { stream.sendInput(" ", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(blank is ServerException); assertEquals("input_grant_required", (blank as ServerException).code)
        val noGrant = runCatching { stream.sendInput("big1", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(noGrant is ServerException); assertEquals("input_grant_required", (noGrant as ServerException).code)
        assertFalse(received.any { it.contains("\"type\":\"input\"") })

        RemoteTakeoverGrants.put("bs1", "big1", System.currentTimeMillis() + 60_000)
        val ack = stream.sendInput("big1", JSONObject().put("type", "click").put("x", 10).put("y", 20))
        assertEquals("big1", ack.grantId); assertEquals("click", ack.actionType)
        val wire = JSONObject(received.first { it.contains("\"type\":\"input\"") })
        assertEquals("input", wire.getString("type"))
        assertEquals("big1", wire.getString("grantId"))
        assertEquals("click", wire.getJSONObject("action").getString("type"))
        assertEquals(10.0, wire.getJSONObject("action").getDouble("x"), 0.001)

        stream.disconnect()
        awaitUntil("state closed") { stream.state.value is RemoteStreamState.Closed }
        val afterClose = runCatching { stream.sendInput("big1", JSONObject().put("type", "key").put("key", "Enter")) }.exceptionOrNull()
        assertTrue(afterClose is ServerException); assertEquals("input_stream_unavailable", (afterClose as ServerException).code)
        assertNull(RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
    }

    @Test fun rejectsOversizedInvalidAndDuplicateFramesHonestly() {
        val huge = Base64.getEncoder().encodeToString(ByteArray(256 * 1024 + 1))
        val nonJpeg = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 1).put("data", huge).put("width", 10).put("height", 10).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 2).put("data", nonJpeg).put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 2).put("data", b64(jpegBytes)).put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 2).put("data", b64(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 0xFF.toByte(), 0xD9.toByte())))
                    .put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) { received += text }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("frame received") { (stream.state.value as? RemoteStreamState.Live)?.frame?.seq == 2L }
        val frame = (stream.state.value as RemoteStreamState.Live).frame!!
        assertTrue(jpegBytes.contentEquals(frame.jpeg))
        assertEquals(4, frame.width); assertEquals(3, frame.height)
    }

    @Test fun rejectsMalformedBase64AndNonJpegFramesAndBadDimensions() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", true).put("seq", 0).toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 1).put("data", "@@@not-base64@@@").put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 2).put("data", b64(byteArrayOf(1, 2, 3, 4))).put("width", 4).put("height", 3).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 3).put("data", b64(jpegBytes)).put("width", 5000).put("height", 3).put("imageType", "jpeg").toString())
                webSocket.send(JSONObject().put("type", "frame").put("seq", 4).put("data", b64(jpegBytes)).put("width", 4).put("height", 0).put("imageType", "jpeg").toString())
                // Claimed dimensions disagree with the JPEG SOF0 segment (4x3): must be rejected.
                webSocket.send(JSONObject().put("type", "frame").put("seq", 5).put("data", b64(jpegBytes)).put("width", 10).put("height", 3).put("imageType", "jpeg").toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) { received += text }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("live") { stream.state.value is RemoteStreamState.Live }
        Thread.sleep(250)
        val st = stream.state.value as RemoteStreamState.Live
        assertNull("bad frames must never be published", st.frame)
        assertEquals("invalid_frame", stream.lastError.value)
    }

    @Test fun ackMatchesExactGrantIdAndActionTypeAndIgnoresMismatches() = runBlocking {
        val gate = CountDownLatch(2)
        val answered = AtomicBoolean(false)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = JSONObject(text)
                if (msg.optString("type") != "input") return
                received += text
                gate.countDown()
                if (gate.count != 0L || !answered.compareAndSet(false, true)) return
                // Mismatched acks (wrong grant / blank grant) must be ignored, not resolve anything.
                webSocket.send(JSONObject().put("type", "input_ack").put("grantId", "other-grant").put("actionType", "click").toString())
                webSocket.send(JSONObject().put("type", "input_ack").put("grantId", "").put("actionType", "click").toString())
                // Out-of-order but exact acks in strict grantId + actionType order.
                webSocket.send(JSONObject().put("type", "input_ack").put("grantId", "g1").put("actionType", "key").toString())
                webSocket.send(JSONObject().put("type", "input_ack").put("grantId", "g1").put("actionType", "click").toString())
            }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("live") { stream.state.value is RemoteStreamState.Live }
        RemoteTakeoverGrants.put("bs1", "g1", System.currentTimeMillis() + 60_000)
        val click = async { stream.sendInput("g1", JSONObject().put("type", "click").put("x", 1).put("y", 2)) }
        val key = async { stream.sendInput("g1", JSONObject().put("type", "key").put("key", "Enter")) }
        assertEquals("click", click.await().actionType)
        assertEquals("key", key.await().actionType)
        assertEquals("g1", click.await().grantId)
        assertEquals("g1", key.await().grantId)
    }

    @Test fun errorRejectsOnlyMatchingPendingInput() = runBlocking {
        val gate = CountDownLatch(2)
        val answered = AtomicBoolean(false)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = JSONObject(text)
                if (msg.optString("type") != "input") return
                received += text
                gate.countDown()
                if (gate.count != 0L || !answered.compareAndSet(false, true)) return
                // Unknown grant error is mismatched and must not reject either pending input.
                webSocket.send(JSONObject().put("type", "error").put("code", "input_rejected").put("grantId", "other-grant").toString())
                // Exact error rejects only the type input, never the concurrent click.
                webSocket.send(JSONObject().put("type", "error").put("code", "input_rejected").put("grantId", "g1").put("actionType", "type").toString())
                webSocket.send(JSONObject().put("type", "input_ack").put("grantId", "g1").put("actionType", "click").toString())
            }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("live") { stream.state.value is RemoteStreamState.Live }
        RemoteTakeoverGrants.put("bs1", "g1", System.currentTimeMillis() + 60_000)
        kotlinx.coroutines.supervisorScope {
            val click = async { stream.sendInput("g1", JSONObject().put("type", "click").put("x", 1).put("y", 2)) }
            val type = async { stream.sendInput("g1", JSONObject().put("type", "type").put("text", "hi")) }
            val clickAck = click.await()
            assertEquals("click", clickAck.actionType)
            val err = runCatching { type.await() }.exceptionOrNull()
            assertTrue(err is ServerException)
            assertEquals("input_rejected", (err as ServerException).code)
        }
    }

    @Test fun forbiddenTypesExpiredAndUnboundGrantsAreRejectedBeforeSending() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                received += text
                val msg = JSONObject(text)
                if (msg.optString("type") == "input") {
                    webSocket.send(JSONObject().put("type", "input_ack").put("grantId", msg.optString("grantId"))
                        .put("actionType", msg.optJSONObject("action")?.optString("type").orEmpty()).toString())
                }
            }
        }))
        var now = 1_000L
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", clock = { now }, pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("live") { stream.state.value is RemoteStreamState.Live }
        RemoteTakeoverGrants.put("bs1", "g1", 2_000L)

        listOf("script", "evaluate", "download", "uploadFile", "fileChooser", "input", "focus").forEach { type ->
            val err = runCatching { stream.sendInput("g1", JSONObject().put("type", type)) }.exceptionOrNull()
            assertTrue("$type must be rejected locally", err is ServerException)
            assertEquals("input_rejected", (err as ServerException).code)
        }
        val wrongGrant = runCatching { stream.sendInput("g2", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(wrongGrant is ServerException); assertEquals("binding_mismatch", (wrongGrant as ServerException).code)

        // A grant bound to another session is not active for this stream/session binding.
        RemoteTakeoverGrants.put("bs2", "g3", 2_000L)
        val otherSession = runCatching { stream.sendInput("g3", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(otherSession is ServerException); assertEquals("binding_mismatch", (otherSession as ServerException).code)

        now = 3_000L
        val expired = runCatching { stream.sendInput("g1", JSONObject().put("type", "click")) }.exceptionOrNull()
        assertTrue(expired is ServerException); assertEquals("input_grant_required", (expired as ServerException).code)
        assertFalse("no input action may be sent for rejected requests", received.any { it.contains("\"type\":\"input\"") })

        // Registry applies the same whitelist and grant binding before forwarding.
        RemoteBrowserStreamRegistry.attach("bs1", stream)
        RemoteTakeoverGrants.put("bs1", "g4", System.currentTimeMillis() + 60_000)
        val registryForbidden = RemoteBrowserStreamRegistry.sendInput("bs1", "g4", JSONObject().put("type", "script").put("script", "1+1")).exceptionOrNull()
        assertTrue(registryForbidden is ServerException); assertEquals("input_rejected", (registryForbidden as ServerException).code)
        val registryWrong = RemoteBrowserStreamRegistry.sendInput("bs1", "other", JSONObject().put("type", "click")).exceptionOrNull()
        assertTrue(registryWrong is ServerException); assertEquals("binding_mismatch", (registryWrong as ServerException).code)
        val registryOk = RemoteBrowserStreamRegistry.sendInput("bs1", "g4", JSONObject().put("type", "click").put("x", 1).put("y", 1))
        assertTrue(registryOk.isSuccess)
        assertTrue(received.any { it.contains("\"type\":\"input\"") })
        assertFalse(received.any { it.contains("\"type\":\"script\"") })
    }

    @Test fun uncorrelatedServerErrorRejectsAllPendingInputs() = runBlocking {
        val gate = CountDownLatch(2)
        val answered = AtomicBoolean(false)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", 0).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = JSONObject(text)
                if (msg.optString("type") != "input") return
                received += text
                gate.countDown()
                if (gate.count != 0L || !answered.compareAndSet(false, true)) return
                // Error without grantId/actionType must reject every pending input instead of hanging.
                webSocket.send(JSONObject().put("type", "error").put("code", "input_rejected").toString())
            }
        }))
        val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += stream
        stream.connect("bs1")
        awaitUntil("live") { stream.state.value is RemoteStreamState.Live }
        RemoteTakeoverGrants.put("bs1", "g1", System.currentTimeMillis() + 60_000)
        kotlinx.coroutines.supervisorScope {
            val click = async { stream.sendInput("g1", JSONObject().put("type", "click").put("x", 1).put("y", 2)) }
            val type = async { stream.sendInput("g1", JSONObject().put("type", "type").put("text", "hi")) }
            val e1 = runCatching { click.await() }.exceptionOrNull()
            val e2 = runCatching { type.await() }.exceptionOrNull()
            assertTrue(e1 is ServerException); assertEquals("input_rejected", (e1 as ServerException).code)
            assertTrue(e2 is ServerException); assertEquals("input_rejected", (e2 as ServerException).code)
        }
    }

    @Test fun closeCodes4401And4408ClearGrantAndSurfaceReason() = runBlocking {
        listOf(4401 to "session_revoked", 4408 to "idle_timeout").forEach { (code, reason) ->
            received.clear()
            RemoteTakeoverGrants.clearAll()
            server.enqueue(MockResponse().withWebSocketUpgrade(serverThatCloses(code, reason)))
            val stream = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
            streams += stream
            RemoteTakeoverGrants.put("bs1", "g1", System.currentTimeMillis() + 60_000)
            stream.connect("bs1")
            awaitUntil("closed $code") { stream.state.value is RemoteStreamState.Closed }
            val closed = stream.state.value as RemoteStreamState.Closed
            assertEquals(code, closed.code)
            assertEquals(reason, closed.reason)
            assertNull("close $code must clear the local grant", RemoteTakeoverGrants.active("bs1", System.currentTimeMillis()))
            val after = runCatching { stream.sendInput("g1", JSONObject().put("type", "click")) }.exceptionOrNull()
            assertTrue(after is ServerException); assertEquals("input_stream_unavailable", (after as ServerException).code)
        }
    }

    @Test fun readyWithWrongSessionOrInvalidReadOnlyClosesStream() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs2").put("readOnly", false).put("seq", 0).toString())
            }
        }))
        val wrongSession = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += wrongSession
        wrongSession.connect("bs1")
        awaitUntil("wrong ready session closes stream") { wrongSession.state.value is RemoteStreamState.Closed }
        assertEquals("session_mismatch", wrongSession.lastError.value)

        server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", "true").put("seq", 0).toString())
            }
        }))
        val badReadOnly = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += badReadOnly
        badReadOnly.connect("bs1")
        awaitUntil("invalid ready readOnly closes stream") { badReadOnly.state.value is RemoteStreamState.Closed }
        assertEquals("invalid_ready", badReadOnly.lastError.value)

        server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).toString())
            }
        }))
        val missingSeq = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += missingSeq
        missingSeq.connect("bs1")
        awaitUntil("ready without seq closes stream") { missingSeq.state.value is RemoteStreamState.Closed }
        assertEquals("invalid_ready", missingSeq.lastError.value)

        server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                webSocket.send(JSONObject().put("type", "ready").put("sessionId", "bs1").put("readOnly", false).put("seq", -1).toString())
            }
        }))
        val badSeq = OkHttpRemoteBrowserStream(OkHttpClient(), server.url("/").toString(), "tok", pingIntervalMs = 0)
        streams += badSeq
        badSeq.connect("bs1")
        awaitUntil("ready with negative seq closes stream") { badSeq.state.value is RemoteStreamState.Closed }
        assertEquals("invalid_ready", badSeq.lastError.value)
    }
}
