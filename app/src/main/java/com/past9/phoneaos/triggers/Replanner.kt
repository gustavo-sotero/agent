package com.past9.phoneaos.triggers

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.tools.PlanTools
import com.past9.phoneaos.ui.AppNotice
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * Watches the applied plan against the calendar. When the day moved it only offers to replan: the
 * write happens when the user taps the notice, never in the worker.
 */
object Replanner {
    const val WORK = "plan_watch"
    private val hm: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    suspend fun check(context: Context): Proposal? {
        val db = App.graph(context).db
        val today = LocalDate.now()
        val row = db.plans().plan(today.toString()) ?: return null
        val stored = PlanTools.decode(row.json)
        val tools = PlanTools(context, db)
        // Compare against the same basis the applied plan had: its first block. Using "now" here moved every free
        // window forward on each tick and made a freshly applied plan look stale forever.
        val anchor = stored.minOfOrNull { it.start } ?: 0L
        if (stored == tools.proposal(today, anchoredAt = anchor).blocks) return null
        // The offer itself starts from now, so accepting it never rewrites a block into the past.
        val fresh = tools.proposal(today)
        AppNotice.say(context.getString(R.string.plan_stale), context.getString(R.string.plan_apply), 10_000) {
            App.graph(context).scope.launch { PlanTools(context, db).apply(fresh, today.toString()) }
        }
        return fresh
    }

    fun install(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<WatchWorker>(30, TimeUnit.MINUTES).build(),
        )
    }

    class WatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            runCatching { check(applicationContext) }
            return Result.success()
        }
    }

    /** The one line a morning summary puts under its title. */
    fun blockLine(context: Context, start: Long): String =
        hm.format(Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault()))
}

/**
 * The daily summary is off unless the user turned it on; while off nothing is enqueued, so the
 * phone posts nothing at 07:30 either.
 */
object MorningSummary {
    const val WORK = "morning_summary"
    private const val NOTIFICATION = 410_000

    fun wanted(morningSummary: Boolean): Boolean = morningSummary

    fun sync(context: Context) {
        val wm = WorkManager.getInstance(context)
        if (!App.graph(context).settings.morningSummary()) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(App.graph(context).settings.morningSummaryAt())
        if (!next.isAfter(now)) next = next.plusDays(1)
        wm.enqueueUniquePeriodicWork(
            WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<MorningWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
                .build(),
        )
    }

    class MorningWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            runCatching { run(applicationContext) }
            return Result.success()
        }
    }

    /** Posts the summary only while the switch is on, so the worker and the test share one guard. */
    suspend fun run(context: Context) {
        if (!wanted(App.graph(context).settings.morningSummary())) return
        post(context)
    }

    private suspend fun post(context: Context) {
        val today = LocalDate.now().toString()
        val g = App.graph(context)
        runCatching { Overnight.load(g) }
        val brief = Overnight.brief.value?.takeIf { it.day == today }
        val row = g.db.plans().plan(today)
        val blocks = row?.let { runCatching { PlanTools.decode(it.json).take(3) }.getOrDefault(emptyList()) }.orEmpty()
        val hasBrief = brief != null && (brief.greeting.isNotBlank() || brief.line.isNotBlank() || brief.body.isNotBlank() || brief.ideas.isNotEmpty())
        if (!hasBrief && blocks.isEmpty()) return
        val briefIdeas = brief?.ideas?.map { it.text }?.filter { it.isNotBlank() } ?: emptyList()
        val ideas = if (briefIdeas.isNotEmpty()) briefIdeas else blocks.map { it.title }.filter { it.isNotBlank() }.take(3)
        val briefText = brief?.let { b ->
            when {
                b.line.isNotBlank() || b.greeting.isNotBlank() -> listOf(b.greeting, b.line).filter { it.isNotBlank() }.joinToString(" ")
                else -> b.body
            }
        }.orEmpty().trim()
        val body = briefText.ifBlank { context.getString(R.string.morning_generic_line) }
        val morningKey = "morning:$today"
        val text = com.past9.phoneaos.notify.CardText.template(context, "morning", morningKey, body)
        val spec = com.past9.phoneaos.notify.CardSpec(
            key = morningKey, type = "morning", title = context.getString(R.string.morning_title), text = text,
            category = com.past9.phoneaos.notify.CardCategory.CHAT,
            channelId = com.past9.phoneaos.system.Channels.morning(context),
            ideas = ideas,
            ref = org.json.JSONObject().put("date", today)
                .put("greeting", brief?.greeting.orEmpty()).put("line", brief?.line.orEmpty()).put("body", brief?.body.orEmpty()),
        )
        com.past9.phoneaos.notify.NotificationGate.publish(context, spec)
        // Legacy notification id is no longer used by new posts.
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION) }
    }
}
