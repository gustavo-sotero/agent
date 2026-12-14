package com.past9.phoneaos.capture

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A capture is read once, its bad extras are ignored, and what is left cannot capture again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureIntentTest {
    private fun capture(text: String = "", due: Long? = null) = Intent(Intent.ACTION_MAIN)
        .setAction(ACTION_CAPTURE)
        .putExtra(EXTRA_CAPTURE_TEXT, text)
        .apply { if (due != null) putExtra(EXTRA_CAPTURE_DUE, due) }

    @Test
    fun onlyTheCaptureActionCounts() {
        assertTrue(CaptureIntent.isCapture(capture("Milk")))
        assertFalse(CaptureIntent.isCapture(Intent(Intent.ACTION_SEND)))
        assertFalse(CaptureIntent.isCapture(null))
    }

    @Test
    fun theTextAndTheDueAreRead() {
        val due = 1_788_000_000_000
        val intent = capture("  Call the dentist  ", due)
        assertEquals("Call the dentist", CaptureIntent.text(intent))
        assertEquals(due, CaptureIntent.due(intent))
    }

    @Test
    fun aMissingDueStaysMissing() {
        assertNull(CaptureIntent.due(capture("Milk")))
        assertNull(CaptureIntent.due(null))
    }

    @Test
    fun aMalformedDueIsIgnoredRatherThanCrashing() {
        val intent = capture("Milk").apply { putExtra(EXTRA_CAPTURE_DUE, "tomorrow") }
        assertNull(CaptureIntent.due(intent))
        assertNull(CaptureIntent.due(capture("Milk", -5)))
    }

    @Test
    fun theTextIsCapped() {
        assertEquals(CaptureNav.MAX_TEXT, CaptureIntent.text(capture("x".repeat(5_000))).length)
    }

    @Test
    fun theCleanedIntentCannotCaptureAgain() {
        val original = capture("Milk", 1_788_000_000_000)
        val clean = CaptureIntent.cleaned(original)!!
        assertFalse(CaptureIntent.isCapture(clean))
        assertEquals(Intent.ACTION_MAIN, clean.action)
        assertFalse(clean.hasExtra(EXTRA_CAPTURE_TEXT))
        assertFalse(clean.hasExtra(EXTRA_CAPTURE_DUE))
        assertEquals("", CaptureIntent.text(clean))
        assertNull(CaptureIntent.due(clean))
        // The original is left as it was: cleaning returns a copy, so a caller cannot corrupt the delivered intent.
        assertTrue(CaptureIntent.isCapture(original))
    }
}
