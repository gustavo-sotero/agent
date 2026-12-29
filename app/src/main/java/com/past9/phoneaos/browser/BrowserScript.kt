package com.past9.phoneaos.browser

import org.json.JSONObject

/** Bounded multi-step browser sequence: max 20 steps, stops on the first error, one final snapshot. */
data class ScriptStep(val index: Int, val op: String, val args: JSONObject)

object BrowserScript {
    const val MAX_STEPS = 20
    const val MAX_EVAL_LENGTH = 300
    const val WAIT_DEFAULT_SECONDS = 15
    const val WAIT_MAX_SECONDS = 30
    val OPS = setOf("navigate", "click", "type", "press", "selectOption", "setChecked", "waitFor", "evaluate")
    private val STEP_KEYS = mapOf(
        "navigate" to setOf("op", "url"),
        "click" to setOf("op", "ref", "selector", "text"),
        "type" to setOf("op", "ref", "selector", "text", "value"),
        "press" to setOf("op", "key"),
        "selectOption" to setOf("op", "ref", "selector", "value", "label"),
        "setChecked" to setOf("op", "ref", "selector", "checked"),
        "waitFor" to setOf("op", "text", "seconds"),
        "evaluate" to setOf("op", "expr", "expression"),
    )

    /** Only read-only document properties may be chained; no calls, brackets, templates or constructors. */
    private val SAFE_DOM_PROPS = setOf(
        "title", "body", "head", "documentElement", "URL", "domain", "referrer", "readyState", "doctype",
        "innerText", "textContent", "outerHTML", "innerHTML", "value", "href", "tagName", "id", "className",
        "children", "childElementCount", "firstElementChild", "lastElementChild", "activeElement",
        "forms", "images", "links", "scripts", "style", "dataset", "lang", "dir", "name", "placeholder",
        "type", "checked", "disabled", "selected", "selectedIndex", "options", "length", "src", "alt",
    )
    private val DOTTED_DOCUMENT = Regex("^document(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*$")

    private sealed class Check0 { data object Ok : Check0(); data class Bad(val code: String, val message: String) : Check0() }

    sealed class Check { data class Ok(val steps: List<ScriptStep>) : Check(); data class Invalid(val code: String, val message: String) : Check() }

    /** Strict read-only DOM expression allowlist. Returns null when valid, else why it is refused. */
    fun validateEval(expr: String): String? {
        val e = expr.trim()
        if (e.isEmpty()) return "evaluate needs expr"
        if (e.length > MAX_EVAL_LENGTH) return "evaluate expression is too long (max $MAX_EVAL_LENGTH characters)"
        if (e == "document") return null
        if (!DOTTED_DOCUMENT.matches(e)) return "evaluate only accepts a read-only dotted document property chain (e.g. document.title, document.body.innerText)"
        val parts = e.split('.')
        for (p in parts.drop(1)) if (p !in SAFE_DOM_PROPS) return "evaluate property '$p' is not allowed"
        return null
    }

    fun validate(input: JSONObject): Check {
        val arr = input.optJSONArray("steps") ?: return Check.Invalid("invalid_input", "steps is required")
        if (arr.length() == 0) return Check.Invalid("invalid_input", "steps is empty")
        if (arr.length() > MAX_STEPS) return Check.Invalid("too_many_steps", "At most $MAX_STEPS steps are allowed.")
        val out = mutableListOf<ScriptStep>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: return Check.Invalid("invalid_input", "Step $i is not an object.")
            val op = s.optString("op")
            if (op !in OPS) return Check.Invalid("invalid_input", "Step $i has unknown op '$op'.")
            val allowed = STEP_KEYS.getValue(op)
            val unknown = s.keys().asSequence().firstOrNull { it !in allowed }
            if (unknown != null) return Check.Invalid("invalid_input", "Step $i $op has unknown field '$unknown'.")
            val args = JSONObject()
            when (op) {
                "navigate" -> s.optString("url").trim().takeIf { it.isNotEmpty() }?.let { args.put("url", it) }
                    ?: return Check.Invalid("invalid_input", "Step $i navigate needs url.")
                "click" -> if (!copyTarget(s, args, includeText = true)) return Check.Invalid("invalid_input", "Step $i click needs ref, selector or text.")
                "type" -> {
                    if (!copyTarget(s, args, includeText = false)) return Check.Invalid("invalid_input", "Step $i type needs ref or selector.")
                    if (!s.has("text") && !s.has("value")) return Check.Invalid("invalid_input", "Step $i type needs text.")
                    val text = s.optString("text", s.optString("value"))
                    val selector = args.optString("selector").trim()
                    if (selector.isNotEmpty()) {
                        BrowserFill.forbiddenReason("text", null, selector, selector, null, null)?.let { reason ->
                            return Check.Invalid("forbidden_field", "Step $i type never targets password, OTP or payment fields ($reason).")
                        }
                    }
                    args.put("text", text)
                }
                "press" -> s.optString("key", "Enter").takeIf { it in setOf("Enter", "Tab", "Escape") }?.let { args.put("key", it) }
                    ?: return Check.Invalid("invalid_input", "Step $i press key must be Enter, Tab or Escape.")
                "selectOption" -> {
                    if (!copyTarget(s, args, includeText = false)) return Check.Invalid("invalid_input", "Step $i selectOption needs ref or selector.")
                    args.put("value", s.optString("value")); args.put("label", s.optString("label"))
                }
                "setChecked" -> {
                    if (!copyTarget(s, args, includeText = false)) return Check.Invalid("invalid_input", "Step $i setChecked needs ref or selector.")
                    if (!s.has("checked")) return Check.Invalid("invalid_input", "Step $i setChecked needs checked.")
                    args.put("checked", s.optBoolean("checked"))
                }
                "waitFor" -> {
                    val text = s.optString("text").trim().takeIf { it.isNotEmpty() }
                        ?: return Check.Invalid("invalid_input", "Step $i waitFor needs text.")
                    args.put("text", text)
                    val rawSeconds = if (s.has("seconds")) s.opt("seconds") else WAIT_DEFAULT_SECONDS
                    if (rawSeconds !is Number) return Check.Invalid("invalid_input", "Step $i waitFor seconds must be a number.")
                    args.put("seconds", rawSeconds.toInt().coerceIn(1, WAIT_MAX_SECONDS))
                }
                "evaluate" -> {
                    val expr = s.optString("expr").ifBlank { s.optString("expression") }.trim()
                    if (expr.isEmpty()) return Check.Invalid("invalid_input", "Step $i evaluate needs expr.")
                    validateEval(expr)?.let { return Check.Invalid("invalid_input", "Step $i $it.") }
                    args.put("expr", expr)
                }
            }
            if (op == "selectOption") {
                if (args.optString("value").isBlank() && args.optString("label").isBlank()) return Check.Invalid("invalid_input", "Step $i selectOption needs value or label.")
            }
            out += ScriptStep(i, op, args)
        }
        return Check.Ok(out)
    }

    private fun copyTarget(s: JSONObject, args: JSONObject, includeText: Boolean): Boolean {
        var ok = false
        for (k in listOf("ref", "selector") + (if (includeText) listOf("text") else emptyList())) {
            val v = s.optString(k).trim()
            if (v.isNotEmpty()) { args.put(k, v); ok = true }
        }
        return ok
    }
}
