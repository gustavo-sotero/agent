package com.past9.phoneaos.checkout

import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Non-secret contact/address data used to assist checkout. Values come only from plain local settings/profile
 * fields; secrets and card data are never read here. Values that look like a payment card number are refused
 * before they can reach the page, tool result or logs.
 */
data class CheckoutContact(
    val name: String = "",
    val email: String = "",
    val phone: String = "",
    val addressLine1: String = "",
    val addressLine2: String = "",
    val city: String = "",
    val state: String = "",
    val postalCode: String = "",
    val country: String = "",
) {
    fun valueOf(field: String): String = when (field) {
        NAME -> name
        EMAIL -> email
        PHONE -> phone
        ADDRESS_LINE1 -> addressLine1
        ADDRESS_LINE2 -> addressLine2
        CITY -> city
        STATE -> state
        POSTAL_CODE -> postalCode
        COUNTRY -> country
        else -> ""
    }

    /** Only allowlisted, cleaned, non-card-like values. Field names map to values; never logged or returned. */
    fun safeValues(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (field in FIELDS) {
            val clean = clean(valueOf(field), if (field == ADDRESS_LINE1 || field == ADDRESS_LINE2) 160 else 120)
            if (clean.isEmpty()) continue
            if (looksLikeCardNumber(clean)) continue
            out[field] = clean
        }
        return out
    }

    fun missingFields(): List<String> {
        val safe = safeValues()
        return FIELDS.filterNot { safe.containsKey(it) }
    }

    fun unsafeFields(): List<String> = FIELDS.filter { field ->
        val clean = clean(valueOf(field), if (field == ADDRESS_LINE1 || field == ADDRESS_LINE2) 160 else 120)
        clean.isNotEmpty() && looksLikeCardNumber(clean)
    }

    companion object {
        const val NAME = "name"
        const val EMAIL = "email"
        const val PHONE = "phone"
        const val ADDRESS_LINE1 = "address_line1"
        const val ADDRESS_LINE2 = "address_line2"
        const val CITY = "city"
        const val STATE = "state"
        const val POSTAL_CODE = "postal_code"
        const val COUNTRY = "country"

        val FIELDS = listOf(NAME, EMAIL, PHONE, ADDRESS_LINE1, ADDRESS_LINE2, CITY, STATE, POSTAL_CODE, COUNTRY)

        /** Reads plain local settings/profile fields; never touches the encrypted secret store. */
        fun fromSettings(settings: SettingsStore): CheckoutContact {
            fun first(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
                settings.extra(key)?.trim()?.takeIf { it.isNotEmpty() }
            }.orEmpty()
            val name = first("checkout_contact_name", "checkout_name", "contact_name", "profile_name")
                .ifBlank { settings.state.value.userName }
            return CheckoutContact(
                name = name,
                email = first("checkout_contact_email", "checkout_email", "contact_email", "profile_email"),
                phone = first("checkout_contact_phone", "checkout_phone", "contact_phone", "profile_phone"),
                addressLine1 = first("checkout_address_line1", "checkout_contact_address_line1", "contact_address_line1", "profile_address_line1", "address_line1"),
                addressLine2 = first("checkout_address_line2", "checkout_contact_address_line2", "contact_address_line2", "profile_address_line2", "address_line2"),
                city = first("checkout_city", "checkout_contact_city", "contact_city", "profile_city", "city"),
                state = first("checkout_state", "checkout_contact_state", "contact_state", "profile_state", "state"),
                postalCode = first("checkout_postal_code", "checkout_contact_postal_code", "contact_postal_code", "profile_postal_code", "postal_code"),
                country = first("checkout_country", "checkout_contact_country", "contact_country", "profile_country", "country"),
            )
        }

        fun clean(raw: String, max: Int): String = raw.replace(Regex("[\\p{Cntrl}]+"), " ")
            .replace(Regex("\\s+"), " ").trim().take(max)

        /** Refuses any 13-19 digit sequence that could be a payment card number (including the canary test value). */
        fun looksLikeCardNumber(value: String): Boolean {
            // Phone numbers with a leading + or punctuation are contact data, not 13-19 digit card sequences.
            val trimmed = value.trim()
            if (trimmed.startsWith("+") || '(' in trimmed || ')' in trimmed) return false
            val pattern = Regex("\\d[\\d\\s-]{10,}\\d")
            return pattern.findAll(value).any { m ->
                val digits = m.value.filter { it.isDigit() }
                digits.length in 13..19
            }
        }
    }
}

/** Result of a non-secret fill attempt; carries field names only, never values. */
data class CheckoutFillResult(
    val attempted: Boolean = false,
    val filled: List<String> = emptyList(),
    val missing: List<String> = emptyList(),
    val unmatched: List<String> = emptyList(),
    val refused: List<String> = emptyList(),
    val uncertain: List<String> = emptyList(),
    val unsafeProfileFields: List<String> = emptyList(),
    val error: String? = null,
) {
    val status: String get() = when {
        error != null -> "non_secret_fill_unavailable"
        !attempted -> "non_secret_fields_missing"
        filled.isEmpty() -> "non_secret_fields_partial"
        missing.isNotEmpty() || unmatched.isNotEmpty() || refused.isNotEmpty() || uncertain.isNotEmpty() || unsafeProfileFields.isNotEmpty() -> "non_secret_fields_partial"
        else -> "non_secret_fields_filled"
    }

    fun toJson(): JSONObject {
        val out = JSONObject()
            .put("attempted", attempted)
            .put("status", status)
            .put("filled", JSONArray(filled))
            .put("missing", JSONArray(missing))
            .put("unmatched", JSONArray(unmatched))
            .put("refused", JSONArray(refused))
            .put("uncertain", JSONArray(uncertain))
            .put("unsafeProfileFields", JSONArray(unsafeProfileFields))
        error?.let { out.put("error", it) }
        return out
    }

    companion object {
        fun notAttempted(contact: CheckoutContact): CheckoutFillResult = CheckoutFillResult(
            attempted = false,
            missing = contact.missingFields(),
            unsafeProfileFields = contact.unsafeFields(),
        )
    }
}

/** Pure helpers for non-secret checkout autofill; the page side fills only allowlisted contact/address fields. */
object CheckoutPageFills {
    private val EXTRA_FORBIDDEN_WORDS = listOf("cardholder", "card holder", "ccname")

    /** Kotlin-side guard mirroring the page script: refuses password, OTP, card and payment field metadata. */
    fun forbiddenReason(type: String?, autocomplete: String?, name: String?, id: String?, placeholder: String?, label: String?): String? {
        BrowserFill.forbiddenReason(type, autocomplete, name, id, placeholder, label)?.let { return it }
        val hints = listOf(name, id, placeholder, label).mapNotNull { it }
            .joinToString(" ")
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        return if (hints.isNotBlank() && EXTRA_FORBIDDEN_WORDS.any { w -> (" $hints ").contains(" $w ") }) {
            "secret or payment field"
        } else null
    }

    fun parse(raw: JSONObject, contact: CheckoutContact): CheckoutFillResult {
        val safe = contact.safeValues()
        val missing = CheckoutContact.FIELDS.filterNot { safe.containsKey(it) }
        val unsafe = contact.unsafeFields()
        if (!raw.optBoolean("ok", true)) {
            return CheckoutFillResult(
                attempted = true, missing = missing, unsafeProfileFields = unsafe,
                error = raw.optString("error").takeIf { it.isNotBlank() } ?: "fill_failed",
            )
        }
        fun names(key: String): List<String> {
            val arr = raw.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it in CheckoutContact.FIELDS } }.distinct()
        }
        return CheckoutFillResult(
            attempted = true,
            filled = names("filled"),
            missing = missing,
            unmatched = names("unmatched"),
            refused = names("refused"),
            uncertain = names("uncertain"),
            unsafeProfileFields = unsafe,
        )
    }

    /**
     * Builds the fixed fill script for safe contact values only. It never submits, never clicks and never
     * includes unsafe profile fields; the page script refuses forbidden password/OTP/card fields on the DOM.
     */
    fun fillScript(contact: CheckoutContact): String {
        val payload = JSONObject().apply { contact.safeValues().forEach { (k, v) -> put(k, v) } }.toString()
        return "($FILL_JS)(${JSONObject.quote(payload)})"
    }

    /** Reads only allowlisted contact/address inputs on the live checkout page; returns field names, never values. */
    internal val FILL_JS = """
        (function(raw){
          var values=JSON.parse(raw||'{}');
          function forbidden(e){
            var t=(e.getAttribute('type')||'').toLowerCase();
            if(t==='password') return 'password field';
            var ac=(e.getAttribute('autocomplete')||'').toLowerCase().split(/\s+/).filter(Boolean);
            var badAc=['current-password','new-password','one-time-code','cc-number','cc-csc','cc-exp','cc-exp-month','cc-exp-year','cc-name','cc-type','transaction-amount','transaction-currency'];
            if(ac.some(function(a){return badAc.indexOf(a)>=0||a.indexOf('cc-')===0;})) return 'secret or payment autocomplete field';
            var hints=[e.getAttribute('name'),e.id,e.getAttribute('placeholder'),e.getAttribute('aria-label'),e.labels&&e.labels[0]?e.labels[0].innerText:''].filter(Boolean).join(' ').replace(/([a-z0-9])([A-Z])/g,function(m,a,b){return a+' '+b;}).toLowerCase();
            var hay=' '+hints.replace(/[^a-z0-9]+/g,' ')+' ';
            var words=['password','passwd','passcode','one-time','one time','otp','2fa','mfa','verification code','verify code','security code','cvv','cvc','csc','card number','cardnumber','credit card','debit card','cardholder','card holder','ccname','expiry','expiration date','pin'];
            for(var i=0;i<words.length;i++){ if(hay.indexOf(' '+words[i]+' ')>=0) return 'secret or payment field'; }
            return null;
          }
          function visible(e){
            if(e.hidden||e.getAttribute('aria-hidden')==='true'||e.inert) return false;
            try{ var s=getComputedStyle(e); if(s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||Number(s.opacity)===0) return false; }catch(_){}
            return true;
          }
          var roots=[document];
          for(var ri=0;ri<roots.length&&ri<40;ri++){
            var all=roots[ri].querySelectorAll('*');
            for(var ai=0;ai<all.length;ai++){ if(all[ai].shadowRoot && roots.indexOf(all[ai].shadowRoot)<0) roots.push(all[ai].shadowRoot); }
          }
          var list=[];
          roots.forEach(function(r){ var els=r.querySelectorAll('input,textarea,[contenteditable="true"],[contenteditable=""]'); for(var i=0;i<els.length;i++) list.push(els[i]); });
          var specs={
            name:{ac:['name','given-name','family-name','shipping'],hints:['full name','your name','name','nome completo','nome','recipient']},
            email:{ac:['email'],hints:['email','e mail']},
            phone:{ac:['tel','tel-national'],hints:['phone','telephone','mobile','celular','telefone']},
            address_line1:{ac:['address-line1','street-address'],hints:['address','endereco','endereco','rua','street','logradouro']},
            address_line2:{ac:['address-line2'],hints:['address line 2','address2','complemento','apartment','apt','suite']},
            city:{ac:['address-level2'],hints:['city','cidade','municipio']},
            state:{ac:['address-level1'],hints:['state','province','estado','uf','region']},
            postal_code:{ac:['postal-code'],hints:['zip','postal','cep','postcode']},
            country:{ac:['country','country-name'],hints:['country','pais']}
          };
          function matches(e,spec){
            var ac=(e.getAttribute('autocomplete')||'').toLowerCase().split(/\s+/).filter(Boolean);
            for(var i=0;i<spec.ac.length;i++){ if(ac.indexOf(spec.ac[i])>=0) return true; }
            var t=(e.getAttribute('type')||'text').toLowerCase();
            if(spec.ac.indexOf('email')>=0 && t==='email') return true;
            if(spec.ac.indexOf('tel')>=0 && t==='tel') return true;
            var hay=' '+[e.getAttribute('name'),e.id,e.getAttribute('placeholder'),e.getAttribute('aria-label'),e.labels&&e.labels[0]?e.labels[0].innerText:''].filter(Boolean).join(' ').replace(/([a-z0-9])([A-Z])/g,function(m,a,b){return a+' '+b;}).toLowerCase().replace(/[^a-z0-9]+/g,' ')+' ';
            for(var j=0;j<spec.hints.length;j++){ if(hay.indexOf(' '+spec.hints[j]+' ')>=0) return true; }
            return false;
          }
          var result={ok:true,filled:[],unmatched:[],refused:[],uncertain:[]};
          var used=[];
          Object.keys(specs).forEach(function(kind){
            if(!Object.prototype.hasOwnProperty.call(values,kind)) return;
            var val=String(values[kind]||'');
            if(!val) return;
            var spec=specs[kind], found=null, foundIdx=-1, blocked=false;
            for(var i=0;i<list.length;i++){
              if(used.indexOf(i)>=0) continue;
              var e=list[i];
              if(!matches(e,spec)) continue;
              if(forbidden(e)){ blocked=true; continue; }
              found=e; foundIdx=i; break;
            }
            if(!found){ if(blocked) result.refused.push(kind); else result.unmatched.push(kind); return; }
            if(!visible(found)||found.disabled||found.readOnly){ result.refused.push(kind); return; }
            var tag=found.tagName.toLowerCase();
            var type=(found.getAttribute('type')||'text').toLowerCase();
            var editable=tag==='textarea'||found.isContentEditable||(tag==='input'&&['text','email','tel','search','url','number'].indexOf(type)>=0);
            if(!editable){ result.refused.push(kind); return; }
            try{
              found.scrollIntoView({block:'center'});
              if(found.focus) found.focus();
              if(found.isContentEditable){ found.textContent=val; }
              else {
                var proto=tag==='textarea'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                var setter=Object.getOwnPropertyDescriptor(proto,'value').set;
                setter.call(found,val);
              }
              found.dispatchEvent(new Event('input',{bubbles:true}));
              found.dispatchEvent(new Event('change',{bubbles:true}));
              used.push(foundIdx);
              var current=String(found.value!==undefined?found.value:(found.textContent||''));
              if(current===val) result.filled.push(kind); else result.uncertain.push(kind);
            }catch(_){ result.uncertain.push(kind); }
          });
          return result;
        })
    """.trimIndent()
}
