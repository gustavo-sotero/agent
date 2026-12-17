package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.server.RemoteBrowserBackend
import com.past9.phoneaos.server.ServerException
import org.json.JSONObject

/** Accessor constants for the remote browser tool names, used by registration and tests. */
object RemoteBrowserTools {
    const val SESSION_LIST = "browser_session_list"
    const val SESSION_FORGET = "browser_session_forget"
    const val TAKEOVER_START = "browser_takeover_start"
    const val TAKEOVER_STOP = "browser_takeover_stop"
    val names: List<String> = listOf(SESSION_LIST, SESSION_FORGET, TAKEOVER_START, TAKEOVER_STOP)
}

private fun serverError(e: ServerException): String =
    JSONObject().put("error", JSONObject().put("code", e.code).put("message", e.message.orEmpty())).toString()

class BrowserSessionListTool(private val backend: RemoteBrowserBackend) : Tool {
    override val spec = ToolSpec("browser_session_list",
        "List persistent browser sessions on the personal server (site, origin, profile name, status, last used, expiry, whether a saved profile exists). Read-only metadata; requires a configured server; never returns cookies, storage or tokens.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = try {
        backend.listSessions().toString()
    } catch (e: ServerException) { serverError(e) }
}

class BrowserSessionForgetTool(private val backend: RemoteBrowserBackend) : Tool {
    override val spec = ToolSpec("browser_session_forget",
        "Forget one persistent server browser session: revokes it on the server, wipes its saved cookies/storage profile and clears any local takeover grant and cached session. Destructive; reports what was revoked. Requires a configured server.",
        schema(listOf("session_id"), "session_id" to str("Browser session id from browser_session_list")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("session_id").trim()
        if (id.isEmpty()) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "session_id is required.")).toString()
        return try {
            val res = backend.forget(id)
            ctx.activity("Forgot a server browser session", JSONObject().put("tool", "browser").put("session", id))
            res.toString()
        } catch (e: ServerException) { serverError(e) }
    }
}

class BrowserTakeoverStartTool(private val backend: RemoteBrowserBackend) : Tool {
    override val spec = ToolSpec("browser_takeover_start",
        "Start human takeover of one remote browser session: asks the user on a confirmation card first, then requests a short-lived server input grant and pauses the agent for that session. Without an approved grant and active policy allow the server refuses. Human input is accepted only while the grant is active; browser_takeover_stop ends it and restores read-only.",
        schema(listOf("session_id"), "session_id" to str("Browser session id"), "ttl_seconds" to int("Input grant lifetime in seconds, 1-300; default 60")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("session_id").trim()
        if (id.isEmpty()) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "session_id is required.")).toString()
        val ttl = input.optInt("ttl_seconds", 60).coerceIn(1, 300)
        val ok = ctx.ask("APPROVAL|Take over the remote browser session $id|You will control the server browser yourself for up to ${ttl}s. The agent pauses for this session while you type and click; stopping returns it to read-only.",
            listOf("Approve", "Decline"))
        if (ok == null) return "approval_required: takeover needs the user's explicit approval; nothing changed."
        if (ok != "Approve") return "policy_denied: the user declined the remote browser takeover."
        return try {
            val res = backend.startTakeover(id, ttl)
            if (res.optBoolean("ok", false)) {
                ctx.activity("Took over a server browser session", JSONObject().put("tool", "browser").put("session", id))
                JSONObject().put("ok", true).put("sessionId", id).put("where", "server")
                    .put("readOnly", false).put("humanControl", true).put("paused", true)
                    .put("grantActive", true).put("expiresAt", res.optJSONObject("grant")?.optString("expiresAt").orEmpty())
                    .toString()
            } else {
                JSONObject().put("ok", false).put("sessionId", id)
                    .put("approvalRequired", res.optBoolean("approvalRequired", false))
                    .put("approvalId", res.optString("approvalId"))
                    .put("reason", res.optString("reason"))
                    .put("status", res.optString("status"))
                    .toString()
            }
        } catch (e: ServerException) { serverError(e) }
    }
}

class BrowserTakeoverStopTool(private val backend: RemoteBrowserBackend) : Tool {
    override val spec = ToolSpec("browser_takeover_stop",
        "Stop human takeover of a remote browser session: releases the input grant on the server, clears it locally and restores read-only control to the agent. Safe to call when no takeover is active. Requires a configured server.",
        schema(listOf("session_id"), "session_id" to str("Browser session id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("session_id").trim()
        if (id.isEmpty()) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "session_id is required.")).toString()
        return try {
            val res = backend.stopTakeover(id)
            ctx.activity("Released the server browser", JSONObject().put("tool", "browser").put("session", id))
            res.put("sessionId", id).put("readOnly", true).put("humanControl", false).toString()
        } catch (e: ServerException) { serverError(e) }
    }
}

object RemoteBrowserToolSet {
    fun all(backend: RemoteBrowserBackend): List<Tool> = listOf(
        BrowserSessionListTool(backend), BrowserSessionForgetTool(backend),
        BrowserTakeoverStartTool(backend), BrowserTakeoverStopTool(backend),
    )
}
