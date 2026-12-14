package com.past9.phoneaos.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Crashes

/**
 * Types a reply into the agent from the notification shade, without opening the app. The system fills the text into
 * the [AndroidPhone.EXTRA_REPLY] result; a blank reply only clears the notification.
 */
class ReplyReceiver : BroadcastReceiver() {
    companion object {
        /** Where a reply goes; a test replaces this to see the exact text without building the whole app graph. */
        internal var deliver: (Context, String) -> Unit = { app, text -> App.graph(app).runtime.send(text) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                val text = textOf(intent).orEmpty().trim()
                NotificationManagerCompat.from(app).cancel(intent.getIntExtra("nid", AndroidPhone.NID_REPLY))
                AndroidPhone.clearReply(app)
                if (text.isNotEmpty()) runCatching { deliver(app, text) }
                    .onFailure { Crashes.record(app, "reply: ${it.message}", it) }
            } finally { pending?.finish() }
        }.start()
    }

    internal fun textOf(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(AndroidPhone.EXTRA_REPLY)?.toString()
}
