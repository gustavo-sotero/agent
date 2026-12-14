package com.past9.phoneaos

import android.graphics.Bitmap
import com.past9.phoneaos.ui.screens.previewCache
import com.past9.phoneaos.ui.screens.previewOf
import com.past9.phoneaos.ui.screens.sampleSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

/** A card preview is sampled down to about 1080 px wide and recent decodes are reused. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenshotSampleTest {
    @Test
    fun samplesByPowersOfTwoUntilAboutOneThousandEightyWide() {
        assertEquals(2, sampleSize(4000, 3000, 1080))
        assertEquals(1, sampleSize(800, 600, 1080))
        assertEquals(1, sampleSize(1080, 2000, 1080))
        assertEquals(2, sampleSize(2160, 4000, 1080))
    }

    @Test
    fun aDecodedPreviewStaysAtOrBelowOneThousandEightyWide() {
        val file = File.createTempFile("card-preview", ".png")
        try {
            val source = Bitmap.createBitmap(2160, 1440, Bitmap.Config.ARGB_8888)
            FileOutputStream(file).use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
            previewCache.clear()
            val preview = previewOf(file)
            assertNotNull("the PNG decodes", preview)
            assertTrue("decoded at ${preview!!.width}px", preview.width <= 1080)
        } finally {
            file.delete()
            previewCache.clear()
        }
    }

    @Test
    fun theCacheKeepsThreePreviewsAndEvictsTheOldest() {
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        previewCache.clear()
        (1..4).forEach { previewCache["k$it"] = bitmap }
        assertEquals(3, previewCache.size)
        assertFalse(previewCache.containsKey("k1"))
        assertTrue(previewCache.containsKey("k4"))
        previewCache.clear()
    }
}
