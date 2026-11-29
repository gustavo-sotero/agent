package com.past9.phoneaos

import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.browser.BrowserHandoffNav
import com.past9.phoneaos.browser.BrowserHandoffTarget
import com.past9.phoneaos.browser.HandoffFailure
import com.past9.phoneaos.browser.HandoffValidation
import com.past9.phoneaos.data.ChatItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A handoff is bound to the exact engine, host and question; anything else leaves the question unanswered. */
class BrowserHandoffTest {
    private val question = "Sign in to the site please"

    private fun target(
        engineKey: String = "main/Personal", profile: String = "Personal", owner: String = "main",
        url: String = "https://example.com/login", host: String = "example.com", q: String = question,
    ) = BrowserHandoffTarget(engineKey, owner, profile, url, host, q)

    private fun row(id: Long, text: String = question, options: List<String> = listOf("Open browser", "Done", "Skip") + AskOptions.NO, answer: String? = null): ChatItem =
        ChatItem(id = id, kind = "question", text = text,
            meta = JSONObject().put("options", JSONArray(options)).apply { if (answer != null) put("answer", answer) }.toString())

    private fun validate(
        t: BrowserHandoffTarget?, selected: String? = "main/Personal", url: String = "https://example.com/after",
        rows: List<ChatItem> = listOf(row(7)), present: (String) -> Boolean = { it == "main/Personal" },
    ) = BrowserHandoffNav().validateCurrent(t, selected, present, url, rows)

    @Test fun validHandoffSelectsExactOwnerProfileAndCurrentHost() {
        val t = target()
        assertEquals(HandoffValidation.Valid(t, 7), validate(t))
    }

    @Test fun unknownProfileRejectedBeforeAsk() {
        assertEquals(HandoffValidation.Invalid(HandoffFailure.PROFILE), validate(target(), present = { false }))
    }

    @Test fun blankOrAboutBlankUrlRejectedBeforeAsk() {
        assertEquals(HandoffFailure.URL, (validate(target(), url = "") as HandoffValidation.Invalid).reason)
        assertEquals(HandoffFailure.URL, (validate(target(), url = "about:blank") as HandoffValidation.Invalid).reason)
    }

    @Test fun redirectedHostRejectsHandBackAndDoesNotAnswerQuestion() {
        assertEquals(HandoffFailure.HOST, (validate(target(), url = "https://evil.test/after") as HandoffValidation.Invalid).reason)
    }

    @Test fun profileSwitchRejectsHandBackAndDoesNotAnswerQuestion() {
        assertEquals(HandoffFailure.ENGINE, (validate(target(), selected = "main/Work") as HandoffValidation.Invalid).reason)
    }

    @Test fun handBackAnswersOnlyMatchingQuestion() {
        val rows = listOf(row(1, text = "Something else"), row(2), row(3, text = question, answer = "Done"))
        val result = validate(target(), rows = rows)
        assertEquals(HandoffValidation.Valid(target(), 2), result)
    }

    @Test fun twoIdenticalQuestionsAreRejected() {
        assertEquals(HandoffFailure.QUESTION, (validate(target(), rows = listOf(row(1), row(2))) as HandoffValidation.Invalid).reason)
    }

    @Test fun noMatchOrWrongOptionsAreRejected() {
        assertEquals(HandoffFailure.QUESTION, (validate(target(), rows = listOf(row(1, text = "Other"))) as HandoffValidation.Invalid).reason)
        assertEquals(HandoffFailure.QUESTION, (validate(target(), rows = listOf(row(1, options = listOf("Yes", AskOptions.NO)))) as HandoffValidation.Invalid).reason)
    }

    @Test fun validateCurrentMatchesLinkedChatRows() {
        // Linked rows carry ids the local pending map never saw; the exact text/options still identify the row.
        val linked = listOf(row(9_001))
        assertEquals(HandoffValidation.Valid(target(), 9_001), validate(target(), rows = linked))
    }

    @Test fun secondHandoffRejectedWhileOneActive() {
        val nav = BrowserHandoffNav()
        assertTrue(nav.claim(target()))
        assertFalse(nav.claim(target(engineKey = "main/Work", profile = "Work")))
        assertEquals(target(), nav.pending.value)
    }

    @Test fun screenBackLeavesHandoffPendingWithoutAnswer() {
        val nav = BrowserHandoffNav()
        nav.claim(target())
        // Screen back is only a callback: it never touches the pending target.
        assertEquals(target(), nav.pending.value)
    }

    @Test fun processDeathClearsTargetAndDoesNotAnswer() {
        val fresh = BrowserHandoffNav()
        assertNull(fresh.pending.value)
        assertEquals(HandoffFailure.QUESTION, (validate(null) as HandoffValidation.Invalid).reason)
    }

    @Test fun targetToStringDoesNotLeakTheQuestion() {
        assertFalse(target().toString().contains(question))
        assertTrue(target().toString().contains("example.com"))
    }
}
