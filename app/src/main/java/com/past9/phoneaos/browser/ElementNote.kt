package com.past9.phoneaos.browser

import org.json.JSONObject

/**
 * Element notes picker: the pure contract between the page overlay and the app. The user enters note mode
 * explicitly from the browser screen, clicks an element on the page, types a note, and the app puts
 * {selector, outerHtmlExcerpt, text} plus the note into the composer (never sent by itself).
 *
 * Password, OTP, card and other secret fields are refused both in the page script and when parsing the
 * payload. No model tool exists for this: it is a user-initiated browser gesture only.
 */
object ElementNote {
    const val MAX_SELECTOR = 200
    const val MAX_HTML = 400
    const val MAX_TEXT = 200
    const val MAX_NOTE = 500

    data class Capture(val selector: String, val outerHtmlExcerpt: String, val text: String, val note: String = "")

    /** Only an explicit user action may enter note mode, on any tab including a handoff tab. */
    fun allowed(@Suppress("UNUSED_PARAMETER") handoff: Boolean, userInitiated: Boolean): Boolean = userInitiated

    /** Same rules as browser_fill: secret/OTP/payment metadata is never captured. */
    fun skipReason(type: String?, autocomplete: String?, name: String?, id: String?, placeholder: String?, label: String?): String? =
        BrowserFill.forbiddenReason(type, autocomplete, name, id, placeholder, label)

    private val MOD = """(?:[#.][A-Za-z0-9_-]+|\[[A-Za-z0-9_-]+(?:=["'][^"']{1,80}["'])?\]|:nth-of-type\(\d+\))"""
    private val PART = """(?:[A-Za-z][A-Za-z0-9_-]*|[#.][A-Za-z0-9_-]+|\[[A-Za-z0-9_-]+(?:=["'][^"']{1,80}["'])?\])$MOD*"""
    private val SELECTOR = Regex("""^$PART(?:\s*>\s*$PART)*$""")
    private val VALUE_ATTR = Regex("""\svalue\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE)
    private val PASSWORD_HTML = Regex("""type\s*=\s*["']?password""", RegexOption.IGNORE_CASE)
    private val SECRET_HTML = Regex("""autocomplete\s*=\s*["']?(?:[^"'>]*\s)?(?:one-time-code|cc-[a-z-]+|current-password|new-password)""", RegexOption.IGNORE_CASE)

    /** A bounded CSS-ish path built by the overlay: #id, tag, [data-testid], :nth-of-type, joined by ' > '. */
    fun stableSelector(selector: String): Boolean = selector.length in 1..MAX_SELECTOR && SELECTOR.matches(selector)

    /** Parse the JSON payload the overlay sends; null when malformed, secret or empty. */
    fun sanitize(raw: String?): Capture? {
        val o = raw?.trim()?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return sanitize(o)
    }

    fun sanitize(o: JSONObject?): Capture? {
        if (o == null) return null
        skipReason(
            o.optString("type").takeIf { o.has("type") },
            o.optString("autocomplete").takeIf { o.has("autocomplete") },
            o.optString("name").takeIf { o.has("name") },
            o.optString("id").takeIf { o.has("id") },
            o.optString("placeholder").takeIf { o.has("placeholder") },
            o.optString("label").takeIf { o.has("label") },
        )?.let { return null }
        val rawHtml = o.optString("outerHtmlExcerpt").take(2_000)
        if (PASSWORD_HTML.containsMatchIn(rawHtml) || SECRET_HTML.containsMatchIn(rawHtml)) return null
        val selector = o.optString("selector").trim().take(MAX_SELECTOR)
        if (selector.isEmpty() || !stableSelector(selector)) return null
        val html = VALUE_ATTR.replace(rawHtml, "").replace(Regex("""\s+"""), " ").trim().take(MAX_HTML)
        val text = o.optString("text").replace(Regex("""\s+"""), " ").trim().take(MAX_TEXT)
        val note = o.optString("note").replace(Regex("""\s+"""), " ").trim().take(MAX_NOTE)
        return Capture(selector, html, text, note)
    }

    /** The text placed in the composer; the user still decides whether to send it. */
    fun message(capture: Capture, note: String): String = buildString {
        appendLine("About this element on ${capture.selector}:")
        if (capture.text.isNotBlank()) appendLine("Text: ${capture.text}")
        if (capture.outerHtmlExcerpt.isNotBlank()) appendLine("HTML: ${capture.outerHtmlExcerpt}")
        appendLine("Note: ${note.trim().take(MAX_NOTE)}")
    }.trim()

    /**
     * Passive document-start overlay script: does nothing until sessionStorage.__aosNote is "1".
     * A capture-phase click is stopped while picking; secret fields are refused, never read.
     * Sends only selector, outerHtmlExcerpt, text (never input value) through window.__aosNote.
     */
    val OVERLAY_JS = """
(function(){
  if (window.__aosElementNoteHooked) return; window.__aosElementNoteHooked = true;
  var words = ['password','passwd','passcode','one-time','one time','otp','2fa','mfa','verification code','verify code','security code','cvv','cvc','csc','card number','cardnumber','credit card','debit card','expiry','expiration date','pin'];
  function norm(s){ return String(s || '').replace(/([a-z0-9])([A-Z])/g, '${'$'}1 ${'$'}2').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim(); }
  function secret(el){
    try {
      var t = (el.getAttribute && el.getAttribute('type') || '').toLowerCase();
      if (t === 'password') return true;
      var ac = ((el.getAttribute && el.getAttribute('autocomplete')) || '').toLowerCase().split(/\s+/);
      for (var i = 0; i < ac.length; i++) {
        var a = ac[i];
        if (a === 'one-time-code' || a === 'current-password' || a === 'new-password' || a.indexOf('cc-') === 0) return true;
      }
      var lab = (el.labels && el.labels[0] && el.labels[0].innerText) || '';
      var hints = norm([el.getAttribute && el.getAttribute('name'), el.id, el.getAttribute && el.getAttribute('placeholder'), el.getAttribute && el.getAttribute('aria-label'), lab].join(' '));
      for (var j = 0; j < words.length; j++) { if ((' ' + hints + ' ').indexOf(' ' + words[j] + ' ') >= 0) return true; }
    } catch (e) {}
    return false;
  }
  function cssish(el){
    try {
      if (el.id && /^[A-Za-z][\w-]*$/.test(el.id) && document.querySelectorAll('#' + el.id).length === 1) return '#' + el.id;
      var path = [], cur = el, depth = 0;
      while (cur && cur.nodeType === 1 && depth < 6 && cur !== document.body) {
        var tag = cur.tagName.toLowerCase(), part = tag;
        var tid = cur.getAttribute && cur.getAttribute('data-testid');
        if (tid && /^[\w-]+$/.test(tid)) part = tag + '[data-testid="' + tid + '"]';
        else if (cur.parentElement) {
          var sibs = [].slice.call(cur.parentElement.children).filter(function(c){ return c.tagName === cur.tagName; });
          if (sibs.length > 1) part += ':nth-of-type(' + (sibs.indexOf(cur) + 1) + ')';
        }
        path.unshift(part); cur = cur.parentElement; depth++;
      }
      return path.join(' > ');
    } catch (e) { return ''; }
  }
  function excerpt(el){
    try {
      var copy = el.cloneNode(false);
      copy.removeAttribute && copy.removeAttribute('value');
      var h = copy.outerHTML || '';
      return h.replace(/\svalue\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)/gi, '').slice(0, 400);
    } catch (e) { return ''; }
  }
  function label(el){
    try {
      var t = el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('alt') || el.getAttribute('title') || el.getAttribute('placeholder'));
      if (!t && el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA' && el.tagName !== 'SELECT') t = el.innerText || '';
      return String(t || '').replace(/\s+/g, ' ').trim().slice(0, 200);
    } catch (e) { return ''; }
  }
  document.addEventListener('click', function(ev){
    var on = false; try { on = sessionStorage.getItem('__aosNote') === '1'; } catch (e) {}
    if (!on) return;
    var el = ev.target && ev.target.nodeType === 1 ? ev.target : (ev.target && ev.target.parentElement);
    if (!el) return;
    ev.preventDefault(); ev.stopPropagation();
    if (secret(el)) { try { window.__aosNote && window.__aosNote.refuse('secret'); } catch (e) {} return; }
    var payload = { selector: cssish(el), outerHtmlExcerpt: excerpt(el), text: label(el) };
    try { window.__aosNote && window.__aosNote.capture(JSON.stringify(payload)); } catch (e) {}
  }, true);
})();
""".trimIndent()

    fun startJs(): String = "(function(){try{sessionStorage.setItem('__aosNote','1')}catch(e){}return 1})()"
    fun stopJs(): String = "(function(){try{sessionStorage.removeItem('__aosNote')}catch(e){}return 1})()"
    fun activeJs(): String = "(function(){try{return sessionStorage.getItem('__aosNote')==='1'}catch(e){return false}})()"
}
