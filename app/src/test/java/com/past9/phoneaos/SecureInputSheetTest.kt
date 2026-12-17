package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.SecureInputSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class SecureInputSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun saveRequiresOriginConsentAndEmitsTypedValues() {
        var saved: List<String>? = null
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    SecureInputSheet(onDismiss = {}, onSave = { l, o, k, s -> saved = listOf(l, o, k, s) })
                }
            }
        }
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("canary-secret")
        rule.onNodeWithTag("vault-add-save").assertIsNotEnabled()
        rule.onNodeWithTag("vault-add-consent").performClick()
        rule.onNodeWithTag("vault-add-save").assertIsEnabled().performClick()
        assertEquals(listOf("Shop", "https://shop.example", "login", "canary-secret"), saved)
    }

    @Test fun changingOriginClearsConsentAgain() {
        rule.setContent {
            AppTheme(dark = true) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    SecureInputSheet(onDismiss = {}, onSave = { _, _, _, _ -> })
                }
            }
        }
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("canary-secret")
        rule.onNodeWithTag("vault-add-consent").performClick()
        rule.onNodeWithTag("vault-add-save").assertIsEnabled()
        rule.onNodeWithTag("vault-add-origin").performTextInput(".evil")
        rule.onNodeWithTag("vault-add-save").assertIsNotEnabled()
    }
}
