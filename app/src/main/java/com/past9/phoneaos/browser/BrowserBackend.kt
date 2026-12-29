package com.past9.phoneaos.browser

import org.json.JSONObject

/**
 * Backend-neutral browser contract shared by the phone WebView path and the optional persistent server
 * browser. Both speak the same snapshot/fill/script rules (BrowserFill/BrowserScript/BrowserSnapshot), so the
 * agent gets the same safety checks whichever backend runs the page.
 */
interface BrowserBackend {
    /** "phone" or "server". */
    val where: String

    suspend fun open(url: String, profile: String? = null): String
    suspend fun snapshot(mode: String = "auto", maxChars: Int = 14_000): String
    suspend fun fill(input: JSONObject): String
    suspend fun script(input: JSONObject): String
    suspend fun select(ref: String?, selector: String?, value: String?, label: String?): JSONObject
    suspend fun check(ref: String?, selector: String?, checked: Boolean): JSONObject
    suspend fun dialog(action: String, promptText: String?): JSONObject

    /** Action helpers routed through the same backend; tools never bypass the server contract once it is active. */
    suspend fun click(ref: String?, selector: String?, text: String?): String =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", "unsupported_remote_action").put("message", "click is not supported by this backend")).toString()

    suspend fun type(ref: String?, selector: String?, text: String, submit: Boolean): String =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", "unsupported_remote_action").put("message", "type is not supported by this backend")).toString()

    suspend fun pressKey(key: String): String =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", "unsupported_remote_action").put("message", "key is not supported by this backend")).toString()

    suspend fun waitFor(text: String, seconds: Int): Boolean = false
    suspend fun scroll(down: Boolean): String =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", "unsupported_remote_action").put("message", "scroll is not supported by this backend")).toString()

    suspend fun back(): String =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", "unsupported_remote_action").put("message", "back is not supported by this backend")).toString()

    suspend fun hover(ref: String?, selector: String?): JSONObject =
        JSONObject().put("ok", false).put("error", "unsupported_remote_action").put("message", "hover is not supported by this backend")

    suspend fun drag(fromRef: String?, toRef: String?, fromSelector: String?, toSelector: String?): JSONObject =
        JSONObject().put("ok", false).put("error", "unsupported_remote_action").put("message", "drag is not supported by this backend")
}

/**
 * Pure routing rule for browser_open's optional `where` parameter: phone is the default, server needs a
 * configured personal server, and both "no server" and unknown values fall back to the phone with an honest note.
 */
object BrowserWhere {
    const val FALLBACK_NOTE = "Personal server is not configured; opened on the phone browser instead. Connect a server in Settings > Server to use the server browser."
    const val FLAG_OFF_NOTE = "Remote browser is off in Settings > Server; opened on the phone browser instead. Turn on Navegador remoto to use the server browser."
    data class Decision(val useServer: Boolean, val where: String, val note: String?)

    fun decide(where: String?, serverConfigured: Boolean, flagEnabled: Boolean = true): Decision {
        val w = where.orEmpty().trim().lowercase().ifEmpty { "phone" }
        return when (w) {
            "phone" -> Decision(false, "phone", null)
            "server" -> when {
                !serverConfigured -> Decision(false, "phone", FALLBACK_NOTE)
                !flagEnabled -> Decision(false, "phone", FLAG_OFF_NOTE)
                else -> Decision(true, "server", null)
            }
            else -> Decision(false, "phone", "Unknown browser where '$where'; opened on the phone browser instead.")
        }
    }
}
