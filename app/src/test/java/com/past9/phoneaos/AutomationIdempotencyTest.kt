package com.past9.phoneaos

import com.past9.phoneaos.automation.AutomationIdempotency
import com.past9.phoneaos.automation.AutomationRoutine
import com.past9.phoneaos.automation.AutomationRuns
import com.past9.phoneaos.automation.AutomationServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AutomationIdempotencyTest {
    private val token = "abc123def456"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: AutomationServer? = null
    private val fired = AtomicInteger(0)
    private val instructed = AtomicInteger(0)
    private val routines = listOf(
        AutomationRoutine(1, "Morning brief", true, "Every day at 07:00"),
        AutomationRoutine(2, "Night shift", true, "Every day at 23:00"),
    )

    @Before fun reset() { AutomationRuns.clear(); fired.set(0); instructed.set(0) }
    @After fun stopIt() { server?.stop(); scope.cancel() }

    private fun start(store: AutomationIdempotency = AutomationIdempotency()): String {
        val s = AutomationServer(0, store)
        s.start(scope, { token }, {
            AutomationServer.Handlers(
                allowed = { true }, routines = { routines },
                fire = { r, _ -> fired.incrementAndGet(); AutomationRuns.start("run").also { AutomationRuns.finish(it, "Fired ${r.name}.") } },
                instruct = { instructed.incrementAndGet(); AutomationRuns.start("instruction").also { AutomationRuns.finish(it, "Answered.") } },
                run = { id -> AutomationRuns.get(id) },
            )
        })
        server = s
        return s.url
    }

    private fun call(base: String, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 5000; c.readTimeout = 5000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        return code to text
    }

    @Test fun retryWithSameClientMessageIdReturnsTheSameRunAndFiresOnce() {
        val base = start()
        val body = """{"name":"Morning brief","context":"night","clientMessageId":"msg-1"}"""
        val (c1, b1) = call(base, "POST", "/v1/routines/run", body)
        val (c2, b2) = call(base, "POST", "/v1/routines/run", body)
        assertEquals(200, c1); assertEquals(200, c2)
        assertEquals(JSONObject(b1).getString("runId"), JSONObject(b2).getString("runId"))
        assertEquals(1, fired.get())
    }

    @Test fun changedPayloadOrKindWithSameIdConflicts() {
        val base = start()
        val (c1, _) = call(base, "POST", "/v1/routines/run", """{"id":1,"context":"a","clientMessageId":"same"}""")
        assertEquals(200, c1)
        val (c2, b2) = call(base, "POST", "/v1/routines/run", """{"id":1,"context":"b","clientMessageId":"same"}""")
        assertEquals(409, c2); assertTrue(b2.contains("clientMessageId"))
        val (c3, _) = call(base, "POST", "/v1/instruction", """{"text":"hello","clientMessageId":"same"}""")
        assertEquals(409, c3)
        assertEquals(1, fired.get()); assertEquals(0, instructed.get())
    }

    @Test fun instructionRetriesAreIdempotentAndNoIdBehavesAsBefore() {
        val base = start()
        val body = """{"text":"check mail","clientMessageId":"i-1"}"""
        val (c1, b1) = call(base, "POST", "/v1/instruction", body)
        val (c2, b2) = call(base, "POST", "/v1/instruction", body)
        assertEquals(200, c1); assertEquals(JSONObject(b1).getString("runId"), JSONObject(b2).getString("runId")); assertEquals(1, instructed.get())
        val (c3, _) = call(base, "POST", "/v1/instruction", """{"text":"check mail"}""")
        val (c4, _) = call(base, "POST", "/v1/instruction", """{"text":"check mail"}""")
        assertEquals(200, c3); assertEquals(200, c4); assertEquals(3, instructed.get())
    }

    @Test fun expiredIdsRunAgain() {
        val now = AtomicLong(1_000_000L)
        val base = start(AutomationIdempotency(clock = { now.get() }))
        val body = """{"name":"Morning brief","clientMessageId":"old"}"""
        val (c1, b1) = call(base, "POST", "/v1/routines/run", body)
        now.addAndGet(24 * 60 * 60 * 1000L + 1)
        val (c2, b2) = call(base, "POST", "/v1/routines/run", body)
        assertEquals(200, c1); assertEquals(200, c2)
        assertTrue(JSONObject(b1).getString("runId") != JSONObject(b2).getString("runId"))
        assertEquals(2, fired.get())
    }

    @Test fun idsSurviveServerRestartThroughTheFile() {
        val file = File.createTempFile("automation-idem", ".json")
        try {
            val base1 = start(AutomationIdempotency(file))
            val body = """{"name":"Morning brief","clientMessageId":"persist-1"}"""
            val (c1, b1) = call(base1, "POST", "/v1/routines/run", body)
            assertEquals(200, c1)
            server?.stop()
            server = null
            val base2 = start(AutomationIdempotency(file))
            val (c2, b2) = call(base2, "POST", "/v1/routines/run", body)
            assertEquals(200, c2)
            assertEquals(JSONObject(b1).getString("runId"), JSONObject(b2).getString("runId"))
            assertEquals(1, fired.get())
        } finally { file.delete() }
    }

    @Test fun authStillRequiredWithClientMessageId() {
        val base = start()
        val c = URL(base + "/v1/routines/run").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { it.write("""{"name":"Morning brief","clientMessageId":"x"}""".toByteArray()) }
        assertEquals(401, c.responseCode); c.disconnect()
        assertEquals(0, fired.get())
    }
}
