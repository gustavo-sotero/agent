package com.past9.phoneaos.browser

/**
 * Auto-dismisses only known cookie-consent banners by clicking their reject / essential-only control.
 * It never clicks accept, never touches an unknown banner, never runs on a human handoff tab.
 */
object Consent {
    const val WAIT_MS = 15_000L

    /** One selector per known CMP container; the script only clicks buttons inside these. */
    val CONTAINERS = mapOf(
        "onetrust" to "#onetrust-banner-sdk, #onetrust-consent-sdk",
        "cookiebot" to "#CybotCookiebotDialog",
        "didomi" to "#didomi-popup, #didomi-host",
        "complianz" to ".cmplz-cookiebanner",
        "osano" to ".osano-cm-window",
        "iubenda" to "#iubenda-cs-banner, .iubenda-cs-container",
    )

    private val REJECT = Regex(
        "^(reject( all)?|decline( all)?|deny( all)?|refuse( all)?|only (essential|necessary)( cookies)?|use only (essential|necessary)( cookies)?|essential( cookies)? only|necessary( cookies)? only|" +
            "recusar( todos)?|rejeitar( todos)?|negar|somente (essenciais|necess[aá]rios)( cookies)?|apenas (essenciais|necess[aá]rios)( cookies)?|" +
            "rechazar( todo)?|denegar|solo (esenciales|necesarias)( cookies)?|s[oó]lo (esenciales|necesarias)( cookies)?|" +
            "refuser( tout)?|tout refuser|uniquement (essentiels|n[eé]cessaires)( cookies)?|" +
            "ablehnen( alle)?|alle ablehnen|nur (essenzielle|notwendige)( cookies)?|" +
            "rifiuta( tutto)?|solo (essenziali|necessari)( cookies)?)$",
        RegexOption.IGNORE_CASE,
    )

    /** True only for a clearly negative / essential-only label; never for accept-style labels. */
    fun isRejectLabel(text: String): Boolean {
        val t = text.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty() || t.length > 80) return false
        if (Regex("^(accept|allow|agree|ok|got it|allow all|accept all|aceitar|aceito|permitir|aceptar|accepter|akzeptieren|accetta)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) return false
        return REJECT.matches(t)
    }

    fun shouldAutoReject(profile: String, handoffTab: Boolean, enabled: Boolean): Boolean =
        enabled && !handoffTab && !profile.equals("handoff", true) && !profile.contains("handoff", true)

    /** Document-start script: waits up to 15 s for a known CMP banner and clicks its reject/essential-only button once. */
    val SHIM: String = """
        (function(){
          if(window.__agentConsentDone!==undefined) return;
          window.__agentConsentDone=null;
          var containers=${org.json.JSONArray(CONTAINERS.values.toList()).toString()};
          var re=/^(reject( all)?|decline( all)?|deny( all)?|refuse( all)?|only (essential|necessary)( cookies)?|essential( cookies)? only|necessary( cookies)? only|recusar( todos)?|rejeitar|negar|somente (essenciais|necess[aá]rios)( cookies)?|apenas (essenciais|necess[aá]rios)( cookies)?|rechazar( todo)?|denegar|solo (esenciales|necesarias)( cookies)?|s[oó]lo (esenciales|necesarias)( cookies)?|refuser( tout)?|tout refuser|uniquement (essentiels|n[eé]cessaires)( cookies)?|ablehnen( alle)?|alle ablehnen|nur (essenzielle|notwendige)( cookies)?|rifiuta( tutto)?|solo (essenziali|necessari)( cookies)?)$/i;
          var acceptRe=/^(accept|allow|agree|ok|got it|allow all|accept all)/i;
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
            if(window.__agentConsentDisabled===true||window.__agentConsentDone!==null||Date.now()-started>${WAIT_MS}){ clearInterval(timer); return; }
            clear();
          },400);
        })();
    """
}
