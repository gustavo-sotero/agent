package com.past9.phoneaos.system

import java.time.LocalTime
import java.util.Locale

/**
 * Wall-clock text that is stored or parsed, kept ASCII whatever the phone's language is.
 *
 * A phone set to Arabic or Persian formats `%02d` with its own digits, so a habit saved at eight would be stored as
 * "٠٨:٠٠" and rejected by [java.time.LocalTime.parse] and the routine parser on the next read. Everything that writes
 * a clock the app later parses goes through here. Display-only text may use it too, for the same digits everywhere.
 */
object TimeText {
    fun clock(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    fun clock(time: LocalTime): String = clock(time.hour, time.minute)

    /** A stored window or work-hours range, both ends through [clock]. */
    fun range(start: LocalTime, end: LocalTime): String = clock(start) + "-" + clock(end)
}
