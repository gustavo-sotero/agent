package com.past9.phoneaos

import com.past9.phoneaos.agent.LoopGuard
import com.past9.phoneaos.agent.MemoryRules
import com.past9.phoneaos.agent.RoutinePredicate
import com.past9.phoneaos.data.MemoryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryRulesTest {
    private fun mem(id: Long, text: String, essential: Boolean = false, site: String? = null, updated: Long = id) =
        MemoryRow(id = id, title = "T$id", body = text, essential = essential, site = site, updatedAt = updated)

    @Test fun siteNormalizationKeepsHostAndParentDomain() {
        assertEquals("example.co.za", MemoryRules.normalizeSite("https://shop.example.co.za/login"))
        assertEquals("example.com", MemoryRules.normalizeSite("www.app.example.com"))
        assertEquals("localhost", MemoryRules.normalizeSite("localhost:8080"))
        assertEquals("example.org", MemoryRules.normalizeSite("EXAMPLE.org"))
        assertEquals("", MemoryRules.normalizeSite(""))
    }

    @Test fun essentialBlockUsesJsonAndCapsAt8Kb() {
        val rows = listOf(mem(1, "likes tea", essential = true), mem(2, "not essential"))
        val block = MemoryRules.essentialBlock(rows)!!
        assertTrue(block.startsWith("<agent_memories count=\"1\">"))
        assertTrue(block.contains("\"text\":\"T1: likes tea\""))
        assertFalse(block.contains("not essential"))
        val huge = (0 until 40).map { mem(it.toLong() + 1, "x".repeat(300), essential = true) }
        assertNull(MemoryRules.essentialBlock(huge))
        assertFalse(MemoryRules.fitsEssential(emptyList(), mem(1, "x".repeat(9000), essential = true)))
        assertTrue(MemoryRules.fitsEssential(emptyList(), mem(1, "short", essential = true)))
    }

    @Test fun siteFactsAreNormalizedMaxFiveAndMatchedBySite() {
        val rows = (1..7).map { mem(it.toLong(), "fact $it", site = "shop.example.com", updated = it.toLong()) } +
            listOf(mem(9, "other", site = "other.com"), mem(10, "essential kind", essential = true, site = "example.com"))
        val hits = MemoryRules.siteFacts(rows, "https://www.app.example.com/cart")
        assertEquals(5, hits.size)
        assertTrue(hits.all { it.site == "shop.example.com" || it.site == "example.com" })
        assertEquals("fact 7", hits.filter { it.site == "shop.example.com" }.first().body)
        assertTrue(MemoryRules.isDuplicate(rows, "T3   FACT 3"))
        assertFalse(MemoryRules.isDuplicate(rows, "fresh"))
        assertFalse("sixth site fact is refused at write", MemoryRules.fitsSiteFacts(rows, MemoryRow(title = "New fact", body = "x", site = "shop.example.com")))
        assertTrue("updating an existing site fact is allowed", MemoryRules.fitsSiteFacts(rows, MemoryRow(id = 3, title = "T3", body = "updated", site = "shop.example.com")))
        assertTrue("another site still has room", MemoryRules.fitsSiteFacts(rows, MemoryRow(title = "Other", body = "x", site = "another.test")))
    }

    @Test fun predicateDecisionsFailOpen() {
        assertTrue(RoutinePredicate.decide(true, """{"wakeAgent":false}""") is RoutinePredicate.Decision.Skip)
        assertTrue(RoutinePredicate.decide(true, """{"wakeAgent":true}""") is RoutinePredicate.Decision.Wake)
        assertTrue(RoutinePredicate.decide(false, """{"wakeAgent":false}""") is RoutinePredicate.Decision.WakeOnError)
        assertTrue(RoutinePredicate.decide(true, null) is RoutinePredicate.Decision.WakeOnError)
        assertTrue(RoutinePredicate.decide(true, "not json") is RoutinePredicate.Decision.WakeOnError)
        assertTrue(RoutinePredicate.decide(true, "{}") is RoutinePredicate.Decision.WakeOnError)
        assertEquals(60, RoutinePredicate.TIMEOUT_SECONDS)
        assertNull(RoutinePredicate.validateScript("x".repeat(RoutinePredicate.MAX_SCRIPT)))
        assertTrue(RoutinePredicate.validateScript("x".repeat(RoutinePredicate.MAX_SCRIPT + 1))!!.startsWith("predicate_too_long"))
    }

    @Test fun loopGuardSuppressesSelfCausedAndTooManyRuns() {
        val now = 10_000_000L
        assertFalse(LoopGuard.shouldSuppress(emptyList(), now))
        assertTrue(LoopGuard.shouldSuppress(listOf(LoopGuard.Run(now - 30 * 60_000L, selfCaused = true)), now, currentSelfCaused = true))
        assertFalse(LoopGuard.shouldSuppress(listOf(LoopGuard.Run(now - 2 * 3_600_000L, selfCaused = true)), now, currentSelfCaused = true))
        assertTrue(LoopGuard.shouldSuppress(listOf(now - 1_000, now - 2_000, now - 3_000).map { LoopGuard.Run(it) }, now))
        assertFalse(LoopGuard.shouldSuppress(listOf(now - 1_000, now - 11 * 60_000L, now - 12 * 60_000L).map { LoopGuard.Run(it) }, now))
    }
}
