package com.past9.phoneaos.triggers

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The wake-ups a person sets themselves in Settings, on the same exact-alarm registry the agent's follow-ups use
 * (W3: no new permission, no new scheduler). Every one is a single moment: one look, no retry ladder, non-urgent so the
 * person's own quiet hours apply, and at most [MAX_ACTIVE] open at once. Pure, so every bound is tested on the JVM.
 */
object LocalWakes {
    /** Where a wake the person made names itself: the tools' source stays "agent", the calendar's "calendar". */
    const val SOURCE = "you"
    const val MAX_ACTIVE = 24
    /** A check that finds nothing may not look again sooner than this (the same floor the tool enforces). */
    const val MIN_RETRY_MIN = 15
    const val MAX_TRIES = 1
    /** The default quiet hours a local wake follows unless the user changed theirs: 23:00 to 07:00. */
    val QUIET = QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0))

    /** What the editor holds before it is saved. [at] is a moment on this phone's clock. */
    data class Draft(
        val reason: String = "",
        val at: Long = 0,
        /** What to do when it rings; empty means "tell the person, in one line, why they asked". */
        val job: String = "",
        val retryMinutes: Int = MIN_RETRY_MIN,
        val urgent: Boolean = false,
    )

    /** The wakes the person set (not the agent's follow-ups nor the calendar's marks). */
    fun mine(all: List<Wake>): List<Wake> = all.filter { it.source == SOURCE }.sortedBy { it.at }

    /** Why a draft cannot be set. The sheet turns it into the reader's language; the rule stays pure and testable. */
    enum class Why { NO_EXACT_ALARM, FULL, PAST_TIME, REASON, RETRY }

    /**
     * Why this wake cannot be set, or null. [active] is how many the person already has open; [exactAlarms] is whether
     * Android will fire it on time (without that, a wake on a sleeping phone can arrive hours late, so it is refused).
     */
    fun problem(draft: Draft, now: Long, active: Int, exactAlarms: Boolean): Why? = when {
        // What the phone cannot do comes first: nothing else matters until it can ring on time, or there is room.
        !exactAlarms -> Why.NO_EXACT_ALARM
        active >= MAX_ACTIVE -> Why.FULL
        draft.at < now + 1_000 -> Why.PAST_TIME
        draft.reason.isBlank() -> Why.REASON
        draft.retryMinutes in 1 until MIN_RETRY_MIN -> Why.RETRY
        else -> null
    }

    /** The pressure on the list, in words the sheet can show next to its New button. */
    fun capacity(active: Int): String = "$active of $MAX_ACTIVE wake-ups set"

    /** The row the registry keeps: one-off, non-urgent, quiet hours respected, one look. */
    fun wake(draft: Draft, now: Long): Wake = Wake(
        reason = draft.reason.trim(),
        job = draft.job.trim().ifBlank { "Tell the user it is time: ${draft.reason.trim()}. Say it in one short line." },
        at = draft.at,
        check = Check(Check.NONE),
        urgent = draft.urgent,
        retryMinutes = draft.retryMinutes.coerceAtLeast(MIN_RETRY_MIN),
        maxTries = MAX_TRIES,
        source = SOURCE,
        createdAt = now,
        since = now,
    )

    /** When it actually rings: quiet hours move a non-urgent wake to their end (07:00 by default). */
    fun ringsAt(w: Wake, quiet: QuietHours = QUIET, zone: ZoneId = ZoneId.systemDefault()): Long =
        WakePlan.effectiveAt(w, QuietState(quiet), zone)

    /** "23:15" style, for the editor's line. */
    fun clock(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(at).atZone(zone).toLocalTime().withSecond(0).withNano(0).toString()

    /** The next moment that is not inside [quiet] at or after [from] (for a default the editor offers). */
    fun nextLoud(from: ZonedDateTime, quiet: QuietHours = QUIET): ZonedDateTime = quiet.nextLoud(from)
}
