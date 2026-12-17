package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.tools.CheckoutStartTool
import com.past9.phoneaos.tools.CheckoutStatusTool
import com.past9.phoneaos.tools.CheckoutTools
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckoutToolsTest {
    private lateinit var settings: SettingsStore
    private lateinit var policy: PolicyStore
    private lateinit var store: CheckoutSessionStore

    private class Ctx(private val answer: String?) : ToolContext {
        val questions = mutableListOf<String>()
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { questions += question; return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>()); settings.resetAll()
        policy = PolicyStore(settings)
        store = CheckoutSessionStore(idGen = { "co-test" })
        CheckoutSessionStore.shared.clear()
    }

    private val quoteInput = JSONObject().put("merchant", "Loja X").put("total_cents", 12990).put("currency", "BRL")
        .put("items", "Café, Bolo")

    @Test fun startShowsExactQuoteOnApprovalCardAndNeverAutoSubmits() = runBlocking {
        assertEquals(listOf("checkout_start", "checkout_status"), CheckoutTools.names)
        val ctx = Ctx("Approve")
        val out = JSONObject(CheckoutStartTool(policy, store).run(quoteInput, ctx))
        assertTrue(ctx.questions.single().contains("Loja X"))
        assertTrue(ctx.questions.single().contains("129.90 BRL"))
        assertTrue(ctx.questions.single().contains("Café, Bolo"))
        assertTrue(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, out.getString("stage"))
        assertFalse(out.getBoolean("canAutoSubmitPayment"))
        assertFalse(out.getBoolean("cardDataStored"))
        assertFalse(out.getBoolean("secretsAccepted"))
        assertEquals(12990, out.getJSONObject("quote").getInt("totalCents"))
        assertEquals("Café", out.getJSONObject("quote").getJSONArray("items").getString(0))
        assertTrue(out.getString("instruction").contains("no card form"))

        val status = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test"), Ctx(null)))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, status.getString("stage"))
        assertFalse(status.getBoolean("canAutoSubmitPayment"))
        val done = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx("Approve")))
        assertTrue(done.getBoolean("completed"))
        assertEquals(CheckoutFlow.Stage.DONE.name, done.getString("stage"))
        assertEquals("user_confirmed_manual_purchase", done.getJSONObject("receipt").getString("source"))
    }

    @Test fun backgroundDeniedAndMissingApprovalNeverReachManualStage() = runBlocking {
        val bg = JSONObject(CheckoutStartTool(policy, store).run(quoteInput, Ctx(null)))
        assertFalse(bg.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL.name, bg.getString("stage"))
        val deniedStore = CheckoutSessionStore(idGen = { "co-deny" })
        val denied = JSONObject(CheckoutStartTool(policy, deniedStore).run(quoteInput, Ctx("Decline")))
        assertFalse(denied.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, denied.getString("stage"))
        assertEquals("denied", denied.getString("blocked"))
        val unknown = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "nope"), Ctx(null)))
        assertEquals("not_found", unknown.getString("error"))
    }

    @Test fun killSwitchPausesTheFlowImmediatelyAndRejectsResumeUntilUnpaused() = runBlocking {
        val tool = CheckoutStartTool(policy, store)
        val out = JSONObject(tool.run(quoteInput, Ctx("Approve")))
        assertTrue(out.getBoolean("ok"))
        policy.pause("global")
        val paused = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test"), Ctx(null)))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, paused.getString("stage"))
        assertTrue(paused.getBoolean("paused"))
        assertFalse(paused.getBoolean("ok"))
        val blockedStart = JSONObject(CheckoutStartTool(policy, CheckoutSessionStore(idGen = { "co-paused" })).run(quoteInput, Ctx("Approve")))
        assertFalse(blockedStart.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, blockedStart.getString("stage"))
        assertEquals("paused", blockedStart.getString("blocked"))
        policy.resume("global")
    }

    @Test fun secretAndCardArgumentsAreForbiddenAndNeverStored() = runBlocking {
        val canary = "4111111111111111"
        val bad = JSONObject().put("merchant", "Loja X").put("total_cents", 100).put("currency", "USD")
            .put("pan", canary).put("cvv", "123")
        val out = CheckoutStartTool(policy, store).run(bad, Ctx("Approve"))
        assertTrue(out.startsWith("forbidden"))
        assertFalse(out.contains(canary))
        assertEquals(0, store.size())
        val status = CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test").put("secret", "canary"), Ctx(null))
        assertTrue(status.startsWith("forbidden"))
        val parsed = JSONObject().put("merchant", "Loja X").put("total_cents", 100).put("items", JSONArray().put("One"))
        assertTrue(CheckoutStartTool(policy, store).run(parsed, Ctx("Approve")).contains("MANUAL_PURCHASE"))
    }

    @Test fun confirmedManualPurchaseEmitsReceiptToPersistenceHook() = runBlocking {
        val receipts = mutableListOf<JSONObject>()
        val tools = CheckoutTools.all(policy, store) { receipt -> receipts += JSONObject(receipt.toString()) }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(quoteInput, Ctx("Approve")))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, started.getString("stage"))
        assertTrue(receipts.isEmpty())
        val done = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx("Approve")))
        assertTrue(done.getBoolean("completed"))
        val saved = receipts.single()
        assertEquals("Loja X", saved.getString("merchant"))
        assertEquals("129.90 BRL", saved.getString("total"))
        assertEquals(12990, saved.getInt("totalCents"))
        assertEquals("BRL", saved.getString("currency"))
        assertEquals(quoteInput.getString("items").split(",").map { it.trim() }, (0 until saved.getJSONArray("items").length()).map { saved.getJSONArray("items").getString(it) })
        assertEquals("user_confirmed_manual_purchase", saved.getString("source"))
        assertFalse(saved.toString().contains("4111111111111111"))
    }
}
