package com.past9.phoneaos.triggers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.system.ForegroundGuard
import com.past9.phoneaos.system.Identity
import com.past9.phoneaos.tasks.planCompletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Task reminders on the phone. One reminder is a bounded sequence of attempts: each attempt is an
 * alarm, a notification in an intensity-specific channel, and for `insistent` a short ring. The
 * sequence lives in `reminder_state`, so reboot, an app update and a dead process all resume it.
 */
object Reminders {
    /** The legacy single channel. Kept so an installed device does not lose what is posted in it. */
    const val CHANNEL = "reminders"

    private val lock = Mutex()
    private fun prefs(context: Context) = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    private fun armed(context: Context): MutableMap<Long, Long> = runCatching {
        val o = JSONObject(prefs(context).getString("armed", "{}")!!); o.keys().asSequence().associate { it.toLong() to o.getLong(it) }.toMutableMap()
    }.getOrElse { mutableMapOf() }
    private fun said(context: Context): MutableSet<String> = prefs(context).getStringSet("said", emptySet())!!.toMutableSet()
    private fun save(context: Context, armed: Map<Long, Long>, said: Set<String>) {
        prefs(context).edit().putString("armed", JSONObject(armed.mapKeys { it.key.toString() }).toString()).putStringSet("said", said).commit()
    }

    fun notificationId(id: Long): Int = 200_000 + id.toInt()

    /**
     * Routine escalations live in the same `reminder_state` table, keyed above every id a task can reach, so the
     * engine, the alarm and the ring service serve both without a second table or a second engine.
     */
    const val ROUTINE_KEY_BASE = 10_000_000L

    fun routineKey(triggerId: Long): Long = ROUTINE_KEY_BASE + triggerId

    /** The routine behind a key, or null when the key belongs to a task or guardian obligation. */
    fun routineIdOf(key: Long): Long? = (key - ROUTINE_KEY_BASE).takeIf { key >= ROUTINE_KEY_BASE && key < GUARDIAN_KEY_BASE }

    /**
     * Local guardian obligations share the same reminder_state table and alarm engine, keyed above routines.
     * The key is derived from the encrypted local entry id; [guardianEntryOf] resolves it back from the list.
     */
    const val GUARDIAN_KEY_BASE = 50_000_000L

    fun guardianKey(entryId: String): Long = GUARDIAN_KEY_BASE + (entryId.hashCode().toLong() and 0xFFFFFFL)

    fun guardianEntryOf(entries: List<com.past9.phoneaos.guardian.LocalGuardian.Entry>, key: Long): com.past9.phoneaos.guardian.LocalGuardian.Entry? =
        if (key < GUARDIAN_KEY_BASE) null else entries.firstOrNull { guardianKey(it.id) == key }

    /**
     * The in-app test button schedules a real reminder while the app is on screen by definition, and a
     * ring nobody hears proves nothing. The id is remembered and consumed by the one fire that honors
     * it, so the "already looking at it" skip still applies to every ordinary reminder.
     */
    private const val RING_KEY = "ring_request"

    fun requestRing(context: Context, id: Long) {
        prefs(context).edit().putLong(RING_KEY, id).commit()
    }

    /** How far ahead the throwaway row a preview rings is placed: far enough to save and sync, near enough to hear. */
    const val PREVIEW_LEAD_MS = 15_000L

    /**
     * The row a preview rings, built from the person's own values instead of a fixed worst case. Only the id,
     * the title and the due instant differ from what the sheet would save, so the sound that plays is the one
     * the saved reminder really makes.
     */
    fun previewRow(row: TaskRow, title: String, now: Long): TaskRow =
        row.copy(id = 0, title = title, owner = "user", dueAt = now + PREVIEW_LEAD_MS)

    /**
     * Rings [row]'s own reminder once, through the same service an ordinary reminder uses, and returns the
     * throwaway task's id (-1 when the graph is not up). The previous preview row is replaced, so repeated
     * taps never leave an older test ringing.
     */
    suspend fun preview(context: Context, row: TaskRow): Long {
        val g = App.graph(context) ?: return -1L
        val title = context.getString(R.string.rel_test_task)
        // Stop the previous preview only when it is really ringing: asking to stop a service that is not
        // up leaves a "stop" parked in ForegroundGuard, which would cancel the next legitimate ring.
        if (ForegroundGuard.isUp(ReminderRingService::class.java)) ReminderRingService.stop(context)
        runCatching {
            g.db.tasks().allTasks().filter { it.owner == "user" && it.title == title }
                .forEach { g.db.tasks().deleteTask(it.id) }
        }
        val id = g.db.tasks().insertTask(previewRow(row, title, System.currentTimeMillis()))
        requestRing(context, id)
        syncAll(context)
        return id
    }

    private fun tookRingRequest(context: Context, id: Long): Boolean {
        val p = prefs(context)
        if (p.getLong(RING_KEY, -1L) != id) return false
        p.edit().remove(RING_KEY).commit()
        return true
    }

    /**
     * The same one-shot ring for settings with no task behind them (a routine being created): a throwaway task
     * carries the values, so the sound played is the one the saved reminder really makes.
     */
    suspend fun preview(context: Context, config: ReminderConfig): Long =
        preview(context, TaskRow(title = "", reminder = config.reminder, reminderSound = config.reminderSound,
            reminderMaxTries = config.reminderMaxTries, reminderRepeatMin = config.reminderRepeatMin,
            reminderRingMs = config.reminderRingMs, urgent = config.urgent))

    fun ruleOf(task: TaskRow): ReminderEscalation.Rule =
        ReminderEscalation.rule(task.reminder, task.reminderSound, task.reminderRepeatMin, task.reminderMaxTries, task.urgent, task.reminderRingMs)

    fun ruleOf(routine: TriggerRow): ReminderEscalation.Rule =
        ReminderEscalation.rule(routine.reminder, routine.reminderSound, routine.reminderRepeatMin, routine.reminderMaxTries, routine.urgent, routine.reminderRingMs)

    /**
     * A routine ran and its result is [body]: the notification it would post is its reminder, so it takes the same
     * escalation a task does. The first attempt is armed for just after this, which also lets quiet hours defer it.
     */
    suspend fun alertRoutine(context: Context, triggerId: Long, body: String) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        val t = g.db.triggers().get(triggerId) ?: return@withLock
        if (t.reminder == ReminderEscalation.OFF) return@withLock
        val now = System.currentTimeMillis()
        val id = routineKey(triggerId)
        val at = now + 2_000
        g.db.reminders().put(ReminderStateRow(taskId = id, dueAt = now, nextAt = at, body = body.take(500), updatedAt = now))
        val armed = armed(context); armed[id] = at
        ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, at, clock = true)
        save(context, armed, said(context))
    }

    private fun zone(): ZoneId = ZoneId.systemDefault()

    private fun dndLiftEnabled(context: Context): Boolean =
        App.graph(context)?.settings?.extra(ReminderDnd.LIFT_KEY) != "off"

    /**
     * If a ring was killed before it could restore the interruption filter, the next sync puts it
     * back. The user's own later change wins, so only a filter still at PRIORITY is restored.
     */
    fun reconcileDnd(context: Context) {
        val p = prefs(context)
        val prev = p.getInt(ReminderDnd.PREV_FILTER, -1)
        if (prev == -1) return
        if (ForegroundGuard.isUp(ReminderRingService::class.java)) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) nm.setInterruptionFilter(prev) }
        p.edit().remove(ReminderDnd.PREV_FILTER).commit()
    }

    /**
     * If a ring was killed before it could put the alarm volume back, the next sync restores it. Only
     * a stream still at the maximum the ring raised is restored: any other value is the user's own
     * change, and their choice wins.
     */
    fun reconcileVolume(context: Context) {
        val p = prefs(context)
        val saved = p.getInt(ReminderDnd.VOLUME_KEY, -1)
        if (saved == -1) return
        if (ForegroundGuard.isUp(ReminderRingService::class.java)) return
        val am = context.getSystemService(AudioManager::class.java)
        if (am != null) {
            val current = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            runCatching { if (current == max && saved < current) am.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0) }
        }
        p.edit().remove(ReminderDnd.VOLUME_KEY).commit()
    }

    /**
     * What the platform actually granted for the insistent DND channel: `null` when no such channel
     * exists yet, otherwise the read-back flag AND the policy access the flag depends on.
     */
    fun bypassReport(context: Context): Boolean? {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return null
        val id = ReminderEscalation.channelId(ReminderEscalation.INSISTENT, ReminderEscalation.SOUND_DEFAULT, dnd = true)
        val ch = nm.getNotificationChannel(id) ?: return null
        return ch.canBypassDnd() && nm.isNotificationPolicyAccessGranted
    }

    suspend fun syncAll(context: Context, force: Boolean = false) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        reconcileDnd(context)
        reconcileVolume(context)
        val now = System.currentTimeMillis()
        val nowZ = Instant.ofEpochMilli(now).atZone(zone())
        val quietState = Wakes.state(context)
        val all = g.db.tasks().allTasks().associateBy { it.id }
        val guardianEntries = com.past9.phoneaos.guardian.LocalGuardian(g.settings).list()
        val openTasks = g.db.tasks().openTasks()
            .filter { it.owner == "user" && it.dueAt != null && it.reminder != ReminderEscalation.OFF }
        val open = openTasks.map { ReminderPlan.Due(it.id, it.title, it.dueAt!!) }
        val armed = armed(context)
        val said = said(context)
        val handled = mutableSetOf<Long>()
        val live = mutableListOf<ReminderStateRow>()
        val dao = g.db.reminders()

        for (row in dao.all()) {
            if (row.taskId >= GUARDIAN_KEY_BASE) {
                val entry = guardianEntryOf(guardianEntries, row.taskId)
                val due = entry?.let { com.past9.phoneaos.guardian.LocalGuardian.parseDueAt(it.dueAt, zone()) }
                val stillOpen = entry != null && entry.kind == "obligation" &&
                    (entry.state == "open" || entry.state == "snoozed") && due != null && due == row.dueAt
                if (!stillOpen) {
                    dao.delete(row.taskId)
                    NotificationManagerCompat.from(context).cancel(notificationId(row.taskId))
                    endReminderCard(context, row.taskId, com.past9.phoneaos.R.string.notification_state_ended)
                    ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, row.taskId)
                    armed.remove(row.taskId)
                } else if (ReminderEscalation.active(row) && row.nextAt != null) {
                    live += row
                }
                handled += row.taskId
                continue
            }
            val routineId = routineIdOf(row.taskId)
            if (routineId != null) {
                // A routine's escalation is armed by its run, not by a deadline in the tasks table. It only needs
                // keeping while that routine is still there, still alerting, and still waiting for an answer.
                val trig = g.db.triggers().get(routineId)
                if (trig == null || trig.reminder == ReminderEscalation.OFF ||
                    !ReminderEscalation.active(row) || row.nextAt == null
                ) {
                    dao.delete(row.taskId)
                    NotificationManagerCompat.from(context).cancel(notificationId(row.taskId))
                    endReminderCard(context, row.taskId, com.past9.phoneaos.R.string.notification_state_ended)
                    prefs(context).edit().remove("cardkey_${row.taskId}").apply()
                    armed.remove(row.taskId)
                } else {
                    live += row
                }
                handled += row.taskId
                continue
            }
            val t = all[row.taskId]
            // The task is gone, completed, silenced, or its deadline moved: this occurrence is over.
            if (t == null || t.status == "done" || t.owner != "user" || t.reminder == ReminderEscalation.OFF || t.dueAt != row.dueAt) {
                dao.delete(row.taskId)
                NotificationManagerCompat.from(context).cancel(notificationId(row.taskId))
                endReminderCard(context, row.taskId, com.past9.phoneaos.R.string.notification_state_ended)
                prefs(context).edit().remove("cardkey_${row.taskId}").apply()
                armed.remove(row.taskId)
                continue
            }
            if (!ReminderEscalation.active(row)) {
                handled += row.taskId
                continue
            }
            if (row.nextAt == null) {
                // A pending row with nothing armed is stale; never resurrect it, and end any visible card discreetly.
                dao.put(ReminderEscalation.expire(row, now))
                NotificationManagerCompat.from(context).cancel(notificationId(row.taskId))
                endReminderCard(context, row.taskId, com.past9.phoneaos.R.string.notification_state_ended)
                handled += row.taskId
                continue
            }
            if (row.nextAt < now - ReminderPlan.MISSED_WINDOW) {
                dao.put(ReminderEscalation.expire(row, now))
                endReminderCard(context, row.taskId, com.past9.phoneaos.R.string.notification_state_ended)
                handled += row.taskId
                continue
            }
            handled += row.taskId
            live += row
        }

        val p = ReminderPlan.plan(open, armed, said, now, force, handled)
        p.cancel.forEach { ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, it); armed.remove(it) }
        p.arm.forEach { (id, at) -> ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, at, clock = true); armed[id] = at }
        p.missed.forEach {
            // B4: a missed window never starts a new card or push; an existing card is marked ended discreetly.
            endReminderCard(context, it.id, com.past9.phoneaos.R.string.notification_state_ended)
            said += ReminderPlan.key(it.id, it.dueAt)
        }

        // Local guardian obligations due in the future get one reminder entry keyed above routines; due or snoozed
        // dates re-arm the same entry. Acknowledged entries are cleaned by the loop above on the next sync.
        val liveIds = live.map { it.taskId }.toSet()
        for (entry in guardianEntries) {
            if (entry.kind != "obligation" || (entry.state != "open" && entry.state != "snoozed")) continue
            val due = com.past9.phoneaos.guardian.LocalGuardian.parseDueAt(entry.dueAt, zone()) ?: continue
            val key = guardianKey(entry.id)
            if (key in liveIds) continue
            val existing = dao.state(key)
            if (existing != null && existing.dueAt == due) continue
            if (existing == null && due < now - ReminderPlan.MISSED_WINDOW) continue
            if (existing != null && due < now - ReminderPlan.MISSED_WINDOW) {
                dao.delete(key); ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, key); armed.remove(key); continue
            }
            val at = maxOf(due, now + 2_000)
            dao.put(ReminderStateRow(taskId = key, dueAt = due, nextAt = at, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, key, at, clock = true)
            armed[key] = at
        }

        // One pending attempt per live escalation, even after a reboot lost the arming.
        live.forEach { row ->
            val at = maxOf(row.nextAt!!, now + 2_000)
            if (at != row.nextAt) dao.put(row.copy(nextAt = at, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, row.taskId, at, clock = true)
            armed[row.taskId] = at
        }

        dao.prune(now - 30L * 24 * 60 * 60 * 1_000)
        // Chat retention is a delete, not a reminder concern: run it after the lock is released so syncing stays quick.
        App.graph(context).scope.launch { runCatching { com.past9.phoneaos.data.ChatRetention.pruneIfDue(context, App.graph(context).settings, App.graph(context).db) } }
        val openIds = openTasks.map { it.id.toString() }.toSet()
        save(context, armed, said.filter { it.substringBefore('@') in openIds }.toSet())
    }

    /** The alarm for task [id] went off at [at]. */
    suspend fun fire(context: Context, id: Long, at: Long) = lock.withLock {
        if (id >= GUARDIAN_KEY_BASE) {
            fireGuardian(context, id, at)
            return@withLock
        }
        routineIdOf(id)?.let { triggerId ->
            fireRoutine(context, triggerId, id, at)
            return@withLock
        }
        val g = App.graph(context) ?: return@withLock
        val dao = g.db.tasks()
        val rows = g.db.reminders()
        val t = dao.task(id)
        val now = System.currentTimeMillis()
        val armed = armed(context)
        val said = said(context)

        if (t == null || t.status == "done" || t.reminder == ReminderEscalation.OFF) {
            rows.delete(id)
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
            ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
            armed.remove(id)
            save(context, armed, said)
            return@withLock
        }

        if (t.dueAt == null) return@withLock

        var row = rows.state(id)
        if (row == null) {
            if (t.dueAt != at || ReminderPlan.key(id, at) in said) return@withLock
            row = ReminderStateRow(taskId = id, dueAt = t.dueAt, phase = ReminderEscalation.PHASE_ESCALATION, nextAt = at, updatedAt = now)
            prefs(context).edit().remove("cardkey_$id").apply()
        }
        // A moved deadline is a new occurrence; the row is dropped and the new time gets its own budget.
        if (row.dueAt != t.dueAt) {
            rows.delete(id)
            armed.remove(id)
            save(context, armed, said)
            return@withLock
        }
        if (row.nextAt != at) return@withLock // a newer attempt is already armed
        if (!ReminderEscalation.active(row)) {
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            armed.remove(id)
            save(context, armed, said)
            return@withLock
        }

        val rule = ruleOf(t)
        val checkin = row.phase == ReminderEscalation.PHASE_CHECKIN
        val nowZ = Instant.ofEpochMilli(now).atZone(zone())
        val quietState = Wakes.state(context)

        // Quiet hours (B-G3): every scheduled reminder, check-ins included, waits for the window to end.
        if (quietState.hours.isQuiet(nowZ) && (checkin || !quietState.allows(rule.urgent, nowZ))) {
            val next = quietState.hours.nextLoud(nowZ).toInstant().toEpochMilli()
            rows.put(row.copy(nextAt = next, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next, clock = true)
            armed[id] = next
            save(context, armed, said)
            return@withLock
        }

        // The check-in is one gentle attempt whatever the task's own intensity is.
        val shown = if (checkin) rule.copy(
            intensity = ReminderEscalation.GENTLE,
            sound = ReminderEscalation.SOUND_SOFT,
            repeatMin = 0,
            maxTries = 1,
        ) else rule

        armed.remove(id)
        val tries = row.tries + 1
        val fired = row.copy(tries = tries, lastFiredAt = now, nextAt = null, updatedAt = now)
        // The ring is the only sound an insistent reminder makes, so the notification is posted silent
        // and with its Stop action on the first line of the shade. An app already on screen is the user
        // seeing the reminder: it is posted, counted and armed, but it does not ring — except the one
        // ring the in-app test button asked for.
        val asked = tookRingRequest(context, id)
        val onScreen = ChatOnScreen.resumed && !asked
        val ring = !checkin && !onScreen && ReminderDnd.shouldRing(shown) &&
            ReminderRingService.ring(context, id, tries, shown.maxTries, t.title, body(context, t), shown.sound, shown.urgent, at, shown.ringMs)
        show(context, id, t.title, body(context, t), shown, tries, shown.maxTries, ringing = ring)
        said += ReminderPlan.key(id, t.dueAt)

        val next = if (checkin) null else ReminderEscalation.afterFire(rule, fired, now, quietState, zone())
        if (next == null) {
            rows.put(ReminderEscalation.expire(fired, now))
            if (!checkin) endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
        } else {
            rows.put(fired.copy(nextAt = next, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next, clock = true)
            armed[id] = next
        }
        save(context, armed, said)
    }

    /**
     * One attempt of a routine's alert. Same rule, channels, quiet hours, ring and budget as a task reminder; the
     * difference is where the title and the text come from (the routine and the run it just finished) and that its
     * notification offers only the answer that ends the escalation.
     */
    private suspend fun fireRoutine(context: Context, triggerId: Long, id: Long, at: Long) {
        val g = App.graph(context) ?: return
        val now = System.currentTimeMillis()
        val rows = g.db.reminders()
        val armed = armed(context)
        val said = said(context)
        val t = g.db.triggers().get(triggerId)
        if (t == null || t.reminder == ReminderEscalation.OFF) {
            rows.delete(id)
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
            ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
            armed.remove(id)
            save(context, armed, said)
            return
        }
        val row = rows.state(id) ?: return
        if (row.nextAt != at) return // a newer attempt is already armed
        if (!ReminderEscalation.active(row)) {
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            armed.remove(id)
            save(context, armed, said)
            return
        }
        val rule = ruleOf(t)
        val nowZ = Instant.ofEpochMilli(now).atZone(zone())
        val quietState = Wakes.state(context)
        // Quiet hours: the user never saw this attempt, so it must not spend a try.
        if (quietState.hours.isQuiet(nowZ) && !quietState.allows(rule.urgent, nowZ)) {
            val next = quietState.hours.nextLoud(nowZ).toInstant().toEpochMilli()
            rows.put(row.copy(nextAt = next, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next, clock = true)
            armed[id] = next
            save(context, armed, said)
            return
        }
        armed.remove(id)
        val tries = row.tries + 1
        val fired = row.copy(tries = tries, lastFiredAt = now, nextAt = null, updatedAt = now)
        val body = row.body.ifBlank { t.lastResult.take(500) }.ifBlank { com.past9.phoneaos.notify.CardText.template(context, "routine", "routine", t.name) }
        val asked = tookRingRequest(context, id)
        val onScreen = ChatOnScreen.resumed && !asked
        val ring = !onScreen && ReminderDnd.shouldRing(rule) &&
            ReminderRingService.ring(context, id, tries, rule.maxTries, t.name, body, rule.sound, rule.urgent, row.dueAt, rule.ringMs)
        show(context, id, t.name, body, rule, tries, rule.maxTries, ringing = ring)
        said += ReminderPlan.key(id, row.dueAt)
        val next = ReminderEscalation.afterFire(rule, fired, now, quietState, zone())
        if (next == null) {
            rows.put(ReminderEscalation.expire(fired, now))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
        } else {
            rows.put(fired.copy(nextAt = next, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next, clock = true)
            armed[id] = next
        }
        save(context, armed, said)
    }

    /**
     * One attempt for a local guardian obligation due reminder. It posts a normal-intensity notification with the
     * obligation's name/amount and does not change the entry; acknowledging/snoozing stays in Guardian, and the next
     * sync drops the reminder row when the entry is closed.
     */
    private suspend fun fireGuardian(context: Context, id: Long, at: Long) {
        val g = App.graph(context) ?: return
        val entries = com.past9.phoneaos.guardian.LocalGuardian(g.settings).list()
        val entry = guardianEntryOf(entries, id)
        val rows = g.db.reminders()
        val armed = armed(context)
        val said = said(context)
        if (entry == null || entry.kind != "obligation" || (entry.state != "open" && entry.state != "snoozed")) {
            rows.delete(id)
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
            ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
            armed.remove(id)
            save(context, armed, said)
            return
        }
        val row = rows.state(id) ?: return
        if (row.nextAt != at) return
        if (!ReminderEscalation.active(row)) {
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            armed.remove(id)
            save(context, armed, said)
            return
        }
        val now = System.currentTimeMillis()
        val rule = ReminderEscalation.Rule()
        val quietState = Wakes.state(context)
        val nowZ = Instant.ofEpochMilli(now).atZone(zone())
        if (quietState.hours.isQuiet(nowZ) && !quietState.allows(rule.urgent, nowZ)) {
            val next = quietState.hours.nextLoud(nowZ).toInstant().toEpochMilli()
            rows.put(row.copy(nextAt = next, updatedAt = now))
            ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next, clock = true)
            armed[id] = next
            save(context, armed, said)
            return
        }
        val body = buildString {
            entry.amountCents?.let { append("%.2f %s".format(it / 100.0, entry.currency)) }
            if (entry.note.isNotBlank()) { if (isNotEmpty()) append(" · "); append(entry.note) }
            if (isEmpty()) append(entry.dueAt.orEmpty())
        }
        armed.remove(id)
        val fired = row.copy(tries = row.tries + 1, lastFiredAt = now, nextAt = null, updatedAt = now)
        show(context, id, entry.name, body, rule, 1, 1, ringing = false)
        rows.put(ReminderEscalation.expire(fired, now))
        save(context, armed, said)
    }

    /** Saw it: the escalation stops; the task keeps whatever status it had. */
    suspend fun ack(context: Context, id: Long) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        if (routineIdOf(id) != null) {
            val rows = g.db.reminders()
            val row = rows.state(id) ?: return@withLock
            val now = System.currentTimeMillis()
            rows.put(ReminderEscalation.acknowledge(row, now))
            val armed = armed(context); armed.remove(id)
            ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_seen)
            save(context, armed, said(context))
            return@withLock
        }
        val rows = g.db.reminders()
        val row = rows.state(id) ?: return@withLock
        val now = System.currentTimeMillis()
        rows.put(ReminderEscalation.acknowledge(row, now))
        val armed = armed(context); armed.remove(id)
        ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
        NotificationManagerCompat.from(context).cancel(notificationId(id))
        endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_seen)
        save(context, armed, said(context))
    }

    /** Doing it now: `doing` plus exactly one check-in later. Never a completion. */
    suspend fun start(context: Context, id: Long) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        val dao = g.db.tasks()
        val t = dao.task(id) ?: return@withLock
        val due = t.dueAt ?: return@withLock
        val rows = g.db.reminders()
        val now = System.currentTimeMillis()
        val row = rows.state(id) ?: ReminderStateRow(taskId = id, dueAt = due, nextAt = now, updatedAt = now)
        val next = ReminderEscalation.start(row, now)
        rows.put(next)
        dao.updateTask(t.copy(status = "doing", updatedAt = now))
        NotificationManagerCompat.from(context).cancel(notificationId(id))
        ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, next.nextAt!!, clock = true)
        val armed = armed(context); armed[id] = next.nextAt!!
        save(context, armed, said(context))
    }

    /** Schedule a gentle check-in for a task already marked doing; repeats with the same card slot. */
    suspend fun scheduleCheckIn(context: Context, id: Long, at: Long) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        val rows = g.db.reminders()
        val now = System.currentTimeMillis()
        val taskDue = g.db.tasks().task(id)?.dueAt ?: at
        val row = rows.state(id) ?: ReminderStateRow(taskId = id, dueAt = taskDue, nextAt = at, updatedAt = now)
        rows.put(row.copy(phase = ReminderEscalation.PHASE_CHECKIN, nextAt = at, ack = "started", updatedAt = now))
        ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, at, clock = true)
        val armed = armed(context); armed[id] = at
        save(context, armed, said(context))
    }

    /** Done: completes the task and clears the whole reminder. Idempotent. */
    suspend fun finish(context: Context, id: Long) {
        val inserted = lock.withLock {
            val g = App.graph(context) ?: return
            val now = System.currentTimeMillis()
            g.db.reminders().delete(id)
            val t = g.db.tasks().task(id)
            // A repeating task advances the series here too: completing from a notification must not be the one path
            // that forgets to arm the next occurrence.
            val plan = if (t != null && t.status != "done") planCompletion(t, now, java.time.ZoneId.systemDefault()) else null
            if (plan != null) g.db.tasks().applyCompletion(plan.done, plan.next)
            val armed = armed(context); armed.remove(id)
            ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_done_at)
            save(context, armed, said(context))
            plan?.next != null
        }
        // Outside the lock: syncAll takes it too, and a background process may have no collector on the tasks flow.
        if (inserted) syncAll(context)
    }

    /** Snooze 1 h: moves the deadline and gives the new occurrence a fresh budget. */
    suspend fun later(context: Context, id: Long) {
        lock.withLock {
            val g = App.graph(context) ?: return
            val dao = g.db.tasks()
            val t = dao.task(id) ?: return
            val now = System.currentTimeMillis()
            g.db.reminders().delete(id)
            val armed = armed(context); armed.remove(id)
            dao.updateTask(t.copy(dueAt = now + ReminderEscalation.SNOOZE_MIN * ReminderEscalation.MIN, updatedAt = now))
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
            save(context, armed, said(context))
        }
        // Outside the lock: syncAll takes it too, and a Mutex is not reentrant.
        syncAll(context)
    }

    /** The agent's "stop reminding": ends the escalation and leaves the task exactly as it is. */
    suspend fun stop(context: Context, id: Long) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        val t = g.db.tasks().task(id) ?: return@withLock
        val now = System.currentTimeMillis()
        val rows = g.db.reminders()
        val row = rows.state(id) ?: ReminderStateRow(taskId = id, dueAt = t.dueAt ?: now, updatedAt = now)
        rows.put(ReminderEscalation.expire(row, now))
        val armed = armed(context); armed.remove(id)
        ExactAlarms.cancel(context, ExactAlarms.ACTION_REMINDER, id)
        NotificationManagerCompat.from(context).cancel(notificationId(id))
        endReminderCard(context, id, com.past9.phoneaos.R.string.notification_state_ended)
        save(context, armed, said(context))
    }

    /**
     * The ring stopped (its length ended, the user tapped Stop, or the notification was dismissed):
     * put the reminder back to its plain, non-ringing shape so the attempt stays visible and the
     * notification can be swiped away. The task and its attempt count are untouched.
     */
    suspend fun ringStopped(context: Context, id: Long) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        routineIdOf(id)?.let { triggerId ->
            val t = g.db.triggers().get(triggerId)
            val row = g.db.reminders().state(id)
            val open = t != null && t.reminder != ReminderEscalation.OFF && row != null &&
                ReminderEscalation.active(row) && row.nextAt != null
            if (!open) {
                NotificationManagerCompat.from(context).cancel(notificationId(id))
                return@withLock
            }
            val body = row!!.body.ifBlank { t!!.lastResult.take(500) }.ifBlank { com.past9.phoneaos.notify.CardText.template(context, "routine", "routine", t!!.name) }
            show(context, id, t!!.name, body, ruleOf(t), row.tries.coerceAtLeast(1), ruleOf(t).maxTries, silent = true)
            return@withLock
        }
        val t = g.db.tasks().task(id)
        val row = g.db.reminders().state(id)
        val open = t != null && t.status != "done" &&
            t.reminder != ReminderEscalation.OFF && row != null &&
            ReminderEscalation.active(row) && row.nextAt != null
        if (!open) {
            NotificationManagerCompat.from(context).cancel(notificationId(id))
            return@withLock
        }
        // Silent on purpose: the ring already made the noise, and a plain update would buzz again.
        show(context, id, t!!.title, body(context, t), ruleOf(t), row!!.tries.coerceAtLeast(1), ruleOf(t).maxTries, silent = true)
    }

    /** Move only the next attempt, keeping the task and its deadline; used by reminder_set's snooze_min. */
    suspend fun snooze(context: Context, id: Long, minutes: Int) = lock.withLock {
        val g = App.graph(context) ?: return@withLock
        val t = g.db.tasks().task(id) ?: return@withLock
        val now = System.currentTimeMillis()
        val at = now + minutes.coerceIn(1, 1_440) * ReminderEscalation.MIN
        val rows = g.db.reminders()
        val current = rows.state(id)
        val moved = current == null || current.dueAt != t.dueAt
        val row = if (moved) ReminderStateRow(taskId = id, dueAt = t.dueAt ?: at, updatedAt = now) else current!!
        rows.put(row.copy(phase = ReminderEscalation.PHASE_ESCALATION, ack = ReminderEscalation.ACK_PENDING,
            tries = if (moved) 0 else row.tries, nextAt = at, updatedAt = now))
        val armed = armed(context); armed[id] = at
        ExactAlarms.set(context, ExactAlarms.ACTION_REMINDER, id, at, clock = true)
        NotificationManagerCompat.from(context).cancel(notificationId(id))
        save(context, armed, said(context))
    }

    private fun body(context: Context, task: TaskRow): String =
        task.notes.take(200).ifBlank { com.past9.phoneaos.notify.CardText.template(context, "task", "task", task.title) }

    private fun intensityLabel(context: Context, intensity: String): String = context.getString(
        when (intensity) {
            ReminderEscalation.GENTLE -> R.string.svc_reminder_intensity_gentle
            ReminderEscalation.INSISTENT -> R.string.svc_reminder_intensity_insistent
            else -> R.string.svc_reminder_intensity_normal
        }
    )

    private fun soundLabel(context: Context, sound: String): String = context.getString(
        when (sound) {
            ReminderEscalation.SOUND_SOFT -> R.string.svc_reminder_sound_soft
            ReminderEscalation.SOUND_ALARM -> R.string.svc_reminder_sound_alarm
            else -> R.string.svc_reminder_sound_default
        }
    )

    /**
     * The tone a sound profile plays: the phone's alarm tone for `alarm`, its notification tone
     * otherwise. Channels and [ReminderRingService] resolve the same chain, so a reminder sounds like
     * the phone's own alerts instead of carrying a second, bundled sound. The notification chain
     * falls back to the alarm one, because a ring with no tone at all would be silent.
     */
    internal fun soundUri(context: Context, sound: String): Uri? = runCatching {
        if (sound == ReminderEscalation.SOUND_ALARM) alarmUri(context) else notificationUri(context) ?: alarmUri(context)
    }.getOrNull()

    private fun alarmUri(context: Context): Uri? =
        RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

    private fun notificationUri(context: Context): Uri? =
        RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    private fun soundAttributes(sound: String) = AudioAttributes.Builder()
        .setUsage(if (sound == ReminderEscalation.SOUND_ALARM) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    /**
     * Channel importance, sound and vibration are fixed forever, so every (intensity, sound) pair
     * gets its own id, and an insistent reminder with policy access gets a `_dnd` twin.
     */
    fun channelId(context: Context, rule: ReminderEscalation.Rule): String {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return CHANNEL
        val dnd = rule.intensity == ReminderEscalation.INSISTENT && nm.isNotificationPolicyAccessGranted
        val id = ReminderEscalation.channelId(rule.intensity, rule.sound, dnd)
        val existing = nm.getNotificationChannel(id)
        if (existing != null && existing.lockscreenVisibility != Notification.VISIBILITY_PRIVATE) {
            existing.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            runCatching { nm.createNotificationChannel(existing) }
        }
        if (existing == null) {
            val name = context.getString(
                if (dnd) R.string.svc_reminder_channel_dnd else R.string.svc_reminder_channel_name,
                intensityLabel(context, rule.intensity),
                soundLabel(context, rule.sound),
            )
            val ch = NotificationChannel(
                id,
                name,
                if (rule.intensity == ReminderEscalation.GENTLE) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_HIGH,
            )
            // An insistent reminder is heard through ReminderRingService, never through the channel: two
            // sources of the same alarm sound overlapped, and a channel sound cannot be stopped.
            if (rule.intensity == ReminderEscalation.INSISTENT) ch.setSound(null, null)
            else ch.setSound(soundUri(context, rule.sound), soundAttributes(rule.sound))
            ch.enableVibration(rule.intensity != ReminderEscalation.GENTLE)
            ch.vibrationPattern = when (rule.intensity) {
                ReminderEscalation.INSISTENT -> longArrayOf(0, 700, 400, 700)
                ReminderEscalation.NORMAL -> longArrayOf(0, 200)
                else -> null
            }
            ch.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            ch.setBypassDnd(dnd)
            runCatching { nm.createNotificationChannel(ch) }
        }
        return id
    }

    fun buildNotification(
        context: Context,
        id: Long,
        title: String,
        body: String,
        rule: ReminderEscalation.Rule,
        attempt: Int,
        maxTries: Int,
        ringing: Boolean = false,
        silent: Boolean = false,
    ): Notification {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channel = channelId(context, rule)
        val st = App.graph(context)?.settings?.state?.value
        val nid = notificationId(id)
        fun action(what: String, code: Int) = PendingIntent.getBroadcast(
            context, nid * 4 + code,
            Intent(context, ReminderActionReceiver::class.java).setAction(what).putExtra("id", id).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java).putExtra("open", "tasks").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val delete = PendingIntent.getBroadcast(
            context, 900_000 + id.toInt(),
            Intent(context, ReminderActionReceiver::class.java).setAction(ReminderActionReceiver.STOP).putExtra("id", id).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Its own request-code space, clear of the delete intent's 900_000 + id and of the
        // `nid * 4 + code` stride the four answers use.
        val stopRing = PendingIntent.getBroadcast(
            context, 950_000 + id.toInt(),
            Intent(context, ReminderActionReceiver::class.java).setAction(ReminderActionReceiver.STOP_RING).putExtra("id", id).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // The full-screen launch is marked as such: it opens the app on its own (a locked phone waking
        // up is not the user answering), so opening this way must not silence the ring.
        val fsi = PendingIntent.getActivity(
            context, 1_100_000 + id.toInt(),
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_FSI, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val insistent = rule.intensity == ReminderEscalation.INSISTENT
        val fullAllowed = Build.VERSION.SDK_INT < 34 || nm?.canUseFullScreenIntent() == true
        val b = NotificationCompat.Builder(context, channel)
            .setSmallIcon(Identity.statIcon(context, st?.mascot ?: "agent"))
            .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(if (insistent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setPriority(if (rule.intensity == ReminderEscalation.GENTLE) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(com.past9.phoneaos.notify.CardText.publicNotification(context, channel))
            // A ringing insistent reminder is already making the sound the service plays; reposting it
            // must not alert a second time.
            .setOnlyAlertOnce(ringing)
            // While it rings the notification is the service's own: tapping the body must not take the
            // only Stop away, and the post after the ring must be clearable as usual.
            .setAutoCancel(!ringing)
            .setOngoing(ringing)
            .setContentIntent(open)
            .setDeleteIntent(delete)
        // The shape is restored after the ring ends; that repost must not be a second alarm.
        if (silent) b.setSilent(true)
        val routineLike = routineIdOf(id) != null || id >= GUARDIAN_KEY_BASE
        // At most three non-secondary actions, unified labels; while ringing Stop is first.
        if (ringing) b.addAction(0, context.getString(R.string.action_stop), stopRing)
        if (routineLike) {
            b.addAction(0, context.getString(R.string.action_seen), action(ReminderActionReceiver.ACK, 2))
        } else {
            if (!ringing) b.addAction(0, context.getString(R.string.action_start), action(ReminderActionReceiver.START, 3))
            b.addAction(0, context.getString(R.string.action_done), action(ReminderActionReceiver.DONE, 0))
            b.addAction(0, context.getString(R.string.action_later), action(ReminderActionReceiver.LATER, 1))
        }
        if (insistent && fullAllowed) b.setFullScreenIntent(fsi, true)
        return b.build()
    }

    fun show(
        context: Context,
        id: Long,
        title: String,
        body: String,
        rule: ReminderEscalation.Rule = ReminderEscalation.Rule(),
        attempt: Int = 1,
        maxTries: Int = rule.maxTries,
        ringing: Boolean = false,
        silent: Boolean = false,
    ) {
        val g = App.graph(context) ?: return
        runBlocking {
            val prefs = prefs(context)
            val routineId = routineIdOf(id)
            val guardian = id >= GUARDIAN_KEY_BASE && routineId == null
            val stored = prefs.getString("cardkey_$id", null)
            val row = g.db.reminders().state(id)
            val occurrenceStart = row?.dueAt ?: g.db.tasks().task(id)?.dueAt ?: System.currentTimeMillis()
            val key = stored ?: if (guardian) {
                val entryId = guardianEntryOf(com.past9.phoneaos.guardian.LocalGuardian(g.settings).list(), id)?.id
                "guardian:${entryId ?: id}"
            } else "reminder:$id:$occurrenceStart"
            if (stored == null) prefs.edit().putString("cardkey_$id", key).apply()
            val checkin = row?.phase == ReminderEscalation.PHASE_CHECKIN && routineId == null && !guardian
            val type = when { guardian -> "guardian"; routineId != null -> "routine"; else -> "task" }
            val acts = when {
                checkin -> listOf(
                    com.past9.phoneaos.notify.CardAction("done", context.getString(R.string.action_checkin_done), "checkin_done", primary = true),
                    com.past9.phoneaos.notify.CardAction("stay", context.getString(R.string.action_stay), "stay"),
                    com.past9.phoneaos.notify.CardAction("later", context.getString(R.string.action_later), "later"),
                )
                guardian || routineId != null -> listOf(
                    com.past9.phoneaos.notify.CardAction("seen", context.getString(R.string.action_seen), "seen", primary = true),
                )
                ringing -> listOf(
                    com.past9.phoneaos.notify.CardAction("stop", context.getString(R.string.action_stop), "stop", primary = true),
                    com.past9.phoneaos.notify.CardAction("done", context.getString(R.string.action_done), "done"),
                    com.past9.phoneaos.notify.CardAction("later", context.getString(R.string.action_later), "later"),
                )
                else -> listOf(
                    com.past9.phoneaos.notify.CardAction("start", context.getString(R.string.action_start), "start", primary = true),
                    com.past9.phoneaos.notify.CardAction("done", context.getString(R.string.action_done), "done"),
                    com.past9.phoneaos.notify.CardAction("later", context.getString(R.string.action_later), "later"),
                )
            }
            val text = if (checkin) com.past9.phoneaos.notify.CardText.template(context, "checkin", key, title) else body
            val chId = channelId(context, rule)
            val spec = com.past9.phoneaos.notify.CardSpec(
                key = key, type = type, title = title, text = text,
                category = com.past9.phoneaos.notify.CardCategory.REMINDERS,
                channelId = chId,
                urgency = if (!checkin && rule.urgent) com.past9.phoneaos.notify.Urgency.URGENT_RING else com.past9.phoneaos.notify.Urgency.NORMAL,
                actions = acts,
                ref = org.json.JSONObject().put("taskId", id).put("reminderId", id).put("checkin", checkin)
                    .put("triggerId", routineId ?: -1L).put("guardian", guardian).put("adHoc", row == null),
                route = if (type == "task") com.past9.phoneaos.ui.Routes.Tasks else null,
                inPlace = silent,
            )
            com.past9.phoneaos.notify.NotificationGate.publish(context, spec)
        }
    }

    /** Marks the existing card for reminder [id] ended/closed and cancels its tray notification; does nothing if none exists. */
    fun endReminderCard(context: Context, id: Long, labelRes: Int = com.past9.phoneaos.R.string.notification_state_ended) {
        val p = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        val key = p.getString("cardkey_$id", null) ?: return
        runBlocking {
            runCatching {
                val card = com.past9.phoneaos.notify.CardStore.findByKey(context, key) ?: return@runBlocking
                val label = if (labelRes == com.past9.phoneaos.R.string.notification_state_done_at)
                    context.getString(labelRes, java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.LocalTime.now()))
                else context.getString(labelRes)
                var category = "reminders"
                com.past9.phoneaos.notify.CardStore.updateMeta(context, card.id) { m ->
                    category = m.optString("category", "reminders")
                    m.put("state", "ended").put("stateLabel", label)
                }
                com.past9.phoneaos.notify.NotificationGate.cancelNotification(context, key)
                com.past9.phoneaos.notify.CardStore.cancelNotification(context, card.id, key)
                com.past9.phoneaos.notify.NotificationGate.syncGroup(context, com.past9.phoneaos.notify.CardMeta.categoryOf(category))
            }
        }
        // Keep cardkey_<id>: a guardian obligation can close later and must still end the same card; a new
        // occurrence resets it when it fires.
    }
}

object WakeClock {
    /** @param context when given, the label is in the app's language (English without it). */
    fun label(ms: Long, context: Context? = null): String {
        val z = java.time.ZoneId.systemDefault(); val t = java.time.Instant.ofEpochMilli(ms).atZone(z); val today = java.time.LocalDate.now(z)
        val hm = TimeText.clock(t.hour, t.minute)
        if (context != null) return when (t.toLocalDate()) {
            today -> context.getString(com.past9.phoneaos.R.string.svc_clock_at, hm)
            today.minusDays(1) -> context.getString(com.past9.phoneaos.R.string.svc_clock_yesterday, hm)
            else -> context.getString(com.past9.phoneaos.R.string.svc_clock_date, t.toLocalDate().toString(), hm)
        }
        return when (t.toLocalDate()) { today -> "at $hm"; today.minusDays(1) -> "yesterday at $hm"; else -> "${t.toLocalDate()} at $hm" }
    }
}

/** The four answers plus dismissal, straight from the reminder. Every body is idempotent. */
class ReminderActionReceiver : BroadcastReceiver() {
    companion object {
        const val DONE = "com.past9.phoneaos.reminder.DONE"
        const val LATER = "com.past9.phoneaos.reminder.LATER"
        const val ACK = "com.past9.phoneaos.reminder.ACK"
        const val START = "com.past9.phoneaos.reminder.START"
        const val STOP = "com.past9.phoneaos.reminder.STOP"
        const val STOP_RING = "com.past9.phoneaos.reminder.STOP_RING"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra("id", -1)
        // Stop ends the ring alone: the reminder returns to its plain shape, the task is untouched.
        if (action == STOP_RING) {
            ReminderRingService.stop(context)
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    Reminders.ringStopped(context, id)
                } catch (t: Throwable) {
                    com.past9.phoneaos.agent.Crashes.record(context, "reminder ring stop: ${t::class.java.simpleName} ${t.message}", t)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        NotificationManagerCompat.from(context).cancel(intent.getIntExtra("nid", 0))
        // Any answer is also the moment the ring has to end and hand the phone back.
        ReminderRingService.stop(context)
        if (action == STOP) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    DONE -> Reminders.finish(context, id)
                    ACK -> Reminders.ack(context, id)
                    START -> Reminders.start(context, id)
                    LATER -> Reminders.later(context, id)
                }
            } catch (t: Throwable) {
                com.past9.phoneaos.agent.Crashes.record(context, "reminder action $action: ${t::class.java.simpleName} ${t.message}", t)
            } finally {
                pending.finish()
            }
        }
    }
}
