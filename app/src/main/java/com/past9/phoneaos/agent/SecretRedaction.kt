package com.past9.phoneaos.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Redacts secret-shaped tool arguments and matching result echoes before the model call, chat/turn persistence,
 * activity events, approval cards and logs. The tool itself still receives the original arguments in memory.
 */
object SecretRedaction {
    const val MASK = "***"

    private val BANNED_WORDS = setOf(
        "password", "passwd", "passphrase", "secret", "token", "cvv", "cvc", "csc", "pan", "otp", "totp",
        "card", "pin", "apikey", "authorization", "cookie", "credential",
    )

    private val SECRET_CONTAINER_KEYS = setOf("headers", "env", "environment")

    /** True for a key whose value is always a secret (password/token/card/etc. or an HTTP header map). */
    fun isSecretKey(key: String): Boolean {
        val snake = key.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
        val words = snake.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (words.any { it in BANNED_WORDS }) return true
        val compact = key.lowercase()
        return listOf("password", "passphrase", "secret", "token", "creditcard", "cardnumber", "securitycode", "onetimecode", "apikey", "cvv", "cvc").any { compact.contains(it) }
    }

    private fun isSecretContainer(tool: String, key: String): Boolean {
        if (key.lowercase() in SECRET_CONTAINER_KEYS) return true
        // MCP server config wraps headers/env under `config`.
        return tool == "mcp_server_add" && key.equals("headers", true)
    }

    /** Values that must never be echoed into history, results, cards or logs from this tool call. */
    fun secretsOf(tool: String, input: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        collectSecrets(tool, input, out)
        return out.flatMap { v -> listOf(v) + v.split(Regex("\\s+")).filter { it.length >= 6 } }
            .map { it.trim() }.filter { it.length >= 4 && it != MASK }
            .distinct().sortedByDescending { it.length }
    }

    private fun collectSecrets(tool: String, input: JSONObject, out: MutableSet<String>) {
        for (k in input.keys()) {
            val v = input.opt(k)
            if (isSecretKey(k)) {
                collectStrings(v, out)
            } else if (isSecretContainer(tool, k)) {
                collectStrings(v, out)
            } else if (k.equals("config", true) && v is JSONObject) {
                collectSecrets(tool, v, out)
            } else if (k.equals("arguments", true) && v is JSONObject) {
                collectSecrets(tool, v, out)
            }
        }
    }

    private fun collectStrings(v: Any?, out: MutableSet<String>) {
        when (v) {
            is String -> if (v.isNotBlank()) out += v
            is JSONObject -> for (k in v.keys()) collectStrings(v.opt(k), out)
            is JSONArray -> for (i in 0 until v.length()) collectStrings(v.opt(i), out)
        }
    }

    /** Redacted copy for persistence/history/events. */
    fun sanitizeCall(call: Block.ToolCall): Block.ToolCall = call.copy(input = sanitizeInput(call.name, call.input))

    fun sanitizeMessage(msg: Msg): Msg {
        if (msg.toolCalls.isEmpty()) return msg
        return msg.copy(blocks = msg.blocks.map { if (it is Block.ToolCall) sanitizeCall(it) else it })
    }

    fun sanitizeInput(tool: String, input: JSONObject): JSONObject = redactObject(tool, input, secretContainer = false)

    private fun redactObject(tool: String, o: JSONObject, secretContainer: Boolean): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) {
            val v = o.opt(k)
            when {
                secretContainer -> out.put(k, MASK)
                isSecretKey(k) || isSecretContainer(tool, k) -> out.put(k, maskValue(v, forceAll = true))
                k.equals("config", true) && v is JSONObject -> out.put(k, redactObject(tool, v, secretContainer = false))
                k.equals("arguments", true) && v is JSONObject -> out.put(k, redactObject(tool, v, secretContainer = false))
                v is JSONObject -> out.put(k, redactObject(tool, v, secretContainer = false))
                v is JSONArray -> out.put(k, redactArray(tool, v))
                else -> out.put(k, v)
            }
        }
        return out
    }

    private fun redactArray(tool: String, arr: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            out.put(when (v) {
                is JSONObject -> redactObject(tool, v, secretContainer = false)
                is JSONArray -> redactArray(tool, v)
                else -> v
            })
        }
        return out
    }

    private fun maskValue(v: Any?, forceAll: Boolean): Any? = when (v) {
        is JSONObject -> JSONObject().also { out ->
            for (k in v.keys()) {
                val item = v.opt(k)
                out.put(k, if (forceAll) MASK else maskValue(item, false))
            }
        }
        is JSONArray -> JSONArray().also { out ->
            for (i in 0 until v.length()) out.put(if (forceAll) MASK else maskValue(v.opt(i), false))
        }
        JSONObject.NULL -> JSONObject.NULL
        null -> JSONObject.NULL
        else -> MASK
    }

    fun redactText(text: String, secrets: List<String>): String {
        var out = text
        for (s in secrets) if (s.isNotEmpty() && out.contains(s)) out = out.replace(s, MASK)
        return out
    }
}
