package com.past9.phoneaos

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.Calendar
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakesCalendarReadTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        FakeCalendar.reset()
        Robolectric.buildContentProvider(FakeCalendarProvider::class.java).create(CalendarContract.AUTHORITY).get()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
    }

    @After
    fun tearDown() {
        FakeCalendar.reset()
    }

    private fun allow() = Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)

    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    private fun allDay(y: Int, m: Int, d: Int): Long =
        LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun row(
        id: Long,
        title: String,
        begin: Long,
        end: Long,
        allDay: Boolean = false,
        status: Int = CalendarContract.Events.STATUS_CONFIRMED,
        declined: Boolean = false,
        location: String = "",
        description: String = "",
    ) = mapOf(
        CalendarContract.Instances.EVENT_ID to id,
        CalendarContract.Instances.TITLE to title,
        CalendarContract.Instances.BEGIN to begin,
        CalendarContract.Instances.END to end,
        CalendarContract.Instances.ALL_DAY to if (allDay) 1 else 0,
        CalendarContract.Instances.EVENT_LOCATION to location,
        CalendarContract.Instances.DESCRIPTION to description,
        CalendarContract.Instances.SELF_ATTENDEE_STATUS to
            if (declined) CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED else CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED,
        CalendarContract.Instances.STATUS to status,
    )

    @Test
    fun aMissingPermissionIsItsOwnOutcomeNotAnEmptyCalendar() {
        val result = Calendar.read(app, at(2026, 12, 16), at(2026, 12, 20), 50, zone)
        assertEquals(Calendar.ReadResult.NoPermission, result)
        assertTrue(Calendar.eventsOrNull(app, at(2026, 12, 16))!!.isEmpty())
        assertTrue(Calendar.events(app, at(2026, 12, 16)).isEmpty())
    }

    @Test
    fun aCanceledEventIsSkipped() {
        allow()
        FakeCalendar.rows += row(1, "Canceled", at(2026, 12, 17, 10), at(2026, 12, 17, 11), status = CalendarContract.Events.STATUS_CANCELED)
        FakeCalendar.rows += row(2, "Kept", at(2026, 12, 17, 10), at(2026, 12, 17, 11))
        val result = Calendar.read(app, at(2026, 12, 17, 0), at(2026, 12, 18, 0), 50, zone) as Calendar.ReadResult.Events
        assertEquals(listOf("Kept"), result.events.map { it.title })
        assertEquals(false, result.truncated)
    }

    @Test
    fun timedEventsOverlapTheHalfOpenWindowIncludingBoundaries() {
        allow()
        val from = at(2026, 12, 16, 10)
        val to = at(2026, 12, 16, 12)
        FakeCalendar.rows += row(1, "Inside", at(2026, 12, 16, 10, 30), at(2026, 12, 16, 11))
        FakeCalendar.rows += row(2, "Overlaps start", at(2026, 12, 16, 9), at(2026, 12, 16, 10, 30))
        FakeCalendar.rows += row(3, "Overlaps end", at(2026, 12, 16, 11, 30), at(2026, 12, 16, 13))
        FakeCalendar.rows += row(4, "Ends at from", at(2026, 12, 16, 8), from)
        FakeCalendar.rows += row(5, "Starts at to", to, at(2026, 12, 16, 13))
        FakeCalendar.rows += row(6, "Zero length inside", at(2026, 12, 16, 11), at(2026, 12, 16, 11))
        FakeCalendar.rows += row(7, "Zero length at from", from, from)
        FakeCalendar.rows += row(8, "Zero length at to", to, to)
        FakeCalendar.rows += row(9, "Before", at(2026, 12, 15, 8), at(2026, 12, 15, 9))
        val result = Calendar.read(app, from, to, 50, zone) as Calendar.ReadResult.Events
        assertEquals(
            listOf(2L, 7L, 1L, 6L, 3L),
            result.events.map { it.id },
        )
    }

    @Test
    fun allDayEventsUseLocalDayOverlapAndKeepUtcProviderDates() {
        allow()
        val christmas = row(1, "Christmas", allDay(2026, 12, 25), allDay(2026, 12, 26), allDay = true, description = "holiday")
        val boxing = row(2, "Boxing", allDay(2026, 12, 26), allDay(2026, 12, 27), allDay = true)
        FakeCalendar.rows += christmas
        FakeCalendar.rows += boxing
        // A window in the evening of the 25th still contains the whole all-day Christmas entry.
        val result = Calendar.read(app, at(2026, 12, 25, 18), at(2026, 12, 25, 20), 50, zone) as Calendar.ReadResult.Events
        assertEquals(listOf("Christmas"), result.events.map { it.title })
        val event = result.events.single()
        assertTrue(event.allDay)
        assertEquals(allDay(2026, 12, 25), event.begin)
        assertEquals(allDay(2026, 12, 26), event.end)
        // And a window starting late on the 24th sees the 25th but not the 26th.
        val next = Calendar.read(app, at(2026, 12, 24, 20), at(2026, 12, 25, 12), 50, zone) as Calendar.ReadResult.Events
        assertEquals(listOf("Christmas"), next.events.map { it.title })
    }

    @Test
    fun theQueryIsPaddedAndTheResultIsSortedChronologically() {
        allow()
        val from = at(2026, 12, 16, 10)
        val to = at(2026, 12, 16, 12)
        FakeCalendar.rows += row(3, "Late", at(2026, 12, 16, 11), at(2026, 12, 16, 11, 30))
        FakeCalendar.rows += row(2, "Beta", at(2026, 12, 16, 10, 15), at(2026, 12, 16, 10, 30))
        FakeCalendar.rows += row(1, "Alpha", at(2026, 12, 16, 10, 15), at(2026, 12, 16, 10, 30))
        FakeCalendar.rows += row(4, "Same title", at(2026, 12, 16, 10, 15), at(2026, 12, 16, 10, 30))
        val result = Calendar.read(app, from, to, 50, zone) as Calendar.ReadResult.Events
        assertEquals(listOf("Alpha", "Beta", "Same title", "Late"), result.events.map { it.title })
        val uri = FakeCalendar.queryUris.single().toString()
        assertTrue("padded begin present: $uri", uri.contains((from - 2 * 86_400_000L).toString()))
        assertTrue("padded end present: $uri", uri.contains((to + 2 * 86_400_000L).toString()))
    }

    @Test
    fun aLimitCapsTheEventsAndReportsTruncation() {
        allow()
        for (i in 1..4) {
            FakeCalendar.rows += row(i.toLong(), "Event $i", at(2026, 12, 17, 8 + i), at(2026, 12, 17, 9 + i))
        }
        val from = at(2026, 12, 17, 0)
        val to = at(2026, 12, 18, 0)
        val capped = Calendar.read(app, from, to, limit = 2, zone = zone) as Calendar.ReadResult.Events
        assertEquals(2, capped.events.size)
        assertTrue(capped.truncated)
        assertEquals(listOf("Event 1", "Event 2"), capped.events.map { it.title })
        val exact = Calendar.read(app, from, to, limit = 4, zone = zone) as Calendar.ReadResult.Events
        assertEquals(4, exact.events.size)
        assertEquals(false, exact.truncated)
    }

    @Test
    fun aProviderFailureIsNotReportedAsAnEmptyCalendar() {
        allow()
        FakeCalendar.mode = FakeProviderMode.RETURN_NULL
        assertEquals(Calendar.ReadResult.ProviderFailed, Calendar.read(app, at(2026, 12, 16), at(2026, 12, 17), 50, zone))
        assertEquals(null, Calendar.eventsOrNull(app, at(2026, 12, 16)))
        assertTrue(Calendar.events(app, at(2026, 12, 16)).isEmpty())

        FakeCalendar.mode = FakeProviderMode.THROW_RUNTIME
        assertEquals(Calendar.ReadResult.ProviderFailed, Calendar.read(app, at(2026, 12, 16), at(2026, 12, 17), 50, zone))

        FakeCalendar.mode = FakeProviderMode.THROW_SECURITY
        assertEquals(Calendar.ReadResult.NoPermission, Calendar.read(app, at(2026, 12, 16), at(2026, 12, 17), 50, zone))
    }

    @Test
    fun declinedEventsAreIncludedAndOnlineFlagComesFromLocationOrDescription() {
        allow()
        FakeCalendar.rows += row(
            1, "Declined online", at(2026, 12, 17, 10), at(2026, 12, 17, 11),
            declined = true, location = "https://meet.google.com/abc-defg-hij",
        )
        val result = Calendar.read(app, at(2026, 12, 17, 0), at(2026, 12, 18, 0), 50, zone) as Calendar.ReadResult.Events
        val event = result.events.single()
        assertTrue(event.declined)
        assertTrue(event.online)
    }

    @Test
    fun theReadDoesNotQueryAttendeesByDefault() {
        allow()
        FakeCalendar.rows += row(1, "Standup", at(2026, 12, 17, 10), at(2026, 12, 17, 11))
        Calendar.read(app, at(2026, 12, 17, 0), at(2026, 12, 18, 0), 50, zone)
        assertTrue(FakeCalendar.queryUris.none { it.toString().contains("attendees") })
    }

    @Test
    fun legacyEventsStillReadTheFixedWakeWindowWhenAllowed() {
        allow()
        val now = at(2026, 12, 17, 9)
        FakeCalendar.rows += row(1, "Soon", now + 60 * 60_000L, now + 90 * 60_000L)
        FakeCalendar.rows += row(2, "Later outside horizon", now + 48 * 3_600_000L, now + 49 * 3_600_000L)
        val events = Calendar.events(app, now)
        assertEquals(listOf("Soon"), events.map { it.title })
    }
}

enum class FakeProviderMode { NORMAL, RETURN_NULL, THROW_RUNTIME, THROW_SECURITY }

object FakeCalendar {
    val rows = mutableListOf<Map<String, Any?>>()
    val queryUris = mutableListOf<Uri>()
    var mode = FakeProviderMode.NORMAL

    fun reset() {
        rows.clear()
        queryUris.clear()
        mode = FakeProviderMode.NORMAL
    }
}

class FakeCalendarProvider : ContentProvider() {
    private val cols = arrayOf(
        CalendarContract.Instances.EVENT_ID,
        CalendarContract.Instances.TITLE,
        CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.END,
        CalendarContract.Instances.ALL_DAY,
        CalendarContract.Instances.EVENT_LOCATION,
        CalendarContract.Instances.DESCRIPTION,
        CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        CalendarContract.Instances.STATUS,
    )

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        FakeCalendar.queryUris += uri
        when (FakeCalendar.mode) {
            FakeProviderMode.RETURN_NULL -> return null
            FakeProviderMode.THROW_RUNTIME -> throw RuntimeException("provider down")
            FakeProviderMode.THROW_SECURITY -> throw SecurityException("denied")
            FakeProviderMode.NORMAL -> Unit
        }
        if (uri.pathSegments.contains("attendees")) {
            return MatrixCursor(arrayOf(CalendarContract.Attendees._ID)).apply { addRow(arrayOf<Any?>(1L)) }
        }
        val columns = projection ?: cols
        val cursor = MatrixCursor(columns)
        val segments = uri.pathSegments
        val start = if (segments.size >= 4 && segments[0] == "instances") segments[2].toLongOrNull() else null
        val end = if (segments.size >= 4 && segments[0] == "instances") segments[3].toLongOrNull() else null
        for (row in FakeCalendar.rows) {
            if (start != null && end != null) {
                val begin = row[CalendarContract.Instances.BEGIN] as Long
                val finish = row[CalendarContract.Instances.END] as Long
                // The real provider filters the Instances query by the begin/end appended to the URI; legacy
                // eventsOrNull relies on that window while read() applies its own precise overlap filter.
                val overlaps = if (finish > begin) begin < end && finish > start else begin >= start && begin < end
                if (!overlaps) continue
            }
            cursor.addRow(columns.map { column -> row[column] })
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
