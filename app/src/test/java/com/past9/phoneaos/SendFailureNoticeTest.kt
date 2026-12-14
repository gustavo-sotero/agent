package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.notifySendFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A send that fails while the user is not looking at the chat (audit C.6). The box's own error only exists inside the
 * chat, so anywhere else the phone has to say it — once, in the app's language, and never while the chat is on screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SendFailureNoticeTest {
    private lateinit var app: Application
    private val said = mutableListOf<Pair<String, String>>()

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        said.clear()
    }

    @Test fun aFailureAwayFromTheChatIsPosted() {
        notifySendFailure(app, false) { title, body -> said += title to body }
        assertEquals(1, said.size)
        assertEquals(app.getString(R.string.chat_send_failed_title), said[0].first)
        assertEquals(app.getString(R.string.chat_send_failed_body), said[0].second)
        // The body names where the words still are, so the notice is actionable rather than a dead end.
        assertTrue(said[0].second.contains("chat", ignoreCase = true))
    }

    @Test fun aFailureInsideTheChatStaysInTheBox() {
        notifySendFailure(app, true) { title, body -> said += title to body }
        assertTrue(said.isEmpty())
    }

    @Test fun aFailureAwayFromTheChatNamesTheChat() {
        // The notice is actionable only if it says which conversation to open (C.6).
        notifySendFailure(app, false, "Kitchen") { title, body -> said += title to body }
        assertEquals(1, said.size)
        assertEquals(app.getString(R.string.chat_send_failed_named, "Kitchen"), said[0].second)
        assertTrue(said[0].second.contains("Kitchen"))
    }

    @Test fun aFailureWithNoRouteYetStillPosts() {
        // Nothing is on screen that could show the box's own error, so the phone says it.
        notifySendFailure(app, false) { title, body -> said += title to body }
        assertEquals(1, said.size)
    }
}
