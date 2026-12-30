package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.contracts.ContractFixtures
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.RoomAgentAddTool
import com.past9.phoneaos.tools.RoomAgentUpdateTool
import com.past9.phoneaos.tools.RoomControlTool
import com.past9.phoneaos.tools.RoomCreateTool
import com.past9.phoneaos.tools.RoomGetTool
import com.past9.phoneaos.tools.RoomListTool
import com.past9.phoneaos.tools.RoomMessageSendTool
import com.past9.phoneaos.tools.RoomTaskAssignTool
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.ui.screens.RoomsParse
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** A7.4 room tools: CRUD routes plus local approval and cap-4 enforcement before any mutation POST. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomToolsTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx(private val answer: String? = null) : ToolContext {
        val asked = mutableListOf<String>()
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? {
            asked += question
            return answer
        }
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun route(): ServerRoute {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        return ServerRoute(ServerLink(settings).also { it.setFlag("rooms", true) })
    }

    private fun roomWithAgents(count: Int): String {
        val agents = JSONArray()
        repeat(count) { i -> agents.put(JSONObject().put("id", "a$i").put("name", "Agent $i").put("role", "specialist")) }
        return JSONObject().put("room", JSONObject().put("id", "r1").put("title", "Launch"))
            .put("agents", agents).toString()
    }

    @Test fun roomCreateListGetMessageTaskAndControlUseExpectedRoutes() = runBlocking {
        val route = route()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"room":{"id":"r1","title":"Launch"}}"""))
        val created = RoomCreateTool(route).run(JSONObject().put("name", "Launch").put("objective", "Ship").put("budget_cents", 5000), Ctx())
        assertTrue(created.contains("r1"))
        val create = server.takeRequest()
        assertEquals("POST", create.method); assertEquals("/v1/rooms", create.path)
        val createBody = JSONObject(create.body.readUtf8())
        assertEquals("Launch", createBody.getString("title"))
        assertEquals("Ship", createBody.getString("objective"))
        assertEquals(5000, createBody.getInt("budgetCents"))

        server.enqueue(MockResponse().setBody("""{"rooms":[{"id":"r1","title":"Launch","status":"active","agentCount":1,"maxAgents":4}]}"""))
        assertTrue(RoomListTool(route).run(JSONObject(), Ctx()).contains("Launch"))
        assertEquals("/v1/rooms", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"room":{"id":"r1"},"agents":[],"tasks":[],"messages":[]}"""))
        assertTrue(RoomGetTool(route).run(JSONObject().put("id", "r1"), Ctx()).contains("agents"))
        val get = server.takeRequest()
        assertEquals("GET", get.method); assertEquals("/v1/rooms/r1", get.path)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"message":{"id":"msg1","text":"hello"},"sent":true}"""))
        RoomMessageSendTool(route).run(JSONObject().put("room_id", "r1").put("text", "hello"), Ctx())
        val msg = server.takeRequest()
        assertEquals("POST", msg.method); assertEquals("/v1/rooms/r1/messages", msg.path)
        assertEquals("hello", JSONObject(msg.body.readUtf8()).getString("text"))

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"task":{"id":"t1","title":"Draft spec","ownerAgentId":"a1"}}"""))
        RoomTaskAssignTool(route).run(JSONObject().put("room_id", "r1").put("title", "Draft spec").put("owner", "a1").put("instructions", "Two pages"), Ctx())
        val task = server.takeRequest()
        assertEquals("POST", task.method); assertEquals("/v1/rooms/r1/tasks", task.path)
        val taskBody = JSONObject(task.body.readUtf8())
        assertEquals("Draft spec", taskBody.getString("title"))
        assertEquals("a1", taskBody.getString("ownerAgentId"))
        assertEquals("Two pages", taskBody.getString("description"))

        listOf("pause", "resume", "cancel").forEach { action ->
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            RoomControlTool(route, action).run(JSONObject().put("room_id", "r1"), Ctx())
            val req = server.takeRequest()
            assertEquals("POST", req.method); assertEquals("/v1/rooms/r1/$action", req.path)
        }
    }

    @Test fun roomAgentAddRefusesFifthAgentBeforeAnyPostOrApproval() = runBlocking {
        val route = route()
        server.enqueue(MockResponse().setBody(roomWithAgents(4)))
        val c = Ctx("Approve")
        val out = RoomAgentAddTool(route, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("room_id", "r1").put("name", "Fifth").put("role", "specialist")
            .put("memory_scope", "global").put("model", "expensive-model"), c)
        assertTrue(out, out.startsWith("agent_cap_reached"))
        assertEquals("cap rejection needs no approval card", 0, c.asked.size)
        val first = server.takeRequest()
        assertEquals("GET", first.method); assertEquals("/v1/rooms/r1", first.path)
        assertNull("no mutation POST is sent when the room is full", server.takeRequest(100, TimeUnit.MILLISECONDS))
        assertEquals(1, server.requestCount)
    }

    @Test fun roomAgentAddRequiresApprovalForNonDefaultScopeOrModelBeforePost() = runBlocking {
        val route = route()
        val tool = RoomAgentAddTool(route, FakeBiometricGate(BiometricOutcome.APPROVED))
        val input = JSONObject().put("room_id", "r1").put("name", "Researcher").put("role", "specialist")
            .put("instructions", "Find facts").put("memory_scope", "global").put("model", "big-model")

        // No interactive answer: approval_required, no POST.
        server.enqueue(MockResponse().setBody(roomWithAgents(1)))
        val noAnswer = Ctx(null)
        val pending = tool.run(input, noAnswer)
        assertTrue(pending.startsWith("approval_required"))
        assertTrue(noAnswer.asked.single().startsWith("APPROVAL|"))
        assertTrue(noAnswer.asked.single().contains("global"))
        assertTrue(noAnswer.asked.single().contains("big-model"))
        assertEquals("GET", server.takeRequest().method)
        assertNull("no POST before approval", server.takeRequest(100, TimeUnit.MILLISECONDS))

        // Declined: policy_denied, no POST.
        server.enqueue(MockResponse().setBody(roomWithAgents(1)))
        val decline = Ctx("Decline")
        val denied = tool.run(input, decline)
        assertTrue(denied.startsWith("policy_denied"))
        assertEquals(1, decline.asked.size)
        assertEquals("GET", server.takeRequest().method)
        assertNull("no POST after decline", server.takeRequest(100, TimeUnit.MILLISECONDS))

        // Approved: POST happens with the expanded fields.
        server.enqueue(MockResponse().setBody(roomWithAgents(1)))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"agent":{"id":"a2","name":"Researcher","role":"specialist"}}"""))
        val approve = Ctx("Approve")
        val added = tool.run(input, approve)
        assertTrue(added.contains("a2"))
        assertEquals(1, approve.asked.size)
        assertEquals("GET", server.takeRequest().method)
        val post = server.takeRequest()
        assertEquals("POST", post.method); assertEquals("/v1/rooms/r1/agents", post.path)
        val body = JSONObject(post.body.readUtf8())
        assertEquals("Researcher", body.getString("name"))
        assertEquals("global", body.getString("memoryScope"))
        assertEquals("big-model", body.getString("model"))
    }

    @Test fun roomAgentAddDefaultScopeAndModelNeedsNoApprovalCard() = runBlocking {
        val route = route()
        val tool = RoomAgentAddTool(route, FakeBiometricGate(BiometricOutcome.APPROVED))
        server.enqueue(MockResponse().setBody(roomWithAgents(1)))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"agent":{"id":"a9"}}"""))
        val c = Ctx(null)
        val out = tool.run(JSONObject().put("room_id", "r1").put("name", "Helper").put("role", "specialist")
            .put("memory_scope", "room"), c)
        assertTrue(out.contains("a9"))
        assertEquals(0, c.asked.size)
        assertEquals("GET", server.takeRequest().method)
        val post = server.takeRequest()
        val body = JSONObject(post.body.readUtf8())
        assertEquals("room", body.getString("memoryScope"))
        assertFalse(body.has("model"))
    }

    @Test fun roomAgentUpdateApprovesOnlyRealExpansionAndNeverPatchesOnDecline() = runBlocking {
        val route = route()
        val tool = RoomAgentUpdateTool(route, FakeBiometricGate(BiometricOutcome.APPROVED))
        // Plain enabled-state updates never expand scope and need no approval.
        server.enqueue(MockResponse().setBody("""{"agent":{"id":"a1"}}"""))
        val plain = Ctx(null)
        assertTrue(tool.run(JSONObject().put("room_id", "r1").put("agent_id", "a1").put("enabled", false), plain).contains("a1"))
        assertEquals(0, plain.asked.size)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method); assertEquals("/v1/rooms/r1/agents/a1", patch.path)
        val patchBody = JSONObject(patch.body.readUtf8())
        assertEquals("disabled", patchBody.getString("status"))
        assertFalse("blank model is not sent", patchBody.has("model"))

        // Instructions are a scope expansion on the server and ask first.
        val declineInstructions = Ctx("Decline")
        assertTrue(tool.run(JSONObject().put("room_id", "r1").put("agent_id", "a1").put("instructions", "new"), declineInstructions).startsWith("policy_denied"))
        assertEquals(1, declineInstructions.asked.size)
        assertNull("no PATCH after decline", server.takeRequest(100, TimeUnit.MILLISECONDS))

        // Non-default memory scope/model asks first and does not PATCH when declined.
        val declined = Ctx("Decline")
        val input = JSONObject().put("room_id", "r1").put("agent_id", "a1").put("memory_scope", "workspace").put("model", "big")
        val denied = tool.run(input, declined)
        assertTrue(denied.startsWith("policy_denied"))
        assertTrue(declined.asked.single().startsWith("APPROVAL|"))
        assertNull("no PATCH after decline", server.takeRequest(100, TimeUnit.MILLISECONDS))

        // Approved expansion PATCHes the requested fields.
        server.enqueue(MockResponse().setBody("""{"agent":{"id":"a1","memoryScope":"workspace","model":"big"}}"""))
        val approved = Ctx("Approve")
        assertTrue(tool.run(input, approved).contains("workspace"))
        assertEquals(1, approved.asked.size)
        val expanded = server.takeRequest()
        assertEquals("PATCH", expanded.method); assertEquals("/v1/rooms/r1/agents/a1", expanded.path)
        val expandedBody = JSONObject(expanded.body.readUtf8())
        assertEquals("workspace", expandedBody.getString("memoryScope"))
        assertEquals("big", expandedBody.getString("model"))
    }

    @Test fun roomSummaryFixtureFeedsTheRoomsParser() {
        val fixture = ContractFixtures.load("room_summary")
        val room = RoomsParse.room(fixture)
        assertEquals("room-1", room.id)
        assertEquals("Launch", room.title)
        assertEquals(3, room.agentCount)
        assertEquals(4, room.maxAgents)
        assertEquals("active", room.status)
        val listed = RoomsParse.rooms(JSONObject().put("rooms", JSONArray().put(fixture)))
        assertEquals(1, listed.size)
    }
}
