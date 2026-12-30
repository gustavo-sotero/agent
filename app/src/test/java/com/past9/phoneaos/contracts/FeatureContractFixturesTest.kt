package com.past9.phoneaos.contracts

import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.ui.screens.GuardianParse
import com.past9.phoneaos.ui.screens.MailParse
import com.past9.phoneaos.ui.screens.MailThreadView
import com.past9.phoneaos.ui.screens.MeetingParse
import com.past9.phoneaos.ui.screens.RoomsParse
import com.past9.phoneaos.ui.screens.SentinelParse
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureContractFixturesTest {
    @Test fun mailThreadFixtureParsesThroughMailParse() {
        val fixture = ContractFixtures.load("mail_thread")
        val base = MailThreadView(id = fixture.getString("id"), subject = fixture.getString("subject"), label = fixture.getString("label"), ownerOnly = true, messageCount = 1, lastMessageAt = null)
        val parsed = MailParse.threadDetail(JSONObject().put("thread", fixture), base)
        assertEquals("thr-1", parsed.id)
        assertEquals("Hello", parsed.subject)
        assertEquals(1, parsed.messages.size)
        assertEquals("owner@example.test", parsed.messages[0].from)
    }

    @Test fun libraryItemFixtureRoundtripsThroughServerClient() {
        val fixture = ContractFixtures.load("library_item")
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody(fixture.toString()))
            val got = ServerClient().request(server.url("/").toString(), "tok", "GET", "/library/items/lib-1")
            assertEquals("lib-1", got.getString("id"))
            assertEquals("Doc", got.getString("title"))
            assertEquals("upload", got.getString("origin"))
            assertEquals("ready", got.getString("status"))
            assertEquals(1, got.getInt("chunks"))
            assertTrue(got.getString("sha256").isNotBlank())
            val req = server.takeRequest()
            assertEquals("/v1/library/items/lib-1", req.path)
            assertEquals("Bearer tok", req.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun watchEvidenceFixtureParsesThroughSentinelEvidenceParser() {
        val fixture = ContractFixtures.load("watch_evidence")
        val parsed = SentinelParse.evidence(JSONObject().put("evidence", JSONArray().put(fixture)))
        assertEquals(1, parsed.size)
        assertEquals("ev-1", parsed[0].id)
        assertTrue(parsed[0].changed)
        assertEquals(1, parsed[0].citations.size)
        assertEquals("https://example.test/", parsed[0].citations[0].source)
        assertEquals("canary-sha", parsed[0].citations[0].sha256)
    }

    @Test fun receiptFixtureParsesThroughGuardianReceiptParser() {
        val fixture = ContractFixtures.load("receipt")
        val parsed = GuardianParse.receipts(JSONObject().put("receipts", JSONArray().put(fixture)))
        assertEquals(1, parsed.size)
        assertEquals("rc-1", parsed[0].id)
        assertEquals("Example Store", parsed[0].merchant)
        assertTrue(parsed[0].amount.contains("12") && parsed[0].amount.contains("BRL"))
        assertEquals("mail:msg-1", parsed[0].source)
        assertEquals(0.95, parsed[0].confidence, 0.0001)
    }

    @Test fun obligationFixtureParsesThroughGuardianObligationParser() {
        val fixture = ContractFixtures.load("obligation")
        val parsed = GuardianParse.obligations(JSONObject().put("obligations", JSONArray().put(fixture)))
        assertEquals(1, parsed.size)
        assertEquals("ob-1", parsed[0].id)
        assertEquals("Renewal", parsed[0].title)
        assertEquals("renewal", parsed[0].kind)
        assertEquals("open", parsed[0].status)
    }

    @Test fun meetingSummaryFixtureParsesThroughMeetingParser() {
        val fixture = ContractFixtures.load("meeting_summary")
        val rows = MeetingParse.rows(JSONObject().put("meetings", JSONArray().put(fixture)))
        assertEquals(1, rows.size)
        assertEquals("mt-1", rows[0].id)
        assertEquals("Planning", rows[0].title)
        val detail = MeetingParse.detail(
            JSONObject().put("meeting", fixture),
            JSONObject().put("summary", JSONObject()).put("extraction", JSONObject().put("decisions", JSONArray().put("ship"))),
            null,
        )
        assertEquals("Planning", detail.title)
        assertEquals(listOf("ship"), detail.decisions)
        assertTrue(fixture.getString("consentAt").startsWith("2026-12-16"))
    }

    @Test fun roomSummaryFixtureParsesThroughRoomsParser() {
        val fixture = ContractFixtures.load("room_summary")
        val room = RoomsParse.room(fixture)
        assertEquals("room-1", room.id)
        assertEquals("Launch", room.title)
        assertEquals(3, room.agentCount)
        assertEquals(4, room.maxAgents)
        assertEquals("active", room.status)
        val listed = RoomsParse.rooms(JSONObject().put("rooms", JSONArray().put(fixture)))
        assertEquals(1, listed.size)
    }

    @Test fun oauthCallbackFixtureHasTypedFieldsConsumedByTheOAuthExchange() {
        val fixture = ContractFixtures.load("oauth_callback")
        val state = fixture.getString("state")
        val code = fixture.getString("code")
        val provider = fixture.getString("provider")
        val verifier = fixture.getString("pkceVerifier")
        assertTrue(state.isNotBlank())
        assertTrue(code.isNotBlank())
        assertEquals("example", provider)
        assertTrue(verifier.isNotBlank())
        assertFalse(fixture.has("accessToken"))
        assertTrue(fixture.optInt("version", 0) == 1)
    }
}
