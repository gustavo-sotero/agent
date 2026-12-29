package com.past9.phoneaos

import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.tools.BrowserFillTool
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserFillTest {
    private fun input(vararg fields: Pair<String, String>, submit: Boolean? = null) = JSONObject().apply {
        put("fields", JSONArray().apply { fields.forEach { (r, v) -> put(JSONObject().put("ref", r).put("value", v)) } })
        if (submit != null) put("submit", submit)
    }

    @Test fun acceptsUpToSixteenFields() {
        val ok = BrowserFill.validate(input(*Array(16) { i -> "$i" to "v$i" }))
        assertTrue(ok is BrowserFill.Check.Ok)
        assertEquals(16, (ok as BrowserFill.Check.Ok).fields.size)
        val tooMany = BrowserFill.validate(input(*Array(17) { i -> "$i" to "v$i" }))
        assertTrue(tooMany is BrowserFill.Check.Invalid)
        assertEquals("too_many_fields", (tooMany as BrowserFill.Check.Invalid).error.code)
    }

    @Test fun capsPayloadAtSixteenKiB() {
        val big = "x".repeat(16 * 1024 + 1)
        val r = BrowserFill.validate(input("1" to big))
        assertTrue(r is BrowserFill.Check.Invalid)
        assertEquals("too_large", (r as BrowserFill.Check.Invalid).error.code)
        assertTrue(BrowserFill.validate(input("1" to "x".repeat(8000), "2" to "y".repeat(8000))) is BrowserFill.Check.Ok)
        assertTrue(BrowserFill.validate(input("1" to "x".repeat(9000), "2" to "y".repeat(8000))) is BrowserFill.Check.Invalid)
    }

    @Test fun refusesSubmittingAndMalformedInput() {
        val s = BrowserFill.validate(input("1" to "a", submit = true)) as BrowserFill.Check.Invalid
        assertEquals("submit_forbidden", s.error.code)
        assertTrue(BrowserFill.validate(input("1" to "a", submit = false)) is BrowserFill.Check.Ok)
        assertTrue(BrowserFill.validate(JSONObject().put("fields", JSONArray())) is BrowserFill.Check.Invalid)
        assertTrue(BrowserFill.validate(input("" to "a")) is BrowserFill.Check.Invalid)
        assertTrue(BrowserFill.validate(input("1" to "a", "1" to "b")) is BrowserFill.Check.Invalid)
        assertTrue(BrowserFill.validate(JSONObject()) is BrowserFill.Check.Invalid)
    }

    @Test fun refusesPasswordOtpAndPaymentFieldsButAllowsOrdinaryOnes() {
        assertNotNull(BrowserFill.forbiddenReason("password", null, null, null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", "one-time-code", null, null, null, null))
        assertNotNull("otp autocomplete token", BrowserFill.forbiddenReason("text", "otp", null, null, null, null))
        assertNotNull("sms-otp autocomplete token", BrowserFill.forbiddenReason("text", "sms-otp", null, null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", "cc-number", null, null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", "section-blue cc-csc", null, null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", null, "user_password", null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", null, "cvv", null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", null, null, "otpCode", null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", null, null, null, "Card number", null))
        assertNotNull(BrowserFill.forbiddenReason("text", null, null, null, null, "Verification code"))
        assertNotNull(BrowserFill.forbiddenReason("text", null, "card-number", null, null, null))
        assertNull(BrowserFill.forbiddenReason("text", "email", "email", "email", "you@example.com", "Email"))
        assertNull(BrowserFill.forbiddenReason("text", "name", "fullName", "name", "Your name", "Full name"))
        assertNull(BrowserFill.forbiddenReason("tel", "tel", "phone", "phone", "Phone", "Phone"))
        assertNull(BrowserFill.forbiddenReason("text", "street-address", "address1", null, "Street address", "Address"))
        // "shipping" must not match "pin" inside the word.
        assertNull(BrowserFill.forbiddenReason("text", null, "shippingCity", null, null, null))
    }

    @Test fun typeAndFillShareCamelCaseOtpAndPaymentPredicate() {
        val js = com.past9.phoneaos.browser.BrowserEngine.FORBIDDEN_JS
        assertTrue("camelCase split", js.contains("([a-z0-9])([A-Z])"))
        assertTrue("otp token", js.contains("'otp'"))
        assertTrue("sms-otp token", js.contains("'sms-otp'"))
        // The shared predicate rejects userPassword/otpCode via the camelCase split and both OTP tokens.
        assertNotNull(BrowserFill.forbiddenReason("text", "sms-otp", null, null, null, null))
        assertNotNull(BrowserFill.forbiddenReason("text", "otp", null, null, null, null))
    }

    @Test fun toolSchemaIsBoundedAndNeverOffersSubmitByDefault() {
        val spec = BrowserFillTool(androidx.test.core.app.ApplicationProvider.getApplicationContext()).spec
        assertEquals("browser_fill", spec.name)
        val props = spec.schema.getJSONObject("properties")
        assertTrue(props.has("fields"))
        assertEquals("array", props.getJSONObject("fields").getString("type"))
        assertTrue(props.has("submit"))
        assertTrue(spec.description.contains("never submits"))
    }
}
