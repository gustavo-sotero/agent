package com.past9.phoneaos

import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskAnswers
import com.past9.phoneaos.agent.AskQuestion
import com.past9.phoneaos.agent.QuestionAnswer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskAnswersTest {
    private val single = AskQuestion(options = listOf("A", "B", "No"))
    private val multi = AskQuestion(options = listOf("A", "B", "C", "No"), multiple = true, allowCustom = true)

    @Test fun legacySingleFormatsExactOptionAndWritesOnlyAnswer() {
        assertNull(AskAnswers.validate(single, QuestionAnswer(selected = listOf("B"))))
        val meta = JSONObject()
        val model = AskAnswers.write(meta, single, QuestionAnswer(selected = listOf("B")))
        assertEquals("B", model)
        assertEquals("B", meta.getString("answer"))
        assertTrue(!meta.has("answers") && !meta.has("custom"))
    }

    @Test fun singleRejectsZeroOrMultipleOrUnknownOrCustom() {
        assertNotNull(AskAnswers.validate(single, QuestionAnswer()))
        assertNotNull(AskAnswers.validate(single, QuestionAnswer(selected = listOf("A", "B"))))
        assertNotNull(AskAnswers.validate(single, QuestionAnswer(selected = listOf("Z"))))
        assertNotNull(AskAnswers.validate(single, QuestionAnswer(selected = listOf("A"), customText = "x")))
    }

    @Test fun multipleFormatsOptionOrderWithCustomAppended() {
        val answer = QuestionAnswer(selected = listOf("C", "A"), customText = "  hello  ")
        assertNull(AskAnswers.validate(multi, answer))
        val meta = JSONObject().put("options", JSONArray(multi.options))
        val model = AskAnswers.write(meta, multi, answer, otherLabel = "Outra")
        assertEquals("A, C, Outra: hello", model)
        assertEquals("A, C, Outra: hello", meta.getString("answer"))
        assertEquals(listOf("A", "C", "Outra: hello"), meta.getJSONArray("answers").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("hello", meta.getString("custom"))
    }

    @Test fun legacyRowWithoutOptionsKeepsTheSingleAnswerString() {
        val bare = AskQuestion(options = emptyList())
        val meta = JSONObject()
        val model = AskAnswers.write(meta, bare, QuestionAnswer(selected = listOf("approve")))
        assertEquals("approve", model)
        assertEquals("approve", meta.getString("answer"))
        assertTrue(meta.getString("answer").isNotBlank())
    }

    @Test fun matchesOptionOnlyAcceptsOfferedLabels() {
        assertTrue(AskAnswers.matchesOption(single, "A"))
        assertTrue(AskAnswers.matchesOption(single, "No"))
        assertTrue(!AskAnswers.matchesOption(single, "Other"))
        assertTrue(!AskAnswers.matchesOption(AskQuestion(emptyList()), "A"))
    }

    @Test fun multipleRequiresSomethingAndNoIsExclusive() {
        assertNotNull(AskAnswers.validate(multi, QuestionAnswer()))
        assertNotNull(AskAnswers.validate(multi, QuestionAnswer(selected = listOf("No", "A"))))
        assertNotNull(AskAnswers.validate(multi, QuestionAnswer(selected = listOf("No"), customText = "x")))
        assertNull(AskAnswers.validate(multi, QuestionAnswer(selected = listOf("No"))))
        assertEquals("No", AskAnswers.format(multi, QuestionAnswer(selected = listOf("No"))))
        assertNotNull(AskAnswers.validate(multi.copy(allowCustom = true), QuestionAnswer(selected = listOf("A"), customText = "   ")))
        assertNull(AskAnswers.validate(multi, QuestionAnswer(customText = "only custom")))
    }

    @Test fun singleWithOtherUsesOtherLabelAndRequiresText() {
        val q = AskQuestion(options = listOf("A", "B", "No"), allowCustom = true)
        assertNull(AskAnswers.validate(q, QuestionAnswer(customText = "mine")))
        assertEquals("Other: mine", AskAnswers.format(q, QuestionAnswer(customText = "mine")))
        assertNotNull(AskAnswers.validate(q, QuestionAnswer(customText = "   ")))
        assertNotNull(AskAnswers.validate(q, QuestionAnswer()))
    }

    @Test fun parseToleratesLegacyRowsWithoutFlagsAndReadsStructuredRows() {
        val legacy = AskQuestion.from(JSONObject().put("options", JSONArray(listOf("Yes", "No"))).put("answer", "Yes"))
        assertTrue(!legacy.multiple && !legacy.allowCustom && legacy.answered)
        assertEquals(setOf("Yes"), AskAnswers.displaySelection(legacy))
        val modern = AskQuestion.from(JSONObject().put("options", JSONArray(listOf("A", "B"))).put("multiple", true)
            .put("allowCustom", true).put("answer", "A, B, Other: x").put("answers", JSONArray(listOf("A", "B"))).put("custom", "x"))
        assertTrue(modern.multiple && modern.allowCustom)
        assertEquals(setOf("A", "B"), AskAnswers.displaySelection(modern))
        assertEquals("x", modern.custom)
    }

    @Test fun answerOutcomeVariantsExist() {
        val accepted: AnswerOutcome = AnswerOutcome.Accepted("x")
        assertTrue(accepted is AnswerOutcome.Accepted)
        assertTrue(AnswerOutcome.Conflict is AnswerOutcome.Conflict)
        assertTrue(AnswerOutcome.Invalid("bad") is AnswerOutcome.Invalid)
        assertTrue(AnswerOutcome.WriteFailed("no") is AnswerOutcome.WriteFailed)
    }
}
