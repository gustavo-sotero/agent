package com.past9.phoneaos

import com.past9.phoneaos.ui.plainForCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What leaves the app as text: no syntax noise, no app-made attachment blocks, meaning kept. */
class PlainForCopyTest {
    @Test
    fun boldItalicAndCodeLoseTheirMarkers() {
        assertEquals("Bold, italic and code.", plainForCopy("**Bold**, *italic* and `code`."))
    }

    @Test
    fun aHeadingLosesItsHashes() {
        assertEquals("The plan\nThen the work.", plainForCopy("# The plan\nThen the work."))
    }

    @Test
    fun aLinkKeepsItsLabelOnly() {
        assertEquals("Read the notes.", plainForCopy("Read the [notes](https://example.com/a?b=1)."))
    }

    @Test
    fun aTableBecomesRowsOfFields() {
        val table = "| Day | Cost |\n| --- | ---: |\n| Mon | 4 |\n| Tue | 6 |"
        assertEquals("Day · Cost\nMon · 4\nTue · 6", plainForCopy(table))
    }

    @Test
    fun aCodeBlockKeepsItsContent() {
        assertEquals("Run this:\nls -la\nThen stop.", plainForCopy("Run this:\n```\nls -la\n```\nThen stop."))
    }

    @Test
    fun syntheticBlocksAreDropped() {
        val text = "Here it is.\n\n[[image:/a.jpg]]\n\n[Attached document: report.pdf]"
        assertEquals("Here it is.", plainForCopy(text))
        assertEquals("Sent already.", plainForCopy("Sent already.\n\n[Shared with you from Ana]"))
        assertEquals("Done.", plainForCopy("Done.\n\n[Assistant sheet: a table]"))
    }

    @Test
    fun bulletsAndParagraphsSurvive() {
        assertEquals("Shopping\n- milk\n- bread\n\nThat is all.", plainForCopy("Shopping\n- milk\n- bread\n\nThat is all."))
    }

    @Test
    fun userTextThatLooksLikeAMarkerSurvives() {
        assertTrue(plainForCopy("The [bracketed] words stay.").contains("[bracketed]"))
        assertTrue(plainForCopy("See [[the plan]] for more.").contains("[[the plan]]"))
    }

    @Test
    fun aGeneratedUiIsNotCopiedAsCode() {
        val text = "Before.\n```openui-lang\nroot = Stack([note])\n```\nAfter."
        val plain = plainForCopy(text)
        assertFalse(plain.contains("root ="))
        assertTrue(plain.contains("Before."))
    }
}
