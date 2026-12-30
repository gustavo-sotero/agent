package com.past9.phoneaos.agent

import android.content.Context
import android.util.Log

/**
 * B6/B-G7: foreground-only idle incremental compaction. One attempt per last-user-message window, marked before
 * the model call; failure leaves story and turns untouched and is not retried in the same window.
 */
object IdleCompaction {
    private const val TAG = "IdleCompaction"
    const val IDLE_MS = 2L * 60 * 60 * 1_000

    suspend fun maybeCompact(runtime: AgentRuntime, context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val settings = runtime.settings
        if (!settings.uxHelpers()) return false
        val last = runCatching { runtime.db.chat().latestUserItem() }.getOrNull() ?: return false
        if (now - last.createdAt < IDLE_MS) return false
        if (settings.idleCompactSeenUserId() == last.id) return false
        if (!runtime.hasConfiguredProvider()) return false
        if (!runtime.isIdleForBackgroundWork()) return false
        val turns = runCatching { runtime.db.chat().turnCount("main") }.getOrDefault(0)
        if (turns <= 0) return false
        // Mark the attempt BEFORE the call: one try per window even if the provider fails.
        settings.setIdleCompactSeenUserId(last.id)
        settings.setIdleCompactAttemptAt(now)
        val story = settings.extra("story").orEmpty().take(2000)
        val talk = runCatching { runtime.db.chat().recentTalk(20) }.getOrDefault(emptyList())
            .joinToString("\n") { "${it.kind}: ${it.text.take(300)}" }
        val prompt = "Summarise where things stand for the user in at most 3500 characters, first person, short. " +
            "Keep facts, decisions and open threads; no tools.\n\nCurrent story:\n$story\n\nRecent messages:\n$talk"
        val out = runCatching { runtime.quietRun(prompt, withMemoryTools = false) }.getOrNull()
        if (out.isNullOrBlank()) return false
        settings.setExtra("story", out.trim().take(3500))
        runtime.compact()
        Log.d(TAG, "idle compaction done for user item ${last.id}")
        return true
    }
}
