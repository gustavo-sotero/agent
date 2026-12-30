package com.past9.phoneaos.checkout

import android.content.Context
import com.past9.phoneaos.browser.BrowserService
import com.past9.phoneaos.data.SettingsStore
import org.json.JSONObject
import org.json.JSONTokener

/** Local non-secret contact fill bridge; quote capture uses [LocalCheckoutCapture] outside the model. */
interface CheckoutPageBridge {
    suspend fun capture(): CheckoutFlow.Quote?

    /** Local profile/settings contact for non-secret fill; defaults to empty for test/fake bridges. */
    fun contact(): CheckoutContact = CheckoutContact()

    /** Attempts only allowlisted non-secret fields; never card/OTP/password fields and never submits. */
    suspend fun fillNonSecret(contact: CheckoutContact): CheckoutFillResult = CheckoutFillResult.notAttempted(contact)

    /** Navigates the active assisted-checkout page to a same-origin/captured URL already validated by CheckoutFlow. */
    suspend fun navigate(url: String): Boolean = true
}

/** Production bridge over the agent's own WebView: fills only allowlisted contact fields, never submits. */
class BrowserCheckoutPageBridge(
    private val context: Context,
    private val owner: String = "main",
    private val contactProvider: (Context) -> CheckoutContact = { CheckoutContacts.load(SettingsStore(it)) },
) : CheckoutPageBridge {
    override fun contact(): CheckoutContact = runCatching { contactProvider(context) }.getOrDefault(CheckoutContact())

    override suspend fun navigate(url: String): Boolean = runCatching {
        val engine = BrowserService.await(context, owner)
        engine.goto(url).url.isNotBlank()
    }.getOrDefault(false)

    override suspend fun fillNonSecret(contact: CheckoutContact): CheckoutFillResult {
        if (contact.safeValues().isEmpty()) return CheckoutFillResult.notAttempted(contact)
        return runCatching {
            val engine = BrowserService.await(context, owner)
            val raw = engine.js(CheckoutPageFills.fillScript(contact))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (obj == null) CheckoutFillResult(
                attempted = true, missing = contact.missingFields(), unsafeProfileFields = contact.unsafeFields(), error = "fill_unavailable",
            ) else CheckoutPageFills.parse(obj, contact)
        }.getOrElse {
            CheckoutFillResult(
                attempted = true, missing = contact.missingFields(), unsafeProfileFields = contact.unsafeFields(), error = "fill_unavailable",
            )
        }
    }

    override suspend fun capture(): CheckoutFlow.Quote? = runCatching {
        val engine = BrowserService.await(context, owner)
        val raw = engine.evalRaw(CheckoutCapture.JS)?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null" || raw == "timeout") return@runCatching null
        val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
        val obj = when (decoded) {
            is JSONObject -> decoded
            is String -> runCatching { JSONObject(decoded) }.getOrNull()
            else -> runCatching { JSONObject(raw) }.getOrNull()
        } ?: return@runCatching null
        CheckoutCaptureParser.parse(obj).quote
    }.getOrNull()

    companion object {
        /** Fixed read-only capture script; never model supplied. */
        internal val CAPTURE_SCRIPT: String get() = CheckoutCapture.JS
    }
}
