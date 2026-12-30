package com.past9.phoneaos.browser

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Minimal DOM execution seam. The production implementation is [BrowserEngine] (real WebView javascript);
 * JVM tests inject a deterministic [FakeDomPort] through [BrowserPageBridge] and the browser tools.
 */
interface BrowserDomPort {
    suspend fun eval(js: String): String
    suspend fun url(): String
}

/**
 * Page-level browser operations over a [BrowserDomPort]: stable refs/stale checks, safe fill, select/check/hover/drag,
 * snapshot/diff and bounded script execution. [BrowserEngine] wires the production port and delegates its non-JS
 * actions (real touch click, file uploads, navigation wait) through the optional callbacks; JVM tests only provide
 * a fake port. There is no fake implementation in production wiring.
 */
class BrowserPageBridge(
    val port: BrowserDomPort,
    private val tabKey: () -> String = { "tab" },
    private val dialog: () -> PendingJsDialog? = { null },
    private val consent: suspend () -> String = { "off" },
    private val notice: () -> String? = { null },
    private val navigate: (suspend (String) -> Unit)? = null,
    private val clickDelegate: (suspend (String?, String?, String?) -> String)? = null,
    private val typeDelegate: (suspend (String?, String?, String, Boolean) -> String)? = null,
    private val pressKeyDelegate: (suspend (String) -> String)? = null,
    private val waitDelegate: (suspend (String, Int) -> Boolean)? = null,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val onScriptedFlow: (Boolean) -> Unit = {},
) {
    private val refStore = RefStore()
    private val lastSnapshots = ConcurrentHashMap<String, PageSnapshot>()

    private fun q(s: String?): String = if (s.isNullOrEmpty()) "null" else JSONObject.quote(s)

    suspend fun currentUrl(): String {
        val live = port.url()
        return if (live == "timeout" || live == "null" || live.isBlank() || live.startsWith("ERR ")) "" else live.trim()
    }

    // ---- stable refs / snapshots ------------------------------------------------------------

    fun rememberSnapshot(cur: PageSnapshot) {
        refStore.update(tabKey(), cur.url.ifBlank { "" }, cur.refs.map { SnapshotRef(it.ref, it.role, it.name, it.tag, it.text) })
    }

    private fun rememberSnapshot(cur: PageSnapshot, url: String) {
        refStore.update(tabKey(), url, cur.refs.map { SnapshotRef(it.ref, it.role, it.name, it.tag, it.text) })
    }

    fun clearRefs(tab: String = tabKey()) {
        refStore.clear(tab)
        lastSnapshots.remove(tab)
    }

    fun clearAll() {
        refStore.clearAll()
        lastSnapshots.clear()
    }

    suspend fun rawSnapshot(): String {
        val raw = port.eval(BrowserEngine.SNAPSHOT_JS)
        rememberSnapshotFromRaw(raw)
        return raw
    }

    private suspend fun rememberSnapshotFromRaw(raw: String) {
        val cur = BrowserSnapshot.parse(raw) ?: return
        val url = cur.url.ifBlank { currentUrl() }
        if (url.isNotBlank()) rememberSnapshot(cur, url)
    }

    private suspend fun snapshotRawForRemember(): PageSnapshot? {
        val raw = port.eval(BrowserEngine.SNAPSHOT_JS)
        val cur = BrowserSnapshot.parse(raw) ?: return null
        val url = cur.url.ifBlank { currentUrl() }
        if (url.isNotBlank()) rememberSnapshot(cur, url)
        return cur
    }

    /** Structured read for `browser_read`: stable refs and a diff when it is the same page, or the full outline. */
    suspend fun snapshotResult(mode: String = "auto", maxChars: Int = 14_000): String {
        if (mode !in BrowserSnapshot.MODES) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "mode must be auto, diff or full")).toString()
        val raw = port.eval(BrowserEngine.SNAPSHOT_JS)
        val cur = BrowserSnapshot.parse(raw) ?: return JSONObject().put("error", JSONObject().put("code", "snapshot_failed").put("message", "page did not answer")).toString()
        val url = cur.url.ifBlank { currentUrl() }
        rememberSnapshot(cur, url)
        val old = lastSnapshots.put(tabKey(), cur)
        val out = BrowserSnapshot.render(cur, old, mode)
        BrowserDialog.json(dialog())?.let { out.put("dialog", it) }
        out.put("consent", consent())
        return BrowserSnapshot.encodeWithin(out, maxChars)
    }

    /** Text snapshot used as the final/side result of mutation tools. */
    suspend fun snapshot(maxChars: Int = 14_000): String {
        val raw = port.eval(BrowserEngine.SNAPSHOT_JS)
        val note = notice()?.let { "NOTE: $it\n\n" }.orEmpty()
        val cur = BrowserSnapshot.parse(raw)
        if (cur != null) rememberSnapshot(cur, cur.url.ifBlank { currentUrl() })
        val dialogLine = BrowserDialog.summaryBlock(dialog())?.let { "$it\n\n" }.orEmpty()
        val consentLine = when (val c = consent()) {
            "off", "inactive" -> ""
            else -> "CONSENT: $c\n\n"
        }
        val body = cur?.let { s ->
            buildString {
                appendLine("URL: ${s.url}"); appendLine("Title: ${s.title}")
                appendLine("\nInteractive (use the number as ref):"); appendLine(s.els)
                appendLine("\nText:"); append(s.text)
            }
        } ?: raw
        return BrowserSnapshot.fitBytes(note + dialogLine + consentLine + body, maxChars)
    }

    private suspend fun liveRef(ref: String): SnapshotRef? {
        val raw = port.eval("""(()=>{
          const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(x=>{ if(x.shadowRoot) roots.push(x.shadowRoot) });
          const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]);
          const e=qa('[data-agent-ref="'+${q(ref)}+'"]')[0];
          if(!e) return null;
          const tag=e.tagName.toLowerCase(); const type=e.getAttribute('type');
          const role=(e.getAttribute('role')||(tag==='a'?'link':(tag==='button'||type==='submit'||type==='button')?'button':(tag==='input'||tag==='textarea'||tag==='select')?tag:'option')).slice(0,40);
          const sec=e=>{const t=(e.type||'').toLowerCase(),a=(e.getAttribute('autocomplete')||'').toLowerCase(),m=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();return t==='password'||/(current-password|new-password|one-time-code|cc-)/.test(a)||/(password|passcode|senha|contrase|otp|one.?time|2fa|cvv|cvc|card.?number|security.?code|pin)/.test(m)};
          const name=(e.getAttribute('aria-label')||(sec(e)?'':e.innerText||e.value)||e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('name')||'').trim().replace(/\s+/g,' ').slice(0,80);
          const text=(sec(e)?(e.getAttribute('aria-label')||e.getAttribute('placeholder')||e.getAttribute('title')||''):(e.innerText||e.value)||e.getAttribute('aria-label')||'').trim().replace(/\s+/g,' ').slice(0,200);
          return {ref:${q(ref)},role,name,tag,text};
        })()""")
        return runCatching {
            val o = JSONObject(raw)
            SnapshotRef(o.optString("ref"), o.optString("role"), o.optString("name"), o.optString("tag"), o.optString("text"))
        }.getOrNull()
    }

    private suspend fun staleRefResponse(ref: String, reason: String): String {
        val fresh = snapshot(6_000)
        return JSONObject().put("ok", false).put("stale", true).put("ref", ref)
            .put("error", JSONObject().put("code", "stale_ref").put("message", reason).put("ref", ref))
            .put("snapshot", fresh).toString()
    }

    /** Null when [ref] is still exactly the element from the last snapshot; otherwise a structured stale_ref reply. */
    suspend fun checkRefOrStale(ref: String?): String? {
        if (ref.isNullOrBlank()) return null
        val tab = tabKey()
        val url = currentUrl()
        val expected = refStore.get(tab, url, ref)
            ?: return staleRefResponse(ref, "Ref $ref was not in the last snapshot for this page; read the fresh snapshot and retry with a current ref.")
        val actual = liveRef(ref)
        return when (val v = refStore.validate(tab, url, ref, actual)) {
            RefValidation.Ok -> null
            is RefValidation.Stale -> staleRefResponse(ref, v.reason)
        }
    }

    // ---- fill / primitives ------------------------------------------------------------------

    /**
     * Fill up to 16 non-secret fields by ref in one pass. Never clicks submit and refuses password,
     * OTP and payment fields both before (BrowserFill) and here against the live DOM.
     */
    suspend fun fill(fields: List<BrowserFill.Field>): JSONObject {
        for (f in fields) checkRefOrStale(f.ref)?.let { return JSONObject(it) }
        val payload = JSONArray().apply {
            fields.forEach { put(JSONObject().put("ref", it.ref).put("value", it.value)) }
        }
        val raw = port.eval("""(()=>{
          const fields=$payload;
          const forbidden=(e)=>{
            const t=(e.getAttribute('type')||'').toLowerCase();
            if(t==='password') return 'password field';
            const ac=(e.getAttribute('autocomplete')||'').toLowerCase().split(/\s+/).filter(Boolean);
            const badAc=['current-password','new-password','one-time-code','cc-number','cc-csc','cc-exp','cc-exp-month','cc-exp-year','cc-name','cc-type','transaction-amount','transaction-currency'];
            if(ac.some(a=>badAc.includes(a)||a.startsWith('cc-'))) return 'secret or payment autocomplete field';
            const hints=[e.getAttribute('name'),e.id,e.getAttribute('placeholder'),e.getAttribute('aria-label'),e.labels&&e.labels[0]?e.labels[0].innerText:''].filter(Boolean).join(' ').replace(/([a-z0-9])([A-Z])/g,'$1 $2').toLowerCase();
            const hay=' '+hints.replace(/[^a-z0-9]+/g,' ')+' ';
            const words=['password','passwd','passcode','one-time','one time','otp','2fa','mfa','verification code','verify code','security code','cvv','cvc','csc','card number','cardnumber','credit card','debit card','expiry','expiration date','pin'];
            for(const w of words){ if(hay.includes(' '+w+' ')) return 'secret or payment field'; }
            return null;
          };
          const visible=(e)=>{
            if(e.hidden||e.getAttribute('aria-hidden')==='true'||e.inert) return false;
            try{ const s=getComputedStyle(e); if(s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||Number(s.opacity)===0) return false; }catch(_){}
            return true;
          };
          const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(x=>{ if(x.shadowRoot) roots.push(x.shadowRoot) });
          const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]);
          const filled=[],uncertain=[],refused=[];
          for(const f of fields){
            const e=qa('[data-agent-ref="'+f.ref+'"]')[0];
            if(!e){ uncertain.push(f.ref); continue; }
            const bad=forbidden(e); if(bad){ refused.push({ref:f.ref,reason:bad}); continue; }
            if(!visible(e)){ refused.push({ref:f.ref,reason:'hidden or invisible field'}); continue; }
            const tag=e.tagName.toLowerCase();
            const editable=tag==='textarea'||e.isContentEditable||(tag==='input'&&!['hidden','file','checkbox','radio','submit','button','reset','image'].includes((e.getAttribute('type')||'text').toLowerCase()));
            if(!editable||e.disabled||e.readOnly){ uncertain.push(f.ref); continue; }
            e.scrollIntoView({block:'center'}); e.focus&&e.focus();
            try{
              if(e.isContentEditable){ e.textContent=f.value; }
              else { const proto=tag==='textarea'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype; const setter=Object.getOwnPropertyDescriptor(proto,'value'); setter.set.call(e,f.value); }
              e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true}));
              if(String(e.value!==undefined?e.value:e.textContent)!==String(f.value)) uncertain.push(f.ref); else filled.push(f.ref);
            }catch(err){ uncertain.push(f.ref); }
          }
          return {filled,uncertain,refused};
        })()""")
        return runCatching { JSONObject(raw) }.getOrElse {
            JSONObject().put("filled", JSONArray()).put("uncertain", JSONArray().also { a -> fields.forEach { a.put(it.ref) } })
                .put("refused", JSONArray()).put("error", "page did not answer")
        }
    }

    private val findJs = """const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(x=>{ if(x.shadowRoot) roots.push(x.shadowRoot) }); const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]); const pick=(ref,sel)=>ref?qa('[data-agent-ref="'+ref+'"]')[0]:(sel?qa(sel)[0]:null);"""

    suspend fun selectOption(ref: String?, selector: String?, value: String?, label: String?): JSONObject {
        if (ref != null) checkRefOrStale(ref)?.let { return JSONObject(it) }
        val raw = port.eval("""(()=>{ $findJs
            const e=pick(${q(ref)},${q(selector)});
            if(!e) return {ok:false,error:'no_match',message:'No element matches that ref or selector.'};
            if(e.disabled) return {ok:false,error:'disabled',message:'That control is disabled.'};
            if(e.tagName!=='SELECT') return {ok:false,error:'wrong_type',message:'browser_select only works on a <select> element.'};
            const wantV=${q(value)}, wantL=${q(label)};
            const opts=[...e.options];
            let idx=-1;
            if(wantV!==null&&wantV!=='') idx=opts.findIndex(o=>o.value===wantV);
            if(idx<0&&wantL!==null&&wantL!==''){ const l=wantL.trim().toLowerCase(); idx=opts.findIndex(o=>(o.label||o.textContent||'').trim().toLowerCase()===l); if(idx<0) idx=opts.findIndex(o=>(o.label||o.textContent||'').trim().toLowerCase().includes(l)); }
            if(idx<0) return {ok:false,error:'invalid_option',message:'No option matches that value or label.',options:opts.slice(0,20).map(o=>o.value)};
            e.selectedIndex=idx;
            e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true}));
            const o=opts[idx];
            return {ok:true,selected:{value:o.value,label:(o.label||o.textContent||'').trim()}};
        })()""")
        return parseObject(raw, "timeout", "page did not answer")
    }

    suspend fun setChecked(ref: String?, selector: String?, checked: Boolean): JSONObject {
        if (ref != null) checkRefOrStale(ref)?.let { return JSONObject(it) }
        val raw = port.eval("""(()=>{ $findJs
            const e=pick(${q(ref)},${q(selector)});
            if(!e) return {ok:false,error:'no_match',message:'No element matches that ref or selector.'};
            const type=(e.getAttribute('type')||'').toLowerCase();
            const tag=e.tagName.toLowerCase();
            if(e.disabled) return {ok:false,error:'disabled',message:'That control is disabled.'};
            if(tag!=='input'||(type!=='checkbox'&&type!=='radio')) return {ok:false,error:'wrong_type',message:'browser_check works only on checkboxes and radio buttons.'};
            const want=${if (checked) "true" else "false"};
            if(type==='radio'&&want===false){ return {ok:true,checked:!!e.checked}; }
            if(e.checked!==want){ const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'checked').set; setter.call(e,want); }
            e.dispatchEvent(new Event('input',{bubbles:true})); e.dispatchEvent(new Event('change',{bubbles:true}));
            return {ok:true,checked:!!e.checked};
        })()""")
        return parseObject(raw, "timeout", "page did not answer")
    }

    suspend fun hover(ref: String?, selector: String?): JSONObject {
        if (ref != null) checkRefOrStale(ref)?.let { return JSONObject(it) }
        val raw = port.eval("""(()=>{ $findJs
            const e=pick(${q(ref)},${q(selector)});
            if(!e) return {ok:false,error:'no_match',message:'No element matches that ref or selector.'};
            e.scrollIntoView({block:'center'});
            const r=e.getBoundingClientRect();
            for(const t of ['mouseover','mouseenter','mousemove']) e.dispatchEvent(new MouseEvent(t,{bubbles:true,cancelable:true,view:window,clientX:r.left+r.width/2,clientY:r.top+r.height/2}));
            return {ok:true,tag:e.tagName.toLowerCase()};
        })()""")
        return parseObject(raw, "timeout", "page did not answer")
    }

    suspend fun drag(fromRef: String?, toRef: String?, fromSelector: String?, toSelector: String?): JSONObject {
        if (fromRef != null) checkRefOrStale(fromRef)?.let { return JSONObject(it) }
        if (toRef != null) checkRefOrStale(toRef)?.let { return JSONObject(it) }
        val raw = port.eval("""(()=>{ $findJs
            const a=pick(${q(fromRef)},${q(fromSelector)}), b=pick(${q(toRef)},${q(toSelector)});
            if(!a||!b) return {ok:false,error:'no_match',message:'Both drag endpoints must exist.'};
            a.scrollIntoView({block:'center'}); b.scrollIntoView({block:'center'});
            const ra=a.getBoundingClientRect(), rb=b.getBoundingClientRect();
            const dt=(typeof DataTransfer!=='undefined')?new DataTransfer():null;
            const ev=(type,x,y,el,target)=>el.dispatchEvent((type.startsWith('pointer')?new PointerEvent(type,{bubbles:true,cancelable:true,view:window,clientX:x,clientY:y,pointerId:1,pointerType:'mouse'}):new DragEvent(type,{bubbles:true,cancelable:true,view:window,clientX:x,clientY:y,dataTransfer:dt})),target);
            const ax=ra.left+ra.width/2, ay=ra.top+ra.height/2, bx=rb.left+rb.width/2, by=rb.top+rb.height/2;
            ev('pointerdown',ax,ay,a,a); ev('mousedown',ax,ay,a,a); ev('dragstart',ax,ay,a,a);
            ev('pointermove',bx,by,b,b); ev('mousemove',bx,by,b,b); ev('dragenter',bx,by,b,b); ev('dragover',bx,by,b,b);
            ev('drop',bx,by,b,b); ev('dragend',ax,ay,a,a); ev('mouseup',bx,by,b,b); ev('pointerup',bx,by,b,b);
            return {ok:true,from:a.tagName.toLowerCase(),to:b.tagName.toLowerCase()};
        })()""")
        return parseObject(raw, "timeout", "page did not answer")
    }

    private fun parseObject(raw: String, error: String, message: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("ok", false).put("error", error).put("message", message) }

    // ---- script steps / delegated primitives ------------------------------------------------

    suspend fun click(ref: String?, selector: String?, text: String?): String {
        if (ref != null) checkRefOrStale(ref)?.let { return it }
        clickDelegate?.let { return it(ref, selector, text) }
        val raw = port.eval("""(()=>{ $findJs
            let e=pick(${q(ref)},${q(selector)});
            const txt=${q(text)};
            if(!e && txt){
              const all=qa('a,button,[role=button],[role=link],[role=option],input[type=submit],input[type=button],label,summary,[onclick],div,span');
              const t=txt.toLowerCase(); const lab=x=>((x.getAttribute&&x.getAttribute('aria-label'))||x.innerText||x.value||'').trim().toLowerCase();
              e=all.find(x=>lab(x)===t) || all.find(x=>lab(x).includes(t)&&lab(x).length<t.length+40);
            }
            if(!e) return JSON.stringify({ok:false,error:{code:'not_found',message:'No element matches that ref, selector or text.'}});
            if(e.disabled||e.getAttribute('aria-disabled')==='true') return JSON.stringify({ok:false,error:{code:'disabled',message:'That control is disabled.'}});
            e.scrollIntoView({block:'center',inline:'center'}); e.focus&&e.focus(); e.click();
            const label=(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().slice(0,60);
            return JSON.stringify({ok:true,tag:e.tagName.toLowerCase(),label});
        })()""")
        return parseClickResult(raw)
    }

    private fun parseClickResult(raw: String): String {
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return if (raw == "no match") "no match" else raw
        if (o.optBoolean("ok")) return "clicked ${o.optString("tag")} ${o.optString("label")}"
        val err = o.optJSONObject("error")
        val code = err?.optString("code") ?: o.optString("error")
        val msg = err?.optString("message") ?: o.optString("message")
        return when (code) {
            "not_found" -> "no match"
            "disabled" -> "that ${o.optString("tag")} is disabled; ${msg.ifBlank { "something still needs filling in" }}"
            else -> JSONObject().put("ok", false)
                .put("error", JSONObject().put("code", code.ifBlank { "failed" }).put("message", msg)).toString()
        }
    }

    suspend fun type(ref: String?, selector: String?, value: String, submit: Boolean): String {
        if (ref != null) checkRefOrStale(ref)?.let { return it }
        typeDelegate?.let { return it(ref, selector, value, submit) }
        val raw = port.eval("""(()=>{
        const forbidden=(e)=>{
            const t=(e.getAttribute('type')||'').toLowerCase();
            if(t==='password') return 'password field';
            const ac=(e.getAttribute('autocomplete')||'').toLowerCase().split(/\s+/).filter(Boolean);
            const badAc=['current-password','new-password','one-time-code','cc-number','cc-csc','cc-exp','cc-exp-month','cc-exp-year','cc-name','cc-type','transaction-amount','transaction-currency'];
            if(ac.some(a=>badAc.includes(a)||a.startsWith('cc-'))) return 'secret or payment autocomplete field';
            const hints=[e.getAttribute('name'),e.id,e.getAttribute('placeholder'),e.getAttribute('aria-label'),e.labels&&e.labels[0]?e.labels[0].innerText:''].filter(Boolean).join(' ').toLowerCase();
            const hay=' '+hints.replace(/[^a-z0-9]+/g,' ')+' ';
            const words=['password','passwd','passcode','one-time','one time','otp','2fa','mfa','verification code','verify code','security code','cvv','cvc','csc','card number','cardnumber','credit card','debit card','expiry','expiration date','pin'];
            for(const w of words){ if(hay.includes(' '+w+' ')) return 'secret or payment field'; }
            return null;
        };
        const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(x=>{ if(x.shadowRoot) roots.push(x.shadowRoot) });
        const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]);
        let e=null; const ref=${q(ref)}, sel=${q(selector)};
        if(ref) e=qa('[data-agent-ref="'+ref+'"]')[0];
        if(!e && sel) e=qa(sel)[0];
        if(!e) e=document.activeElement&&/INPUT|TEXTAREA/.test(document.activeElement.tagName)?document.activeElement:null;
        if(!e) return 'no match';
        const bad=forbidden(e);
        if(bad) return JSON.stringify({ok:false,error:{code:'forbidden_field',message:'browser_type never types into password, OTP or payment fields ('+bad+'). Use the vault for saved logins.'}});
        e.scrollIntoView({block:'center'}); e.focus(); e.dispatchEvent(new FocusEvent('focus',{bubbles:true}));
        const v=${q(value)};
        if(e.isContentEditable){ document.execCommand('selectAll'); document.execCommand('insertText',false,v); }
        else {
          const proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
          const setter=Object.getOwnPropertyDescriptor(proto,'value');
          setter.set.call(e,'');
          for(const ch of v){ e.dispatchEvent(new KeyboardEvent('keydown',{key:ch,bubbles:true})); setter.set.call(e,e.value+ch);
            e.dispatchEvent(new InputEvent('input',{bubbles:true,data:ch,inputType:'insertText'})); e.dispatchEvent(new KeyboardEvent('keyup',{key:ch,bubbles:true})); }
        }
        e.dispatchEvent(new Event('change',{bubbles:true})); e.dispatchEvent(new FocusEvent('blur',{bubbles:true}));
        if(${submit}){ const k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}; e.dispatchEvent(new KeyboardEvent('keydown',k)); e.dispatchEvent(new KeyboardEvent('keypress',k)); e.dispatchEvent(new KeyboardEvent('keyup',k));
          if(e.form){ const b=e.form.querySelector('[type=submit],button:not([type=button])'); if(b) b.click(); else if(e.form.requestSubmit) e.form.requestSubmit(); } }
        return 'typed into '+e.tagName.toLowerCase();
        })()""")
        if (submit) sleep(2_500)
        return raw
    }

    suspend fun pressKey(key: String): String {
        pressKeyDelegate?.let { return it(key) }
        val out = port.eval("""(()=>{const e=document.activeElement||document.body;const k={key:${q(key)},code:${q(key)},bubbles:true,keyCode:${q(key)}==='Enter'?13:${q(key)}==='Tab'?9:${q(key)}==='Escape'?27:0};
            e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
            if(${q(key)}==='Enter'&&e.form){const b=e.form.querySelector('[type=submit],button:not([type=button])'); if(b) b.click();}
            return 'pressed '+${q(key)}})()""")
        sleep(1_200)
        return out
    }

    suspend fun waitForText(text: String, seconds: Int): Boolean {
        waitDelegate?.let { return it(text, seconds) }
        repeat(seconds * 2) {
            if (port.eval("(document.body?document.body.innerText:'').toLowerCase().includes(${q(text.lowercase())})") == "true") return true
            sleep(500)
        }
        return false
    }

    private suspend fun navigateTo(url: String) {
        navigate?.invoke(url) ?: port.eval("(()=>{window.location.href=${q(url)};return 'ok'})()")
    }

    /**
     * Run validated script steps in order, stopping on the first error and returning the structured result with one
     * final snapshot. Navigation clears refs/diff state so a ref from the previous page is stale.
     */
    suspend fun executeScript(steps: List<ScriptStep>, snapshotChars: Int = 8_000): String {
        suspend fun err(step: Int, code: String, message: String): String = JSONObject().put("ok", false).put("completedSteps", step)
            .put("error", JSONObject().put("step", step).put("code", code).put("message", message)).put("snapshot", snapshot(snapshotChars)).toString()
        var done = 0
        onScriptedFlow(true)
        try {
            for (s in steps) {
                val a = s.args
                val failure: Pair<String, String>? = try {
                    when (s.op) {
                        "navigate" -> {
                            navigateTo(a.optString("url"))
                            clearRefs()
                            null
                        }
                        "click" -> {
                            val r = click(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optString("text").ifBlank { null })
                            structuredToolError(r) ?: if (r == "no match" || r.startsWith("that ")) "not_found" to r else null
                        }
                        "type" -> {
                            val ref = a.optString("ref").ifBlank { null }
                            val sel = a.optString("selector").ifBlank { null }
                            val targetError: Pair<String, String>? = when {
                                ref != null -> {
                                    val one = JSONObject().put("ref", ref).put("value", a.optString("text"))
                                    val f = BrowserFill.validate(JSONObject().put("fields", JSONArray().put(one)))
                                    if (f is BrowserFill.Check.Invalid) "forbidden_field" to f.error.message else null
                                }
                                sel != null -> BrowserFill.forbiddenReason("text", null, sel, sel, null, null)?.let {
                                    "forbidden_field" to "browser_script never types into secret or payment fields ($it)."
                                }
                                else -> "invalid_input" to "type needs ref or selector."
                            }
                            if (targetError != null) targetError else {
                                val r = type(ref, sel, a.optString("text"), false)
                                structuredToolError(r) ?: if (r == "no match") "not_found" to r else null
                            }
                        }
                        "press" -> {
                            val r = pressKey(a.optString("key", "Enter"))
                            if (r.startsWith("no match") || r.contains("unsupported")) "failed" to r else null
                        }
                        "selectOption" -> {
                            val r = selectOption(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optString("value").ifBlank { null }, a.optString("label").ifBlank { null })
                            if (r.optBoolean("ok")) null else errorPair(r, "select failed")
                        }
                        "setChecked" -> {
                            val r = setChecked(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optBoolean("checked"))
                            if (r.optBoolean("ok")) null else errorPair(r, "check failed")
                        }
                        "waitFor" -> {
                            if (waitForText(a.optString("text"), a.optInt("seconds", 15).coerceIn(1, 30))) null else "timeout" to "Text did not appear: ${a.optString("text")}"
                        }
                        "evaluate" -> {
                            val r = port.eval(a.optString("expr"))
                            if (r == "timeout" || r.startsWith("ERR ")) "failed" to r.take(300) else null
                        }
                        else -> "invalid_input" to "unknown op"
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    "failed" to (e.message ?: e::class.java.simpleName).take(300)
                }
                if (failure != null) return err(done, failure.first, failure.second)
                done++
            }
        } finally {
            onScriptedFlow(false)
        }
        return JSONObject().put("ok", true).put("completedSteps", done).put("snapshot", snapshot(snapshotChars)).toString()
    }

    private fun errorPair(o: JSONObject, fallbackMessage: String): Pair<String, String> {
        val e = o.optJSONObject("error")
        val code = e?.optString("code")?.takeIf { it.isNotBlank() }
            ?: o.optString("error").takeIf { it.isNotBlank() && it != "null" }
            ?: "failed"
        val msg = e?.optString("message")?.takeIf { it.isNotBlank() }
            ?: o.optString("message").takeIf { it.isNotBlank() }
            ?: fallbackMessage
        return code to msg
    }

    private fun structuredToolError(r: String): Pair<String, String>? {
        val t = r.trim()
        if (!t.startsWith("{")) return null
        val o = runCatching { JSONObject(t) }.getOrNull() ?: return null
        if (o.optBoolean("ok", true)) return null
        val err = o.optJSONObject("error")
        val code = err?.optString("code")?.takeIf { it.isNotBlank() } ?: o.optString("error").takeIf { it.isNotBlank() && it != "null" } ?: return null
        return code to (err?.optString("message") ?: o.optString("message"))
    }
}
