package com.past9.phoneaos.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.agent.Crashes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Non-exported receiver for tray card actions; validates extras against the stored card before any mutation. */
class CardActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NotificationGate.ACTION_CARD) return
        val cardId = when (val raw = intent.extras?.get(NotificationGate.EXTRA_CARD_ID)) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> -1L
        }
        val actionId = intent.getStringExtra(NotificationGate.EXTRA_ACTION_ID) ?: return
        if (actionId.isBlank()) return
        val nid = intent.getIntExtra(NotificationGate.EXTRA_NOTIFICATION_ID, 0)
        if (cardId <= 0L) {
            runCatching { NotificationManagerCompat.from(context).cancel(nid) }
            return
        }
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (CardActions.performResult(app, cardId, actionId)) {
                    CardActions.PerformResult.MISSING_CARD -> runCatching { NotificationManagerCompat.from(app).cancel(nid) }
                    CardActions.PerformResult.HANDLED,
                    CardActions.PerformResult.UNKNOWN_ACTION,
                    CardActions.PerformResult.FAILED -> Unit
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                Crashes.record(app, "card receiver: ${t::class.java.simpleName} ${t.message}", t)
            } finally {
                pending.finish()
            }
        }
    }
}
