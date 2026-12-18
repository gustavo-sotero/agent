package com.past9.phoneaos.checkout

import android.content.Context
import com.past9.phoneaos.browser.BrowserService
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/** Captures the checkout quote from the live browser page, outside the model. */
interface CheckoutPageBridge {
    suspend fun capture(): CheckoutFlow.Quote?
}

/** Production bridge over the agent's own WebView: reads the current page only, never tool arguments. */
class BrowserCheckoutPageBridge(private val context: Context, private val owner: String = "main") : CheckoutPageBridge {
    override suspend fun capture(): CheckoutFlow.Quote? = runCatching {
        val engine = BrowserService.await(context, owner)
        val raw = engine.js(CAPTURE_SCRIPT)
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@runCatching null
        CheckoutPageQuotes.parseCaptured(obj).quote
    }.getOrNull()

    companion object {
        /** Reads quote-relevant page metadata/text only; bounded fields, no form values and no page scripts. */
        internal val CAPTURE_SCRIPT = """
            (function(){
              function clean(s){return String(s||'').replace(/\s+/g,' ').trim().slice(0,200)}
              var out={url:location.href,title:clean(document.title),merchant:'',currency:'',amount:'',totalCandidates:[],itemCandidates:[],jsonLd:''};
              try{var m=document.querySelector('meta[property="og:site_name"]');if(m)out.merchant=clean(m.getAttribute('content'));}catch(e){}
              try{var mp=document.querySelector('meta[property="product:price:amount"]');if(mp)out.amount=clean(mp.getAttribute('content'));}catch(e){}
              try{var mc=document.querySelector('meta[property="product:price:currency"]');if(mc)out.currency=clean(mc.getAttribute('content'));}catch(e){}
              try{var ld=[];document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s){if(ld.length<5&&(s.textContent||'').length<12000){try{ld.push(JSON.parse(s.textContent));}catch(e){}}});out.jsonLd=JSON.stringify(ld).slice(0,12000);}catch(e){}
              try{
                var totalSel='[data-checkout-total],[data-order-total],[data-total],[itemprop="price"],[class*="grand-total" i],[class*="order-total" i],[class*="total-price" i],[class*="total" i],[id*="total" i]';
                var seen={},n=0;
                document.querySelectorAll(totalSel).forEach(function(el){if(n>=12)return;var t=clean(el.innerText||el.getAttribute('content')||el.getAttribute('data-total')||el.getAttribute('aria-label'));if(t&&!seen[t]){seen[t]=1;out.totalCandidates.push(t.slice(0,160));n++;}});
                var isel='[data-item-name],[itemprop="name"],[class*="line-item" i],[class*="cart-item" i],[class*="order-item" i],[class*="product-name" i]';
                var seenI={},ni=0;
                document.querySelectorAll(isel).forEach(function(el){if(ni>=30)return;var t=clean(el.innerText||el.getAttribute('content'));if(t&&t.length<=150&&!seenI[t]){seenI[t]=1;out.itemCandidates.push(t);ni++;}});
              }catch(e){}
              return out;
            })()
        """.trimIndent()
    }
}

/** Pure parser for the captured page object; used by the browser bridge and JVM tests. */
object CheckoutPageQuotes {
    data class Captured(val quote: CheckoutFlow.Quote?, val error: String? = null)

    fun parseCaptured(raw: JSONObject): Captured {
        val out = Candidate()
        val ld = raw.optString("jsonLd").takeIf { it.isNotBlank() }?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }
        if (ld != null) walkLd(ld, out)
        val merchant = out.merchant.ifBlank { raw.optString("merchant") }.ifBlank { raw.optString("title") }
            .trim().take(200)
        val currency = normalizeCurrency(out.currency.ifBlank { raw.optString("currency") })
        var amount = out.amount.ifBlank { raw.optString("amount") }
        val allCandidates = strings(raw.optJSONArray("totalCandidates"))
        val totalCandidates = allCandidates.filterNot {
            Regex("(?i)(subtotal|sub-total|shipping|frete|tax|imposto|desconto|discount)").containsMatchIn(it)
        }.ifEmpty { allCandidates }
        if (amount.isBlank()) amount = totalCandidates.firstNotNullOfOrNull { parseAmount(it)?.first } ?: ""
        var parsedCurrency = out.currency.ifBlank { raw.optString("currency") }.takeIf { normalizeCurrency(it).isNotBlank() }?.let(::normalizeCurrency).orEmpty()
        var cents = parseAmount(amount)?.second
        if (cents == null) {
            for (c in totalCandidates) {
                val p = parseAmount(c) ?: continue
                cents = p.second
                if (parsedCurrency.isBlank()) parsedCurrency = p.first
                if (amount.isBlank()) amount = c
                break
            }
        }
        if (parsedCurrency.isBlank()) parsedCurrency = currency
        if (parsedCurrency.isBlank()) parsedCurrency = detectCurrency(amount.ifBlank { totalCandidates.joinToString(" ") })
        if (merchant.isBlank()) return Captured(null, "no_page_quote: merchant not found on the checkout page.")
        if (cents == null || cents <= 0) return Captured(null, "no_page_quote: total not found on the checkout page.")
        val cur = normalizeCurrency(parsedCurrency)
        if (cur.length != 3) return Captured(null, "no_page_quote: currency not found on the checkout page.")
        val items = (out.items + strings(raw.optJSONArray("itemCandidates")))
            .map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.distinct().take(40)
        return Captured(CheckoutFlow.Quote(merchant, cents, cur, items))
    }

    private class Candidate {
        var merchant = ""
        var currency = ""
        var amount = ""
        val items = mutableListOf<String>()
    }

    private fun walkLd(node: Any?, out: Candidate) {
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) walkLd(node.opt(i), out)
            is JSONObject -> {
                val type = node.optString("@type")
                if (node.has("seller") || node.has("merchant")) {
                    val s = node.optJSONObject("seller") ?: node.optJSONObject("merchant")
                    if (s != null) out.merchant = out.merchant.ifBlank { s.optString("name") }
                }
                if (type.contains("Organization", true) || type.contains("Store", true)) {
                    out.merchant = out.merchant.ifBlank { node.optString("name") }
                }
                // Prefer explicit order/checkout totals over individual product prices.
                val totalKeys = listOf("totalPaymentDue", "paymentDue", "total", "grandTotal", "amount") +
                    if (type.contains("Monetary", true) || node.has("currency") || node.has("priceCurrency")) listOf("value") else emptyList()
                for (k in totalKeys) {
                    val v = node.opt(k)
                    if (v != null && v !is JSONObject && v !is JSONArray) {
                        val text = v.toString()
                        val p = parseAmount(text)
                        if (p != null && (out.amount.isBlank() || k == "totalPaymentDue" || k == "total")) {
                            out.amount = text
                            if (p.first.isNotBlank()) out.currency = p.first
                        }
                    }
                }
                for (k in listOf("priceCurrency", "currency")) {
                    val c = normalizeCurrency(node.optString(k))
                    if (c.isNotBlank()) out.currency = c
                }
                val price = node.opt("price")
                if (price != null && !price.toString().startsWith("{") && out.amount.isBlank()) {
                    out.amount = price.toString()
                    if (out.currency.isBlank()) parseAmount(price.toString())?.first?.let { out.currency = it }
                }
                val list = node.optJSONArray("itemListElement") ?: node.optJSONArray("orderedItem")
                if (list != null) for (i in 0 until list.length()) {
                    val el = list.opt(i)
                    val item = (el as? JSONObject)?.optJSONObject("item") ?: (el as? JSONObject)
                    val name = (item as? JSONObject)?.optString("name") ?: item?.toString().orEmpty()
                    if (name.isNotBlank() && out.items.size < 40) out.items += name
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "itemListElement" || k == "orderedItem") continue
                    val v = node.opt(k)
                    if (v is JSONObject || v is JSONArray) walkLd(v, out)
                }
            }
        }
    }

    private fun strings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
    }

    private fun normalizeCurrency(raw: String): String {
        val s = raw.trim().uppercase(Locale.US)
        if (s.matches(Regex("^[A-Z]{3}$"))) return s
        return when (s) {
            "R$" -> "BRL"
            "€", "EUR" -> "EUR"
            "£", "GBP" -> "GBP"
            "$", "US$", "USD" -> "USD"
            else -> ""
        }
    }

    private fun detectCurrency(text: String): String {
        val t = text.uppercase(Locale.US)
        val code = Regex("\\b(BRL|USD|EUR|GBP|ARS|MXN|CAD|AUD|JPY|CHF)\\b").find(t)?.groupValues?.get(1)
        if (code != null) return code
        if (t.contains("R$")) return "BRL"
        if (t.contains("€")) return "EUR"
        if (t.contains("£")) return "GBP"
        if (t.contains("$")) return "USD"
        return ""
    }

    /** Parses the first money amount in text, returning detected currency and integer minor units. */
    internal fun parseAmount(text: String): Pair<String, Int>? {
        val s = text.trim()
        val cur = detectCurrency(s)
        val m = Regex("(\\d{1,3}(?:[.,\\s]\\d{3})*(?:[.,]\\d{2})?|\\d+(?:[.,]\\d{2})?)").find(s) ?: return null
        var num = m.groupValues[1].replace(" ", "")
        // Last separator with exactly two trailing digits is decimal; otherwise separators are thousands.
        val lastSep = num.indexOfLast { it == '.' || it == ',' }
        val decimal = if (lastSep >= 0 && num.length - lastSep - 1 == 2) {
            val intPart = num.substring(0, lastSep).filter { it.isDigit() }
            val frac = num.substring(lastSep + 1)
            val cents = (intPart.ifEmpty { "0" }.toLongOrNull() ?: return null) * 100 + (frac.toIntOrNull() ?: return null)
            cents
        } else {
            val digits = num.filter { it.isDigit() }
            (digits.toLongOrNull() ?: return null) * 100
        }
        if (decimal <= 0 || decimal > Int.MAX_VALUE) return null
        return cur to decimal.toInt()
    }
}
