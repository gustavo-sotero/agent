package com.past9.phoneaos.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B3a/B7: key-derived notification IDs stay deterministic and outside legacy and summary ranges. */
class CardIdsTest {
    @Test fun notificationIdsAreDeterministicDistinctAndInRange() {
        val keys = listOf("habit:1:2026-12-30:1", "habit:1:2026-12-30:2", "task:9:0", "geofence:2:10")
        val ids = keys.map { CardIds.notificationId(it) }
        assertEquals(ids, keys.map { CardIds.notificationId(it) })
        assertEquals(keys.size, ids.toSet().size)
        assertTrue(ids.all { it in 1_600_000_000 until 1_700_000_000 })
        assertTrue(ids.none { it in 0 until 1_600_000_000 })
    }

    @Test fun actionRequestCodesDoNotCollideWithinACard() {
        val key = "habit:1:2026-12-30:1"
        val codes = (0..4).map { CardIds.requestCode(key, it) }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test fun summaryIdsUseTheQuietRangeAndAreDistinctPerCategory() {
        val ids = CardCategory.entries.map { CardIds.groupSummaryId(it) }
        assertEquals(CardCategory.entries.size, ids.toSet().size)
        assertTrue(ids.all { it in 1_590_000_000 until 1_600_000_000 })
        assertTrue(ids.none { it in 1_600_000_000 until 1_700_000_000 })
    }
}
