package com.past9.phoneaos

import android.Manifest
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.LinkProblem
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.remote.RpcClient
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.ui.screens.Approval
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    private data class Sent(
        val meta: JSONObject,
        val calls: List<JSONObject>,
        val notices: List<ChatItem>,
        val notificationCleared: Boolean,
        val secondClaimRefused: Boolean,
    )

    /**
     * Drives the real `RemoteSession.answer` over a real `RpcClient` and MockWebServer socket, with the computer
     * refusing the call with [error]. Posts the card's shade notification first so its removal can be observed.
     */
    private suspend fun refuseAnswer(item: ChatItem, option: String, error: String, probeSecondClaim: Boolean = false): Sent {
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
                    webSocket.send(JSONObject().put("type", "result").put("id", frame.getString("id")).put("ok", false).put("error", error).toString())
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
        return try {
            val id = db.chat().insert(item)
            session.ids.learn("r-1", id)
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.cancelAll()
            NotificationManagerCompat.from(app).notify(id.toInt(),
                NotificationCompat.Builder(app, AndroidPhone.CH_MESSAGES)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Approve?").build())
            assertNotNull("the card waits in the shade", shadowOf(nm).getNotification(id.toInt()))

            session.answer(id, option)
            withTimeout(5_000) {
                while (calls.isEmpty() || !settled(db.chat().get(id)!!)) delay(10)
            }
            if (db.chat().items().none { it.kind == "notice" }) {
                // Conflicts launch no notice; give a stray one a chance to show up before asserting none did.
                delay(150)
            }
            val current = db.chat().get(id)!!
            val notices = db.chat().items().filter { it.kind == "notice" }
            // Probe only settled winners: a failure or a winner-less conflict has no answer to lock, and probing
            // would write a second answer into the row under assertion.
            val secondClaim = if (probeSecondClaim) session.claimAnswer(id, "Another") else null
            Sent(JSONObject(current.meta), calls.toList(), notices,
                notificationCleared = shadowOf(nm).getNotification(id.toInt()) == null,
                secondClaimRefused = secondClaim == null)
        } finally {
            runCatching { rpc.close() }
            runCatching { session.close() }
            sockets.forEach { runCatching { it.close(1000, null) } }
            runCatching { server.shutdown() }
            db.close()
        }
    }

    private fun settled(item: ChatItem): Boolean {
        val m = JSONObject(item.meta)
        return m.optBoolean(Approval.FAILED_KEY) || m.optString(Approval.NOTE_KEY).isNotEmpty()
    }

    private fun approvalItem() = ChatItem(
        kind = "approval",
        text = "APPROVAL|Send the email|To: client@example.com",
        meta = JSONObject().put("remoteKind", "approval").put("summary", "Send the email").put("details", "To: client@example.com").toString(),
    )

    private fun questionItem() = ChatItem(
        kind = "question",
        text = "Which day?",
        meta = JSONObject().put("remoteKind", "question").put("options", JSONArray(listOf("Monday", "Tuesday"))).toString(),
    )

    private fun assertConflict(sent: Sent) {
        assertFalse("a conflict is not a failure", sent.meta.has(Approval.FAILED_KEY))
        assertTrue("a conflict writes no failure notice", sent.notices.isEmpty())
        assertTrue("the answered card leaves the shade", sent.notificationCleared)
        assertEquals("only one RPC reaches the computer", 1, sent.calls.size)
        assertTrue("no second answer is claimed", sent.secondClaimRefused)
    }

    @Test
    fun conflictingApprovalAlreadyApprovedElsewhereKeepsTheWinnerAndRpcShape() = runBlocking {
        val sent = refuseAnswer(approvalItem(), "Decline", "already decided: approve by Pixel 9", probeSecondClaim = true)
        assertConflict(sent)
        assertEquals("chat.decide", sent.calls.single().getString("method"))
        val args = sent.calls.single().getJSONArray("args")
        assertEquals("r-1", args.getString(0))
        assertEquals("decline", args.getString(1))
        assertEquals("Approve", sent.meta.getString("answer"))
        assertEquals("Already decided: approve by Pixel 9.", sent.meta.getString(Approval.NOTE_KEY))
    }

    @Test
    fun conflictingApprovalAlreadyDeclinedElsewhereKeepsTheWinner() = runBlocking {
        val sent = refuseAnswer(approvalItem(), "Approve", "already decided: decline by desktop", probeSecondClaim = true)
        assertConflict(sent)
        assertEquals("chat.decide", sent.calls.single().getString("method"))
        assertEquals("approve", sent.calls.single().getJSONArray("args").getString(1))
        assertEquals("Decline", sent.meta.getString("answer"))
        assertEquals("Already decided: decline by desktop.", sent.meta.getString(Approval.NOTE_KEY))
    }

    @Test
    fun conflictingQuestionAlreadyAnsweredElsewhereKeepsTheWinner() = runBlocking {
        val sent = refuseAnswer(questionItem(), "Monday", "Already answered: Tuesday by desktop", probeSecondClaim = true)
        assertConflict(sent)
        assertEquals("chat.answer", sent.calls.single().getString("method"))
        val args = sent.calls.single().getJSONArray("args")
        assertEquals("r-1", args.getString(0))
        assertEquals("Monday", args.getString(1))
        assertEquals("Tuesday", sent.meta.getString("answer"))
        assertEquals("Already answered: Tuesday by desktop.", sent.meta.getString(Approval.NOTE_KEY))
    }

    @Test
    fun rpcWrappedConflictStillKeepsTheWinningAnswer() = runBlocking {
        val sent = refuseAnswer(approvalItem(), "Decline",
            "Error invoking remote method 'agent:chat.decide': Error: already decided: approve by Pixel 9", probeSecondClaim = true)
        assertConflict(sent)
        assertEquals("chat.decide", sent.calls.single().getString("method"))
        assertEquals("Approve", sent.meta.getString("answer"))
        assertEquals("Already decided: approve by Pixel 9.", sent.meta.getString(Approval.NOTE_KEY))
    }

    @Test
    fun conflictWithNoReadableWinnerClearsTheAnswerAndKeepsTheNote() = runBlocking {
        val sent = refuseAnswer(questionItem(), "Monday", "already answered")
        assertFalse("a conflict is not a failure", sent.meta.has(Approval.FAILED_KEY))
        assertFalse("there is no winner to show", sent.meta.has("answer"))
        assertEquals("Already answered.", sent.meta.getString(Approval.NOTE_KEY))
        assertTrue("a conflict writes no failure notice", sent.notices.isEmpty())
        assertTrue("the answered card leaves the shade", sent.notificationCleared)
        assertEquals("only one RPC reaches the computer", 1, sent.calls.size)
        assertEquals("chat.answer", sent.calls.single().getString("method"))
    }

    @Test
    fun ordinaryFailureClearsTheAnswerSetsTheFlagAndShowsOneNotice() = runBlocking {
        val sent = refuseAnswer(approvalItem(), "Approve", "computer offline")
        assertTrue("the failed decision is marked", sent.meta.getBoolean(Approval.FAILED_KEY))
        assertFalse("the provisional answer waits for a retry", sent.meta.has("answer"))
        assertFalse("a transport failure has no conflict note", sent.meta.has(Approval.NOTE_KEY))
        assertTrue("the answered card leaves the shade", sent.notificationCleared)
        assertEquals("only one RPC reaches the computer", 1, sent.calls.size)
        assertEquals("chat.decide", sent.calls.single().getString("method"))
        assertEquals("approve", sent.calls.single().getJSONArray("args").getString(1))
        assertEquals("one failure notice", 1, sent.notices.size)
        assertTrue("the notice says what happened", sent.notices.single().text.contains("computer offline"))
    }
}
