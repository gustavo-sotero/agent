package com.past9.phoneaos

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.clipboardPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only a picture counts: text on the clipboard offers no Paste row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardPictureTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val clipboard get() = ctx.getSystemService(ClipboardManager::class.java)
    private val image: Uri = Uri.parse("content://media/external/images/media/7")

    @Test
    fun textIsNotAPicture() {
        clipboard.setPrimaryClip(ClipData.newPlainText("note", "buy stamps"))
        assertNull(clipboardPicture(clipboard) { null })
    }

    @Test
    fun aPictureClipIsFound() {
        clipboard.setPrimaryClip(ClipData(ClipDescription("image", arrayOf("image/png")), ClipData.Item(image)))
        val found = clipboardPicture(clipboard) { null }
        assertEquals(image, found?.uri)
        assertEquals("image/png", found?.mime)
    }

    @Test
    fun theResolverTypeIsEnoughWhenTheClipDoesNotSayIt() {
        clipboard.setPrimaryClip(ClipData(ClipDescription("content", arrayOf("text/uri-list")), ClipData.Item(image)))
        val found = clipboardPicture(clipboard) { "image/jpeg" }
        assertEquals(image, found?.uri)
        assertEquals("image/jpeg", found?.mime)
    }

    @Test
    fun aNonImageUriIsRefused() {
        clipboard.setPrimaryClip(ClipData(ClipDescription("content", arrayOf("text/uri-list")), ClipData.Item(image)))
        assertNull(clipboardPicture(clipboard) { "text/plain" })
    }
}
