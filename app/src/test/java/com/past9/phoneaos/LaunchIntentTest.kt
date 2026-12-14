package com.past9.phoneaos

import android.content.Intent
import android.net.Uri
import com.past9.phoneaos.system.LaunchIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The launch intent is consumed once: a rotation must not navigate twice or put shared text back in the draft. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchIntentTest {
    private fun everyLaunchExtra(): Intent = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_TEXT, "shared text")
        putExtra(Intent.EXTRA_SUBJECT, "subject")
        putExtra("open", "tasks")
        putExtra("person", "7")
        putExtra("miniapp", "app-1")
        putExtra("url", "https://example.com")
        putExtra("reminder_fsi", true)
        data = Uri.parse("agent://pair?code=abc")
    }

    @Test
    fun consumeRemovesEveryLaunchExtra() {
        val clean = LaunchIntent.consumed(everyLaunchExtra())
        assertNull(clean.action)
        assertNull(clean.data)
        assertTrue(clean.extras == null || clean.extras!!.isEmpty)
        for (key in LaunchIntent.KEYS) assertFalse(clean.hasExtra(key))
    }

    @Test
    fun consumeIsIdempotent() {
        val once = LaunchIntent.consumed(everyLaunchExtra())
        val twice = LaunchIntent.consumed(once)
        assertEquals(once.action, twice.action)
        assertEquals(once.data, twice.data)
        assertTrue(twice.extras == null || twice.extras!!.isEmpty)
    }

    @Test
    fun aCaptureIntentIsConsumedToo() {
        val capture = Intent(com.past9.phoneaos.capture.ACTION_CAPTURE).apply {
            putExtra(com.past9.phoneaos.capture.EXTRA_CAPTURE_TEXT, "buy milk")
        }
        val clean = LaunchIntent.consumed(capture)
        assertNull(clean.action)
        assertFalse(clean.hasExtra(com.past9.phoneaos.capture.EXTRA_CAPTURE_TEXT))
    }
}
