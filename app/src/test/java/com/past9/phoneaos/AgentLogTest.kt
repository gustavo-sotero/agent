package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.system.AgentLog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentLogTest {
    private val db = AppDb.inMemory(ApplicationProvider.getApplicationContext())

    @After fun close() = db.close()

    @Test fun aLineIsBoundedToOneScreen() = runBlocking {
        AgentLog.record(db, "routine", 1, "Evening", "x".repeat(900), "ok")
        assertEquals(500, db.agentEvents().recent(1).single().line.length)
    }

    @Test fun oldRowsArePrunedOnEveryWrite() = runBlocking {
        val now = System.currentTimeMillis()
        db.agentEvents().insert(AgentEventRow(at = now - 31L * 86_400_000, kind = "routine", refId = 0, title = "Old", line = "x", status = "ok"))
        AgentLog.record(db, "routine", 2, "New", "fresh", "ok")
        assertEquals(listOf("New"), db.agentEvents().recent(10).map { it.title })
    }

    @Test fun theFeedStopsAtFiveHundredRows() = runBlocking {        val now = System.currentTimeMillis()
        repeat(500) { i -> db.agentEvents().insert(AgentEventRow(at = now - i, kind = "routine", refId = 0, title = "R$i", line = "x", status = "ok")) }
        AgentLog.record(db, "routine", 3, "Newest", "fresh", "ok")
        assertEquals(500, db.agentEvents().recent(600).size)
        assertEquals("Newest", db.agentEvents().recent(1).single().title)
    }

    @Test fun everyKindAndStatusRoundTripsNewestFirst() = runBlocking {
        val now = System.currentTimeMillis()
        db.agentEvents().insert(AgentEventRow(at = now - 4, kind = "routine", refId = 1, title = "Morning", line = "ran", status = "ok"))
        db.agentEvents().insert(AgentEventRow(at = now - 3, kind = "watcher", refId = 2, title = "Watch", line = "nothing new", status = "info"))
        db.agentEvents().insert(AgentEventRow(at = now - 2, kind = "triage", refId = 0, title = "Inbox triage", line = "3 triaged", status = "ok"))
        db.agentEvents().insert(AgentEventRow(at = now - 1, kind = "night", refId = 0, title = "Overnight", line = "brief ready", status = "ok"))
        db.agentEvents().insert(AgentEventRow(at = now, kind = "helper", refId = 4, title = "Browser helper", line = "gave up", status = "failed"))
        val rows = db.agentEvents().recent(10)
        assertEquals(listOf("helper", "night", "triage", "watcher", "routine"), rows.map { it.kind })
        assertEquals(listOf("failed", "ok", "ok", "info", "ok"), rows.map { it.status })
        assertEquals(2, db.agentEvents().since(now - 1, 10).size)
        assertEquals(3, db.agentEvents().countSince(now - 2))
    }

    @Test fun aRecordingFailureNeverReachesTheJob() = runBlocking {
        db.close()
        AgentLog.record(db, "routine", 1, "Morning", "ran", "ok")
    }
}
