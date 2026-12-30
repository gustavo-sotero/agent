package com.past9.phoneaos.inbox

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.agent.Post
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.AgentLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Batched triage: the model reads at most twenty new items and suggests a priority, a reason and,
 * optionally, a task. Nothing reaches the task list unless the user turned auto-task on (V5).
 */
object InboxTriage {
    const val WORK = "inbox_triage"
    private const val BATCH = 20

    suspend fun run(context: Context): Int {
        val g = App.graph(context)
        val db = g.db
        val allowed = g.settings.state.value.notifApps
        // The allowlist is checked again here: an app disabled after its items arrived must not send
        // their content to the model. The query already bounds itself to untriaged rows, so triaged
        // neighbours can never push older ones out of reach; the extra room absorbs disabled apps.
        val items = db.inbox().untriaged(200)
            .filter { item ->
                val pkg = InboxRules.packageOf(item.sourceRef)
                pkg == null || pkg in allowed
            }
            .take(BATCH)
        if (items.isEmpty()) return 0

        // A failed or unusable answer writes nothing: every item stays untriaged and the next run retries it.
        val raw = runCatching {
            g.runtime.runBackground("Inbox triage", prompt(items), post = Post.NONE)
        }.getOrNull()
        val advice = parse(raw)?.takeIf { it.isNotEmpty() }
        if (advice == null) {
            Log.w("InboxTriage", "unreadable answer: ${raw.orEmpty().take(200)}")
            Crashes.record(context, "inbox triage: unreadable answer ${raw.orEmpty().take(200)}")
            AgentLog.record(db, "triage", 0, "Inbox triage", "unreadable answer", "failed", g.app)
            return 0
        }
        val autoTask = g.settings.inboxAutoTask()

        var done = 0
        var tasks = 0
        for (item in items) {
            // No verdict for this row: leave it new so the next batch asks again, instead of inventing "normal".
            val a = advice[item.id] ?: continue
            val now = System.currentTimeMillis()
            db.withTransaction {
                var taskId = item.taskId
                val suggestion = a?.task.orEmpty().trim()
                if (autoTask && suggestion.isNotEmpty()) {
                    tasks++
                    taskId = db.tasks().insertTask(
                        TaskRow(
                            title = suggestion,
                            notes = item.body,
                            owner = "user",
                            status = "todo",
                            source = "inbox",
                            sourceRef = item.id.toString(),
                            createdAt = now,
                            updatedAt = now,
                        )
                    )
                }
                db.inbox().update(
                    item.copy(
                        priority = a.priority,
                        // With auto-task off nothing is created, but the suggestion is not lost: the
                        // card shows it after the reason. Schema 5 has no suggestion column, and the
                        // arrow keeps this out of the 54 translation files.
                        why = if (!autoTask && suggestion.isNotEmpty()) "${a.why} → $suggestion" else a.why,
                        triagedAt = now,
                        taskId = taskId,
                    )
                )
            }
            done++
        }
        notice(items, advice)?.let { (title, body) ->
            runCatching {
                com.past9.phoneaos.notify.NotificationGate.publish(context,
                    com.past9.phoneaos.notify.CardSpec(
                        key = "inbox_triage:${java.time.LocalDate.now()}",
                        type = "inbox", title = title, text = body,
                        category = com.past9.phoneaos.notify.CardCategory.INBOX,
                        channelId = com.past9.phoneaos.system.Channels.inbox(context),
                        route = com.past9.phoneaos.ui.Routes.Inbox,
                    ))
            }
        }
        AgentLog.record(db, "triage", 0, "Inbox triage", "$done triaged, $tasks tasks", if (done > 0) "ok" else "info", g.app)
        return done
    }

    /** One notification for a triage batch, from parsed fields only; null when there is nothing human to say. */
    fun notice(items: List<InboxItemRow>, advice: Map<Long, Advice>): Pair<String, String>? {
        for (item in items) {
            val a = advice[item.id] ?: continue
            val why = a.why.trim()
            if (why.isNotEmpty()) return item.title to why
        }
        return null
    }

    fun ensure(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<TriageWorker>(30, TimeUnit.MINUTES).build(),
        )
    }

    class TriageWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            runCatching { run(applicationContext) }
            return Result.success()
        }
    }

    private fun prompt(items: List<InboxItemRow>): String = buildString {
        append("Triage these phone notifications. For each one reply with a priority (high, normal or low), ")
        append("one short reason in the user's language, and a task title only when it clearly asks for an action. ")
        append("Reply with a JSON array only, no prose, like ")
        append("""[{"id":1,"priority":"normal","why":"...","task":""}]""")
        append(".\n")
        for (item in items) {
            append("- id ${item.id}; app ${item.app}; title ${item.title}; body ${item.body}\n")
        }
    }

    data class Advice(val priority: String, val why: String, val task: String)

    /** The model's verdicts, or null when the answer cannot be used at all (blank, no JSON, broken JSON). */
    private fun parse(raw: String?): Map<Long, Advice>? {
        if (raw.isNullOrBlank()) return null
        val from = raw.indexOf('[')
        val to = raw.lastIndexOf(']')
        if (from < 0 || to <= from) return null
        return runCatching {
            val array = JSONArray(raw.substring(from, to + 1))
            buildMap {
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val id = o.optLong("id", 0)
                    if (id <= 0) continue
                    val priority = o.optString("priority").lowercase()
                    put(
                        id,
                        Advice(
                            priority = if (priority in setOf("high", "normal", "low")) priority else "normal",
                            why = o.optString("why").trim(),
                            task = o.optString("task").trim(),
                        )
                    )
                }
            }
        }.getOrNull()
    }
}
