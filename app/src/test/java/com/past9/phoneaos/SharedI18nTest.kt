package com.past9.phoneaos

import com.past9.phoneaos.assist.AssistRole
import com.past9.phoneaos.voice.CallCore
import com.past9.phoneaos.wakeword.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared foundations, held to their promises in the source itself: nothing on the audited surfaces builds its own
 * English, and every key this workstream added exists in every language.
 *
 * A pure JVM test: it reads the files, so a literal that creeps back in fails here even if no screenshot covers it.
 */
class SharedI18nTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "scripts/check-translations.py").isFile }
    private val src = File(root, "app/src/main/java/com/past9/phoneaos")
    private fun code(path: String): String = File(src, path).readText()

    /** The surfaces Appendix A Task B3 names, as the audit found them. */
    private val audited = listOf(
        "ui/Components.kt", "ui/ProjectSwitcher.kt", "remote/MeshDevices.kt", "ui/screens/Chat.kt",
        "ui/screens/AssistantSheet.kt", "assist/AssistRole.kt", "ui/screens/LiveCallParts.kt", "ui/screens/Voice.kt",
        "voice/CallCore.kt", "ui/screens/People.kt", "ui/screens/Recordings.kt", "ui/screens/ScreenRunsSheets.kt",
        "screen/ScreenLearned.kt", "wakeword/WakeDetector.kt", "ui/screens/WakeWordSheet.kt", "ui/screens/WakeupsSheet.kt",
        "ui/screens/Connections.kt", "ui/screens/Settings.kt", "ui/screens/Routines.kt",
    )

    /** No source builds a relative time in English any more: the one helper left reads the resources. */
    @Test
    fun auditedLiteralsAreGone() {
        val all = src.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val rawTime = all.filter { it.readText().contains("fun relativeTime(") }
        assertEquals("raw relativeTime() helpers left: $rawTime", emptyList<File>(), rawTime)

        // The separator always has its spaces: " · " reads, "a·b" is a leftover from a broken paste.
        for (name in audited) {
            val text = code(name)
            text.forEachIndexed { i, c ->
                if (c == '\u00b7') {
                    val before = text.getOrNull(i - 1)
                    val after = text.getOrNull(i + 1)
                    assertTrue("$name: separator without spaces near ${text.substring((i - 30).coerceAtLeast(0), (i + 30).coerceAtMost(text.length))}",
                        before == ' ' && after == ' ')
                }
            }
        }

        // The save sheet no longer sniffs a "Saved" prefix: the typed result says what happened.
        assertFalse("the save sheet sniffs the wording again", code("ui/screens/ScreenRunsSheets.kt").contains("startsWith(\"Saved\")"))
        assertTrue("the typed result is what it asks for", code("ui/screens/ScreenRunsSheets.kt").contains("ScreenLearned.SaveResult"))
        assertTrue(code("screen/ScreenLearned.kt").contains("fun saveResult("))

        // Display casing follows the reader's language (Turkish i included).
        for (name in audited) {
            // Char.uppercase() inside replaceFirstChar takes no locale by design; a String call on display text does.
            val bare = code(name).lines().count { it.contains("uppercase()") && !it.contains("replaceFirstChar") }
            assertEquals("$name still uppercases without a locale", 0, bare)
        }
    }

    /** The relative time is written from resources, so every language reads its own words. */
    @Test
    fun relativeTimeUsesResourcesAndLocaleCasing() {
        val components = code("ui/Components.kt")
        assertTrue("relativeTimeText is the one path", components.contains("fun relativeTimeText("))
        assertTrue("it reads the resources", components.contains("R.string.ui_min_ago"))
        assertTrue("the composable wraps it", components.contains("fun relativeTimeL("))
    }

    /** A call's title and the wake sensitivity are facts plus resources, never a fixed English sentence. */
    @Test
    fun callTitleAndSensitivityUseResources() {
        assertEquals(com.past9.phoneaos.voice.CallTitle(180, 12), CallCore.callTitle(12, 1_000L, 181_000L))
        assertTrue("the title is built by the screen", code("ui/screens/LiveCallParts.kt").contains("fun titleText("))
        assertTrue(code("ui/screens/LiveCallParts.kt").contains("R.string.chat_voice_call"))
        assertEquals(R.string.assist_role_on, AssistRole.line(true))
        assertEquals(R.string.assist_role_off, AssistRole.line(false))
        val labels = Sensitivity::class.java.methods.map { it.name }
        assertFalse("Sensitivity still carries English labels", labels.contains("getLabel"))
    }

    /** Every key the shared foundations introduced is in every locale, with words of its own. */
    @Test
    fun newStringKeysMatchAllLocales() {
        val keys = listOf(
            "assist_this_app", "assist_role_on", "assist_role_off", "assist_guide_samsung", "assist_live_screen_title",
            "assist_patience_quick", "assist_wait_for_me_title", "assist_follow_language_title",
            "wake_sensitivity_strict", "wake_sensitivity_strict_line", "wake_sensitivity_easy_line",
            "wake_severity_critical", "wake_severity_urgent", "wake_severity_heads_up", "wake_up_test_failed",
            "conn_device_phone", "conn_device_last_seen", "conn_device_not_seen", "conn_status_failed", "conn_status_unknown",
            "people_no_entry", "people_spoke_today", "people_spoke_days", "people_spoke_weeks", "people_in_days",
            "chat_voice_call", "chat_live_voice", "chat_sent_to_agent", "chat_handed_to_agent", "chat_you_said",
            "ui_size_kb", "ui_size_mb", "ui_size_gb", "rec_len_min_sec", "rec_len_sec",
        )
        // values, values-night and the like carry no translations; the languages are the ones with strings.
        val folders = File(root, "app/src/main/res").listFiles()!!.filter { it.isDirectory && File(it, "strings_more.xml").isFile }
        assertEquals("55 language folders expected", 55, folders.size)
        val missing = mutableListOf<String>()
        for (dir in folders) {
            val text = dir.listFiles()!!.filter { it.extension == "xml" }.joinToString("\n") { it.readText() }
            for (key in keys) {
                val m = Regex("""name="$key">([^<]*)<""").find(text)
                if (m == null || m.groupValues[1].isBlank()) missing += "${dir.name}/$key"
            }
        }
        assertEquals("keys missing from a language: ${missing.take(20)}", emptyList<String>(), missing)
    }
}
