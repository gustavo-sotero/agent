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

    @Test fun everyCapabilityOnVoiceOrCallIsGeneratedFromItsCapabilityText() {
        listOf(Surface.VOICE, Surface.CALL).forEach { surface ->
            val block = AppKnowledge.block(surface)
            val expected = AppKnowledge.capabilities.filter { surface in it.surfaces }.map { it.text }
            expected.forEach { text ->
                assertTrue("$surface block must carry the capability text verbatim: ${text.take(40)}", block.contains("- $text"))
            }
            val safety = if (surface == Surface.VOICE) "You cannot do any of it in this session: hand the job over and say one short line."
            else "Never claim a result; start_work and work_status are the only truth."
            assertTrue("$surface block lacks its safety sentence", block.contains(safety))
            assertTrue("$surface block has more bullets than capabilities plus safety", block.lines().size == expected.size + 1)
        }
        val live = LiveAssistCore.systemPrompt("Nova", "Sam", linked = true)
        val call = CallController.systemPrompt("Hina", "Ayanda", linked = true)
        assertTrue(live.contains(AppKnowledge.block(Surface.VOICE).lines().first()))
        assertTrue(call.contains(AppKnowledge.block(Surface.CALL).lines().first()))
    }
}
