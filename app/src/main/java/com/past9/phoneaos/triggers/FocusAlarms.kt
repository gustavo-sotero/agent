package com.past9.phoneaos.triggers

import android.content.Context
import android.util.Log

/** Focus session alarms and reboot handling. Phase I only wires the alarm branch; Phase VI fills it. */
object FocusAlarms {
    suspend fun fire(context: Context, sessionId: Long) {
        Log.i("FocusAlarms", "fire session=$sessionId")
    }

    suspend fun rearm(context: Context) {
        Log.i("FocusAlarms", "rearm")
    }
}
