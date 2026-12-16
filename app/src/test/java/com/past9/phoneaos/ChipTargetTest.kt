package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.AppFilterChip
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Every raw FilterChip in the app goes through AppFilterChip, which declares the 48 dp floor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChipTargetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun noRawFilterChipCallRemainsInMainSource() {
        val raw = Regex("""(?:\.|(?<![\w.]))FilterChip\(""")
        val offenders = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "AppFilterChip.kt" && it.name != "ChipTargetTest.kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (raw.containsMatchIn(l)) "${f.path}:${i + 1}: ${l.trim()}" else null } }
            .toList()
        assertTrue("unwrapped FilterChip calls (use AppFilterChip or ChoiceChips):\n${offenders.joinToString("\n")}", offenders.isEmpty())
        val rawImports = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "AppFilterChip.kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (l.trim() == "import androidx.compose.material3.FilterChip") "${f.path}:${i + 1}" else null } }
            .toList()
        assertTrue("raw FilterChip imports outside the wrapper:\n${rawImports.joinToString("\n")}", rawImports.isEmpty())
        val wrapper = File("src/main/java/com/past9/phoneaos/ui/AppFilterChip.kt").readText()
        assertTrue(wrapper.contains("heightIn(min = MinTarget)"))
    }

    @Test fun wrapperAppliesTheFloorAndForwardsSelection() {
        var clicked = 0
        var selected = false
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    AppFilterChip(selected, { clicked++ }, label = { Text("Chip") })
                }
            }
        }
        rule.onNodeWithText("Chip").assertHeightIsAtLeast(MinTarget).performClick()
        assertEquals(1, clicked)
        assertFalse(selected)
        val components = File("src/main/java/com/past9/phoneaos/ui/Components.kt").readText()
        assertTrue(components.contains("val MinTarget: Dp = 48.dp"))
    }
}
