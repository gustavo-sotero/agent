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
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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
            if (command.isEmpty() || command.length > 240) return "command is required for a stdio MCP server (1-240 characters)"
            if (command.any { it == '\u0000' || it == '\r' || it == '\n' }) return "command is invalid"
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

/** Node runtime pack paths used to launch stdio MCP servers. */
data class McpStdioRuntime(val node: File, val workspace: File)

/** Line-delimited JSON-RPC transport for stdio MCP servers. */
interface McpStdioTransport : Closeable {
    fun request(payload: JSONObject, id: Int, timeoutMs: Long): JSONObject
    fun notify(payload: JSONObject)
    override fun close()
}

/** Spawns a node script with the downloaded runtime pack and exchanges newline-delimited JSON-RPC. */
class ProcessStdioTransport(private val process: Process) : McpStdioTransport {
    private val writer = OutputStreamWriter(process.outputStream, Charsets.UTF_8)
    private val lines = LinkedBlockingQueue<String>()
    private val stderrTail = ArrayDeque<String>()
    @Volatile private var closed = false

    init {
        thread(isDaemon = true, name = "mcp-stdio-out") {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        lines.offer(line)
                    }
                }
            }
            runCatching { if (!closed) lines.offer("") }
        }
        thread(isDaemon = true, name = "mcp-stdio-err") {
            runCatching {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        synchronized(stderrTail) {
                            if (stderrTail.size >= 8) stderrTail.removeFirst()
                            if (line.length <= 400) stderrTail.addLast(line)
                        }
                    }
                }
            }
        }
    }

    override fun request(payload: JSONObject, id: Int, timeoutMs: Long): JSONObject {
        writeLine(payload.toString())
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw McpClientException("stdio_timeout", "MCP stdio server did not answer in time")
            val line = lines.poll(remaining, TimeUnit.MILLISECONDS)
                ?: throw McpClientException("stdio_timeout", "MCP stdio server did not answer in time")
            if (line.isEmpty() && !process.isAlive && lines.isEmpty()) {
                throw McpClientException("stdio_closed", "MCP stdio server closed its output")
            }
            if (line.length > 2 * 1024 * 1024) throw McpClientException("response_too_large", "MCP stdio server response is too large")
            val obj = runCatching { JSONObject(line.trim()) }.getOrNull() ?: continue
            // Responses to other ids or server-initiated notifications are ignored while waiting for our id.
            if (!obj.has("id")) continue
            if (obj.optInt("id", -1) != id) continue
            return obj
        }
    }

    override fun notify(payload: JSONObject) { writeLine(payload.toString()) }

    private fun writeLine(line: String) {
        if (closed) throw McpClientException("stdio_closed", "MCP stdio server is closed")
        try {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        } catch (e: java.io.IOException) {
            throw McpClientException("stdio_closed", "could not write to the MCP stdio server: ${e.message?.take(160) ?: "closed"}")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { writer.close() }
        runCatching { process.destroy() }
        if (process.isAlive) runCatching { process.destroyForcibly() }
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
    private val stdioRuntime: McpStdioRuntime? = null,
    private val stdioTransport: McpStdioTransport? = null,
) : java.io.Closeable {
    private var sessionId: String? = null
    private var initialized = false
    private var nextId = 1
    private var stdio: McpStdioTransport? = stdioTransport

    fun initialize(): JSONObject {
        val result = rpc("initialize", JSONObject()
            .put("protocolVersion", "2024-11-05")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Agent").put("version", "1.0")))
        initialized = true
        if (config.transport.trim().lowercase() == "stdio") {
            runCatching {
                transport().notify(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized").put("params", JSONObject()))
            }
        }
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

    private fun transport(): McpStdioTransport {
        stdio?.let { return it }
        if (config.transport.trim().lowercase() != "stdio") throw McpClientException("invalid_transport", "no stdio transport for ${config.transport}")
        val rt = stdioRuntime ?: throw McpClientException(
            "stdio_runtime_unavailable",
            "stdio MCP servers need the Node runtime pack; download it in Settings > Runtimes first",
        )
        val node = rt.node
        if (!node.isFile) throw McpClientException(
            "stdio_runtime_unavailable",
            "stdio MCP servers need the Node runtime pack; download it in Settings > Runtimes first",
        )
        val command = config.command?.trim().orEmpty()
        val base: List<String> = when {
            command.isEmpty() -> throw McpClientException("invalid_command", "stdio MCP server requires a command")
            command == "node" || runCatching { File(command).canonicalFile == node.canonicalFile }.getOrDefault(false) -> listOf(node.absolutePath)
            command.endsWith(".js") || command.endsWith(".mjs") || command.endsWith(".cjs") -> {
                val script = File(command).let { if (it.isAbsolute) it else File(rt.workspace, command) }.canonicalFile
                if (!script.isFile) throw McpClientException("stdio_command_unavailable", "stdio MCP script was not found: ${script.name}")
                listOf(node.absolutePath, script.absolutePath)
            }
            else -> throw McpClientException(
                "stdio_command_unavailable",
                "stdio MCP servers can only run node scripts through the Node runtime pack; set command to node",
            )
        }
        val env = LinkedHashMap<String, String>()
        listOf("PATH", "HOME", "TMPDIR", "TEMP", "TMP", "SYSTEMROOT", "LANG", "LC_ALL").forEach { key ->
            System.getenv(key)?.let { env[key] = it }
        }
        config.envPassthrough.forEach { key ->
            if (!Regex("(?i)(key|token|secret|pass|auth|cookie|credential)").containsMatchIn(key)) {
                System.getenv(key)?.let { env[key] = it }
            }
        }
        env.putAll(config.env)
        if (!rt.workspace.exists()) rt.workspace.mkdirs()
        val cmd = base + config.args
        val process = try {
            ProcessBuilder(cmd).directory(rt.workspace).apply {
                environment().clear()
                environment().putAll(env)
            }.redirectErrorStream(false).start()
        } catch (e: Exception) {
            throw McpClientException("stdio_spawn_failed", "could not start the MCP stdio server: ${e.message?.take(160) ?: "spawn failed"}")
        }
        return ProcessStdioTransport(process).also { stdio = it }
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val id = nextId++
        val payload = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        if (config.transport.trim().lowercase() == "stdio") {
            val message = transport().request(payload, id, 30_000L)
            return unwrap(message)
        }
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
        // HTTP client is shared; only a stdio child process needs cleanup per session.
        runCatching { stdio?.close() }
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
        stdio: McpStdioRuntime? = null,
        probe: (McpConfig) -> McpProbeResult = { McpClient(it, stdioRuntime = stdio).probe() },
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
