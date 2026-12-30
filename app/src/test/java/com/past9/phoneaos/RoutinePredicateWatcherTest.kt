package com.past9.phoneaos

import com.past9.phoneaos.agent.RoutinePredicate
import com.past9.phoneaos.triggers.RoutineOrigin
import com.past9.phoneaos.triggers.Watchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Routine predicate integration with Watchers + RoutineWorker, plus fail-open behavior. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutinePredicateWatcherTest {
    private lateinit var h: RoutineWorkerHarness

    @Before fun setUp() { h = RoutineWorkerHarness(); h.setUp() }
    @After fun tearDown() {
        Watchers.executeOverride = null
        h.tearDown()
    }

    private fun outcome(ok: Boolean, fire: Boolean = false, json: JSONObject? = null, raw: String = "", message: String = "") =
        Watchers.Outcome(ok, fire, message, "{}", raw, json)

    @Test fun predicateWakeAgentFalseSkipsWithoutModelOrNotificationButRecordsCompletedRun() = runBlocking {
        var calls = 0
        var seenTimeout = 0
        Watchers.executeOverride = { _, _, _, _, timeout ->
            calls++; seenTimeout = timeout
            outcome(true, json = JSONObject().put("wakeAgent", false).put("reason", "no new mail"))
        }
        val id = h.addRoutine("Predicate skip", predicate = "console.log('ok')")
        h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        assertEquals(1, calls)
        assertEquals(RoutinePredicate.TIMEOUT_SECONDS, seenTimeout)
        assertEquals("predicate false does not wake the model", 0, h.sub.turns)
        val row = h.g.db.triggers().get(id)!!
        assertTrue(row.lastResult.contains("Skipped by predicate"))
        assertTrue(row.lastResult.contains("no new mail"))
        assertTrue(row.lastRunAt != null)
        assertTrue("no chat/notification on predicate skip", h.g.db.chat().items().isEmpty())
        assertTrue(h.notifications().isEmpty())
        assertTrue(h.g.db.agentEvents().recent(100).any { it.kind == "routine" && it.status == "skipped" && it.line.contains("Skipped by predicate") })
    }

    @Test fun predicateWakeAgentTrueWakesTheModel() = runBlocking {
        Watchers.executeOverride = { _, _, _, _, _ -> outcome(true, json = JSONObject().put("wakeAgent", true)) }
        h.sub.reply = { "Work done." }
        val id = h.addRoutine("Predicate wake", predicate = "console.log('{}')")
        h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        assertEquals(1, h.sub.turns)
        assertEquals("Work done.", h.g.db.triggers().get(id)!!.lastResult)
    }

    @Test fun predicateFailureTimeoutOrInvalidJsonFailsOpenAndIsAudited() = runBlocking {
        // Nonzero/failed execution (including timeout reported by the script runtime) fails open.
        Watchers.executeOverride = { _, _, _, _, _ -> outcome(false, raw = "Timed out after 60 s.") }
        h.sub.reply = { "Woke anyway." }
        val failedId = h.addRoutine("Predicate failed", predicate = "throw new Error('x')")
        h.runWorker(failedId, origin = RoutineOrigin.SCHEDULE)
        assertEquals("failure fails open", 1, h.sub.turns)
        assertEquals("Woke anyway.", h.g.db.triggers().get(failedId)!!.lastResult)
        assertTrue(h.g.db.agentEvents().recent(100).any { it.kind == "routine" && it.line.contains("Predicate failed open") })

        // Invalid JSON on stdout also fails open.
        Watchers.executeOverride = { _, _, _, _, _ -> outcome(true, raw = "not json") }
        val invalidId = h.addRoutine("Predicate invalid", predicate = "console.log('not json')")
        h.runWorker(invalidId, origin = RoutineOrigin.SCHEDULE)
        assertEquals("invalid JSON fails open", 2, h.sub.turns)
        assertTrue(h.g.db.agentEvents().recent(100).count { it.kind == "routine" && it.line.contains("Predicate failed open") } >= 2)
    }

    @Test fun oversizedPredicateIsRefusedBeforeExecutionAndFailsOpen() = runBlocking {
        var calls = 0
        Watchers.executeOverride = { _, _, _, _, _ -> calls++; outcome(true, json = JSONObject().put("wakeAgent", false)) }
        h.sub.reply = { "Woke." }
        val id = h.addRoutine("Predicate too long", predicate = "x".repeat(RoutinePredicate.MAX_SCRIPT + 1))
        h.runWorker(id, origin = RoutineOrigin.SCHEDULE)
        assertEquals("refused predicate script never runs", 0, calls)
        assertEquals("refused predicate fails open", 1, h.sub.turns)
        assertTrue(h.g.db.agentEvents().recent(100).any { it.kind == "routine" && it.line.contains("Predicate refused (failed open)") })
    }

    @Test fun manualRunBypassesPredicateAndAlwaysWakes() = runBlocking {
        var calls = 0
        Watchers.executeOverride = { _, _, _, _, _ -> calls++; outcome(true, json = JSONObject().put("wakeAgent", false)) }
        h.sub.reply = { "Manual wake." }
        val id = h.addRoutine("Predicate manual", predicate = "console.log('{}')")
        h.runWorker(id, manual = true, origin = RoutineOrigin.USER)
        assertEquals(0, calls)
        assertEquals(1, h.sub.turns)
        assertEquals("Manual wake.", h.g.db.triggers().get(id)!!.lastResult)
        val item = h.g.db.chat().items().single { it.kind == "agent" }
        assertFalse(JSONObject(item.meta).optBoolean("quiet"))
    }
}
