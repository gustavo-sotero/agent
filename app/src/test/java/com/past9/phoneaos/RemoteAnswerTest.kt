package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.LinkProblem
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.remote.RpcClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Step 5 of the UI/UX batch on a PAIRED phone: the remote path keeps its own contract (it asks the computer), but it
 * still may not answer a settled card twice — a second tap would re-send the decision the computer already received.
 * The local path guards this with `pending` (agent/AgentRuntime.kt); this is the remote counterpart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteAnswerTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun aSecondTapOnASettledCardWritesNothing() = runBlocking {
        val db = AppDb.inMemory(app)
        val session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        val id = db.chat().insert(ChatItem(kind = "question", text = "Which one?", meta = """{"answer":"A"}"""))

        assertNull(session.claimAnswer(id, "B"))
        assertEquals("A", JSONObject(db.chat().get(id)!!.meta).optString("answer"))
    }

    @Test
    fun theFirstAnswerIsRecordedAndTheSecondIsRefused() = runBlocking {
        val db = AppDb.inMemory(app)
        val session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        val id = db.chat().insert(ChatItem(kind = "question", text = "Which one?"))

        assertNotNull(session.claimAnswer(id, "A"))
        assertNull(session.claimAnswer(id, "B"))
        assertEquals("A", JSONObject(db.chat().get(id)!!.meta).optString("answer"))
    }

    /** Step 5 dependencies: a second tap on a settled card sends no second RPC through the real session path. */
    @Test
    fun aSecondTapOnASettledCardSendsNoSecondRpc() = runBlocking {
        val db = AppDb.inMemory(app)
        val server = MockWebServer()
        val calls = CopyOnWriteArrayList<JSONObject>()
        val sockets = CopyOnWriteArrayList<WebSocket>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = runCatching { JSONObject(text) }.getOrNull() ?: return
                    if (frame.optString("type") != "call") return
                    calls += frame
                    webSocket.send(JSONObject().put("type", "result").put("id", frame.getString("id")).put("ok", true).put("value", JSONObject()).toString())
                }
            })
        }
        server.start()
        val session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        val rpc = RpcClient(OkHttpClient(), server.url("/").toString().trimEnd('/'), "pass", { JSONObject() }, object : RpcClient.Listener {
            override fun onOpen(rpc: RpcClient) {}
            override fun onEvent(rpc: RpcClient, name: String, payload: Any?) {}
            override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) {}
        })
        RemoteSession::class.java.getDeclaredField("rpc").apply { isAccessible = true }.set(session, rpc)
        rpc.connect()
        withTimeout(5_000) { while (!rpc.isOpen) delay(10) }
        try {
            val id = db.chat().insert(ChatItem(kind = "question", text = "Which one?"))
            session.ids.learn("q-1", id)
            session.answer(id, "A")
            withTimeout(5_000) { while (calls.isEmpty()) delay(10) }
            session.answer(id, "B")
            delay(250)
            assertEquals("one settled card, one RPC", 1, calls.size)
            assertEquals("chat.answer", calls.single().getString("method"))
            val args = calls.single().getJSONArray("args")
            assertEquals("q-1", args.getString(0))
            assertEquals("A", args.getString(1))
            assertEquals("A", JSONObject(db.chat().get(id)!!.meta).optString("answer"))
        } finally {
            runCatching { rpc.close() }
            runCatching { session.close() }
            // The server holds its side of the upgraded socket until it is closed too; otherwise shutdown waits.
            sockets.forEach { runCatching { it.close(1000, null) } }
            runCatching { server.shutdown() }
            db.close()
        }
    }
}
