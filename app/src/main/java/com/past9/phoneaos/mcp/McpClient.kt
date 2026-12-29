package com.past9.phoneaos.mcp

import com.past9.phoneaos.agent.HttpPolicy
import com.past9.phoneaos.agent.sharedHttp
import com.past9.phoneaos.data.SettingsStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One configured outbound MCP server. headers/env hold real secrets only in memory; metadata is masked. */
data class McpConfig(
    val id: String = "",
    val name: String,
    val transport: String = "http",
    val url: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val envPassthrough: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = false,
)

class McpClientException(val code: String, message: String) : Exception(message)

data class McpTool(val name: String, val description: String, val inputSchema: JSONObject)
data class McpProbeResult(val protocolVersion: String, val serverInfo: JSONObject, val tools: List<McpTool>)

/** Validates outbound MCP configuration before anything is probed or stored. */
object McpConfigValidator {
    const val MAX_TOOLS = 10_000
    private val HEADER_NAME = Regex("^[A-Za-z0-9!#$%&'*+\\-.^_`|~]+$")
    private val ENV_NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val SECRETISH = Regex("(?i)(key|token|secret|pass|auth|cookie|credential)")
    private val ID = Regex("^[A-Za-z0-9_.-]{1,80}$")

    fun validate(config: McpConfig): String? {
        if (config.name.isBlank() || config.name.length > 80) return "name is required (1-80 characters)"
        if (config.id.isNotBlank() && !ID.matches(config.id)) return "id is invalid"
        val transport = config.transport.trim().lowercase()
        if (transport !in setOf("http", "sse", "stdio")) return "transport must be http, sse or stdio"
        if (transport == "stdio") {
            val command = config.command?.trim().orEmpty()
            if (command.isEmpty()) return "command is required for a stdio MCP server"
            if (command.length > 512) return "command is too long"
            if (command.any { it == '\u0000' || it == '\r' || it == '\n' }) return "command is invalid"
            if (config.url?.isNotBlank() == true) return "url is not used for a stdio MCP server"
            if (config.headers.isNotEmpty()) return "headers are not used for a stdio MCP server"
        } else {
            val url = config.url?.trim().orEmpty()
            if (url.isEmpty()) return "url is required for an $transport MCP server"
            if (url.length > 2048) return "url is too long"
            val uri = runCatching { URI(url) }.getOrNull() ?: return "url is not a valid address"
            if (uri.scheme?.lowercase() !in setOf("http", "https")) return "url must start with http:// or https://"
            if (uri.host.isNullOrBlank()) return "url needs a host"
            if (uri.userInfo != null) return "url must not include credentials"
            if (uri.fragment != null) return "url must not include a fragment"
            // Plain http is only allowed for this phone itself (loopback), matching the app's provider HTTP policy.
            HttpPolicy.blockReason(url, HttpPolicy.isLoopback(url))?.let { return it }
        }
        if (config.headers.size > 32) return "too many headers"
        var headerBytes = 0
        config.headers.forEach { (k, v) ->
            if (!HEADER_NAME.matches(k)) return "header name is invalid: ${k.take(40)}"
            if (v.any { it == '\r' || it == '\n' || it == '\u0000' }) return "header value is invalid: ${k.take(40)}"
            if (k.equals("host", true) || k.equals("content-length", true)) return "header not allowed: $k"
            headerBytes += k.length + v.length
        }
        if (headerBytes > 16_384) return "headers are too large"
        if (config.env.size > 64) return "too many env entries"
        var envBytes = 0
        config.env.forEach { (k, v) ->
            if (!ENV_NAME.matches(k)) return "env name is invalid: ${k.take(40)}"
            if (v.any { it == '\u0000' }) return "env value is invalid: ${k.take(40)}"
            envBytes += k.length + v.length
        }
        if (envBytes > 16_384) return "env is too large"
        if (config.envPassthrough.size > 32) return "envPassthrough allows at most 32 names"
        config.envPassthrough.forEach { name ->
            if (!ENV_NAME.matches(name)) return "envPassthrough name is invalid: ${name.take(40)}"
            if (SECRETISH.containsMatchIn(name)) return "envPassthrough refuses secret-like name: ${name.take(40)}"
        }
        if (config.args.size > 64) return "too many args"
        if (config.args.sumOf { it.length } > 8192) return "args are too large"
        if (config.args.any { it.contains('\u0000') }) return "args contain a NUL character"
        return null
    }
}

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private val SSE_MEDIA_HEADER = "application/json, text/event-stream"

private fun defaultHttp(): OkHttpClient = sharedHttp.newBuilder()
    .followRedirects(false).followSslRedirects(false)
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
    .build()

/**
 * Minimal MCP client over Streamable HTTP (JSON or SSE responses). One instance owns one session:
 * [probe] runs initialize + paginated tools/list, [callTool] runs initialize + tools/call.
 */
class McpClient(
    private val config: McpConfig,
    private val http: OkHttpClient = defaultHttp(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val commandLine: (McpConfig) -> List<String> = { c -> listOf(c.command?.trim().orEmpty()) + c.args },
    private val processStarter: (List<String>, Map<String, String>) -> Process = { cmd, env ->
        val pb = ProcessBuilder(cmd)
        pb.environment().putAll(env)
        val exeDir = cmd.firstOrNull()?.let { File(it).parentFile }
        if (exeDir != null) pb.environment()["PATH"] = exeDir.path + File.pathSeparator + pb.environment()["PATH"].orEmpty()
        pb.start()
    },
) : java.io.Closeable {
    private var sessionId: String? = null
    private var initialized = false
    private var nextId = 1
    private var stdio: StdioSession? = null

    private inner class StdioSession {
        val process: Process = run {
            val cmd = commandLine(config)
            if (cmd.isEmpty() || cmd.first().isBlank()) throw McpClientException("invalid_config", "stdio MCP server has no command")
            val env = LinkedHashMap<String, String>()
            config.envPassthrough.forEach { name -> System.getenv(name)?.let { env[name] = it } }
            env.putAll(config.env)
            try { processStarter(cmd, env) } catch (e: Exception) {
                throw McpClientException("stdio_start_failed", "could not start stdio MCP server: ${e.message?.take(200) ?: "process error"}")
            }
        }
        private val writer = process.outputStream.bufferedWriter()
        private val lines = java.util.concurrent.LinkedBlockingQueue<String>()
        @Volatile private var stderrTail = ""
        private val reader = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { lines.offer(it) } }
        }.apply { isDaemon = true; name = "mcp-stdio-reader"; start() }
        private val errReader = Thread {
            runCatching { process.errorStream.bufferedReader().forEachLine { line ->
                stderrTail = (stderrTail + line + "\n").takeLast(2000)
            } }
        }.apply { isDaemon = true; name = "mcp-stdio-stderr"; start() }

        @Synchronized
        fun rpc(method: String, params: JSONObject, id: Int): JSONObject {
            val payload = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
            try {
                writer.write(payload.toString()); writer.newLine(); writer.flush()
            } catch (e: Exception) {
                throw McpClientException("stdio_write_failed", "could not write to stdio MCP server: ${e.message?.take(200) ?: "write error"}")
            }
            val deadline = System.currentTimeMillis() + 60_000
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) throw McpClientException("timeout", "stdio MCP server did not answer in time")
                val line = lines.poll(left.coerceAtMost(500), java.util.concurrent.TimeUnit.MILLISECONDS)
                if (line == null) {
                    if (!process.isAlive) throw McpClientException("stdio_exited", "stdio MCP server exited${if (stderrTail.isNotBlank()) ": ${stderrTail.take(300)}" else ""}")
                    continue
                }
                if (line.isBlank()) continue
                val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (msg.optInt("id", -1) != id) continue
                return msg
            }
        }

        fun close() = runCatching { runCatching { writer.close() }; process.destroy(); if (process.isAlive) process.destroyForcibly() }.let { }
    }

    fun initialize(): JSONObject {
        val result = rpc("initialize", JSONObject()
            .put("protocolVersion", "2024-11-05")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Agent").put("version", "1.0")))
        initialized = true
        return result
    }

    fun probe(): McpProbeResult {
        val init = initialize()
        val tools = listTools()
        return McpProbeResult(init.optString("protocolVersion", "2024-11-05"), init.optJSONObject("serverInfo") ?: JSONObject(), tools)
    }

    fun listTools(): List<McpTool> {
        if (!initialized) initialize()
        val tools = ArrayList<McpTool>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            if (++pages > 1000) throw McpClientException("schema_loop", "schema loop: tools/list pagination did not finish")
            val params = JSONObject()
            if (!cursor.isNullOrEmpty()) params.put("cursor", cursor)
            val result = rpc("tools/list", params)
            val arr = result.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) throw McpClientException("invalid_tool", "tools/list returned a tool without a name")
                val schema = o.optJSONObject("inputSchema") ?: JSONObject().put("type", "object")
                validateSchema(name, schema, schema, 0, LinkedHashSet())
                tools += McpTool(name, o.optString("description").take(4000), schema)
                if (tools.size > McpConfigValidator.MAX_TOOLS) {
                    throw McpClientException("too_many_tools", "tools/list exceeded the ${McpConfigValidator.MAX_TOOLS} tool cap")
                }
            }
            val next = result.optString("nextCursor").takeIf { it.isNotBlank() }
            if (next == null) break
            if (!seenCursors.add(next)) throw McpClientException("schema_loop", "schema loop: tools/list repeated cursor")
            if (next == cursor) throw McpClientException("schema_loop", "schema loop: tools/list repeated cursor")
            cursor = next
        }
        return tools
    }

    fun callTool(name: String, arguments: JSONObject): JSONObject {
        if (!initialized) initialize()
        return rpc("tools/call", JSONObject().put("name", name).put("arguments", arguments))
    }

    private fun validateSchema(tool: String, root: JSONObject, schema: JSONObject, depth: Int, refs: Set<String>) {
        if (depth > 64) throw McpClientException("schema_loop", "schema loop: schema for $tool nested too deep")
        val ref = schema.optString("\$ref").takeIf { it.isNotBlank() }
        if (ref != null) {
            if (ref in refs) throw McpClientException("schema_loop", "schema loop: $tool references $ref recursively")
            val target = resolveRef(root, ref)
            if (target != null) validateSchema(tool, root, target, depth + 1, refs + ref)
        }
        for (key in schema.keys()) {
            if (key == "\$ref") continue
            when (val v = schema.opt(key)) {
                is JSONObject -> validateSchema(tool, root, v, depth + 1, refs)
                is JSONArray -> for (i in 0 until v.length()) {
                    when (val item = v.opt(i)) {
                        is JSONObject -> validateSchema(tool, root, item, depth + 1, refs)
                        is JSONArray -> validateSchemaArray(tool, root, item, depth + 1, refs)
                    }
                }
            }
        }
    }

    private fun validateSchemaArray(tool: String, root: JSONObject, arr: JSONArray, depth: Int, refs: Set<String>) {
        if (depth > 64) throw McpClientException("schema_loop", "schema loop: schema for $tool nested too deep")
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                is JSONObject -> validateSchema(tool, root, item, depth + 1, refs)
                is JSONArray -> validateSchemaArray(tool, root, item, depth + 1, refs)
            }
        }
    }

    /** Resolves a local JSON Pointer ref and returns the referenced schema when it lives in the same document. */
    private fun resolveRef(schema: JSONObject, ref: String): JSONObject? {
        if (!ref.startsWith("#/")) return null
        var current: Any = schema
        for (raw in ref.removePrefix("#/").split("/")) {
            val token = raw.replace("~1", "/").replace("~0", "~")
            current = when (current) {
                is JSONObject -> current.opt(token) ?: return null
                is JSONArray -> token.toIntOrNull()?.let { current.opt(it) } ?: return null
                else -> return null
            }
        }
        // A ref points at a sub-node of one tool schema; keep the sibling target in scope by carrying it as-is.
        return if (current is JSONObject) current else null
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val id = nextId++
        if (config.transport.trim().lowercase() == "stdio") {
            val session = stdio ?: StdioSession().also { stdio = it }
            return unwrap(session.rpc(method, params, id))
        }
        val payload = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        val builder = Request.Builder().url(config.url!!)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
            .header("Accept", SSE_MEDIA_HEADER)
        config.headers.forEach { (k, v) -> builder.header(k, v) }
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        val response = try { http.newCall(builder.build()).execute() } catch (e: java.io.IOException) {
            throw McpClientException("network_error", "could not reach the MCP server: ${e.message?.take(200) ?: "network error"}")
        }
        response.use { res ->
            res.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sessionId = it }
            if (!res.isSuccessful) throw McpClientException("http_error", "MCP server answered HTTP ${res.code}")
            val body = res.body ?: throw McpClientException("empty_response", "MCP server returned an empty response")
            val contentType = res.header("Content-Type").orEmpty().lowercase()
            val message = if (contentType.contains("text/event-stream")) readSseMessage(body.source(), id)
            else parseRpc(body.string(), id)
            return unwrap(message)
        }
    }

    private fun readSseMessage(source: okio.BufferedSource, id: Int): JSONObject {
        val data = StringBuilder()
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) {
                if (data.isNotEmpty()) {
                    val obj = runCatching { JSONObject(data.toString()) }.getOrNull()
                    data.setLength(0)
                    if (obj != null && (obj.optInt("id", -1) == id || obj.has("result") || obj.has("error"))) {
                        if (obj.optInt("id", id) == id) return obj
                    }
                }
                continue
            }
            if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").trimStart())
                // Some test and proxy servers omit the blank separator: accept a complete JSON-RPC response immediately.
                val joined = data.toString().trim()
                if (joined.startsWith("{") && joined.endsWith("}")) {
                    val obj = runCatching { JSONObject(joined) }.getOrNull()
                    if (obj != null && obj.optInt("id", -1) == id) return obj
                }
            }
        }
        if (data.isNotEmpty()) {
            val obj = runCatching { JSONObject(data.toString()) }.getOrNull()
            if (obj != null) return obj
        }
        throw McpClientException("empty_response", "MCP SSE stream ended without a response")
    }

    private fun parseRpc(text: String, id: Int): JSONObject {
        val obj = runCatching { JSONObject(text.trim()) }.getOrNull()
            ?: throw McpClientException("invalid_response", "MCP server returned invalid JSON")
        return obj
    }

    private fun unwrap(message: JSONObject): JSONObject {
        message.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").take(300).ifBlank { "MCP error" }
            throw McpClientException("mcp_error", msg)
        }
        return message.optJSONObject("result") ?: JSONObject()
    }

    override fun close() {
        stdio?.close()
        stdio = null
    }
}

/** Metadata and encrypted-secret store for outbound MCP servers. */
class McpServerStore(private val settings: SettingsStore) {
    data class Record(
        val id: String,
        val name: String,
        val transport: String,
        val url: String?,
        val command: String?,
        val args: List<String>,
        val envPassthrough: List<String>,
        val headerNames: List<String>,
        val envNames: List<String>,
        val enabled: Boolean,
        val tools: List<String>,
        val protocolVersion: String = "2024-11-05",
    ) {
        fun maskedJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("transport", transport)
            .put("url", url ?: JSONObject.NULL).put("command", command ?: JSONObject.NULL)
            .put("args", JSONArray(args)).put("envPassthrough", JSONArray(envPassthrough))
            .put("headers", JSONObject().apply { headerNames.forEach { put(it, "***") } })
            .put("env", JSONObject().apply { envNames.forEach { put(it, "***") } })
            .put("enabled", enabled).put("tools", JSONArray(tools)).put("protocolVersion", protocolVersion)
    }

    private fun metadata(): MutableList<JSONObject> {
        val arr = runCatching { JSONArray(settings.extra(KEY) ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.toMutableList()
    }

    private fun saveMetadata(items: List<JSONObject>) {
        settings.setExtraNow(KEY, JSONArray(items).toString())
    }

    fun list(): List<Record> = metadata().mapNotNull { recordFrom(it) }

    fun get(ref: String): Record? {
        val key = ref.trim()
        if (key.isEmpty()) return null
        return list().firstOrNull { it.id == key || it.name.equals(key, true) }
    }

    fun configFor(record: Record): McpConfig {
        val secretObj = runCatching { JSONObject(settings.secret("mcp_${record.id}") ?: "{}") }.getOrDefault(JSONObject())
        val headers = secretObj.optJSONObject("headers")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
        val env = secretObj.optJSONObject("env")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
        return McpConfig(
            id = record.id, name = record.name, transport = record.transport, url = record.url,
            command = record.command, args = record.args, env = env, envPassthrough = record.envPassthrough,
            headers = headers, enabled = record.enabled,
        )
    }

    /**
     * Validates, probes initialize + tools/list, then stores masked metadata in plain extras and headers/env values
     * in encrypted secrets. Throws [McpClientException]/[IllegalArgumentException] on failure without storing anything.
     */
    fun add(
        config: McpConfig,
        probe: (McpConfig) -> McpProbeResult = { McpClient(it).probe() },
    ): Record {
        val id = config.id.trim().ifEmpty { "srv_" + UUID.randomUUID().toString().replace("-", "").take(12) }
        val normalized = config.copy(id = id, name = config.name.trim(), transport = config.transport.trim().lowercase())
        McpConfigValidator.validate(normalized)?.let { throw IllegalArgumentException(it) }
        if (list().any { it.name.equals(normalized.name, true) || it.id == id }) {
            throw IllegalArgumentException("a server named \"${normalized.name}\" is already configured")
        }
        val result = probe(normalized)
        val record = Record(
            id = id, name = normalized.name, transport = normalized.transport, url = normalized.url,
            command = normalized.command, args = normalized.args, envPassthrough = normalized.envPassthrough,
            headerNames = normalized.headers.keys.toList(), envNames = normalized.env.keys.toList(),
            enabled = normalized.enabled, tools = result.tools.map { it.name }.distinct(),
            protocolVersion = result.protocolVersion,
        )
        val metadata = metadata()
        metadata += JSONObject().put("id", record.id).put("name", record.name).put("transport", record.transport)
            .put("url", record.url ?: JSONObject.NULL).put("command", record.command ?: JSONObject.NULL)
            .put("args", JSONArray(record.args)).put("envPassthrough", JSONArray(record.envPassthrough))
            .put("headerNames", JSONArray(record.headerNames)).put("envNames", JSONArray(record.envNames))
            .put("enabled", record.enabled).put("tools", JSONArray(record.tools)).put("protocolVersion", record.protocolVersion)
        val secretOk = settings.setSecretNow("mcp_${record.id}", JSONObject()
            .put("headers", JSONObject().apply { normalized.headers.forEach { (k, v) -> put(k, v) } })
            .put("env", JSONObject().apply { normalized.env.forEach { (k, v) -> put(k, v) } }).toString())
        if (!secretOk) throw IllegalStateException("could not store the MCP server secret")
        saveMetadata(metadata)
        return record
    }

    /** Removes the record and clears its encrypted secret. Returns false when no such server exists. */
    fun remove(ref: String): Boolean {
        val key = ref.trim()
        val items = metadata()
        val found = items.firstOrNull { o ->
            o.optString("id") == key || o.optString("name").equals(key, true)
        } ?: return false
        val id = found.optString("id")
        val kept = items.filterNot { it.optString("id") == id }
        saveMetadata(kept)
        settings.setSecretNow("mcp_$id", null)
        return true
    }

    companion object {
        private const val KEY = "mcp_servers"

        fun recordFrom(o: JSONObject): Record? {
            val id = o.optString("id").trim().takeIf { it.isNotEmpty() } ?: return null
            val name = o.optString("name").trim().ifEmpty { id }
            fun strings(key: String): List<String> = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            return Record(
                id = id, name = name, transport = o.optString("transport", "http"),
                url = o.optString("url").takeIf { it.isNotBlank() && o.opt("url") != JSONObject.NULL },
                command = o.optString("command").takeIf { it.isNotBlank() && o.opt("command") != JSONObject.NULL },
                args = strings("args"), envPassthrough = strings("envPassthrough"),
                headerNames = strings("headerNames"), envNames = strings("envNames"),
                enabled = o.optBoolean("enabled", false), tools = strings("tools"),
                protocolVersion = o.optString("protocolVersion", "2024-11-05"),
            )
        }
    }
}
