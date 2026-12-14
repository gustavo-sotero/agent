package com.past9.phoneaos.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Socket

/** The pairing listener is a timed window: two connections at most, and it closes itself when the window ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = WatchApp::class)
class WatchLanWindowTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun fresh() { WatchLanPair.stop(); WatchLanPair.windowMs = 1_500L }
    @After fun stop() { WatchLanPair.stop(); WatchLanPair.windowMs = 120_000L }

    @Test fun capsConnectionsAndClosesItselfWhenTheWindowEnds() {
        WatchLanPair.start(ctx)
        val port = serverPort()
        val first = Socket("127.0.0.1", port)
        val second = Socket("127.0.0.1", port)
        // The ceiling is two: the third is accepted by the OS backlog and then closed without being read.
        val third = Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 1_000
            runCatching { s.getInputStream().read() }.getOrDefault(-2)
        }
        assertTrue("the third connection must be closed", third < 0)

        val deadline = System.currentTimeMillis() + 6_000
        var refused = false
        while (System.currentTimeMillis() < deadline) {
            refused = runCatching { Socket("127.0.0.1", port).close() }.isFailure
            if (refused) break
            Thread.sleep(50)
        }
        assertTrue("the listener still accepted after its window", refused)
        first.close(); second.close()
    }

    private fun serverPort(): Int {
        val f = WatchLanPair::class.java.getDeclaredField("server").apply { isAccessible = true }
        return (f.get(WatchLanPair) as java.net.ServerSocket).localPort
    }
}
