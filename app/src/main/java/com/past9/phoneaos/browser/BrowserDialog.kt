package com.past9.phoneaos.browser

import org.json.JSONObject

/**
 * A JS dialog (alert/confirm/prompt) waiting for the agent. It is never accepted automatically: an unanswered
 * dialog is dismissed after 30 seconds, replaced by a newer one on the same tab, or cancelled when that tab navigates.
 * Dialogs are handled without blocking the page's JavaScript: a document-start shim reports the dialog and returns a
 * safe default immediately (alert undefined, confirm false, prompt null), and the native WebChromeClient fallback
 * resolves immediately the same way for pages that ran before the shim.
 */
data class PendingJsDialog(val kind: String, val message: String, val defaultValue: String = "")

/** One resolved dialog, for debugging/tests: which dialog was shown, how it ended, and why. */
data class DialogRecord(
    val kind: String,
    val message: String,
    val action: String,
    val promptText: String,
    val reason: String,
    val at: Long = System.currentTimeMillis(),
)

/** Bounded per-engine journal of resolved dialogs so every reason (agent, timeout, navigation, ...) is recorded. */
class DialogJournal(private val max: Int = 32) {
    private val entries = ArrayDeque<DialogRecord>()

    @Synchronized
    fun record(kind: String, message: String, accept: Boolean, promptText: String, reason: String) {
        entries.addLast(DialogRecord(kind, message.take(200), if (accept) "accept" else "dismiss", promptText.take(200), reason))
        while (entries.size > max) entries.removeFirst()
    }

    @Synchronized fun recent(): List<DialogRecord> = entries.toList()
    @Synchronized fun last(): DialogRecord? = entries.lastOrNull()
    @Synchronized fun clear() = entries.clear()
}

object BrowserDialog {
    const val AUTO_DISMISS_MS = 30_000L
    val ACTIONS = setOf("accept", "dismiss")
    val KINDS = setOf("alert", "confirm", "prompt")

    /** One-line summary embedded in snapshots so the model knows a dialog is waiting. */
    fun summary(pending: PendingJsDialog?): String? = pending?.let { "${it.kind}: ${it.message}" }

    fun summaryBlock(pending: PendingJsDialog?): String? = summary(pending)?.let { "DIALOG $it" }

    fun json(pending: PendingJsDialog?): JSONObject? = pending?.let {
        JSONObject().put("kind", it.kind).put("message", it.message).put("defaultValue", it.defaultValue)
    }

    fun check(action: String, promptText: String?, pending: PendingJsDialog?): JSONObject {
        if (action !in ACTIONS) return err("invalid_input", "action must be accept or dismiss")
        if (pending == null) return err("no_dialog", "No dialog is waiting on this page.")
        if (promptText != null && pending.kind != "prompt") return err("invalid_input", "promptText only applies to a prompt dialog.")
        if (action == "accept" && promptText != null && promptText.length > 4_000) return err("invalid_input", "promptText is too long.")
        return JSONObject().put("ok", true).put("kind", pending.kind).put("action", action)
            .put("promptText", if (pending.kind == "prompt" && action == "accept") promptText ?: pending.defaultValue else "")
    }

    fun err(code: String, message: String): JSONObject = JSONObject().put("ok", false).put("error", code).put("message", message)
}

/**
 * Document-start shim replacing window.alert/confirm/prompt with non-blocking safe defaults that report the dialog
 * to the app. It never accepts: alert returns undefined, confirm returns false, prompt returns null.
 */
object DialogShim {
    val SHIM: String = """
        (function(){
          if (window.__aosDialogShim) return;
          window.__aosDialogShim = 1;
          function report(kind, message, def) {
            try {
              if (window.__aosDialog && typeof window.__aosDialog.report === 'function')
                window.__aosDialog.report(String(kind), String(message == null ? '' : message), String(def == null ? '' : def));
            } catch (e) {}
          }
          window.alert = function(message) { report('alert', message, ''); return undefined; };
          window.confirm = function(message) { report('confirm', message, ''); return false; };
          window.prompt = function(message, defaultValue) { report('prompt', message, defaultValue == null ? '' : defaultValue); return null; };
        })();
    """.trimIndent()
}
