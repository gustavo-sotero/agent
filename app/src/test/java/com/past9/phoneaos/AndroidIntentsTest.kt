package com.past9.phoneaos

import com.past9.phoneaos.automation.IntentRuleError
import com.past9.phoneaos.automation.IntentRules
import com.past9.phoneaos.automation.IntentSpec
import com.past9.phoneaos.automation.RuleProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The automation allowlist as a typed gate: an action that can never match, or an app that is not here, is rejected. */
class AndroidIntentsTest {
    @Test fun unknownIntentActionIsRejected() {
        val problems = IntentRules.problems("send | com.whatsapp")
        assertEquals(1, problems.size)
        assertEquals(1, problems[0].line)
        assertEquals(IntentRuleError.UNKNOWN_ACTION, problems[0].reason)
        // A namespaced action, as Android requires, is what the agent's own pairLine writes.
        assertTrue(IntentRules.problems("android.intent.action.SEND | com.whatsapp").isEmpty())
        assertTrue(IntentRules.problems("com.example.DO_THING | *").isEmpty())
    }

    @Test fun anUnknownPackageIsRejectedOnlyWhenThePhoneIsKnown() {
        val text = "android.intent.action.SEND | com.example.notinstalled"
        assertTrue("no installed list: only the syntax is checked", IntentRules.problems(text).isEmpty())
        assertEquals(IntentRuleError.UNKNOWN_PACKAGE, IntentRules.problems(text, setOf("com.whatsapp")).single().reason)
        assertTrue(IntentRules.problems(text, setOf("com.example.notinstalled")).isEmpty())
        assertTrue("a wildcard is not an app", IntentRules.problems("c.D | *", emptySet()).isEmpty())
    }

    @Test fun anEmptyActionAndABadPackageAreNamed() {
        val problems = IntentRules.problems(" | com.whatsapp")
        assertEquals(IntentRuleError.EMPTY_ACTION, (problems.first() as RuleProblem.Intent).reason)
        assertEquals(IntentRuleError.INVALID_PACKAGE, IntentRules.problems("c.D | bad package").single().reason)
        val extraPipe = IntentRules.problems("c.D | com.a | com.b")
        assertEquals(1, extraPipe.count { it.line == 1 })
        assertEquals(IntentRuleError.INVALID_PACKAGE, extraPipe.single().reason)
    }

    @Test fun aComponentLineStaysValid() {
        assertTrue(IntentRules.problems("com.example/.Main | *").isEmpty())
        assertTrue(IntentRules.problems("com.example/com.example.Other | com.example").isEmpty())
    }

    @Test fun whatTheAgentWritesBackIsAlwaysAccepted() {
        val spec = IntentSpec(IntentRules.ACTIVITY, "android.intent.action.SEND", pkg = "com.whatsapp", mimeType = "text/plain")
        val line = IntentRules.pairLine(spec)
        assertEquals("android.intent.action.SEND | com.whatsapp", line)
        assertTrue(IntentRules.problems(line, setOf("com.whatsapp")).isEmpty())
        assertEquals(listOf(IntentRules.Pair("android.intent.action.SEND", "com.whatsapp")), IntentRules.parseAllowlist(line))
    }

    @Test fun theSummaryCountsParsedRulesAndRejectedLines() {
        val s = IntentRules.summary("android.intent.action.SEND | *\nc.D | com.whatsapp\nsend | com.whatsapp\n# a note")
        assertEquals("the tolerant reader keeps all three lines", 3, s.pairs.size)
        assertEquals(1, s.anyApp)
        assertEquals(1, s.rejected)
        assertEquals("stored text keeps its existing reader", 3, IntentRules.parseAllowlist("android.intent.action.SEND | *\nc.D | com.whatsapp\nsend | com.whatsapp").size)
    }

    @Test fun aCommentIsNeverAProblem() {
        assertTrue(IntentRules.problems("# send | nope\n\n  ").isEmpty())
        assertFalse(IntentRules.summary("# only a note").pairs.isNotEmpty())
    }
}
