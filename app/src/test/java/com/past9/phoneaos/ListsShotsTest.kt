package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ListDetailScreen
import com.past9.phoneaos.ui.screens.ListsActions
import com.past9.phoneaos.ui.screens.ListsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The lists index and one list, light and dark, so a clipped row is visible before a phone sees it. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ListsShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    private val groceries = ListRow(id = 1, title = "Groceries", createdAt = 0, updatedAt = 0)
    private val packing = ListRow(id = 2, title = "Packing", createdAt = 0, updatedAt = 0)

    private val items = listOf(
        ListItemRow(id = 1, listId = 1, text = "Milk", position = 0, createdAt = 0, updatedAt = 0),
        ListItemRow(id = 2, listId = 1, text = "Bread", checked = true, position = 1, createdAt = 0, updatedAt = 0),
        ListItemRow(id = 3, listId = 1, text = "Passport", position = 2, createdAt = 0, updatedAt = 0),
    )

    @Test fun listsIndex() = shot("lists-index") {
        ListsScreen(listOf(groceries, packing), mapOf(1L to 3, 2L to 12), ListsActions())
    }

    @Test fun listDetail() = shot("lists-detail") {
        ListDetailScreen(groceries, items, ListsActions())
    }
}
