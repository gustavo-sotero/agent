package com.past9.phoneaos.browser

import org.json.JSONObject

/**
 * A JS dialog (alert/confirm/prompt) waiting for the agent. It is never accepted automatically: an unanswered
 * dialog is dismissed after 30 seconds, replaced by a newer one on the same tab, or cancelled when that tab navigates.
 * Limitation: while WebView waits for a JS dialog result, the page's JavaScript may be paused; returning true from
 * the WebChromeClient callback suppresses the system dialog but does not resume the page until we call result.cancel()
 * / confirm(). We do that on timeout, replacement, popup close and navigation so the tab never stays stuck.
 */
data class PendingJsDialog(val kind: String, val message: String, val defaultValue: String = "")

object BrowserDialog {
    const val AUTO_DISMISS_MS = 30_000L
    val ACTIONS = setOf("accept", "dismiss")

    /** One-line summary embedded in snapshots so the model knows a dialog is waiting. */
    fun summary(pending: PendingJsDialog?): String? = pending?.let { "${it.kind}: ${it.message}" }

    fun summaryBlock(pending: PendingJsDialog?): String? = summary(pending)?.let { "DIALOG $it" }

    fun json(pending: PendingJsDialog?): JSONObject? = pending?.let {
        JSONObject().put("kind", it.kind).put("message", it.message).put("defaultValue", it.defaultValue)
    }

    fun check(action: String, promptText: String?, pending: PendingJsDialog?): JSONObject {
        if (action !in ACTIONS) return err("invalid_input", "action must be accept or dismiss")
        if (pending == null) return err("no_dialog", "No dialog is waiting on this page.")
        if (promptText != null && action != "accept") return err("invalid_input", "promptText only applies when accepting a prompt dialog.")
        if (promptText != null && pending.kind != "prompt") return err("invalid_input", "promptText only applies to a prompt dialog.")
        if (action == "accept" && promptText != null && promptText.length > 4_000) return err("invalid_input", "promptText is too long.")
        return JSONObject().put("ok", true).put("kind", pending.kind).put("action", action)
            .put("promptText", if (pending.kind == "prompt" && action == "accept") promptText ?: pending.defaultValue else "")
    }

    fun err(code: String, message: String): JSONObject = JSONObject().put("ok", false).put("error", code).put("message", message)
}

/**
 * Testable per-tab queue behind [BrowserDialog]. The caller owns the timer (a main-thread postDelayed on the
 * WebView); [timeout] ignores a stale timer token so a replaced dialog is never cancelled by its old timer.
 * Keys are weak so a destroyed popup WebView is not kept alive by a forgotten dialog slot.
 */
class DialogQueue<K : Any> {
    data class Entry<V>(val pending: PendingJsDialog, val token: Int, val answer: (Boolean, String) -> Unit)

    private val slots = java.util.WeakHashMap<K, Entry<K>>()
    private var nextToken = 0

    /** Store a dialog for [key]. Returns the new token and the dialog it replaced (dismiss it with false). */
    @Synchronized
    fun put(key: K, pending: PendingJsDialog, answer: (Boolean, String) -> Unit): Pair<Int, Entry<K>?> {
        val token = ++nextToken
        val previous = slots.put(key, Entry(pending, token, answer))
        return token to previous
    }

    @Synchronized
    fun current(key: K): Entry<K>? = slots[key]

    /** Remove the current dialog for [key], if any. */
    @Synchronized
    fun remove(key: K): Entry<K>? = slots.remove(key)

    /** Return and remove only if [token] is still the current dialog (an old 30 s timer cannot dismiss a newer one). */
    @Synchronized
    fun timeout(key: K, token: Int): Entry<K>? {
        val entry = current(key) ?: return null
        if (entry.token != token) return null
        slots.remove(key)
        return entry
    }

    @Synchronized
    fun clear() = slots.clear()
}
