package com.past9.phoneaos

import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.agent.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The eight P2 experimental toggles drawn on Autonomy > Experimental features must be in the app's self-knowledge. */
class P2FlagsKnowledgeTest {
    private val expected = listOf(
        "mcp" to "Outbound MCP client",
        "webhooks" to "Loopback webhooks",
        "ask_forms" to "Ask forms and key requests",
        "routine_flows" to "Routine flows",
        "crm" to "Local CRM",
        "local_vault" to "Local vault autofill",
        "workflows" to "Workflow DAG runner",
        "channels" to "Local mailbox channels",
    )

    @Test fun knowledgeAndGuideMentionEveryExperimentalToggle() {
        val flags = AppKnowledge.experimentalFlags
        assertEquals(expected, flags)
        val knowledgeBlock = AppKnowledge.block(Surface.MAIN)
        assertTrue("knowledge names experimental toggles", knowledgeBlock.contains("Experimental"))
        assertTrue("knowledge says the toggles are UI-only", knowledgeBlock.contains("UI-only"))
        val prompt = knowledgeBlock + "\n" + SettingsGuide.block()
        assertTrue("prompt guide says off by default", prompt.contains("off by default"))
        flags.forEach { (_, label) ->
            assertTrue("prompt guide misses toggle label $label", prompt.contains(label))
            assertTrue("SettingsGuide misses toggle $label", SettingsGuide.details(SettingsSectionId.AUTONOMY).contains(label))
            assertTrue("SettingsGuide block misses toggle $label", SettingsGuide.block().contains(label))
        }
        val autonomy = SettingsGuide.details(SettingsSectionId.AUTONOMY)
        assertTrue("guide says off by default", autonomy.contains("off by default"))
        assertTrue("guide says UI-only", autonomy.contains("UI-only"))
    }

    @Test fun autonomyScreenFlagKeysMatchTheKnowledgeList() {
        val resourceFile = File("src/main/res/values/strings_p2.xml")
        val xml = resourceFile.readText()
        val screen = File("src/main/java/com/past9/phoneaos/ui/screens/AutonomyScreen.kt").readText()
        expected.forEach { (key, label) ->
            assertTrue("strings_p2.xml misses p2_flag_$key", xml.contains("name=\"p2_flag_$key\">$label</string>"))
            assertTrue("AutonomyScreen misses toggle $key", screen.contains("Triple(\"$key\", R.string.p2_flag_$key"))
        }
        assertTrue("AutonomyScreen still renders eight toggles", Regex("Triple\\(\"[a-z_]+\", R\\.string\\.p2_flag_").findAll(screen).count() == expected.size)
    }
}
