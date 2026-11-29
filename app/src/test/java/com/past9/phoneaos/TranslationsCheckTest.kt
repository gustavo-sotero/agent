package com.past9.phoneaos

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Runs scripts/check-translations.py and scripts/test_check_translations.py. The first holds every values-* folder
 * to the English one (same keys, placeholders, HTML, escaping, plural categories, no English left); the second
 * proves the checker goes red on planted bad files. Skipped only when no working Python 3 is installed.
 */
class TranslationsCheckTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "scripts/check-translations.py").isFile }

    /**
     * Windows ships `python3.exe` as a Microsoft Store stub: the process starts, prints "Python was not found" and
     * exits 9009, so a missing interpreter looks like a failing gate. Ask each candidate to actually run Python 3
     * and skip the test only when none of them can.
     */
    private fun interpreter(): List<String>? = listOf(listOf("python3"), listOf("python"), listOf("py", "-3")).firstOrNull { cmd ->
        try {
            val p = ProcessBuilder(cmd + listOf("-c", "import sys; sys.exit(0 if sys.version_info[0] == 3 else 1)"))
                .directory(root).redirectErrorStream(true).start()
            p.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            p.waitFor() == 0
        } catch (e: java.io.IOException) {
            false
        }
    }

    private fun python(vararg args: String): Pair<Int, String>? {
        val cmd = interpreter() ?: return null
        return try {
            val p = ProcessBuilder(cmd + listOf("-I") + args).directory(root).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader(StandardCharsets.UTF_8).readText(); p.waitFor() to out
        } catch (e: java.io.IOException) {
            null
        }
    }

    @Test fun everyTranslationMatchesTheEnglishStrings() {
        val r = python("scripts/check-translations.py", "--quiet"); assumeTrue("no Python 3 installed", r != null)
        assertEquals(r!!.second, 0, r.first)
    }

    @Test fun theCheckerGoesRedOnBadFiles() {
        val r = python("scripts/test_check_translations.py"); assumeTrue("no Python 3 installed", r != null)
        assertEquals(r!!.second, 0, r.first)
    }
}
