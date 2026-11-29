package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryDeleteResult
import com.past9.phoneaos.data.MemoryFailure
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.MemorySaveResult
import com.past9.phoneaos.remote.DataOps
import com.past9.phoneaos.remote.MemoryGateway
import com.past9.phoneaos.remote.RemoteIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Memory writes across the link: the computer's answer comes first and the mirror changes only after it; a row the
 * computer has never named cannot be deleted; bulk deletion stays on this phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataOpsMemoryTest {
    private lateinit var ctx: Context
    private lateinit var mirror: AppDb
    private val ids = RemoteIds()

    private class FakeGateway(override val db: AppDb, override val ids: RemoteIds) : MemoryGateway {
        var fail = false
        var answer: JSONObject? = null
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        override suspend fun call(method: String, args: List<Any?>): Any? {
            calls += method to args
            if (fail) throw IllegalStateException("the link is down")
            return answer
        }
    }

    private lateinit var gateway: FakeGateway
    private lateinit var ops: DataOps

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        mirror = AppDb.inMemory(ctx)
        gateway = FakeGateway(mirror, ids)
        ops = DataOps(ctx, null, CoroutineScope(SupervisorJob() + Dispatchers.IO), gateway)
    }

    @Test fun theMirrorChangesOnlyAfterTheComputerAcknowledgesTheSave() = runBlocking {
        val draft = MemoryRow(title = "Bakkie", body = "The 2014 Hilux.", source = "import")
        gateway.answer = JSONObject().put("id", "r-bakkie").put("title", "Bakkie").put("body", draft.body)
            .put("source", "import").put("createdAt", 1_700_000_000_000L).put("updatedAt", 1_700_000_000_000L)
        val result = ops.saveMemory(draft)
        assertTrue(result is MemorySaveResult.Saved)
        assertEquals("data.upsert", gateway.calls.single().first)
        val sent = gateway.calls.single().second[1] as JSONObject
        assertEquals("the page's own source travels", "import", sent.optString("source"))
        assertEquals(1, mirror.memory().count())
        assertEquals("import", mirror.memory().list().single().source)
    }

    @Test fun aFailedOrUnnamedAnswerLeavesTheMirrorUntouched() = runBlocking {
        val draft = MemoryRow(title = "Bakkie", body = "The 2014 Hilux.")
        gateway.fail = true
        assertEquals(MemoryFailure.REMOTE_WRITE, (ops.saveMemory(draft) as MemorySaveResult.Failed).reason)
        assertEquals(0, mirror.memory().count())

        gateway.fail = false
        gateway.answer = JSONObject().put("title", "Bakkie").put("body", draft.body) // no id
        assertEquals(MemoryFailure.REMOTE_WRITE, (ops.saveMemory(draft) as MemorySaveResult.Failed).reason)
        assertEquals("a row nobody can address is not saved", 0, mirror.memory().count())
    }

    @Test fun aTitleCollisionIsAskedAboutBeforeAnyRemoteCall() = runBlocking {
        mirror.memory().insert(MemoryRow(title = "Lerato", body = "Sister."))
        val result = ops.saveMemory(MemoryRow(title = "lerato", body = "Other."), allowDuplicate = false)
        assertTrue(result is MemorySaveResult.Collision)
        assertTrue(gateway.calls.isEmpty())
        assertEquals(1, mirror.memory().count())
    }

    @Test fun aLinkedDeleteNeedsTheComputersIdAndNeverRemovesTheMirrorBeforeIt() = runBlocking {
        mirror.memory().insert(MemoryRow(id = 77, title = "Gone", body = "Bye."))
        assertEquals(MemoryFailure.NO_REMOTE_ID, (ops.deleteMemory(77) as MemoryDeleteResult.Failed).reason)
        assertNotNull(mirror.memory().get(77))

        gateway.fail = true
        ids.learn("r-77", 77)
        assertEquals(MemoryFailure.REMOTE_WRITE, (ops.deleteMemory(77) as MemoryDeleteResult.Failed).reason)
        assertNotNull("a failed remote delete keeps the page on screen", mirror.memory().get(77))

        gateway.fail = false
        assertEquals(MemoryDeleteResult.Permanent(1), ops.deleteMemory(77))
        assertNull(mirror.memory().get(77))
        assertEquals("data.remove", gateway.calls.last().first)
    }

    @Test fun bulkDeletionStaysOnThePhoneAndLinkedRunsAreRefused() = runBlocking {
        mirror.memory().insert(MemoryRow(title = "A", body = "a"))
        val result = ops.deleteMemories(listOf(1L), 1)
        assertTrue(result is MemoryDeleteResult.UnsupportedLinked)
        assertEquals(1, mirror.memory().count())
    }
}
