package com.past9.phoneaos

import com.past9.phoneaos.wear.readAudio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** A watch that stops sending mid-take must not hold the reader forever. */
class WatchAudioReadTest {
    private class Stalled : InputStream() {
        val closed = AtomicBoolean(false)
        override fun read(): Int {
            while (!closed.get()) Thread.sleep(10)
            throw IOException("closed")
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int = read()
        override fun close() { closed.set(true) }
    }

    @Test
    fun aStalledTakeFailsWithinTheDeadlineAndClosesTheStream() {
        val stalled = Stalled()
        val started = System.currentTimeMillis()
        assertThrows(IOException::class.java) { readAudio(stalled, timeoutMs = 100) }
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 2_000)
        assertTrue(stalled.closed.get())
    }

    @Test
    fun aNormalTakeReturnsItsBytes() {
        val bytes = ByteArray(10) { it.toByte() }
        assertArrayEquals(bytes, readAudio(ByteArrayInputStream(bytes), timeoutMs = 1_000))
    }
}
