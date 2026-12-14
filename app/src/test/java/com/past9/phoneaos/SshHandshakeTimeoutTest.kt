package com.past9.phoneaos

import com.past9.phoneaos.machines.Creds
import com.past9.phoneaos.machines.Machine
import com.past9.phoneaos.machines.Ssh
import com.past9.phoneaos.machines.SshException
import com.past9.phoneaos.machines.SshFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * A peer that accepts the connection and then says nothing must fail within the handshake bound instead of holding the
 * caller forever. The test uses 300 ms so it stays fast.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SshHandshakeTimeoutTest {
    @Test
    fun aSilentPeerFailsAtTheHandshakeBound() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                runCatching { server.accept() } .getOrNull()?.use { Thread.sleep(5_000) }
            }
            val machine = Machine(id = "m", name = "Silent", host = "127.0.0.1", port = server.localPort, user = "u")
            val started = System.currentTimeMillis()
            val failure = assertThrows(SshException::class.java) {
                Ssh.open(machine, Creds(password = "x", privateKey = null, passphrase = null), via = null, handshakeTimeoutMs = 300)
            }
            assertEquals(SshFailure.UNREACHABLE, failure.kind)
            assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 3_000)
        }
    }
}
