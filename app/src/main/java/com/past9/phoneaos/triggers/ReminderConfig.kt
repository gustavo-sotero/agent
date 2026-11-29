package com.past9.phoneaos.triggers

import com.past9.phoneaos.data.DEFAULT_RING_MS
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow

/**
 * The reminder settings a sheet edits, shared by tasks and routines.
 *
 * Tasks and routines store the same six values under the same column names; this is the shape the reminder row
 * and its sheets take in, so neither has to know whether it is editing a task or a routine.
 */
data class ReminderConfig(
    /** gentle | normal | insistent | none */
    val reminder: String = ReminderEscalation.OFF,
    /** default | soft | alarm; null keeps the intensity's own sound. */
    val reminderSound: String? = null,
    val reminderMaxTries: Int? = null,
    val reminderRepeatMin: Int? = null,
    val reminderRingMs: Int = DEFAULT_RING_MS,
    val urgent: Boolean = false,
) {
    /** What these values will really do, through the same rule the engine runs. */
    val rule: ReminderEscalation.Rule
        get() = ReminderEscalation.rule(reminder, reminderSound, reminderRepeatMin, reminderMaxTries, urgent, reminderRingMs)

    /** True when a reminder is asked for at all; a routine with none keeps its plain notification. */
    val on: Boolean get() = reminder != ReminderEscalation.OFF

    companion object {
        fun of(t: TriggerRow) = ReminderConfig(t.reminder, t.reminderSound, t.reminderMaxTries, t.reminderRepeatMin, t.reminderRingMs, t.urgent)
        fun of(row: TaskRow) = ReminderConfig(row.reminder, row.reminderSound, row.reminderMaxTries, row.reminderRepeatMin, row.reminderRingMs, row.urgent)
    }
}
