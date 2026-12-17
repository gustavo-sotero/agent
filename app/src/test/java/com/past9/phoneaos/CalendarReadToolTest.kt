package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.CalendarEventsSource
import com.past9.phoneaos.tools.CalendarReadTool
import com.past9.phoneaos.tools.CalendarReadWindow
import com.past9.phoneaos.tools.TimeTools
import com.past9.phoneaos.triggers.Calendar
import com.past9.phoneaos.triggers.EventInfo
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarReadToolTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private val now = LocalDateTime.of(2026, 12, 16, 10, 0).atZone(zone).toInstant().toEpochMilli()

    private class FakeSource(private val result: Calendar.ReadResult) : CalendarEventsSource {
        var calls = 0
        var from = 0L
        var to = 0L
        var limit = 0
        var zone: ZoneId? = null

        override fun read(from: Long, to: Long, limit: Int, zone: ZoneId): Calendar.ReadResult {
            calls++
            this.from = from
            this.to = to
            this.limit = limit
            this.zone = zone
            return result
        }
    }

    private object Ctx : ToolContext {
        override val agentLabel: String = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private fun local(y: Int, m: Int, d: Int, h: Int = 0): Long =
        LocalDate.of(y, m, d).atTime(h, 0).atZone(zone).toInstant().toEpochMilli()

    private fun runTool(input: JSONObject, source: CalendarEventsSource = FakeSource(Calendar.ReadResult.Events(emptyList(), false))): JSONObject {
        val tool = CalendarReadTool(source, now = { now }, zone = { zone })
        return JSONObject(runBlocking { tool.run(input, Ctx) })
    }

    private fun event(
        id: Long = 1,
        title: String = "Dentist",
        begin: Long = local(2026, 12, 16, 10),
        end: Long = local(2026, 12, 16, 11),
        allDay: Boolean = false,
        online: Boolean = false,
        declined: Boolean = false,
    ) = EventInfo(id, title, begin, end, allDay, attendees = 1, online = online, declined = declined)

    @Test fun theSpecExposesTheBoundedWindowAndLimit() {
        val spec = CalendarReadTool(FakeSource(Calendar.ReadResult.Events(emptyList(), false)), { now }, { zone }).spec
        assertEquals("calendar_read", spec.name)
        val props = spec.schema.getJSONObject("properties")
        assertEquals(setOf("from", "to", "days", "limit"), props.keys().asSequence().toSet())
        assertTrue(spec.description.contains("Read-only"))
        assertTrue(spec.description.contains("all-day"))
    }

    @Test fun theDefaultWindowStartsNowAndReadsSevenDays() {
        val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        val out = runTool(JSONObject(), source)
        assertEquals(1, source.calls)
        assertEquals(now, source.from)
        assertEquals(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone).plusDays(7).toInstant().toEpochMilli(), source.to)
        assertEquals(50, source.limit)
        assertEquals(zone, source.zone)
        assertTrue(out.getBoolean("ok"))
        assertTrue(out.getBoolean("empty"))
        assertFalse(out.getBoolean("truncated"))
        assertEquals(0, out.getInt("count"))
        assertEquals("No events in this window.", out.getString("message"))
        assertEquals(0, out.getJSONArray("events").length())
        assertEquals(TimeTools.iso(now, zone), out.getString("from"))
        assertEquals("Europe/Lisbon", out.getString("zone"))
    }

    @Test fun aPlainFromDateIsLocalMidnight() {
        val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        runTool(JSONObject().put("from", "2026-12-16"), source)
        assertEquals(local(2026, 12, 16), source.from)
        assertEquals(local(2026, 12, 23), source.to)
    }

    @Test fun aPlainToDateIsExclusiveNextMidnightAndWinsOverDays() {
        val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        runTool(JSONObject().put("from", "2026-12-16").put("to", "2026-12-20").put("days", 60), source)
        assertEquals(local(2026, 12, 16), source.from)
        assertEquals(local(2026, 12, 21), source.to)
    }

    @Test fun explicitMomentsAreParsedAndLocalWallTimeIsKeptAcrossDst() {
        val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        runTool(JSONObject().put("from", "2026-03-28T09:00").put("days", 3), source)
        assertEquals(local(2026, 3, 28, 9), source.from)
        // Lisbon springs forward on 29 March; adding days keeps 09:00 local, not 09:00 + 72 h.
        assertEquals(local(2026, 3, 31, 9), source.to)
        assertEquals(71 * 3_600_000L, source.to - source.from)

        val fromDate = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        runTool(JSONObject().put("from", "2026-03-28").put("days", 2), fromDate)
        assertEquals(local(2026, 3, 28), fromDate.from)
        assertEquals(local(2026, 3, 30), fromDate.to)
    }

    @Test fun daysAcceptsItsBoundsAndRejectsTheRest() {
        for (days in listOf(1, 60)) {
            val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
            val out = runTool(JSONObject().put("from", "2026-12-16").put("days", days), source)
            assertTrue("days=$days should be accepted", out.getBoolean("ok"))
            assertEquals(LocalDate.of(2026, 12, 16).plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli(), source.to)
        }
        for (days in listOf(0, 61, -1)) {
            val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
            val out = runTool(JSONObject().put("from", "2026-12-16").put("days", days), source)
            assertEquals("invalid_window", out.getString("code"))
            assertTrue(out.has("error"))
            assertEquals(0, source.calls)
        }
    }

    @Test fun limitAcceptsItsBoundsAndRejectsTheRest() {
        for (limit in listOf(1, 100)) {
            val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
            val out = runTool(JSONObject().put("limit", limit), source)
            assertTrue(out.getBoolean("ok"))
            assertEquals(limit, source.limit)
        }
        for (limit in listOf(0, 101, -1)) {
            val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
            val out = runTool(JSONObject().put("limit", limit), source)
            assertEquals("invalid_limit", out.getString("code"))
            assertEquals(0, source.calls)
        }
    }

    @Test fun badDatesWrongTypesInvertedAndOversizedWindowsAreRejected() {
        for (input in listOf(
            JSONObject().put("from", "tomorrow"),
            JSONObject().put("to", "2026-02-30"),
            JSONObject().put("from", "2026-12-20T10:00").put("to", "2026-12-20T10:00"),
            JSONObject().put("from", "2026-12-20").put("to", "2026-12-19"),
            JSONObject().put("from", "2026-01-01").put("to", "2027-01-03"),
            JSONObject().put("from", 12),
            JSONObject().put("days", "7"),
        )) {
            val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
            val out = runTool(input, source)
            assertEquals("invalid_window", out.getString("code"))
            assertTrue(out.has("error"))
            assertEquals(0, source.calls)
        }
        val source = FakeSource(Calendar.ReadResult.Events(emptyList(), false))
        val out = runTool(JSONObject().put("from", "2026-01-01").put("to", "2027-01-01"), source)
        assertTrue("a 366-day span is allowed", out.getBoolean("ok"))
    }

    @Test fun permissionDeniedIsItsOwnError() {
        val out = runTool(JSONObject(), FakeSource(Calendar.ReadResult.NoPermission))
        assertEquals("permission_denied", out.getString("code"))
        assertTrue(out.getString("error").isNotBlank())
        assertFalse(out.has("ok"))
    }

    @Test fun providerFailureIsItsOwnErrorAndNeverAnEmptyWindow() {
        val out = runTool(JSONObject(), FakeSource(Calendar.ReadResult.ProviderFailed))
        assertEquals("provider_failure", out.getString("code"))
        assertFalse(out.has("ok"))
        assertFalse(out.has("events"))

        val throwing = object : CalendarEventsSource {
            override fun read(from: Long, to: Long, limit: Int, zone: ZoneId): Calendar.ReadResult = error("boom")
        }
        val thrown = runTool(JSONObject(), throwing)
        assertEquals("provider_failure", thrown.getString("code"))
    }

    @Test fun eventsAreFormattedChronologicallyAsGivenWithTimedAndAllDayShapes() {
        val allDayBegin = LocalDate.of(2026, 12, 25).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val allDayEnd = LocalDate.of(2026, 12, 26).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val timed = event(id = 2, title = "Standup", begin = local(2026, 12, 16, 10), end = local(2026, 12, 16, 10) + 30 * 60_000L, online = true, declined = true)
        val holiday = event(id = 1, title = "Christmas", begin = allDayBegin, end = allDayEnd, allDay = true)
        val source = FakeSource(Calendar.ReadResult.Events(listOf(holiday, timed), truncated = true))
        val out = runTool(JSONObject().put("from", "2026-12-16").put("to", "2026-12-26"), source)
        assertTrue(out.getBoolean("ok"))
        assertFalse(out.getBoolean("empty"))
        assertTrue(out.getBoolean("truncated"))
        assertEquals(2, out.getInt("count"))
        assertFalse(out.has("message"))
        assertEquals("2026-12-16T00:00:00", out.getString("from"))
        assertEquals("2026-12-27T00:00:00", out.getString("to"))
        val events = out.getJSONArray("events")
        assertEquals(2, events.length())
        val first = events.getJSONObject(0)
        assertEquals(2L, first.getLong("id"))
        assertEquals("Standup", first.getString("title"))
        assertFalse(first.getBoolean("all_day"))
        assertEquals("2026-12-16T10:00:00", first.getString("start"))
        assertEquals("2026-12-16T10:30:00", first.getString("end"))
        assertTrue(first.getBoolean("online"))
        assertTrue(first.getBoolean("declined"))
        val second = events.getJSONObject(1)
        assertEquals(1L, second.getLong("id"))
        assertEquals("Christmas", second.getString("title"))
        assertTrue(second.getBoolean("all_day"))
        assertEquals("2026-12-25", second.getString("start"))
        assertEquals("2026-12-26", second.getString("end"))
        assertFalse(second.getBoolean("online"))
        assertFalse(second.getBoolean("declined"))
    }

    @Test fun theWindowParserIsPureAndReportsStableCodes() {
        val parsed = CalendarReadWindow.parse(JSONObject().put("days", 1), now, zone)
        assertTrue(parsed is CalendarReadWindow.Parsed.Ok)
        val bad = CalendarReadWindow.parse(JSONObject().put("limit", 999), now, zone)
        assertTrue(bad is CalendarReadWindow.Parsed.Bad)
        assertEquals("invalid_limit", (bad as CalendarReadWindow.Parsed.Bad).code)
        assertNotNull((CalendarReadWindow.parse(JSONObject(), now, zone) as CalendarReadWindow.Parsed.Ok).window)
    }
}
