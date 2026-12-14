package com.past9.phoneaos

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.system.DateText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DateTextTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val zone get() = ZoneId.systemDefault()
    private val originalDefault: Locale = Locale.getDefault()
    private val originalTimeFormat: String? =
        Settings.System.getString(ctx.contentResolver, Settings.System.TIME_12_24)

    private fun context(tag: String): Context {
        val config = Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return ctx.createConfigurationContext(config)
    }

    private fun at(date: LocalDate, hour: Int = 9): Long =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @After
    fun resetTimeFormat() {
        Settings.System.putString(ctx.contentResolver, Settings.System.TIME_12_24, originalTimeFormat)
        Locale.setDefault(originalDefault)
    }

    @Test fun japaneseUsesItsOwnMonthName() {
        val text = DateText.shortDate(context("ja"), at(LocalDate.of(2026, 12, 6)))
        assertTrue(text, text.contains("月"))
    }

    @Test fun japaneseNamesItsWeekdaysAndMonths() {
        val ja = context("ja")
        val date = at(LocalDate.of(2026, 12, 6))
        val month = DateText.monthTitle(ja, date)
        assertTrue(month, month.contains("月"))
        assertTrue(month, month.contains("年"))
        assertTrue(DateText.weekday(ja, date), DateText.weekday(ja, date).contains("日"))
    }

    @Test fun arabicIsNotEnglish() {
        val ar = DateText.mediumDate(context("ar"), at(LocalDate.of(2026, 12, 6)))
        val en = DateText.mediumDate(context("en"), at(LocalDate.of(2026, 12, 6)))
        assertTrue(ar.isNotBlank())
        assertNotEquals(en, ar)
    }

    @Test fun persianIsNotEnglish() {
        val fa = DateText.mediumDate(context("fa"), at(LocalDate.of(2026, 12, 6)))
        val en = DateText.mediumDate(context("en"), at(LocalDate.of(2026, 12, 6)))
        assertTrue(fa.isNotBlank())
        assertNotEquals(en, fa)
    }

    @Test fun germanDoesNotFollowTheProcessDefault() {
        Locale.setDefault(Locale.US)
        val de = DateText.mediumDate(context("de"), at(LocalDate.of(2026, 12, 6)))
        Locale.setDefault(Locale.JAPAN)
        val still = DateText.mediumDate(context("de"), at(LocalDate.of(2026, 12, 6)))
        assertEquals(de, still)
        assertTrue(de, de.contains("2026"))
    }

    /**
     * Android has no Configuration flag for the clock style: the user's system setting is the authority, which is
     * what [android.text.format.DateFormat.is24HourFormat] reads. Both branches are exercised here.
     */
    @Test fun theTimeFollowsTheTwentyFourHourSetting() {
        Settings.System.putString(ctx.contentResolver, Settings.System.TIME_12_24, "24")
        val twentyFour = DateText.time(context("en"), at(LocalDate.of(2026, 12, 6), 13))
        assertTrue(twentyFour, twentyFour.contains("13:00"))
        assertFalse(twentyFour, twentyFour.contains("PM", ignoreCase = true))

        Settings.System.putString(ctx.contentResolver, Settings.System.TIME_12_24, "12")
        val twelve = DateText.time(context("en"), at(LocalDate.of(2026, 12, 6), 13))
        assertTrue(twelve, twelve.contains("1:00"))
        assertTrue(twelve, twelve.contains("PM", ignoreCase = true))
    }

    @Test fun secondsFollowTheSameClockSetting() {
        Settings.System.putString(ctx.contentResolver, Settings.System.TIME_12_24, "24")
        val twentyFour = DateText.timeSeconds(context("en"), at(LocalDate.of(2026, 12, 6), 13) + 4_000)
        assertTrue(twentyFour, twentyFour.contains("13:00:04"))
        Settings.System.putString(ctx.contentResolver, Settings.System.TIME_12_24, "12")
        val twelve = DateText.timeSeconds(context("en"), at(LocalDate.of(2026, 12, 6), 13) + 4_000)
        assertTrue(twelve, twelve.contains("1:00:04"))
        assertTrue(twelve, twelve.contains("PM", ignoreCase = true))
    }

    @Test fun dayHeadingNamesTodayAndYesterdayAndDatesTheRest() {
        val now = at(LocalDate.of(2026, 12, 6), 15)
        val en = context("en")
        assertEquals(en.getString(R.string.date_today), DateText.dayHeading(en, at(LocalDate.of(2026, 12, 6), 1), now))
        assertEquals(en.getString(R.string.date_yesterday), DateText.dayHeading(en, at(LocalDate.of(2026, 12, 5), 23), now))
        val older = DateText.dayHeading(en, at(LocalDate.of(2026, 12, 1)), now)
        assertTrue(older, older.contains("1") && older.contains("Dec"))
    }

    @Test fun thePartsOfADateCompose() {
        val en = context("en")
        val date = at(LocalDate.of(2026, 12, 6))
        assertEquals("December 2026", DateText.monthTitle(en, date))
        assertEquals("Sunday", DateText.weekday(en, date))
        assertEquals("Sun", DateText.weekdayShort(en, date))
        val full = DateText.dateTime(en, date)
        assertTrue(full, full.contains("Dec") && full.contains("2026") && full.contains(":"))
    }

    @Test fun anUnknownSkeletonStillReturnsText() {
        val text = DateText.format(context("en"), "not-a-skeleton", at(LocalDate.of(2026, 12, 6)))
        assertTrue(text.isNotBlank())
    }

    /**
     * The calendar agenda's day header: the weekday and the month by name, ordered the way the locale orders them.
     * 2026-12-07 is a Monday.
     */
    @Test fun longDateNamesTheWeekdayAndTheMonth() {
        val monday = at(LocalDate.of(2026, 12, 7))
        val en = DateText.longDate(context("en"), monday)
        assertTrue(en, en.contains("Monday"))
        assertTrue(en, en.contains("December"))

        val br = DateText.longDate(context("pt-BR"), monday)
        assertTrue(br, br.contains("segunda-feira"))
        assertTrue(br, br.contains("dezembro"))
    }

    /** A platform that resolves nothing for "EEEEdMMMM" must still print the weekday and the month, never a short date. */
    @Test fun theLongDateSkeletonHasAnAsciiFallback() {
        val fb = DateText.applyFallback("EEEEdMMMM", null)
        assertEquals("EEEE, d MMMM", fb)
        // The real fallback path, not just the map: format the date with the pattern the fallback hands back.
        val monday = at(LocalDate.of(2026, 12, 7))
        val text = java.text.SimpleDateFormat(fb, java.util.Locale.ENGLISH).format(java.util.Date(monday))
        assertEquals("Monday, 7 December", text)
        // A blank resolution is no better than none, and an unknown skeleton still gets a usable pattern.
        assertEquals(fb, DateText.applyFallback("EEEEdMMMM", "  "))
        assertTrue(DateText.fallbackPattern("no-such-skeleton") == null)
        assertEquals("d MMM yyyy", DateText.applyFallback("no-such-skeleton", null))
    }
}
