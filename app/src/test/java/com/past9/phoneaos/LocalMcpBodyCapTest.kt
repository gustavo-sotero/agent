package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.runtime.LocalMcpServer
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket

class LocalMcpBodyCapTest {
    private fun context() = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) = Unit
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) = Unit
    }

    @Test fun aBodyOverTheCapIsRefusedBeforeItIsAllocated() {
        val server = LocalMcpServer("secret", { emptyList() }, { context() }, 0).start()
        try {
            Socket("127.0.0.1", server.boundPort).use { s ->
                s.soTimeout = 3_000
                val out = s.getOutputStream()
                out.write(
                    ("POST /mcp HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer secret\r\n" +
                        "Content-Length: 5000000\r\n\r\n").toByteArray()
                )
                out.flush()
                val first = BufferedReader(InputStreamReader(s.getInputStream())).readLine()
                assertTrue("expected a 413, got $first", first.contains("413"))
            }
        } finally {
            server.stop()
        }
    }
}
