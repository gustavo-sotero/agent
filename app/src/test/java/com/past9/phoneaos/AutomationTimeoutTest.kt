package com.past9.phoneaos

import com.past9.phoneaos.automation.AutomationServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.Socket

class AutomationTimeoutTest {
    @Test fun aSilentClientIsClosedAtTheReadTimeout() {
        val server = AutomationServer(0).apply { readTimeoutMs = 200 }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        server.start(scope, { null }, { null })
        try {
            Socket("127.0.0.1", server.boundPort).use { s ->
                s.soTimeout = 3_000
                assertEquals("the server must close a client that never speaks", -1, s.getInputStream().read())
            }
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
