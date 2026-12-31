package com.past9.phoneaos

import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyModel
import com.past9.phoneaos.policy.PolicyRequest
import com.past9.phoneaos.policy.PolicyUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class PolicyModelTest {
    private fun parse(json: String) = PolicyModel.parse(json) as PolicyModel.Parsed.Ok

    @Test fun validatesSchemaBoundsAndTtl() {
        for (bad in listOf(
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"maybe"}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"nowhere","decision":"allow"}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"allow","limits":{"tokens":-1}}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"allow","approval_ttl_s":30}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"allow","quiet_hours":{"start":"25:00","end":"07:00","timezone":"UTC"}}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"allow","on_timeout":"explode"}]}""",
            """{"version":0,"rules":[{"id":"a","scope":"global","decision":"allow"},{"id":"a","scope":"global","decision":"deny"}]}""",
            "not json")) assertTrue(bad, PolicyModel.parse(bad) is PolicyModel.Parsed.Invalid)
        val ok = parse("""{"version":2,"rules":[{"id":"a","scope":"global","decision":"ask","approval_ttl_s":120,"on_timeout":"cancel"}]}""")
        assertEquals(2, ok.doc.version); assertEquals(120, ok.doc.rules[0].approvalTtlS); assertEquals("cancel", ok.doc.rules[0].onTimeout)
    }

    @Test fun defaultAllowAndMostSpecificWins() {
        val doc = parse("""{"version":1,"rules":[
            {"id":"tool","scope":"tool","tool":"mail_send","decision":"ask"},
            {"id":"exact","scope":"tool","tool":"mail_send","action":"reply_all","decision":"deny"},
            {"id":"scope","scope":"agent","target":"agent-1","decision":"allow"}
        ]}""").doc
        assertEquals("allow", PolicyModel.evaluate(doc, PolicyRequest("anything", external = true)).decision)
        assertEquals("allow", PolicyModel.evaluate(PolicyDocument(0, emptyList()), PolicyRequest("x")).decision)
        assertEquals("ask", PolicyModel.evaluate(doc, PolicyRequest("mail_send", "send")).decision) // ask beats global
        assertEquals("deny", PolicyModel.evaluate(doc, PolicyRequest("mail_send", "reply_all")).decision) // tool+action beats tool
        assertEquals("deny", PolicyModel.evaluate(doc, PolicyRequest("mail_send", "reply_all", scope = "agent", target = "agent-1")).decision) // exact tool+action still wins
        assertEquals("allow", PolicyModel.evaluate(doc, PolicyRequest("other_tool", scope = "agent", target = "agent-1")).decision)
    }

    @Test fun limitsQuietHoursAndDefaultAllowOutcome() {
        val doc = parse("""{"version":1,"rules":[{"id":"pay","scope":"tool","tool":"purchase","decision":"allow","limits":{"money_cents":1000,"jobs_per_day":2},"quiet_hours":{"start":"22:00","end":"07:00","timezone":"UTC"},"approval_ttl_s":300,"on_timeout":"deny"}]}""").doc
        val noon = ZonedDateTime.of(2026, 12, 17, 12, 0, 0, 0, ZoneId.of("UTC"))
        val night = ZonedDateTime.of(2026, 12, 17, 23, 0, 0, 0, ZoneId.of("UTC"))
        assertEquals("allow", PolicyModel.evaluate(doc, PolicyRequest("purchase"), PolicyUsage(moneyCents = 900, jobsToday = 1), noon).decision)
        assertEquals("deny", PolicyModel.evaluate(doc, PolicyRequest("purchase"), PolicyUsage(moneyCents = 1001), noon).decision)
        assertEquals("deny", PolicyModel.evaluate(doc, PolicyRequest("purchase"), PolicyUsage(jobsToday = 2), noon).decision)
        val q = PolicyModel.evaluate(doc, PolicyRequest("purchase"), PolicyUsage(), night)
        assertEquals("deny", q.decision); assertEquals("pay", q.ruleId)
        val def = PolicyModel.evaluate(doc, PolicyRequest("unknown_external"), PolicyUsage(), noon)
        assertEquals("allow", def.decision); assertEquals(900, def.approvalTtlS)
    }
}
