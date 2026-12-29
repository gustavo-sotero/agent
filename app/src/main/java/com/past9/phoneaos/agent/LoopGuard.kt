package com.past9.phoneaos.agent

/**
 * Stops self-triggered loops: a bot action caused by the bot's own action within the last hour, or
 * more than 3 automatic bot runs inside a 10-minute window.
 */
object LoopGuard {
    const val SELF_WINDOW_MS = 60 * 60_000L
    const val RUN_WINDOW_MS = 10 * 60_000L
    const val MAX_RUNS = 3

    /** Structural trigger origins that can be produced by an agent action (never matched by free-form wording). */
    val SELF_ORIGINS = setOf("web-notification", "notification", "server-command", "automation", "webhook")

    data class Run(val at: Long, val selfCaused: Boolean = false, val chain: String = "")

    fun shouldSuppress(runs: List<Run>, now: Long, currentSelfCaused: Boolean = false, currentChain: String = ""): Boolean {
        if (currentChain.isNotBlank() && runs.any { it.chain == currentChain && now - it.at in 0..SELF_WINDOW_MS }) return true
        // A structurally self-caused follow-up is suppressed when any bot run happened within the last hour:
        // this catches the FIRST follow-up, not only the second one.
        if (currentSelfCaused && runs.any { now - it.at in 0..SELF_WINDOW_MS }) return true
        val recent = runs.filter { now - it.at in 0..RUN_WINDOW_MS }
        return recent.size >= MAX_RUNS
    }

    private val activeChains = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val localChain = ThreadLocal<String?>()

    /** Chain token of the running automatic routine, when one is active (events triggered now are follow-ups). */
    fun currentChain(): String = localChain.get() ?: activeChains.singleOrNull().orEmpty()

    suspend fun <T> withChain(token: String, block: suspend () -> T): T {
        val previous = localChain.get()
        localChain.set(token)
        activeChains += token
        try { return block() } finally {
            activeChains -= token
            if (previous == null) localChain.remove() else localChain.set(previous)
        }
    }

    suspend fun <T> withOptionalChain(token: String, block: suspend () -> T): T =
        if (token.isBlank()) block() else withChain(token, block)
}
