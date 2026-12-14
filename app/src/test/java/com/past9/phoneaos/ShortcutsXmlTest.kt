package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.capture.ACTION_CAPTURE
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The static shortcut a launcher shows on a long press: exactly one, and it asks for the capture sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShortcutsXmlTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun thereIsOneShortcutAndItCaptures() {
        val parser = ctx.resources.getXml(R.xml.shortcuts)
        var shortcuts = 0
        var action: String? = null
        var target: String? = null
        var event = parser.next()
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                when (parser.name) {
                    "shortcut" -> shortcuts++
                    "intent" -> {
                        action = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "action")
                        target = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "targetClass")
                    }
                }
            }
            event = parser.next()
        }
        assertEquals(1, shortcuts)
        assertEquals(ACTION_CAPTURE, action)
        assertEquals(MainActivity::class.java.name, target)
    }
}
