package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckoutReceiptsTest {
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer
    private val canary = "4111111111111111"

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>())
        settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun receipt(merchant: String = "Loja X"): JSONObject = JSONObject()
        .put("merchant", merchant)
        .put("total", "129.90 BRL")
        .put("totalCents", 12990)
        .put("currency", "BRL")
        .put("items", JSONArray().put("Café").put("Bolo"))
        .put("source", CheckoutReceipts.SOURCE)
        .put("origin", "https://loja.example")
        .put("pageUrl", "https://loja.example/checkout")
        .put("capturedAt", 1_700_000_000_000L)
        .put("domHash", "a".repeat(64))

    @Test fun receiptIsSavedLocallyInEncryptedGuardianWithSourceAndNoCardData() = runBlocking {
        val saved = CheckoutReceipts(settings) { 1_700_000_000_000L }.save(receipt())
        assertTrue(saved.ok)
        assertNotNull(saved.localId)
        assertFalse(saved.libraryIndexed)
        assertEquals(CheckoutReceipts.SOURCE, saved.receipt?.getString("source"))
        assertEquals("129.90 BRL", saved.receipt?.getString("total"))
        assertTrue(saved.receipt?.getBoolean("cardDataStored") == false)

        val entries = LocalGuardian(settings).list()
        val entry = entries.single()
        assertEquals(saved.localId, entry.id)
        assertEquals("receipt", entry.kind)
        assertEquals("Loja X", entry.name)
        assertEquals(12990L, entry.amountCents)
        assertEquals("BRL", entry.currency)
        assertEquals(1_700_000_000_000L, entry.createdAt)
        assertTrue(entry.note.contains("source=user_confirmed_manual_purchase"))
        assertTrue(entry.note.contains("items=Café, Bolo"))
        assertTrue(entry.note.contains("cardDataStored=false"))

        val stored = settings.secret("guardian_local_entries").orEmpty()
        assertTrue(stored.contains("Loja X"))
        assertTrue(stored.contains("user_confirmed_manual_purchase"))
        assertFalse(stored.contains(canary))
        assertFalse(stored.contains("pan"))
        assertFalse(stored.contains("cvv"))
        assertFalse(stored.contains("cardNumber"))
        assertFalse(settings.extra("guardian_local_entries").orEmpty().contains("Loja X"))
        assertEquals(0, server.requestCount)
    }

    @Test fun secretCardArgumentsAndCardLikeValuesAreRejectedAndNeverStored() = runBlocking {
        val withSecretKey = receipt().put("pan", canary).put("cvv", "123")
        val rejected = CheckoutReceipts(settings).save(withSecretKey)
        assertEquals("sensitive_data_rejected", rejected.error)
        assertNull(rejected.localId)
        assertTrue(settings.secret("guardian_local_entries").isNullOrBlank())
        assertTrue(LocalGuardian(settings).list().isEmpty())

        val cardInMerchant = receipt(merchant = "Loja $canary")
        val rejectedValue = CheckoutReceipts(settings).save(cardInMerchant)
        assertEquals("invalid_receipt", rejectedValue.error)
        assertNull(rejectedValue.localId)
        val cardInItem = receipt().put("items", JSONArray().put("Café").put(canary))
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(cardInItem).error)
        assertTrue(LocalGuardian(settings).list().isEmpty())
        assertFalse(settings.secret("guardian_local_entries").orEmpty().contains(canary))
        assertEquals(0, server.requestCount)
    }

    @Test fun serverLibraryIsIndexedWithSourceMetadataAndIdempotencyKeyWhenConfigured() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"item":{"id":"li-1"},"existing":false}"""))
        val saved = CheckoutReceipts(settings, link) { 1_700_000_000_000L }.save(receipt())
        assertTrue(saved.ok)
        assertTrue(saved.libraryIndexed)
        val entry = LocalGuardian(settings).list().single()
        assertEquals(saved.localId, entry.id)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/library/items", request.path)
        assertTrue(request.getHeader("Idempotency-Key").orEmpty().startsWith("checkout-receipt-"))
        val body = request.body.readUtf8()
        assertTrue(body, body.contains("user_confirmed_manual_purchase"))
        assertTrue(body, body.contains("Loja X"))
        assertTrue(body, body.contains("129.90 BRL"))
        assertTrue(body, body.contains("\"origin\":\"page\""))
        assertFalse(body, body.contains(canary))
        assertFalse(body, body.contains("cvv"))
    }

    @Test fun receiptPreservesCaptureProvenanceWithoutSecrets() = runBlocking {
        val hash = "a".repeat(64)
        val withProvenance = receipt()
            .put("origin", "https://loja.example")
            .put("pageUrl", "https://loja.example/checkout")
            .put("capturedAt", 1_700_000_000_000L)
            .put("domHash", hash)
        val saved = CheckoutReceipts(settings) { 1_700_000_000_000L }.save(withProvenance)
        assertTrue(saved.ok)
        val clean = saved.receipt!!
        assertEquals("https://loja.example", clean.getString("origin"))
        assertEquals("https://loja.example/checkout", clean.getString("pageUrl"))
        assertEquals(1_700_000_000_000L, clean.getLong("capturedAt"))
        assertEquals(hash, clean.getString("domHash"))
        val entry = LocalGuardian(settings).list().single()
        assertTrue(entry.note.contains("origin=https://loja.example"))
        assertTrue(entry.note.contains("domHash=$hash"))
        val body = CheckoutReceipts(settings).libraryBody(clean)
        val text = body.getString("text")
        assertTrue(text.contains("Origin: https://loja.example"))
        assertTrue(text.contains("Page: https://loja.example/checkout"))
        assertTrue(text.contains("Captured: 1700000000000"))
        assertTrue(text.contains("DOM SHA-256: $hash"))
        assertFalse(body.toString().contains(canary))

        // Spoofed/mismatched provenance and secret-like values are rejected.
        val mismatched = withProvenance.put("origin", "https://evil.example")
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(mismatched).error)
        val badHash = receipt().put("origin", "https://loja.example")
            .put("pageUrl", "https://loja.example/checkout").put("domHash", "not-a-hash")
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(badHash).error)
        val future = receipt().put("capturedAt", 1_900_000_000_000L)
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(future).error)
        val secretProvenance = withProvenance.put("pageUrl", "https://loja.example/checkout?card=$canary")
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(secretProvenance).error)
        val noOrigin = receipt().apply { remove("origin") }
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(noOrigin).error)
        val noUrl = receipt().apply { remove("pageUrl") }
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(noUrl).error)
        val noHash = receipt().apply { remove("domHash") }
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(noHash).error)
        val noCapturedAt = receipt().apply { remove("capturedAt") }
        assertEquals("invalid_receipt", CheckoutReceipts(settings).save(noCapturedAt).error)
    }

    @Test fun serverLibraryFailureKeepsTheLocalReceiptAndNoServerSkipsIndexing() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"server_error"}}"""))
        val saved = CheckoutReceipts(settings, link).save(receipt())
        assertTrue(saved.ok)
        assertFalse(saved.libraryIndexed)
        assertEquals(1, LocalGuardian(settings).list().size)

        settings.resetAll()
        val server2 = server.requestCount
        val noServer = CheckoutReceipts(settings, ServerLink(settings)).save(receipt())
        assertTrue(noServer.ok)
        assertFalse(noServer.libraryIndexed)
        assertEquals(server2, server.requestCount)
    }
}
