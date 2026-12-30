package com.past9.phoneaos.browser

/**
 * Auto-dismisses only known cookie-consent banners by clicking their reject / essential-only control.
 * It never clicks accept, never touches an unknown banner, never runs on a human handoff tab.
 */
object Consent {
    const val WAIT_MS = 15_000L

    /** Per-CMP fixtures: container selectors and representative labels used by the pure checks and tests. */
    data class Fixture(val id: String, val container: String, val rejectLabels: List<String>, val acceptOnlyLabels: List<String>)

    val FIXTURES = listOf(
        Fixture(
            "onetrust", "#onetrust-banner-sdk, #onetrust-consent-sdk",
            rejectLabels = listOf("Reject All", "Reject", "Only Necessary Cookies", "Continue without accepting", "Recusar todos", "Apenas essenciais", "Tout refuser", "Alle ablehnen", "Rechazar todo", "Rifiuta tutto"),
            acceptOnlyLabels = listOf("Accept All", "Allow All", "I Agree", "Got it", "Aceitar todos", "Accepter tout"),
        ),
        Fixture(
            "cookiebot", "#CybotCookiebotDialog",
            rejectLabels = listOf("Deny", "Reject", "Only necessary", "Decline", "Use only necessary cookies"),
            acceptOnlyLabels = listOf("Allow selection", "Allow all", "Accept", "OK"),
        ),
        Fixture(
            "didomi", "#didomi-popup, #didomi-host",
            rejectLabels = listOf("Disagree", "I disagree", "Decline", "Refuse", "Only necessary"),
            acceptOnlyLabels = listOf("Agree", "Agree & Close", "Accept all", "Allow all"),
        ),
        Fixture(
            "complianz", ".cmplz-cookiebanner",
            rejectLabels = listOf("Reject", "Deny", "Decline", "Refuse", "Essential only"),
            acceptOnlyLabels = listOf("Accept", "Accept all", "Allow all"),
        ),
        Fixture(
            "osano", ".osano-cm-window",
            rejectLabels = listOf("Deny all", "Reject", "Decline", "Essential only"),
            acceptOnlyLabels = listOf("Accept all", "Allow all", "Agree"),
        ),
        Fixture(
            "iubenda", "#iubenda-cs-banner, .iubenda-cs-container",
            rejectLabels = listOf("Reject", "Decline", "Only necessary", "Continue without accepting"),
            acceptOnlyLabels = listOf("Accept", "Allow all", "Accept all"),
        ),
    )

    /** One selector per known CMP container; the script only clicks buttons inside these. */
    val CONTAINERS: Map<String, String> = FIXTURES.associate { it.id to it.container }

    private const val REJECT_PATTERN =
        "^(reject( all)?|reject cookies|decline( all)?|decline cookies|deny( all)?|refuse( all)?|disagree|i disagree|" +
            "continue without (accepting|agreeing)|" +
            "only (essential|necessary)( cookies)?|use only (essential|necessary)( cookies)?|essential( cookies)? only|necessary( cookies)? only|essential only|" +
            "recusar( todos)?|rejeitar( todos)?|negar|somente (essenciais|necess[aá]rios)( cookies)?|apenas (essenciais|necess[aá]rios)( cookies)?|" +
            "rechazar( todo)?|denegar|solo (esenciales|necesarias)( cookies)?|s[oó]lo (esenciales|necesarias)( cookies)?|" +
            "refuser( tout)?|tout refuser|uniquement (essentiels|n[eé]cessaires)( cookies)?|" +
            "ablehnen( alle)?|alle ablehnen|nur (essenzielle|notwendige)( cookies)?|" +
            "rifiuta( tutto)?|solo (essenziali|necessari)( cookies)?)$"
    private const val ACCEPT_PATTERN =
        "^(i agree|accept|allow|agree|ok|got it|allow all|accept all|aceitar|aceito|permitir|aceptar|accepter|akzeptieren|accetta|accordare|zustimmen|tout accepter|aceptar todo)\\b"

    private val REJECT = Regex(REJECT_PATTERN, RegexOption.IGNORE_CASE)
    private val ACCEPT = Regex(ACCEPT_PATTERN, RegexOption.IGNORE_CASE)

    /** True only for a clearly negative / essential-only label; never for accept-style labels. */
    fun isRejectLabel(text: String): Boolean {
        val t = text.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty() || t.length > 80) return false
        if (ACCEPT.containsMatchIn(t)) return false
        return REJECT.matches(t)
    }

    /** True for an accept-style label the shim must never click. */
    fun isAcceptLabel(text: String): Boolean = ACCEPT.containsMatchIn(text.trim())

    fun shouldAutoReject(profile: String, handoffTab: Boolean, enabled: Boolean): Boolean =
        enabled && !handoffTab && !profile.equals("handoff", true) && !profile.contains("handoff", true)

    /** Document-start script: waits up to 15 s for a known CMP banner and clicks its reject/essential-only button once. */
    val SHIM: String = run {
        val q = { s: String -> org.json.JSONObject.quote(s) }
        """
        (function(){
          if(window.__agentConsentDone!==undefined) return;
          window.__agentConsentDone=null;
          var containers=${org.json.JSONArray(CONTAINERS.values.toList()).toString()};
          var re=new RegExp(${q(REJECT_PATTERN)},'i');
          var acceptRe=new RegExp(${q(ACCEPT_PATTERN)},'i');
          var started=Date.now();
          function clear(){
            if(window.__agentConsentDone!==null) return true;
            for(var i=0;i<containers.length;i++){
              var box=document.querySelector(containers[i]); if(!box) continue;
              var els=box.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');
              for(var j=0;j<els.length;j++){
                var e=els[j]; var t=(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().replace(/\s+/g,' ');
                if(!t||t.length>80||acceptRe.test(t)||!re.test(t)) continue;
                if(e.disabled||e.getAttribute('aria-disabled')==='true') continue;
                e.click(); window.__agentConsentDone=containers[i]; return true;
              }
            }
            return false;
          }
          var timer=setInterval(function(){
            if(window.__agentConsentDone!==null){ clearInterval(timer); return; }
            if(window.__agentConsentDisabled===true){ clearInterval(timer); return; }
            if(Date.now()-started>${WAIT_MS}){ window.__agentConsentDone='timeout'; clearInterval(timer); return; }
            clear();
          },400);
        })();
        """.trimIndent()
    }
}
