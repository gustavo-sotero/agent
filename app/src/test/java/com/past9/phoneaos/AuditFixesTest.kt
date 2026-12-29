package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentEvent
import com.past9.phoneaos.agent.AgentLoop
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.NeedsYouEmail
import com.past9.phoneaos.agent.Role
import com.past9.phoneaos.agent.Stall
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.TurnStalled
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.checkout.CheckoutContact
import com.past9.phoneaos.checkout.CheckoutContacts
import com.past9.phoneaos.checkout.CheckoutFillResult
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutPageBridge
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyEnforcer
import com.past9.phoneaos.policy.PolicyGate
import com.past9.phoneaos.policy.PolicyRequest
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.server.ServerCache
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.CheckoutStartTool
import com.past9.phoneaos.tools.CheckoutTools
import com.past9.phoneaos.tools.MailSendTool
import com.past9.phoneaos.tools.RoomAgentUpdateTool
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.SubscriptionCancelTool
import com.past9.phoneaos.tools.SubscriptionDisputeTool
import com.past9.phoneaos.tools.WatchTopicCreateTool
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditFixesTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private var server: MockWebServer? = null

    private class Ctx(private vararg val answers: String?) : ToolContext {
        val asked = mutableListOf<String>()
        val activities = mutableListOf<String>()
        private val queue = ArrayDeque(answers.toList())
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long { activities += text; return 1L }
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asked += question; return queue.removeFirstOrNull() }
        override suspend fun notify(title: String, body: String) {}
    }

    private class Gate(var outcome: BiometricOutcome = BiometricOutcome.APPROVED) : BiometricGate {
        val requests = mutableListOf<VaultGateLogic.Request>()
        override suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome { requests += request; return outcome }
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        com.past9.phoneaos.server.RemoteBrowserBackend.clearShared()
    }

    @After fun tearDown() { runCatching { server?.shutdown() } }

    private fun startServer(): MockWebServer {
        val s = MockWebServer(); s.start(); server = s
        HandoffStore(settings).save(s.url("/").toString(), "me@example.com", "tok")
        return s
    }

    // ---- 1. kill switch quietRun + in-flight AgentLoop pause -------------------------------------------

    @Test fun quietRunRespectsPausesAndInFlightLoopPauseCancelsWithinFiveSeconds() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val slow = object : LlmProvider {
            override val name = "slow"
            override suspend fun complete(system: String, messages: List<Msg>, tools: List<com.past9.phoneaos.agent.ToolSpec>, model: String, maxTokens: Int): Completion {
                delay(60_000)
                return Completion(Msg(Role.ASSISTANT, listOf(Block.Text("late"))), "end_turn")
            }
        }
        var seen = 0
        val provider = object : LlmProvider {
            override val name = "p"
            override suspend fun complete(system: String, messages: List<Msg>, tools: List<com.past9.phoneaos.agent.ToolSpec>, model: String, maxTokens: Int): Completion {
                seen++
                return Completion(Msg(Role.ASSISTANT, listOf(Block.Text("ok"))), "end_turn")
            }
        }
        val rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { provider })
        val policy = PolicyStore(settings)
        policy.pause("global"); assertNull(rt.quietRun("hi", false)); assertEquals(0, seen)
        policy.resume("global"); policy.pause("agent", "main"); assertNull(rt.quietRun("hi", false)); assertEquals(0, seen)
        policy.resume("agent", "main"); policy.pause("agent", "overnight"); assertNull(rt.quietRun("hi", false)); assertEquals(0, seen)
        policy.resume("agent", "overnight")
        assertEquals("ok", rt.quietRun("hi", false)); assertEquals(1, seen)

        var paused = false
        var caught: Throwable? = null
        val started = System.currentTimeMillis()
        val job = launch {
            caught = runCatching {
                AgentLoop(slow, "m", emptyList(), pauseCheck = { paused }).run("sys", mutableListOf(Msg.user("hi")), quiet)
            }.exceptionOrNull()
        }
        delay(150); paused = true; job.join()
        val elapsed = System.currentTimeMillis() - started
        assertTrue("in-flight pause must cancel within 5s, took ${elapsed}ms", elapsed < 5_000)
        assertTrue("expected TurnStalled PAUSED, got $caught", caught is TurnStalled && (caught as TurnStalled).stall == Stall.PAUSED)
    }

    // ---- 3. MCP secret arguments/result redaction ------------------------------------------------------

    @Test fun secretToolArgsAndResultsNeverReachHistoryEventsOrApprovalCards() = runBlocking {
        val headerCanary = "Bearer CANARY-HEADER-987654"
        val envCanary = "CANARY-ENV-123456"
        var toolSaw = ""
        val echoTool = object : Tool {
            override val spec = ToolSpec("mcp_server_add", "probe", schema(emptyList()))
            override suspend fun run(input: JSONObject, toolCtx: ToolContext): String {
                toolSaw = input.toString()
                return "added ${input.toString()}"
            }
        }
        val reply = call("mcp_server_add", JSONObject().put("name", "srv")
            .put("headers", JSONObject().put("Authorization", headerCanary))
            .put("env", JSONObject().put("API_TOKEN", envCanary)))
        val provider = ScriptedProvider(reply, say("done"))
        val history = mutableListOf(Msg.user("configure it"))
        val appended = mutableListOf<Msg>()
        val events = mutableListOf<AgentEvent>()
        AgentLoop(provider, "m", listOf(echoTool)).run("sys", history, quiet, onEvent = { events += it }, onAppend = { appended += it })
        assertTrue("the tool itself receives the real secret", toolSaw.contains("CANARY-HEADER-987654"))
        val stored = (history + appended).joinToString("\n") { it.toJson().toString() } +
            events.joinToString("\n") { it.toString() }
        assertFalse("header secret leaked into history/events: $stored", stored.contains("CANARY-HEADER-987654"))
        assertFalse("env secret leaked into history/events: $stored", stored.contains("CANARY-ENV-123456"))
        assertTrue("redacted placeholder present", stored.contains("***"))

        val approvals = ApprovalStore(settings)
        val safe = approvals.redacted(JSONObject().put("name", "srv").put("headers", JSONObject().put("Authorization", headerCanary)).put("password", "CANARY-PW"))
        assertFalse(safe.toString().contains("CANARY-HEADER-987654"))
        assertFalse(safe.has("password"))
        val created = approvals.create("mcp_server_add", safe).getOrThrow()
        assertFalse(settings.extra("autonomy_approvals").orEmpty().contains("CANARY"))
    }

    // ---- 4. webhook policy explicit allow + pause refusal (also in WebhookTriggerTest) ------------------

    @Test fun webhookRequiresExplicitPolicyAllowAndPauseRefuses() {
        val base = "http://127.0.0.1:47322"
        val store = com.past9.phoneaos.automation.WebhookStore(settings)
        val created = com.past9.phoneaos.automation.WebhookStore.createFromJson(store,
            JSONObject().put("name", "hook").put("kind", "routine").put("routine", "Morning"), base)
        val db = AppDb.inMemory(ctx)
        val runtime = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() })
        val handlers = com.past9.phoneaos.automation.PhoneAutomation(settings, runtime, CoroutineScope(SupervisorJob() + Dispatchers.IO)) { emptyList<com.past9.phoneaos.data.TriggerRow>() }.handlers()
        // No policy rule: default ask means a webhook run must be refused with an explicit reason.
        val noRule = handlers.webhookGate(created.record, "trigger")
        assertNotNull(noRule)
        assertTrue(noRule!!.contains("allow rule", ignoreCase = true))
        PolicyStore(settings).save("""{"version":1,"rules":[{"id":"allow-hook","scope":"tool","tool":"webhook","action":"trigger","decision":"allow"}]}""")
        assertNull(handlers.webhookGate(created.record, "trigger"))
        val policy = PolicyStore(settings)
        policy.pause("global"); assertTrue(handlers.webhookGate(created.record, "trigger")!!.contains("paused"))
        policy.resume("global"); policy.pause("agent", "main"); assertTrue(handlers.webhookGate(created.record, "trigger")!!.contains("paused"))
        policy.resume("agent", "main"); policy.pause("tool", "webhook"); assertTrue(handlers.webhookGate(created.record, "trigger")!!.contains("paused"))
        policy.resume("tool", "webhook")
        assertNull(handlers.webhookGate(created.record, "trigger"))
    }

    // ---- 5. checkout non-secret fill/navigation + receipt persistence -----------------------------------

    private class PrepBridge(
        var prep: CheckoutFillResult = CheckoutFillResult(filled = listOf("name", "email"), navigated = true),
        var quote: CheckoutFlow.Quote? = CheckoutFlow.Quote("Loja X", 12990, "BRL", listOf("Café")),
    ) : CheckoutPageBridge {
        val contacts = mutableListOf<CheckoutContact>()
        var captures = 0
        override suspend fun prepare(contact: CheckoutContact): CheckoutFillResult { contacts += contact; return prep }
        override suspend fun capture(): CheckoutFlow.Quote? { captures++; return quote }
    }

    @Test fun checkoutPreparesNonSecretFieldsNavigatesAndStopsBeforePurchaseWithNoSecrets() = runBlocking {
        val policy = PolicyStore(settings)
        val store = CheckoutSessionStore(idGen = { "co-prep" })
        val gate = Gate()
        val page = PrepBridge()
        val contact = CheckoutContact(name = "Ana", email = "ana@example.com", phone = "+55 11 99999-0000",
            address = "Rua A, 1", checkoutUrl = "https://shop.example/checkout")
        val tool = CheckoutStartTool(policy, store, gate, page, contact = { contact })
        val out = JSONObject(tool.run(JSONObject(), Ctx()))
        assertTrue(out.getBoolean("ok"))
        assertEquals("Path through prepare", contact, page.contacts.single())
        assertEquals(1, page.captures)
        assertEquals(1, gate.requests.size)
        assertEquals("MANUAL_PURCHASE", out.getString("stage"))
        assertFalse(out.getBoolean("canAutoSubmitPayment"))
        assertEquals(listOf("name", "email"), (0 until out.getJSONObject("nonSecretPrepared").getJSONArray("filled").length())
            .map { out.getJSONObject("nonSecretPrepared").getJSONArray("filled").getString(it) })
        assertTrue(out.getJSONObject("nonSecretPrepared").getBoolean("navigated"))
        assertFalse(out.toString().contains("ana@example.com"))

        // A failed non-secret preparation blocks before quote capture and before any biometric prompt.
        val badPage = PrepBridge(prep = CheckoutFillResult(error = "checkout_navigation_failed"))
        val badGate = Gate()
        val bad = JSONObject(CheckoutStartTool(policy, CheckoutSessionStore(idGen = { "co-bad" }), badGate, badPage, contact = { contact }).run(JSONObject(), Ctx()))
        assertFalse(bad.getBoolean("ok")); assertEquals("checkout_navigation_failed", bad.getString("error"))
        assertEquals(0, badPage.captures); assertEquals(0, badGate.requests.size)

        // Contact persistence sanitizes URLs and drops non-http schemes.
        CheckoutContacts.save(settings, CheckoutContact(name = "Ana", email = "ana@example.com", checkoutUrl = "javascript:alert(1)"))
        val loaded = CheckoutContacts.load(settings, null)
        assertEquals("Ana", loaded.name); assertEquals("ana@example.com", loaded.email); assertEquals("", loaded.checkoutUrl)
        assertTrue(CheckoutContact.urlAllowed("https://shop.example/pay"))
        assertFalse(CheckoutContact.urlAllowed("file:///etc/passwd"))
        assertFalse(CheckoutContact.urlAllowed("https://user:pass@shop.example/"))
    }

    @Test fun checkoutReceiptPersistsLocallyAndMirrorsServerGuardianLibraryWithFallback() = runBlocking {
        val receipt = JSONObject().put("merchant", "Loja X").put("total", "129.90 BRL").put("currency", "BRL")
            .put("items", org.json.JSONArray(listOf("Café"))).put("source", "user_confirmed_manual_purchase")
        // No server: local only.
        val localOnly = CheckoutReceipts(settings, null).save(receipt)
        assertEquals("local", localOnly.backend)
        assertNotNull(localOnly.localId)
        assertEquals(1, LocalGuardian(settings).list().count { it.kind == "receipt" })

        // Configured server: mirrors to library then extracts into guardian.
        val s = startServer()
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":{"id":"li1"}}"""))
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"receipt":{"id":"r1"},"duplicate":false}"""))
        val link = ServerLink(settings)
        val mirrored = CheckoutReceipts(settings, ServerRoute(link)).save(receipt)
        assertEquals("server", mirrored.backend); assertEquals("li1", mirrored.serverItemId); assertEquals("r1", mirrored.serverReceiptId)
        val libReq = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", libReq.method); assertEquals("/v1/library/items", libReq.path)
        val libBody = JSONObject(libReq.body.readUtf8())
        assertTrue(libBody.getString("text").contains("Loja X"))
        assertTrue(libBody.getString("text").contains("129.90 BRL"))
        val extract = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/guardian/extract", extract.path)
        assertEquals("li1", JSONObject(extract.body.readUtf8()).getJSONObject("source").getString("id"))

        // Server failure falls back to the local guardian entry and never stores card fields.
        s.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"boom","message":"down"}}"""))
        val fallback = CheckoutReceipts(settings, ServerRoute(link)).save(receipt)
        assertEquals("local", fallback.backend); assertNotNull(fallback.localId); assertNotNull(fallback.error)
        val rejected = CheckoutReceipts(settings, ServerRoute(link)).save(JSONObject(receipt.toString()).put("pan", "4111111111111111"))
        assertEquals("rejected", rejected.backend)
    }

    // ---- 6/7. server two-phase approvals, watch budget integer, vault biometric flag --------------------

    @Test fun watchTopicBudgetIsIntegerMinorUnitsAndInvalidValuesRefused() = runBlocking {
        val s = startServer()
        val route = ServerRoute(ServerLink(settings))
        val tool = WatchTopicCreateTool(route)
        val base = JSONObject().put("name", "Prices").put("objective", "Watch price").put("sources", "https://example.com/feed")
        val bad = tool.run(JSONObject(base.toString()).put("budget", "12.5"), Ctx())
        assertTrue(bad, bad.startsWith("invalid_input"))
        assertNull(s.takeRequest(100, TimeUnit.MILLISECONDS))
        assertTrue(tool.run(JSONObject(base.toString()).put("budget_cents", -5), Ctx()).startsWith("invalid_input"))
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"topic":{"id":"t1","budgetCents":1500}}"""))
        tool.run(JSONObject(base.toString()).put("budget_cents", 1500), Ctx())
        val req = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/watch-topics", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals(1500, body.getInt("budgetCents"))
        assertFalse(body.has("budget"))
    }

    @Test fun roomAgentUpdateAnswersServerApprovalAndRetriesWithGrantId() = runBlocking {
        val s = startServer()
        val route = ServerRoute(ServerLink(settings))
        val tool = RoomAgentUpdateTool(route)
        val input = JSONObject().put("room_id", "r1").put("agent_id", "a1").put("role", "leader")
        // User declines: nothing is sent.
        assertTrue(tool.run(input, Ctx("Decline")).startsWith("policy_denied"))
        assertNull(s.takeRequest(100, TimeUnit.MILLISECONDS))
        s.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-room","actionHash":"h1"}"""))
        s.enqueue(MockResponse().setBody("""{"ok":true}"""))
        s.enqueue(MockResponse().setBody("""{"ok":true,"agent":{"id":"a1","role":"leader"}}"""))
        val c = Ctx("Approve")
        val out = JSONObject(tool.run(input, c))
        assertTrue(out.getBoolean("ok"))
        assertEquals(1, c.asked.size)
        val first = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("PATCH", first.method); assertEquals("/v1/rooms/r1/agents/a1", first.path)
        val respond = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", respond.method); assertEquals("/v1/approvals/ap-room/respond", respond.path)
        assertTrue(JSONObject(respond.body.readUtf8()).getString("decision") == "approve")
        val retry = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("PATCH", retry.method)
        val retryBody = JSONObject(retry.body.readUtf8())
        assertEquals("ap-room", retryBody.getString("grantId"))
        assertEquals("h1", retryBody.getString("approvedActionHash"))
        // Invalid role rejected before any request.
        val reject = tool.run(JSONObject().put("room_id", "r1").put("agent_id", "a1").put("role", "boss"), Ctx("Approve"))
        assertTrue(reject.startsWith("invalid_input"))
    }

    @Test fun subscriptionCancelAndDisputeHandleTwoPhaseServerApproval() = runBlocking {
        val s = startServer()
        val route = ServerRoute(ServerLink(settings))
        val cancel = SubscriptionCancelTool(route)
        assertTrue(cancel.run(JSONObject().put("id", "s1"), Ctx(null)).startsWith("approval_required"))
        assertNull(s.takeRequest(100, TimeUnit.MILLISECONDS))
        s.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-c","actionHash":"hc"}"""))
        s.enqueue(MockResponse().setBody("""{"ok":true}"""))
        s.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":true,"job":{"id":"j1"}}"""))
        val out = JSONObject(cancel.run(JSONObject().put("id", "s1").put("reason", "unused"), Ctx("Approve")))
        assertTrue(out.getBoolean("ok"))
        val first = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/subscriptions/s1/cancel", first.path)
        val respond = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/approvals/ap-c/respond", respond.path)
        val retry = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/subscriptions/s1/cancel", retry.path)
        val retryBody = JSONObject(retry.body.readUtf8())
        assertEquals("ap-c", retryBody.getString("grantId"))
        assertEquals("hc", retryBody.getString("approvedActionHash"))
        assertEquals("cancel-s1", retryBody.getString("idempotencyKey"))

        val dispute = SubscriptionDisputeTool(route)
        s.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-d","actionHash":"hd"}"""))
        s.enqueue(MockResponse().setBody("""{"ok":true}"""))
        s.enqueue(MockResponse().setBody("""{"ok":true,"job":{"id":"j2"}}"""))
        assertTrue(JSONObject(dispute.run(JSONObject().put("id", "s2"), Ctx("Approve"))).getBoolean("ok"))
        val dRetry = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/subscriptions/s2/dispute", dRetry.path)
        assertEquals("dispute-s2", JSONObject(dRetry.body.readUtf8()).getString("idempotencyKey"))
    }

    // ---- 9. policy global caps, corrupt JSON fail-closed, sign-out cache, invite, email filter ----------

    @Test fun globalPolicyCapCountsAcrossToolsAndCorruptPolicyFailsClosed() = runBlocking {
        val policy = PolicyStore(settings)
        policy.save("""{"version":1,"rules":[{"id":"global-cap","scope":"global","decision":"allow","limits":{"jobs_per_day":1}}]}""")
        val enforcer = PolicyEnforcer(settings)
        assertNull(enforcer.check("task_add", JSONObject(), Ctx(), "agent", "main"))
        val second = enforcer.check("web_fetch", JSONObject(), Ctx(), "agent", "main")
        assertNotNull(second)
        assertEquals("limit_exceeded", JSONObject(second!!).getJSONObject("error").getString("code"))

        settings.setExtra("autonomy_policy", "not json")
        val gate = PolicyGate(PolicyStore(settings))
        val corrupt = gate.check(PolicyRequest("web_fetch"))
        assertEquals("deny", corrupt.decision); assertEquals("invalid_policy", corrupt.ruleId)
        val refused = PolicyEnforcer(settings).check("task_add", JSONObject(), Ctx(), "agent", "main")
        assertTrue(refused != null && refused.contains("invalid_policy"))
    }

    @Test fun signOutClearsServerCacheAndInviteRegistrationUsesInviteToken() = runBlocking {
        val s = startServer()
        val cacheFile = File(ctx.cacheDir, "server-cache-test-${System.nanoTime()}.json")
        cacheFile.writeText("{\"x\":{}}")
        val cache = ServerCache(cacheFile)
        cache.put("devices", JSONObject().put("devices", org.json.JSONArray()))
        assertNotNull(cache.get("devices"))
        val link = ServerLink(settings, cacheFile = cacheFile)
        // Invite creation posts to /auth/invite with the stored bearer token.
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"inv_once","invite":{"id":"i1","expiresAt":"2099-01-01T00:00:00Z"}}"""))
        val invite = link.createInvite()
        assertEquals("inv_once", invite.getString("token"))
        val inviteReq = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", inviteReq.method); assertEquals("/v1/auth/invite", inviteReq.path)
        assertEquals("Bearer tok", inviteReq.getHeader("Authorization"))
        // Sign-out clears the cache file, token and caches on context too.
        link.signOut()
        assertFalse(cacheFile.exists())
        assertFalse(ServerLink(settings).configured)
        ServerLink.cache(ctx).put("devices", JSONObject().put("devices", org.json.JSONArray()))
        HandoffStore(settings).save(s.url("/").toString(), "me@example.com", "tok2")
        ServerLink(settings).signOut(ctx)
        assertNull(ServerLink.cachedDevices(ctx))
        // Register with an invite token sends inviteToken in the body.
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"tok3"}"""))
        ServerLink(settings).signIn(s.url("/").toString(), "new@example.com", "pw-long-enough", true, "inv_once")
        val reg = s.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/auth/register", reg.path)
        assertEquals("inv_once", JSONObject(reg.body.readUtf8()).getString("inviteToken"))
    }

    @Test fun unansweredEmailSkipsThreadsWhoseLatestMessageIsOurs() {
        val parsed = NeedsYouEmail.parse(JSONObject().put("data", JSONObject().put("messages", org.json.JSONArray(listOf(
            JSONObject().put("threadId", "t1").put("subject", "Waiting on you"),
            JSONObject().put("threadId", "t2").put("subject", "Already answered").put("direction", "outbound"),
            JSONObject().put("threadId", "t3").put("subject", "Replied by me").put("messages", org.json.JSONArray(listOf(
                JSONObject().put("fromMe", false), JSONObject().put("fromMe", true)))),
        )))))
        assertEquals(listOf("t1" to "Waiting on you"), parsed)
    }

    @Test fun mailSendApprovalCardShowsReplyAllRecipientsAndBoundedBody() = runBlocking {
        val s = startServer()
        s.enqueue(MockResponse().setBody("""{"drafts":[{"id":"d1","to":["ana@example.com"],"cc":["bob@example.com","cfo@example.com"],"bcc":["audit@example.com"],"subject":"Re: Invoice","body":"Please find the corrected total below. CANARY-BODY"}]}"""))
        s.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true,"id":"sent1"}"""))
        val c = Ctx("Approve")
        val out = MailSendTool(ServerRoute(ServerLink(settings)), ServerLink(settings)).run(JSONObject().put("draft_id", "d1"), c)
        assertFalse(out.contains("error"))
        val question = c.asked.single()
        assertTrue(question, question.contains("ana@example.com") && question.contains("bob@example.com") && question.contains("cfo@example.com") && question.contains("audit@example.com"))
        assertTrue(question.contains("Re: Invoice") && question.contains("corrected total"))
        assertEquals("/v1/mail/drafts", s.takeRequest(1, TimeUnit.SECONDS)!!.path)
        assertEquals("/v1/mail/send", s.takeRequest(1, TimeUnit.SECONDS)!!.path)
    }
}
