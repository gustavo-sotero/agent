package com.past9.phoneaos.agent

import android.content.Context
import android.util.Log
import com.past9.phoneaos.R
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject

/**
 * A visible notice in the chat when the model's transcript is folded into the running story (compaction).
 * One marker per chain: a second compaction with no new visible message between does not add another.
 */
object CompactionMarker {
    const val TYPE = "compact_marker"
    private const val TAG = "CompactionMarker"

    /** Inserts the notice when there is no marker yet, or when a visible message arrived after the last one. */
    suspend fun recordIfNeeded(context: Context, db: AppDb, now: Long = System.currentTimeMillis()): Boolean {
        val last = runCatching { db.chat().latestCompactionMarker() }.getOrNull()
        if (last != null && runCatching { db.chat().visibleMessageCountAfter(last.id) }.getOrDefault(0) == 0) return false
        val meta = JSONObject().put("v", 1).put("type", TYPE).toString()
        val text = context.getString(R.string.chat_compacted)
        runCatching { db.chat().insert(ChatItem(kind = "notice", text = text, meta = meta, createdAt = now)) }
            .onFailure { Log.w(TAG, "marker not written: ${it::class.java.simpleName}") }
            .getOrThrow()
        return true
    }
}
