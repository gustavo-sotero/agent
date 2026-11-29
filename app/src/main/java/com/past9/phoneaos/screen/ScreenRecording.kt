package com.past9.phoneaos.screen

/**
 * What a recording keeps, chosen before it starts (W2): the app, how sharp the pictures are, and how long it may run.
 * The caps themselves do not move (W1): 150 MiB, 40 runs, 400 pictures, 600 steps. These choices sit inside them.
 */
object ScreenRecording {
    const val SMALL = "small"
    const val BALANCED = "balanced"
    const val SHARP = "sharp"
    val QUALITIES = listOf(SMALL, BALANCED, SHARP)
    /** How long a recording may run, in minutes: a longer job is still run, but its pictures stop here. */
    val DURATIONS = listOf(5, 15, 30)
    const val DEFAULT_MINUTES = 15

    /** JPEG quality and the width the picture is scaled to, per choice. */
    fun jpeg(quality: String): Int = when (quality) {
        SMALL -> 50
        SHARP -> 88
        else -> 72
    }
    fun width(quality: String): Int = when (quality) {
        SMALL -> 480
        SHARP -> 720
        else -> 540
    }

    /** A stored choice, forgiving of anything older or hand-edited. */
    fun quality(text: String?): String = text?.trim()?.lowercase()?.takeIf { it in QUALITIES } ?: BALANCED
    fun minutes(text: String?): Int = text?.trim()?.toIntOrNull()?.takeIf { it in DURATIONS } ?: DEFAULT_MINUTES

    /** The saved extra values, one per choice. */
    fun stored(q: String, min: Int): Pair<String, String> = quality(q) to (if (min in DURATIONS) min else DEFAULT_MINUTES).toString()

    /** Why a recording cannot start. The sheet turns it into the reader's language. */
    enum class Why { NO_SPACE, FULL }

    /**
     * Why this recording cannot start as chosen, or null. The caps are not raised: a recording that would pass one is
     * refused here, before anything is opened, with what to do about it.
     */
    fun problem(usage: RunUsage?, freeBytes: Long, needed: Long = 8L * 1024 * 1024): Why? = when {
        freeBytes in 1 until needed -> Why.NO_SPACE
        usage != null && usage.runs >= ScreenRuns.MAX_RUNS -> Why.FULL
        else -> null
    }

    /** The recording stopped keeping pictures because its chosen length ran out: said once, at the point it happens. */
    fun durationNotice(minutes: Int): String = "The recording reached its $minutes-minute limit, so no more pictures were kept. The job itself carried on."
}
