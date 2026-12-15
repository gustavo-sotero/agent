package com.past9.phoneaos

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The XML checker cannot see English built in Kotlin. These are the notification, channel, action and
 * accessibility paths that used to inject it, so a literal passed straight into them fails with file:line.
 */
class HardcodedUserCopyTest {
    private val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    private val files = listOf(
        "screen/Screens.kt",
        "people/PersonReminders.kt",
        "automation/AndroidIntents.kt",
        "system/ForegroundGuard.kt",
        "ui/screens/Chat.kt",
        "wakeup/WakeUpService.kt",
        "wakeup/WakeUpActivity.kt",
        "wakeup/WakePermissions.kt",
    )

    private val dangerous = listOf(
        Regex("""phone\.notify\(\s*"[^"]"""),
        Regex("""\.setContentTitle\(\s*"[^"]"""),
        Regex("""\.setContentText\(\s*"[^"]"""),
        Regex("""NotificationChannel\([^)]*,\s*"[^"]"""),
        Regex("""\.addAction\([^)]*,\s*"[^"]"""),
        Regex("""setContentDescription\(\s*"[^"]"""),
    )

    @Test fun namedNotificationPathsDoNotInjectEnglishLiterals() {
        val bad = mutableListOf<String>()
        for (name in files) {
            val file = File(root, "com/past9/phoneaos/$name")
            assertTrue("missing guard target: ${file.path}", file.isFile)
            var inBlock = false
            file.readLines().forEachIndexed { index, raw ->
                var line = raw
                if (inBlock) {
                    if (line.contains("*/")) {
                        line = line.substringAfter("*/")
                        inBlock = false
                    } else return@forEachIndexed
                }
                while (line.contains("/*")) {
                    val start = line.indexOf("/*")
                    val close = line.indexOf("*/", start)
                    if (close >= 0) line = line.removeRange(start, close + 2)
                    else {
                        line = line.substring(0, start)
                        inBlock = true
                    }
                }
                line = line.substringBefore("//")
                if (dangerous.any { it.containsMatchIn(line) }) bad += "${file.path}:${index + 1}: ${raw.trim()}"
            }
        }
        assertTrue("User-visible copy must live in string resources:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
