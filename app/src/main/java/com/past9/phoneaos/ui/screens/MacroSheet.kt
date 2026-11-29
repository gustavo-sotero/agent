package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import com.past9.phoneaos.automation.MacroRules
import com.past9.phoneaos.ui.AppCard

/** The Settings line under Automation, in words. */
object MacroRulesUi {
    /** Without a Context (tests) it stays English. */
    fun allowedLine(allowlistText: String, intentsText: String = "", ctx: android.content.Context? = null): String {
        val macros = MacroRules.parseAllowlist(allowlistText).size
        val intents = com.past9.phoneaos.automation.IntentRules.parseAllowlist(intentsText).size
        fun qty(id: Int, n: Int, en: String) = ctx?.resources?.getQuantityString(id, n, n) ?: en
        return when {
            macros == 0 && intents == 0 -> ctx?.getString(R.string.macro_line_none) ?: "Intents and macros \u00b7 anything that changes something asks you first"
            else -> {
                val parts = listOfNotNull(
                    macros.takeIf { it > 0 }?.let { qty(R.plurals.macro_count, it, "$it macro${if (it == 1) "" else "s"}") },
                    intents.takeIf { it > 0 }?.let { qty(R.plurals.macro_intent_count, it, "$it app intent${if (it == 1) "" else "s"}") },
                )
                val joined = if (parts.size == 2) ctx?.getString(R.string.macro_and, parts[0], parts[1]) ?: parts.joinToString(" and ") else parts[0]
                ctx?.getString(R.string.macro_line_some, joined) ?: "$joined can run without asking; others ask"
            }
        }
    }
}

/** One localized, line-numbered inline error for a malformed Automation allowlist line. */
@Composable
internal fun ruleProblemLine(problem: com.past9.phoneaos.automation.RuleProblem): String = when (problem) {
    is com.past9.phoneaos.automation.RuleProblem.Macro -> stringResource(
        when (problem.reason) {
            com.past9.phoneaos.automation.MacroRuleError.TOO_LONG -> R.string.macro_error_too_long
            com.past9.phoneaos.automation.MacroRuleError.CONTROL -> R.string.macro_error_control
        }, problem.line,
    )
    is com.past9.phoneaos.automation.RuleProblem.Intent -> stringResource(
        when (problem.reason) {
            com.past9.phoneaos.automation.IntentRuleError.EMPTY_ACTION -> R.string.intent_error_empty_action
            com.past9.phoneaos.automation.IntentRuleError.INVALID_ACTION -> R.string.intent_error_invalid_action
            com.past9.phoneaos.automation.IntentRuleError.UNKNOWN_ACTION -> R.string.intent_error_unknown_action
            com.past9.phoneaos.automation.IntentRuleError.INVALID_PACKAGE -> R.string.intent_error_invalid_package
            com.past9.phoneaos.automation.IntentRuleError.UNKNOWN_PACKAGE -> R.string.intent_error_unknown_package
        }, problem.line,
    )
}

/**
 * Settings > Automation > Agent talks to your apps: what may run without asking (app intents and macros), a test for
 * each, the MacroDroid recipe to copy and the optional MacroDroid webhook. A slide-up sheet in the app's own pieces, never a pop-up.
 */
@Composable
internal fun MacroSheet(actions: MacroActions, onDismiss: () -> Unit) {
    val clip = LocalClipboardManager.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // The saved allowlists come from preferences: load them once, and let the person's edits win from then on.
    val loadedAllow = com.past9.phoneaos.ui.rememberLoaded(Unit) { actions.allowlist() }
    val loadedWebhookOn = com.past9.phoneaos.ui.rememberLoaded(Unit) { actions.webhookOn() }
    val loadedWebhookId = com.past9.phoneaos.ui.rememberLoaded(Unit) { actions.webhookId() }
    val loadedIntents = com.past9.phoneaos.ui.rememberLoaded(Unit) { actions.intents() }
    var allowNow by remember { mutableStateOf<String?>(null) }
    var webhookOnNow by remember { mutableStateOf<Boolean?>(null) }
    var webhookIdNow by remember { mutableStateOf<String?>(null) }
    var intentsNow by remember { mutableStateOf<String?>(null) }
    val allow = allowNow ?: loadedAllow ?: ""
    val webhookOn = webhookOnNow ?: loadedWebhookOn ?: false
    val webhookId = webhookIdNow ?: loadedWebhookId ?: ""
    val intents = intentsNow ?: loadedIntents ?: ""
    var testResult by remember { mutableStateOf<String?>(null) }
    var mapsResult by remember { mutableStateOf<String?>(null) }
    val macroProblems = com.past9.phoneaos.automation.MacroRules.problems(allow)
    val intentProblems = com.past9.phoneaos.automation.IntentRules.problems(intents)
    val recipe = remember(allow) { MacroRules.recipe(MacroRules.parseAllowlist(allow).firstOrNull() ?: "Wifi off") }
    // The test runs the user's own first macro when they have listed one, so they test the thing they made.
    val testMacro = MacroRules.parseAllowlist(allow).firstOrNull() ?: MacroRules.TEST_MACRO
    // What the editor understood from each list, so a line it did not parse is visible before saving.
    val macroNames = remember(allow) { MacroRules.parseAllowlist(allow) }
    val intentSummary = remember(intents) { com.past9.phoneaos.automation.IntentRules.summary(intents) }
    // One Save: nothing is written while typing, so a half-typed line never reaches the stored list the agent runs by.
    fun save() {
        if (macroProblems.isEmpty()) actions.setAllowlist(allow)
        if (intentProblems.isEmpty()) actions.setIntents(intents)
        if (loadedWebhookId != null || webhookIdNow != null) actions.setWebhookId(webhookId)
    }
    com.past9.phoneaos.ui.AppSheet(Icons.Rounded.SmartToy, stringResource(R.string.macro_eyebrow), stringResource(R.string.macro_title),
        onDismiss = onDismiss, primary = stringResource(R.string.machines_save),
        primaryEnabled = macroProblems.isEmpty() && intentProblems.isEmpty() && (loadedAllow != null || loadedIntents != null),
        onPrimary = { save(); onDismiss() }) {
            com.past9.phoneaos.ui.SheetHead(Icons.Rounded.SmartToy, stringResource(R.string.macro_eyebrow), stringResource(R.string.macro_title),
                stringResource(R.string.macro_intro))
            Spacer(Modifier.height(20.dp))
            com.past9.phoneaos.ui.SheetField(intents, { intentsNow = it }, stringResource(R.string.macro_intents), stringResource(R.string.macro_intents_hint),
                minLines = 2, mono = true, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                isError = intentProblems.isNotEmpty(), supportingText = intentProblems.firstOrNull()?.let { ruleProblemLine(it) })
            Text(stringResource(R.string.macro_parsed_intents, intentSummary.pairs.size, intentSummary.anyApp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            Text(stringResource(R.string.macro_intents_body),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Place, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.macro_test_maps), style = MaterialTheme.typography.titleSmall)
                        Text(mapsResult?.let { if (it.startsWith("sent")) stringResource(R.string.macro_maps_sent) else it.replaceFirstChar { c -> c.uppercase() } }
                            ?: stringResource(R.string.macro_maps_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (mapsResult?.startsWith("failed") == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { mapsResult = actions.testMaps() }) { Text(stringResource(R.string.chat_open), style = MaterialTheme.typography.labelLarge) }
                }
            }
            Spacer(Modifier.height(20.dp))
            com.past9.phoneaos.ui.SheetField(allow, { allowNow = it }, stringResource(R.string.macro_allowed), stringResource(R.string.macro_allowed_hint),
                minLines = 3, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                isError = macroProblems.isNotEmpty(), supportingText = macroProblems.firstOrNull()?.let { ruleProblemLine(it) })
            Text(if (macroNames.isEmpty()) stringResource(R.string.macro_parsed_macros_none)
                else stringResource(R.string.macro_parsed_macros, macroNames.size, macroNames.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            Text(stringResource(R.string.macro_allowed_body),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            Spacer(Modifier.height(8.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.macro_test), style = MaterialTheme.typography.titleSmall)
                        Text(testResult?.let { if (it == "sent") stringResource(R.string.macro_test_sent, testMacro) else it.replaceFirstChar { c -> c.uppercase() } }
                            ?: stringResource(R.string.macro_test_yours, testMacro).takeIf { MacroRules.parseAllowlist(allow).isNotEmpty() } ?: stringResource(R.string.macro_test_default, MacroRules.TEST_MACRO),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testResult?.startsWith("failed") == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { testResult = actions.test(testMacro) }) { Text(stringResource(R.string.camera_send), style = MaterialTheme.typography.labelLarge) }
                }
            }
            Spacer(Modifier.height(16.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ContentCopy, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.macro_setup), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { clip.setText(AnnotatedString(recipe)); com.past9.phoneaos.ui.AppNotice.say(ctx.getString(R.string.macro_recipe_copied)) }) {
                        Text(stringResource(R.string.rec_copy), style = MaterialTheme.typography.labelLarge)
                    }
                }
                SelectionContainer {
                    Text(recipe, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.macro_webhook), style = MaterialTheme.typography.titleSmall)
                        Text(if (webhookOn) stringResource(R.string.macro_webhook_on)
                            else stringResource(R.string.macro_webhook_off),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(webhookOn, { on -> webhookOnNow = on; actions.setWebhookOn(on) })
                }
                if (webhookOn) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    com.past9.phoneaos.ui.SheetField(webhookId, { webhookIdNow = it }, stringResource(R.string.macro_webhook_id),
                        stringResource(R.string.macro_webhook_hint), singleLine = true, mono = true,
                        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None))
                }
            }
    }
}
