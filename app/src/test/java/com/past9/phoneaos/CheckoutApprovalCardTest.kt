package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CheckoutApprovalCard
import com.past9.phoneaos.ui.screens.CheckoutApprovalState
import com.past9.phoneaos.ui.screens.CheckoutCardAction
import com.past9.phoneaos.ui.screens.CheckoutTrackingCard
import com.past9.phoneaos.ui.screens.CheckoutTrackingState
import com.past9.phoneaos.ui.screens.runCheckoutCardAction
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class CheckoutApprovalCardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val quote = CheckoutFlow.Quote(
        "Loja X", 12990, "BRL", listOf("Café", "Bolo"),
        origin = "https://loja.example", pageUrl = "https://loja.example/checkout",
        capturedAt = 1_700_000_000_000L, domHash = "b".repeat(64),
    )

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun cardStateRoundTripsCapturedQuoteOriginHashAndActions() {
        val card = JSONObject()
            .put("id", "co-1").put("merchant", "Loja X").put("totalCents", 12990).put("currency", "BRL")
            .put("items", org.json.JSONArray().put("Café")).put("stage", "CAPTURED")
            .put("origin", "https://loja.example").put("pageUrl", "https://loja.example/checkout")
            .put("capturedAt", 1_700_000_000_000L).put("domHash", "b".repeat(64)).put("biometricConfirmed", false)
        val state = CheckoutApprovalState.fromCard(card)!!
        assertTrue(state.canApprove)
        assertFalse(state.readOnly)
        assertEquals("https://loja.example", state.origin)
        assertEquals(64, state.domHash.length)
        val again = CheckoutApprovalState.fromCard(state.toCard())!!
        assertEquals(state, again)
        assertTrue(!again.canAutoSubmitPayment)
    }

    @Test fun cardApprovePassesCallbacksAndTrackingCardRendersSourceTotalAndOrigin() {
        var approved = 0; var denied = 0; var confirmed = 0
        val state = CheckoutApprovalState(
            "co-1", "Loja X", 12990, "BRL", listOf("Café"), stage = "CAPTURED",
            origin = "https://loja.example", domHash = "b".repeat(64),
        )
        val manual = state.copy(stage = "AWAITING_MANUAL_PURCHASE", blocked = null)
        show {
            androidx.compose.foundation.layout.Column {
                CheckoutApprovalCard(state, onApprove = { approved++ }, onDeny = { denied++ }, onConfirmManualPurchase = { confirmed++ })
                CheckoutApprovalCard(manual, onApprove = { approved++ }, onDeny = { denied++ }, onConfirmManualPurchase = { confirmed++ })
                CheckoutTrackingCard(CheckoutTrackingState(
                    source = CheckoutReceipts.SOURCE, merchant = "Loja X", totalMinor = 12990, currency = "BRL",
                    capturedOrigin = "https://loja.example", receiptId = "checkout-receipt-abc",
                    guardianId = "lg-1", libraryItemId = "li-1",
                ))
            }
        }
        assertTrue(rule.onAllNodesWithText("Captured from https://loja.example").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("checkout-approve").performClick()
        rule.onNodeWithTag("checkout-deny").performClick()
        assertEquals(1, approved); assertEquals(1, denied); assertEquals(0, confirmed)
        rule.onNodeWithTag("checkout-tracking").assertExists()
        rule.onNodeWithTag("checkout-tracking-source", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-tracking-origin", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-tracking-receipt", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Source ${CheckoutReceipts.SOURCE}").assertExists()
        assertTrue(rule.onAllNodesWithText("Total 129.90 BRL").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("checkout-confirm-manual").performClick()
        assertEquals(1, confirmed)
    }

    @Test fun runCheckoutCardActionRunsBiometricFlowFillAndReceiptTracking() = runBlocking {
        val settings = SettingsStore(ctx); settings.resetAll()
        val store = CheckoutSessionStore(settings = settings, idGen = { "co-action" })
        val flow = CheckoutFlow(clock = { 1_700_000_000_000L })
        flow.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        store.newSession(flow)
        val stage = CheckoutApprovalState("co-action", "Loja X", 12990, "BRL", quote.items, stage = "CAPTURED", origin = quote.origin, pageUrl = quote.pageUrl, domHash = quote.domHash)

        val deniedGate = FakeBiometricGate(BiometricOutcome.DENIED)
        val denied = runCheckoutCardAction(stage, CheckoutCardAction.APPROVE, store, deniedGate)
        assertEquals("checkout_declined", denied.error)
        assertEquals("BLOCKED", denied.state?.stage)
        assertEquals("Loja X", deniedGate.requests.single().title.substringAfter("at "))
        assertTrue(deniedGate.requests.single().details.joinToString("\n").contains("129.90 BRL"))

        val store2 = CheckoutSessionStore(settings = settings, idGen = { "co-action" })
        val flow2 = CheckoutFlow(clock = { 1_700_000_000_000L })
        flow2.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        store2.newSession(flow2)
        var fills = 0
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        val approved = runCheckoutCardAction(stage, CheckoutCardAction.APPROVE, store2, gate, fillContact = { fills++; null })
        assertEquals(1, fills)
        assertEquals("FILLED", approved.state?.stage)
        assertTrue(approved.state!!.biometricConfirmed)

        gate.outcome = BiometricOutcome.DENIED
        val navigated = mutableListOf<String>()
        val declined = runCheckoutCardAction(approved.state!!, CheckoutCardAction.CONFIRM_MANUAL_PURCHASE, store2, gate,
            navigatePage = { url -> navigated += url; true })
        assertEquals("checkout_declined", declined.error)
        assertFalse(declined.state?.stage == "RECEIPT")
        assertEquals(listOf("https://loja.example/checkout"), navigated)

        gate.outcome = BiometricOutcome.APPROVED
        val confirmed = runCheckoutCardAction(approved.state!!, CheckoutCardAction.CONFIRM_MANUAL_PURCHASE, store2, gate,
            navigatePage = { url -> navigated += url; true },
            onReceipt = { receipt ->
            CheckoutReceipts(settings).save(receipt)
        })
        assertEquals("RECEIPT", confirmed.state?.stage)
        assertNotNull(confirmed.tracking)
        assertEquals("Loja X", confirmed.tracking!!.getString("merchant"))
        assertEquals(12990, confirmed.tracking!!.getInt("totalMinor"))
        assertEquals("https://loja.example", confirmed.tracking!!.getString("capturedOrigin"))
        assertEquals(CheckoutReceipts.SOURCE, confirmed.tracking!!.getString("source"))
        assertEquals("https://loja.example", confirmed.state?.origin)
        assertEquals(3, gate.requests.size)
        assertEquals(1, navigated.size)
    }

    @Test fun cardManualPurchaseRequiresRealPageNavigation() = runBlocking {
        val settings = SettingsStore(ctx); settings.resetAll()
        val store = CheckoutSessionStore(settings = settings, idGen = { "co-nav" })
        val flow = CheckoutFlow(clock = { 1_700_000_000_000L })
        flow.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        flow.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        flow.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        store.newSession(flow)
        val filled = CheckoutApprovalState("co-nav", "Loja X", 12990, "BRL", quote.items, stage = "FILLED",
            origin = quote.origin, pageUrl = quote.pageUrl, domHash = quote.domHash, biometricConfirmed = true)
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        val failed = runCheckoutCardAction(filled, CheckoutCardAction.CONFIRM_MANUAL_PURCHASE, store, gate,
            navigatePage = { false }, onReceipt = { error("no receipt without navigation") })
        assertEquals("navigation_unavailable", failed.error)
        assertEquals("NAVIGATION", failed.state?.stage)
        assertEquals(0, gate.requests.size)
    }
}
