package com.past9.phoneaos.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * Safety rules for browser_fill: bounded batches, never submitting, never touching secret or payment fields.
 * Pure so the policy can be tested without a WebView.
 */
object BrowserFill {
    const val MAX_FIELDS = 16
    const val MAX_BYTES = 16 * 1024

    data class Field(val ref: String, val value: String)
    data class Rejected(val code: String, val message: String)

    sealed class Check {
        data class Ok(val fields: List<Field>) : Check()
        data class Invalid(val error: Rejected) : Check()
    }

    private val SECRET_AUTOCOMPLETE = listOf(
        "current-password", "new-password", "one-time-code", "cc-number", "cc-csc", "cc-exp",
        "cc-exp-month", "cc-exp-year", "cc-name", "cc-type", "transaction-amount", "transaction-currency"
    )
    private val SECRET_WORDS = listOf(
        "password", "passwd", "passcode", "one-time", "one time", "otp", "2fa", "mfa",
        "verification code", "verify code", "security code", "cvv", "cvc", "csc", "card number",
        "cardnumber", "credit card", "debit card", "expiry", "expiration date", "pin"
    )

    fun validate(input: JSONObject): Check {
        if (input.optBoolean("submit", false)) return Check.Invalid(Rejected("submit_forbidden", "browser_fill never submits a form; click the button yourself after reviewing the fields."))
        val arr = input.optJSONArray("fields") ?: return Check.Invalid(Rejected("invalid_input", "fields must be an array of {ref, value}."))
        if (arr.length() == 0) return Check.Invalid(Rejected("invalid_input", "No fields to fill."))
        if (arr.length() > MAX_FIELDS) return Check.Invalid(Rejected("too_many_fields", "At most $MAX_FIELDS fields per browser_fill."))
        val fields = ArrayList<Field>(arr.length())
        var bytes = 0
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return Check.Invalid(Rejected("invalid_input", "Field $i is not an object."))
            val ref = o.optString("ref").trim()
            if (ref.isEmpty()) return Check.Invalid(Rejected("invalid_input", "Field $i has no ref."))
            if (!seen.add(ref)) return Check.Invalid(Rejected("invalid_input", "Field ref $ref appears twice."))
            if (!o.has("value") || o.isNull("value")) return Check.Invalid(Rejected("invalid_input", "Field $ref has no value."))
            val value = o.optString("value")
            bytes += value.toByteArray(Charsets.UTF_8).size + ref.toByteArray(Charsets.UTF_8).size
            if (bytes > MAX_BYTES) return Check.Invalid(Rejected("too_large", "browser_fill values exceed 16 KiB."))
            fields += Field(ref, value)
        }
        return Check.Ok(fields)
    }

    /** Whether an element's declared metadata marks it as a secret/OTP/payment field the tool must refuse. */
    fun forbiddenReason(type: String?, autocomplete: String?, name: String?, id: String?, placeholder: String?, label: String?): String? {
        val t = type.orEmpty().lowercase()
        if (t == "password") return "password field"
        val ac = autocomplete.orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (ac.any { a -> SECRET_AUTOCOMPLETE.any { a == it || a.startsWith("cc-") || a == "one-time-code" } }) return "secret or payment autocomplete field"
        val hints = listOf(name, id, placeholder, label).mapNotNull { it }
            .joinToString(" ")
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        if (hints.isNotBlank() && SECRET_WORDS.any { w ->
                (" " + hints + " ").contains(" " + w + " ")
            }) return "secret or payment field"
        return null
    }
}
