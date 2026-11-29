package com.past9.phoneaos

import com.past9.phoneaos.connections.ConnectStart
import com.past9.phoneaos.connections.PendingAuth
import com.past9.phoneaos.connections.PendingAuthPoll
import com.past9.phoneaos.connections.PendingAuthStore
import com.past9.phoneaos.connections.pollPendingAuth
import com.past9.phoneaos.tools.ComposioConnect
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** An OAuth attempt is bounded in time and count, only a valid HTTPS link resumes, and a restart keeps the live ones. */
class PendingAuthStoreTest {
    private val now = 1_800_000_000_000L

    @Test fun expiredPendingAuthCannotResume() {
        val p = PendingAuth("ca_1", "gmail", "https://connect.example/oauth", now, now + PendingAuthStore.TTL_MS)
        assertEquals("https://connect.example/oauth", PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS - 1))
        assertNull(PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS))
        assertNull(PendingAuthStore({ null }, {}).resumeUrl(p.copy(redirectUrl = "http://insecure.example/x"), now))
        assertNull(PendingAuthStore({ null }, {}).resumeUrl(p.copy(redirectUrl = "https://user:pw@connect.example/x"), now))
    }

    @Test fun elevenEntriesKeepTheNewestTen() {
        val store = HashMap<String, String?>()
        val s = PendingAuthStore({ store["p"] }, { store["p"] = it })
        (1..11).forEach { i -> s.put(PendingAuth("ca_$i", "app$i", "https://connect.example/$i", now + i, 0)) }
        val all = s.all(now + 100)
        assertEquals(10, all.size)
        assertTrue(all.none { it.accountId == "ca_1" })
        assertEquals("ca_11", all.first().accountId)
        // Expiry is always creation + TTL, whatever a caller passes.
        assertTrue(all.all { it.expiresAt == it.createdAt + PendingAuthStore.TTL_MS })
    }

    @Test fun expiredEntriesArePrunedOnReadAndAWrite() {
        val store = HashMap<String, String?>()
        val s = PendingAuthStore({ store["p"] }, { store["p"] = it })
        s.put(PendingAuth("old", "gmail", "https://connect.example/old", now - PendingAuthStore.TTL_MS - 1, 0))
        assertTrue(s.all(now).isEmpty())
        assertTrue(store["p"]!!.contains("[]"))
    }

    @Test fun restartReadsOnlyUnexpiredEntries() {
        val store = HashMap<String, String?>()
        PendingAuthStore({ store["p"] }, { store["p"] = it }).put(PendingAuth("ca_1", "gmail", "https://connect.example/x", now, 0))
        val restarted = PendingAuthStore({ store["p"] }, { store["p"] = it })
        assertEquals(listOf("ca_1"), restarted.all(now + 1000).map { it.accountId })
    }

    @Test fun aBlankAccountIsReplacedByTheFirstPollAndNotDuplicated() {
        val store = HashMap<String, String?>()
        val s = PendingAuthStore({ store["p"] }, { store["p"] = it })
        s.put(PendingAuth("", "gmail", "https://connect.example/a", now, 0))
        s.put(PendingAuth("ca_9", "gmail", "https://connect.example/b", now + 10, 0))
        assertEquals(1, s.all(now + 100).size)
        assertEquals("ca_9", s.all(now + 100).single().accountId)
    }

    @Test fun invalidLinksNeverBecomePending() {
        val store = HashMap<String, String?>()
        val s = PendingAuthStore({ store["p"] }, { store["p"] = it })
        assertThrows(IllegalArgumentException::class.java) { s.put(PendingAuth("ca", "gmail", "http://plain.example/x", now, 0)) }
        assertThrows(IllegalArgumentException::class.java) { s.put(PendingAuth("ca", "gmail", "https://user@example.com/x", now, 0)) }
        assertThrows(IllegalArgumentException::class.java) { s.put(PendingAuth("ca", "gmail", "not a url", now, 0)) }
        assertNull(store["p"])
    }

    @Test fun expiryMakesNoNetworkCall() = runBlocking {
        var calls = 0
        val p = PendingAuth("ca", "gmail", "https://connect.example/x", now, now + 10)
        assertEquals(PendingAuthPoll.Expired, pollPendingAuth(p, now + 10) { calls++; PendingAuthPoll.StillPending })
        assertEquals(0, calls)
        assertEquals(PendingAuthPoll.StillPending, pollPendingAuth(p, now + 9) { calls++; PendingAuthPoll.StillPending })
        assertEquals(1, calls)
    }

    @Test fun connectStartKeepsProviderAccountId() = runBlocking {
        val start = ComposioConnect.connectStartFrom(JSONObject().put("results", JSONObject().put("gmail",
            JSONObject().put("redirect_url", "https://connect.example/gmail").put("connected_account_id", "ca_9"))), "gmail")
        assertEquals(ConnectStart("https://connect.example/gmail", "ca_9"), start)
    }

    @Test fun connectStartFallsBackThroughTheAccountIdKeys() = runBlocking {
        assertEquals("a1", ComposioConnect.connectStartFrom(JSONObject().put("results", JSONObject().put("gmail",
            JSONObject().put("redirect_url", "https://connect.example/gmail").put("account_id", "a1"))), "gmail").accountId)
        assertEquals("a2", ComposioConnect.connectStartFrom(JSONObject().put("results", JSONObject().put("gmail",
            JSONObject().put("redirect_url", "https://connect.example/gmail").put("id", "a2"))), "gmail").accountId)
    }

    @Test fun aMalformedProviderAnswerFailsBeforeAnyBrowserOrPendingWrite() {
        assertThrows(IllegalStateException::class.java) {
            ComposioConnect.connectStartFrom(JSONObject().put("results", JSONObject().put("gmail", JSONObject().put("redirect_url", "http://plain.example/x"))), "gmail")
        }
    }
}
