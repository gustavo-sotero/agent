package com.past9.phoneaos.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.triggers.EventInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MeetingCalendarHookTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx)
        settings.resetAll()
        MeetingCalendarHook.clearForTest(settings)
    }

    private fun connect(flag: Boolean = true) {
        HandoffStore(settings).save("https://agent.example", "u@example.com", "tok-canary")
        ServerLink(settings).setFlag("meetings", flag)
    }

    private fun event(id: Long, begin: Long, title: String, declined: Boolean = false, count: Int = 2) =
        EventInfo(id, title, begin, begin + 3_600_000, attendees = count, online = false, declined = declined, location = "Room 1")

    @Test
    fun syncMirrorsOnlyUpcomingWeekExcludesDeclinedAndPreparesBrief() = runBlocking {
        connect()
        val now = 1_000_000L
        val fake = MeetingCalendarHook.FakeHookClient()
        val events = listOf(
            event(1, now - 60_000, "Past"),
            event(2, now + 60_000, "Tomorrow"),
            event(3, now + 60_000, "Declined", declined = true),
            event(4, now + 8L * 24 * 3_600_000, "Too far"),
            event(5, now + 6L * 24 * 3_600_000, "Later this week"),
        )
        val result = MeetingCalendarHook.sync(ctx, now = now, events = events, client = fake)
        assertTrue(result.configured)
        assertEquals(2, result.prepared)
        assertEquals(
            listOf(MeetingCalendarHook.keyFor(event(2, now + 60_000, "Tomorrow")), MeetingCalendarHook.keyFor(event(5, now + 6L * 24 * 3_600_000, "Later this week"))),
            fake.bodies.map { it.getString("eventId") },
        )
        assertEquals(2, fake.prepareCalls)
        val body = fake.bodies.first()
        assertEquals("Tomorrow", body.getString("title"))
        val attendees = body.get("attendees")
        assertTrue("attendees must be the array shape required by the server", attendees is JSONArray)
        assertEquals(0, (attendees as JSONArray).length())
        assertEquals("Room 1", body.getString("location"))
        assertTrue(body.has("startsAt") && body.has("endsAt"))

        val second = MeetingCalendarHook.sync(ctx, now = now, events = events, client = fake)
        assertEquals(0, second.prepared)
        assertEquals(2, fake.bodies.size)
        assertEquals(2, fake.prepareCalls)
    }

    @Test
    fun blankTitleDefaultsToMeetingAndFlagOffSkipsNetwork() = runBlocking {
        val now = 1_000_000L
        connect(flag = false)
        val offFake = MeetingCalendarHook.FakeHookClient()
        val off = MeetingCalendarHook.sync(ctx, now = now, events = listOf(event(1, now + 60_000, "Meeting")), client = offFake)
        assertTrue(offFake.bodies.isEmpty())
        assertEquals(0, off.checked)
        assertEquals(0, offFake.prepareCalls)

        connect(flag = true)
        val fake = MeetingCalendarHook.FakeHookClient()
        val res = MeetingCalendarHook.sync(ctx, now = now, events = listOf(event(2, now + 60_000, "   ")), client = fake)
        assertEquals(1, res.synced)
        assertEquals("Meeting", fake.bodies.single().getString("title"))
    }

    @Test
    fun failuresAreCodeOnlyAndDoNotDuplicateExisting() = runBlocking {
        connect()
        val now = 1_000_000L
        val existing = event(10, now + 60_000, "Existing")
        val failing = event(11, now + 60_000, "Fails")
        val fake = MeetingCalendarHook.FakeHookClient(
            existingEventIds = setOf(MeetingCalendarHook.keyFor(existing)),
            failCreateFor = setOf(MeetingCalendarHook.keyFor(failing))
        )
        val result = MeetingCalendarHook.sync(
            ctx, now = now,
            events = listOf(existing, failing),
            client = fake
        )
        assertEquals(1, result.failed)
        assertTrue(result.errors.getValue(MeetingCalendarHook.keyFor(failing)).isNotBlank())
        assertEquals(listOf(MeetingCalendarHook.keyFor(existing), MeetingCalendarHook.keyFor(failing)), fake.bodies.map { it.getString("eventId") })
        assertEquals(1, fake.prepareCalls)
    }

    @Test
    fun bodyContainsContractFieldsNotEmpty() {
        val ev = event(7, 5_000_000, "Sync")
        val body = MeetingCalendarHook.bodyFor(ev)
        assertEquals(setOf("eventId", "title", "startsAt", "endsAt", "attendees", "location"), body.keys().asSequence().toSet())
        assertEquals(MeetingCalendarHook.keyFor(ev), body.getString("eventId"))
        assertTrue(body.get("attendees") is JSONArray)
    }

    @Test
    fun recurringInstancesWithSameProviderIdStayDistinct() = runBlocking {
        connect()
        val now = 1_000_000L
        val first = event(42, now + 60_000, "Standup")
        val second = event(42, now + 24L * 3_600_000, "Standup")
        val fake = MeetingCalendarHook.FakeHookClient()
        val result = MeetingCalendarHook.sync(ctx, now = now, events = listOf(first, second), client = fake)
        assertEquals(2, result.synced)
        assertEquals(2, result.prepared)
        assertEquals(listOf(MeetingCalendarHook.keyFor(first), MeetingCalendarHook.keyFor(second)), fake.bodies.map { it.getString("eventId") })
        assertEquals(2, fake.createdEventIds.distinct().size)
        val cached = MeetingCalendarHook.sync(ctx, now = now, events = listOf(first, second), client = fake)
        assertEquals(2, cached.cached)
        assertEquals(0, cached.prepared)
        assertEquals(2, fake.bodies.size)
    }

    @Test
    fun evictionKeepsActiveWindowKeysAndDropsOldestInactive() {
        val old = (0 until 200).map { "event-old-$it" }
        val synced = old + "event-42"
        val kept = MeetingCalendarHook.retainedKeys(synced, setOf("event-42"))
        assertEquals(200, kept.size)
        assertTrue("active key must survive over stale history", "event-42" in kept)
        assertTrue("oldest inactive key is evicted", "event-old-0" !in kept)

        val manyActive = (0 until 205).map { "event-a-$it" }
        val keptActive = MeetingCalendarHook.retainedKeys(manyActive, manyActive.toSet())
        assertEquals(200, keptActive.size)
        assertTrue(keptActive.containsAll(manyActive.takeLast(200)))
    }

    @Test
    fun legacyMapEntriesAreReadAndShareUnifiedKeyFormat() = runBlocking {
        val now = 1_000_000L
        connect()
        val ev = event(9, now + 60_000, "Planning")
        val key = MeetingCalendarHook.keyFor(ev)
        val fp = MeetingCalendarHook.fingerprint(MeetingCalendarHook.bodyFor(ev))
        settings.setExtra(
            MeetingCalendarHook.SYNCED_KEY,
            JSONArray().put(key).toString(),
        )
        settings.setExtra(
            MeetingCalendarHook.MAP_KEY,
            JSONObject().put(key, JSONObject().put("meetingId", "mt-9").put("fingerprint", fp).put("prepared", true)).toString(),
        )
        val fake = MeetingCalendarHook.FakeHookClient()
        val result = MeetingCalendarHook.sync(ctx, now = now, events = listOf(ev), client = fake)
        assertEquals(1, result.cached)
        assertEquals(0, result.synced)
        assertTrue(fake.bodies.isEmpty())
        assertEquals(0, fake.prepareCalls)
    }
}
