package com.past9.phoneaos.triggers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B6: seven internal helpers exist, code-only, with the right toggle gating and no user-routine visibility. */
class InternalHelpersTest {
    @Test fun registryHasSevenHelpersWithExpectedGating() {
        assertEquals(7, InternalHelper.entries.size)
        assertTrue(InternalHelper.entries.all { !it.userVisible && !it.agentVisible })
        listOf(InternalHelper.INBOX_TRIAGE, InternalHelper.REPLANNER, InternalHelper.MORNING_SUMMARY)
            .forEach { assertFalse(it.gatedByUxHelpers) }
        listOf(InternalHelper.RESUME_STRIP, InternalHelper.QUIET_CLEANUP, InternalHelper.IDLE_COMPACTION, InternalHelper.DRAFT_CLEANUP)
            .forEach { assertTrue(it.gatedByUxHelpers) }
        assertEquals("ux_helpers", InternalHelper.QUIET_CLEANUP.workName)
        assertEquals(InternalHelper.QUIET_CLEANUP, InternalHelper.byId("quiet_cleanup"))
        assertTrue(InternalHelper.isRunnableRoutineKind("routine"))
        listOf("at", "daily", "weekly", "interval", "email", "notification", "guardian", "nightly", "watch", "wake", "card")
            .forEach { assertFalse(it, InternalHelper.isRunnableRoutineKind(it)) }
    }
}
