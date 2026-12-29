package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import com.past9.phoneaos.agent.RoutinePredicate
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.triggers.Watchers
import com.past9.phoneaos.triggers.WatcherSaveTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A2.7/A1.1: watcher predicates, fail-open warnings, structural self-cause origins and manual/context separation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutinePredicateWatcherTest {
    private fun row(predicate: String = "console.log('{}')") =
        TriggerRow(id = 5, name = "Watcher", kind = Watchers.KIND, spec = "15", prompt = "Tell me", predicate = predicate)

    @Test fun manualFlagIsSeparateFromEventContext() {
        assertTrue(Routines.isManualRun(Data.Builder().putBoolean("manual", true).putString("context", "automation").build()))
        assertFalse(Routines.isManualRun(Data.Builder().putBoolean("manual", false).putString("context", "automation").build()))
        assertFalse(Routines.isManualRun(Data.Builder().putString("context", "A notification arrived").build()))
    }

    @Test fun predicateSkipWakesOnErrorAndManualBypass() = runBlocking {
        val skip = Routines.evaluatePredicate(row(), manual = false) {
            Watchers.Outcome(true, false, "", "{}", """{"wakeAgent":false,"reason":"nothing new"}""", JSONObject().put("wakeAgent", false).put("reason", "nothing new"))
        }
        assertTrue(skip is Routines.PredicateCheck.Skip)
        assertTrue((skip as Routines.PredicateCheck.Skip).line.contains("nothing new"))

        val warn = Routines.evaluatePredicate(row(), manual = false) {
            Watchers.Outcome(false, false, "", "{}", "boom", null)
        }
        assertTrue(warn is Routines.PredicateCheck.FailedOpen)
        assertTrue((warn as Routines.PredicateCheck.FailedOpen).warning.contains("failed open"))

        var executed = false
        val manual = Routines.evaluatePredicate(row(), manual = true) { executed = true; error("must not run") }
        assertTrue(manual is Routines.PredicateCheck.Wake)
        assertFalse("manual runs bypass the predicate script", executed)
    }

    @Test fun watcherSchemaAcceptsPredicateAndRejectsOversizeBeforeRunning() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val tool = WatcherSaveTool(ctx) {}
        assertTrue(tool.spec.schema.getJSONObject("properties").has("predicate"))
        val long = "x".repeat(RoutinePredicate.MAX_SCRIPT + 1)
        val out = tool.run(JSONObject().put("name", "Watcher").put("every_minutes", 15)
            .put("script", "console.log(1)").put("on_fire", "tell me").put("predicate", long), quiet)
        assertTrue(out, out.startsWith("Not saved") && out.contains("predicate_too_long"))
    }

    @Test fun structuralOriginsMarkSelfCausedWithoutContextRegex() {
        assertTrue(Routines.triggerIsSelfCaused("web-notification", "A web notification just arrived"))
        assertTrue(Routines.triggerIsSelfCaused("notification", "A notification just arrived"))
        assertTrue(Routines.triggerIsSelfCaused("server-command", "server command"))
        assertTrue(Routines.triggerIsSelfCaused("automation", "automation"))
        assertTrue("legacy explicit wording still works", Routines.triggerIsSelfCaused("", "Triggered by self"))
        assertFalse("plain external wording is not self-caused", Routines.triggerIsSelfCaused("", "A notification just arrived"))
    }
}
