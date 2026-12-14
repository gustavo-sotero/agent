package com.past9.phoneaos

import com.past9.phoneaos.data.DraftFiles
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Drafts are read once, off the composition path, and a late preload never overwrites what the user typed. */
class DraftPreloadTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun aCellStartsEmptyAndThePreloadFillsIt() = runTest {
        val dir = tmp.newFolder("drafts")
        java.io.File(dir, java.net.URLEncoder.encode("main", "UTF-8") + ".txt").writeText("saved words")
        val files = DraftFiles(dir)
        // The cell no longer blocks on the disk: it is empty until the preload runs.
        assertEquals("", files.cell("main").value)
        files.preload()
        assertEquals("saved words", files.cell("main").value)
    }

    @Test
    fun aPreloadDoesNotOverwriteTyping() = runTest {
        val dir = tmp.newFolder("drafts")
        java.io.File(dir, java.net.URLEncoder.encode("main", "UTF-8") + ".txt").writeText("saved words")
        val files = DraftFiles(dir)
        files.cell("main").value = "typed now"
        files.preload()
        assertEquals("typed now", files.cell("main").value)
        files.flush()
    }
}
