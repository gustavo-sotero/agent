package com.past9.phoneaos.agent

import org.json.JSONObject

/** One tap recorded on one button: which state it reached and when. */
data class ActState(val state: String, val at: Long)

/** A tap whose durable write failed: the screen drops its local latch and the button invites the tap again. */
data class TapRefusal(val itemId: Long, val key: String, val seq: Long)

/**
 * The tap state of a button the agent drew. A card button acts in the user's name, so a tap is data: it is
 * written into the item's `meta` JSON (no schema change) the moment it happens, and read back on every reopen.
 * Identity is the pair (render path inside the block, the label the user reads): the path is stable for the same
 * source string, and the label survives a prompt edit, while the pair keeps two identical buttons in different
 * rows apart. Pure, no Android, so the rule is pinned by a fast JVM test.
 */
object ChatAct {
    const val SENDING = "sending"
    const val SENT = "sent"
    const val FAILED = "failed"

    /**
     * Taps older than this are not `sending` any more: the turn's own ceiling (`TurnWatchdog.ceilingMs` and
     * `AgentLoop`'s 45 min) plus slack, so a turn that is still legitimately running never re-enables its button.
     */
    const val STALE_SENDING_MS = 50 * 60_000L

    /** The JSON key holding every recorded tap of one item. */
    private const val ACTED = "acted"

    fun key(path: String, label: String): String = "$path:${label.trim()}"

    /** The recorded state for [key], or null when the button has never been tapped (or the meta is unusable). */
    fun state(meta: String, key: String): ActState? {
        val acted = objectOf(meta)?.optJSONObject(ACTED) ?: return null
        val entry = acted.optJSONObject(key) ?: return null
        val s = entry.optString("s")
        if (s.isEmpty()) return null
        return ActState(s, entry.optLong("at", 0L))
    }

    /** The state to draw at [now]: `sending` older than [STALE_SENDING_MS] reads as `failed` (a crash mid-turn never leaves a dead button). */
    fun effective(state: ActState?, now: Long): String? {
        val s = state?.state ?: return null
        return if (s == SENDING && now - state.at > STALE_SENDING_MS) FAILED else s
    }

    /** [meta] with [key] set to [state] at [at]; every other key is preserved. */
    fun mark(meta: String, key: String, state: String, at: Long): String {
        val root = objectOf(meta) ?: JSONObject()
        mark(root, key, state, at)
        return root.toString()
    }

    /** The same write on a meta object already parsed by the caller (the runtime's single-writer `setMeta`). */
    fun mark(meta: JSONObject, key: String, state: String, at: Long) {
        val acted = meta.optJSONObject(ACTED) ?: JSONObject().also { meta.put(ACTED, it) }
        acted.put(key, JSONObject().put("s", state).put("at", at))
    }

    /** The raw label a `choice` row stores; the "You chose:" prefix is a resource added at render. */
    fun choiceText(label: String): String = label.trim()

    private val nextRefusal = java.util.concurrent.atomic.AtomicLong(0)
    private val _refusals = kotlinx.coroutines.flow.MutableStateFlow<TapRefusal?>(null)

    /** The newest tap whose write failed, while this process lives; a screen with a local latch listens and releases it. */
    val refusals: kotlinx.coroutines.flow.StateFlow<TapRefusal?> = _refusals

    fun refused(itemId: Long, key: String) {
        _refusals.value = TapRefusal(itemId, key, nextRefusal.incrementAndGet())
    }

    private fun objectOf(meta: String): JSONObject? =
        if (meta.isBlank()) null else runCatching { JSONObject(meta) }.getOrNull()
}
