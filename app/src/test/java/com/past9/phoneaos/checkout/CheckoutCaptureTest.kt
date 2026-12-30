package com.past9.phoneaos.checkout

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckoutCaptureTest {
    private fun order(
        merchant: String = "Loja Exemplo",
        total: String = "1.234,56",
        currency: String = "BRL",
        items: List<JSONObject> = listOf(
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "Café")),
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "Bolo")),
        ),
        extra: JSONObject.() -> Unit = {},
    ): JSONObject {
        val ld = JSONObject().put("@context", "https://schema.org").put("@type", "Order")
            .put("seller", JSONObject().put("@type", "Organization").put("name", merchant))
            .put("totalPaymentDue", JSONObject().put("@type", "MonetaryAmount").put("currency", currency).put("value", total))
            .put("itemListElement", JSONArray(items))
        return JSONObject().put("origin", "https://shop.example").put("url", "https://shop.example/checkout")
            .put("capturedAt", 1_700_000_000_000L).put("jsonLd", ld.toString()).apply(extra)
    }

    @Test fun structuredJsonLdParsesExactMinorUnitsOriginAndStableHash() {
        val brl = CheckoutCapture.captured(order(), nowMs = 1_700_000_001_000L)
        assertTrue(brl.error, brl.ok)
        val q = brl.quote!!
        assertEquals("Loja Exemplo", q.merchant)
        assertEquals(123456, q.totalCents)
        assertEquals("BRL", q.currency)
        assertEquals(listOf("Café", "Bolo"), q.items)
        assertEquals("https://shop.example", q.origin)
        assertEquals("https://shop.example/checkout", q.pageUrl)
        assertEquals(1_700_000_000_000L, q.capturedAt)
        assertEquals(64, q.domHash.length)
        assertEquals(brl.domHash, q.domHash)
        // Hash is canonical: key insertion order does not change it.
        val reordered = JSONObject().put("jsonLd", order().getString("jsonLd")).put("capturedAt", 1_700_000_000_000L)
            .put("url", "https://shop.example/checkout").put("origin", "https://shop.example")
        assertEquals(brl.domHash, CheckoutCapture.captured(reordered).domHash)

        val usd = CheckoutCapture.captured(order(merchant = "US Shop", total = "$1,234.56", currency = "USD"))
        assertTrue(usd.error, usd.ok)
        assertEquals(123456, usd.quote!!.totalCents)
        assertEquals("USD", usd.quote!!.currency)

        val jpy = CheckoutCapture.captured(order(merchant = "JP Shop", total = "500", currency = "JPY"))
        assertTrue(jpy.error, jpy.ok)
        assertEquals(500, jpy.quote!!.totalCents)
        assertEquals("JPY", jpy.quote!!.currency)
    }

    @Test fun visibleDataCheckoutTotalAndFallbackParse() {
        val data = JSONObject().put("url", "https://visible.example/cart").put("merchant", "Visible Shop")
            .put("dataTotals", JSONArray().put(JSONObject().put("text", "129,90").put("currency", "BRL")))
            .put("itemCandidates", JSONArray().put("Item A").put("Item B"))
        val r = CheckoutCapture.captured(data)
        assertTrue(r.error, r.ok)
        assertEquals(12990, r.quote!!.totalCents)
        assertEquals("BRL", r.quote!!.currency)
        assertEquals(listOf("Item A", "Item B"), r.quote!!.items)
        assertEquals("https://visible.example", r.quote!!.origin)

        val fallback = JSONObject().put("url", "https://fallback.example/checkout").put("merchant", "Fallback")
            .put("totalCandidates", JSONArray().put("Total: $1,234.56"))
        val f = CheckoutCapture.captured(fallback)
        assertTrue(f.error, f.ok)
        assertEquals(123456, f.quote!!.totalCents)
        assertEquals("USD", f.quote!!.currency)
    }

    @Test fun conflictingAmbiguousMissingMerchantAndBadCurrencyAreRejected() {
        val conflicting = order(extra = {
            put("dataTotals", JSONArray().put(JSONObject().put("text", "1.300,00").put("currency", "BRL")))
        })
        assertEquals("quote_mismatch", CheckoutCapture.captured(conflicting).error)

        val ambiguous = JSONObject().put("merchant", "Shop").put("url", "https://shop.example")
            .put("totalCandidates", JSONArray().put("Total 100.00").put("Total 120.00"))
        assertEquals("quote_ambiguous", CheckoutCapture.captured(ambiguous).error)

        val badSeparator = JSONObject().put("merchant", "Shop").put("url", "https://shop.example")
            .put("totalCandidates", JSONArray().put("1,23,45"))
        assertEquals("quote_ambiguous", CheckoutCapture.captured(badSeparator).error)

        val missingMerchant = JSONObject().put("url", "https://shop.example")
            .put("totalCandidates", JSONArray().put("$10.00"))
        assertEquals("quote_not_found", CheckoutCapture.captured(missingMerchant).error)

        val badCurrency = order(currency = "US", total = "100")
        assertEquals("quote_unsupported", CheckoutCapture.captured(badCurrency).error)

        val missing = JSONObject().put("merchant", "Shop").put("url", "https://shop.example")
        assertEquals("quote_not_found", CheckoutCapture.captured(missing).error)

        val zero = order(total = "0,00")
        assertEquals("quote_unsupported", CheckoutCapture.captured(zero).error)

        val noUrl = order(extra = { remove("url") })
        assertEquals("quote_unsupported", CheckoutCapture.captured(noUrl).error)
        val noOrigin = order(extra = { remove("origin") })
        assertTrue("origin may derive from the page URL, but URL is required", CheckoutCapture.captured(noOrigin).ok)
        val missingBoth = JSONObject().put("merchant", "Shop").put("totalCandidates", JSONArray().put("$10.00"))
        assertEquals("quote_unsupported", CheckoutCapture.captured(missingBoth).error)
    }

    @Test fun mixedOriginAndNativeUrlMismatchAreRejected() {
        val spoofed = order(extra = { put("origin", "https://evil.example") })
        assertEquals("quote_mismatch", CheckoutCapture.captured(spoofed).error)
        val nativeMismatch = order(extra = { put("nativeUrl", "https://other.example/checkout") })
        assertEquals("quote_mismatch", CheckoutCapture.captured(nativeMismatch).error)
    }

    @Test fun itemSumMismatchLongMerchantAndTooManyItemsAreRejected() {
        val items = listOf(
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "A").put("price", "40.00"))
                .put("price", "40.00").put("priceCurrency", "USD"),
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "B").put("price", "40.00"))
                .put("price", "40.00").put("priceCurrency", "USD"),
        )
        // Ensure each accepted item representation carries a price.
        val priced = items.map { it.put("item", JSONObject().put("@type", "Product").put("name", it.optJSONObject("item")!!.getString("name")).put("price", "40.00").put("priceCurrency", "USD")) }
        val mismatch = order(merchant = "Shop", total = "100.00", currency = "USD", items = priced)
        assertEquals("quote_mismatch", CheckoutCapture.captured(mismatch).error)

        val longMerchant = order(merchant = "M".repeat(201))
        assertEquals("quote_unsupported", CheckoutCapture.captured(longMerchant).error)

        val many = JSONArray()
        repeat(41) { many.put("Item $it") }
        val tooMany = JSONObject().put("merchant", "Shop").put("url", "https://shop.example")
            .put("totalCandidates", JSONArray().put("10.00")).put("itemCandidates", many)
        assertEquals("quote_unsupported", CheckoutCapture.captured(tooMany).error)
    }

    @Test fun fixedCaptureScriptIsReadOnlyAndParserErrorJsonHasNoQuote() {
        val js = CheckoutCapture.JS
        assertTrue(js.contains("[data-checkout-total]"))
        assertTrue(js.contains("[data-checkout-item]"))
        assertTrue(js.contains("application/ld+json"))
        assertFalse(js.contains(".click("))
        assertFalse(js.contains(".submit("))
        assertFalse(js.contains("fetch("))
        assertFalse(js.contains("XMLHttpRequest"))
        assertFalse(js.contains("form.submit"))
        val bad = CheckoutCaptureParser.parse(JSONObject().put("url", "https://shop.example"))
        assertNotNull(bad.error)
        assertNull(bad.quote)
        val json = bad.errorJson()
        assertFalse(json.getBoolean("ok"))
        assertEquals("quote_not_found", json.getString("error"))
    }

    @Test fun spoofedOriginInvalidProvenanceAndImplausibleTimestampsAreRejected() {
        val spoofed = order(extra = {
            put("origin", "https://evil.example")
            put("url", "https://shop.example/checkout")
        })
        val r = CheckoutCapture.captured(spoofed, nowMs = 1_700_000_001_000L)
        assertFalse(r.ok)
        assertEquals("quote_mismatch", r.error)
        assertNull(r.quote)

        val badOrigin = order(extra = { put("origin", "javascript:alert(1)") })
        assertEquals("quote_unsupported", CheckoutCapture.captured(badOrigin, nowMs = 1_700_000_001_000L).error)

        val nonHttpUrl = order(extra = { put("url", "data:text/html,<h1>shop</h1>").put("origin", "https://shop.example") })
        assertEquals("quote_unsupported", CheckoutCapture.captured(nonHttpUrl, nowMs = 1_700_000_001_000L).error)

        val future = order(extra = { put("capturedAt", 1_900_000_000_000L) })
        assertEquals("quote_unsupported", CheckoutCapture.captured(future, nowMs = 1_700_000_001_000L).error)

        val absurd = order(extra = { put("capturedAt", 12345L) })
        assertEquals("quote_unsupported", CheckoutCapture.captured(absurd, nowMs = 1_700_000_001_000L).error)

        val nativeMismatch = order(extra = { put("nativeUrl", "https://other.example/cart") })
        assertEquals("quote_mismatch", CheckoutCapture.captured(nativeMismatch, nowMs = 1_700_000_001_000L).error)

        val nativeTimeMismatch = order(extra = { put("nativeCapturedAt", 1_700_100_000_000L) })
        assertEquals("quote_mismatch", CheckoutCapture.captured(nativeTimeMismatch, nowMs = 1_700_000_001_000L).error)

        val nativeOk = order(extra = {
            put("nativeUrl", "https://shop.example/checkout?step=2")
            put("nativeCapturedAt", 1_700_000_000_500L)
        })
        val ok = CheckoutCapture.captured(nativeOk, nowMs = 1_700_000_001_000L)
        assertTrue(ok.error, ok.ok)
        assertEquals("https://shop.example", ok.origin)
    }

    @Test fun threeDecimalAndZeroDecimalCurrenciesUseCorrectMinorUnitsAndFormatting() {
        assertEquals(0, MoneyFormat.minorExponent("JPY"))
        assertEquals(3, MoneyFormat.minorExponent("BHD"))
        assertEquals(2, MoneyFormat.minorExponent("BRL"))
        assertEquals("500", MoneyFormat.formatAmount(500, "JPY"))
        assertEquals("500 JPY", MoneyFormat.formatMoney(500, "JPY"))
        assertEquals("12.345", MoneyFormat.formatAmount(12345, "BHD"))
        assertEquals("12.345 BHD", MoneyFormat.formatMoney(12345, "BHD"))
        assertEquals("129.90 BRL", MoneyFormat.formatMoney(12990, "BRL"))
        assertEquals("0.00", MoneyFormat.formatAmount(0, "USD"))
        assertEquals("0", MoneyFormat.formatAmount(0, "JPY"))

        val bhd = CheckoutCapture.captured(order(merchant = "Bahrain Shop", total = "12.345", currency = "BHD"), nowMs = 1_700_000_001_000L)
        assertTrue(bhd.error, bhd.ok)
        assertEquals(12345, bhd.quote!!.totalCents)
        assertEquals("BHD", bhd.quote!!.currency)
        assertEquals("12.345 BHD", CheckoutQuotes.totalLine(bhd.quote!!))

        val kwd = CheckoutCaptureParser.parseMoney("1,234.567", "KWD")
        assertEquals(1234567, kwd!!.first)
        assertEquals("KWD", kwd.second)
        val omr = CheckoutCaptureParser.parseMoney("OMR 5.500")
        assertEquals(5500, omr!!.first)
        assertEquals("OMR", omr.second)
        val tnd = CheckoutCaptureParser.parseMoney("7,25", "TND")
        assertEquals(7250, tnd!!.first)

        val jpy = CheckoutCapture.captured(order(merchant = "JP Shop", total = "500", currency = "JPY"), nowMs = 1_700_000_001_000L)
        assertTrue(jpy.error, jpy.ok)
        assertEquals("500 JPY", CheckoutQuotes.totalLine(jpy.quote!!))
        // The bare "$" symbol is documented as USD, and conflicts with a different explicit currency hint.
        assertEquals(1000, CheckoutCaptureParser.parseMoney("$10.00")!!.first)
        assertEquals("USD", CheckoutCaptureParser.parseMoney("$10.00")!!.second)
        assertNull(CheckoutCaptureParser.parseMoney("$10.00", "BRL"))
    }

    @Test fun ambiguousSingleSeparatorIsDecidedByCurrencyConvention() {
        // Dot-decimal default: "1.234" is ambiguous ("1.234" vs "1234"), while "1,234" is thousands.
        assertNull(CheckoutCaptureParser.parseMoney("1.234", "USD"))
        assertEquals(123400, CheckoutCaptureParser.parseMoney("1,234", "USD")!!.first)
        // Comma-decimal currencies: "1,234" is ambiguous, while "1.234" is thousands.
        assertNull(CheckoutCaptureParser.parseMoney("1,234", "BRL"))
        assertEquals(123400, CheckoutCaptureParser.parseMoney("1.234", "BRL")!!.first)
        // Zero-decimal currency keeps three-digit groups as thousands.
        assertEquals(1234, CheckoutCaptureParser.parseMoney("1,234", "JPY")!!.first)
        assertEquals(1234, CheckoutCaptureParser.parseMoney("1.234", "JPY")!!.first)
    }

    @Test fun itemCurrencyMismatchIsRejectedAndOfferPriceRecursionResolvesNestedPrices() {
        val items = listOf(
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "A").put("price", "10.00").put("priceCurrency", "USD")),
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "B").put("price", "20.00").put("priceCurrency", "BRL")),
        )
        val mismatch = order(merchant = "Shop", total = "30.00", currency = "BRL", items = items)
        assertEquals("quote_mismatch", CheckoutCapture.captured(mismatch, nowMs = 1_700_000_001_000L).error)

        val priceTextMismatch = order(merchant = "Shop", total = "30.00", currency = "BRL", items = listOf(
            JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "A").put("price", "$30.00")),
        ))
        assertEquals("quote_mismatch", CheckoutCapture.captured(priceTextMismatch, nowMs = 1_700_000_001_000L).error)

        // Offer nested under offers -> priceSpecification, and an Offer item whose price lives on the Offer node.
        val offerItem = JSONObject().put("item", JSONObject().put("@type", "Product").put("name", "Café")
            .put("offers", JSONObject().put("@type", "Offer")
                .put("priceSpecification", JSONObject().put("price", "129.90").put("priceCurrency", "BRL"))))
        val nested = order(merchant = "Loja X", total = "129.90", currency = "BRL", items = listOf(offerItem))
        val nestedResult = CheckoutCapture.captured(nested, nowMs = 1_700_000_001_000L)
        assertTrue(nestedResult.error, nestedResult.ok)
        assertEquals(listOf("Café"), nestedResult.quote!!.items)

        val offerNode = JSONObject().put("@type", "Offer")
            .put("priceSpecification", JSONObject().put("value", "50.00").put("currency", "BRL"))
            .put("item", JSONObject().put("@type", "Product").put("name", "Bolo"))
        val ld = JSONObject().put("@context", "https://schema.org").put("@type", "Order")
            .put("seller", JSONObject().put("@type", "Organization").put("name", "Loja X"))
            .put("totalPaymentDue", JSONObject().put("currency", "BRL").put("value", "50.00"))
            .put("itemListElement", JSONArray().put(offerNode))
        val offerOrder = JSONObject().put("origin", "https://shop.example").put("url", "https://shop.example/checkout")
            .put("capturedAt", 1_700_000_000_000L).put("jsonLd", ld.toString())
        val offerResult = CheckoutCapture.captured(offerOrder, nowMs = 1_700_000_001_000L)
        assertTrue(offerResult.error, offerResult.ok)
        assertEquals(listOf("Bolo"), offerResult.quote!!.items)

        // Zero total remains rejected gracefully with no quote.
        val zero = order(total = "0.000", currency = "BHD")
        val zeroResult = CheckoutCapture.captured(zero, nowMs = 1_700_000_001_000L)
        assertFalse(zeroResult.ok)
        assertEquals("quote_unsupported", zeroResult.error)
        assertNull(zeroResult.quote)
    }

    @Test fun canonicalStructuredAndVisibleTextsShapeIsParsedAndCrossChecked() {
        val items = JSONArray()
            .put(JSONObject().put("name", "Café").put("price", "R$ 1.000,00"))
            .put(JSONObject().put("name", "Bolo").put("price", "R$ 234,56").put("quantity", 1))
        val structured = JSONObject()
            .put("merchant", "Loja X")
            .put("totalText", "R$ 1.234,56")
            .put("currency", "BRL")
            .put("items", items)
        val raw = JSONObject()
            .put("url", "https://loja.example/checkout")
            .put("origin", "https://loja.example")
            .put("capturedAt", 1_700_000_000_000L)
            .put("title", "Checkout")
            .put("siteName", "Loja X")
            .put("structured", structured)
            .put("visibleTexts", JSONArray().put("Subtotal R$ 1.000,00").put("Total R$ 1.234,56"))
        val parsed = CheckoutCapture.captured(raw, nowMs = 1_700_000_001_000L)
        assertTrue(parsed.error, parsed.ok)
        assertEquals("Loja X", parsed.quote!!.merchant)
        assertEquals(123456, parsed.quote!!.totalCents)
        assertEquals("BRL", parsed.quote!!.currency)
        assertEquals(listOf("Café", "Bolo"), parsed.quote!!.items)
        assertEquals("https://loja.example", parsed.origin)

        val visibleConflict = JSONObject()
            .put("url", "https://loja.example/checkout")
            .put("origin", "https://loja.example")
            .put("capturedAt", 1_700_000_000_000L)
            .put("structured", JSONObject(structured.toString()))
            .put("visibleTexts", JSONArray().put("Total R$ 999,00"))
        val mismatch = CheckoutCapture.captured(visibleConflict, nowMs = 1_700_000_001_000L)
        assertFalse(mismatch.ok)
        assertEquals("quote_mismatch", mismatch.error)
        assertNull(mismatch.quote)
    }
}
