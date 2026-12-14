package com.past9.phoneaos

import com.past9.phoneaos.remote.MediaFiles
import com.past9.phoneaos.remote.MediaServe
import com.past9.phoneaos.remote.ShownFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The loopback media server serves a phone's own player. Four concurrent reads are the cap; with all four held open a
 * fifth client must be told to come back instead of the accept loop spawning without bound.
 */
class MediaServeConcurrencyTest {
    @Test(timeout = 30_000)
    fun theFifthClientIsRefusedWhileFourAreBusy() {
        val dir: File = Files.createTempDirectory("media-serve").toFile()
        val files = MediaFiles(dir, chunk = 1024)
        val info = ShownFile(chat = "c", token = "t", name = "f.bin", mime = "application/octet-stream", kind = "file", size = 64)
        files.note(info)
        val entered = CountDownLatch(4)
        val release = CountDownLatch(1)
        val serve = MediaServe(files) { _, _, count ->
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            ByteArray(count)
        }.start()
        val held = mutableListOf<Socket>()
        try {
            val path = serve.url("t")!!.removePrefix("http://127.0.0.1:${serve.port}")
            repeat(4) {
                val socket = Socket("127.0.0.1", serve.port)
                socket.getOutputStream().apply {
                    write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
                    flush()
                }
                held += socket
            }
            assertTrue("four handlers should be inside the read", entered.await(10, TimeUnit.SECONDS))

            Socket("127.0.0.1", serve.port).use { fifth ->
                fifth.soTimeout = 5_000
                fifth.getOutputStream().apply {
                    write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
                    flush()
                }
                assertEquals("HTTP/1.1 503 Service Unavailable", fifth.getInputStream().bufferedReader().readLine())
            }
        } finally {
            release.countDown()
            held.forEach { runCatching { it.close() } }
            serve.stop()
            dir.deleteRecursively()
        }
    }
}
