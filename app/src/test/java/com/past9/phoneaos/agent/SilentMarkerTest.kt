package com.past9.phoneaos.agent

import com.past9.phoneaos.triggers.WakePlan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentMarkerTest {
    @Test fun allAliasesAreSilentCaseAndPunctuationInsensitive() {
        listOf("QUIET", "quiet.", " \"quiet\" ", "[[no-update]]", "[SILENT]", "*quiet*").forEach {
            assertTrue(it, SilentMarker.isSilent(it))
            assertTrue(it, WakePlan.isQuiet(it))
        }
        listOf("The answer is QUIET", "silence", "").forEach { assertFalse(it, SilentMarker.isSilent(it)) }
    }
}
