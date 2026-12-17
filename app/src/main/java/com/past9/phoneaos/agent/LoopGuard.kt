package com.past9.phoneaos.agent

/**
 * Stops self-triggered loops: a bot action caused by the bot's own action within the last hour, or
 * more than 3 automatic bot runs inside a 10-minute window.
 */
object LoopGuard {
    const val SELF_WINDOW_MS = 60 * 60_000L
    const val RUN_WINDOW_MS = 10 * 60_000L
    const val MAX_RUNS = 3

    data class Run(val at: Long, val selfCaused: Boolean = false)

    fun shouldSuppress(runs: List<Run>, now: Long, currentSelfCaused: Boolean = false): Boolean {
        if (currentSelfCaused && runs.any { it.selfCaused && now - it.at in 0..SELF_WINDOW_MS }) return true
        val recent = runs.filter { now - it.at in 0..RUN_WINDOW_MS }
        return recent.size >= MAX_RUNS
    }
}
