package com.past9.phoneaos.maintenance

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftExpiryTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun deletesOnlyOldTxtDrafts() {
        val dir = File(ctx.filesDir, "drafts-expiry-${System.nanoTime()}").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val oldTxt = File(dir, "old.txt").apply { writeText("x"); setLastModified(now - 8L * 24 * 60 * 60 * 1000) }
        val newTxt = File(dir, "new.txt").apply { writeText("x") }
        val oldPng = File(dir, "old.png").apply { writeText("x"); setLastModified(now - 8L * 24 * 60 * 60 * 1000) }
        assertEquals(1, DraftExpiry.pruneOldDrafts(dir, now))
        assertFalse(oldTxt.exists())
        assertTrue(newTxt.exists())
        assertTrue(oldPng.exists())
        assertEquals(0, DraftExpiry.pruneOldDrafts(File(dir, "missing"), now))
        dir.deleteRecursively()
    }
}
