package com.past9.phoneaos.data

import android.content.Context
import android.util.Log

/**
 * Deletes chat rows older than the retention window, never the kinds a feature still needs.
 *
 * The conversation table grows forever otherwise: the UI would keep observing every row and the
 * runtime would keep materialising it for reports. Retention is a plain delete, so the Room schema
 * does not change; `0` means keep everything.
 */
object ChatRetention {
    const val DEFAULT_DAYS = 90
    private const val PREFS = "chat_retention"
    private const val LAST_PRUNE = "last_prune"
    private const val DAY_MS = 24L * 60 * 60 * 1_000

    /** The oldest instant that is still kept, or null when retention is off. */
    fun cutoff(now: Long, days: Int): Long? = if (days <= 0) null else now - days * DAY_MS

    /** Deletes old turns and items; returns how many chat items went. */
    suspend fun prune(db: AppDb, now: Long, days: Int): Int {
        val before = cutoff(now, days) ?: return 0
        val turns = db.chat().pruneTurns(before)
        val items = db.chat().pruneItems(before)
        Log.d("ChatRetention", "deleted $items items, $turns turns")
        return items
    }

    /** Runs at most once per day, so a sync loop cannot keep deleting; a failure retries tomorrow. */
    suspend fun pruneIfDue(context: Context, settings: SettingsStore, db: AppDb, now: Long = System.currentTimeMillis()) {
        val days = settings.chatRetentionDays()
        if (days <= 0) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (now - prefs.getLong(LAST_PRUNE, 0L) < DAY_MS) return
        runCatching { prune(db, now, days) }.getOrNull() ?: return
        prefs.edit().putLong(LAST_PRUNE, now).apply()
    }
}
