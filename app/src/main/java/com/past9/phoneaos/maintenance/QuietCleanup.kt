package com.past9.phoneaos.maintenance

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.notify.CardMeta
import com.past9.phoneaos.notify.CardStore
import com.past9.phoneaos.notify.NotificationGate
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.triggers.FocusAlarms
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class CleanupReport(
    val ran: Boolean = false,
    val canceledNotifications: Int = 0,
    val closedFocus: Int = 0,
    val channelsRemoved: Int = 0,
    val filesPruned: Int = 0,
)

/**
 * B6 quiet maintenance: runs once per local day from app-open or the unique daily WorkManager job (shared
 * last-local-date guard), gated by Ajudas de UX. Never touches user data or the meeting cache dirs.
 */
object QuietCleanup {
    private const val TAG = "QuietCleanup"
    const val WORK_NAME = "ux_helpers"
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1_000

    suspend fun runIfDue(context: Context, now: Long = System.currentTimeMillis(), force: Boolean = false): CleanupReport {
        val settings = App.graph(context).settings
        if (!settings.uxHelpers()) return CleanupReport()
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        if (!force && settings.cleanupLastDate() == today) return CleanupReport()
        val report = runNow(context, now)
        settings.setCleanupLastDate(today)
        return report
    }

    suspend fun runNow(context: Context, now: Long = System.currentTimeMillis()): CleanupReport {
        val settings = App.graph(context).settings
        if (!settings.uxHelpers()) return CleanupReport()
        var report = CleanupReport(ran = true)
        // 1) orphan/closed card notifications
        runCatching { NotificationGate.cancelOrphanNotifications(context) }
            .onSuccess { report = report.copy(canceledNotifications = it) }
            .onFailure { Log.w(TAG, "orphan sweep failed: ${it::class.java.simpleName}") }
        // 2) abandoned focus sessions past end + 5 min grace (public stop/abandon path, stale query)
        runCatching {
            if (FocusAlarms.closeIfStale(context, now)) report = report.copy(closedFocus = report.closedFocus + 1)
        }.onFailure { Log.w(TAG, "focus sweep failed: ${it::class.java.simpleName}") }
        // 3) rearm alarms idempotently (never fires missed reminders or habit slots)
        runCatching { com.past9.phoneaos.triggers.Routines.rescheduleAll(context) }.onFailure { Log.w(TAG, "rearm routines failed: ${it::class.java.simpleName}") }
        runCatching { Reminders.syncAll(context, force = true) }.onFailure { Log.w(TAG, "rearm reminders failed: ${it::class.java.simpleName}") }
        runCatching { com.past9.phoneaos.people.PersonReminders.syncAll(context) }
            .onFailure { Log.w(TAG, "rearm people failed: ${it::class.java.simpleName}") }
        runCatching { com.past9.phoneaos.triggers.Wakes.rearm(context) }
        runCatching { com.past9.phoneaos.triggers.HabitReminders.syncAll(context, force = true) }
        runCatching { FocusAlarms.rearm(context, false) }
        runCatching { com.past9.phoneaos.places.Geofences.sync(context) }
        runCatching { com.past9.phoneaos.inbox.InboxActions.rearm(context) }
        runCatching { com.past9.phoneaos.data.ChatRetention.pruneIfDue(context, settings, App.graph(context).db) }
        // 4) end open cards whose referenced reminder/habit/obligation/place is no longer active
        runCatching { report = report.copy(canceledNotifications = report.canceledNotifications + sweepExpiredCards(context, now)) }
            .onFailure { Log.w(TAG, "card sweep failed: ${it::class.java.simpleName}") }
        // 5) obsolete channel cleanup (never active catalog/rule channels, never channels with active notifications)
        runCatching { report = report.copy(channelsRemoved = Channels.cleanup(context, activeChannels(context))) }
            .onFailure { Log.w(TAG, "channel cleanup failed: ${it::class.java.simpleName}") }
        // 6) allowlisted temp files older than 7 days + stale drafts
        runCatching {
            var pruned = pruneTemp(context.cacheDir, context.filesDir, now)
            pruned += DraftExpiry.pruneOldDrafts(File(context.filesDir, "drafts"), now)
            report = report.copy(filesPruned = pruned)
        }.onFailure { Log.w(TAG, "temp prune failed: ${it::class.java.simpleName}") }
        return report
    }

    private suspend fun activeChannels(context: Context): Set<String> {
        val g = App.graph(context) ?: return emptySet()
        val ids = HashSet<String>()
        for (row in g.db.reminders().all()) {
            if (!ReminderEscalation.active(row)) continue
            val routineId = Reminders.routineIdOf(row.taskId)
            val rule = when {
                row.taskId >= Reminders.GUARDIAN_KEY_BASE -> ReminderEscalation.rule(ReminderEscalation.NORMAL)
                routineId != null -> g.db.triggers().get(routineId)?.let { Reminders.ruleOf(it) }
                else -> g.db.tasks().task(row.taskId)?.let { Reminders.ruleOf(it) }
            } ?: continue
            if (rule.intensity == ReminderEscalation.OFF) continue
            ids += ReminderEscalation.channelId(rule.intensity, rule.sound, false)
            if (rule.intensity == ReminderEscalation.INSISTENT) ids += ReminderEscalation.channelId(rule.intensity, rule.sound, true)
        }
        for (habit in g.db.habits().active()) {
            if (habit.reminderIntensity == ReminderEscalation.OFF) continue
            val rule = ReminderEscalation.rule(habit.reminderIntensity, ReminderEscalation.SOUND_DEFAULT, urgent = habit.urgent)
            if (rule.intensity == ReminderEscalation.INSISTENT) {
                ids += "habits_insistent_${rule.sound}"
                ids += "habits_insistent_${rule.sound}_dnd"
            } else {
                ids += ReminderEscalation.channelId(rule.intensity, rule.sound, false)
            }
        }
        return ids
    }

    private suspend fun sweepExpiredCards(context: Context, now: Long): Int {
        val g = App.graph(context) ?: return 0
        val dao = CardStore.visibleDao(context)
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        var ended = 0
        for (card in dao.notificationCardsSince(0L, 500)) {
            val meta = runCatching { JSONObject(card.meta) }.getOrNull() ?: continue
            if (meta.optString("state", "open") != "open") continue
            val type = meta.optString("type")
            if (type !in setOf("task", "routine", "guardian", "place", "person")) continue
            val ref = meta.optJSONObject("ref") ?: JSONObject()
            if (ref.optBoolean("adHoc", false)) continue
            val expired = when (type) {
                "task", "routine", "guardian" -> {
                    val key = ref.optLong("reminderId", 0L).takeIf { it > 0 } ?: ref.optLong("taskId", 0L)
                    val row = if (key > 0) g.db.reminders().state(key) else null
                    if (type == "task" && ref.optBoolean("checkin", false) && row?.phase == ReminderEscalation.PHASE_CHECKIN) false
                    else if (row == null || !ReminderEscalation.active(row)) true
                    else if (type == "routine") {
                        val tid = Reminders.routineIdOf(key)
                        val trig = if (tid != null) g.db.triggers().get(tid) else null
                        trig == null || !trig.enabled || trig.reminder == ReminderEscalation.OFF
                    } else if (type == "guardian") {
                        val entry = Reminders.guardianEntryOf(com.past9.phoneaos.guardian.LocalGuardian(g.settings).list(), key)
                        entry == null || (entry.state != "open" && entry.state != "snoozed")
                    } else false
                }
                "place" -> {
                    val tid = ref.optLong("triggerId", 0L)
                    val trig = if (tid > 0) g.db.places().trigger(tid) else null
                    trig == null || !trig.enabled
                }
                "person" -> {
                    val pid = ref.optLong("personId", 0L)
                    val person = if (pid > 0) g.db.people().person(pid) else null
                    val occurrence = meta.optString("key").substringAfterLast(':').toLongOrNull() ?: 0L
                    val dk = ref.optString("dateKey", "")
                    person == null || (dk.isNotBlank() && occurrence > 0 && now - occurrence > 24L * 60 * 60 * 1_000) || (dk.isBlank() && occurrence > 0 && Instant.ofEpochMilli(occurrence).atZone(ZoneId.systemDefault()).toLocalDate().toString() < today)
                }
                else -> false
            }
            if (!expired) continue
            val key = meta.optString("key")
            CardStore.updateMeta(context, card.id) { m ->
                m.put("state", "ended").put("stateLabel", context.getString(R.string.notification_state_ended))
            }
            if (key.isNotBlank()) {
                NotificationGate.cancelNotification(context, key)
                CardStore.cancelNotification(context, card.id, key)
                NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category", "reminders")))
            }
            ended++
        }
        return ended
    }

    /** Regenerable cache allowlist only; meeting-recordings/meeting-outbox and every user dir are excluded. */
    internal fun pruneTemp(cacheDir: File, filesDir: File, now: Long): Int {
        val cacheRoot = runCatching { cacheDir.canonicalFile }.getOrDefault(cacheDir)
        var removed = 0
        fun old(f: File) = now - f.lastModified() > MAX_AGE_MS
        // cacheDir top-level files matching shot-*.jpg|png and dirs extract-*
        cacheRoot.listFiles().orEmpty().forEach { f ->
            val name = f.name
            if (name in setOf("meeting-recordings", "meeting-outbox")) return@forEach
            val shot = f.isFile && name.startsWith("shot-") && (name.endsWith(".jpg") || name.endsWith(".png"))
            val extract = f.isDirectory && name.startsWith("extract-")
            if (shot && old(f)) { if (runCatching { f.delete() }.getOrDefault(false)) removed++ }
            if (extract) {
                removed += pruneTree(f, cacheRoot, now)
                if (f.listFiles().isNullOrEmpty() && runCatching { f.delete() }.getOrDefault(false)) removed++
            }
        }
        // Named shallow roots: browser/shots only; library-camera, voice, screen recursively
        val browserShots = File(cacheRoot, "browser").listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith("shot-") && it.name.endsWith(".png")
        }
        browserShots.filter(::old).forEach { if (runCatching { it.delete() }.getOrDefault(false)) removed++ }
        for (sub in listOf("library-camera", "voice", "screen")) {
            val dir = File(cacheRoot, sub)
            if (!dir.isDirectory) continue
            if (!isUnder(dir, cacheRoot)) continue
            removed += pruneTree(dir, cacheRoot, now)
        }
        return removed
    }

    private fun isUnder(file: File, root: File): Boolean =
        runCatching { file.canonicalPath.startsWith(root.canonicalPath + File.separator) }.getOrDefault(false)

    private fun pruneTree(dir: File, root: File, now: Long): Int {
        var count = 0
        for (f in dir.listFiles().orEmpty()) {
            if (!isUnder(f, root)) continue
            if (f.isDirectory) count += pruneTree(f, root, now)
            else if (now - f.lastModified() > MAX_AGE_MS && runCatching { f.delete() }.getOrDefault(false)) count++
        }
        return count
    }

    fun schedule(context: Context) {
        if (!App.graph(context).settings.uxHelpers()) {
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
            return
        }
        runCatching {
            val req = PeriodicWorkRequestBuilder<UxHelpersWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

class UxHelpersWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching { QuietCleanup.runIfDue(applicationContext) }
        Result.success()
    }
}
