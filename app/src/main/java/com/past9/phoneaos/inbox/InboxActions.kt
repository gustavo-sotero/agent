package com.past9.phoneaos.inbox

import android.content.Context
import android.util.Log
import com.past9.phoneaos.data.AppDb

/** Inbox actions. Phase I only wires the snooze alarm branch; Phase VIII fills the class. */
class InboxActions(private val context: Context, private val db: AppDb) {
    companion object {
        suspend fun unsnooze(context: Context, itemId: Long) {
            Log.i("InboxActions", "unsnooze item=$itemId")
        }
    }
}
