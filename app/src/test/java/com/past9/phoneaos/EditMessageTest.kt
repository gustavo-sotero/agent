package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.*
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditMessageTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: LlmProvider) = AgentRuntime(ApplicationProvider.getApplicationContext(), db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })
    private suspend fun waitIdle(rt: AgentRuntime) { withTimeout(15_000) { rt.awaitIdle() } }

    @Test fun editReplacesTheSameRowAndRunsOneNewAnswer() = runBlocking {
        val rt = runtime(ScriptedProvider(say("first"), say("second")))
        rt.send("hello")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        val createdAt = user.createdAt
        assertEquals("first", db.chat().items().single { it.kind == "agent" }.text)

        assertTrue(rt.editAndResend(user.id, "  hello again  "))
        waitIdle(rt)
        val items = db.chat().items()
        assertEquals(1, items.count { it.kind == "user" })
        val edited = items.single { it.kind == "user" }
        assertEquals(user.id, edited.id)
        assertEquals(createdAt, edited.createdAt)
        assertEquals("hello again", edited.text)
        assertTrue(edited.meta.contains("editedAt"))
        assertEquals("second", items.single { it.kind == "agent" }.text)
        assertNotNull(db.chat().get(user.id))
    }

    @Test fun blankAndUnchangedEditsDoNothing() = runBlocking {
        val rt = runtime(ScriptedProvider(say("answer")))
        rt.send("hello")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        assertFalse(rt.editAndResend(user.id, "   "))
        assertFalse(rt.editAndResend(user.id, "hello"))
        assertEquals("hello", db.chat().get(user.id)!!.text)
        assertEquals("answer", db.chat().items().single { it.kind == "agent" }.text)
    }

    @Test fun editKeepsThePhotoAndTheAttachmentSuffix() = runBlocking {
        val photo = java.io.File.createTempFile("photo", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val rt = runtime(ScriptedProvider(say("answer")))
        val suffix = "\n\n[Attached document: notes.txt]\nbody"
        rt.send("look at this" + suffix, images = listOf(photo.absolutePath))
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        assertTrue(rt.editAndResend(user.id, "look closer"))
        waitIdle(rt)
        val edited = db.chat().get(user.id)!!
        assertEquals("look closer" + suffix, edited.text)
        val images = org.json.JSONObject(edited.meta).getJSONArray("images")
        assertEquals(photo.absolutePath, images.getString(0))
        assertEquals(1, db.chat().items().count { it.kind == "user" })
        photo.delete()
        Unit
    }

    @Test fun aMissingOrNonUserRowIsRefused() = runBlocking {
        val rt = runtime(ScriptedProvider(say("answer")))
        rt.send("hello")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        val agent = db.chat().items().single { it.kind == "agent" }
        assertFalse(rt.editAndResend(agent.id, "rewritten"))
        assertFalse(rt.editAndResend(9_999, "rewritten"))
        assertEquals("answer", db.chat().get(agent.id)!!.text)
        assertEquals("hello", db.chat().get(user.id)!!.text)
    }

    @Test fun editingDeletesTheOldTurns() = runBlocking {
        val rt = runtime(ScriptedProvider(say("first"), say("second")))
        rt.send("hello")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        val oldTurns = db.chat().turnsOf(user.id).map { it.id }
        assertTrue("the first run left a transcript", oldTurns.isNotEmpty())
        assertTrue(rt.editAndResend(user.id, "hello again"))
        waitIdle(rt)
        val left = db.chat().turnsOf(user.id).map { it.id }
        assertTrue("the old transcript is gone", left.none { it in oldTurns })
        assertTrue("the new run has its own transcript", left.isNotEmpty())
        val editedAt = org.json.JSONObject(db.chat().get(user.id)!!.meta).optLong("editedAt", 0)
        assertTrue(editedAt > 0)
    }

    @Test fun theOtherSuffixMarkersSurviveToo() = runBlocking {
        val rt = runtime(ScriptedProvider(say("one"), say("two")))
        val shared = "\n\n[Shared with you from someone]"
        rt.send("forwarded" + shared)
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        assertTrue(rt.editAndResend(user.id, "new words"))
        waitIdle(rt)
        assertEquals("new words" + shared, db.chat().get(user.id)!!.text)

        val sheet = com.past9.phoneaos.assist.AssistMessage.MARK
        val rt2 = runtime(ScriptedProvider(say("one"), say("two")))
        rt2.send("screen question" + sheet)
        waitIdle(rt2)
        val user2 = db.chat().items().last { it.kind == "user" }
        assertTrue(rt2.editAndResend(user2.id, "better question"))
        waitIdle(rt2)
        assertEquals("better question" + sheet, db.chat().get(user2.id)!!.text)
    }
}
