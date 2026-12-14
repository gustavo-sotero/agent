package com.past9.phoneaos

import com.past9.phoneaos.tools.readCapped
import com.past9.phoneaos.tools.pdfTextFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** A picked file is read up to a hard cap, with an honest note when there was more. */
class FileToolsCapTest {
    @Test
    fun readsAtMostTheCapAndFlagsATruncatedStream() {
        val capped = readCapped(ByteArrayInputStream(ByteArray(100) { it.toByte() }), 40)
        assertEquals(40, capped.bytes.size)
        assertTrue(capped.truncated)

        val whole = readCapped(ByteArrayInputStream(ByteArray(10) { it.toByte() }), 40)
        assertEquals(10, whole.bytes.size)
        assertFalse(whole.truncated)

        val exact = readCapped(ByteArrayInputStream(ByteArray(40) { it.toByte() }), 40)
        assertEquals(40, exact.bytes.size)
        assertFalse("nothing follows the last byte", exact.truncated)
    }

    @Test
    fun aCapInTheMiddleOfAUtf8SequenceDoesNotThrow() {
        val bytes = "aé".toByteArray(Charsets.UTF_8) // 'é' is two bytes; the cap keeps only its first
        val capped = readCapped(ByteArrayInputStream(bytes), 2)
        assertFalse(capped.bytes.decodeToString().isEmpty())
    }

    @Test
    fun pdfTextIsReadFromTheRawStream() {
        val pdf = "%PDF-1.4\nstream\nBT (hello) Tj ET\nendstream\n%%EOF".toByteArray()
        assertTrue(pdfTextFrom(pdf).contains("hello"))
    }
}
