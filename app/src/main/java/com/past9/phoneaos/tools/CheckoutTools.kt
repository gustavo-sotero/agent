package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.checkout.CheckoutCaptureParser
import com.past9.phoneaos.checkout.CheckoutCaptureResult
import com.past9.phoneaos.checkout.CheckoutCaptureSource
import com.past9.phoneaos.checkout.CheckoutContact
import com.past9.phoneaos.checkout.CheckoutCopy
import com.past9.phoneaos.checkout.CheckoutFillResult
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutPageBridge
import com.past9.phoneaos.checkout.CheckoutQuotes
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.checkout.NoCheckoutCapture
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.vaultgate.BiometricConfirmRequest
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import org.json.JSONArray
import org.json.JSONObject

/** Accessor constants and shared helpers for checkout tools. */
object CheckoutTools {
    const val START = "checkout_start"
    const val STATUS = "checkout_status"
    val names: List<String> = listOf(START, STATUS)
    fun all(policy: PolicyStore, store: CheckoutSessionStore = CheckoutSessionStore.shared,
            gate: BiometricGate = BiometricGate.Unavailable,
            pageBridge: CheckoutPageBridge = NoCheckoutPageBridge,
            captureSource: CheckoutCaptureSource = NoCheckoutCapture,
            clock: () -> Long = { System.currentTimeMillis() },
            contacts: (() -> CheckoutContact)? = null,
            onReceipt: suspend (JSONObject) -> Unit = {}): List<Tool> {
        store.bindPaused { policy.paused("global") }
        return listOf(
            CheckoutStartTool(policy, store, captureSource, gate, pageBridge, clock, contacts),
            CheckoutStatusTool(policy, store, onReceipt, gate, pageBridge),
        )
    }
}

private fun blockedJson(message: String): String = JSONObject().put("ok", false).put("stage", CheckoutFlow.Stage.BLOCKED.name)
    .put("blocked", message).put("canAutoSubmitPayment", false).toString()

private fun quoteJson(quote: CheckoutFlow.Quote?): JSONObject? = quote?.let { q ->
    JSONObject().put("merchant", q.merchant).put("totalCents", q.totalCents).put("currency", q.currency)
        .put("total", CheckoutQuotes.totalLine(q)).put("items", JSONArray(q.items))
        .put("origin", q.origin).put("pageUrl", q.pageUrl).put("capturedAt", q.capturedAt).put("domHash", q.domHash)
}

private fun approvalCard(quote: CheckoutFlow.Quote): List<String> = CheckoutCopy.approvalCard(quote)

private fun confirmCard(quote: CheckoutFlow.Quote): List<String> = CheckoutCopy.confirmCard(quote)

/** Approval card metadata shown in chat outside the model; carries captured quote fields only, never secrets. */
private fun checkoutCardMeta(id: String, quote: CheckoutFlow.Quote, stage: String, blocked: String?, biometricConfirmed: Boolean): JSONObject {
    val card = JSONObject().put("id", id).put("merchant", quote.merchant).put("totalCents", quote.totalCents)
        .put("currency", quote.currency).put("items", JSONArray(quote.items)).put("stage", stage)
        .put("origin", quote.origin).put("pageUrl", quote.pageUrl).put("capturedAt", quote.capturedAt).put("domHash", quote.domHash)
        .put("biometricConfirmed", biometricConfirmed)
    if (!blocked.isNullOrBlank()) card.put("blocked", blocked)
    return JSONObject().put("checkout_card", card).put("tool", "checkout")
}

private suspend fun refreshCheckoutCard(ctx: ToolContext, store: CheckoutSessionStore, id: String, quote: CheckoutFlow.Quote,
                                        flow: CheckoutFlow, blocked: String? = null) {
    val cardId = store.cardItem(id) ?: return
    runCatching {
        ctx.updateActivity(cardId, "Checkout approval", checkoutCardMeta(
            id, quote, flow.currentStage.name, blocked ?: flow.blocked,
            flow.currentApproval?.biometricConfirmed == true,
        ))
    }
}

private suspend fun showCheckoutCard(ctx: ToolContext, store: CheckoutSessionStore, id: String, quote: CheckoutFlow.Quote,
                                     flow: CheckoutFlow, blocked: String? = null): Long {
    val existing = store.cardItem(id)
    if (existing != null) {
        refreshCheckoutCard(ctx, store, id, quote, flow, blocked)
        return existing
    }
    val cardId = runCatching {
        ctx.activity("Checkout approval", checkoutCardMeta(
            id, quote, flow.currentStage.name, blocked, flow.currentApproval?.biometricConfirmed == true,
        ))
    }.getOrDefault(0L)
    if (cardId > 0L) { val sessionStore = store; sessionStore.setCardItem(id, cardId) }
    return cardId
}

object NoCheckoutPageBridge : CheckoutPageBridge {
    override suspend fun capture(): CheckoutFlow.Quote? = null
    override suspend fun navigate(url: String): Boolean = false
}

class CheckoutStartTool(private val policy: PolicyStore,
                        private val store: CheckoutSessionStore = CheckoutSessionStore.shared,
                        private val captureSource: CheckoutCaptureSource = NoCheckoutCapture,
                        private val gate: BiometricGate = BiometricGate.Unavailable,
                        private val pageBridge: CheckoutPageBridge = NoCheckoutPageBridge,
                        private val clock: () -> Long = { System.currentTimeMillis() },
                        private val contacts: (() -> CheckoutContact)? = null) : Tool {
    override val spec = ToolSpec("checkout_start",
        "Start assisted checkout. Accepts no quote, secret, card or navigation arguments: captures merchant, total, currency and items directly from the live checkout page DOM outside the model with a deterministic strict parser and DOM hash, then shows them on a strong platform-biometric approval sheet. Attempts to fill only allowlisted non-secret contact/address fields from the encrypted Checkout contact Settings (never card, PAN, CVV, expiry, OTP or password fields); reports field names only and treats missing local fields honestly without blocking manual checkout. Navigation stays on the captured origin unless the user confirms another URL. Never auto-submits a payment and stores no card data. Without a card issuer partner the purchase is paid by the user in the merchant's private form. The kill switch blocks checkout immediately.",
        schema(emptyList()).put("additionalProperties", false))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        // Any model-supplied quote or secret field is refused before touching the page or biometric gate.
        if (CheckoutQuotes.hasSecretArg(input) || input.length() > 0) {
            return JSONObject().put("ok", false).put("error", "quote_must_be_captured")
                .put("message", "checkout_start accepts no arguments; the quote must be captured from the live checkout page outside the model.")
                .put("canAutoSubmitPayment", false).put("cardDataStored", false).toString()
        }
        val flow = CheckoutFlow(paused = { policy.paused("global") }, clock = clock)
        if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) return blockedJson("paused")
        val noFill = CheckoutFillResult.notAttempted(CheckoutContact())
        var captureFailure: Pair<String, String>? = null
        val rawPage: JSONObject? = try {
            captureSource.captureFor(ctx.agentLabel)
        } catch (e: com.past9.phoneaos.server.ServerException) {
            captureFailure = if (e.code == "browser_session_required" || e.code == "not_found") {
                "quote_not_found" to "no active checkout page could be captured"
            } else {
                "quote_unsupported" to "remote checkout capture is unavailable"
            }
            null
        } catch (e: Exception) {
            captureFailure = "quote_unsupported" to "checkout page capture failed"
            null
        }
        if (rawPage == null) {
            val (code, message) = captureFailure ?: ("quote_not_found" to "no checkout page metadata could be captured")
            return CheckoutCaptureResult(false, error = code, message = message).errorJson()
                .put("stage", flow.currentStage.name).put("nonSecretFill", noFill.toJson()).put("nonSecretFillStatus", noFill.status).toString()
        }
        val captured = CheckoutCaptureParser.parse(rawPage, clock())
        if (!captured.ok || captured.quote == null) {
            return captured.errorJson().put("stage", flow.currentStage.name)
                .put("nonSecretFill", noFill.toJson()).put("nonSecretFillStatus", noFill.status).toString()
        }
        val quote = captured.quote
        // QUOTE_CAPTURED always stores biometricConfirmed=false; only a fresh APPROVED confirmation may approve.
        flow.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        // The kill switch may have been flipped while the page was being captured; never create a session or prompt then.
        if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) return blockedJson(flow.blocked ?: "paused")
        val id = store.newSession(flow)
        val base = JSONObject().put("id", id).put("where", "manual").put("manualPrivateForm", true)
            .put("canAutoSubmitPayment", false).put("cardDataStored", false).put("secretsAccepted", false)
            .put("origin", quote.origin).put("pageUrl", quote.pageUrl).put("capturedAt", quote.capturedAt).put("domHash", quote.domHash)
        base.put("quote", quoteJson(quote))
        base.put("nonSecretFill", noFill.toJson()).put("nonSecretFillStatus", noFill.status)
        showCheckoutCard(ctx, store, id, quote, flow, null)
        val outcome = gate.confirm(BiometricConfirmRequest(
            title = "Approve purchase at ${quote.merchant}",
            details = approvalCard(quote),
        ))
        if (outcome != BiometricOutcome.APPROVED) {
            flow.apply(CheckoutFlow.Event.DENY)
            refreshCheckoutCard(ctx, store, id, quote, flow, flow.blocked ?: "denied")
            base.put("ok", false).put("stage", flow.currentStage.name).put("error", "checkout_declined")
                .put("biometricOutcome", outcome.name).put("blocked", flow.blocked ?: "denied")
                .put("note", "Approval was not granted (${outcome.name.lowercase()}); nothing was approved, submitted or stored as a receipt.")
            return base.toString()
        }
        val approvedStage = flow.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        if (approvedStage == CheckoutFlow.Stage.BLOCKED) {
            refreshCheckoutCard(ctx, store, id, quote, flow, flow.blocked ?: "blocked")
            base.put("ok", false).put("stage", approvedStage.name).put("error", "approval_invalid").put("blocked", flow.blocked ?: "blocked")
            return base.toString()
        }
        // Only after the captured quote is approved: fill allowlisted non-secret contact/address fields from the
        // encrypted CheckoutContacts settings. A prompt-injected checkout_start cannot write profile data onto the
        // page before approval.
        val bridged = runCatching { pageBridge.contact() }.getOrDefault(CheckoutContact())
        val saved = runCatching { contacts?.invoke() }.getOrNull()
        val contact = if (bridged.safeValues().isNotEmpty()) bridged else (saved ?: bridged)
        val fill = runCatching { pageBridge.fillNonSecret(contact) }.getOrElse {
            CheckoutFillResult(attempted = true, missing = contact.missingFields(), unsafeProfileFields = contact.unsafeFields(), error = "fill_failed")
        }
        flow.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
        val stage = flow.currentStage
        base.put("nonSecretFill", fill.toJson()).put("nonSecretFillStatus", fill.status)
        if (fill.status != "non_secret_fields_filled") {
            base.put("nonSecretFillNote", when (fill.status) {
                "non_secret_fields_missing" -> "non_secret_fields_missing: no safe non-secret contact/address fields were available locally; nothing secret was filled and the manual purchase path is unchanged."
                else -> "non_secret_fields_partial: only locally available non-secret contact/address fields were attempted; card/payment fields are never touched and the manual purchase path is unchanged."
            })
        }
        refreshCheckoutCard(ctx, store, id, quote, flow, null)
        base.put("ok", true).put("stage", stage.name).put("approved", true)
            .put("instruction", "Approved for the exact captured quote at ${quote.origin.ifBlank { "unknown origin" }} only. Use checkout_status action navigate with a same-origin path or the captured URL to continue; another origin requires explicit user confirmation. No card issuer partner is configured: no card form exists here and the agent cannot pay. Complete the payment yourself in the merchant's own private checkout form, then confirm completion with checkout_status.")
        return base.toString()
    }
}

class CheckoutStatusTool(private val policy: PolicyStore, private val store: CheckoutSessionStore = CheckoutSessionStore.shared,
                         private val onReceipt: suspend (JSONObject) -> Unit = {},
                         private val gate: BiometricGate = BiometricGate.Unavailable,
                         private val pageBridge: CheckoutPageBridge = NoCheckoutPageBridge) : Tool {
    init { store.bindPaused { policy.paused("global") } }

    override val spec = ToolSpec("checkout_status",
        "Read an assisted checkout's stage (CAPTURED, APPROVED, FILLED, NAVIGATION, AWAITING_MANUAL_PURCHASE, RECEIPT, BLOCKED), captured quote merchant/total/currency/items/origin/hash and kill-switch state; never submits payment, accepts receipt fields or accepts card data. action navigate accepts only a same-origin path or the captured URL (another origin requires explicit user confirmation outside the model). action confirm_manual_purchase requires a fresh strong platform-biometric confirmation that the user completed the payment themselves after explicit approval and only then records a manual-purchase receipt.",
        schema(listOf("id"), "id" to str("Checkout id returned by checkout_start"),
            "action" to enumOf("Action to take", "status", "navigate", "confirm_manual_purchase"),
            "url" to str("Same-origin path or captured URL for action navigate"))
            .put("additionalProperties", false))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (CheckoutQuotes.hasSecretArg(input)) return "forbidden: checkout_status never accepts secrets, card numbers or security codes."
        val unknownKeys = input.keys().asSequence().filter { it != "id" && it != "action" && it != "url" }.toList()
        if (unknownKeys.isNotEmpty()) {
            return JSONObject().put("ok", false).put("error", "invalid_input")
                .put("message", "checkout_status accepts only id, action and url; receipt fields are never accepted from the model.").toString()
        }
        val id = input.optString("id").trim()
        if (id.isEmpty()) return "invalid_input: id is required."
        val flow = store.get(id) ?: return JSONObject().put("ok", false).put("error", "not_found").put("id", id).toString()
        val action = input.optString("action", "status").ifBlank { "status" }
        if (action !in setOf("status", "navigate", "confirm_manual_purchase")) return "invalid_input: action must be status, navigate or confirm_manual_purchase."
        if (action != "navigate" && input.has("url")) return "invalid_input: url is only accepted with action navigate."
        if (flow.approvalExpired()) flow.apply(CheckoutFlow.Event.EXPIRE)
        val quote = flow.currentQuote
        val blockedReason = flow.blocked ?: if (flow.currentStage == CheckoutFlow.Stage.BLOCKED && policy.paused("global")) "paused" else null
        val base = JSONObject().put("id", id).put("stage", flow.currentStage.name).put("blocked", blockedReason)
            .put("canAutoSubmitPayment", false).put("cardDataStored", false).put("secretsAccepted", false)
        quoteJson(quote)?.let { base.put("quote", it) }
        if (quote != null) {
            base.put("origin", quote.origin).put("pageUrl", quote.pageUrl).put("capturedAt", quote.capturedAt).put("domHash", quote.domHash)
        }
        if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) base.put("ok", false).put("paused", policy.paused("global"))
        if (quote != null) {
            refreshCheckoutCard(ctx, store, id, quote, flow,
                if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) (blockedReason ?: "blocked") else null)
        }
        val currentQuote = flow.currentQuote
        if (action == "navigate") {
            if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) {
                base.put("ok", false).put("error", blockedReason ?: "blocked")
                return base.toString()
            }
            val url = input.optString("url").trim()
            if (url.isEmpty()) return "invalid_input: url is required for action navigate."
            val (_, validationError) = flow.validateNavigation(url, userConfirmed = false)
            val userConfirmed = validationError == "navigation_cross_origin" && ctx.ask(
                "APPROVAL|Navigate to another origin|Leave ${currentQuote?.origin.orEmpty()} and open $url in the browser for this checkout?",
                listOf("Continue", "Cancel"),
            ) == "Continue"
            val navStage = flow.navigate(url, userConfirmed = userConfirmed)
            if (navStage == CheckoutFlow.Stage.BLOCKED || navStage != CheckoutFlow.Stage.NAVIGATION) {
                if (currentQuote != null) refreshCheckoutCard(ctx, store, id, currentQuote, flow, flow.blocked ?: "navigation_blocked")
                base.put("stage", navStage.name).put("ok", false).put("blocked", flow.blocked ?: "navigation_blocked")
                    .put("error", flow.blocked ?: "navigation_blocked")
                return base.toString()
            }
            val target = flow.navigationUrl ?: url
            val navigated = runCatching { pageBridge.navigate(target) }.getOrDefault(false)
            if (!navigated) {
                if (currentQuote != null) refreshCheckoutCard(ctx, store, id, currentQuote, flow, null)
                base.put("stage", navStage.name).put("ok", false).put("error", "navigation_unavailable")
                    .put("navigationUrl", target)
                return base.toString()
            }
            val stage = flow.apply(CheckoutFlow.Event.NAVIGATION_DONE)
            if (currentQuote != null) refreshCheckoutCard(ctx, store, id, currentQuote, flow, null)
            base.put("ok", stage == CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE).put("stage", stage.name)
                .put("action", "navigate").put("navigationUrl", target)
            return base.toString()
        }
        if (action == "confirm_manual_purchase") {
            if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) {
                base.put("ok", false).put("completed", false)
                    .put("error", if (blockedReason == "expired") "expired" else "blocked")
                    .put("note", "This checkout is ${blockedReason ?: "blocked"}; no fresh biometric prompt or receipt was issued.")
                return base.toString()
            }
            if ((flow.currentStage != CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE && flow.currentStage != CheckoutFlow.Stage.MANUAL_PURCHASE) || currentQuote == null) {
                base.put("ok", false).put("completed", false).put("error", "invalid_stage")
                    .put("note", "confirm_manual_purchase is only available after the navigation step while the flow awaits the user's own payment.")
                return base.toString()
            }
            val q = currentQuote
            val outcome = gate.confirm(BiometricConfirmRequest(
                title = "Confirm manual purchase at ${q.merchant}",
                details = confirmCard(q),
            ))
            if (outcome != BiometricOutcome.APPROVED) {
                base.put("ok", false).put("completed", false).put("error", "checkout_declined")
                    .put("biometricOutcome", outcome.name)
                    .put("note", "Fresh strong biometric confirmation was not granted; no receipt was recorded.")
                return base.toString()
            }
            // Fresh APPROVED confirmation is passed explicitly; a stored approval alone never reaches RECEIPT.
            val stage = flow.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true)
            base.put("stage", stage.name).put("ok", stage == CheckoutFlow.Stage.RECEIPT).put("completed", stage == CheckoutFlow.Stage.RECEIPT)
            if (flow.blocked != null) base.put("blocked", flow.blocked)
            if (stage == CheckoutFlow.Stage.RECEIPT) {
                val receipt = CheckoutReceipts.receiptFor(q)
                onReceipt(receipt)
                base.put("receipt", receipt)
            } else if (stage == CheckoutFlow.Stage.BLOCKED) {
                base.put("error", if (flow.blocked == "expired") "expired" else (flow.blocked ?: "blocked"))
            }
            refreshCheckoutCard(ctx, store, id, q, flow, if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) flow.blocked else null)
            return base.toString()
        }
        base.put("ok", flow.currentStage != CheckoutFlow.Stage.BLOCKED)
        if (quote != null) flow.navigationUrl?.let { base.put("navigationUrl", it) }
        return base.toString()
    }
}
