package com.past9.phoneaos.triggers

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.past9.phoneaos.App
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.tools.parseWhen
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** Who started a routine run. AGENT/WORKFLOW runs are self-caused for the loop guard. */
enum class RoutineOrigin {
    USER, AGENT, SCHEDULE, WORKFLOW;

    /** A run spawned by the agent itself or by a workflow is self-caused (loop-guard suppression). */
    val selfCaused: Boolean get() = this == AGENT || this == WORKFLOW

    companion object {
        fun parse(raw: String?): RoutineOrigin? = entries.firstOrNull { it.name.equals(raw?.trim(), true) }
    }
}

/**
 * One workflow system: WHEN (a time, a daily slot, an interval, or an event such as a new email
 * matching a search) + WHAT (a prompt the agent runs on its own). Backed by WorkManager, so
 * routines survive the app being closed and the phone restarting.
 */
object Routines {
    private val dayNames = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

    /** Weekly spec: "SUN 18:00" or "MON,WED,FRI 07:30" -> (days 1..7, hour, minute), or null if it doesn't parse. */
    /**
 * A wall-clock time as routines store it: 0-23 hours and 0-59 minutes, two digits. "24:00", "9:5" and "07:60" are
 * refused here rather than being saved and silently never firing. Returns hour to minute.
 */
fun parseClock(text: String): Pair<Int, Int>? {
    val m = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$").find(text.trim()) ?: return null
    return m.groupValues[1].toInt() to m.groupValues[2].toInt()
}

/** The same clock time written back the way the routine spec keeps it. */
fun clockSpec(hour: Int, minute: Int): String = TimeText.clock(hour, minute)

/**
 * How a reschedule replaces the queued job. From inside the running worker the job must be appended, not replaced:
 * REPLACE would cancel the worker that is asking for the next run. From anywhere else REPLACE is right, so an edited
 * time drops the old slot instead of leaving two.
 */
fun policyFor(running: Boolean): ExistingWorkPolicy =
    if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE

/** An exact date and time for a one-off routine, as the spec stores it (an ISO local date-time). */
fun parseAt(spec: String): java.time.LocalDateTime? =
    runCatching { java.time.LocalDateTime.parse(spec.trim()) }.getOrNull()

fun atSpec(at: java.time.LocalDateTime): String = at.toString().take(16)

fun parseWeekly(spec: String): Triple<Set<Int>, Int, Int>? = runCatching {
        val (d, t) = spec.trim().split(Regex("\\s+"), limit = 2)
        val days = d.split(",").map { x -> dayNames.indexOfFirst { x.trim().uppercase().startsWith(it) } + 1 }.toSet()
        val (h, m) = t.split(":").map { it.toInt() }
        if (days.any { it < 1 } || days.isEmpty() || h !in 0..23 || m !in 0..59) null else Triple(days, h, m)
    }.getOrNull()

    /** @param context when given, the label is in the app's language (English without it). */
    fun weeklyLabel(spec: String, context: Context? = null): String = parseWeekly(spec)?.let { (days, h, m) ->
        val long = if (context == null) listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
            else (1..7).map { java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.FULL, context.resources.configuration.locales[0]) }
        val d = when {
            days == setOf(1, 2, 3, 4, 5) -> context?.getString(com.past9.phoneaos.R.string.svc_weekly_weekday) ?: "weekday"
            days == setOf(6, 7) -> context?.getString(com.past9.phoneaos.R.string.svc_weekly_weekend) ?: "weekend day"
            days.size == 1 -> long[days.first() - 1]
            else -> days.sorted().joinToString(", ") { long[it - 1].take(3) }
        }
        context?.getString(com.past9.phoneaos.R.string.svc_weekly_every, d, h, m) ?: "Every $d at " + TimeText.clock(h, m)
    } ?: context?.getString(com.past9.phoneaos.R.string.svc_weekly) ?: "Weekly"

    private fun name(id: Long) = "routine-$id"
    private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Milliseconds until the next run, or null if it never runs again. */
    fun nextRunIn(t: TriggerRow, now: ZonedDateTime = ZonedDateTime.now()): Long? = when (t.kind) {
        "at" -> parseWhen(t.spec)?.let { it - now.toInstant().toEpochMilli() }?.takeIf { it > 0 }
        "daily", Overnight.KIND -> runCatching {
            val (h, m) = t.spec.split(":").map { it.toInt() }
            var next = now.with(LocalTime.of(h, m)).withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            Duration.between(now, next).toMillis()
        }.getOrNull()
        "weekly" -> parseWeekly(t.spec)?.let { (days, h, m) ->
            (0..7).asSequence().map { now.toLocalDate().plusDays(it.toLong()).atTime(h, m).atZone(now.zone) }
                .firstOrNull { it.isAfter(now) && it.dayOfWeek.value in days }?.let { Duration.between(now, it).toMillis() }
        }
        "interval", Watchers.KIND, com.past9.phoneaos.cards.CardScripts.KIND -> t.lastRunAt?.let { (it + (t.spec.toLongOrNull() ?: 60) * 60_000 - now.toInstant().toEpochMilli()).coerceAtLeast(0) } ?: ((t.spec.toLongOrNull() ?: 60) * 60_000)
        "email" -> 15 * 60_000L
        Wakes.KIND -> t.spec.toLongOrNull()?.let { it - now.toInstant().toEpochMilli() }?.coerceAtLeast(0)
        else -> null // "notification" fires on arrival, not on a clock
    }

    /** The scheduled moment (epoch ms) of the next run of a clock-based routine, or null. */
    fun nextSlot(t: TriggerRow, now: ZonedDateTime = ZonedDateTime.now()): Long? = when (t.kind) {
        "at" -> parseWhen(t.spec)?.takeIf { it > now.toInstant().toEpochMilli() }
        else -> nextRunIn(t, now)?.let { now.toInstant().toEpochMilli() + it }
    }

    /** Kinds that fire at a set clock time: the ones that can be missed while the app is dead. */
    val timed = setOf("at", "daily", "weekly")

    /** The latest moment this routine was due at or before [now] (epoch ms), or null if it has none. */
    fun lastDue(t: TriggerRow, now: ZonedDateTime = ZonedDateTime.now()): Long? = when (t.kind) {
        "at" -> parseWhen(t.spec)?.takeIf { it <= now.toInstant().toEpochMilli() }
        "daily" -> runCatching {
            val (h, m) = t.spec.split(":").map { it.toInt() }
            var d = now.with(LocalTime.of(h, m)).withSecond(0).withNano(0)
            if (d.isAfter(now)) d = d.minusDays(1)
            d.toInstant().toEpochMilli()
        }.getOrNull()
        "weekly" -> parseWeekly(t.spec)?.let { (days, h, m) ->
            (0..7).asSequence().map { now.toLocalDate().minusDays(it.toLong()).atTime(h, m).atZone(now.zone) }
                .firstOrNull { !it.isAfter(now) && it.dayOfWeek.value in days }?.toInstant()?.toEpochMilli()
        }
        else -> null
    }

    /** Should a run that was due at [due] still be made up? Not if it ran since, or the routine did not exist yet. */
    fun missed(t: TriggerRow, due: Long, store: RunStore, now: Long = System.currentTimeMillis()): Boolean =
        t.enabled && t.kind in timed && due > t.createdAt && (t.lastRunAt ?: 0L) < due && RunLedger.owed(store, t.id, due, now)

    /**
     * After the app (or the phone) was off: every clock routine whose time passed without a run gets ONE run now, however
     * many slots it missed. Also makes sure each routine has its next run queued. The ledger stops any double run.
     */
    suspend fun catchUp(context: Context, now: ZonedDateTime = ZonedDateTime.now()) {
        val g = App.graph(context)
        val store = PrefsRunStore(context)
        val wm = WorkManager.getInstance(context)
        val linked = runCatching { com.past9.phoneaos.server.ServerLink(g.settings).configured }.getOrDefault(false)
        for (t in g.db.triggers().list().filter { it.enabled }) {
            if (serverOwned(t, linked)) {
                // Linked server/auto routines have exactly one owner: never queue a phone catch-up behind its back.
                ensureScheduled(context, t)
                continue
            }
            ensureScheduled(context, t)
            val due = lastDue(t, now) ?: continue
            if (!missed(t, due, store, now.toInstant().toEpochMilli())) continue
            wm.enqueueUniqueWork("routine-catchup-${t.id}-$due", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<RoutineWorker>().setInputData(workDataOf("id" to t.id, "slot" to due, "late" to true, "origin" to RoutineOrigin.SCHEDULE.name)).setConstraints(net).build())
        }
    }

    /** Queue the next run if none is waiting. Leaves a pending or running job alone (unlike [schedule], which replaces it). */
    fun ensureScheduled(context: Context, t: TriggerRow) {
        if (!t.enabled || t.kind !in timed) return
        val wm = WorkManager.getInstance(context)
        if (serverOwned(context, t)) {
            wm.cancelUniqueWork(name(t.id))
            com.past9.phoneaos.system.ExactAlarms.cancel(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id)
            return
        }
        val busy = runCatching { wm.getWorkInfosForUniqueWork(name(t.id)).get().any { !it.state.isFinished } }.getOrDefault(false)
        if (!busy) schedule(context, t)
        // A queued job can outlive its alarm (a force-stop clears alarms, not WorkManager): arm it again, it replaces itself.
        else if (t.kind != Overnight.KIND) nextSlot(t)?.let { com.past9.phoneaos.system.ExactAlarms.set(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id, it, clock = t.kind == "at") }
    }

    fun schedule(context: Context, t: TriggerRow) {
        val wm = WorkManager.getInstance(context)
        // Wakes have their own clock (one alarm for all of them, merged): see Wakes.
        if (t.kind == Wakes.KIND) { App.graph(context).scope.launch { runCatching { Wakes.rearm(context) } }; return }
        if (serverOwned(context, t)) {
            wm.cancelUniqueWork(name(t.id))
            com.past9.phoneaos.system.ExactAlarms.cancel(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id)
            return
        }
        if (!t.enabled || t.kind !in timed) com.past9.phoneaos.system.ExactAlarms.cancel(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id)
        if (!t.enabled) { wm.cancelUniqueWork(name(t.id)); return }
        val data = workDataOf("id" to t.id, "origin" to RoutineOrigin.SCHEDULE.name)
        val running = runCatching {
            wm.getWorkInfosForUniqueWork(name(t.id)).get().any { it.state == androidx.work.WorkInfo.State.RUNNING }
        }.getOrDefault(false)
        val policy = policyFor(running)
        when (t.kind) {
            "interval", "email", Watchers.KIND, com.past9.phoneaos.cards.CardScripts.KIND -> {
                val minutes = if (t.kind == "email") 15L else (t.spec.toLongOrNull() ?: 60L).coerceAtLeast(15)
                wm.enqueueUniquePeriodicWork(name(t.id), ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<RoutineWorker>(minutes, TimeUnit.MINUTES).setInputData(data).setConstraints(net).build())
            }
            "notification" -> wm.cancelUniqueWork(name(t.id))
            Overnight.KIND -> {
                // The night shift waits for the charger as well as the clock.
                val delay = nextRunIn(t) ?: return
                wm.enqueueUniqueWork(name(t.id), policy, OneTimeWorkRequestBuilder<RoutineWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setInputData(data).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresCharging(true).build()).build())
            }
            else -> {
                val now = ZonedDateTime.now()
                val slot = nextSlot(t, now) ?: run { wm.cancelUniqueWork(name(t.id)); com.past9.phoneaos.system.ExactAlarms.cancel(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id); return }
                val delay = slot - now.toInstant().toEpochMilli()
                // The exact alarm is what makes it run ON TIME (WorkManager's delay is batched into Doze windows,
                // hours late on a sleeping Samsung); the job below stays as the backup and the ledger runs the slot once.
                // A one-off ("at") is usually something the user wants to hear at that minute: an alarm-clock alarm.
                com.past9.phoneaos.system.ExactAlarms.set(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, t.id, slot, clock = t.kind == "at")
                wm.enqueueUniqueWork(name(t.id), policy,
                    OneTimeWorkRequestBuilder<RoutineWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf("id" to t.id, "slot" to slot, "origin" to RoutineOrigin.SCHEDULE.name)).setConstraints(net).build())
            }
        }
    }

    /**
     * Claims an idempotency key for one routine execution. The first execution accepts the key; a replay with the
     * same key (for example a retried trigger delivery) is rejected without enqueueing or running anything. Keys
     * older than seven days are pruned so the ledger stays bounded.
     */
    @Synchronized
    internal fun claimExecutionKey(context: Context, executionKey: String?, now: Long = System.currentTimeMillis()): Boolean {
        val key = executionKey?.trim().orEmpty()
        if (key.isEmpty()) return true
        val prefs = context.getSharedPreferences("routine_exec_keys", Context.MODE_PRIVATE)
        val cutoff = now - 7L * 24 * 60 * 60 * 1000
        val editor = prefs.edit()
        for (k in prefs.all.keys) {
            val at = (prefs.all[k] as? Long) ?: 0L
            if (at < cutoff) editor.remove(k)
        }
        val existing = prefs.all[key] as? Long
        if (existing != null && existing >= cutoff) {
            editor.apply()
            return false
        }
        editor.putLong(key, now).apply()
        return true
    }

    /** Linked-server ownership: `server` and `auto` routines run on the server, not on the phone. */
    internal fun runsOnServerOnly(t: TriggerRow, serverLinked: Boolean, manual: Boolean): Boolean =
        !manual && serverLinked && t.location in setOf("server", "auto")

    internal fun serverOwned(t: TriggerRow, serverLinked: Boolean): Boolean =
        t.kind != Wakes.KIND && runsOnServerOnly(t, serverLinked, manual = false)

    internal fun serverOwned(context: Context, t: TriggerRow): Boolean = runCatching {
        serverOwned(t, com.past9.phoneaos.server.ServerLink(App.graph(context).settings).configured)
    }.getOrDefault(false)

    fun runNow(
        context: Context, id: Long, context_: String = "",
        origin: RoutineOrigin = if (context_.trim().isEmpty()) RoutineOrigin.USER else RoutineOrigin.SCHEDULE,
        manual: Boolean = origin == RoutineOrigin.USER && context_.trim().isEmpty(),
        executionKey: String? = null,
    ) {
        if (!claimExecutionKey(context, executionKey)) return
        WorkManager.getInstance(context).enqueueUniqueWork("$id-now-${System.currentTimeMillis() / 60_000}", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RoutineWorker>().setInputData(workDataOf(
                "id" to id, "manual" to manual, "context" to context_, "origin" to origin.name,
                "executionKey" to executionKey.orEmpty(),
            )).build())
    }

    /** The application context, set once by the App graph, so an outside caller can fire without holding one. */
    @Volatile
    var appContext: Context? = null

    /**
     * Fire a routine for an outside caller (an automation app: GitHub issue #18), by id or by name, and return the id of
     * a run whose FULL result it can collect from AutomationRuns. The routine goes through the same worker as [runNow].
     *
     * Null when nothing matches, or when two routines share the name: guessing which one the user meant is how the
     * wrong thing runs. Nothing is changed when it returns null.
     */
    fun runTraced(nameOrId: String, source: String): String? {
        val ctx = appContext ?: return null
        val key = nameOrId.trim()
        if (key.isEmpty()) return null
        val all = runCatching { kotlinx.coroutines.runBlocking { App.graph(ctx).db.triggers().list() } }.getOrNull() ?: return null
        val id = key.toLongOrNull()
        val matches = if (id != null) all.filter { it.id == id } else all.filter { it.name.equals(key, ignoreCase = true) }
        if (matches.size != 1) return null
        val routine = matches.single()
        val runId = com.past9.phoneaos.automation.AutomationRuns.start("run")
        WorkManager.getInstance(ctx).enqueue(
            OneTimeWorkRequestBuilder<RoutineWorker>()
                .setInputData(workDataOf("id" to routine.id, "manual" to true, "context" to source.trim(), "run" to runId, "origin" to RoutineOrigin.USER.name))
                .build())
        return runId
    }

    fun cancel(context: Context, id: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(name(id))
        com.past9.phoneaos.system.ExactAlarms.cancel(context, com.past9.phoneaos.system.ExactAlarms.ACTION_ROUTINE, id)
    }

    suspend fun rescheduleAll(context: Context) = App.graph(context).db.triggers().list().forEach { schedule(context, it) }

    fun selfCaused(origin: RoutineOrigin): Boolean = origin == RoutineOrigin.AGENT || origin == RoutineOrigin.WORKFLOW

    /**
     * Loop guard for an automatic run: a self-caused (AGENT/WORKFLOW) run within 1 hour of another self-caused run,
     * or more than 3 automatic runs in 10 minutes, is suppressed. Returns the skip line, or null when allowed
     * (and records the allowed run). Manual runs always bypass the guard.
     */
    internal fun guardSkip(context: Context, id: Long, origin: RoutineOrigin, manual: Boolean, now: Long = System.currentTimeMillis()): String? {
        if (manual) return null
        val guardPrefs = context.getSharedPreferences("routine_loop_guard_$id", Context.MODE_PRIVATE)
        val runs = guardPrefs.getString("runs", "").orEmpty().split(",").mapNotNull { raw ->
            val parts = raw.trim().split(":")
            val at = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            com.past9.phoneaos.agent.LoopGuard.Run(at, parts.getOrNull(1) == "1")
        }
        val currentSelfCaused = selfCaused(origin)
        if (com.past9.phoneaos.agent.LoopGuard.shouldSuppress(runs, now, currentSelfCaused)) {
            return "Suppressed by loop guard (self-caused or more than 3 runs in 10 minutes)."
        }
        // Global cap: the bot as a whole may not run more than 3 automatic actions per 10 minutes, even across
        // different routines; this stops chains that rotate through several routines.
        val global = context.getSharedPreferences("routine_loop_guard_global", Context.MODE_PRIVATE)
        val globalRuns = global.getString("runs", "").orEmpty().split(",").mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it in 0..com.past9.phoneaos.agent.LoopGuard.RUN_WINDOW_MS }
        if (globalRuns.size >= com.past9.phoneaos.agent.LoopGuard.MAX_RUNS) {
            return "Suppressed by loop guard (self-caused or more than 3 runs in 10 minutes)."
        }
        val encoded = (runs + com.past9.phoneaos.agent.LoopGuard.Run(now, currentSelfCaused))
            .joinToString(",") { "${it.at}:${if (it.selfCaused) "1" else "0"}" }
        guardPrefs.edit().putString("runs", encoded).apply()
        global.edit().putString("runs", (globalRuns + now).joinToString(",")).apply()
        return null
    }

    /**
     * Run a routine prompt through the app's runtime with the origin recorded. Used by RoutineWorker and other
     * routine producers; loops are stopped by the origin-derived self-caused guard.
     */
    suspend fun runBackground(
        context: Context,
        name: String,
        prompt: String,
        routine: TriggerRow? = null,
        origin: RoutineOrigin = RoutineOrigin.USER,
        silentIf: ((String) -> Boolean)? = null,
        role: com.past9.phoneaos.agent.PromptRole = com.past9.phoneaos.agent.PromptRole.ROUTINE,
        route: com.past9.phoneaos.data.ModelRoute =
            if (role == com.past9.phoneaos.agent.PromptRole.MAIN) com.past9.phoneaos.data.ModelRoute.CHAT else com.past9.phoneaos.data.ModelRoute.ROUTINE,
        post: com.past9.phoneaos.agent.Post = com.past9.phoneaos.agent.Post.CHAT_AND_NOTIFY,
        notifyFailure: Boolean = true,
        onError: ((String) -> Unit)? = null,
        executionKey: String? = null,
    ): String {
        if (!claimExecutionKey(context, executionKey)) {
            return org.json.JSONObject().put("ok", false).put("denied", true)
                .put("error", org.json.JSONObject().put("code", "duplicate_execution")
                    .put("message", "This routine execution was already accepted.")).toString()
        }
        return App.graph(context).runtime.runBackground(
            name = name, prompt = prompt, silentIf = silentIf, role = role, route = route, routine = routine,
            post = post, notifyFailure = notifyFailure, onError = onError, origin = origin,
        )
    }

    /** Pull the newest message id out of a Composio GMAIL_FETCH_EMAILS result, whatever its shape. */
    fun newestMessageId(data: JSONObject): String? {
        val arr = data.optJSONArray("messages") ?: data.optJSONObject("data")?.optJSONArray("messages") ?: return null
        val first = arr.optJSONObject(0) ?: return null
        return first.optString("messageId").ifBlank { first.optString("id") }.ifBlank { null }
    }
}

class RoutineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /** The text this run produced, handed to the automation app that asked for it (Routines.runTraced). */
    private var payload: String? = null

    override suspend fun doWork(): Result {
        // An outside caller (GitHub issue #18) asked for this run by name and is polling for the answer: it gets the
        // whole text, not the 500 characters a routine row keeps.
        val runId = inputData.getString("run")?.takeIf { it.isNotBlank() }
        val result = try { runBody() } catch (t: Throwable) {
            if (runId != null) com.past9.phoneaos.automation.AutomationRuns.fail(runId, "The routine stopped: ${t.message ?: t::class.java.simpleName}")
            throw t
        }
        if (runId != null) com.past9.phoneaos.automation.AutomationRuns.finish(runId, payload ?: "It ran, and had nothing to report.")
        return result
    }

    private suspend fun runBody(): Result {
        val g = App.graph(applicationContext)
        val id = inputData.getLong("id", -1)
        val t = g.db.triggers().get(id) ?: return Result.success()
        if (t.kind == Wakes.KIND && !inputData.getBoolean("manual", false)) return Result.success() // fired by Wakes, never here
        val manual = inputData.getBoolean("manual", false) && inputData.getString("context").isNullOrEmpty()
        val origin = RoutineOrigin.parse(inputData.getString("origin"))
            ?: if (manual) RoutineOrigin.USER else RoutineOrigin.SCHEDULE
        if (!t.enabled && !inputData.getBoolean("manual", false)) return Result.success()
        // Kill switch and routine pause are checked before any predicate, flow, script or model call.
        val policy = com.past9.phoneaos.policy.PolicyStore(g.settings)
        val pausedWhy = when {
            policy.paused("global") -> "The agent is paused."
            policy.paused("routine", t.id.toString()) || policy.paused("routine", t.name) -> "That routine is paused."
            else -> null
        }
        if (pausedWhy != null) {
            val line = "Paused: $pausedWhy"
            payload = line
            g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = line)) }
            com.past9.phoneaos.system.AgentLog.record(g.db, "policy", t.id, t.name, "kill_switch: $pausedWhy", "denied", g.app)
            if (t.kind in setOf("daily", "weekly", "interval", "email", Watchers.KIND, com.past9.phoneaos.cards.CardScripts.KIND, Overnight.KIND) && !manual)
                g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
            if (t.kind == "at" && !manual) g.db.triggers().upsert(t.copy(enabled = false))
            return Result.success()
        }

        // A routine assigned to the personal server runs there; without a linked server it falls back to this phone.
        if (Routines.serverOwned(t, com.past9.phoneaos.server.ServerLink(g.settings).configured)) {
            val line = "Runs on the personal server; skipped on this phone."
            payload = line
            val now = System.currentTimeMillis()
            val slot = inputData.getLong("slot", 0L)
            if (slot > 0) {
                val store = PrefsRunStore(applicationContext)
                if (RunLedger.claim(store, id, slot, retried = runAttemptCount > 0) != RunLedger.Verdict.SKIP) RunLedger.done(store, id, slot)
            }
            g.db.triggers().get(id)?.let { cur ->
                val updated = if (t.kind == "at" && !manual) cur.copy(enabled = false, lastRunAt = now, lastResult = line) else cur.copy(lastRunAt = now, lastResult = line)
                g.db.triggers().upsert(updated)
                if (t.kind in setOf("daily", "weekly", "interval", "at")) Routines.schedule(applicationContext, updated)
            }
            com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, line, "skipped", g.app)
            return Result.success()
        }

        if (t.kind == com.past9.phoneaos.cards.CardScripts.KIND) {
            val ok = runCatching { com.past9.phoneaos.cards.CardScripts.tick(applicationContext, t) }
            val out = ok.getOrElse { applicationContext.getString(com.past9.phoneaos.R.string.svc_routine_refresh_failed, it.message) }
            payload = out
            g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = out.take(300))) }
            com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, out, if (ok.isSuccess) "ok" else "failed", g.app)
            return Result.success()
        }
        if (t.kind == Watchers.KIND) {
            val out = runCatching { Watchers.tick(applicationContext, t) }.getOrElse { applicationContext.getString(com.past9.phoneaos.R.string.svc_routine_check_failed, it.message) }
            payload = out
            g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = out.take(300))) }
            return Result.success()
        }
        if (t.kind == Overnight.KIND) {
            val ok = runCatching { Overnight.run(g, full = true) }
            val out = ok.getOrElse { applicationContext.getString(com.past9.phoneaos.R.string.svc_routine_overnight_failed, it.message) }
            payload = out
            g.db.triggers().upsert(t.copy(lastRunAt = System.currentTimeMillis(), lastResult = out.take(500)))
            if (!manual) Routines.schedule(applicationContext, g.db.triggers().get(id)!!)
            if (ok.isFailure) com.past9.phoneaos.system.AgentLog.record(g.db, "night", 0, "Overnight", out, "failed", g.app)
            return Result.success()
        }
        // Once per scheduled slot, however many things start it (the queued job, a catch-up, a WorkManager retry).
        val slot = inputData.getLong("slot", 0L)
        val store = PrefsRunStore(applicationContext)
        val timedRun = slot > 0 && !inputData.getBoolean("manual", false) && t.kind in setOf("at", "daily", "weekly")
        var lateNote = ""
        if (timedRun) {
            val verdict = RunLedger.claim(store, id, slot, retried = runAttemptCount > 0)
            if (verdict == RunLedger.Verdict.SKIP) {
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "Already ran for this slot; skipped.", "skipped", g.app)
                return Result.success()
            }
            if (verdict == RunLedger.Verdict.RERUN) lateNote = "(The app was closed partway through the last attempt at this, so some of it may already be done. Check before you redo anything.)\n"
            if (System.currentTimeMillis() - slot > 10 * 60_000) lateNote += "(This was due at ${java.time.Instant.ofEpochMilli(slot).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0)} and runs late because the phone or app was off then. Run it once; don't repeat missed days.)\n"
        }
        // Loop guard: a self-caused (AGENT/WORKFLOW) run within 1 hour, or more than 3 automatic runs in 10 minutes
        // of this routine, is a loop; skip with audit/no wake/notification and keep the routine scheduled. Manual
        // runs always bypass it and record nothing.
        var guardSkipped: String? = null
        if (!manual) {
            val now = System.currentTimeMillis()
            guardSkipped = Routines.guardSkip(applicationContext, id, origin, manual = false, now = now)
            if (guardSkipped != null) {
                g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = now, lastResult = guardSkipped!!)) }
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, guardSkipped!!, "skipped", g.app)
                if (timedRun) RunLedger.done(store, id, slot)
                if ((t.kind == "daily" || t.kind == "weekly") && !manual) g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
                payload = guardSkipped
                return Result.success()
            }
        }
        val flowPrefix0 = inputData.getString("context").orEmpty() + lateNote
        var flowPrefix = flowPrefix0
        var prompt = flowPrefix0 + t.prompt
        var cursor = t.cursor
        if (t.kind == "email" && !manual) {
            // Event trigger: only run when a NEW email matches the search.
            val call = runCatching { g.runtime.composio.execute("GMAIL_FETCH_EMAILS", JSONObject().put("query", t.spec).put("max_results", 3)) }
            val res = call.getOrNull() ?: run {
                // Gmail unreachable. Retrying forever kept this periodic job in backoff for days (it never once
                // completed on his phone): try twice, then record why and wait for the next period.
                if (runAttemptCount < 2) return Result.retry()
                val why = applicationContext.getString(com.past9.phoneaos.R.string.svc_routine_gmail_failed, call.exceptionOrNull()?.message?.take(200))
                g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = why)) }
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, why, "failed", g.app)
                return Result.success()
            }
            val newest = Routines.newestMessageId(res.optJSONObject("data") ?: res) ?: run {
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "No matching email in the answer.", "info", g.app)
                return Result.success()
            }
            if (cursor.isBlank()) { // first look: just remember
                g.db.triggers().upsert(t.copy(cursor = newest))
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "First look; remembered the newest match.", "info", g.app)
                return Result.success()
            }
            if (newest == cursor) {
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "No new email.", "info", g.app)
                return Result.success()
            }
            cursor = newest
            flowPrefix = "A new email matched \"${t.spec}\" (message id $newest). Read it with your Gmail tools, then: "
            prompt = flowPrefix + t.prompt
        }

        // Pre-check predicate (automatic runs only): wakeAgent:false skips the model silently; errors fail open.
        if (!manual && t.predicate.isNotBlank()) {
            val invalid = com.past9.phoneaos.agent.RoutinePredicate.validateScript(t.predicate)
            if (invalid != null) {
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "Predicate refused (failed open): $invalid", "failed", g.app)
            } else {
                val pre = Watchers.execute(applicationContext, t.predicate, "{}", timeoutSeconds = com.past9.phoneaos.agent.RoutinePredicate.TIMEOUT_SECONDS)
                when (val d = com.past9.phoneaos.agent.RoutinePredicate.decide(pre.ok, pre.json?.toString(), pre.raw.take(200))) {
                    is com.past9.phoneaos.agent.RoutinePredicate.Decision.Skip -> {
                        val line = "Skipped by predicate" + (if (d.reason.isNotBlank()) ": ${d.reason}" else ".")
                        g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = line, cursor = cursor)) }
                        com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, line, "skipped", g.app)
                        if (timedRun) RunLedger.done(store, id, slot)
                        if ((t.kind == "daily" || t.kind == "weekly") && !manual) g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
                        payload = line
                        return Result.success()
                    }
                    is com.past9.phoneaos.agent.RoutinePredicate.Decision.WakeOnError ->
                        com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, "Predicate failed open: ${d.why}", "info", g.app)
                    else -> Unit
                }
            }
        }
        // Manual runs are always loud; only automatic runs may end quietly on the exact marker.
        val silentIf: ((String) -> Boolean)? = if (manual) null else com.past9.phoneaos.agent.SilentMarker::isSilent

        // P2.6 routine flow: run the chain in order, passing {{output}} to the next step. Predicate, loop guard and
        // slot ledger above already ran once for the whole flow. The field is ignored while the feature flag is off.
        val flow = if (g.settings.routineFlowsEnabled()) RoutineFlow.parse(t.flowJson) else RoutineFlow.Parsed.Empty
        if (flow is RoutineFlow.Parsed.Ok) {
            var failureNotified = false
            var intermediateSilent: String? = null
            val run = RoutineFlow.execute(
                rawFlow = t.flowJson,
                lookup = { rid -> g.db.triggers().get(rid)?.prompt },
                runStep = { index, stepPrompt ->
                    val fullPrompt = if (index == 0 && flowPrefix.isNotBlank()) flowPrefix + stepPrompt else stepPrompt
                    val isLast = index == flow.steps.lastIndex
                    var stepError: String? = null
                    val out = Routines.runBackground(
                        applicationContext, t.name, fullPrompt,
                        routine = t, origin = origin,
                        silentIf = if (isLast) silentIf else null,
                        post = if (isLast) com.past9.phoneaos.agent.Post.CHAT_AND_NOTIFY else com.past9.phoneaos.agent.Post.NONE,
                        notifyFailure = true,
                        onError = { err -> stepError = err; failureNotified = true },
                    )
                    val err = stepError
                    if (err != null) RoutineFlow.StepResult(failure = err)
                    else if (!manual && com.past9.phoneaos.agent.SilentMarker.isSilent(out)) {
                        if (!isLast) intermediateSilent = out
                        RoutineFlow.StepResult(output = out, silent = true)
                    } else RoutineFlow.StepResult(output = out)
                },
                onStepResult = { index, res ->
                    val row = g.db.triggers().get(id)
                    if (row != null) {
                        val text = res.failure ?: res.output
                        g.db.triggers().upsert(row.copy(lastRunAt = System.currentTimeMillis(), lastResult = text, cursor = cursor))
                        com.past9.phoneaos.system.AgentLog.record(g.db, "routine", id, "${t.name} · step ${index + 1}/${flow.steps.size}", text.take(300), if (res.failure != null) "failed" else "ok", g.app)
                    }
                },
            )
            payload = run.output
            intermediateSilent?.let { quiet ->
                g.db.chat().insert(com.past9.phoneaos.data.ChatItem(kind = "agent", text = quiet,
                    meta = JSONObject().put("routine", t.name).put("quiet", true).toString()))
            }
            if (!run.ok) {
                if (!failureNotified) {
                    val title = applicationContext.getString(com.past9.phoneaos.R.string.rt_routine_didnt_run, t.name)
                    val cardKey = "routine:${t.id}:${System.currentTimeMillis()}"
                    val cardText = com.past9.phoneaos.notify.CardText.template(applicationContext, "routine", cardKey, run.output.take(180))
                    runCatching {
                        com.past9.phoneaos.notify.NotificationGate.publish(applicationContext,
                            com.past9.phoneaos.notify.CardSpec(
                                key = cardKey, type = "routine", title = title, text = cardText,
                                category = com.past9.phoneaos.notify.CardCategory.REMINDERS,
                                channelId = com.past9.phoneaos.system.AndroidPhone.CH_MESSAGES,
                                actions = listOf(com.past9.phoneaos.notify.CardAction("seen", applicationContext.getString(com.past9.phoneaos.R.string.action_seen), "seen", primary = true)),
                            ))
                    }
                }
                g.db.triggers().get(id)?.let { g.db.triggers().upsert(it.copy(lastRunAt = System.currentTimeMillis(), lastResult = run.output, cursor = cursor,
                    enabled = if (t.kind == "at" && !manual) false else it.enabled)) }
                com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, run.output, "failed", g.app)
                if (timedRun) RunLedger.done(store, id, slot)
                if ((t.kind == "daily" || t.kind == "weekly") && !manual) g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
                return Result.success()
            }
            val row = g.db.triggers().get(id) ?: return Result.success()
            g.db.triggers().upsert(row.copy(lastRunAt = System.currentTimeMillis(), lastResult = run.output, cursor = cursor,
                enabled = if (t.kind == "at" && !manual) false else row.enabled))
            com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, run.output, if (lateNote.isBlank()) "ok" else "info", g.app)
            if (timedRun) RunLedger.done(store, id, slot)
            if ((t.kind == "daily" || t.kind == "weekly") && !manual) g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
            return Result.success()
        }

        var failure: String? = null
        val out = runCatching { Routines.runBackground(applicationContext, t.name, prompt, routine = t, origin = origin, silentIf = silentIf, onError = { failure = it }) }.getOrElse { e ->
            // The run itself threw: leave a failed line in the feed, then let WorkManager see the failure as before.
            com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, e.message ?: e::class.java.simpleName, "failed", g.app)
            throw e
        }
        payload = out
        val error = failure
        // Re-read: the row may have been edited while this ran.
        val now = g.db.triggers().get(id) ?: return Result.success()
        g.db.triggers().upsert(now.copy(lastRunAt = System.currentTimeMillis(), lastResult = error ?: out, cursor = cursor,
            enabled = if (t.kind == "at" && !manual) false else now.enabled))
        com.past9.phoneaos.system.AgentLog.record(g.db, "routine", t.id, t.name, error ?: out, if (error != null) "failed" else if (lateNote.isBlank()) "ok" else "info", g.app)
        if (timedRun) RunLedger.done(store, id, slot)
        if ((t.kind == "daily" || t.kind == "weekly") && !manual) g.db.triggers().get(id)?.let { Routines.schedule(applicationContext, it) }
        return Result.success()
    }
}
