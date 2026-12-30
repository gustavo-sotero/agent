package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.ui.screens.GuardianServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuardianServerTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer().also { it.start() }
    }

    @Test fun unlinkedServerReturnsEmptyWithoutRequests() = runBlocking {
        val data = GuardianServer.load(settings)
        assertTrue(data.subscriptions.isEmpty())
        assertTrue(data.obligations.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun linkedServerLoadsSubscriptionsWithPriceHistoryAndObligations() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok-guardian")
        server.enqueue(MockResponse().setBody("""{"subscriptions":[{"id":"sub-1","name":"Cloud","amountCents":999,"currency":"EUR","billingCycle":"monthly","renewalAt":"2027-01-02T00:00:00Z","status":"active","priceHistory":[{"amountCents":799,"currency":"EUR"},{"amountCents":999,"currency":"EUR"}]}]}"""))
        server.enqueue(MockResponse().setBody("""{"obligations":[{"id":"ob-1","title":"Renew passport","kind":"renewal","dueAt":"2027-01-10T00:00:00Z","status":"open","source":{"kind":"mail","id":"msg-1"}}]}"""))
        val data = GuardianServer.load(settings)
        assertEquals(1, data.subscriptions.size)
        assertEquals("Cloud", data.subscriptions.single().name)
        assertEquals(listOf("7.99 EUR", "9.99 EUR"), data.subscriptions.single().priceHistory)
        assertEquals(1, data.obligations.size)
        assertEquals("Renew passport", data.obligations.single().title)
        assertEquals("mail:msg-1", data.obligations.single().source)
        val first = server.takeRequest(); assertEquals("GET", first.method); assertEquals("/v1/subscriptions", first.path); assertEquals("Bearer tok-guardian", first.getHeader("Authorization"))
        val second = server.takeRequest(); assertEquals("/v1/obligations", second.path)
    }

    @Test fun failedServerReadReturnsEmpty() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok-guardian")
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal","message":"down"}}"""))
        val data = GuardianServer.load(settings)
        assertTrue(data.subscriptions.isEmpty())
        assertTrue(data.obligations.isEmpty())
    }
}
