package com.past9.phoneaos

import com.past9.phoneaos.agent.postJson
import com.past9.phoneaos.agent.sharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ProviderCancellationTest {
    @Test fun cancellingTheCallReleasesTheSocket() {
        runBlocking {
            val server = MockWebServer()
            server.enqueue(MockResponse().setBody("{}").setBodyDelay(30, TimeUnit.SECONDS))
            server.start()
            val started = System.currentTimeMillis()
            val job = launch(Dispatchers.IO) { postJson(sharedHttp, server.url("/").toString(), emptyMap(), JSONObject()) }
            delay(250)
            job.cancelAndJoin()
            assertTrue("cancel took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 3_000)
            runCatching { server.shutdown() }
        }
    }

    @Test fun a500StillRetriesThenSucceeds() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"nope"}}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        server.start()
        val res = postJson(sharedHttp, server.url("/").toString(), emptyMap(), JSONObject())
        assertEquals(true, res.getBoolean("ok"))
        assertEquals(2, server.requestCount)
        server.shutdown()
    }
}
