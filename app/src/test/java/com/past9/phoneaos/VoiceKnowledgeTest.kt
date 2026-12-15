package com.past9.phoneaos

import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.Surface
import com.past9.phoneaos.assist.LiveAssistCore
import com.past9.phoneaos.voice.CallController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live voice and calls must get the same hand-over list the main prompt describes, not a hard-coded rival list. */
class VoiceKnowledgeTest {
    @Test fun liveVoiceCarriesTheVoiceBlock() {
        val p = LiveAssistCore.systemPrompt("Nova", "Sam", linked = true)
        assertTrue(p.contains(AppKnowledge.block(Surface.VOICE)))
        assertFalse("the voice prompt must not carry the main settings map", p.contains("WHAT THE APP CAN DO"))
    }

    @Test fun aCallCarriesTheCallBlockAndStillForbidsSayingItCannot() {
        val p = CallController.systemPrompt("Hina", "Ayanda", linked = true)
        assertTrue(p.contains(AppKnowledge.block(Surface.CALL)))
        assertTrue(p.contains("NEVER say you can't"))
        assertFalse("the old hand-written capability sentence is gone", p.contains("ANYTHING they ask"))
    }

    @Test fun theVoiceBlockHandsTheJobOverInsteadOfPretending() {
        val voice = AppKnowledge.block(Surface.VOICE).lowercase()
        assertTrue("voice must say it cannot do it here", "cannot do any of it in this session" in voice)
        assertTrue("voice must hand the job over", "hand the job over" in voice)
    }

    @Test fun everyCapabilityOnVoiceOrCallIsNamedInThatBlock() {
        val words = mapOf(
            Surface.VOICE to mapOf(
                "tasks" to "tasks", "reminders" to "reminders", "lists" to "checklists", "habits" to "habits",
                "focus" to "focus", "plan" to "day plan", "inbox" to "inbox", "places" to "geofenced",
                "commitments" to "leave times", "people" to "people", "calendar_app" to "app's own calendar",
            ),
            Surface.CALL to mapOf(
                "tasks" to "tasks", "reminders" to "reminders", "lists" to "lists", "habits" to "habits",
                "focus" to "focus sessions", "plan" to "day plan", "inbox" to "inbox", "places" to "geofences",
                "commitments" to "commitment times", "people" to "people",
            ),
        )
        words.forEach { (surface, named) ->
            val block = AppKnowledge.block(surface).lowercase()
            AppKnowledge.capabilities.filter { surface in it.surfaces }.forEach { c ->
                val phrase = named[c.id] ?: error("${c.id} has $surface but no expectation in this test")
                assertTrue("$surface block does not name ${c.id} ('$phrase')", phrase.lowercase() in block)
            }
        }
        val live = LiveAssistCore.systemPrompt("Nova", "Sam", linked = true)
        val call = CallController.systemPrompt("Hina", "Ayanda", linked = true)
        assertTrue(live.contains(AppKnowledge.block(Surface.VOICE).lines().first()))
        assertTrue(call.contains(AppKnowledge.block(Surface.CALL).lines().first()))
    }
}
