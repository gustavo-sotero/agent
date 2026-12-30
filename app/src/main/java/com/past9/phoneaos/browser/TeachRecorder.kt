package com.past9.phoneaos.browser

import com.past9.phoneaos.screen.TeachDraft
import com.past9.phoneaos.screen.TeachMe
import com.past9.phoneaos.screen.TeachStep
import org.json.JSONObject

/**
 * Cheap browser teach-me recorder: page URL plus the clicked element's role/name/text, never a DOM dump
 * and never pixels. The overlay sends only those text fields; secret fields are skipped in the page and
 * checked again here. Stopping returns a draft which is posted as an approval card and saved only after
 * approval through the skill_save path.
 */
object TeachRecorder {
    const val MAX_STEPS = TeachMe.MAX_STEPS

    data class UiState(val active: Boolean = false, val steps: Int = 0, val indicator: Boolean = false)

    /** Page address only: scheme, host, port and path; userinfo, query and fragment are dropped. */
    fun pageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching {
            val u = java.net.URI(trimmed)
            val scheme = u.scheme?.lowercase().orEmpty()
            if (scheme !in setOf("http", "https")) return ""
            val host = u.host?.lowercase().orEmpty()
            if (host.isBlank()) return ""
            val port = if (u.port > 0 && u.port != 80 && u.port != 443) ":${u.port}" else ""
            val path = u.path.orEmpty().take(200)
            "$scheme://$host$port$path".take(300)
        }.getOrNull().orEmpty()
        if (parsed.isNotBlank()) return parsed
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed.substringBefore('?').substringBefore('#').take(300) else ""
    }

    fun roleOf(tag: String, type: String = "", explicit: String = ""): String {
        val r = explicit.trim().lowercase()
        if (r.isNotBlank() && r.length <= 30 && Regex("[a-z0-9_-]+").matches(r)) return r
        return when (tag.trim().lowercase()) {
            "a" -> "link"
            "button" -> "button"
            "input" -> when (type.trim().lowercase()) { "submit", "button", "reset" -> "button"; "checkbox" -> "checkbox"; "radio" -> "radio"; else -> "textbox" }
            "textarea" -> "textbox"
            "select" -> "combobox"
            "img" -> "image"
            else -> tag.trim().lowercase().takeIf { Regex("[a-z0-9_-]+").matches(it) } ?: "element"
        }
    }

    fun sensitiveField(type: String?, autocomplete: String?, name: String?, id: String?, placeholder: String?, label: String?): String? =
        BrowserFill.forbiddenReason(type, autocomplete, name, id, placeholder, label)

    fun clean(raw: String, max: Int = 120): String = raw.replace(Regex("""\s+"""), " ").trim().take(max)

    /** Parse one click payload from the overlay; null when malformed, secret or blank URL. Never keeps HTML. */
    fun parseClick(raw: String?): TeachStep? {
        val o = raw?.trim()?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (o.optBoolean("secret")) return null
        sensitiveField(
            o.optString("type").takeIf { o.has("type") }, o.optString("autocomplete").takeIf { o.has("autocomplete") },
            o.optString("name").takeIf { o.has("name") }, o.optString("id").takeIf { o.has("id") },
            o.optString("placeholder").takeIf { o.has("placeholder") }, o.optString("label").takeIf { o.has("label") },
        )?.let { return null }
        val url = pageUrl(o.optString("url"))
        if (url.isBlank()) return null
        val role = roleOf(o.optString("tag"), o.optString("type"), o.optString("role"))
        val name = clean(o.optString("name"))
        val text = clean(o.optString("text"))
        if (name.isBlank() && text.isBlank()) return null
        return TeachStep(kind = "click", url = url, role = role, name = name, text = text)
    }

    /** One browser recording: explicit start with consent, visible indicator, stop returns a draft only. */
    class Recorder {
        private val inner = TeachMe.Recorder("browser", maxSteps = MAX_STEPS)
        val active: Boolean get() = inner.active
        val indicator: Boolean get() = inner.indicator
        val steps: Int get() = inner.count
        val ui: UiState get() = UiState(inner.active, inner.count, inner.indicator)

        fun start(userInitiated: Boolean, consent: Boolean): String? = inner.start(userInitiated, consent)
        fun record(raw: String?): Boolean = parseClick(raw)?.let { inner.record(it) } ?: false
        fun record(step: TeachStep): Boolean = inner.record(step)
        /** Records a page-open step (current/navigated URL, stripped to scheme/host/port/path). */
        fun recordOpen(rawUrl: String): Boolean {
            val url = pageUrl(rawUrl)
            if (url.isBlank()) return false
            val last = inner.steps.lastOrNull()
            if (last?.kind == "open" && last.url == url) return false
            return inner.record(TeachStep(kind = "open", url = url))
        }
        fun stop(): TeachDraft? = inner.stop()
        fun cancel() { inner.cancel() }
        fun permissionLost() { inner.permissionLost() }
    }

    /**
     * Passive document-start script: does nothing until sessionStorage.__aosTeach is "1".
     * Sends only location, tag/role/type and element text metadata (never HTML, input values or pixels).
     */
    val OVERLAY_JS = """
(function(){
  if (window.__aosTeachHooked) return; window.__aosTeachHooked = true;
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
  function roleOf(el){
    var r = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
    if (r) return r.slice(0, 30);
    var tag = (el.tagName || '').toLowerCase(), t = (el.getAttribute && el.getAttribute('type') || '').toLowerCase();
    if (tag === 'a') return 'link'; if (tag === 'button') return 'button';
    if (tag === 'input') return (t === 'submit' || t === 'button' || t === 'reset') ? 'button' : (t === 'checkbox' ? 'checkbox' : (t === 'radio' ? 'radio' : 'textbox'));
    if (tag === 'textarea') return 'textbox'; if (tag === 'select') return 'combobox'; if (tag === 'img') return 'image';
    return tag || 'element';
  }
  function nameOf(el){
    try {
      var t = el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('alt') || el.getAttribute('title') || el.getAttribute('placeholder'));
      if (!t && el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA' && el.tagName !== 'SELECT') t = el.innerText || '';
      if (!t && el.labels && el.labels[0]) t = el.labels[0].innerText || '';
      return String(t || '').replace(/\s+/g, ' ').trim().slice(0, 120);
    } catch (e) { return ''; }
  }
  function textOf(el){
    try {
      var t = (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') ? '' : (el.innerText || '');
      return String(t || '').replace(/\s+/g, ' ').trim().slice(0, 120);
    } catch (e) { return ''; }
  }
  document.addEventListener('click', function(ev){
    var on = false; try { on = sessionStorage.getItem('__aosTeach') === '1'; } catch (e) {}
    if (!on) return;
    var el = ev.target && ev.target.nodeType === 1 ? ev.target : (ev.target && ev.target.parentElement);
    if (!el) return;
    if (secret(el)) return;
    var p = {
      url: String(location.href || ''), tag: (el.tagName || '').toLowerCase(), role: roleOf(el),
      type: (el.getAttribute && el.getAttribute('type')) || '',
      autocomplete: (el.getAttribute && el.getAttribute('autocomplete')) || '',
      id: el.id || '', placeholder: (el.getAttribute && el.getAttribute('placeholder')) || '',
      name: nameOf(el), text: textOf(el)
    };
    try { window.__aosTeach && window.__aosTeach.click(JSON.stringify(p)); } catch (e) {}
  }, true);
})();
""".trimIndent()

    fun startJs(): String = "(function(){try{sessionStorage.setItem('__aosTeach','1')}catch(e){}return 1})()"
    fun stopJs(): String = "(function(){try{sessionStorage.removeItem('__aosTeach')}catch(e){}return 1})()"
}
