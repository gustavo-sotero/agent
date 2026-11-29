package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.DataOps
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.tools.TaskAddTool
import com.past9.phoneaos.tools.TaskUpdateTool
import com.past9.phoneaos.triggers.ReminderEscalation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The mirror contract for a task's reminder (A8): the ring length an agent writes comes back from the computer
 * unchanged, and a linked edit is written to the computer's copy - never to the phone's own database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteRowsTest {
    private lateinit var ctx: android.content.Context
    private lateinit var phone: AppDb
    private lateinit var linked: AppDb
    private val ids = RemoteIds()

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before
    fun setUp() = runBlocking(Dispatchers.IO) {
        ctx = ApplicationProvider.getApplicationContext()
        phone = AppDb.inMemory(ctx)
        linked = AppDb.inMemory(ctx)
        phone.clearAllTables()
        linked.clearAllTables()
    }

    /** The agent writes a 20 s ring; the computer echoes the row; the phone reads the same 20 s back. */
    @Test
    fun ringMsRoundTripsThroughToolsAndRemote() = runBlocking(Dispatchers.IO) {
        TaskAddTool(phone.tasks()).run(JSONObject().put("title", "Stand-up").put("owner", "user")
            .put("reminder", "insistent").put("ring_ms", 20_000), toolCtx)
        val added = phone.tasks().openTasks().single { it.title == "Stand-up" }
        assertEquals(20_000, added.reminderRingMs)

        // The computer's echo carries the computer's own id for the row, and every reminder field with it.
        val wire = RemoteRows.taskInput(added, ids)
        val echoed = JSONObject(wire.toString()).put("id", "r-standup")
        val back = RemoteRows.task(echoed, ids)
        assertEquals(20_000, back.reminderRingMs)
        assertEquals(ReminderEscalation.INSISTENT, back.reminder)
        assertNull(back.reminderSound)

        // A later update that says nothing about the ring keeps the stored 20 s instead of resetting it to 3.5 s.
        TaskUpdateTool(phone.tasks()).run(JSONObject().put("id", added.id).put("title", "Stand-up at nine"), toolCtx)
        assertEquals(20_000, phone.tasks().task(added.id)!!.reminderRingMs)
        // And a row read back without the field keeps the delivered default, not zero.
        val old = RemoteRows.task(JSONObject().put("id", "r-old").put("title", "Old task").put("createdAt", 1_700_000_000_000L), ids)
        assertEquals(3_500, old.reminderRingMs)
    }

    /**
     * A linked edit stays behind the DataOps guard: it lands in the computer's copy (linked.db), and the phone's own
     * task is not touched. A row the computer has never named cannot be pushed as an update either - the mirror does
     * not invent an identity for it.
     */
    @Test
    fun aLinkedMutationIsWrittenOnTheComputerAndNeverOnThePhone() = runBlocking(Dispatchers.IO) {
        val own = TaskRow(id = 77, title = "Phone task", owner = "user", createdAt = 1_700_000_000_000L)
        phone.tasks().insertTask(own)
        linked.tasks().insertTask(own)

        val session = RemoteSession(ctx, Link(meshId = "", deviceId = "d1", pass = "unused", nodeName = "Computer",
            brains = emptyList(), pairedAt = 0), linked)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ops = DataOps(ctx, session, scope)

        val edited = own.copy(title = "Edited on the phone", reminderRingMs = 20_000,
            reminder = ReminderEscalation.INSISTENT, updatedAt = System.currentTimeMillis())
        ops.updateTask(edited)
        // updateTask writes the computer's copy in our scope; the network upsert is allowed to fail on its own.
        withTimeout(5_000) {
            while (linked.tasks().task(77)?.title != "Edited on the phone") delay(10)
        }
        assertEquals(20_000, linked.tasks().task(77)!!.reminderRingMs)
        assertEquals("the phone's own row is the mirror's source, not its target", "Phone task", phone.tasks().task(77)!!.title)

        // The computer has no id for row 77: nothing is addressed as an update on that computer.
        assertNull(ids.remote(77))
        val wire = RemoteRows.taskInput(edited, ids)
        assertFalse("an unmapped local id is never sent as a computer id", wire.has("id"))
        // An inbound linked row without an id is refused rather than guessed into a new local row.
        assertThrows(org.json.JSONException::class.java) { RemoteRows.task(JSONObject().put("title", "no id"), ids) }
        assertTrue(phone.tasks().allTasks().isNotEmpty())
        // The failed upsert writes its "couldn't save" notice into the linked copy on the session's own scope.
        delay(250)
    }
}
