package com.past9.phoneaos

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class SecureInputSheetTest {
    @get:Rule val rule = createComposeRule()

    private fun fillSheet() {
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("canary-secret")
        rule.onNodeWithTag("vault-add-consent").performClick()
    }

    @Test fun saveRequiresBiometricConfirmationAndEmitsTypedValuesAfterApproval() {
        var saved: List<String>? = null
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        SecureInputSheet(gate = gate, onDismiss = {}, onSave = { l, o, k, s -> saved = listOf(l, o, k, s) })
                    }
                }
            }
        }
        fillSheet()
        rule.onNodeWithTag("vault-add-save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf("Shop", "https://shop.example", "login", "canary-secret"), saved)
        assertEquals(1, gate.requests.size)
        val details = gate.requests.single().details.joinToString("\n")
        assertTrue(details.contains("https://shop.example"))
        assertTrue(details.contains("Shop"))
        assertFalse("the secret is never shown on the biometric prompt", details.contains("canary-secret"))
        assertFalse("biometric proof is not stored on the sheet", gate.requests.single().title.contains("canary-secret"))
    }

    @Test fun deniedOrUnavailableBiometricNeverSavesAndShowsError() {
        var saved = 0
        val gate = FakeBiometricGate(BiometricOutcome.DENIED)
        rule.setContent {
            AppTheme(dark = true) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        SecureInputSheet(gate = gate, onDismiss = {}, onSave = { _, _, _, _ -> saved++ })
                    }
                }
            }
        }
        fillSheet()
        rule.onNodeWithTag("vault-add-save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(0, saved)
        rule.onNodeWithTag("vault-add-error").assertExists()
        assertTrue(gate.requests.single().details.joinToString("\n").contains("https://shop.example"))

        gate.outcome = BiometricOutcome.UNAVAILABLE
        rule.onNodeWithTag("vault-add-save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(0, saved)
        assertEquals(2, gate.requests.size)
    }

    @Test fun saveRequiresOriginConsentBeforeBiometric() {
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        SecureInputSheet(gate = gate, onDismiss = {}, onSave = { _, _, _, _ -> })
                    }
                }
            }
        }
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("canary-secret")
        rule.onNodeWithTag("vault-add-save").assertIsNotEnabled()
        assertTrue("no biometric prompt before consent", gate.requests.isEmpty())
    }

    @Test fun changingOriginClearsConsentAgain() {
        rule.setContent {
            AppTheme(dark = true) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        SecureInputSheet(gate = FakeBiometricGate(), onDismiss = {}, onSave = { _, _, _, _ -> })
                    }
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
