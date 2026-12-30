package com.past9.phoneaos.checkout

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONObject

/**
 * Encrypted storage for the optional, non-secret checkout contact/address fields shown in Settings.
 * Values live only in the encrypted preferences under one dedicated JSON document; no card field is ever
 * accepted and callers receive only field names, never values. Legacy plain extras remain readable as a
 * fallback for older installs, but the old secret field keys are never read.
 */
object CheckoutContacts {
    const val SECRET_KEY = "checkout_contact_v1"
    const val CLEARED_EXTRA = "checkout_contact_cleared"

    private val LEGACY_KEYS = mapOf(
        CheckoutContact.NAME to listOf("checkout_contact_name", "checkout_name", "contact_name", "profile_name"),
        CheckoutContact.EMAIL to listOf("checkout_contact_email", "checkout_email", "contact_email", "profile_email"),
        CheckoutContact.PHONE to listOf("checkout_contact_phone", "checkout_phone", "contact_phone", "profile_phone"),
        CheckoutContact.ADDRESS_LINE1 to listOf("checkout_address_line1", "checkout_contact_address_line1", "contact_address_line1", "profile_address_line1", "address_line1"),
        CheckoutContact.ADDRESS_LINE2 to listOf("checkout_address_line2", "checkout_contact_address_line2", "contact_address_line2", "profile_address_line2", "address_line2"),
        CheckoutContact.CITY to listOf("checkout_city", "checkout_contact_city", "contact_city", "profile_city", "city"),
        CheckoutContact.STATE to listOf("checkout_state", "checkout_contact_state", "contact_state", "profile_state", "state"),
        CheckoutContact.POSTAL_CODE to listOf("checkout_postal_code", "checkout_contact_postal_code", "contact_postal_code", "profile_postal_code", "postal_code"),
        CheckoutContact.COUNTRY to listOf("checkout_country", "checkout_contact_country", "contact_country", "profile_country", "country"),
    )

    /** Reads the saved contact from encrypted settings; when absent, falls back to legacy plain extras only. */
    fun load(settings: SettingsStore): CheckoutContact {
        val saved = settings.secret(SECRET_KEY)
        if (!saved.isNullOrBlank()) {
            val parsed = runCatching { JSONObject(saved) }.getOrNull()
            if (parsed != null) return parse(parsed)
        }
        if (settings.extra(CLEARED_EXTRA) == "true") return CheckoutContact()
        val migrated = legacy(settings)
        val hasLegacy = LEGACY_KEYS.values.flatten().any { !settings.extra(it).isNullOrBlank() }
        if (hasLegacy) {
            settings.setSecretNow(SECRET_KEY, migrated.toJson().toString())
            LEGACY_KEYS.values.flatten().forEach { key -> settings.setExtra(key, null) }
        }
        return migrated
    }

    /** Sanitizes and stores only the allowlisted non-card contact fields in encrypted preferences. */
    fun save(settings: SettingsStore, contact: CheckoutContact): CheckoutContact {
        val clean = sanitize(contact)
        settings.setSecretNow(SECRET_KEY, clean.toJson().toString())
        settings.setExtra(CLEARED_EXTRA, null)
        return clean
    }

    /** Removes the saved contact and every legacy plain Extra key; no contact value is left behind. */
    fun clear(settings: SettingsStore) {
        settings.setSecretNow(SECRET_KEY, null)
        settings.setExtra(CLEARED_EXTRA, "true")
        LEGACY_KEYS.values.flatten().forEach { key -> settings.setExtra(key, null) }
    }

    fun sanitize(contact: CheckoutContact): CheckoutContact = CheckoutContact(
        name = cleanValue(contact.name, 120),
        email = cleanValue(contact.email, 120),
        phone = cleanValue(contact.phone, 120),
        addressLine1 = cleanValue(contact.addressLine1, 160),
        addressLine2 = cleanValue(contact.addressLine2, 160),
        city = cleanValue(contact.city, 120),
        state = cleanValue(contact.state, 120),
        postalCode = cleanValue(contact.postalCode, 120),
        country = cleanValue(contact.country, 120),
    )

    private fun cleanValue(raw: String, max: Int): String =
        CheckoutContact.clean(raw, max).takeUnless { CheckoutContact.looksLikeCardNumber(it) }.orEmpty()

    private fun parse(raw: JSONObject): CheckoutContact = sanitize(CheckoutContact(
        name = raw.optString(CheckoutContact.NAME),
        email = raw.optString(CheckoutContact.EMAIL),
        phone = raw.optString(CheckoutContact.PHONE),
        addressLine1 = raw.optString(CheckoutContact.ADDRESS_LINE1),
        addressLine2 = raw.optString(CheckoutContact.ADDRESS_LINE2),
        city = raw.optString(CheckoutContact.CITY),
        state = raw.optString(CheckoutContact.STATE),
        postalCode = raw.optString(CheckoutContact.POSTAL_CODE),
        country = raw.optString(CheckoutContact.COUNTRY),
    ))

    private fun legacy(settings: SettingsStore): CheckoutContact {
        fun first(field: String): String = LEGACY_KEYS.getValue(field).firstNotNullOfOrNull { key ->
            settings.extra(key)?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        val name = first(CheckoutContact.NAME).ifBlank { settings.state.value.userName }
        return sanitize(CheckoutContact(
            name = name,
            email = first(CheckoutContact.EMAIL),
            phone = first(CheckoutContact.PHONE),
            addressLine1 = first(CheckoutContact.ADDRESS_LINE1),
            addressLine2 = first(CheckoutContact.ADDRESS_LINE2),
            city = first(CheckoutContact.CITY),
            state = first(CheckoutContact.STATE),
            postalCode = first(CheckoutContact.POSTAL_CODE),
            country = first(CheckoutContact.COUNTRY),
        ))
    }
}

internal fun CheckoutContact.toJson(): JSONObject = JSONObject()
    .put(CheckoutContact.NAME, name)
    .put(CheckoutContact.EMAIL, email)
    .put(CheckoutContact.PHONE, phone)
    .put(CheckoutContact.ADDRESS_LINE1, addressLine1)
    .put(CheckoutContact.ADDRESS_LINE2, addressLine2)
    .put(CheckoutContact.CITY, city)
    .put(CheckoutContact.STATE, state)
    .put(CheckoutContact.POSTAL_CODE, postalCode)
    .put(CheckoutContact.COUNTRY, country)
