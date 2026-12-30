package com.past9.phoneaos.notify

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** B-D6: at most 6 recent notification/action events from the last 24 h, formatted for the agent prompt. */
object CardEvents {
    private const val DAY_MS = 24L * 60 * 60 * 1_000
    const val MAX = 6

    suspend fun recent(context: Context, now: Long = System.currentTimeMillis()): List<String> {
        val since = now - DAY_MS
        val cards = runCatching { CardStore.visibleDb(context).chat().notificationCards() }.getOrDefault(emptyList())
        data class Ev(val at: Long, val text: String)
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val events = mutableListOf<Ev>()
        for (card in cards) {
            val meta = runCatching { JSONObject(card.meta) }.getOrNull() ?: continue
            val arr = meta.optJSONArray("events") ?: continue
            val title = meta.optString("title").take(60)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val at = o.optLong("at", 0L)
                if (at < since || at > now + 60_000L) continue
                val label = o.optString("label")
                if (label.isBlank()) continue
                val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(fmt)
                events += Ev(at, "$time $title: $label")
            }
        }
        return events.sortedByDescending { it.at }.take(MAX).map { it.text }
    }
}
