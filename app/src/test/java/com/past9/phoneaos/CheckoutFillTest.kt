package com.past9.phoneaos

import com.past9.phoneaos.checkout.CheckoutContact
import com.past9.phoneaos.checkout.CheckoutFillResult
import com.past9.phoneaos.checkout.CheckoutPageFills
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckoutFillTest {
    private val canary = "4111111111111111"

    @Test fun onlyAllowlistedNonSecretContactValuesAreKeptAndCardCanaryIsRefused() {
        val contact = CheckoutContact(
            name = " Ana Silva ",
            email = canary,
            phone = "+55 11 99999-0000",
            addressLine1 = "Rua A, 10",
            city = "São Paulo",
            country = "BR",
        )
        val safe = contact.safeValues()
        assertEquals("Ana Silva", safe[CheckoutContact.NAME])
        assertEquals("+55 11 99999-0000", safe[CheckoutContact.PHONE])
        assertFalse(safe.containsKey(CheckoutContact.EMAIL))
        assertFalse(safe.values.any { it.contains(canary) })
        assertEquals(listOf(CheckoutContact.EMAIL), contact.unsafeFields())
        assertTrue(contact.missingFields().contains(CheckoutContact.ADDRESS_LINE2))
        assertFalse(contact.missingFields().contains(CheckoutContact.NAME))
    }

    @Test fun cardPanCvvExpiryOtpPasswordFieldsAreRefused() {
        assertNotNull(CheckoutPageFills.forbiddenReason("password", null, null, null, null, null))
        assertNotNull(CheckoutPageFills.forbiddenReason("text", "cc-number", "cardNumber", "card", null, null))
        assertNotNull(CheckoutPageFills.forbiddenReason("text", null, "cvv", null, null, null))
        assertNotNull(CheckoutPageFills.forbiddenReason("text", null, null, "card-expiry", null, null))
        assertNotNull(CheckoutPageFills.forbiddenReason("text", "one-time-code", "otpCode", null, null, null))
        assertNotNull(CheckoutPageFills.forbiddenReason("text", null, "cardholder", null, null, null))
        assertNull(CheckoutPageFills.forbiddenReason("text", "email", "email", "email", "Email", "Email"))
        assertNull(CheckoutPageFills.forbiddenReason("text", "address-line1", "address", null, null, null))
    }

    @Test fun fillScriptCarriesSafeValuesOnlyAndNoCanary() {
        val contact = CheckoutContact(name = "Ana", email = canary, phone = "+55 11 99999-0000", city = "São Paulo")
        val script = CheckoutPageFills.fillScript(contact)
        assertTrue(script.contains("Ana"))
        assertTrue(script.contains("São Paulo"))
        assertFalse(script.contains(canary))
        assertTrue(script.contains("cc-number"))
        assertTrue(script.contains("one-time-code"))
        assertTrue(script.contains("password"))
        assertTrue(script.contains("HTMLInputElement"))
    }

    @Test fun fillResultReportsFieldNamesOnlyAndHonestPartialAndMissingStatuses() {
        val contact = CheckoutContact(name = "Ana", email = canary, phone = "+55 11 99999-0000", city = "São Paulo")
        val raw = JSONObject().put("ok", true)
            .put("filled", JSONArray().put(CheckoutContact.NAME))
            .put("unmatched", JSONArray().put(CheckoutContact.CITY))
            .put("refused", JSONArray().put(CheckoutContact.PHONE))
            .put("uncertain", JSONArray().put("not_a_field"))
            .put("value", "Ana") // ignored; never copied into the result
            .put("secret", canary)
        val result = CheckoutPageFills.parse(raw, contact)
        assertEquals(listOf(CheckoutContact.NAME), result.filled)
        assertEquals(listOf(CheckoutContact.CITY), result.unmatched)
        assertEquals(listOf(CheckoutContact.PHONE), result.refused)
        assertTrue(result.uncertain.isEmpty())
        assertEquals(listOf(CheckoutContact.EMAIL), result.unsafeProfileFields)
        assertTrue(result.missing.contains(CheckoutContact.ADDRESS_LINE1))
        assertEquals("non_secret_fields_partial", result.status)
        val json = result.toJson().toString()
        assertFalse(json.contains(canary))
        assertFalse(json.contains("Ana"))
        assertFalse(json.contains("+55"))

        val missing = CheckoutFillResult.notAttempted(CheckoutContact())
        assertEquals("non_secret_fields_missing", missing.status)
        assertEquals(CheckoutContact.FIELDS, missing.missing)
    }

    @Test fun completeSafeFillReportsFilledAndFailureIsUnavailable() {
        val contact = CheckoutContact(
            name = "Ana", email = "ana@example.test", phone = "+55 11 99999-0000",
            addressLine1 = "Rua A, 10", addressLine2 = "Apto 2", city = "São Paulo",
            state = "SP", postalCode = "01000-000", country = "BR",
        )
        val raw = JSONObject().put("ok", true).put("filled", JSONArray(CheckoutContact.FIELDS))
        assertEquals("non_secret_fields_filled", CheckoutPageFills.parse(raw, contact).status)
        val failed = CheckoutPageFills.parse(JSONObject().put("ok", false).put("error", "timeout"), contact)
        assertEquals("non_secret_fill_unavailable", failed.status)
        assertEquals("timeout", failed.error)
    }
}
