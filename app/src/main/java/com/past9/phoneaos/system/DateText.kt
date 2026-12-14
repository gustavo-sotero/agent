package com.past9.phoneaos.system

import android.content.Context
import android.text.format.DateFormat
import com.past9.phoneaos.R
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Every date and time the user reads, in the app's own language.
 *
 * The process default locale is the phone's language on Android 13+, not the language chosen for the app, so
 * [Locale.getDefault] is never used here. The context's first configured locale carries the app language and the
 * platform's CLDR data supplies the field order, month names and digits. Stored clocks, ISO dates, day keys and
 * agent-facing text stay in [TimeText] and are deliberately not touched.
 */
object DateText {
    private val formats = HashMap<String, SimpleDateFormat>()

    fun shortDate(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "d MMM", at, zone)

    fun mediumDate(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "d MMM yyyy", at, zone)

    fun dateTime(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        mediumDate(context, at, zone) + ", " + time(context, at, zone)

    fun time(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateFormat.getTimeFormat(context).apply { timeZone = java.util.TimeZone.getTimeZone(zone) }.format(Date(at))

    /** A clock face on its own, honouring the reader's 12/24-hour setting. */
    fun timeOfDay(context: Context, time: java.time.LocalTime): String =
        time(
            context,
            time.atDate(java.time.LocalDate.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )

    /** A clock face with seconds, in the order and 12/24-hour style the platform chose for the app's language. */
    fun timeSeconds(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, if (DateFormat.is24HourFormat(context)) "Hms" else "hms", at, zone)

    fun monthTitle(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "LLLL yyyy", at, zone)

    fun weekday(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "EEEE", at, zone)

    /** Friday, 5 December: the weekday and the month name, in the order the app's language reads. */
    fun longDate(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "EEEEdMMMM", at, zone)

    fun weekdayShort(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "EEE", at, zone)

    fun weekdayNarrow(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        format(context, "EEEEE", at, zone)

    /** Today and yesterday by name; every other day in the medium date. */
    fun dayHeading(
        context: Context,
        at: Long,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (day) {
            today -> context.getString(R.string.date_today)
            today.minusDays(1) -> context.getString(R.string.date_yesterday)
            else -> mediumDate(context, at, zone)
        }
    }

    internal fun pattern(context: Context, skeleton: String): String =
        applyFallback(skeleton, runCatching { DateFormat.getBestDateTimePattern(locale(context), skeleton) }.getOrNull())

    /** [raw] as the platform resolved it, or the ASCII pattern for [skeleton] when it resolved nothing usable. */
    internal fun applyFallback(skeleton: String, raw: String?): String {
        val pattern = raw?.takeIf { it.isNotBlank() } ?: fallbackPattern(skeleton) ?: "d MMM yyyy"
        // ICU spells a standalone weekday "c"; java.text.SimpleDateFormat only knows "E".
        return pattern.replace('c', 'E').replace('C', 'E')
    }

    /** The ASCII pattern registered for [skeleton], or null when this layer never asks for it. */
    internal fun fallbackPattern(skeleton: String): String? = FALLBACKS[skeleton]

    /** ASCII patterns for the skeletons this layer uses, for the rare platform that cannot resolve one. */
    private val FALLBACKS = mapOf(
        "d MMM" to "d MMM",
        "d MMM yyyy" to "d MMM yyyy",
        "LLLL yyyy" to "MMMM yyyy",
        "EEEE" to "EEEE",
        "EEEEdMMMM" to "EEEE, d MMMM",
        "EEE" to "EEE",
        "EEEEE" to "EEEEE",
        "Hms" to "HH:mm:ss",
        "hms" to "h:mm:ss a",
    )

    private fun locale(context: Context): Locale = context.resources.configuration.locales[0]

    internal fun format(
        context: Context,
        skeleton: String,
        at: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val locale = locale(context)
        val key = locale.toLanguageTag() + "|" + skeleton + "|" + zone.id
        // UI-thread use only in practice; the lock also makes a background caller harmless.
        val formatter = synchronized(formats) {
            formats.getOrPut(key) {
                SimpleDateFormat(pattern(context, skeleton), locale).apply {
                    timeZone = java.util.TimeZone.getTimeZone(zone)
                }
            }
        }
        return synchronized(formatter) { formatter.format(Date(at)) }
    }
}
