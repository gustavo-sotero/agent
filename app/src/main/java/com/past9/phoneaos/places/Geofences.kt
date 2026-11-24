package com.past9.phoneaos.places

import android.content.Context
import android.util.Log

/** Geofenced reminders. Phase I only wires the alarm branch; Phase X fills registration and handling. */
object Geofences {
    suspend fun repost(context: Context, triggerId: Long) {
        Log.i("Geofences", "repost trigger=$triggerId")
    }

    fun sync(context: Context): Int {
        Log.i("Geofences", "sync")
        return 0
    }
}
