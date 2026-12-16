package com.past9.phoneaos

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.RemoteAsk
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.system.AndroidPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The linked-computer fallback for a multi/custom ask is phone-first: no inline answer actions, one localized
 * open-on-phone action targeting the native chat card, the exclusive No option on the row, and answering that card
 * resolves the waiting question.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteAskFallbackTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun multiOrCustomRemoteAskIsPhoneFirstAndResolvesFromItsCard() = runBlocking {
        AndroidPhone(app)
        val db = AppDb.inMemory(app)
        val session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        nm.cancelAll()
        val result = async(Dispatchers.IO) {
            RemoteAsk.ask(app, "Which ones?", listOf("First", "Second"), timeoutMs = 8_000, session = session,
                multiple = true, allowCustom = true)
        }
        try {
            var notice: Notification? = null
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end && notice == null) {
                notice = shadowOf(nm).allNotifications.firstOrNull()
                if (notice == null) kotlinx.coroutines.delay(20)
            }
            assertNotNull("the question notification appeared", notice)
            val n = notice!!
            val titles = n.actions.orEmpty().map { it.title.toString() }
            assertEquals(listOf(app.getString(R.string.share_open_app)), titles)
            val action = n.actions.single()
            assertTrue(shadowOf(action.actionIntent).flags and PendingIntent.FLAG_MUTABLE == 0)
            val saved = shadowOf(action.actionIntent).savedIntent
            assertEquals(MainActivity::class.java.name, saved.component?.className)
            assertEquals("chat", saved.getStringExtra("open"))
            val itemId = saved.getLongExtra("chat_item", -1L)
            assertTrue("the notification opens the card row", itemId > 0)
            val meta = JSONObject(db.chat().get(itemId)!!.meta)
            val opts = meta.getJSONArray("options").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(listOf("First", "Second", "No"), opts)
            assertTrue(meta.getBoolean("multiple"))
            assertTrue(meta.getBoolean("allowCustom"))
            assertFalse("no inline answer broadcast action", n.actions.any { it.title.toString() == "First" })
            // The card answers through the same RemoteAsk row map the phone's chat uses.
            assertTrue(RemoteAsk.answerItem(itemId, "No"))
            assertEquals("No", result.await())
            assertEquals("No", JSONObject(db.chat().get(itemId)!!.meta).getString("answer"))
        } finally {
            runCatching { session.close() }
            runCatching { db.close() }
            nm.cancelAll()
        }
    }

    @Test fun structuredCardAnswerWritesAnswersAndCustomAndResolvesTheRemoteQuestion() = runBlocking {
        AndroidPhone(app)
        val db = AppDb.inMemory(app)
        val session = RemoteSession(app, Link("mesh-2", "dev-2", "pass", "Desk", emptyList(), 0), db)
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        nm.cancelAll()
        val result = async(Dispatchers.IO) {
            RemoteAsk.ask(app, "Which ones?", listOf("First", "Second"), timeoutMs = 8_000, session = session,
                multiple = true, allowCustom = true)
        }
        try {
            var itemId = -1L
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end && itemId < 0) {
                val n = shadowOf(nm).allNotifications.firstOrNull()
                val saved = n?.actions?.firstOrNull()?.let { shadowOf(it.actionIntent).savedIntent }
                if (saved != null) itemId = saved.getLongExtra("chat_item", -1L)
                if (itemId < 0) kotlinx.coroutines.delay(20)
            }
            assertTrue("the phone-first notification carries the card row", itemId > 0)
            val outcome = session.submitQuestionAnswer(itemId, QuestionAnswer(listOf("Second", "First"), "  mine  "))
            assertEquals(AnswerOutcome.Accepted("First, Second, Other: mine"), outcome)
            assertEquals("First, Second, Other: mine", result.await())
            val meta = JSONObject(db.chat().get(itemId)!!.meta)
            assertEquals("First, Second, Other: mine", meta.getString("answer"))
            assertEquals(listOf("First", "Second", "Other: mine"), meta.getJSONArray("answers").let { a -> (0 until a.length()).map { a.getString(it) } })
            assertEquals("mine", meta.getString("custom"))
        } finally {
            runCatching { session.close() }
            runCatching { db.close() }
            nm.cancelAll()
        }
    }
}
