package com.past9.phoneaos.triggers

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

/**
 * The focus timer on the phone: one session row, one exact alarm at its planned end, and one ongoing
 * notification whose three actions work without opening the app. There is no break alarm (V15) and
 * no persistent countdown (V16): the screen recomputes what is left from `startedAt`.
 */
object FocusAlarms {
    const val BASE_ID = 400_000

    fun notificationId(sessionId: Long): Int = BASE_ID + sessionId.toInt()

    suspend fun start(context: Context, minutes: Int, label: String, taskId: Long? = null): Long {
        val g = App.graph(context)
        g.db.focus().running()?.let { return it.id }
        val now = System.currentTimeMillis()
        val row = FocusPlan.start(label.ifBlank { context.getString(R.string.focus_title) }, minutes, now, taskId)
        val id = g.db.focus().insert(row)
        if (taskId != null) {
            g.db.tasks().task(taskId)?.let { g.db.tasks().updateTask(it.copy(status = "doing", updatedAt = now)) }
        }
        val saved = row.copy(id = id)
        ExactAlarms.set(context, ExactAlarms.ACTION_FOCUS, id, saved.startedAt + saved.plannedMin * 60_000L)
        post(context, saved)
        return id
    }

    /** The end alarm: the block is done, whatever was left counts as planned, and the check-in asks. */
    suspend fun fire(context: Context, sessionId: Long) {
        val g = App.graph(context)
        val row = g.db.focus().session(sessionId) ?: return
        if (row.state != "running" && row.state != "paused") return
        val done = FocusPlan.expire(row, System.currentTimeMillis())
        g.db.focus().update(done)
        NotificationManagerCompat.from(context).cancel(notificationId(sessionId))
        finishNotification(context, done)
        val options = JSONArray()
            .put(context.getString(R.string.focus_advanced))
            .put(context.getString(R.string.focus_stuck))
            .put(context.getString(R.string.focus_partial))
        g.db.chat().insert(
            ChatItem(
                kind = "question",
                text = context.getString(R.string.focus_outcome),
                meta = JSONObject()
                    .put("options", options)
                    .put("focus", sessionId)
                    .put("label", done.label)
                    .toString(),
            ),
        )
        if (g.settings.extra("speak_focus") == "true" && !Wakes.quiet(context).isQuiet(ZonedDateTime.now())) {
            g.speakSystem("${done.label}. ${context.getString(R.string.focus_outcome)}")
        }
    }

    /** A reboot abandons whatever was running: no alarm survives it, and the row must not lie. */
    suspend fun rearm(context: Context) {
        val g = App.graph(context)
        val row = g.db.focus().running() ?: return
        val now = System.currentTimeMillis()
        g.db.focus().update(
            row.copy(
                state = "abandoned",
                endedAt = now,
                pausedAt = null,
                completedMin = FocusPlan.elapsedMin(row, now),
                note = "reinicio",
                outcome = null,
            ),
        )
        ExactAlarms.cancel(context, ExactAlarms.ACTION_FOCUS, row.id)
        NotificationManagerCompat.from(context).cancel(notificationId(row.id))
    }

    private fun post(context: Context, row: FocusSessionRow) {
        val n = runCatching { build(context, row) }.getOrNull() ?: return
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(row.id), n) }
    }

    private fun finishNotification(context: Context, row: FocusSessionRow) {
        val channel = Channels.focus(context)
        val st = App.graph(context).settings.state.value
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(row.label.ifBlank { context.getString(R.string.focus_title) })
            .setContentText(context.getString(R.string.focus_of, row.completedMin, row.plannedMin))
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open(context))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(row.id), n) }
    }

    private fun build(context: Context, row: FocusSessionRow): Notification {
        val channel = Channels.focus(context)
        val st = App.graph(context).settings.state.value
        val nid = notificationId(row.id)
        val paused = row.state == "paused"
        val state = FocusPlan.state(row, System.currentTimeMillis())
        fun action(what: String, code: Int) = PendingIntent.getBroadcast(
            context, nid * 4 + code,
            Intent(context, FocusActionReceiver::class.java).setAction(what).putExtra("id", row.id).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, channel)
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(row.label.ifBlank { context.getString(R.string.focus_title) })
            .setContentText(context.getString(R.string.focus_of, state.elapsedMin, row.plannedMin))
            .setSubText(context.getString(R.string.focus_left, (state.remainingMs / 60_000L).toInt()))
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setContentIntent(open(context))
        if (paused) b.addAction(0, context.getString(R.string.focus_resume), action(FocusActionReceiver.RESUME, 0))
        else b.addAction(0, context.getString(R.string.focus_pause), action(FocusActionReceiver.PAUSE, 0))
        b.addAction(0, context.getString(R.string.focus_extend), action(FocusActionReceiver.EXTEND, 1))
            .addAction(0, context.getString(R.string.focus_stop), action(FocusActionReceiver.STOP, 2))
        return b.build()
    }

    private fun open(context: Context) = PendingIntent.getActivity(
        context, BASE_ID,
        Intent(context, MainActivity::class.java)
            .putExtra("open", "focus")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Pause, resume, +5 and stop from the notification; no activity, no ToolContext. */
class FocusActionReceiver : BroadcastReceiver() {
    companion object {
        const val PAUSE = "com.past9.phoneaos.focus.PAUSE"
        const val RESUME = "com.past9.phoneaos.focus.RESUME"
        const val EXTEND = "com.past9.phoneaos.focus.EXTEND"
        const val STOP = "com.past9.phoneaos.focus.STOP"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val id = intent.getLongExtra("id", 0)
                if (id == 0L) return@launch
                when (action) {
                    PAUSE -> FocusActions(context).pause()
                    RESUME -> FocusActions(context).resume()
                    EXTEND -> FocusActions(context).extend()
                    STOP -> FocusActions(context).stop(outcome = null)
                }
            } catch (t: Throwable) {
                Crashes.record(context, "focus action $action: ${t::class.java.simpleName} ${t.message}", t)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Pause, resume, +5 minutes and stop, shared by the notification and the screen. */
class FocusActions(private val context: Context) {
    private val db = App.graph(context).db
    private val now: Long get() = System.currentTimeMillis()

    suspend fun pause(): Boolean {
        val row = db.focus().running() ?: return false
        val paused = FocusPlan.pause(row, now)
        db.focus().update(paused)
        ExactAlarms.cancel(context, ExactAlarms.ACTION_FOCUS, row.id)
        post(paused)
        return true
    }

    suspend fun resume(): Boolean {
        val row = db.focus().running() ?: return false
        if (row.state != "paused") return false
        val at = now
        val resumed = FocusPlan.resume(row, at)
        db.focus().update(resumed)
        ExactAlarms.set(context, ExactAlarms.ACTION_FOCUS, row.id, resumed.startedAt + resumed.plannedMin * 60_000L)
        post(resumed)
        return true
    }

    suspend fun extend(): Boolean {
        val row = db.focus().running() ?: return false
        val planned = FocusPlan.clamp(row.plannedMin + 5)
        if (planned == row.plannedMin) return false
        val extended = row.copy(plannedMin = planned)
        db.focus().update(extended)
        if (extended.state == "running") {
            ExactAlarms.set(context, ExactAlarms.ACTION_FOCUS, row.id, extended.startedAt + planned * 60_000L)
        }
        post(extended)
        return true
    }

    suspend fun stop(outcome: String?, note: String = ""): Boolean {
        val row = db.focus().running() ?: return false
        db.focus().update(FocusPlan.stop(row, now, outcome, note))
        ExactAlarms.cancel(context, ExactAlarms.ACTION_FOCUS, row.id)
        NotificationManagerCompat.from(context).cancel(FocusAlarms.notificationId(row.id))
        return true
    }

    private fun post(row: FocusSessionRow) {
        val st = App.graph(context).settings.state.value
        val state = FocusPlan.state(row, now)
        val nid = FocusAlarms.notificationId(row.id)
        fun action(what: String, code: Int) = PendingIntent.getBroadcast(
            context, nid * 4 + code,
            Intent(context, FocusActionReceiver::class.java).setAction(what).putExtra("id", row.id).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, Channels.focus(context))
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(row.label.ifBlank { context.getString(R.string.focus_title) })
            .setContentText(context.getString(R.string.focus_of, state.elapsedMin, row.plannedMin))
            .setSubText(context.getString(R.string.focus_left, (state.remainingMs / 60_000L).toInt()))
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, FocusAlarms.BASE_ID,
                    Intent(context, MainActivity::class.java).putExtra("open", "focus").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(
                0,
                context.getString(if (row.state == "paused") R.string.focus_resume else R.string.focus_pause),
                action(if (row.state == "paused") FocusActionReceiver.RESUME else FocusActionReceiver.PAUSE, 0),
            )
            .addAction(0, context.getString(R.string.focus_extend), action(FocusActionReceiver.EXTEND, 1))
            .addAction(0, context.getString(R.string.focus_stop), action(FocusActionReceiver.STOP, 2))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(nid, n) }
    }
}
