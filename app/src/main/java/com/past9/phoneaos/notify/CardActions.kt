package com.past9.phoneaos.notify

import android.content.Context
import android.util.Log
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.inbox.InboxActions
import com.past9.phoneaos.places.Geofences
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.HabitReminders
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Card action handling shared by the non-exported receiver and the in-chat card view. */
object CardActions {
    private const val TAG = "CardActions"

    /** Distinguishes a missing card (cancel its tray entry) from an invalid action (leave it alone). */
    enum class PerformResult { HANDLED, MISSING_CARD, UNKNOWN_ACTION, FAILED }

    suspend fun perform(context: Context, cardId: Long, actionId: String, fromUndo: Boolean = false): Boolean =
        performResult(context, cardId, actionId) == PerformResult.HANDLED

    suspend fun performResult(context: Context, cardId: Long, actionId: String): PerformResult {
        val card = CardStore.card(context, cardId)
            ?: runCatching { App.graph(context).db.chat().get(cardId) }.getOrNull()
            ?: return PerformResult.MISSING_CARD
        val meta = runCatching { JSONObject(card.meta) }.getOrNull() ?: return PerformResult.FAILED
        if (actionId == "undo") {
            if (meta.optJSONObject("undo") == null) return PerformResult.UNKNOWN_ACTION
            return try {
                if (undo(context, card, meta)) PerformResult.HANDLED else PerformResult.FAILED
            } catch (e: Exception) {
                Log.w(TAG, "undo failed: ${e::class.java.simpleName}")
                com.past9.phoneaos.agent.Crashes.record(context, "card undo: ${e::class.java.simpleName} ${e.message}", e)
                PerformResult.FAILED
            }
        }
        val stored = CardMeta.actions(meta).firstOrNull { it.id == actionId }
        val action = stored ?: existingAction(card, meta, actionId) ?: return PerformResult.UNKNOWN_ACTION
        return try {
            if (act(context, card, meta, action)) PerformResult.HANDLED else PerformResult.UNKNOWN_ACTION
        } catch (e: Exception) {
            Log.w(TAG, "action ${action.kind} failed: ${e::class.java.simpleName}")
            com.past9.phoneaos.agent.Crashes.record(context, "card action: ${e::class.java.simpleName} ${e.message}", e)
            PerformResult.FAILED
        }
    }

    private fun existingAction(card: ChatItem, meta: JSONObject, actionId: String): CardAction? {
        if (actionId == "open") {
            return CardAction("open", card.text.take(30), "open")
        }
        if (actionId.startsWith("answer_")) {
            // Legacy items without stored actions only map safely when no option was dropped by AskOptions.fit.
            val idx = actionId.removePrefix("answer_").toIntOrNull() ?: return null
            val options = meta.optJSONArray("options") ?: return null
            if (options.length() > 3 || idx !in 0 until options.length()) return null
            val option = options.optString(idx).trim()
            if (option.isEmpty()) return null
            return CardAction(actionId, option, "answer", payload = JSONObject().put("option", option))
        }
        return null
    }

    private fun refLong(ref: JSONObject, vararg keys: String): Long {
        for (k in keys) if (ref.has(k) && !ref.isNull(k)) return ref.optLong(k, -1L)
        return -1L
    }

    private fun timeLabel(now: Long = System.currentTimeMillis()): String {
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).format(fmt)
    }

    private fun event(meta: JSONObject, kind: String, label: String, now: Long) {
        val events = meta.optJSONArray("events") ?: JSONArray().also { meta.put("events", it) }
        if (events.length() >= 20) {
            val trimmed = JSONArray()
            for (i in events.length() - 19 until events.length()) trimmed.put(events.get(i))
            meta.put("events", trimmed)
        }
        events.put(JSONObject().put("at", now).put("kind", kind).put("label", label))
    }

    private suspend fun act(context: Context, card: ChatItem, meta: JSONObject, action: CardAction): Boolean {
        val ref = meta.optJSONObject("ref") ?: JSONObject()
        val now = System.currentTimeMillis()
        val type = meta.optString("type")
        val g = App.graph(context)
        val label = action.label
        when (action.kind) {
            "answer" -> {
                val option = action.payload.optString("option")
                runCatching { App.graph(context).runtime.answer(card.id, option) }
                NotificationGate.cancelNotification(context, meta.optString("key").ifBlank { "item:${card.id}" })
                NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("notifyCategory", meta.optString("category"))))
                return true
            }
            "open" -> {
                runCatching {
                    context.startActivity(android.content.Intent(context, com.past9.phoneaos.MainActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("open", "chat").putExtra("chat_item", card.id))
                }
                NotificationGate.cancelNotification(context, meta.optString("key").ifBlank { "item:${card.id}" })
                NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("notifyCategory", meta.optString("category"))))
                return true
            }
            "seen" -> {
                val reminderKey = refLong(ref, "reminderId", "reminder_id", "taskId", "task_id")
                if (reminderKey > 0 && type in setOf("routine", "guardian")) {
                    runCatching { Reminders.ack(context, reminderKey) }
                }
                CardStore.updateMeta(context, card.id) { it.put("state", "seen").put("stateLabel", context.getString(R.string.notification_state_seen)) }
                event(meta, "seen", context.getString(R.string.notification_state_seen), now)
                CardStore.updateMeta(context, card.id) { it.put("events", meta.optJSONArray("events")) }
                NotificationGate.cancelNotification(context, meta.optString("key"))
                NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category")))
                return true
            }
        }
        if (type == "habit") {
            val habitId = refLong(ref, "habitId", "habit_id")
            if (habitId <= 0) return false
            val date = ref.optString("date").ifBlank { LocalDate.now().toString() }
            val day = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
            val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
            val prior = runCatching { g.db.habits().checkins(habitId, date).firstOrNull { it.date == date } }.getOrNull()
            val snapshot = JSONObject()
                .put("demand", "habit").put("habitId", habitId).put("date", date)
                .put("prevState", prior?.state ?: JSONObject.NULL)
                .put("prevCount", prior?.count ?: -1)
                .put("prevAt", prior?.at ?: -1L)
                .put("snoozeAt", prefs.getLong("snooze_at_$habitId", -1L))
                .put("snoozeDate", prefs.getString("snooze_date_$habitId", null) ?: JSONObject.NULL)
                .put("silenced", prefs.getString("silenced_date_$habitId", null) ?: JSONObject.NULL)
                .put("ignored", prefs.getInt("ignored_$habitId", -1))
                .put("lastCount", prefs.getInt("last_count_$habitId", -1))
                .put("lastDay", prefs.getString("last_day_$habitId", null) ?: JSONObject.NULL)
            when (action.kind) {
                "done" -> HabitReminders.ack(context, habitId, com.past9.phoneaos.habits.HabitPlan.DONE, date)
                "step", "plus_one" -> HabitReminders.ack(context, habitId, com.past9.phoneaos.habits.HabitPlan.PARTIAL, date, 1)
                "snooze" -> HabitReminders.snooze(context, habitId, 30, date)
                "silence" -> HabitReminders.silence(context, habitId, day)
                "undo" -> return undo(context, card, meta)
                else -> return false
            }
            val state = when (action.kind) {
                "done" -> "done"
                "silence" -> "silenced"
                "snooze" -> "snoozed"
                else -> "open"
            }
            val stateLabel = when (action.kind) {
                "done" -> context.getString(R.string.notification_state_done_at, timeLabel(now))
                "silence" -> context.getString(R.string.notification_state_silenced_today)
                "snooze" -> context.getString(R.string.notification_state_snoozed_until, timeLabel(now + 30 * 60_000L))
                else -> meta.optString("stateLabel")
            }
            val habitRow = runCatching { g.db.habits().habit(habitId) }.getOrNull()
            val count = runCatching { g.db.habits().checkins(habitId, date).firstOrNull { it.date == date }?.count ?: 0 }.getOrDefault(0)
            val text = if (habitRow != null) runCatching { HabitReminders.cardText(context, habitRow, day, count, meta.optString("key")) }.getOrNull() else null
            if (text != null) meta.put("text", text)
            meta.optJSONObject("ref")?.put("count", count)
            meta.put("state", state).put("stateLabel", stateLabel).put("undo", JSONObject().put("kind", "habit").put("snapshot", snapshot))
            event(meta, action.kind, stateLabel, now)
            CardStore.updateMeta(context, card.id) { m ->
                if (text != null) m.put("text", text)
                m.optJSONObject("ref")?.put("count", count)
                m.put("state", state).put("stateLabel", stateLabel).put("undo", meta.optJSONObject("undo")).put("events", meta.optJSONArray("events"))
            }
            val updated = CardStore.card(context, card.id) ?: card
            if (state == "open") NotificationGate.repostCard(context, updated) else NotificationGate.cancelNotification(context, meta.optString("key"))
            NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category")))
            return true
        }
        if (type == "place") {
            val triggerId = refLong(ref, "triggerId", "trigger_id")
            if (triggerId <= 0) return false
            val snapshot = JSONObject().put("kind", "place").put("triggerId", triggerId).put("action", action.kind)
            when (action.kind) {
                "done" -> Geofences.done(context, triggerId)
                "later" -> Geofences.later(context, triggerId)
                else -> return false
            }
            val state = if (action.kind == "done") "done" else "snoozed"
            val stateLabel = if (action.kind == "done") context.getString(R.string.notification_state_done_at, timeLabel(now))
                else context.getString(R.string.notification_state_snoozed_until, timeLabel(now + 60 * 60_000L))
            meta.put("state", state).put("stateLabel", stateLabel).put("undo", JSONObject().put("kind", "place").put("snapshot", snapshot))
            event(meta, action.kind, stateLabel, now)
            CardStore.updateMeta(context, card.id) { it.put("state", state).put("stateLabel", stateLabel).put("undo", meta.optJSONObject("undo")).put("events", meta.optJSONArray("events")) }
            NotificationGate.cancelNotification(context, meta.optString("key"))
            NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category")))
            return true
        }
        if (type == "inbox") {
            val itemId = refLong(ref, "itemId", "item_id")
            if (itemId <= 0) return false
            if (action.kind != "archive" && action.kind != "done") return false
            val item = g.db.inbox().byId(itemId) ?: return false
            val snapshot = JSONObject().put("state", item.state).put("triagedAt", item.triagedAt).put("snoozedUntil", item.snoozedUntil ?: JSONObject.NULL)
            InboxActions(context, g.db).archive(itemId)
            val stateLabel = context.getString(R.string.notification_state_done_at, timeLabel(now))
            meta.put("state", "done").put("stateLabel", stateLabel).put("undo", JSONObject().put("kind", "inbox").put("snapshot", snapshot))
            event(meta, "archive", stateLabel, now)
            CardStore.updateMeta(context, card.id) { it.put("state", "done").put("stateLabel", stateLabel).put("undo", meta.optJSONObject("undo")).put("events", meta.optJSONArray("events")) }
            NotificationGate.cancelNotification(context, meta.optString("key"))
            NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category")))
            return true
        }
        if (type == "task" || type == "guardian" || type == "routine" || type == "wake" || type == "watcher" || action.kind in setOf("start", "done", "checkin_done", "later", "stay", "stop", "ack")) {
            val taskId = refLong(ref, "taskId", "task_id", "reminderId", "reminder_id")
            if (taskId <= 0) return false
            return actTask(context, card, meta, action, taskId, now)
        }
        // Unknown action kind: never mutate an existing card.
        return false
    }

    private suspend fun actTask(context: Context, card: ChatItem, meta: JSONObject, action: CardAction, taskId: Long, now: Long): Boolean {
        val g = App.graph(context)
        val dao = g.db.tasks()
        val task = dao.task(taskId)
        val reminder = g.db.reminders().state(taskId)
        val reminderJson = reminder?.let {
            JSONObject().put("dueAt", it.dueAt).put("phase", it.phase).put("tries", it.tries)
                .put("nextAt", it.nextAt ?: JSONObject.NULL).put("ack", it.ack)
                .put("lastFiredAt", it.lastFiredAt).put("updatedAt", it.updatedAt).put("body", it.body)
        }
        val before = task?.let {
            JSONObject().put("status", it.status).put("dueAt", it.dueAt ?: JSONObject.NULL).put("taskId", taskId)
                .put("hadReminder", reminder != null).put("reminder", reminderJson ?: JSONObject.NULL)
        }
        val checkin = action.kind in setOf("checkin_done", "stay", "done") && meta.optString("type") == "task" && meta.optJSONObject("ref")?.optBoolean("checkin", false) == true
        when (action.kind) {
            "start" -> Reminders.start(context, taskId)
            "done", "checkin_done" -> Reminders.finish(context, taskId)
            "later", "snooze" -> Reminders.later(context, taskId)
            "stay" -> {
                // Keep the task doing and schedule the next gentle check-in 25 minutes later; same card/key.
                if (task != null && task.status != "doing") dao.updateTask(task.copy(status = "doing", updatedAt = now))
                Reminders.scheduleCheckIn(context, taskId, now + 25 * 60_000L)
                val label = context.getString(R.string.notification_state_snoozed_until, timeLabel(now + 25 * 60_000L))
                meta.put("state", "open").put("stateLabel", label)
                event(meta, "stay", label, now)
                CardStore.updateMeta(context, card.id) { it.put("state", "open").put("stateLabel", label).put("events", meta.optJSONArray("events")) }
                NotificationGate.repostCard(context, CardStore.card(context, card.id) ?: card, alert = true)
                return true
            }
            "stop", "ack" -> {
                if (action.kind == "stop") runCatching { com.past9.phoneaos.triggers.ReminderRingService.stop(context) }
                Reminders.stop(context, taskId)
            }
            else -> return false
        }
        val state = if (checkin && action.kind == "stay") "open" else if (action.kind == "start" || action.kind == "stay") "open" else "done"
        val stateLabel = when {
            state == "open" -> context.getString(R.string.notification_state_snoozed_until, timeLabel(now + 25 * 60_000L))
            action.kind in setOf("later", "snooze") -> context.getString(R.string.notification_state_snoozed_until, timeLabel(now + 60 * 60_000L))
            else -> context.getString(R.string.notification_state_done_at, timeLabel(now))
        }
        val canUndo = meta.optString("type") == "task" && before != null && action.kind in setOf("done", "checkin_done", "later", "snooze")
        val undo = if (canUndo) JSONObject().put("kind", "task").put("snapshot", before) else null
        if (undo != null) meta.put("undo", undo) else meta.remove("undo")
        meta.put("state", state).put("stateLabel", stateLabel)
        event(meta, action.kind, stateLabel, now)
        CardStore.updateMeta(context, card.id) { m ->
            m.put("state", state).put("stateLabel", stateLabel)
            if (undo != null) m.put("undo", undo) else m.remove("undo")
            m.put("events", meta.optJSONArray("events"))
        }
        val updated = CardStore.card(context, card.id) ?: card
        if (action.kind == "done" || action.kind == "checkin_done" || action.kind == "later" || action.kind == "snooze" || action.kind == "stop") {
            NotificationGate.cancelNotification(context, meta.optString("key"))
        } else NotificationGate.repostCard(context, updated, alert = action.kind == "start")
        NotificationGate.syncGroup(context, CardMeta.categoryOf(meta.optString("category")))
        return true
    }

    private suspend fun undo(context: Context, card: ChatItem, meta: JSONObject): Boolean {
        val undo = meta.optJSONObject("undo") ?: return false
        val snapshot = undo.optJSONObject("snapshot") ?: return false
        val kind = undo.optString("kind")
        val now = System.currentTimeMillis()
        val g = App.graph(context)
        var newText: String? = null
        when (kind) {
            "place" -> {
                val triggerId = snapshot.optLong("triggerId", -1L)
                if (triggerId <= 0) return false
                if (snapshot.optString("action") == "later") {
                    ExactAlarms.cancel(context, ExactAlarms.ACTION_PLACE, triggerId)
                }
            }
            "inbox" -> {
                val itemId = meta.optJSONObject("ref")?.optLong("itemId", meta.optJSONObject("ref")?.optLong("item_id", -1L) ?: -1L) ?: -1L
                if (itemId <= 0 || g.db.inbox().byId(itemId) == null) return false
                InboxActions(context, g.db).undoArchive(context, itemId,
                    state = snapshot.optString("state", "new"),
                    snoozedUntil = snapshot.optLong("snoozedUntil", 0L).takeIf { it > 0 },
                    triagedAt = snapshot.opt("triagedAt")?.takeIf { it != JSONObject.NULL }?.let { (it as? Number)?.toLong() })
            }
            "task" -> {
                val taskId = snapshot.optLong("taskId", -1L)
                val t = if (taskId > 0) g.db.tasks().task(taskId) else null
                if (taskId <= 0 || t == null || !snapshot.has("status")) return false
                val due = snapshot.opt("dueAt")?.takeIf { it != JSONObject.NULL }?.let { (it as? Number)?.toLong() }
                g.db.tasks().updateTask(t.copy(status = snapshot.optString("status", t.status), dueAt = due ?: t.dueAt, updatedAt = now))
                val rows = g.db.reminders()
                if (snapshot.optBoolean("hadReminder", false)) {
                    val r = snapshot.optJSONObject("reminder") ?: return false
                    rows.put(com.past9.phoneaos.data.ReminderStateRow(
                        taskId = taskId,
                        dueAt = r.optLong("dueAt", due ?: now),
                        phase = r.optString("phase", ReminderEscalation.PHASE_ESCALATION),
                        tries = r.optInt("tries", 0),
                        nextAt = r.opt("nextAt")?.takeIf { it != JSONObject.NULL }?.let { (it as? Number)?.toLong() },
                        ack = r.optString("ack", "pending"),
                        lastFiredAt = r.optLong("lastFiredAt", 0L),
                        updatedAt = now,
                        body = r.optString("body", ""),
                    ))
                } else {
                    rows.delete(taskId)
                }
                runCatching { Reminders.syncAll(context, force = true) }
            }
            "habit" -> {
                val habitId = snapshot.optLong("habitId", -1L)
                val date = snapshot.optString("date", LocalDate.now().toString())
                if (habitId <= 0 || g.db.habits().habit(habitId) == null) return false
                val db = g.db
                val prev = snapshot.optInt("prevCount", -1)
                if (prev >= 0) {
                    db.habits().upsertCheckin(HabitCheckinRow(habitId = habitId, date = date, state = snapshot.optString("prevState", com.past9.phoneaos.habits.HabitPlan.PARTIAL), count = prev, at = snapshot.optLong("prevAt", now).takeIf { it > 0 } ?: now))
                } else {
                    db.habits().deleteCheckin(habitId, date)
                }
                val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)
                prefs.edit().apply {
                    fun restoreLong(key: String, snapKey: String) { val v = snapshot.optLong(snapKey, -1L); if (v >= 0) putLong(key, v) else remove(key) }
                    fun restoreString(key: String, snapKey: String) { val v = snapshot.optString(snapKey, ""); if (v != "" && !snapshot.isNull(snapKey)) putString(key, v) else remove(key) }
                    restoreLong("snooze_at_$habitId", "snoozeAt")
                    restoreString("snooze_date_$habitId", "snoozeDate")
                    restoreString("silenced_date_$habitId", "silenced")
                    val ig = snapshot.optInt("ignored", -1)
                    if (ig >= 0) putInt("ignored_$habitId", ig) else remove("ignored_$habitId")
                    val lc = snapshot.optInt("lastCount", -1)
                    if (lc >= 0) putInt("last_count_$habitId", lc) else remove("last_count_$habitId")
                    restoreString("last_day_$habitId", "lastDay")
                }.apply()
                runCatching { HabitReminders.syncAll(context) }
                runCatching {
                    val h = g.db.habits().habit(habitId) ?: return@runCatching
                    val c = g.db.habits().checkins(habitId, date).firstOrNull { it.date == date }?.count ?: 0
                    val day = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
                    newText = HabitReminders.cardText(context, h, day, c, meta.optString("key"))
                }
            }
            else -> return false
        }
        meta.put("state", "open").put("stateLabel", "").remove("undo")
        if (newText != null) {
            meta.put("text", newText)
            val c = runCatching { g.db.habits().checkins(snapshot.optLong("habitId", -1L), snapshot.optString("date")).firstOrNull()?.count ?: 0 }.getOrDefault(0)
            meta.optJSONObject("ref")?.put("count", c)
        }
        if (kind != "place") event(meta, "undo", context.getString(R.string.notification_undo), now)
        CardStore.updateMeta(context, card.id) { m ->
            m.put("state", "open").put("stateLabel", "")
            if (newText != null) m.put("text", newText)
            m.remove("undo")
            m.put("events", meta.optJSONArray("events"))
        }
        val updated = CardStore.card(context, card.id) ?: card
        return NotificationGate.repostCard(context, updated, alert = false)
    }
}
