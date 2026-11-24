package com.past9.phoneaos.triggers

import android.content.Context
import android.util.Log

/** Habit reminders. Phase I only wires the alarm branch; Phase IX fills the scheduling. */
object HabitReminders {
    suspend fun fire(context: Context, habitId: Long, at: Long) {
        Log.i("HabitReminders", "fire habit=$habitId at=$at")
    }

    suspend fun syncAll(context: Context, force: Boolean = false) {
        Log.i("HabitReminders", "sync force=$force")
    }
}
