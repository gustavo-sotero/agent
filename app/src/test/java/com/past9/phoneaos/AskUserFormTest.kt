package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskAnswers
import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.AskFieldType
import com.past9.phoneaos.agent.AskQuestion
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AskUserCard
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class AskUserFormTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private val fields = listOf(
        AskField("full_name", "Full name", AskFieldType.TEXT),
        AskField("api_key", "API key", AskFieldType.SECRET),
        AskField("due", "Due date", AskFieldType.DATE),
    )
    private val form = AskQuestion(options = emptyList(), fields = fields)

    private fun metaFor(q: AskQuestion) = JSONObject().put("fields", JSONArray().apply {
        q.fields.forEach { f ->
            put(JSONObject().put("name", f.name).put("label", f.label).put("type", f.type.wire).put("required", f.required))
        }
    })

    @Test fun formValidationRequiresFieldsAndValidatesDateAndRedactsSecret() {
        val missing = QuestionAnswer(fieldValues = mapOf("full_name" to "Sam"))
        assertNotNull(AskAnswers.validate(form, missing))
        val badDate = QuestionAnswer(fieldValues = mapOf("full_name" to "Sam", "api_key" to "sk-secret", "due" to "tomorrow"))
        assertNotNull(AskAnswers.validate(form, badDate))
        val unknown = QuestionAnswer(fieldValues = mapOf("nope" to "x"))
        assertNotNull(AskAnswers.validate(form, unknown))
        val good = QuestionAnswer(fieldValues = mapOf("full_name" to "Sam", "api_key" to "sk-canary-secret", "due" to "2026-12-31"))
        assertNull(AskAnswers.validate(form, good))
        val model = AskAnswers.format(form, good)
        assertTrue(model, model.contains("Full name: Sam"))
        assertTrue(model, model.contains("Due date: 2026-12-31"))
        assertFalse("secret value leaked into model answer: $model", model.contains("sk-canary-secret"))
        assertTrue(model, model.contains("API key"))

        val meta = JSONObject()
        AskAnswers.write(meta, form, good)
        assertFalse("secret value leaked into card meta: $meta", meta.toString().contains("sk-canary-secret"))
        val parsed = AskQuestion.from(meta)
        assertEquals(listOf("full_name", "api_key", "due"), parsed.fields.map { it.name })
        assertEquals(AskFieldType.SECRET, parsed.fields[1].type)
    }

    @Test fun legacyOptionCardsParseWithNoFieldsAndFormatUnchanged() {
        val q = AskQuestion.from(JSONObject().put("options", JSONArray(listOf("A", "B", "No"))))
        assertTrue(q.fields.isEmpty())
        assertEquals("B", AskAnswers.format(q, QuestionAnswer(selected = listOf("B"))))
        val modern = AskQuestion.from(metaFor(form).put("options", JSONArray(listOf("Yes", "No"))))
        assertEquals(3, modern.fields.size)
    }

    @Test fun cardRendersTextSecretDateFieldsMasksSecretAndSubmitsValues() {
        var sent: QuestionAnswer? = null
        val item = ChatItem(id = 1, kind = "question", text = "Fill this in", meta = metaFor(form).toString(), createdAt = 1L)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    AskUserCard(item, onSubmit = { a -> sent = a; AnswerOutcome.Accepted(AskAnswers.format(form, a)) })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("ask-field-full_name").assertIsDisplayed()
        rule.onNodeWithTag("ask-field-api_key").assertIsDisplayed()
        rule.onNodeWithTag("ask-field-due").assertIsDisplayed()
        rule.onNodeWithTag("ask-send").assertIsDisplayed()
        rule.onNodeWithTag("ask-field-full_name").performTextInput("Sam")
        rule.onNodeWithTag("ask-field-api_key").performTextInput("sk-canary-secret")
        rule.onNodeWithTag("ask-field-due").performTextInput("2026-12-31")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitUntil(5_000) { sent != null }
        assertEquals("Sam", sent?.fieldValues?.get("full_name"))
        assertEquals("sk-canary-secret", sent?.fieldValues?.get("api_key"))
        assertEquals("2026-12-31", sent?.fieldValues?.get("due"))
        rule.waitForIdle()
        // After answering the secret input is gone and the value is not echoed in the locked card.
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ask-field-api_key")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("sk-canary-secret")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun cardShowsValidationMessageForBadDate() {
        val item = ChatItem(id = 2, kind = "question", text = "When?", meta = metaFor(AskQuestion(listOf(), fields = listOf(AskField("due", "Due date", AskFieldType.DATE, required = true)))).toString(), createdAt = 1L)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    AskUserCard(item, onSubmit = { AnswerOutcome.Accepted("x") })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("ask-field-due").performTextInput("bad")
        rule.waitForIdle()
        rule.onNodeWithTag("ask-send").assertIsDisplayed()
        rule.onNodeWithText("Use a date like YYYY-MM-DD.").assertIsDisplayed()
    }
}
