package com.past9.phoneaos.ui

import androidx.compose.runtime.saveable.listSaver
import com.past9.phoneaos.data.DEFAULT_RING_MS
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tasks.RepeatRule
import com.past9.phoneaos.triggers.ReminderConfig
import com.past9.phoneaos.triggers.ReminderEscalation
import org.json.JSONObject

/**
 * Everything the task sheets edit, held once and saved once.
 *
 * The old shape kept a chip id and re-derived the instant on every read, so a 14:00 reminder could come back as 09:00
 * and a reminder chip wrote through before Save. Here [dueAt] is the exact instant the person chose: a shortcut may
 * write one, but nothing re-derives it, and nothing leaves the sheet except through [applyTo] or [toNewRow].
 */
data class TaskDraft(
    val title: String = "",
    val notes: String = "",
    /** The exact epoch millis chosen through the date and time sheet; null = no date. */
    val dueAt: Long? = null,
    val reminder: String = ReminderEscalation.OFF,
    val reminderSound: String? = null,
    val reminderMaxTries: Int? = null,
    val reminderRepeatMin: Int? = null,
    val reminderRingMs: Int = DEFAULT_RING_MS,
    val urgent: Boolean = false,
    val estimateMin: Int? = null,
    val difficulty: String? = null,
    val prereq: String = "",
    /** high | normal | low */
    val priority: String = "normal",
    /** When the person plans to work on it; null = unscheduled. */
    val scheduledAt: Long? = null,
    /** none | daily | every:N | monthly:D | weekdays; needs a date to be saved. */
    val repeatRule: String = "none",
) {
    /** The rule as the engine reads it, so an unknown value is simply "does not repeat". */
    val repeat: RepeatRule get() = RepeatRule.parse(repeatRule)

    /** True when the draft can be written: a title, a time for any reminder, and a date for any repeat. */
    val canCommit: Boolean
        get() = title.isNotBlank() &&
            (reminder == ReminderEscalation.OFF || dueAt != null) &&
            (repeat == RepeatRule.None || dueAt != null)

    /** The reminder values as the shared row and sheets take them. */
    fun reminderConfig() = ReminderConfig(reminder, reminderSound, reminderMaxTries, reminderRepeatMin, reminderRingMs, urgent)

    /** Writes back the values the shared reminder sheets changed, leaving every other field alone. */
    fun withReminder(c: ReminderConfig) = copy(
        reminder = c.reminder,
        reminderSound = c.reminderSound,
        reminderMaxTries = c.reminderMaxTries,
        reminderRepeatMin = c.reminderRepeatMin,
        reminderRingMs = c.reminderRingMs,
        urgent = c.urgent,
    )

    /** The edited row, one full row at a time: fields the sheet does not show keep their stored value. */
    fun applyTo(row: TaskRow, now: Long = System.currentTimeMillis()): TaskRow = row.copy(
        title = title.trim(),
        notes = notes.trim(),
        dueAt = dueAt,
        reminder = reminder,
        reminderSound = reminderSound,
        reminderMaxTries = reminderMaxTries,
        reminderRepeatMin = reminderRepeatMin,
        reminderRingMs = reminderRingMs.coerceIn(1, ReminderEscalation.RING_CAP),
        urgent = urgent,
        estimateMin = estimateMin?.coerceIn(ESTIMATE_MIN, ESTIMATE_MAX),
        difficulty = difficulty,
        prereq = prereq.trim(),
        priority = priority,
        scheduledAt = scheduledAt,
        repeatRule = repeat.encode(),
        updatedAt = now,
    )

    /** A new row carrying every field the creation sheet offered, inserted in one call. */
    fun toNewRow(now: Long = System.currentTimeMillis(), source: String = "you", sourceRef: String = ""): TaskRow = TaskRow(
        title = title.trim(),
        notes = notes.trim(),
        owner = "user",
        status = "todo",
        dueAt = dueAt,
        reminder = reminder,
        reminderSound = reminderSound,
        reminderMaxTries = reminderMaxTries,
        reminderRepeatMin = reminderRepeatMin,
        reminderRingMs = reminderRingMs.coerceIn(1, ReminderEscalation.RING_CAP),
        urgent = urgent,
        estimateMin = estimateMin?.coerceIn(ESTIMATE_MIN, ESTIMATE_MAX),
        difficulty = difficulty,
        prereq = prereq.trim(),
        priority = priority,
        scheduledAt = scheduledAt,
        repeatRule = repeat.encode(),
        source = source,
        sourceRef = sourceRef,
        createdAt = now,
        updatedAt = now,
    )

    /** The draft as one JSON object, for [DraftStore]: a sheet closed by accident still holds what was typed. */
    fun toJson(): String = JSONObject()
        .put("title", title)
        .put("notes", notes)
        .put("dueAt", dueAt ?: JSONObject.NULL)
        .put("reminder", reminder)
        .put("reminderSound", reminderSound ?: JSONObject.NULL)
        .put("reminderMaxTries", reminderMaxTries ?: JSONObject.NULL)
        .put("reminderRepeatMin", reminderRepeatMin ?: JSONObject.NULL)
        .put("reminderRingMs", reminderRingMs)
        .put("urgent", urgent)
        .put("estimateMin", estimateMin ?: JSONObject.NULL)
        .put("difficulty", difficulty ?: JSONObject.NULL)
        .put("prereq", prereq)
        .put("priority", priority)
        .put("scheduledAt", scheduledAt ?: JSONObject.NULL)
        .put("repeatRule", repeat.encode())
        .toString()

    companion object {
        fun from(row: TaskRow) = TaskDraft(
            title = row.title,
            notes = row.notes,
            dueAt = row.dueAt,
            reminder = row.reminder,
            reminderSound = row.reminderSound,
            reminderMaxTries = row.reminderMaxTries,
            reminderRepeatMin = row.reminderRepeatMin,
            reminderRingMs = row.reminderRingMs,
            urgent = row.urgent,
            estimateMin = row.estimateMin,
            difficulty = row.difficulty,
            prereq = row.prereq,
            priority = row.priority,
            scheduledAt = row.scheduledAt,
            repeatRule = RepeatRule.parse(row.repeatRule).encode(),
        )

        /** The inverse of [toJson]; anything unreadable is an empty draft, never a crash on reopen. */
        fun fromJson(raw: String?): TaskDraft? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(raw)
                TaskDraft(
                    title = o.optString("title"),
                    notes = o.optString("notes"),
                    dueAt = o.longOrNull("dueAt"),
                    reminder = o.optString("reminder").ifBlank { ReminderEscalation.OFF },
                    reminderSound = o.stringOrNull("reminderSound"),
                    reminderMaxTries = o.intOrNull("reminderMaxTries"),
                    reminderRepeatMin = o.intOrNull("reminderRepeatMin"),
                    reminderRingMs = if (o.has("reminderRingMs")) o.optInt("reminderRingMs", DEFAULT_RING_MS) else DEFAULT_RING_MS,
                    urgent = o.optBoolean("urgent"),
                    estimateMin = o.intOrNull("estimateMin"),
                    difficulty = o.stringOrNull("difficulty"),
                    prereq = o.optString("prereq"),
                    priority = o.optString("priority").ifBlank { "normal" },
                    scheduledAt = o.longOrNull("scheduledAt"),
                    repeatRule = RepeatRule.parse(o.optString("repeatRule")).encode(),
                )
            }.getOrNull()
        }

        /** Keeps an open draft — and its exact instant — across rotation and the app going to the background. */
        val Saver = listSaver<TaskDraft, Any?>(
            save = { d ->
                listOf(d.title, d.notes, d.dueAt, d.reminder, d.reminderSound, d.reminderMaxTries,
                    d.reminderRepeatMin, d.reminderRingMs, d.urgent, d.estimateMin, d.difficulty, d.prereq,
                    d.priority, d.scheduledAt, d.repeatRule)
            },
            restore = { v ->
                TaskDraft(
                    title = v[0] as String,
                    notes = v[1] as String,
                    dueAt = v[2] as? Long,
                    reminder = v[3] as String,
                    reminderSound = v[4] as? String,
                    reminderMaxTries = v[5] as? Int,
                    reminderRepeatMin = v[6] as? Int,
                    reminderRingMs = v[7] as Int,
                    urgent = v[8] as Boolean,
                    estimateMin = v[9] as? Int,
                    difficulty = v[10] as? String,
                    prereq = v[11] as String,
                    priority = v[12] as String,
                    scheduledAt = v[13] as? Long,
                    repeatRule = v[14] as String,
                )
            },
        )
    }
}

private fun JSONObject.stringOrNull(name: String): String? =
    if (!has(name) || isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

private fun JSONObject.longOrNull(name: String): Long? = if (!has(name) || isNull(name)) null else optLong(name)

private fun JSONObject.intOrNull(name: String): Int? = if (!has(name) || isNull(name)) null else optInt(name)
