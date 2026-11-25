package com.past9.phoneaos.triggers

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * One exact alarm per active habit, at its own preferred time. A moment already past never rings
 * immediately: the next applicable day is armed instead, and every answer re-arms the same way.
 */
object HabitReminders {
    private const val BASE_ID = 300_000
    private const val HORIZON_DAYS = 366L
    private val STATES = setOf("done", "partial", "paused", "not_applicable")

    fun notificationId(habitId: Long): Int = BASE_ID + habitId.toInt()

    suspend fun syncAll(context: Context, force: Boolean = false) {
        val db = App.graph(context).db
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        db.habits().all().forEach { habit ->
            ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habit.id)
            // Decision 6: an off habit never reaches the escalation rule.
            if (!habit.active || habit.reminderIntensity == "none") return@forEach
            arm(context, habit, nextAt(habit, zone, now))
        }
    }

    suspend fun fire(context: Context, habitId: Long, at: Long) {
        val graph = App.graph(context)
        val habit = graph.db.habits().habit(habitId) ?: return
        if (!habit.active || habit.reminderIntensity == "none") return
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        if (!HabitPlan.applies(habit, date)) return
        val answered = graph.db.habits().checkins(habitId, date.toString()).any { it.date == date.toString() }
        if (answered) return
        post(context, habit)
    }

    suspend fun ack(context: Context, habitId: Long, state: String) {
        if (state !in STATES) return
        val graph = App.graph(context)
        val habit = graph.db.habits().habit(habitId) ?: return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        graph.db.habits().upsertCheckin(
            HabitCheckinRow(habitId = habitId, date = today.toString(), state = state, at = System.currentTimeMillis())
        )
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_HABIT, habitId)
        if (habit.active && habit.reminderIntensity != "none") {
            arm(context, habit, nextAt(habit, zone, System.currentTimeMillis(), today.plusDays(1)))
        }
    }

    suspend fun snooze(context: Context, habitId: Long, minutes: Int = 30) {
        val habit = App.graph(context).db.habits().habit(habitId) ?: return
        if (!habit.active || habit.reminderIntensity == "none") return
        NotificationManagerCompat.from(context).cancel(notificationId(habitId))
        val at = System.currentTimeMillis() + minutes.coerceIn(1, 720) * 60_000L
        ExactAlarms.set(context, ExactAlarms.ACTION_HABIT, habitId, at)
    }

    private fun arm(context: Context, habit: HabitRow, at: Long?) {
        if (at != null) ExactAlarms.set(context, ExactAlarms.ACTION_HABIT, habit.id, at)
    }

    private fun nextAt(
        habit: HabitRow,
        zone: ZoneId,
        now: Long,
        from: LocalDate = LocalDate.now(zone),
    ): Long? {
        val time = runCatching { LocalTime.parse(habit.preferredTime) }.getOrNull() ?: LocalTime.of(8, 0)
        for (i in 0..HORIZON_DAYS) {
            val date = from.plusDays(i)
            if (!HabitPlan.applies(habit, date)) continue
            val at = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
            if (at > now) return at
        }
        return null
    }

    private fun post(context: Context, habit: HabitRow) {
        val nid = notificationId(habit.id)
        val graph = App.graph(context)
        val state = graph.settings.state.value
        val open = PendingIntent.getActivity(
            context,
            nid,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(what: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            context,
            (200_000 + habit.id * 4 + code).toInt(),
            Intent(context, HabitActionReceiver::class.java)
                .setAction(what)
                .putExtra("id", habit.id)
                .putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val due = context.getString(R.string.habit_due)
        val notification = NotificationCompat.Builder(
            context,
            Channels.habit(context, habit.reminderIntensity, ReminderEscalation.SOUND_DEFAULT),
        )
            .setSmallIcon(Identity.statIcon(context, state.mascot))
            .setContentTitle(habit.title)
            .setContentText(due)
            .setStyle(NotificationCompat.BigTextStyle().bigText(due))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.rt_done), action(HabitActionReceiver.DONE, 0))
            .addAction(0, context.getString(R.string.habit_partial), action(HabitActionReceiver.PARTIAL, 1))
            .addAction(0, context.getString(R.string.habit_paused), action(HabitActionReceiver.PAUSED, 2))
            .addAction(0, context.getString(R.string.inbox_snooze), action(HabitActionReceiver.SNOOZE, 3))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(nid, notification) }
    }
}

/** The four answers from a habit notification. Every body is idempotent. */
class HabitActionReceiver : BroadcastReceiver() {
    companion object {
        const val DONE = "com.past9.phoneaos.habit.DONE"
        const val PARTIAL = "com.past9.phoneaos.habit.PARTIAL"
        const val PAUSED = "com.past9.phoneaos.habit.PAUSED"
        const val SNOOZE = "com.past9.phoneaos.habit.SNOOZE"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra("id", -1L)
        if (id <= 0L) return
        NotificationManagerCompat.from(context)
            .cancel(intent.getIntExtra("nid", HabitReminders.notificationId(id)))
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    DONE -> HabitReminders.ack(context, id, "done")
                    PARTIAL -> HabitReminders.ack(context, id, "partial")
                    PAUSED -> HabitReminders.ack(context, id, "paused")
                    SNOOZE -> HabitReminders.snooze(context, id)
                }
            } catch (t: Throwable) {
                Crashes.record(context, "habit action $action: ${t::class.java.simpleName} ${t.message}", t)
            } finally {
                pending?.finish()
            }
        }
    }
}
