package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.capture.ACTION_CAPTURE
import com.past9.phoneaos.capture.CaptureWidgetProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The widget's whole contract: one tap asks the app for the capture sheet, and nothing else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureWidgetTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theButtonOpensTheCaptureSheet() {
        val request = CaptureWidgetProvider.request(ctx)
        assertEquals(ACTION_CAPTURE, request.action)
        assertEquals(MainActivity::class.java.name, request.component?.className)
        assertNotNull(CaptureWidgetProvider.intent(ctx))
    }

    @Test
    fun theWidgetInflates() {
        assertNotNull(CaptureWidgetProvider.views(ctx))
    }
}
