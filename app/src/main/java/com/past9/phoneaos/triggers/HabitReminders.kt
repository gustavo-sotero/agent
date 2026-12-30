package com.past9.phoneaos.triggers

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One exact alarm per habit, at the next slot the habit's own window defines. A moment already past never rings
 * immediately: the next slot, or the next applicable day, is armed instead, and every answer re-arms the same way.
 */
object HabitReminders {
    private const val BASE_ID = 350_000
    private const val TAG = "HabitReminders"
    private val STATES = setOf("done", "partial", "paused", "not_applicable")

    /** Debug-only tracing: ids and instants, never a habit title. */
    private fun debug(line: String) {
        if (com.past9.phoneaos.BuildConfig.DEBUG) Log.d(TAG, line)
    }

    fun notificationId(habitId: Long): Int = BASE_ID + habitId.toInt()

    suspend fun syncAll(context: Context, force: Boolean = false) {
        val db = App.graph(context).db
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
        val weekStart = App.graph(context).settings.habitWeekStart()
        val quietState = Wakes.state(context)
        db.habits().all().forEach { habit ->
            ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habit.id)
            clearOtherDays(prefs, habit.id, today)
            // Decision 6: an off habit never reaches the escalation rule.
            if (!habit.active || habit.reminderIntensity == "none") {
                debug("skip ${habit.id}: inactive or off")
                return@forEach
            }
            val silenced = prefs.getString("silenced_date_${habit.id}", null) == today.toString()
            val next = nextSlotFor(context, habit, ZonedDateTime.now(zone), quietState)
            debug("arm ${habit.id} at $next${if (silenced) " (silenced today)" else ""}")
            arm(context, habit, next?.toInstant()?.toEpochMilli())
        }
    }

    /** The next audible slot for one habit under [state], using the same silenced day and quota rules as syncAll. */
    suspend fun nextSlotFor(context: Context, habit: HabitRow, now: ZonedDateTime, state: QuietState = Wakes.state(context)): ZonedDateTime? {
        val db = App.graph(context).db
        val today = now.toLocalDate()
        val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
        val weekStart = App.graph(context).settings.habitWeekStart()
        val silenced = prefs.getString("silenced_date_${habit.id}", null) == today.toString()
        val date = if (silenced) today.plusDays(1) else today
        val mark = if (silenced) null else markFor(db, habit.id, today)
        val marks = weekMarks(db, habit.id, date, weekStart)
        val next = HabitSchedule.nextSlot(habit, now, date, mark, state, marks, weekStart)
        val lastFired = prefs.getLong("last_fired_${habit.id}", 0L)
        if (next != null && lastFired > 0L && next.toInstant().toEpochMilli() <= lastFired) {
            return HabitSchedule.nextSlot(habit, next, date, null, state, marks, weekStart)
        }
        return next
    }

    suspend fun fire(context: Context, habitId: Long, at: Long) {
        val graph = App.graph(context)
        val habit = graph.db.habits().habit(habitId) ?: return
        if (!habit.active || habit.reminderIntensity == "none") {
            // Archived or off while the alarm was pending: the fire clears it, so a dead habit never rings.
            ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habitId)
            return
        }
        val zone = ZoneId.systemDefault()
        val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
        val firedAt = Instant.ofEpochMilli(at).atZone(zone)
        // A snooze is one exact instant, consumed here; the reminder keeps the day it belongs to across midnight.
        val snoozeAt = prefs.getLong("snooze_at_$habitId", 0L)
        val consumedSnooze = snoozeAt > 0L && kotlin.math.abs(at - snoozeAt) < 5_000L
        val snoozedDay = prefs.getString("snooze_date_$habitId", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (consumedSnooze) {
            prefs.edit().remove("snooze_at_$habitId").remove("snooze_date_$habitId").apply()
        }
        val date = if (consumedSnooze) snoozedDay ?: firedAt.toLocalDate() else firedAt.toLocalDate()
        val weekStart = graph.settings.habitWeekStart()
        val quietState = Wakes.state(context)
        val marks = weekMarks(graph.db, habitId, date, weekStart)
        val silenced = prefs.getString("silenced_date_$habitId", null) == date.toString()
        val checkin = checkinFor(graph.db, habitId, date)
        val mark = checkin?.let { HabitMark(it.state, it.count) }
        val count = mark?.count?.coerceAtLeast(0) ?: 0
        // Two slots in a row without an answer stretch the gap: one extra slot, then three.
        val lastCount = prefs.getInt("last_count_$habitId", -1)
        val ignored = if (lastCount >= 0 && lastCount == count) prefs.getInt("ignored_$habitId", 0) + 1 else 0
        val factor = if (habit.everyMin > 0) (HabitSchedule.intervalFor(habit, ignored) / habit.everyMin).coerceAtLeast(1) else 1
        val next = if (!HabitPlan.applies(habit, date) || silenced || mark?.answered == true || HabitPlan.reached(habit, mark) || HabitPlan.quotaReached(habit, marks, date, weekStart)) {
            HabitSchedule.nextSlot(habit, firedAt, date.plusDays(1), null, quietState, marks, weekStart)
        } else {
            delayedSlot(context, habit, firedAt, date, mark, factor, quietState, marks, weekStart)
        }
        // Record and arm before posting: a concurrent syncAll must not re-arm the slot just fired, and a
        // notification nobody touches still rings at the next slot instead of ending the day.
        prefs.edit().putLong("last_fired_$habitId", at).apply()
        arm(context, habit, next?.toInstant()?.toEpochMilli())
        // The mode or window can change after this alarm was armed. Re-check at fire time so a slot that is
        // no longer heard never posts; the next armed slot already uses the current state.
        if (quietState.hours.isQuiet(firedAt.toLocalTime()) && !HabitSchedule.breaksThrough(habit, quietState.mode)) {
            debug("defer $habitId at $firedAt: quiet hours next=$next")
            return
        }
        prefs.edit().putInt("ignored_$habitId", ignored).apply()
        if (!HabitPlan.applies(habit, date) || silenced || mark?.answered == true || HabitPlan.reached(habit, mark) || HabitPlan.quotaReached(habit, marks, date, weekStart)) {
            val reason = when {
                !HabitPlan.applies(habit, date) -> "not applicable"
                silenced -> "silenced"
                mark?.answered == true -> "answered"
                HabitPlan.quotaReached(habit, marks, date, weekStart) -> "weekly quota reached"
                else -> "reached"
            }
            debug("skip $habitId on $date: $reason next=${next}")
            return
        }
        val slotCount = HabitSchedule.slots(habit, date, quietState).size
        debug("post $habitId on $date at $count/${habit.dailyTarget} slot=${firedAt} next=$next")
        post(context, habit, date, count, slotCount, at)
        // The count this alert went out with; unchanged at the next fire means the slot was ignored.
        prefs.edit().putInt("last_count_$habitId", count).putString("last_day_$habitId", date.toString()).apply()
    }

    suspend fun ack(context: Context, habitId: Long, state: String, date: String? = null, delta: Int = 0) {
        if (state !in STATES) return
        val graph = App.graph(context)
        val db = graph.db
        val habit = db.habits().habit(habitId) ?: return
        val zone = ZoneId.systemDefault()
        val day = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now(zone)
        val target = habit.dailyTarget.coerceIn(1, 99)
        val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
        prefs.edit().remove("snooze_at_$habitId").remove("snooze_date_$habitId")
            .remove("ignored_$habitId").remove("last_count_$habitId").apply()
        db.withTransaction {
            val prior = db.habits().checkins(habitId, day.toString()).firstOrNull { it.date == day.toString() }
            val old = prior?.count ?: 0
            val count = when (state) {
                HabitPlan.DONE -> target
                HabitPlan.PAUSED, HabitPlan.NOT_APPLICABLE -> old
                else -> (old + delta).coerceIn(0, target)
            }
            val derived = when {
                state == HabitPlan.PAUSED || state == HabitPlan.NOT_APPLICABLE -> state
                state == HabitPlan.DONE || count >= target -> HabitPlan.DONE
                // A minus at one takes the day's row away; there is nothing left to present as partial.
                count <= 0 && delta < 0 -> null
                else -> HabitPlan.PARTIAL
            }
            if (derived == null) db.habits().deleteCheckin(habitId, day.toString())
            else db.habits().upsertCheckin(HabitCheckinRow(habitId = habitId, date = day.toString(), state = derived, count = count, at = System.currentTimeMillis()))
        }
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habitId)
        if (habit.active && habit.reminderIntensity != "none") {
            val mark = markFor(db, habitId, day)
            val now = ZonedDateTime.now(zone)
            val weekStart = graph.settings.habitWeekStart()
            val quietState = Wakes.state(context)
            val marks = weekMarks(db, habitId, day, weekStart)
            val next = if (HabitPlan.reached(habit, mark) || mark?.answered == true) {
                HabitSchedule.nextSlot(habit, now, day.plusDays(1), null, quietState, marks, weekStart)
            } else HabitSchedule.nextSlot(habit, now, day, mark, quietState, marks, weekStart)
            arm(context, habit, next?.toInstant()?.toEpochMilli())
        }
    }

    /** The screen's and the notification's one counter move: +1, −1, or done with a delta of the target. */
    suspend fun record(context: Context, habit: HabitRow, date: LocalDate, delta: Int) {
        ack(context, habit.id, HabitPlan.PARTIAL, date.toString(), delta)
    }

    suspend fun silence(context: Context, habitId: Long, date: LocalDate = LocalDate.now()) {
        context.getSharedPreferences("habits", Context.MODE_PRIVATE).edit()
            .putString("silenced_date_$habitId", date.toString())
            .remove("snooze_at_$habitId").remove("snooze_date_$habitId")
            .remove("ignored_$habitId").remove("last_count_$habitId").apply()
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habitId)
    }

    suspend fun snooze(context: Context, habitId: Long, minutes: Int = 30, date: String? = null) {
        val habit = App.graph(context).db.habits().habit(habitId) ?: return
        if (!habit.active || habit.reminderIntensity == "none") return
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        val at = System.currentTimeMillis() + minutes.coerceIn(1, 720) * 60_000L
        context.getSharedPreferences("habits", Context.MODE_PRIVATE).edit()
            .putString("snooze_date_$habitId", date ?: LocalDate.now(ZoneId.systemDefault()).toString())
            .putLong("snooze_at_$habitId", at).apply()
        ExactAlarms.set(context, ExactAlarms.ACTION_HABIT, habitId, at)
    }

    private suspend fun markFor(db: com.past9.phoneaos.data.AppDb, habitId: Long, date: LocalDate): HabitMark? =
        checkinFor(db, habitId, date)?.let { HabitMark(it.state, it.count) }

    private suspend fun checkinFor(db: com.past9.phoneaos.data.AppDb, habitId: Long, date: LocalDate): HabitCheckinRow? =
        db.habits().checkins(habitId, date.toString()).firstOrNull { it.date == date.toString() }

    /** The base next slot, pushed forward by [factor] − 1 slots so two ignored alerts actually space out. */
    private fun delayedSlot(
        context: Context,
        habit: HabitRow,
        now: ZonedDateTime,
        date: LocalDate,
        mark: HabitMark?,
        factor: Int,
        quietState: QuietState,
        marks: Map<LocalDate, HabitMark>,
        weekStart: java.time.DayOfWeek,
    ): ZonedDateTime? {
        val base = HabitSchedule.nextSlot(habit, now, date, mark, quietState, marks, weekStart) ?: return null
        if (factor <= 1 || habit.everyMin <= 0) return base
        val slots = HabitSchedule.slots(habit, base.toLocalDate(), quietState)
        val index = slots.indexOfFirst { !it.atZone(base.zone).isBefore(base) }
        val wanted = if (index >= 0) index + factor - 1 else -1
        if (wanted in slots.indices) return slots[wanted].atZone(base.zone)
        return HabitSchedule.nextSlot(habit, base, base.toLocalDate().plusDays(1), null, quietState, marks, weekStart)
    }

    /** The marks of the week that contains [date], which the per-week quota needs to know. */
    private suspend fun weekMarks(
        db: com.past9.phoneaos.data.AppDb,
        habitId: Long,
        date: LocalDate,
        weekStart: java.time.DayOfWeek,
    ): Map<LocalDate, HabitMark> {
        val from = HabitPlan.weekStartDate(date, weekStart).toString()
        return db.habits().checkins(habitId, from)
            .mapNotNull { row -> runCatching { LocalDate.parse(row.date) }.getOrNull()?.let { it to HabitMark(row.state, row.count) } }
            .toMap()
    }

    private fun clearOtherDays(prefs: android.content.SharedPreferences, habitId: Long, today: LocalDate) {
        val silenced = prefs.getString("silenced_date_$habitId", null)
        if (silenced != null && silenced != today.toString()) prefs.edit().remove("silenced_date_$habitId").apply()
        val snoozed = prefs.getLong("snooze_at_$habitId", 0L)
        if (snoozed > 0L && Instant.ofEpochMilli(snoozed).atZone(ZoneId.systemDefault()).toLocalDate() != today) {
            prefs.edit().remove("snooze_at_$habitId").remove("snooze_date_$habitId").apply()
        }
        val lastCount = prefs.getInt("last_count_$habitId", -1)
        val lastDay = prefs.getString("last_day_$habitId", null)
        if (lastCount >= 0 && lastDay != today.toString()) {
            // A new day starts the doubling over.
            prefs.edit().remove("ignored_$habitId").remove("last_count_$habitId").remove("last_day_$habitId").apply()
        }
    }

    private fun arm(context: Context, habit: HabitRow, at: Long?) {
        if (at != null) ExactAlarms.set(context, ExactAlarms.ACTION_HABIT, habit.id, at)
    }

    private suspend fun post(context: Context, habit: HabitRow, date: LocalDate, count: Int, slotCount: Int, slotAt: Long) {
        // D3/B2: a single-slot habit alerts once a day; only the same day's later post stays quiet.
        val sameDay = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
            .getString("last_day_${habit.id}", null) == date.toString()
        val target = habit.dailyTarget.coerceIn(1, 99)
        val key = "habit:${habit.id}:$date:$slotAt"
        val channel = Channels.habit(context, habit.reminderIntensity, ReminderEscalation.SOUND_DEFAULT, habit.urgent)
        val due = target <= 1
        val templateType = if (due) "habit_due" else "habit_progress"
        val args: List<Any> = if (due) listOf(habit.title)
            else listOf(count, target, habit.unit.ifBlank { context.getString(R.string.lists_items_count, target).replace("$target ", "") }, habit.title)
        val text = com.past9.phoneaos.notify.CardText.template(context, templateType, key, *args.toTypedArray())
        val actions = if (target <= 1) listOf(
            com.past9.phoneaos.notify.CardAction("done", context.getString(R.string.action_done), "done", primary = true),
            com.past9.phoneaos.notify.CardAction("later", context.getString(R.string.action_later), "snooze", payload = org.json.JSONObject().put("minutes", 30)),
            com.past9.phoneaos.notify.CardAction("silence", context.getString(R.string.action_silence_today), "silence"),
        ) else listOf(
            com.past9.phoneaos.notify.CardAction("step", context.getString(R.string.action_plus_one), "step", primary = true),
            com.past9.phoneaos.notify.CardAction("done", context.getString(R.string.action_done), "done"),
            com.past9.phoneaos.notify.CardAction("later", context.getString(R.string.action_later), "snooze", payload = org.json.JSONObject().put("minutes", 30)),
            com.past9.phoneaos.notify.CardAction("silence", context.getString(R.string.action_silence_today), "silence", secondary = true),
        )
        val spec = com.past9.phoneaos.notify.CardSpec(
            key = key, type = "habit", title = habit.title, text = text,
            category = com.past9.phoneaos.notify.CardCategory.HABITS, channelId = channel,
            urgency = if (habit.urgent) com.past9.phoneaos.notify.Urgency.URGENT_HABIT else com.past9.phoneaos.notify.Urgency.NORMAL,
            actions = actions,
            ref = org.json.JSONObject().put("habitId", habit.id).put("date", date.toString()).put("count", count).put("target", target),
            route = com.past9.phoneaos.ui.Routes.habitsWith(habit.id),
            inPlace = sameDay && slotCount == 1,
        )
        com.past9.phoneaos.notify.NotificationGate.publish(context, spec)
        // Keep the legacy id cancelled in case an old notification was still around.
        NotificationManagerCompat.from(context).cancel(notificationId(habit.id))
    }

    /** Progress text for an open habit card, shared by card actions, Undo and UI answers. */
    suspend fun cardText(context: Context, habit: HabitRow, date: LocalDate, count: Int, key: String): String {
        val target = habit.dailyTarget.coerceIn(1, 99)
        return if (target <= 1) {
            com.past9.phoneaos.notify.CardText.template(context, "habit_due", key, habit.title)
        } else {
            com.past9.phoneaos.notify.CardText.template(
                context, "habit_progress", key,
                count, target, habit.unit.ifBlank { context.getString(R.string.lists_items_count, target).replace("$target ", "") }, habit.title,
            )
        }
    }

    /**
     * Keeps the existing habit card/tray in step with answers made outside the card (Habits screen or legacy
     * receiver). [kind] is "done", "silence", "snooze" or "reset"; null leaves an unfinished card open with
     * refreshed progress.
     */
    suspend fun refreshCard(context: Context, habitId: Long, date: String, kind: String? = null) {
        val graph = App.graph(context)
        val habit = graph.db.habits().habit(habitId) ?: return
        val row = com.past9.phoneaos.notify.CardStore.visibleDao(context).notificationCards().firstOrNull { card ->
            val meta = runCatching { org.json.JSONObject(card.meta) }.getOrNull()
            meta != null && meta.optString("key").startsWith("habit:$habitId:$date:")
        } ?: return
        val meta = runCatching { org.json.JSONObject(row.meta) }.getOrNull() ?: return
        val key = meta.optString("key")
        val checkin = graph.db.habits().checkins(habitId, date).firstOrNull { it.date == date }
        val count = checkin?.count ?: 0
        val target = habit.dailyTarget.coerceIn(1, 99)
        val reached = checkin?.state == HabitPlan.DONE || count >= target
        val text = cardText(context, habit, LocalDate.parse(date), count, key)
        val stateLabel: String
        val state: String = when {
            kind == "done" || (kind == null && reached) -> { stateLabel = context.getString(R.string.notification_state_done_at, java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.LocalTime.now())); "done" }
            kind == "silence" -> { stateLabel = context.getString(R.string.notification_state_silenced_today); "silenced" }
            kind == "snooze" -> { stateLabel = context.getString(R.string.notification_state_snoozed_until, java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.LocalTime.now().plusMinutes(30))); "snoozed" }
            kind == "reset" -> { stateLabel = ""; "open" }
            else -> { stateLabel = meta.optString("stateLabel"); "open" }
        }
        meta.put("text", text).put("state", state).put("stateLabel", stateLabel)
        meta.optJSONObject("ref")?.put("count", count)
        val updated = row.copy(text = text, meta = meta.toString())
        com.past9.phoneaos.notify.CardStore.updateMeta(context, row.id) { m ->
            m.put("text", text).put("state", state).put("stateLabel", stateLabel)
            m.optJSONObject("ref")?.put("count", count)
        }
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        if (state == "open") {
            com.past9.phoneaos.notify.NotificationGate.repostCard(context, com.past9.phoneaos.notify.CardStore.card(context, row.id) ?: updated)
        } else {
            com.past9.phoneaos.notify.NotificationGate.cancelNotification(context, key)
        }
        com.past9.phoneaos.notify.NotificationGate.syncGroup(context, com.past9.phoneaos.notify.CardCategory.HABITS)
    }
}

/** The four answers from a habit notification. Every body is idempotent. */
class HabitActionReceiver : BroadcastReceiver() {
    companion object {
        const val DONE = "com.past9.phoneaos.habit.DONE"
        const val PARTIAL = "com.past9.phoneaos.habit.PARTIAL"
        const val NOT_APPLICABLE = "com.past9.phoneaos.habit.NOT_APPLICABLE"
        const val PAUSED = "com.past9.phoneaos.habit.PAUSED"
        const val SNOOZE = "com.past9.phoneaos.habit.SNOOZE"
        const val STEP = "com.past9.phoneaos.habit.STEP"
        const val SILENCE = "com.past9.phoneaos.habit.SILENCE"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra("id", -1L)
        if (id <= 0L) return
        val date = intent.getStringExtra("date")
        NotificationManagerCompat.from(context)
            .cancel(intent.getIntExtra("nid", HabitReminders.notificationId(id)))
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    DONE -> HabitReminders.ack(context, id, "done", date)
                    PARTIAL -> HabitReminders.ack(context, id, "partial", date)
                    NOT_APPLICABLE -> HabitReminders.ack(context, id, "not_applicable", date)
                    PAUSED -> HabitReminders.ack(context, id, "paused", date)
                    STEP -> HabitReminders.ack(context, id, "partial", date, delta = 1)
                    SILENCE -> HabitReminders.silence(
                        context, id,
                        date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now(),
                    )
                    SNOOZE -> HabitReminders.snooze(context, id, date = date)
                }
            } catch (t: Throwable) {
                Crashes.record(context, "habit action $action: ${t::class.java.simpleName} ${t.message}", t)
            } finally {
                pending?.finish()
            }
        }
    }
}
