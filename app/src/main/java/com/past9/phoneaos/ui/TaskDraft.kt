package com.past9.phoneaos.ui

import androidx.compose.runtime.saveable.listSaver
import com.past9.phoneaos.data.DEFAULT_RING_MS
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderConfig
import com.past9.phoneaos.triggers.ReminderEscalation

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
) {
    /** True when the draft can be written: a title, and no reminder without the time that makes it ring. */
    val canCommit: Boolean get() = title.isNotBlank() && (reminder == ReminderEscalation.OFF || dueAt != null)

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
        updatedAt = now,
    )

    /** A new row carrying every field the creation sheet offered, inserted in one call. */
    fun toNewRow(now: Long = System.currentTimeMillis()): TaskRow = TaskRow(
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
        createdAt = now,
        updatedAt = now,
    )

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
        )

        /** Keeps an open draft — and its exact instant — across rotation and the app going to the background. */
        val Saver = listSaver<TaskDraft, Any?>(
            save = { d ->
                listOf(d.title, d.notes, d.dueAt, d.reminder, d.reminderSound, d.reminderMaxTries,
                    d.reminderRepeatMin, d.reminderRingMs, d.urgent, d.estimateMin, d.difficulty, d.prereq)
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
                )
            },
        )
    }
}
