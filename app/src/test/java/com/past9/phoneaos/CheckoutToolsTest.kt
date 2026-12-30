package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.checkout.CheckoutContact
import com.past9.phoneaos.checkout.CheckoutContacts
import com.past9.phoneaos.checkout.CheckoutFillResult
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutPageBridge
import com.past9.phoneaos.checkout.FakeCheckoutCapture
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.tools.CheckoutStartTool
import com.past9.phoneaos.tools.CheckoutStatusTool
import com.past9.phoneaos.tools.CheckoutTools
import com.past9.phoneaos.ui.screens.Row_
import com.past9.phoneaos.ui.screens.group
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.BiometricConfirmRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    private class Ctx(private val answer: String? = null) : ToolContext {
        override val agentLabel = "main"
        val activities = mutableListOf<Pair<String, JSONObject>>()
        val updates = mutableListOf<Pair<Long, JSONObject>>()
        val questions = mutableListOf<Pair<String, List<String>>>()
        private var nextActivityId = 100L
        override suspend fun activity(text: String, meta: JSONObject): Long {
            activities += text to JSONObject(meta.toString())
            return nextActivityId++
        }
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {
            updates += id to JSONObject(meta.toString())
        }
        override suspend fun ask(question: String, options: List<String>): String? {
            questions += question to options
            return answer
        }
        override suspend fun notify(title: String, body: String) {}
    }

    private class Gate(var outcome: BiometricOutcome = BiometricOutcome.APPROVED) : BiometricGate {
        val requests = mutableListOf<BiometricConfirmRequest>()
        override suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome {
            requests += request
            return outcome
        }
    }

    private fun validRaw(capturedAt: Long = 1_700_000_000_000L): JSONObject {
        val ld = JSONArray().put(JSONObject().put("@type", "Order")
            .put("seller", JSONObject().put("name", "Loja X"))
            .put("totalPaymentDue", JSONObject().put("price", "129.90").put("priceCurrency", "BRL"))
            .put("itemListElement", JSONArray()
                .put(JSONObject().put("item", JSONObject().put("name", "Café")))
                .put(JSONObject().put("item", JSONObject().put("name", "Bolo")))))
        return JSONObject().put("origin", "https://loja.example").put("url", "https://loja.example/checkout")
            .put("capturedAt", capturedAt).put("title", "Checkout").put("merchant", "Loja X").put("jsonLd", ld.toString())
    }

    private class Page(var quote: CheckoutFlow.Quote? = CheckoutFlow.Quote("Loja X", 12990, "BRL", listOf("Café", "Bolo")),
                       var contact: CheckoutContact = CheckoutContact(),
                       var navOk: Boolean = true) : CheckoutPageBridge {
        var captures = 0
        val filledContacts = mutableListOf<Map<String, String>>()
        val navigated = mutableListOf<String>()
        override suspend fun capture(): CheckoutFlow.Quote? { captures++; return quote }
        override fun contact(): CheckoutContact = contact
        override suspend fun navigate(url: String): Boolean { navigated += url; return navOk }
        override suspend fun fillNonSecret(contact: CheckoutContact): CheckoutFillResult {
            val safe = contact.safeValues()
            filledContacts += safe
            if (safe.isEmpty()) return CheckoutFillResult(attempted = false, missing = contact.missingFields(), unsafeProfileFields = contact.unsafeFields())
            return CheckoutFillResult(
                attempted = true, filled = safe.keys.toList(), missing = contact.missingFields(),
                unsafeProfileFields = contact.unsafeFields(),
            )
        }
    }

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>()); settings.resetAll()
        policy = PolicyStore(settings)
        store = CheckoutSessionStore(idGen = { "co-test" })
        CheckoutSessionStore.shared.clear()
    }

    @Test fun startCapturesQuoteFromPageAndShowsItOnBiometricApprovalCard() = runBlocking {
        assertEquals(listOf("checkout_start", "checkout_status"), CheckoutTools.names)
        val gate = Gate()
        val page = Page()
        val capture = FakeCheckoutCapture(validRaw())
        val out = JSONObject(CheckoutStartTool(policy, store, capture, gate, page).run(JSONObject(), Ctx()))
        assertEquals(1, capture.captures)
        val req = gate.requests.single()
        assertTrue(req.title.contains("Loja X"))
        assertTrue(req.details.joinToString("\n").contains("Loja X"))
        assertTrue(req.details.joinToString("\n").contains("129.90 BRL"))
        assertTrue(req.details.joinToString("\n").contains("Café, Bolo"))
        assertTrue(req.details.joinToString("\n").contains("https://loja.example"))
        assertTrue(req.details.joinToString("\n").contains("2023-11-14T22:13:20Z"))
        assertEquals("https://loja.example", out.getString("origin"))
        assertEquals("https://loja.example/checkout", out.getString("pageUrl"))
        assertTrue(out.getString("domHash").length == 64)
        assertTrue(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.FILLED.name, out.getString("stage"))
        assertFalse(out.getBoolean("canAutoSubmitPayment"))
        assertFalse(out.getBoolean("cardDataStored"))
        assertFalse(out.getBoolean("secretsAccepted"))
        assertEquals(12990, out.getJSONObject("quote").getInt("totalCents"))
        assertEquals("Café", out.getJSONObject("quote").getJSONArray("items").getString(0))
        assertTrue(out.getString("instruction").contains("no card form"))

        val status = JSONObject(CheckoutStatusTool(policy, store, gate = gate, pageBridge = page).run(JSONObject().put("id", "co-test"), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, status.getString("stage"))
        assertFalse(status.getBoolean("canAutoSubmitPayment"))
        val navigated = JSONObject(CheckoutStatusTool(policy, store, gate = gate, pageBridge = page)
            .run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "https://loja.example/checkout"), Ctx()))
        assertTrue(navigated.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE.name, navigated.getString("stage"))
        assertEquals(listOf("https://loja.example/checkout"), page.navigated)
        val done = JSONObject(CheckoutStatusTool(policy, store, gate = gate, pageBridge = page)
            .run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        assertEquals(CheckoutFlow.Stage.RECEIPT.name, done.getString("stage"))
        assertEquals("user_confirmed_manual_purchase", done.getJSONObject("receipt").getString("source"))
        assertEquals(2, gate.requests.size)
    }

    @Test fun modelSuppliedQuoteIsRefusedAndMissingPageQuoteFailsClosed() = runBlocking {
        val gate = Gate()
        val page = Page()
        val capture = FakeCheckoutCapture(validRaw())
        val start = CheckoutStartTool(policy, store, capture, gate, page)
        val modelQuote = JSONObject().put("merchant", "Loja Falsa").put("total_cents", 100).put("currency", "USD")
            .put("where", "remote").put("items", JSONArray().put("Injected"))
        val refused = JSONObject(start.run(modelQuote, Ctx()))
        assertEquals("quote_must_be_captured", refused.getString("error"))
        assertFalse(refused.getBoolean("ok"))
        assertFalse(refused.toString().contains("Loja Falsa"))
        assertEquals("model args are refused before page capture", 0, capture.captures)
        assertEquals("and before any biometric prompt", 0, gate.requests.size)
        assertEquals(0, store.size())

        capture.setPage(null)
        val missing = JSONObject(start.run(JSONObject(), Ctx()))
        assertFalse(missing.getBoolean("ok"))
        assertEquals("quote_not_found", missing.getString("error"))
        assertFalse(missing.getBoolean("canAutoSubmitPayment"))
        assertEquals(1, capture.captures)
        assertEquals("no approval without a page quote", 0, gate.requests.size)
        assertEquals(0, store.size())
    }

    @Test fun backgroundDeniedAndMissingApprovalNeverReachManualStage() = runBlocking {
        val bgGate = Gate(BiometricOutcome.UNAVAILABLE)
        val bg = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), bgGate, Page()).run(JSONObject(), Ctx()))
        assertFalse(bg.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, bg.getString("stage"))
        assertEquals(1, bgGate.requests.size)
        val deniedStore = CheckoutSessionStore(idGen = { "co-deny" })
        val deniedGate = Gate(BiometricOutcome.DENIED)
        val denied = JSONObject(CheckoutStartTool(policy, deniedStore, FakeCheckoutCapture(validRaw()), deniedGate, Page()).run(JSONObject(), Ctx()))
        assertFalse(denied.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, denied.getString("stage"))
        assertEquals("denied", denied.getString("blocked"))
        assertEquals(1, deniedGate.requests.size)
        val unknown = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "nope"), Ctx()))
        assertEquals("not_found", unknown.getString("error"))
    }

    @Test fun cancelledAndLockedOutNeverLeaveBlockedOrReachFill() = runBlocking {
        for (outcome in listOf(BiometricOutcome.CANCELLED, BiometricOutcome.LOCKED_OUT)) {
            val store2 = CheckoutSessionStore(idGen = { "co-$outcome" })
            val gate = Gate(outcome)
            val page = Page()
            val out = JSONObject(CheckoutStartTool(policy, store2, FakeCheckoutCapture(validRaw()), gate, page).run(JSONObject(), Ctx()))
            assertFalse(out.getBoolean("ok"))
            assertEquals(CheckoutFlow.Stage.BLOCKED.name, out.getString("stage"))
            assertEquals(1, gate.requests.size)
            assertEquals(1, store2.size())
            assertTrue("no non-secret fill after $outcome", page.filledContacts.isEmpty())
            assertFalse(out.getBoolean("canAutoSubmitPayment"))
        }
    }

    @Test fun killSwitchPausesTheFlowImmediatelyAndRejectsResumeUntilUnpaused() = runBlocking {
        val gate = Gate()
        val page = Page()
        val capture = FakeCheckoutCapture(validRaw())
        val tool = CheckoutStartTool(policy, store, capture, gate, page)
        val out = JSONObject(tool.run(JSONObject(), Ctx()))
        assertTrue(out.getBoolean("ok"))
        policy.pause("global")
        val paused = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test"), Ctx()))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, paused.getString("stage"))
        assertTrue(paused.getBoolean("paused"))
        assertFalse(paused.getBoolean("ok"))
        val blockedStartGate = Gate()
        val blockedPage = Page()
        val blockedCapture = FakeCheckoutCapture(validRaw())
        val blockedStart = JSONObject(CheckoutStartTool(policy, CheckoutSessionStore(idGen = { "co-paused" }), blockedCapture, blockedStartGate, blockedPage).run(JSONObject(), Ctx()))
        assertFalse(blockedStart.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, blockedStart.getString("stage"))
        assertEquals("paused", blockedStart.getString("blocked"))
        assertEquals("kill switch blocks before page capture", 0, blockedCapture.captures)
        assertTrue("kill switch blocks before non-secret fill", blockedPage.filledContacts.isEmpty())
        assertEquals("kill switch blocks before any biometric prompt", 0, blockedStartGate.requests.size)
        policy.resume("global")
    }

    @Test fun killSwitchPausedDuringPageCaptureBlocksBeforeSessionAndBiometric() = runBlocking {
        val gate = Gate()
        val page = Page()
        val capture = FakeCheckoutCapture(validRaw())
        capture.onCapture = { policy.pause("global"); validRaw() }
        val store2 = CheckoutSessionStore(idGen = { "co-race" })
        try {
            val out = JSONObject(CheckoutStartTool(policy, store2, capture, gate, page).run(JSONObject(), Ctx()))
            assertFalse(out.getBoolean("ok"))
            assertEquals(CheckoutFlow.Stage.BLOCKED.name, out.getString("stage"))
            assertEquals("paused", out.getString("blocked"))
            assertEquals(1, capture.captures)
            assertEquals("no session or approval card after a mid-capture pause", 0, store2.size())
            assertEquals("no biometric prompt after a mid-capture pause", 0, gate.requests.size)
            assertTrue("no non-secret fill after a mid-capture pause", page.filledContacts.isEmpty())
        } finally {
            policy.resume("global")
        }
    }

    @Test fun secretAndCardArgumentsAreForbiddenAndNeverStored() = runBlocking {
        val canary = "4111111111111111"
        val bad = JSONObject().put("merchant", "Loja X").put("total_cents", 100).put("currency", "USD")
            .put("pan", canary).put("cvv", "123")
        val gate = Gate()
        val page = Page()
        val capture = FakeCheckoutCapture(validRaw())
        val out = CheckoutStartTool(policy, store, capture, gate, page).run(bad, Ctx())
        val outJson = JSONObject(out)
        assertEquals("quote_must_be_captured", outJson.getString("error"))
        assertFalse(out.contains(canary))
        assertEquals(0, store.size())
        assertEquals("refused before page capture", 0, capture.captures)
        assertEquals("refused before biometric prompt", 0, gate.requests.size)
        val status = CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test").put("secret", "canary"), Ctx())
        assertTrue(status.startsWith("forbidden"))
        assertTrue(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), gate, page).run(JSONObject(), Ctx()).contains("FILLED"))
    }

    @Test fun confirmedManualPurchaseEmitsReceiptToPersistenceHook() = runBlocking {
        val receipts = mutableListOf<JSONObject>()
        val gate = Gate()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = Page(), captureSource = FakeCheckoutCapture(validRaw())) { receipt -> receipts += JSONObject(receipt.toString()) }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))
        assertTrue(receipts.isEmpty())
        val nav = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "/checkout"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        val done = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        val saved = receipts.single()
        assertEquals("Loja X", saved.getString("merchant"))
        assertEquals("129.90 BRL", saved.getString("total"))
        assertEquals(12990, saved.getInt("totalCents"))
        assertEquals("BRL", saved.getString("currency"))
        assertEquals(listOf("Café", "Bolo"), (0 until saved.getJSONArray("items").length()).map { saved.getJSONArray("items").getString(it) })
        assertEquals("user_confirmed_manual_purchase", saved.getString("source"))
        assertEquals("https://loja.example", saved.getString("origin"))
        assertEquals("https://loja.example/checkout", saved.getString("pageUrl"))
        assertEquals(1_700_000_000_000L, saved.getLong("capturedAt"))
        assertEquals(64, saved.getString("domHash").length)
        assertFalse(saved.toString().contains("4111111111111111"))
        assertEquals(2, gate.requests.size)
    }

    @Test fun startFillsOnlyAllowlistedNonSecretContactFieldsAndShowsQuoteCardOutsideModel() = runBlocking {
        val canary = "4111111111111111"
        val page = Page(contact = CheckoutContact(
            name = "Ana Silva", email = canary, phone = "+55 11 99999-0000", addressLine1 = "Rua A, 10",
        ))
        val ctx = Ctx()
        val out = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), Gate(), page).run(JSONObject(), ctx))
        assertTrue(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.FILLED.name, out.getString("stage"))
        assertFalse(out.getBoolean("canAutoSubmitPayment"))
        assertFalse(out.getBoolean("cardDataStored"))
        val fill = out.getJSONObject("nonSecretFill")
        assertEquals("non_secret_fields_partial", out.getString("nonSecretFillStatus"))
        assertEquals("non_secret_fields_partial", fill.getString("status"))
        assertEquals(setOf("name", "phone", "address_line1"), jsonStrings(fill.getJSONArray("filled")).toSet())
        assertEquals(listOf("email"), jsonStrings(fill.getJSONArray("unsafeProfileFields")))
        assertTrue(out.getString("nonSecretFillNote").contains("non_secret_fields_partial"))
        assertEquals(1, page.filledContacts.size)
        assertFalse(page.filledContacts.single().containsKey("email"))
        assertFalse(page.filledContacts.single().values.any { it.contains(canary) })
        // Field names only: contact values and card canaries never appear in the tool result.
        assertFalse(out.toString().contains(canary))
        assertFalse(out.toString().contains("Ana Silva"))
        assertFalse(out.toString().contains("99999"))
        assertFalse(out.toString().contains("Rua A"))

        val cardActivity = ctx.activities.single { it.second.has("checkout_card") }
        val card = cardActivity.second.getJSONObject("checkout_card")
        assertEquals("Loja X", card.getString("merchant"))
        assertEquals(12990, card.getInt("totalCents"))
        assertEquals("BRL", card.getString("currency"))
        assertEquals(listOf("Café", "Bolo"), jsonStrings(card.getJSONArray("items")))
        assertEquals(CheckoutFlow.Stage.CAPTURED.name, card.getString("stage"))
        assertFalse(card.getBoolean("biometricConfirmed"))
        assertFalse(cardActivity.second.toString().contains(canary))
        assertFalse(cardActivity.second.toString().contains("Ana Silva"))
        val updated = ctx.updates.last().second.getJSONObject("checkout_card")
        assertEquals(CheckoutFlow.Stage.FILLED.name, updated.getString("stage"))
        assertTrue(updated.getBoolean("biometricConfirmed"))
        val rows = group(listOf(com.past9.phoneaos.data.ChatItem(id = 1, kind = "activity", text = cardActivity.first, meta = cardActivity.second.toString())))
        assertTrue(rows.single() is Row_.Single)
    }

    @Test fun localContactReadsPlainProfileSettingsOnlyNeverSecretStore() {
        settings.setUserName("Ana")
        settings.setExtra("checkout_contact_email", "ana@example.test")
        settings.setExtra("checkout_address_line1", "Rua A, 10")
        settings.setExtra("checkout_city", "São Paulo")
        settings.setSecret("checkout_contact_phone", "+55 11 99999-0000")
        val contact = CheckoutContact.fromSettings(settings)
        assertEquals("Ana", contact.name)
        assertEquals("ana@example.test", contact.email)
        assertEquals("Rua A, 10", contact.addressLine1)
        assertEquals("São Paulo", contact.city)
        assertEquals("secret store is never read for contact", "", contact.phone)
        assertTrue(contact.missingFields().contains(CheckoutContact.PHONE))
    }

    @Test fun missingLocalContactIsReportedHonestlyWithoutBlockingManualCheckout() = runBlocking {
        val page = Page(contact = CheckoutContact())
        val out = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), Gate(), page).run(JSONObject(), Ctx()))
        assertTrue(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.FILLED.name, out.getString("stage"))
        assertEquals("non_secret_fields_missing", out.getString("nonSecretFillStatus"))
        val fill = out.getJSONObject("nonSecretFill")
        assertFalse(fill.getBoolean("attempted"))
        assertEquals(CheckoutContact.FIELDS, jsonStrings(fill.getJSONArray("missing")))
        assertTrue(out.getString("nonSecretFillNote").contains("non_secret_fields_missing"))
        assertFalse(out.toString().contains("Ana"))
    }

    @Test fun pausedFlowBlocksManualPurchaseConfirmationAndReceipt() = runBlocking {
        val gate = Gate()
        val receipts = mutableListOf<JSONObject>()
        val page = Page()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = page, captureSource = FakeCheckoutCapture(validRaw())) { receipt -> receipts += JSONObject(receipt.toString()) }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))
        val nav = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "/pay"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        policy.pause("global")
        val ctx = Ctx()
        val paused = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), ctx))
        assertFalse(paused.getBoolean("ok"))
        assertFalse(paused.optBoolean("completed", false))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, paused.getString("stage"))
        assertTrue(receipts.isEmpty())
        assertEquals("no fresh biometric prompt while paused", 1, gate.requests.size)
        val blockedCard = ctx.updates.last().second.getJSONObject("checkout_card")
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, blockedCard.getString("stage"))
        assertEquals("paused", blockedCard.getString("blocked"))
        policy.resume("global")
    }

    @Test fun confirmedManualPurchasePersistsThroughGuardianWithSourceAndNoCanary() = runBlocking {
        val canary = "4111111111111111"
        val receipts = mutableListOf<CheckoutReceipts.Saved>()
        val tools = CheckoutTools.all(policy, store, gate = Gate(), pageBridge = Page(contact = CheckoutContact(name = "Ana", email = canary)), captureSource = FakeCheckoutCapture(validRaw())) { receipt ->
            receipts += CheckoutReceipts(settings).save(receipt)
        }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))
        val nav = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "/pay"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        val done = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        val saved = receipts.single()
        assertTrue(saved.ok)
        assertEquals(CheckoutReceipts.SOURCE, saved.receipt?.getString("source"))
        val entry = LocalGuardian(settings).list().single()
        assertEquals("receipt", entry.kind)
        assertEquals("Loja X", entry.name)
        assertEquals(12990L, entry.amountCents)
        assertTrue(entry.note.contains("source=user_confirmed_manual_purchase"))
        assertFalse(entry.note.contains(canary))
        assertFalse(settings.secret("guardian_local_entries").orEmpty().contains(canary))
        assertFalse(done.toString().contains(canary))
    }

    @Test fun manualConfirmationNeedsFreshBiometricApprovalAndDoesNotEmitReceiptOnDenial() = runBlocking {
        val receipts = mutableListOf<JSONObject>()
        val gate = Gate(BiometricOutcome.APPROVED)
        val page = Page()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = page, captureSource = FakeCheckoutCapture(validRaw())) { receipt -> receipts += JSONObject(receipt.toString()) }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))
        val nav = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "/pay"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        gate.outcome = BiometricOutcome.DENIED
        val declined = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertFalse(declined.getBoolean("ok"))
        assertFalse(declined.getBoolean("completed"))
        assertEquals("checkout_declined", declined.getString("error"))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE.name, declined.getString("stage"))
        assertTrue(receipts.isEmpty())
        assertEquals(2, gate.requests.size)
        assertFalse(gate.requests[1].details.joinToString("\n").contains("4111111111111111"))
        // Stored approval alone never completes without a fresh APPROVED gate result.
        val done = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertEquals(0, receipts.size)
        assertFalse(done.getBoolean("completed"))
        val extra = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase").put("receipt", JSONObject().put("total", 1)), Ctx()))
        assertEquals("invalid_input", extra.getString("error"))
        assertEquals(0, receipts.size)
    }

    @Test fun captureExceptionsMapToErrorWithoutApprovalOrContactFill() = runBlocking {
        val gate = Gate()
        val page = Page(contact = CheckoutContact(name = "Ana Silva", email = "ana@example.test", phone = "+55 11 99999-0000"))
        val capture = FakeCheckoutCapture()
        capture.onCapture = { throw RuntimeException("boom") }
        val out = JSONObject(CheckoutStartTool(policy, store, capture, gate, page).run(JSONObject(), Ctx()))
        assertFalse(out.getBoolean("ok"))
        assertTrue(out.getString("error") in setOf("quote_not_found", "quote_unsupported"))
        assertEquals(0, gate.requests.size)
        assertTrue("contact must not be filled when capture throws", page.filledContacts.isEmpty())
        assertEquals(0, store.size())

        val serverCapture = FakeCheckoutCapture()
        serverCapture.onCapture = { throw com.past9.phoneaos.server.ServerException("browser_session_required", "Open a page first.") }
        val store2 = CheckoutSessionStore(idGen = { "co-err" })
        val out2 = JSONObject(CheckoutStartTool(policy, store2, serverCapture, gate, page).run(JSONObject(), Ctx()))
        assertEquals("quote_not_found", out2.getString("error"))
        assertEquals(0, gate.requests.size)
        assertTrue(page.filledContacts.isEmpty())
        assertEquals(0, store2.size())

        val unsupportedCapture = FakeCheckoutCapture()
        unsupportedCapture.onCapture = { throw com.past9.phoneaos.server.ServerException("server_error", "Server unavailable.") }
        val out3 = JSONObject(CheckoutStartTool(policy, CheckoutSessionStore(idGen = { "co-err2" }), unsupportedCapture, gate, page).run(JSONObject(), Ctx()))
        assertEquals("quote_unsupported", out3.getString("error"))
        assertEquals(0, gate.requests.size)
        assertTrue(page.filledContacts.isEmpty())
    }

    @Test fun deniedBiometricDoesNotFillContactFields() = runBlocking {
        val gate = Gate(BiometricOutcome.DENIED)
        val page = Page(contact = CheckoutContact(name = "Ana Silva", email = "ana@example.test", phone = "+55 11 99999-0000"))
        val out = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), gate, page).run(JSONObject(), Ctx()))
        assertFalse(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, out.getString("stage"))
        assertEquals(1, gate.requests.size)
        assertTrue("contact fill must happen only after biometric approval", page.filledContacts.isEmpty())
    }

    @Test fun expiredManualPurchaseConfirmationReturnsExpiredWithoutFreshBiometricOrReceipt() = runBlocking {
        var now = 1_700_000_000_000L
        val gate = Gate()
        val receipts = mutableListOf<JSONObject>()
        val page = Page()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = page,
            captureSource = FakeCheckoutCapture(validRaw(capturedAt = now)), clock = { now }) { receipt ->
            receipts += JSONObject(receipt.toString())
        }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))
        val nav = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "/pay"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        assertEquals(1, gate.requests.size)

        now += 16 * 60_000L
        val ctx = Ctx()
        val out = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), ctx))
        assertFalse(out.getBoolean("ok"))
        assertFalse(out.getBoolean("completed"))
        assertEquals("expired", out.getString("error"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, out.getString("stage"))
        assertEquals("expired", out.getString("blocked"))
        assertEquals("no fresh biometric prompt when expired", 1, gate.requests.size)
        assertTrue(receipts.isEmpty())
        val card = ctx.updates.last().second.getJSONObject("checkout_card")
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, card.getString("stage"))
        assertEquals("expired", card.getString("blocked"))
    }

    @Test fun spoofedOriginCaptureIsRejectedBeforeAnyApprovalOrFill() = runBlocking {
        val gate = Gate()
        val page = Page(contact = CheckoutContact(name = "Ana Silva", email = "ana@example.test"))
        val spoofed = validRaw().put("origin", "https://evil.example")
        val out = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(spoofed), gate, page).run(JSONObject(), Ctx()))
        assertFalse(out.getBoolean("ok"))
        assertEquals("quote_mismatch", out.getString("error"))
        assertEquals(0, gate.requests.size)
        assertTrue(page.filledContacts.isEmpty())
        assertEquals(0, store.size())
    }

    @Test fun checkoutStartUsesSavedEncryptedContactWithoutModelArguments() = runBlocking {
        val saved = CheckoutContact(
            name = "Ana Silva", email = "ana@example.test", phone = "+55 11 99999-0000",
            addressLine1 = "Rua A, 10", addressLine2 = "Apto 2", city = "São Paulo",
            state = "SP", postalCode = "01000-000", country = "BR",
        )
        CheckoutContacts.save(settings, saved)
        val page = Page(contact = CheckoutContact.fromSettings(settings))
        val ctx = Ctx()
        val out = JSONObject(CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), Gate(), page, contacts = { CheckoutContacts.load(settings) }).run(JSONObject(), ctx))
        assertTrue(out.getBoolean("ok"))
        assertEquals("non_secret_fields_filled", out.getString("nonSecretFillStatus"))
        assertEquals(saved.safeValues().keys, page.filledContacts.single().keys)
        assertEquals("Ana Silva", page.filledContacts.single()[CheckoutContact.NAME])
        assertEquals("Rua A, 10", page.filledContacts.single()[CheckoutContact.ADDRESS_LINE1])
        // Contact never reaches model tool input/result, approval details or the persisted session.
        assertFalse(out.toString().contains("Ana Silva"))
        assertFalse(out.toString().contains("ana@example.test"))
        assertFalse(out.toString().contains("Rua A"))
        assertTrue(ctx.activities.none { it.second.toString().contains("Ana Silva") })
        assertTrue(ctx.updates.none { it.second.toString().contains("ana@example.test") })
    }

    @Test fun navigationStepAllowsSameOriginAndRefusesCrossOriginBeforePageNavigation() = runBlocking {
        val page = Page()
        val start = CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), Gate(), page)
        val status = CheckoutStatusTool(policy, store, gate = Gate(), pageBridge = page)
        assertTrue(JSONObject(start.run(JSONObject(), Ctx())).getBoolean("ok"))
        val cross = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "https://evil.example/pay"), Ctx()))
        assertFalse(cross.getBoolean("ok"))
        assertEquals("navigation_cross_origin", cross.getString("error"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, cross.getString("stage"))
        assertTrue("cross-origin target never reaches the browser bridge", page.navigated.isEmpty())

        val store2 = CheckoutSessionStore(idGen = { "co-nav" })
        val page2 = Page()
        val start2 = CheckoutStartTool(policy, store2, FakeCheckoutCapture(validRaw()), Gate(), page2)
        val status2 = CheckoutStatusTool(policy, store2, gate = Gate(), pageBridge = page2)
        assertTrue(JSONObject(start2.run(JSONObject(), Ctx())).getBoolean("ok"))
        val same = JSONObject(status2.run(JSONObject().put("id", "co-nav").put("action", "navigate").put("url", "/checkout/pay"), Ctx()))
        assertTrue(same.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE.name, same.getString("stage"))
        assertEquals(listOf("https://loja.example/checkout/pay"), page2.navigated)
    }

    @Test fun crossOriginNavigationRequiresExplicitUserConfirmation() = runBlocking {
        val page = Page()
        val start = CheckoutStartTool(policy, store, FakeCheckoutCapture(validRaw()), Gate(), page)
        val status = CheckoutStatusTool(policy, store, gate = Gate(), pageBridge = page)
        assertTrue(JSONObject(start.run(JSONObject(), Ctx())).getBoolean("ok"))

        val cancelCtx = Ctx(answer = "Cancel")
        val cancelled = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "navigate").put("url", "https://pay.example/checkout"), cancelCtx))
        assertFalse(cancelled.getBoolean("ok"))
        assertEquals("navigation_cross_origin", cancelled.getString("error"))
        assertTrue(page.navigated.isEmpty())
        assertEquals(1, cancelCtx.questions.size)
        assertTrue(cancelCtx.questions.single().first.contains("https://pay.example/checkout"))
        assertTrue(cancelCtx.questions.single().first.contains("https://loja.example"))

        val store2 = CheckoutSessionStore(idGen = { "co-confirm" })
        val page2 = Page()
        val start2 = CheckoutStartTool(policy, store2, FakeCheckoutCapture(validRaw()), Gate(), page2)
        val status2 = CheckoutStatusTool(policy, store2, gate = Gate(), pageBridge = page2)
        assertTrue(JSONObject(start2.run(JSONObject(), Ctx())).getBoolean("ok"))
        val confirmCtx = Ctx(answer = "Continue")
        val confirmed = JSONObject(status2.run(JSONObject().put("id", "co-confirm").put("action", "navigate").put("url", "https://pay.example/checkout"), confirmCtx))
        assertTrue(confirmed.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE.name, confirmed.getString("stage"))
        assertEquals(listOf("https://pay.example/checkout"), page2.navigated)
        assertEquals(1, confirmCtx.questions.size)
    }

    @Test fun processDeathRestoresSessionQuoteApprovalStageAndExpiryButStillRequiresFreshBiometric() = runBlocking {
        val store1 = CheckoutSessionStore(settings = settings, idGen = { "co-persist" })
        val page = Page(contact = CheckoutContact(name = "Ana Silva", email = "ana@example.test"))
        val start = CheckoutStartTool(policy, store1, FakeCheckoutCapture(validRaw()), Gate(), page)
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.FILLED.name, started.getString("stage"))

        // A fresh SettingsStore + fresh CheckoutSessionStore simulate process death.
        val settings2 = SettingsStore(ApplicationProvider.getApplicationContext())
        val store2 = CheckoutSessionStore(settings = settings2)
        val restored = store2.get("co-persist")
        assertNotNull("session restored from encrypted settings", restored)
        assertEquals(CheckoutFlow.Stage.FILLED, restored!!.currentStage)
        assertEquals("Loja X", restored.currentQuote!!.merchant)
        assertEquals(12990, restored.currentQuote!!.totalCents)
        assertEquals(64, restored.currentQuote!!.domHash.length)
        assertEquals("approved", restored.currentApproval?.state)
        assertEquals("https://loja.example", restored.currentQuote!!.origin)

        val persisted = settings2.secret(CheckoutSessionStore.PERSIST_KEY).orEmpty()
        assertTrue(persisted.contains("quoteHash"))
        assertTrue(persisted.contains("expiresAt"))
        assertTrue(persisted.contains("domHash"))
        assertFalse(persisted.contains("4111111111111111"))
        assertFalse(persisted.contains("Ana Silva"))
        assertFalse(persisted.contains("ana@example.test"))

        val page2 = Page()
        val gate2 = Gate(BiometricOutcome.APPROVED)
        val savedReceipts = mutableListOf<CheckoutReceipts.Saved>()
        val status2 = CheckoutStatusTool(policy, store2, onReceipt = { receipt ->
            savedReceipts += CheckoutReceipts(settings2).save(receipt)
        }, gate = gate2, pageBridge = page2)
        val nav = JSONObject(status2.run(JSONObject().put("id", "co-persist").put("action", "navigate").put("url", "/pay"), Ctx()))
        assertTrue(nav.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE.name, nav.getString("stage"))
        // Restored session does not bypass the fresh biometric confirmation gate.
        assertEquals(CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE, restored.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = false))
        gate2.outcome = BiometricOutcome.DENIED
        val declined = JSONObject(status2.run(JSONObject().put("id", "co-persist").put("action", "confirm_manual_purchase"), Ctx()))
        assertFalse(declined.getBoolean("completed"))
        assertTrue(savedReceipts.isEmpty())
        gate2.outcome = BiometricOutcome.APPROVED
        val done = JSONObject(status2.run(JSONObject().put("id", "co-persist").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        assertEquals(CheckoutFlow.Stage.RECEIPT.name, done.getString("stage"))
        val saved = savedReceipts.single()
        assertTrue(saved.ok)
        val tracking = saved.tracking!!
        assertEquals(CheckoutReceipts.SOURCE, tracking.getString("source"))
        assertEquals("Loja X", tracking.getString("merchant"))
        assertEquals(12990, tracking.getInt("totalMinor"))
        assertEquals("BRL", tracking.getString("currency"))
        assertEquals("https://loja.example", tracking.getString("capturedOrigin"))
        assertTrue(tracking.getString("receiptId").isNotBlank())
        assertTrue(tracking.optString("guardianId").isNotBlank())
        assertEquals(2, gate2.requests.size)
    }

    private fun jsonStrings(arr: JSONArray): List<String> = (0 until arr.length()).map { arr.getString(it) }
}
