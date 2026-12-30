package com.past9.phoneaos

import com.past9.phoneaos.checkout.CheckoutPageQuotes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckoutPageCaptureTest {
    @Test fun jsonLdOrderTotalMerchantCurrencyAndItemsAreParsedOutsideTheModel() {
        val raw = JSONObject()
            .put("url", "https://shop.example/checkout")
            .put("title", "Checkout | Loja X")
            .put("jsonLd", """
                [{"@type":"Order","seller":{"@type":"Organization","name":"Loja X"},
                  "totalPaymentDue":{"@type":"MonetaryAmount","value":"129.90","currency":"BRL"},
                  "itemListElement":[{"item":{"name":"Café"}},{"item":{"name":"Bolo"}}]}]
            """.trimIndent())
        val parsed = CheckoutPageQuotes.parseCaptured(raw)
        val q = parsed.quote
        assertTrue(parsed.error, q != null)
        assertEquals("Loja X", q!!.merchant)
        assertEquals(12990, q.totalCents)
        assertEquals("BRL", q.currency)
        assertEquals(listOf("Café", "Bolo"), q.items)
    }

    @Test fun pageTextCandidatesParseCurrencyAndCommaDecimalTotals() {
        val raw = JSONObject()
            .put("url", "https://shop.example/cart")
            .put("title", "Sacola - Loja X")
            .put("merchant", "Loja X")
            .put("totalCandidates", org.json.JSONArray().put("Subtotal R$ 100,00").put("Total R$ 1.299,90"))
            .put("itemCandidates", org.json.JSONArray().put("Café").put("Bolo").put("Café"))
        val parsed = CheckoutPageQuotes.parseCaptured(raw)
        val q = parsed.quote
        assertTrue(parsed.error, q != null)
        assertEquals(129990, q!!.totalCents)
        assertEquals("BRL", q.currency)
        assertEquals(listOf("Café", "Bolo"), q.items)
    }

    @Test fun pageWithoutTotalOrCurrencyFailsClosedWithNoQuote() {
        val noTotal = JSONObject().put("url", "https://shop.example/cart").put("merchant", "Loja X").put("totalCandidates", org.json.JSONArray().put("Frete grátis"))
        assertNull(CheckoutPageQuotes.parseCaptured(noTotal).quote)
        assertTrue(CheckoutPageQuotes.parseCaptured(noTotal).error!!.startsWith("no_page_quote"))
        val noCurrency = JSONObject().put("url", "https://shop.example/cart").put("merchant", "Loja X").put("totalCandidates", org.json.JSONArray().put("Total: 129.90"))
        // Plain "$" is not assumed when the page has no currency marker and no 3-letter code? It detects none -> fail closed.
        assertNull(CheckoutPageQuotes.parseCaptured(noCurrency).quote)
        val meta = JSONObject().put("url", "https://shop.example/cart").put("merchant", "Loja X").put("amount", "12.90").put("currency", "USD")
        assertEquals(1290, CheckoutPageQuotes.parseCaptured(meta).quote!!.totalCents)
    }
}
