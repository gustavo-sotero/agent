package com.past9.phoneaos.agent

/** Why a turn was stopped. */
enum class Stall { NO_PROGRESS, TOO_LONG, REPEATED, PAUSED }

/** A turn failure that is not a cancellation: the loop got stuck, and the turn has to end visibly. */
class TurnStalled(
    val stall: Stall,
    /** Human, English, already specific: "no progress for 4 min", "ran longer than 45 min". */
    val detail: String,
    /** How long the turn had run when the watchdog tripped; 0 when unknown (a subscription ceiling). */
    val elapsedMs: Long = 0,
) : RuntimeException(detail)

/**
 * The clock of one turn. Progress is an explicit pulse; time spent waiting for the user does not count, and the
 * ceiling is extended by exactly the paused time so a question does not eat the turn's budget.
 */
class TurnWatchdog(
    val stallMs: Long = 4 * 60_000,
    val ceilingMs: Long = 45 * 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var startedAt = 0L
    private var lastProgress = 0L
    private var pausedAt: Long? = null

    fun start(now: Long = clock()) {
        startedAt = now
        lastProgress = now
        pausedAt = null
    }

    fun pulse(now: Long = clock()) {
        lastProgress = now
    }

    fun pause(now: Long = clock()) {
        if (pausedAt == null) pausedAt = now
    }

    fun resume(now: Long = clock()) {
        val paused = pausedAt ?: return
        val delta = (now - paused).coerceAtLeast(0)
        startedAt += delta
        lastProgress += delta
        pausedAt = null
    }

    /** NO_PROGRESS or TOO_LONG; the ceiling is checked first. Null while waiting for the user. */
    fun stall(now: Long = clock()): Stall? {
        if (pausedAt != null) return null
        if (now - startedAt >= ceilingMs) return Stall.TOO_LONG
        if (now - lastProgress >= stallMs) return Stall.NO_PROGRESS
        return null
    }

    fun startedAt(): Long = startedAt

    fun elapsed(now: Long = clock()): Long = now - startedAt
}
