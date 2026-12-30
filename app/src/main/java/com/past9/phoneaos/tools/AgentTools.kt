package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.data.TriggerDao
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.QuietState
import org.json.JSONObject
import java.time.Instant
import java.time.ZonedDateTime

data class DelegateStarted(val id: Long, val agent: String = "", val role: String = "helper", val model: String = "", val cost: String = "default rate")

/**
 * Helper agents do ALL the work. The main agent writes each one a precise brief and sets it going
 * in the background, then ends its turn, so the user can keep talking to it while helpers run.
 * When a helper finishes, its result comes back to the main agent as a new message.
 */
class DelegateTool(private val start: suspend (task: String, label: String, model: String?, profile: String?, batch: String?, pinned: String?) -> DelegateStarted) : Tool {
    override val spec = ToolSpec("delegate", "Set helper agents working in the background. They do ALL the actual work: browsing, searching the web, apps, booking, " +
        "sending, files, code, machines, creating routines. Each brief must stand alone: the goal, everything you know that matters (names, dates, the user's " +
        "preferences and constraints from memory), exactly what to do or find, what to hand back, and anything that needs the user's approval. Returns at once; " +
        "each helper's result arrives later as a message from it. Several briefs run at the same time. The result names the agent, role, model and cost; a turned-off agent is refused.",
        schema(listOf("tasks"), "tasks" to strList("1 to 5 self-contained briefs, one per helper"),
            "labels" to strList("A 2 to 4 word name per helper, same order (e.g. 'Uber to airport'). The user sees these."),
            "models" to strList("Optional: which helper model runs each brief, same order (an id or name from YOUR HELPERS). Leave out for the default or the named agent's model."),
            "profiles" to strList("Optional: the named agent/profile each helper works in, same order (e.g. 'Acme work'). It uses that agent's role, instructions, memory scope, model and accounts; a disabled agent is refused."),
            "together" to bool("These briefs are parts of ONE answer: hold every result until all are done and hand them to you as one message. Default false."),
            "agents" to strList("Optional: send a brief to one of YOUR PINNED AGENTS instead of a fresh helper, same order (its name; an empty string means a fresh helper). It keeps its whole earlier context, so the brief can be just the new job.")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val arr = input.optJSONArray("tasks") ?: return "No tasks given"
        val labels = input.optJSONArray("labels"); val models = input.optJSONArray("models"); val profiles = input.optJSONArray("profiles"); val agents = input.optJSONArray("agents")
        val tasks = (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }.take(5)
        if (tasks.isEmpty()) return "No tasks given"
        val batch = if (input.optBoolean("together") && tasks.size > 1) "b" + java.util.UUID.randomUUID().toString().take(8) else null
        val started = tasks.mapIndexed { i, t ->
            val label = labels?.optString(i)?.trim()?.takeIf { it.isNotBlank() }?.take(40) ?: t.trim().split(Regex("\\s+")).take(4).joinToString(" ")
            val s = runCatching { start(t, label, models?.optString(i)?.takeIf { it.isNotBlank() }, profiles?.optString(i)?.takeIf { it.isNotBlank() }, batch, agents?.optString(i)?.takeIf { it.isNotBlank() }) }
                .getOrElse { return "Couldn't start helpers: ${it.message}" }
            "#${s.id} $label" + if (s.agent.isNotBlank()) " (agent: ${s.agent}, role: ${s.role}, model: ${s.model.ifBlank { "default" }}, cost: ${s.cost})" else ""
        }
        return "Started: ${started.joinToString(", ")}. They run in the background and " +
            (if (batch != null) "their results will arrive TOGETHER as one message once all are done. " else "each result will arrive as a message. ") +
            "Tell the user in one short line what you set going, then end your turn. Do not wait or poll."
    }
}

/** What the helpers are doing right now, so the main agent can answer "how's it going?". */
class HelpersStatusTool(private val status: suspend () -> String) : Tool {
    override val spec = ToolSpec("helpers_status", "See every helper: running ones with their latest steps, and recently finished ones with their results.", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = status()
}

/** Tell a working helper more: it reads it before its next step, or restarts with it. */
class HelperSteerTool(private val steer: suspend (Long, String, Boolean) -> String) : Tool {
    override val spec = ToolSpec("helper_steer", "Send a helper more information or a correction while it works ('the user means the 7pm show, not 9pm'). By default it reads it before its next step and keeps going. restart true: stop it and start it again with this information, for when it's heading the wrong way. On a finished helper it sends it back to work.",
        schema(listOf("id", "message"), "id" to int("Helper id"), "message" to str("What it needs to know, as an instruction to it"), "restart" to bool("Stop and start again with this (default false)")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = steer(input.optLong("id"), input.optString("message"), input.optBoolean("restart"))
}

/** Send a helper that gave up (or came back thin) back to work, in its own conversation. */
class HelperPushTool(private val push: suspend (Long, String) -> String) : Tool {
    override val spec = ToolSpec("helper_push", "Send a finished helper back to work: it keeps everything it found and carries on with your message. Use it when a helper says it can't, or its result is thin: name a concrete next thing to try and tell it you believe it can do it.",
        schema(listOf("id", "message"), "id" to int("Helper id"), "message" to str("What to try next, plus encouragement")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = push(input.optLong("id"), input.optString("message"))
}

/** Stop a helper that is no longer needed (the user changed their mind, or it is going the wrong way). */
class HelperStopTool(private val stop: suspend (Long) -> Boolean) : Tool {
    override val spec = ToolSpec("helper_stop", "Stop a running helper by its id (from delegate or helpers_status). Then delegate again with a better brief if the work is still needed.",
        schema(listOf("id"), "id" to int("Helper id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        if (stop(input.optLong("id"))) "Stopped helper #${input.optLong("id")}." else "No running helper #${input.optLong("id")}."
}

/**
 * A helper asked for the user and is waiting: the main agent decides whether it reaches them. See EscalationGate.
 */
class EscalationTriageTool(private val triage: suspend (helper: Long?, decision: String, message: String, needs: String) -> String) : Tool {
    override val spec = ToolSpec("escalation_triage", "Decide on a helper's request for the user (it arrives as \"[Helper #N ... wants the user]\" and the helper waits until you decide). " +
        "forward: it truly needs the user; they see it with your one-line reason. answer: you know the answer yourself (plain questions only). " +
        "push_back: it's asking for the sake of asking or giving up; tell it exactly what to try next.",
        schema(listOf("decision", "message"), "helper" to int("The helper's id (from the request)"),
            "decision" to enumOf("What happens to the request", "forward", "answer", "push_back"),
            "message" to str("forward: one short line telling the user why they're needed. answer: the answer. push_back: concrete next things for the helper to try."),
            "needs" to enumOf("forward only: why it needs the person", *(com.past9.phoneaos.agent.EscalationGate.HUMAN_NEEDS + "other").toTypedArray())))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        triage(input.optLong("helper").takeIf { it > 0 }, input.optString("decision"), input.optString("message").trim(), input.optString("needs").trim())
}

/** Keep a helper that earned it, with its whole context, to send it later jobs. The user never manages these. */
class AgentPinTool(private val pin: suspend (helper: Long?, name: String, summary: String, goodFor: List<String>, why: String) -> String) : Tool {
    override val spec = ToolSpec("agent_pin", "Pin a helper that earned it: it cracked something non-obvious (a hard sign-up, an undocumented route, a site that fights back) or owns an ongoing area. " +
        "It keeps its identity and whole context, and you can send it new jobs later (delegate with agents). Pin rarely and only for good reason; don't tell or ask the user. " +
        "Call again with just the name to update what it knows.",
        schema(listOf("name", "summary"), "helper" to int("The finished helper's id (leave out to update an existing pin by name)"),
            "name" to str("A short name for it, e.g. 'X sign-ups' or 'Teams transcripts'"),
            "summary" to str("What it knows and what it's good at, so you know when to reuse it: the route it found, the traps, what it can do again"),
            "good_for" to strList("Kinds of job to send it"),
            "why" to str("Why it earned a pin")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val g = input.optJSONArray("good_for")
        return pin(input.optLong("helper").takeIf { it > 0 }, input.optString("name").trim(), input.optString("summary").trim(),
            (0 until (g?.length() ?: 0)).map { g!!.getString(it).trim() }.filter { it.isNotEmpty() }, input.optString("why").trim())
    }
}

class AgentUnpinTool(private val unpin: suspend (String) -> String) : Tool {
    override val spec = ToolSpec("agent_unpin", "Let a pinned agent go when the user asks (stale, wrong, or its area is finished). Asks the user explicitly before deleting its context; refuses in the background or when not confirmed.",
        schema(listOf("name"), "name" to str("The pinned agent's name")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val name = input.optString("name")
        val answer = ctx.ask("APPROVAL|Unpin pinned agent|Delete the pinned agent \"$name\" and its saved context? This cannot be undone.", listOf("Unpin", "Keep"))
        return when (answer) {
            "Unpin" -> unpin(name)
            null -> "No answer (background or non-interactive run). The pinned agent was kept; only the user can unpin it interactively."
            else -> "Declined. The pinned agent was kept."
        }
    }
}

class AgentsPinnedTool(private val list: suspend () -> String) : Tool {
    override val spec = ToolSpec("agents_pinned", "List your pinned agents: what each knows, what it's good for, its jobs so far, and whether it's busy.", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = list()
}

/** A hard stop before anything goes out in the user's name or costs money. */
class ApprovalTool : Tool {
    override val spec = ToolSpec("request_approval", "Show the user EXACTLY what you are about to do (send this email, book this, pay this) and wait for Approve or Decline. Required before sending, posting, buying, deleting or anything in their name.",
        schema(listOf("action", "details"), "action" to str("Short verb phrase, e.g. 'Send email to Lerato'"), "details" to str("Exactly what will happen: recipient, subject, full text, amount")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val a = ctx.ask("APPROVAL|${input.optString("action")}|${input.optString("details")}", listOf("Approve", "Decline"))
        return when (a) { "Approve" -> "APPROVED. Go ahead."; null -> "No answer (background run). Do NOT do it; leave it for the user."; else -> "DECLINED. Do not do it." }
    }
}

private fun routineQuietNotice(row: TriggerRow, quiet: QuietState): String? {
    if (!row.enabled || row.reminder == ReminderEscalation.OFF) return null
    val now = ZonedDateTime.now()
    val next = com.past9.phoneaos.triggers.Routines.nextSlot(row, now) ?: return null
    return quiet.deferralNotice(row.urgent, Instant.ofEpochMilli(next).atZone(now.zone), "This routine alert")
}

private fun flowSchema() = JSONObject().put("type", "array")
    .put("description", "Optional routine flow (2-10 steps): each step is {prompt} or {routineId of another routine}; later prompts may use {{output}} for the previous step's answer. Off unless routine flows are enabled.")
    .put("items", JSONObject().put("type", "object"))

/** Parses the optional flow argument. Returns null when absent, otherwise the encoded column or an error line. */
private fun routineFlowInput(input: JSONObject, enabled: Boolean, failPrefix: String): Pair<String?, String?> {
    if (!input.has("flow")) return null to null
    return when (val parsed = com.past9.phoneaos.triggers.RoutineFlow.parseInput(input.opt("flow"))) {
        is com.past9.phoneaos.triggers.RoutineFlow.Parsed.Empty -> "" to null
        is com.past9.phoneaos.triggers.RoutineFlow.Parsed.Invalid -> null to "$failPrefix: ${parsed.message}"
        is com.past9.phoneaos.triggers.RoutineFlow.Parsed.Ok ->
            if (!enabled) null to "$failPrefix: routine flows are off"
            else com.past9.phoneaos.triggers.RoutineFlow.encode(parsed.steps) to null
    }
}

/** Location values a routine may store; only honoured while a personal server is linked. */
private val ROUTINE_LOCATIONS = setOf("phone", "server", "auto")

/** Read and validate `location` against [base]; null error when it is fine (or absent). */
private fun routineLocation(input: JSONObject, base: String, serverLinked: Boolean): Pair<String, String?> {
    if (!input.has("location")) return base to null
    val v = input.optString("location").trim().lowercase()
    if (v !in ROUTINE_LOCATIONS) return base to "location must be phone, server or auto"
    if (v != "phone" && !serverLinked) return base to "running on the server or automatically needs a linked personal server (Settings > Server); keep 'phone'"
    return v to null
}

class ScheduleCreateTool(private val dao: TriggerDao, private val quiet: () -> QuietState = { QuietState.OFF }, private val flowEnabled: () -> Boolean = { true }, private val serverLinked: () -> Boolean = { false }, private val onChange: suspend (TriggerRow) -> Unit) : Tool {
    override val spec = ToolSpec("routine_create", "Create a NEW routine (to change one that exists, use routine_update: never create a copy and delete the old one): a prompt you will run later by yourself. kind 'at' = once at a time (spec ISO like 2026-10-06T07:30); 'daily' = every day (spec HH:mm); 'weekly' = on certain weekdays (spec 'SUN 18:00' or 'MON,WED,FRI 07:30'), use this for anything weekly, never daily-with-a-day-check; 'interval' = every N minutes (spec minutes, min 15); 'email' = when a new email matches a Gmail search (spec e.g. 'from:bank@x.com', needs Gmail connected); 'notification' = the moment a phone notification arrives (spec 'App name|keyword', keyword optional, app must be allowed in Connections). " +
        "The routine alerts you with the result when it runs: set 'reminder' and its extras to choose how (none = a plain notification). A flow chains 2+ steps, passing {{output}} from one to the next.",
        schema(listOf("name", "kind", "spec", "prompt"), "name" to str("Short name"), "kind" to enumOf("When it runs", "at", "daily", "weekly", "interval", "email", "notification"),
            "spec" to str("Time/interval/query per kind"), "prompt" to str("What you will do each time, written as an instruction to yourself"),
            "flow" to flowSchema(),
            "location" to enumOf("Where it runs when a personal server is linked: phone (default), server, or auto (phone while online, else server). Phone-only kinds need phone", "phone", "server", "auto"),
            "reminder" to enumOf("How the result alert behaves (default none)", "none", "gentle", "normal", "insistent"),
            "reminder_sound" to enumOf("Alert sound", "default", "soft", "alarm"),
            "reminder_tries" to int("Attempts before it stops, 1-10"),
            "reminder_every_min" to int("Minutes between attempts, 1-60"),
            "reminder_ring_seconds" to int("How long one insistent ring plays, 1-120"),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent routine reminder can break Do Not Disturb with access and the Total silence answer on"),
            "predicate" to str("Optional pre-check Node ESM script; last stdout JSON line {\"wakeAgent\":false} skips the run without calling the model. Failure/timeout wakes the agent (fails open).")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val kind = input.optString("kind")
        val spec = input.optString("spec").trim()
        routineSpecError(kind, spec)?.let { return "Not created: $it" }
        // Editing by recreating loses the id (and too often part of the prompt): send it to routine_update instead.
        dao.list().firstOrNull { it.name.trim().equals(input.optString("name").trim(), true) }?.let {
            return "Not created: routine #${it.id} is already called \"${it.name}\". Change it in place with routine_update (id ${it.id}); for a second routine, give it another name."
        }
        val (location, locationError) = routineLocation(input, "phone", serverLinked())
        if (locationError != null) return "Not created: $locationError"
        if (location != "phone" && !com.past9.phoneaos.server.RoutineSync.SERVER_KINDS.contains(kind)) {
            return "Not created: only at, daily, weekly and interval routines can run on the server or automatically."
        }
        val (flowJson, flowError) = routineFlowInput(input, flowEnabled(), "Not created")
        if (flowError != null) return flowError
        if (input.has("predicate")) com.past9.phoneaos.agent.RoutinePredicate.validateScript(input.optString("predicate"))?.let { return "Not created: $it" }
        val row = routineReminder(input, TriggerRow(name = input.optString("name"), kind = kind, spec = spec, prompt = input.optString("prompt"))).copy(flowJson = flowJson.orEmpty(), location = location)
        val id = dao.upsert(row)
        onChange(row.copy(id = id))
        ctx.activity("New routine: ${row.name}", JSONObject().put("tool", "routines"))
        val notice = routineQuietNotice(row.copy(id = id), quiet())
        return "Routine #$id created." + (notice?.let { "\n$it" } ?: "")
    }
}

/**
 * The reminder values a routine tool call carries, on top of [base]. Only what the caller passed changes; an unknown
 * value is ignored rather than failing, because the engine clamps and defaults every one of these anyway.
 */
private fun routineReminder(input: JSONObject, base: TriggerRow): TriggerRow = base.copy(
    reminder = input.optString("reminder").takeIf { it in ReminderEscalation.INTENSITIES || it == ReminderEscalation.OFF } ?: base.reminder,
    reminderSound = if (input.has("reminder_sound")) input.optString("reminder_sound").takeIf { it in ReminderEscalation.SOUNDS } else base.reminderSound,
    reminderMaxTries = if (input.has("reminder_tries")) input.optInt("reminder_tries").coerceIn(1, ReminderEscalation.MAX_TRIES_CAP) else base.reminderMaxTries,
    reminderRepeatMin = if (input.has("reminder_every_min")) input.optInt("reminder_every_min").coerceIn(1, ReminderEscalation.MAX_REPEAT_CAP) else base.reminderRepeatMin,
    reminderRingMs = if (input.has("reminder_ring_seconds"))
        (input.optInt("reminder_ring_seconds") * 1000).coerceIn(1, ReminderEscalation.RING_CAP) else base.reminderRingMs,
    urgent = if (input.has("urgent")) input.optBoolean("urgent") else base.urgent,
    predicate = if (input.has("predicate")) input.optString("predicate") else base.predicate,
)

/** Why a routine's schedule is wrong for its kind, or null when it's fine. */
fun routineSpecError(kind: String, spec: String): String? = when (kind) {
    "at" -> if (parseWhen(spec) == null) "spec must be an ISO date-time" else if (parseWhen(spec)!! < System.currentTimeMillis()) "that time is in the past" else null
    "daily" -> if (!Regex("^\\d{1,2}:\\d{2}$").matches(spec)) "spec must be HH:mm" else null
    "weekly" -> if (com.past9.phoneaos.triggers.Routines.parseWeekly(spec) == null) "spec must be days then time, e.g. 'SUN 18:00' or 'MON,WED,FRI 07:30'" else null
    "interval" -> if ((spec.toIntOrNull() ?: 0) < 15) "spec must be minutes, at least 15" else null
    "email" -> null
    "notification" -> if (spec.substringBefore('|').isBlank()) "spec must start with the app name" else null
    else -> "unknown kind"
}

class ScheduleListTool(private val dao: TriggerDao) : Tool {
    override val spec = ToolSpec("routine_list", "List the routines (scheduled and triggered runs), each with its whole prompt.", schema())
    // The whole prompt: a routine is changed with routine_update from what this shows, and a cut one would lose the rest.
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        dao.list().filter { it.kind != com.past9.phoneaos.triggers.Wakes.KIND && it.kind != com.past9.phoneaos.cards.CardScripts.KIND }
            .joinToString("\n\n") { "#${it.id} ${it.name} [${it.kind} ${it.spec}${if (it.location != "phone") " · runs ${it.location}" else ""}]${if (!it.enabled) " (paused)" else ""}:\n${it.prompt}" }.ifBlank { "No routines." }
}

class ScheduleUpdateTool(private val dao: TriggerDao, private val quiet: () -> QuietState = { QuietState.OFF }, private val flowEnabled: () -> Boolean = { true }, private val serverLinked: () -> Boolean = { false }, private val onChange: suspend (TriggerRow) -> Unit) : Tool {
    override val spec = ToolSpec("routine_update", "Change a routine in place: its name, schedule (kind and spec as in routine_create), prompt, pause/resume it, where it runs when a personal server is linked, or how it alerts you when it runs (reminder and its extras; 'none' is a plain notification). Only what you pass changes. " +
        "An optional flow chains 2+ steps ({prompt} or {routineId}) with {{output}} from the previous step; pass an empty array to clear it. " +
        "To change part of the prompt, start from the whole prompt routine_list shows and keep everything the user didn't ask to change. Never recreate a routine to edit it.",
        schema(listOf("id"), "id" to int("Routine id"), "name" to str("New name"), "kind" to enumOf("When it runs", "at", "daily", "weekly", "interval", "email", "notification"),
            "spec" to str("New time/interval/query per kind"), "prompt" to str("The new whole prompt"),
            "flow" to flowSchema(),
            "location" to enumOf("Where it runs when a personal server is linked: phone, server, or auto", "phone", "server", "auto"),
            "enabled" to bool("false pauses it, true resumes it"),
            "reminder" to enumOf("How the result alert behaves", "none", "gentle", "normal", "insistent"),
            "reminder_sound" to enumOf("Alert sound", "default", "soft", "alarm"),
            "reminder_tries" to int("Attempts before it stops, 1-10"),
            "reminder_every_min" to int("Minutes between attempts, 1-60"),
            "reminder_ring_seconds" to int("How long one insistent ring plays, 1-120"),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent routine reminder can break Do Not Disturb with access and the Total silence answer on"),
            "predicate" to str("New pre-check script (empty string clears it); last stdout JSON {\"wakeAgent\":false} skips the run")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val t = dao.get(input.getLong("id")) ?: return "No such routine"
        if (t.kind == com.past9.phoneaos.cards.CardScripts.KIND) {
            return JSONObject().put("error", "this is a card script, not a routine; manage it with card_save, card_update or card_delete").toString()
        }
        if (t.kind == com.past9.phoneaos.triggers.Wakes.KIND) {
            return JSONObject().put("error", "this is a wake-up, not a routine; manage it with wake_schedule or wake_cancel").toString()
        }
        val requestedKind = input.optString("kind")
        if (requestedKind == com.past9.phoneaos.cards.CardScripts.KIND || requestedKind == com.past9.phoneaos.triggers.Wakes.KIND) {
            return JSONObject().put("error", "cards and wakes are not routines; use the card_* or wake_* tools").toString()
        }
        val kind = requestedKind.ifBlank { t.kind }
        val spec = input.optString("spec").trim().ifBlank { t.spec }
        if (kind != t.kind || spec != t.spec) routineSpecError(kind, spec)?.let { return "Not changed: $it" }
        val (location, locationError) = routineLocation(input, t.location.takeIf { it in ROUTINE_LOCATIONS } ?: "phone", serverLinked())
        if (locationError != null) return "Not changed: $locationError"
        if (location != "phone" && !com.past9.phoneaos.server.RoutineSync.SERVER_KINDS.contains(kind)) {
            return "Not changed: only at, daily, weekly and interval routines can run on the server or automatically."
        }
        val (flowJson, flowError) = routineFlowInput(input, flowEnabled(), "Not changed")
        if (flowError != null) return flowError
        if (input.has("predicate")) com.past9.phoneaos.agent.RoutinePredicate.validateScript(input.optString("predicate"))?.let { return "Not changed: $it" }
        val updated = routineReminder(input, t.copy(name = input.optString("name").ifBlank { t.name }, kind = kind, spec = spec, prompt = input.optString("prompt").ifBlank { t.prompt },
            enabled = if (input.has("enabled")) input.optBoolean("enabled") else t.enabled,
            flowJson = if (input.has("flow")) flowJson.orEmpty() else t.flowJson,
            location = location))
        dao.upsert(updated)
        onChange(updated)
        ctx.activity("Changed routine: ${updated.name}", JSONObject().put("tool", "routines"))
        val notice = routineQuietNotice(updated, quiet())
        return "Routine #${t.id} updated${if (!updated.enabled) " (paused)" else ""}." + (notice?.let { "\n$it" } ?: "")
    }
}

class ScheduleDeleteTool(private val dao: TriggerDao, private val onDelete: suspend (Long) -> Unit) : Tool {
    override val spec = ToolSpec("routine_delete", "Delete a routine for good, by id. Not for changing one: that's routine_update.", schema(listOf("id"), "id" to int("Routine id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.getLong("id")
        val row = dao.get(id)
        if (row?.kind == com.past9.phoneaos.cards.CardScripts.KIND) {
            return JSONObject().put("error", "this is a card script, not a routine; delete it with card_delete").toString()
        }
        if (row?.kind == com.past9.phoneaos.triggers.Wakes.KIND) {
            return JSONObject().put("error", "this is a wake-up, not a routine; cancel it with wake_cancel").toString()
        }
        dao.delete(id); onDelete(id); ctx.activity("Removed routine #$id"); return "Deleted."
    }
}

/**
 * Run an existing routine now. Agent-triggered runs carry AGENT origin so the routine loop guard suppresses a
 * self-caused chain (an agent-triggered routine triggering the agent and itself again) without blocking manual UI runs.
 */
class RoutineRunTool(private val context: Context, private val dao: TriggerDao) : Tool {
    override val spec = ToolSpec("routine_run",
        "Run an existing routine now by id (or exact name). The run happens in the background with the routine's usual guards and audit; agent-triggered runs are self-caused and loop-guard suppressed if repeated.",
        schema(listOf("id"), "id" to int("Routine id"), "name" to str("Routine name when id is unknown")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = if (input.has("id")) input.optLong("id", -1L) else -1L
        val routine = when {
            id > 0 -> dao.get(id)
            input.optString("name").isNotBlank() -> input.optString("name").trim().let { n -> dao.list().filter { it.name.equals(n, true) }.singleOrNull() }
            else -> null
        } ?: return "No such routine."
        if (!com.past9.phoneaos.triggers.InternalHelper.isRunnableRoutineKind(routine.kind)) return "No such routine."
        val linked = runCatching { com.past9.phoneaos.server.ServerLink(App.graph(context).settings).configured }.getOrDefault(false)
        if (com.past9.phoneaos.triggers.Routines.runsOnServerOnly(routine, serverLinked = linked, manual = false)) {
            return "Routine #${routine.id} \"${routine.name}\" runs on the personal server; it was not started on this phone."
        }
        val origin = com.past9.phoneaos.triggers.RoutineOrigin.AGENT
        com.past9.phoneaos.triggers.Routines.runNow(context, routine.id, origin = origin, manual = false)
        ctx.activity("Started routine: ${routine.name}", JSONObject().put("tool", "routines").put("origin", origin.name))
        return "Routine #${routine.id} \"${routine.name}\" started."
    }
}
