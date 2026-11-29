package com.past9.phoneaos.inbox

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.NotificationRow

/**
 * The only door into the inbox: the allowlist the user chose, the mute list, and a reference that
 * makes the same notification land once. Retention is enforced here because every pass can prune.
 */
object InboxCollect {
    suspend fun ingest(context: Context, rows: List<NotificationRow>): Int {
        if (rows.isEmpty()) return 0
        val g = App.graph(context)
        val db = g.db
        val allowed = g.settings.state.value.notifApps
        val muted = g.settings.inboxMuted()
        val now = System.currentTimeMillis()
        var added = 0
        for (n in rows) {
            if (n.pkg !in allowed) continue
            if (InboxRules.decide(n, muted) is InboxVerdict.Drop) continue
            val ref = InboxRules.ref(n)
            if (db.inbox().byRef("notification", ref) != null) continue
            db.inbox().upsert(
                InboxItemRow(
                    source = "notification",
                    sourceRef = ref,
                    app = n.app,
                    title = n.title,
                    body = n.text,
                    receivedAt = n.postedAt,
                    createdAt = now,
                )
            )
            added++
        }
        val days = g.settings.inboxRetentionDays().coerceAtLeast(1)
        db.inbox().prune(now - days * 86_400_000L)
        return added
    }
}
