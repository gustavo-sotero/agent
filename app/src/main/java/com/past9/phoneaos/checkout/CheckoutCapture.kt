package com.past9.phoneaos.checkout

import android.content.Context
import com.past9.phoneaos.browser.BrowserService
import com.past9.phoneaos.server.RemoteBrowserBackend
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure, fixed, read-only checkout capture and strict quote parser. The model never supplies quote fields:
 * the page is read outside the model, parsed deterministically, hashed and bound to the approval.
 */
object CheckoutCapture {
    /** Fix-approved alias for the pure parser entry point. */
    fun captured(page: JSONObject, nowMs: Long = System.currentTimeMillis()): CheckoutCaptureResult =
        CheckoutCaptureParser.parse(page, nowMs)

    fun captured(page: String, nowMs: Long = System.currentTimeMillis()): CheckoutCaptureResult {
        val raw = runCatching { JSONObject(page) }.getOrElse {
            return CheckoutCaptureResult(false, error = "quote_unsupported", message = "captured page is not valid JSON")
        }
        return CheckoutCaptureParser.parse(raw, nowMs)
    }

    /** Read-only DOM capture. Never clicks, submits, focuses or reads form values. */
    val JS: String = """
        (function(){
          function clean(s){return String(s||'').replace(/\s+/g,' ').trim().slice(0,400)}
          function txt(el){return clean((el&&(el.innerText||el.textContent))||'')}
          function attr(el,name){try{return clean(el.getAttribute(name))}catch(e){return ''}}
          var out={origin:'',url:'',capturedAt:0,title:'',siteName:'',merchant:'',currency:'',amount:'',structured:null,visibleTexts:[],dataTotals:[],dataItems:[],totalCandidates:[],itemCandidates:[],jsonLd:''};
          try{out.origin=String(location.origin||'')}catch(e){}
          try{out.url=String(location.href||'')}catch(e){}
          try{out.capturedAt=Date.now()}catch(e){}
          try{out.title=clean(document.title)}catch(e){}
          try{var m=document.querySelector('meta[property="og:site_name"],meta[name="application-name"]');if(m)out.merchant=clean(m.getAttribute('content'))}catch(e){}
          try{var mp=document.querySelector('meta[property="product:price:amount"]');if(mp)out.amount=clean(mp.getAttribute('content'))}catch(e){}
          try{var mc=document.querySelector('meta[property="product:price:currency"]');if(mc)out.currency=clean(mc.getAttribute('content'))}catch(e){}
          try{
            var ld=[];
            document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s){
              if(ld.length>=5)return;
              var body=(s.textContent||'');
              if(body.length>0&&body.length<20000){try{ld.push(JSON.stringify(JSON.parse(body)))}catch(e){}}
            });
            var kept=[];
            for(var i=0;i<ld.length;i++){
              var next='['+kept.concat([ld[i]]).join(',')+']';
              if(next.length<=30000)kept.push(ld[i]);
            }
            out.jsonLd='['+kept.join(',')+']';
          }catch(e){}
          try{
            var dt=[];
            document.querySelectorAll('[data-checkout-total],[data-order-total]').forEach(function(el){
              if(dt.length>=12)return;
              var t=attr(el,'data-total')||txt(el)||attr(el,'content')||attr(el,'aria-label');
              if(t)dt.push({text:t.slice(0,160),currency:attr(el,'data-currency')||attr(el,'currency')});
            });
            out.dataTotals=dt;
          }catch(e){}
          try{
            var di=[];
            document.querySelectorAll('[data-checkout-item]').forEach(function(el){
              if(di.length>=60)return;
              var name=attr(el,'data-item-name')||attr(el,'data-name')||txt(el);
              var price=attr(el,'data-price')||attr(el,'data-item-price');
              if(!price){var pe=el.querySelector('[data-price],[data-item-price]');if(pe)price=attr(pe,'data-price')||attr(pe,'data-item-price')||txt(pe)}
              var qty=attr(el,'data-quantity');var cur=attr(el,'data-currency')||attr(el,'currency');
              if(name||price)di.push({name:name.slice(0,150),price:price.slice(0,80),quantity:qty,currency:cur});
            });
            out.dataItems=di;
          }catch(e){}
          try{
            var sel='[data-checkout-total],[data-order-total],[data-total],[itemprop="price"],[class*="grand-total" i],[class*="order-total" i],[class*="total-price" i],[class*="total" i],[id*="total" i]';
            var seen={},n=0;
            document.querySelectorAll(sel).forEach(function(el){
              if(n>=16)return;
              if(el.closest&&el.closest('[data-checkout-total],[data-order-total]'))return;
              var t=txt(el)||attr(el,'content')||attr(el,'data-total')||attr(el,'aria-label');
              if(t&&!seen[t]){seen[t]=1;out.totalCandidates.push({text:t.slice(0,160),currency:attr(el,'data-currency')||attr(el,'currency')});n++}
            });
          }catch(e){}
          try{
            var isel='[data-item-name],[itemprop="name"],[class*="line-item" i],[class*="cart-item" i],[class*="order-item" i],[class*="product-name" i]';
            var seenI={},ni=0;
            document.querySelectorAll(isel).forEach(function(el){
              if(ni>=60)return;
              if(el.closest&&el.closest('[data-checkout-item]'))return;
              var t=attr(el,'data-item-name')||txt(el)||attr(el,'content');
              if(t&&t.length<=150&&!seenI[t]){seenI[t]=1;out.itemCandidates.push(t.slice(0,150));ni++}
            });
          }catch(e){}
          try{
            out.siteName=out.merchant||out.title;
            out.visibleTexts=out.totalCandidates.map(function(x){return x.text}).slice(0,16);
            var mappedItems=out.dataItems.map(function(x){return {name:x.name,price:x.price,quantity:x.quantity,currency:x.currency}});
            if(out.dataTotals.length===1){
              out.structured={merchant:out.merchant,totalText:out.dataTotals[0].text,currency:out.dataTotals[0].currency||out.currency,items:mappedItems};
            }else if(out.merchant||out.currency||mappedItems.length>0){
              out.structured={merchant:out.merchant,currency:out.currency,items:mappedItems};
            }
          }catch(e){}
          return JSON.stringify(out);
        })()
    """.trimIndent()
}

data class CheckoutCaptureResult(
    val ok: Boolean,
    val quote: CheckoutFlow.Quote? = null,
    val origin: String = "",
    val pageUrl: String = "",
    val capturedAt: Long = 0L,
    val domHash: String = "",
    val error: String? = null,
    val message: String? = null,
) {
    fun errorJson(id: String = ""): JSONObject = JSONObject().put("ok", false).put("error", error ?: "quote_not_found")
        .put("message", message ?: "no checkout quote captured").put("canAutoSubmitPayment", false)
        .also { if (id.isNotBlank()) it.put("id", id) }
}

interface CheckoutCaptureSource {
    suspend fun capture(): JSONObject?

    /** Capture for a specific agent browser owner (helpers/branches have their own WebView); defaults to [capture]. */
    suspend fun captureFor(owner: String): JSONObject? = capture()
}

object NoCheckoutCapture : CheckoutCaptureSource {
    override suspend fun capture(): JSONObject? = null
}

/**
 * Production local capture from the agent's own WebView using evalRaw of the fixed read-only script.
 * The native browser URL and capture time are attached by Kotlin (not the page) so the parser can cross-check
 * page-claimed provenance against the trusted local WebView.
 */
class LocalCheckoutCapture(
    private val context: Context,
    private val owner: String = "main",
) : CheckoutCaptureSource {
    override suspend fun capture(): JSONObject? = captureFor(owner)

    override suspend fun captureFor(owner: String): JSONObject? = runCatching {
        val engine = BrowserService.await(context, owner.ifBlank { "main" })
        val nativeAt = System.currentTimeMillis()
        val nativeUrl = runCatching { engine.page.value.url }.getOrNull().orEmpty()
        val raw = engine.evalRaw(CheckoutCapture.JS)?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null" || raw == "timeout") return@runCatching null
        decodePage(raw)?.also { page ->
            if (nativeUrl.isNotBlank()) page.put("nativeUrl", nativeUrl)
            page.put("nativeCapturedAt", nativeAt)
        }
    }.getOrNull()

    private fun decodePage(raw: String): JSONObject? {
        val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
        return when (decoded) {
            is JSONObject -> decoded
            is String -> runCatching { JSONObject(decoded) }.getOrNull()
            else -> runCatching { JSONObject(raw) }.getOrNull()
        }
    }
}

/** Remote capture: one fixed server script action, never model-provided script or quote fields. */
class RemoteCheckoutCapture(private val backend: RemoteBrowserBackend) : CheckoutCaptureSource {
    override suspend fun capture(): JSONObject? = backend.captureCheckout()
}

/**
 * Chooses the active remote server page when the remote-browser flag is on and a remote session is live,
 * otherwise the local phone WebView. Shared session state lives in [RemoteBrowserBackend] so any wired
 * backend (browser_open, server tools, screen) is visible here.
 */
class RoutedCheckoutCapture(
    private val local: CheckoutCaptureSource,
    private val remote: CheckoutCaptureSource?,
    private val remoteActive: () -> Boolean,
) : CheckoutCaptureSource {
    override suspend fun capture(): JSONObject? {
        val useRemote = remote != null && runCatching { remoteActive() }.getOrDefault(false)
        return if (useRemote) remote!!.capture() else local.capture()
    }

    override suspend fun captureFor(owner: String): JSONObject? {
        val useRemote = remote != null && runCatching { remoteActive() }.getOrDefault(false)
        return if (useRemote) remote!!.captureFor(owner) else local.captureFor(owner)
    }
}

/** Test/fake capture returning the provided raw page fixture. */
class FakeCheckoutCapture(private var page: JSONObject? = null) : CheckoutCaptureSource {
    var captures: Int = 0
        private set
    var onCapture: (() -> JSONObject?)? = null
    override suspend fun capture(): JSONObject? {
        captures++
        return onCapture?.invoke() ?: page
    }
    fun setPage(page: JSONObject?) { this.page = page }
}

object CheckoutCaptureParser {
    /** Earliest plausible capture timestamp (2000-01-01T00:00:00Z); older values are treated as absurd. */
    private const val MIN_CAPTURE_MS = 946_684_800_000L
    /** Allowed clock skew between the page timestamp and native/reference time. */
    private const val MAX_CAPTURE_SKEW_MS = 5 * 60_000L
    private const val CURRENCY_CODES = "BRL|USD|EUR|GBP|ARS|MXN|CAD|AUD|JPY|CHF|CNY|INR|KRW|VND|CLP|ISK|BHD|JOD|KWD|OMR|TND"
    private val EXCLUDED_TOTAL = Regex("(?i)\\b(subtotal|sub-total|shipping|frete|tax|imposto|desconto|discount|tip|gorjeta|savings|economia)\\b")

    data class ItemCandidate(val name: String, val priceRaw: String? = null, val currencyRaw: String? = null, val quantity: String? = null)

    private data class QuoteCandidate(
        var amountRaw: String = "",
        var currencyRaw: String = "",
        var merchant: String = "",
        val items: MutableList<ItemCandidate> = mutableListOf(),
        var source: String = "visible",
    )

    private data class ParsedTotal(val cents: Int, val currency: String)

    fun parse(raw: JSONObject, nowMs: Long = System.currentTimeMillis()): CheckoutCaptureResult {
        val pageUrl = raw.optString("pageUrl").ifBlank { raw.optString("url") }.trim().take(4000)
        val claimedOrigin = raw.optString("origin").trim()
        val pageOrigin = originOf(pageUrl)
        val nativeUrl = raw.optString("nativeUrl").trim()
        val nativeOrigin = if (nativeUrl.isNotBlank()) originOf(nativeUrl) else ""
        val origin = normalizeOrigin(claimedOrigin).ifBlank { pageOrigin.ifBlank { nativeOrigin } }
        val capturedAtRaw = raw.optLong("capturedAt", 0L)
        val capturedAt = if (capturedAtRaw > 0L) capturedAtRaw else nowMs
        val domHash = sha256(canonicalJson(raw))

        fun fail(code: String, message: String): CheckoutCaptureResult =
            CheckoutCaptureResult(false, null, origin, pageUrl, capturedAt, domHash, code, message)

        // Provenance checks: the page script reports location.origin/href and Date.now(); validate them
        // instead of trusting them. Provenance is required: no URL/origin means no quote.
        if (pageUrl.isBlank()) return fail("quote_unsupported", "captured page URL is missing")
        if (pageOrigin.isBlank()) return fail("quote_unsupported", "captured page URL must be an http(s) URL")
        if (origin.isBlank()) return fail("quote_unsupported", "captured page origin is missing")
        if (claimedOrigin.isNotBlank() && normalizeOrigin(claimedOrigin).isBlank()) {
            return fail("quote_unsupported", "captured origin is not a valid http(s) origin")
        }
        if (claimedOrigin.isNotBlank() && normalizeOrigin(claimedOrigin) != pageOrigin) {
            return fail("quote_mismatch", "captured page origin does not match the page URL origin")
        }
        if (nativeUrl.isNotBlank()) {
            if (nativeOrigin.isBlank()) return fail("quote_unsupported", "native browser URL is not an http(s) URL")
            if (origin != nativeOrigin) {
                return fail("quote_mismatch", "captured origin does not match the native browser URL")
            }
            if (claimedOrigin.isNotBlank() && normalizeOrigin(claimedOrigin) != nativeOrigin) {
                return fail("quote_mismatch", "captured origin does not match the native browser URL")
            }
            if (pageOrigin != nativeOrigin) {
                return fail("quote_mismatch", "captured page URL origin does not match the native browser URL")
            }
        }
        if (capturedAtRaw > 0L) {
            if (capturedAtRaw < MIN_CAPTURE_MS) return fail("quote_unsupported", "captured timestamp is implausible")
            if (nowMs > 0L && capturedAtRaw > nowMs + MAX_CAPTURE_SKEW_MS) {
                return fail("quote_unsupported", "captured timestamp is in the future")
            }
            val nativeAt = raw.optLong("nativeCapturedAt", 0L)
            if (nativeAt > 0L && kotlin.math.abs(capturedAtRaw - nativeAt) > MAX_CAPTURE_SKEW_MS) {
                return fail("quote_mismatch", "captured timestamp does not match the native capture time")
            }
        }

        val structured = mutableListOf<QuoteCandidate>()
        val rawLd = raw.opt("jsonLd")
        val ldNode: Any? = when (rawLd) {
            is JSONObject, is JSONArray -> rawLd
            is String -> rawLd.takeIf { it.isNotBlank() }?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }
            else -> null
        }
        if (ldNode != null) walkStructured(ldNode, structured, "jsonld")

        var rawCurrency = raw.optString("currency").trim()
        var rawMerchant = raw.optString("merchant").ifBlank { raw.optString("siteName") }.trim()

        // Canonical contract shape §5.4: structured {merchant,totalText,currency,items} plus visibleTexts.
        val planStructured = raw.optJSONObject("structured")
        if (planStructured != null) {
            val sMerchant = firstNonBlank(
                planStructured.opt("merchant"),
                planStructured.opt("seller"),
                planStructured.opt("provider"),
                planStructured.opt("brand"),
            )
            val sCurrencyRaw = planStructured.optString("currency").ifBlank { planStructured.optString("priceCurrency") }.trim()
            if (rawCurrency.isBlank()) rawCurrency = sCurrencyRaw
            if (rawMerchant.isBlank()) rawMerchant = sMerchant
            val totalValue = planStructured.opt("totalText")
                ?: planStructured.opt("total")
                ?: planStructured.opt("amount")
                ?: planStructured.opt("price")
                ?: planStructured.opt("totalPrice")
            var sTotal = when (totalValue) {
                is String -> totalValue.trim()
                is Number -> totalValue.toString()
                is JSONObject -> resolveOfferPrice(totalValue)?.first.orEmpty().trim()
                else -> ""
            }
            var sCurrency = sCurrencyRaw
            if (sCurrency.isBlank() && totalValue is JSONObject) sCurrency = resolveOfferPrice(totalValue)?.second.orEmpty()
            val rawItems = planStructured.opt("items")
            val sItems = when (rawItems) {
                is JSONArray -> parseStructuredItems(rawItems)
                is JSONObject -> parseStructuredItems(JSONArray().put(rawItems))
                else -> emptyList()
            }
            if (sTotal.isNotBlank()) {
                structured += QuoteCandidate(sTotal, sCurrency, sMerchant, sItems.toMutableList(), "structured")
            }
        }

        val dataCandidates = mutableListOf<QuoteCandidate>()
        collectDataTotals(raw.opt("dataCheckoutTotal"), dataCandidates, rawCurrency)
        collectDataTotals(raw.opt("dataCheckoutTotals"), dataCandidates, rawCurrency)
        collectDataTotals(raw.opt("dataTotals"), dataCandidates, rawCurrency)
        raw.optString("dataCheckoutTotal").takeIf { it.isNotBlank() && raw.opt("dataCheckoutTotal") is String }?.let {
            dataCandidates += QuoteCandidate(amountRaw = it, currencyRaw = rawCurrency, source = "data")
        }

        val visibleCandidates = mutableListOf<QuoteCandidate>()
        collectVisibleTotals(raw.optJSONArray("totalCandidates"), visibleCandidates, rawCurrency)
        collectVisibleTotals(raw.optJSONArray("visibleTexts"), visibleCandidates, rawCurrency)
        val metaAmount = raw.optString("amount").trim()
        if (metaAmount.isNotBlank()) visibleCandidates += QuoteCandidate(amountRaw = metaAmount, currencyRaw = rawCurrency.ifBlank { raw.optString("currency") }, source = "visible")

        // Parse all structured candidates first; any disagreement is a mismatch.
        val structuredParsed = mutableListOf<Triple<QuoteCandidate, ParsedTotal, String>>()
        for (c in structured) {
            val cur = normalizeCurrency(c.currencyRaw.ifBlank { rawCurrency })
            val parsed = parseMoney(c.amountRaw, cur.ifBlank { null }) ?: return fail("quote_unsupported", "structured quote total or currency is not supported")
            val currency = normalizeCurrency(parsed.second.ifBlank { cur })
            if (!isCurrency(currency)) return fail("quote_unsupported", "structured quote currency must be a 3-letter code")
            val merchant = c.merchant.trim().ifBlank { rawMerchant }
            structuredParsed += Triple(c, ParsedTotal(parsed.first, currency), merchant)
        }
        if (structuredParsed.isNotEmpty()) {
            val first = structuredParsed.first().second
            val firstMerchant = structuredParsed.first().third
            if (structuredParsed.any { it.second != first || it.third.trim().lowercase() != firstMerchant.trim().lowercase() }) {
                return fail("quote_mismatch", "structured quote candidates disagree on merchant, total or currency")
            }
        }

        // Data-attribute candidates: any disagreement among them is ambiguous.
        val dataParsed = mutableListOf<Triple<QuoteCandidate, ParsedTotal, String>>()
        for (c in dataCandidates) {
            val cur = normalizeCurrency(c.currencyRaw.ifBlank { rawCurrency })
            val p = parseMoney(c.amountRaw, cur.ifBlank { null }) ?: return fail("quote_ambiguous", "data-checkout-total is ambiguous or malformed")
            val currency = normalizeCurrency(p.second.ifBlank { cur })
            if (!isCurrency(currency)) return fail("quote_unsupported", "currency must be a 3-letter code")
            dataParsed += Triple(c, ParsedTotal(p.first, currency), rawMerchant)
        }
        val dataTotal = distinctTotal(dataParsed.map { it.second })
        if (dataTotal == null && dataParsed.isNotEmpty()) return fail("quote_ambiguous", "multiple data-checkout-total values disagree")

        // Visible candidates: drop known non-total labels; malformed numeric text is unsupported, disagreement ambiguous.
        val visibleParsed = mutableListOf<ParsedTotal>()
        for (c in visibleCandidates) {
            val text = c.amountRaw.trim()
            if (text.isEmpty()) continue
            if (EXCLUDED_TOTAL.containsMatchIn(text)) continue
            val cur = normalizeCurrency(c.currencyRaw.ifBlank { rawCurrency })
            val p = parseMoney(text, cur.ifBlank { null })
            if (p == null) {
                if (Regex("\\d").containsMatchIn(text)) return fail("quote_ambiguous", "visible total amount is malformed or uses ambiguous separators")
                continue
            }
            val currency = normalizeCurrency(p.second.ifBlank { cur })
            visibleParsed += ParsedTotal(p.first, currency)
        }
        // Several different visible amounts without any one reliable currency are ambiguous, not unsupported.
        if (visibleParsed.map { it.cents }.distinct().size > 1) {
            return fail("quote_ambiguous", "multiple visible total candidates disagree")
        }
        if (visibleParsed.any { !isCurrency(it.currency) }) {
            return fail("quote_unsupported", "visible total currency must be a 3-letter code")
        }
        val visibleTotal = distinctTotal(visibleParsed)
        if (visibleTotal == null && visibleParsed.isNotEmpty()) return fail("quote_ambiguous", "multiple visible total candidates disagree")

        val structuredQuote = structuredParsed.firstOrNull()
        val structuredTotal = structuredQuote?.second
        val chosen: ParsedTotal = structuredTotal ?: dataTotal ?: visibleTotal
            ?: return fail("quote_not_found", "no merchant total was found on the checkout page")

        if (structuredTotal != null && dataTotal != null && structuredTotal != dataTotal) {
            return fail("quote_mismatch", "structured total and data-checkout-total disagree")
        }
        if (structuredTotal != null && visibleTotal != null && structuredTotal != visibleTotal) {
            return fail("quote_mismatch", "structured total and visible total disagree")
        }
        if (structuredTotal == null && dataTotal != null && visibleTotal != null && dataTotal != visibleTotal) {
            return fail("quote_mismatch", "data-checkout-total and visible total disagree")
        }

        val merchant = (structuredQuote?.third ?: rawMerchant).trim()
        if (merchant.isBlank()) return fail("quote_not_found", "merchant was not found on the checkout page")
        if (merchant.length > 200) return fail("quote_unsupported", "merchant name exceeds 200 characters")

        val chosenCurrency = chosen.currency
        if (!isCurrency(chosenCurrency)) return fail("quote_unsupported", "currency must be a 3-letter code")
        if (chosen.cents <= 0) return fail("quote_unsupported", "total must be greater than zero")

        // Items: structured first, then data items, then visible names. Validate structured item sums strictly.
        val structuredItems = structuredQuote?.first?.items.orEmpty()
        val dataItems = parseDataItems(raw)
        val visibleItems = strings(raw.optJSONArray("itemCandidates"))
            .map { it.trim() }.filter { it.isNotEmpty() }

        val rawItemCount = when {
            structuredItems.isNotEmpty() -> structuredItems.size
            dataItems.isNotEmpty() -> dataItems.size
            else -> visibleItems.size
        }
        if (rawItemCount > 40) return fail("quote_unsupported", "checkout has more than 40 items")

        val pricedSets = listOf(structuredItems, dataItems).filter { list -> list.any { it.priceRaw?.isNotBlank() == true } }
        for (set in pricedSets) {
            var sum = 0L
            var anyPriced = false
            for (item in set) {
                val priceText = item.priceRaw?.trim().orEmpty()
                if (priceText.isEmpty()) continue
                val itemCurRaw = item.currencyRaw?.trim().orEmpty()
                val itemCur = if (itemCurRaw.isBlank()) chosenCurrency else normalizeCurrency(itemCurRaw)
                if (!isCurrency(itemCur)) return fail("quote_unsupported", "item currency must be a 3-letter code")
                if (itemCur != chosenCurrency) {
                    return fail("quote_mismatch", "item currency does not match the captured total currency")
                }
                val p = parseMoney(priceText, itemCur)
                if (p == null) {
                    val detected = normalizeCurrency(detectCurrency(priceText))
                    if (detected.isNotBlank() && detected != chosenCurrency) {
                        return fail("quote_mismatch", "item currency does not match the captured total currency")
                    }
                    return fail("quote_unsupported", "item price is not supported")
                }
                if (normalizeCurrency(p.second).ifBlank { itemCur } != chosenCurrency) {
                    return fail("quote_mismatch", "item currency does not match the captured total currency")
                }
                val qty = item.quantity?.trim()?.toIntOrNull()?.coerceIn(1, 999) ?: 1
                anyPriced = true
                sum += p.first.toLong() * qty
                if (sum > Int.MAX_VALUE) return fail("quote_unsupported", "item sum overflows")
            }
            if (anyPriced && sum != chosen.cents.toLong()) {
                return fail("quote_mismatch", "structured item prices do not add up to the captured total")
            }
        }

        val items = when {
            structuredItems.isNotEmpty() -> structuredItems.map { it.name.trim() }.filter { it.isNotEmpty() }
            dataItems.isNotEmpty() -> dataItems.map { it.name.trim() }.filter { it.isNotEmpty() }
            else -> visibleItems
        }.map { it.take(120) }
        if (items.size > 40) return fail("quote_unsupported", "checkout has more than 40 items")

        val quote = CheckoutFlow.Quote(
            merchant = merchant,
            totalCents = chosen.cents,
            currency = chosenCurrency,
            items = items.distinct(),
            origin = origin,
            pageUrl = pageUrl,
            capturedAt = capturedAt,
            domHash = domHash,
        )
        return CheckoutCaptureResult(true, quote, origin, pageUrl, capturedAt, domHash)
    }

    private fun collectDataTotals(node: Any?, out: MutableList<QuoteCandidate>, rawCurrency: String) {
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) collectDataTotals(node.opt(i), out, rawCurrency)
            is JSONObject -> {
                val text = node.optString("text").ifBlank { node.optString("value") }.ifBlank { node.optString("amount") }
                    .ifBlank { node.optString("total") }
                if (text.isNotBlank()) out += QuoteCandidate(
                    amountRaw = text,
                    currencyRaw = node.optString("currency").ifBlank { node.optString("priceCurrency").ifBlank { rawCurrency } },
                    source = "data",
                )
            }
            is String -> if (node.isNotBlank()) out += QuoteCandidate(amountRaw = node, currencyRaw = rawCurrency, source = "data")
        }
    }

    private fun collectVisibleTotals(arr: JSONArray?, out: MutableList<QuoteCandidate>, rawCurrency: String) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            when (val el = arr.opt(i)) {
                is JSONObject -> {
                    val text = el.optString("text").ifBlank { el.optString("value") }.ifBlank { el.optString("amount") }
                    if (text.isNotBlank()) out += QuoteCandidate(text, el.optString("currency").ifBlank { rawCurrency }, source = "visible")
                }
                is String -> if (el.isNotBlank()) out += QuoteCandidate(el, rawCurrency, source = "visible")
            }
        }
    }

    private fun firstNonBlank(vararg values: Any?): String {
        for (v in values) {
            val s = when (v) {
                is JSONObject -> v.optString("name").ifBlank { v.optString("text") }
                is String -> v
                else -> ""
            }.trim()
            if (s.isNotBlank()) return s
        }
        return ""
    }

    private fun parseStructuredItems(arr: JSONArray): List<ItemCandidate> {
        val out = mutableListOf<ItemCandidate>()
        for (i in 0 until arr.length()) {
            when (val el = arr.opt(i)) {
                is JSONObject -> {
                    val name = el.optString("name").ifBlank { el.optString("text") }.ifBlank { el.optString("title") }.trim()
                    val resolved = resolveOfferPrice(el)
                    val price = resolved?.first?.trim().orEmpty()
                    val currency = resolved?.second?.trim().orEmpty().ifBlank { el.optString("currency").trim() }
                    val qty = el.optString("quantity").ifBlank { el.optString("qty") }.trim()
                    if (name.isNotBlank() || price.isNotBlank()) {
                        out += ItemCandidate(name, price.ifBlank { null }, currency.ifBlank { null }, qty.ifBlank { null })
                    }
                }
                is String -> if (el.isNotBlank()) out += ItemCandidate(el.trim())
            }
        }
        return out
    }

    private fun parseDataItems(raw: JSONObject): List<ItemCandidate> {
        val out = mutableListOf<ItemCandidate>()
        fun collect(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                when (val el = arr.opt(i)) {
                    is JSONObject -> {
                        val name = el.optString("name").ifBlank { el.optString("text") }.ifBlank { el.optString("title") }.trim()
                        val price = el.optString("price").ifBlank { el.optString("amount") }.trim()
                        val qty = el.optString("quantity").ifBlank { el.optString("qty") }.trim()
                        if (name.isNotBlank() || price.isNotBlank()) out += ItemCandidate(name, price.ifBlank { null }, el.optString("currency").ifBlank { null }, qty.ifBlank { null })
                    }
                    is String -> if (el.isNotBlank()) out += ItemCandidate(el.trim())
                }
            }
        }
        collect(raw.optJSONArray("dataCheckoutItems"))
        collect(raw.optJSONArray("dataItems"))
        return out
    }

    private fun walkStructured(node: Any?, out: MutableList<QuoteCandidate>, source: String) {
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) walkStructured(node.opt(i), out, source)
            is JSONObject -> {
                val types = typeList(node.opt("@type"))
                val explicitTotal = node.has("totalPaymentDue") || node.has("paymentDue") || node.has("total") ||
                    node.has("grandTotal") || node.has("totalPrice") || node.has("totalAmount") ||
                    (node.has("amount") && (types.any { it in setOf("order", "invoice", "offer", "aggregateoffer", "ticket", "reservation") } || node.has("currency") || node.has("priceCurrency")))
                val totalKeys = listOf("totalPaymentDue", "paymentDue", "grandTotal", "totalPrice", "totalAmount", "total", "amount", "price")
                var totalRaw = ""
                var currencyRaw = ""
                for (key in totalKeys) {
                    if (!node.has(key)) continue
                    val v = node.opt(key)
                    if (v is JSONObject) {
                        val innerPrice = resolveOfferPrice(v)
                        if (innerPrice != null) {
                            totalRaw = innerPrice.first
                            currencyRaw = innerPrice.second
                            break
                        }
                    } else if (v != null && v !is JSONArray && v.toString().isNotBlank()) {
                        if (key == "price" && !explicitTotal && types.isNotEmpty() && types.none { it in setOf("product", "offer", "aggregateoffer", "order", "invoice", "ticket", "reservation") }) continue
                        totalRaw = v.toString()
                        break
                    }
                }
                if (currencyRaw.isBlank()) currencyRaw = node.optString("priceCurrency").ifBlank { node.optString("currency") }
                // A priceSpecification nested under this node supplies total/currency when absent.
                if (totalRaw.isBlank()) {
                    val spec = node.opt("priceSpecification")
                    if (spec != null) {
                        val fromSpec = resolveOfferPrice(spec)
                        if (fromSpec != null && fromSpec.first.isNotBlank()) {
                            totalRaw = fromSpec.first
                            if (currencyRaw.isBlank()) currencyRaw = fromSpec.second
                        }
                    }
                }
                var merchant = ""
                for (k in listOf("seller", "merchant", "provider", "brand")) {
                    val v = node.opt(k)
                    merchant = when (v) {
                        is JSONObject -> v.optString("name").trim()
                        is String -> v.trim()
                        else -> ""
                    }
                    if (merchant.isNotBlank()) break
                }
                if (merchant.isBlank() && (types.contains("organization") || types.contains("store") || types.contains("onlinestore") || types.contains("localbusiness"))) {
                    merchant = node.optString("name").trim()
                }
                val items = mutableListOf<ItemCandidate>()
                for (k in listOf("itemListElement", "orderedItem", "hasPart", "acceptedOffer")) {
                    val list = node.opt(k) ?: continue
                    val elements = if (list is JSONArray) list else JSONArray().put(list)
                    for (i in 0 until elements.length()) collectStructuredItem(elements.opt(i), items)
                }
                if (totalRaw.isNotBlank()) {
                    out += QuoteCandidate(totalRaw, currencyRaw, merchant, items, source)
                } else if (items.isNotEmpty() && types.any { it in setOf("order", "invoice") }) {
                    // An order without total but with item totals can still be summed only when every item has a price.
                    val priced = items.all { it.priceRaw?.isNotBlank() == true }
                    if (priced && items.isNotEmpty()) {
                        // Represent sum later by a synthetic raw total is not possible; leave to item-sum check via explicit total requirement.
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k in setOf(
                            "itemListElement", "orderedItem", "hasPart", "acceptedOffer",
                            "seller", "merchant", "provider", "brand", "priceSpecification",
                            "totalPaymentDue", "paymentDue", "grandTotal", "totalPrice", "totalAmount",
                            "total", "amount", "price", "priceCurrency", "currency",
                        )) continue
                    val v = node.opt(k)
                    if (v is JSONObject || v is JSONArray) walkStructured(v, out, source)
                }
            }
        }
    }

    /**
     * Resolves a price/currency from an Offer-like node, following nested `priceSpecification` and
     * `offers`/`offer` objects or arrays (bounded depth so a malformed cyclic structure cannot recurse forever).
     */
    private fun resolveOfferPrice(node: Any?, depth: Int = 0): Pair<String, String>? {
        if (depth > 5) return null
        return when (node) {
            is JSONArray -> {
                for (i in 0 until node.length()) resolveOfferPrice(node.opt(i), depth + 1)?.let { return it }
                null
            }
            is JSONObject -> {
                val currency = node.optString("priceCurrency").ifBlank { node.optString("currency") }
                val direct: Pair<String, String>? = when (val p = node.opt("price")) {
                    is JSONObject -> {
                        val inner = p.optString("value").ifBlank { p.optString("price") }.ifBlank { p.optString("amount") }
                        val innerCur = p.optString("currency").ifBlank { p.optString("priceCurrency") }
                        if (inner.isNotBlank()) inner.trim() to innerCur.ifBlank { currency } else null
                    }
                    is String -> p.trim().takeIf { it.isNotBlank() }?.let { it to currency }
                    is Number -> p.toString() to currency
                    else -> null
                }
                if (direct != null) return direct
                val spec = node.opt("priceSpecification")
                if (spec != null) {
                    resolveOfferPrice(spec, depth + 1)?.let { return it.first to it.second.ifBlank { currency } }
                }
                for (key in listOf("offers", "offer")) {
                    val child = node.opt(key) ?: continue
                    resolveOfferPrice(child, depth + 1)?.let { return it.first to it.second.ifBlank { currency } }
                }
                val value = node.optString("value").ifBlank { node.optString("amount") }
                if (value.isNotBlank()) value.trim() to currency else null
            }
            is String -> node.trim().takeIf { it.isNotBlank() }?.let { it to "" }
            is Number -> node.toString() to ""
            else -> null
        }
    }

    private fun collectStructuredItem(node: Any?, out: MutableList<ItemCandidate>) {
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) collectStructuredItem(node.opt(i), out)
            is JSONObject -> {
                val item = (node.opt("item") as? JSONObject) ?: node
                val name = item.optString("name").ifBlank { node.optString("name") }.trim()
                val resolved = resolveOfferPrice(item) ?: if (node !== item) resolveOfferPrice(node) else null
                val priceRaw = resolved?.first.orEmpty().trim()
                val currencyRaw = resolved?.second.orEmpty()
                if (name.isNotBlank() || priceRaw.isNotBlank()) {
                    val qty = item.optString("quantity").ifBlank { node.optString("quantity") }
                    out += ItemCandidate(name, priceRaw.ifBlank { null }, currencyRaw.ifBlank { null }, qty.ifBlank { null })
                }
            }
        }
    }

    private fun typeList(v: Any?): List<String> = when (v) {
        is JSONArray -> (0 until v.length()).map { v.optString(it).lowercase(Locale.US) }
        is String -> v.split(',', ' ').map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

    private fun distinctTotal(list: List<ParsedTotal>): ParsedTotal? {
        if (list.isEmpty()) return null
        val distinct = list.distinct()
        return if (distinct.size == 1) distinct.first() else null
    }

    private fun strings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            when (val v = arr.opt(i)) {
                is String -> out += v
                is JSONObject -> {
                    val s = v.optString("text").ifBlank { v.optString("name") }
                    if (s.isNotBlank()) out += s
                }
            }
        }
        return out
    }

    /**
     * Normalizes currency hints. Unambiguous symbols map to their ISO code (R$ BRL, € EUR, £ GBP, ¥ JPY);
     * a bare "$" is documented as USD (the dominant checkout default) and is rejected when it conflicts with
     * an explicit different currency hint.
     */
    fun normalizeCurrency(raw: String?): String {
        val s = raw?.trim()?.uppercase(Locale.US).orEmpty()
        if (s.matches(Regex("^[A-Z]{3}$"))) return s
        return when (s) {
            "R$", "BRL" -> "BRL"
            "€", "EUR" -> "EUR"
            "£", "GBP" -> "GBP"
            "$", "US$", "USD" -> "USD"
            "¥", "JPY" -> "JPY"
            else -> ""
        }
    }

    private fun isCurrency(s: String): Boolean = Regex("^[A-Z]{3}$").matches(s)

    private fun detectCurrency(text: String): String {
        val t = text.uppercase(Locale.US)
        val code = Regex("\\b($CURRENCY_CODES)\\b").find(t)?.groupValues?.get(1)
        if (code != null) return code
        if (t.contains("R$")) return "BRL"
        if (t.contains("€")) return "EUR"
        if (t.contains("£")) return "GBP"
        if (t.contains("¥")) return "JPY"
        if (t.contains("$")) return "USD"
        return ""
    }

    /**
     * Deterministic money parser returning minor units. Decimal/thousands conventions are decided by separators:
     * both '.' and ',' -> the last separator is decimal; one separator followed by exactly 3 digits is thousands;
     * 1-2 trailing digits is decimal; repeated same separators require 3-digit groups; zero-decimal currencies (JPY)
     * reject explicit decimals. Invalid/ambiguous formats return null.
     */
    fun parseMoney(text: String, currencyHint: String? = null): Pair<Int, String>? {
        var s = text.trim()
        if (s.isEmpty()) return null
        var currency = normalizeCurrency(currencyHint)
        val detected = detectCurrency(s)
        if (currency.isBlank()) currency = detected
        // Reject conflicting explicit currency in text vs hint.
        if (currencyHint != null && normalizeCurrency(currencyHint).isNotBlank() && detected.isNotBlank() &&
            normalizeCurrency(currencyHint) != detected) return null
        // Remove recognized currency tokens/symbols, whitespace and non-breaking spaces; keep sign/digits/separators.
        s = s.replace(Regex("(?i)\\b($CURRENCY_CODES)\\b"), " ")
            .replace("R$", " ").replace("US$", " ").replace("$", " ").replace("€", " ").replace("£", " ").replace("¥", " ")
            .replace("\u00A0", " ").replace(Regex("\\s+"), "")
            .trimEnd('.', ',')
        if (s.isEmpty()) return null
        // Visible labels such as "Total: $1,234.56" may leave a leading word after symbol stripping.
        s = s.trimStart { !it.isDigit() && it != '-' && it != '+' }
        if (s.isEmpty()) return null
        var negative = false
        if (s.startsWith("-")) { negative = true; s = s.substring(1) }
        if (s.startsWith("+")) s = s.substring(1)
        if (s.isEmpty() || !Regex("^[0-9][0-9.,]*$").matches(s)) return null
        val exponent = if (currency.isNotBlank()) MoneyFormat.minorExponent(currency) else 2
        val parts = splitMoney(s, exponent, currency) ?: return null
        val intPart = parts.first
        val fracPart = parts.second
        if (intPart.isEmpty()) return null
        if (fracPart.isNotEmpty() && exponent == 0) return null
        if (fracPart.length > exponent) return null
        val fracNormalized = if (exponent > 0) fracPart.padEnd(exponent, '0') else ""
        val whole = (intPart.toLongOrNull() ?: return null)
        val scale = power10(exponent)
        if (whole > Int.MAX_VALUE.toLong() / scale) return null
        val fracValue = if (exponent > 0) (fracNormalized.toIntOrNull() ?: return null) else 0
        val minor = whole * scale + fracValue
        if (negative) return null
        if (minor <= 0 || minor > Int.MAX_VALUE) return null
        return minor.toInt() to (currency.ifBlank { detected })
    }

    /**
     * Returns int part and fractional digits; null for ambiguous separator layouts. For 3-decimal currencies a
     * single separator with three trailing digits is decimal ("12.345" BHD = 12.345), not thousands.
     */
    private fun splitMoney(s: String, exponent: Int, currency: String): Pair<String, String>? {
        val dot = s.count { it == '.' }
        val comma = s.count { it == ',' }
        if (dot == 0 && comma == 0) return s to ""
        if (dot > 0 && comma > 0) {
            val lastDot = s.lastIndexOf('.')
            val lastComma = s.lastIndexOf(',')
            val decimalSep = if (lastDot > lastComma) '.' else ','
            val thousandSep = if (decimalSep == '.') ',' else '.'
            // Decimal whole part may only contain thousands of the other separator in valid groups.
            val decimalIdx = s.lastIndexOf(decimalSep)
            val wholeRaw = s.substring(0, decimalIdx)
            val frac = s.substring(decimalIdx + 1)
            if (frac.isEmpty() || frac.length > 3 || !frac.all { it.isDigit() }) return null
            val whole = stripThousands(wholeRaw, thousandSep) ?: return null
            return whole to frac
        }
        val sep = if (dot > 0) '.' else ','
        val count = maxOf(dot, comma)
        val idx = s.lastIndexOf(sep)
        val frac = s.substring(idx + 1)
        val wholeRaw = s.substring(0, idx)
        if (count == 1) {
            if (exponent == 3 && frac.all { it.isDigit() } && frac.length in 1..3 &&
                wholeRaw.isNotEmpty() && wholeRaw.all { it.isDigit() }) {
                return wholeRaw to frac
            }
            if (frac.all { it.isDigit() } && frac.length in 1..2 && wholeRaw.isNotEmpty() && wholeRaw.all { it.isDigit() }) {
                return wholeRaw to frac
            }
            if (frac.all { it.isDigit() } && frac.length == 3 && wholeRaw.length in 1..3 && wholeRaw.all { it.isDigit() }) {
                // A lone separator with three trailing digits is only thousands when it is the
                // thousands separator for this currency; otherwise the convention is ambiguous.
                return when {
                    exponent == 0 -> wholeRaw + frac to ""
                    currency in COMMA_DECIMAL && sep == '.' -> wholeRaw + frac to ""
                    currency !in COMMA_DECIMAL && sep == ',' -> wholeRaw + frac to ""
                    else -> null
                }
            }
            return null
        }
        // Multiple identical separators: only valid as thousands groups.
        val whole = stripThousands(s, sep) ?: return null
        return whole to ""
    }

    /** Currencies whose conventional decimal separator is comma; others (and unknown) default to dot. */
    private val COMMA_DECIMAL = setOf(
        "BRL", "EUR", "ARS", "CLP", "COP", "PEN", "TND", "VND", "IDR", "TRY",
        "RUB", "PLN", "SEK", "NOK", "DKK", "CZK", "HUF", "RON", "UAH", "ISK",
    )

    private fun stripThousands(raw: String, sep: Char): String? {
        if (raw.isEmpty()) return null
        val groups = raw.split(sep)
        if (groups.isEmpty() || groups.first().isEmpty() || groups.first().length !in 1..3) return null
        if (groups.drop(1).any { it.length != 3 || !it.all { c -> c.isDigit() } }) return null
        if (!groups.first().all { it.isDigit() }) return null
        return groups.joinToString("")
    }

    private fun power10(exp: Int): Long {
        var v = 1L; repeat(exp) { v *= 10 }; return v
    }

    private fun originOf(url: String): String = runCatching {
        val s = url.trim()
        if (s.isEmpty()) return@runCatching ""
        val uri = URI(if (s.contains("://")) s else "https://$s")
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return@runCatching ""
        if (scheme != "http" && scheme != "https") return@runCatching ""
        if (uri.rawUserInfo != null) return@runCatching ""
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return@runCatching ""
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port > 0 && uri.port != defaultPort) "$scheme://$host:${uri.port}" else "$scheme://$host"
    }.getOrDefault("")

    /** Strict http(s) origin: scheme + host + optional non-default port, no path/query/fragment/userinfo. */
    private fun normalizeOrigin(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return ""
        val uri = runCatching { URI(s) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        if (uri.rawUserInfo != null) return ""
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") return ""
        if (uri.rawQuery != null || uri.rawFragment != null) return ""
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return ""
        val defaultPort = if (scheme == "https") 443 else 80
        if (uri.port > 0 && uri.port != defaultPort) return "$scheme://$host:${uri.port}"
        return "$scheme://$host"
    }

    private fun canonicalJson(node: Any?): String = when (node) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = node.keys().asSequence().toList().sorted()
            keys.joinToString(prefix = "{", postfix = "}", separator = ",") { key ->
                JSONObject.quote(key) + ":" + canonicalJson(node.opt(key))
            }
        }
        is JSONArray -> (0 until node.length()).joinToString(prefix = "[", postfix = "]", separator = ",") { i -> canonicalJson(node.opt(i)) }
        is String -> JSONObject.quote(node)
        is Boolean -> node.toString()
        is Number -> node.toString()
        else -> JSONObject.quote(node.toString())
    }

    private fun sha256(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/** Backwards-compatible facade used by older checkout tests and helpers. */
object CheckoutPageQuotes {
    data class Captured(val quote: CheckoutFlow.Quote?, val error: String? = null, val result: CheckoutCaptureResult? = null)

    fun parseCaptured(raw: JSONObject): Captured {
        val r = CheckoutCaptureParser.parse(raw)
        val code = if (r.error == "quote_not_found") "no_page_quote" else r.error
        return Captured(r.quote, code?.let { "$it: ${r.message.orEmpty()}" }, r)
    }

    internal fun parseAmount(text: String): Pair<String, Int>? =
        CheckoutCaptureParser.parseMoney(text)?.let { Pair(it.second, it.first) }
}
