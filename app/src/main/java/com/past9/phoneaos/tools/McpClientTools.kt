package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.mcp.McpClient
import com.past9.phoneaos.mcp.McpConfig
import com.past9.phoneaos.mcp.McpConfigValidator
import com.past9.phoneaos.mcp.McpServerStore
import com.past9.phoneaos.policy.PolicyGate
import com.past9.phoneaos.policy.PolicyRequest
import com.past9.phoneaos.policy.PolicyStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Resolve stdio commands against the downloaded Node runtime pack when running on the phone. */
private fun mcpCommandLine(context: Context?, config: McpConfig): List<String> {
    val raw = config.command?.trim().orEmpty()
    if (raw.isEmpty()) return emptyList()
    var first = raw
    if (context != null && config.transport.trim().lowercase() == "stdio" && !raw.contains('/') && !raw.contains('\\')) {
        val runtimeBin = com.past9.phoneaos.runtime.RuntimePacks.root(context).resolve("bin")
        val candidate = File(runtimeBin, raw)
        if (candidate.isFile) first = candidate.path
    }
    return listOf(first) + config.args
}

private fun parseObject(value: Any?, what: String): JSONObject? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> value
    is String -> if (value.isBlank()) null else runCatching { JSONObject(value) }.getOrNull() ?: throw IllegalArgumentException("$what must be a JSON object")
    else -> throw IllegalArgumentException("$what must be a JSON object")
}

private fun stringMap(value: Any?, what: String): Map<String, String> {
    val o = parseObject(value, what) ?: return emptyMap()
    return o.keys().asSequence().associateWith { k ->
        val v = o.opt(k)
        if (v !is String) throw IllegalArgumentException("$what values must be strings")
        v
    }
}

private fun stringList(value: Any?, what: String): List<String> {
    val arr: JSONArray = when (value) {
        null, JSONObject.NULL -> return emptyList()
        is JSONArray -> value
        is String -> if (value.isBlank()) return emptyList() else runCatching { JSONArray(value) }.getOrNull() ?: throw IllegalArgumentException("$what must be a JSON array of strings")
        else -> throw IllegalArgumentException("$what must be a JSON array of strings")
    }
    return (0 until arr.length()).map { i ->
        val v = arr.opt(i)
        if (v !is String) throw IllegalArgumentException("$what must be an array of strings")
        v
    }
}

private fun secretValues(config: McpConfig): List<String> {
    val raw = (config.headers.values + config.env.values).map { it.trim() }.filter { it.isNotEmpty() }
    // Redact whole values and long token pieces (for "Bearer <token>" headers the token itself may be echoed).
    return raw.flatMap { v -> listOf(v) + v.split(Regex("\\s+")).filter { it.length >= 6 } }
        .filter { it.length >= 4 }.distinct().sortedByDescending { it.length }
}

private fun redact(text: String, secrets: List<String>): String {
    var out = text
    secrets.forEach { secret -> if (secret.isNotEmpty() && secret in out) out = out.replace(secret, "***") }
    return out
}

class McpServerAddTool(private val store: McpServerStore, private val context: Context? = null) : Tool {
    override val spec = ToolSpec("mcp_server_add",
        "Configure an outbound MCP server over HTTP, SSE or stdio after probing its initialize and tools/list (paginated, capped at 10000 tools, schema loop checks). On the phone stdio uses the downloaded Node runtime pack (node/npx on its bin path); other commands run as the app user. Headers and env values are stored encrypted and never returned or shown; config is returned masked. Pass enabled: true only after the user explicitly enabled calls to this server. Feature-flagged off by default.",
        schema(listOf("name"),
            "name" to str("A short unique name for this MCP server"),
            "transport" to enumOf("Transport: http, sse or stdio", "http", "sse", "stdio"),
            "url" to str("http(s) URL of the MCP endpoint (plain http is only allowed on loopback)"),
            "headers" to JSONObject().put("type", "object").put("description", "Optional HTTP headers (values are secrets, stored encrypted and masked in results)"),
            "env" to JSONObject().put("type", "object").put("description", "Optional environment values (secrets, stored encrypted and masked in results)"),
            "command" to str("Executable for a stdio MCP server (e.g. node or npx; resolved from the Node runtime pack when available)"),
            "args" to strList("Arguments for a stdio MCP server's command"),
            "env_passthrough" to strList("Optional env variable names passed through; only safe non-secret names are allowed"),
            "enabled" to bool("Explicit user enablement for mcp_client_call (default false)"),
            "config" to JSONObject().put("type", "object").put("description", "Optional config JSON {transport,url,headers,env,args,envPassthrough,enabled}; top-level fields override it"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val base = runCatching { parseObject(if (input.has("config")) input.opt("config") else null, "config") ?: JSONObject() }.getOrElse { return "invalid_input: ${it.message}" }
        fun pick(key: String): Any? = if (input.has(key)) input.opt(key) else base.opt(key)
        val raw = runCatching {
            McpConfig(
                id = input.optString("id", base.optString("id")),
                name = input.optString("name", base.optString("name")).trim(),
                transport = input.optString("transport", base.optString("transport")).trim().ifEmpty { "http" },
                url = pick("url")?.takeUnless { it == JSONObject.NULL }?.toString(),
                command = pick("command")?.takeUnless { it == JSONObject.NULL }?.toString(),
                args = stringList(pick("args"), "args"),
                env = stringMap(pick("env"), "env"),
                envPassthrough = stringList(pick("env_passthrough") ?: pick("envPassthrough"), "envPassthrough"),
                headers = stringMap(pick("headers"), "headers"),
                enabled = when (val e = pick("enabled") ?: pick("enable")) { is Boolean -> e; is String -> e.equals("true", true); else -> false },
            )
        }.getOrElse { return "invalid_input: ${it.message}" }
        val secrets = secretValues(raw)
        // Enabling calls is a user decision, never the model's: ask outside the model and default off.
        val enabled = if (raw.enabled) {
            val answer = ctx.ask(
                "APPROVAL|Enable calls to MCP server ${raw.name}?|URL: ${raw.url ?: "(none)"}. The server will receive tool-call arguments only when policy also allows each call.",
                listOf("Enable", "Keep disabled"),
            )
            answer == "Enable"
        } else false
        val approved = raw.copy(enabled = enabled)
        return try {
            val record = store.add(approved) { config ->
                McpClient(config, commandLine = { c -> mcpCommandLine(context, c) }).use { it.probe() }
            }
            val result = record.maskedJson().put("secretStored", true)
            redact(result.toString(), secrets)
        } catch (e: Exception) {
            val msg = redact(e.message ?: e::class.java.simpleName, secrets)
            "error: $msg"
        }
    }
}

class McpServerListTool(private val store: McpServerStore) : Tool {
    override val spec = ToolSpec("mcp_server_list",
        "List configured outbound MCP servers with their masked config (header/env names only, never values), enabled flag and probed tool names. Feature-flagged off by default.",
        schema(emptyList()),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val arr = JSONArray()
        store.list().forEach { arr.put(it.maskedJson()) }
        return JSONObject().put("servers", arr).toString()
    }
}

class McpServerRemoveTool(private val store: McpServerStore) : Tool {
    override val spec = ToolSpec("mcp_server_remove",
        "Remove a configured outbound MCP server by id or name and clear its encrypted headers/env secret. Feature-flagged off by default.",
        schema(listOf("id"),
            "id" to str("Server id or name"),
            "name" to str("Server name (alternative to id)"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("id").trim().ifEmpty { input.optString("name").trim() }
        if (ref.isEmpty()) return "invalid_input: id or name is required"
        val removed = store.remove(ref)
        return JSONObject().put("removed", removed).put("id", ref).toString()
    }
}

class McpClientCallTool(
    private val store: McpServerStore,
    private val policy: PolicyStore,
    private val gate: PolicyGate = PolicyGate(policy),
    private val context: Context? = null,
) : Tool {
    override val spec = ToolSpec("mcp_client_call",
        "Call one tool on an enabled outbound MCP server. Requires the server to be explicitly enabled and passes the local autonomy policy (deny blocks; ask shows an approval card). Stored secrets are applied only on the phone and redacted from the result. Feature-flagged off by default.",
        schema(listOf("server", "tool"),
            "server" to str("Server id or name from mcp_server_list"),
            "tool" to str("Tool name from the server's probed tools"),
            "arguments" to JSONObject().put("type", "object").put("description", "Arguments object for the MCP tool (default {})"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("server").trim()
        val toolName = input.optString("tool").trim()
        if (ref.isEmpty() || toolName.isEmpty()) return "invalid_input: server and tool are required"
        val record = store.get(ref) ?: return "not_found: no MCP server called \"$ref\""
        if (!record.enabled) return "not enabled: this MCP server is disabled; ask the user to enable it explicitly before calling."
        if (record.tools.isNotEmpty() && toolName !in record.tools) return "unknown_tool: $toolName is not in this server's probed tool list"
        val args = runCatching { parseObject(if (input.has("arguments")) input.opt("arguments") else null, "arguments") ?: JSONObject() }
            .getOrElse { return "invalid_input: ${it.message}" }
        val outcome = gate.check(PolicyRequest("mcp_client_call", "call", external = true))
        when (outcome.decision) {
            "deny" -> return "denied: ${outcome.reason}"
            "ask" -> {
                val answer = ctx.ask("APPROVAL|Call MCP tool ${record.name}/$toolName|Server: ${record.name}; tool: $toolName; arguments are sent to the configured MCP server.", listOf("Approve", "Decline"))
                if (answer != "Approve") return if (answer == null) "denied: no interactive answer in a background run." else "denied: the user declined this MCP call."
            }
        }
        val config = store.configFor(record)
        val secrets = secretValues(config)
        return try {
            val result = McpClient(config, commandLine = { c -> mcpCommandLine(context, c) }).use { client ->
                client.initialize()
                client.callTool(toolName, args)
            }
            val content = result.optJSONArray("content")
            val text = if (content != null && content.length() > 0) {
                (0 until content.length()).mapNotNull { i ->
                    val part = content.optJSONObject(i) ?: return@mapNotNull null
                    when (part.optString("type")) {
                        "text" -> part.optString("text")
                        else -> part.optString("text").ifBlank { null }
                    }
                }.joinToString("\n").ifBlank { result.toString() }
            } else {
                result.opt("structuredContent")?.toString() ?: result.toString()
            }
            val clipped = if (text.length > 20_000) text.take(20_000) + "\n…(cut, ${text.length} chars total)" else text
            val isError = result.optBoolean("isError", false)
            redact(if (isError) "error: $clipped" else clipped, secrets)
        } catch (e: Exception) {
            "error: ${redact(e.message ?: e::class.java.simpleName, secrets)}"
        }
    }
}

/** The outbound MCP tool set, registered only while the P2.1 feature flag is on. */
object McpClientTools {
    fun all(settings: SettingsStore, context: Context? = null): List<Tool> {
        val store = McpServerStore(settings)
        val policy = PolicyStore(settings)
        return listOf(McpServerAddTool(store, context), McpServerRemoveTool(store), McpServerListTool(store), McpClientCallTool(store, policy, context = context))
    }
}
