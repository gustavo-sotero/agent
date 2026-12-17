package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.tools.ScheduleCreateTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B8: an oversized routine predicate is refused explicitly instead of being silently truncated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PredicateValidationTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
    }

    private suspend fun create(predicate: String): String {
        val input = JSONObject().put("name", "Morning").put("kind", "daily").put("spec", "07:00").put("prompt", "Do it").put("predicate", predicate)
        return ScheduleCreateTool(db.triggers()) {}.run(input, quiet)
    }

    @Test fun oversizedPredicateIsRefusedAndNeverSavedTruncated() = runBlocking {
        val tooLong = "x".repeat(com.past9.phoneaos.agent.RoutinePredicate.MAX_SCRIPT + 1)
        val out = create(tooLong)
        assertTrue(out, out.startsWith("Not created") && out.contains("predicate_too_long"))
        assertTrue(db.triggers().list().isEmpty())

        val ok = "x".repeat(com.past9.phoneaos.agent.RoutinePredicate.MAX_SCRIPT)
        val created = create(ok)
        assertTrue(created, created.startsWith("Routine #"))
        val row = db.triggers().list().single()
        assertEquals(ok.length, row.predicate.length)

        val updateTooLong = "y".repeat(com.past9.phoneaos.agent.RoutinePredicate.MAX_SCRIPT + 5)
        val updated = ScheduleUpdateTool(db.triggers()) {}.run(JSONObject().put("id", row.id).put("predicate", updateTooLong), quiet)
        assertTrue(updated, updated.startsWith("Not changed") && updated.contains("predicate_too_long"))
        assertEquals("existing predicate is not replaced or truncated", ok, db.triggers().get(row.id)!!.predicate)
    }
}
