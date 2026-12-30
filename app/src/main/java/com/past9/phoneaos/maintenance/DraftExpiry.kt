package com.past9.phoneaos.maintenance

import java.io.File

/** B6: deletes only stale `.txt` drafts (older than 7 days) from the drafts folder; nothing else is touched. */
object DraftExpiry {
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1_000
    fun pruneOldDrafts(dir: File, now: Long = System.currentTimeMillis()): Int {
        if (!dir.isDirectory) return 0
        var removed = 0
        for (f in dir.listFiles().orEmpty()) {
            if (!f.isFile || !f.name.endsWith(".txt")) continue
            if (now - f.lastModified() > MAX_AGE_MS) {
                if (runCatching { f.delete() }.getOrDefault(false)) removed++
            }
        }
        return removed
    }
}
