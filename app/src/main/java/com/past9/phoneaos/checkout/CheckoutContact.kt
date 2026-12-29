package com.past9.phoneaos.checkout

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerLink

/**
 * Non-secret checkout contact/address data used only for non-secret form filling. Values never enter model
 * arguments, approval cards or receipts; secret/payment fields are still refused by the browser fill rules.
 */
data class CheckoutContact(
    val name: String = "",
    val email: String = "",
    val phone: String = "",
    val address: String = "",
    /** Optional merchant checkout URL to navigate to before filling and capturing the quote (http/https only). */
    val checkoutUrl: String = "",
) {
    fun fields(): List<Pair<String, String>> = listOf(
        "name" to name, "email" to email, "phone" to phone, "address" to address,
    ).map { it.first to it.second.trim() }.filter { it.second.isNotEmpty() }

    fun sanitized(): CheckoutContact = CheckoutContact(
        name = name.trim().take(160),
        email = email.trim().take(254),
        phone = phone.trim().take(64),
        address = address.trim().take(300),
        checkoutUrl = if (urlAllowed(checkoutUrl)) checkoutUrl.trim().take(2048) else "",
    )

    companion object {
        fun urlAllowed(raw: String): Boolean {
            val text = raw.trim()
            if (text.isEmpty()) return false
            val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase()
            return (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank() && uri.userInfo == null
        }
    }
}

/** Persisted non-secret checkout defaults (profile/settings); never secrets or card fields. */
object CheckoutContacts {
    private const val NAME = "checkout_contact_name"
    private const val EMAIL = "checkout_contact_email"
    private const val PHONE = "checkout_contact_phone"
    private const val ADDRESS = "checkout_contact_address"
    private const val URL = "checkout_url"

    fun load(settings: SettingsStore, link: ServerLink? = null): CheckoutContact = CheckoutContact(
        name = settings.extra(NAME).orEmpty().ifBlank { settings.state.value.userName },
        email = settings.extra(EMAIL).orEmpty().ifBlank { link?.email.orEmpty() },
        phone = settings.extra(PHONE).orEmpty(),
        address = settings.extra(ADDRESS).orEmpty(),
        checkoutUrl = settings.extra(URL).orEmpty(),
    ).sanitized()

    fun save(settings: SettingsStore, contact: CheckoutContact) {
        val c = contact.sanitized()
        if (c.name.isNotEmpty()) settings.setExtra(NAME, c.name)
        if (c.email.isNotEmpty()) settings.setExtra(EMAIL, c.email)
        if (c.phone.isNotEmpty()) settings.setExtra(PHONE, c.phone)
        if (c.address.isNotEmpty()) settings.setExtra(ADDRESS, c.address)
        if (c.checkoutUrl.isNotEmpty()) settings.setExtra(URL, c.checkoutUrl)
    }
}

/** Result of non-secret checkout preparation; only field names (never values) are reported. */
data class CheckoutFillResult(
    val filled: List<String> = emptyList(),
    val uncertain: List<String> = emptyList(),
    val refused: List<String> = emptyList(),
    val navigated: Boolean = false,
    val error: String? = null,
)
