package com.past9.phoneaos

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.system.ReplyReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationReplyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val phone = AndroidPhone(app)

    private fun replyAction(n: Notification) = n.actions.orEmpty().firstOrNull {
        it.remoteInputs?.any { input -> input.resultKey == AndroidPhone.EXTRA_REPLY } == true
    }

    @Test fun aFinishedNoticeOffersOneTextReply() {
        phone.notify("Agent", "the answer", null, emptyList())
        val n = shadowOf(nm).allNotifications.single()
        val action = replyAction(n)
        assertNotNull("a plain notice can be answered from the shade", action)
        assertEquals("Reply", action!!.title.toString())
        assertEquals(1, action.remoteInputs!!.size)
        val input = action.remoteInputs!!.single()
        assertEquals(app.getString(R.string.chat_reply_hint), input.label.toString())
        assertEquals(AndroidPhone.ACTION_REPLY, shadowOf(action.actionIntent).savedIntent.action)
        val pi = shadowOf(action.actionIntent)
        assertEquals(ReplyReceiver::class.java.name, pi.savedIntent.component?.className)
    }

    @Test fun theReplyIntentIsTheOnlyMutableOne() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        phone.replyPosted("while you were away")
        val n = shadowOf(nm).allNotifications.single()
        val action = replyAction(n)!!
        val flags = shadowOf(action.actionIntent).flags
        assertTrue("the system fills the text", flags and PendingIntent.FLAG_MUTABLE != 0)
        val content = shadowOf(n.contentIntent).flags
        assertTrue("nothing else lets another app rewrite it", content and PendingIntent.FLAG_MUTABLE == 0)
    }

    @Test fun aBlankReplyOnlyClearsTheNotification() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        phone.replyPosted("the answer")
        assertEquals(1, shadowOf(nm).allNotifications.size)
        val intent = Intent()
        val results = Bundle().apply { putCharSequence(AndroidPhone.EXTRA_REPLY, "   ") }
        RemoteInput.addResultsToIntent(arrayOf(RemoteInput.Builder(AndroidPhone.EXTRA_REPLY).build()), intent, results)
        ReplyReceiver().onReceive(app, intent)
        Thread.sleep(200)
        assertEquals("a blank reply sends nothing and clears the shade", 0, shadowOf(nm).allNotifications.size)
    }

    @Test fun aNonBlankReplySendsItsTextAndClearsTheShade() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        phone.replyPosted("the answer")
        val sent = java.util.concurrent.LinkedBlockingQueue<String>()
        val original = ReplyReceiver.deliver
        ReplyReceiver.deliver = { _, text -> sent += text }
        try {
            val intent = Intent()
            val results = Bundle().apply { putCharSequence(AndroidPhone.EXTRA_REPLY, "  hello  ") }
            RemoteInput.addResultsToIntent(arrayOf(RemoteInput.Builder(AndroidPhone.EXTRA_REPLY).build()), intent, results)
            ReplyReceiver().onReceive(app, intent)
            assertEquals("the trimmed words reach the agent", "hello", sent.poll(2, java.util.concurrent.TimeUnit.SECONDS))
            assertNull("a reply is sent once", sent.poll())
            assertEquals("the shade is cleared before the turn runs", 0, shadowOf(nm).allNotifications.size)
        } finally { ReplyReceiver.deliver = original }
    }

    @Test fun aQuestionKeepsItsOptionsAndGetsNoTextField() {
        phone.notify("Agent", "which one?", 42, listOf("One", "Two"))
        val n = shadowOf(nm).allNotifications.single()
        assertNull(replyAction(n))
        assertEquals(listOf("One", "Two"), n.actions.orEmpty().map { it.title.toString() })
    }

    @Test fun textIsReadFromTheRemoteInputResults() {
        val intent = Intent()
        val results = Bundle().apply { putCharSequence(AndroidPhone.EXTRA_REPLY, "  hello  ") }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(AndroidPhone.EXTRA_REPLY).build()), intent, results,
        )
        assertEquals("  hello  ", ReplyReceiver().textOf(intent))
    }

    @Test fun noResultsMeansNoText() {
        assertNull(ReplyReceiver().textOf(Intent()))
    }
}
