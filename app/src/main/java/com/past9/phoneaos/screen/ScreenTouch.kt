package com.past9.phoneaos.screen

/**
 * How a finger on the preview becomes RPC calls to the hidden display. A screen refreshes about sixty times a second,
 * and the display must not be flooded with moves the app has already passed: moves are coalesced to at most one per
 * [MIN_MOVE_GAP_MS], while the press and the release always go through (a dropped DOWN or UP is a lost tap).
 *
 * MotionEvent's action numbers are used as they are (0 down, 1 up, 2 move); this object stays pure so the rule is tested
 * on the JVM, and the same object is used by the session and by the sheet that feeds it.
 */
object ScreenTouch {
    const val DOWN = 0
    const val UP = 1
    const val MOVE = 2
    /** About one display frame: a second move inside it carries nothing new. */
    const val MIN_MOVE_GAP_MS = 16L

    /** Whether this event is worth an RPC now. [lastSentMs] is when the last move was sent (0: none yet). */
    fun worthSending(action: Int, nowMs: Long, lastSentMs: Long): Boolean =
        action != MOVE || lastSentMs <= 0L || nowMs - lastSentMs >= MIN_MOVE_GAP_MS
}
