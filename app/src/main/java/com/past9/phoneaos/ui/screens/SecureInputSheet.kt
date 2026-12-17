package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SheetHead

/**
 * Secure input sheet for the phone-local vault: the secret is typed on a masked field, never echoed into chat or
 * tool results, and the origin is shown for explicit first-use consent before saving. Card PAN/CVV data is refused
 * by the local vault core and stated on the sheet.
 */
@Composable
fun SecureInputSheet(onDismiss: () -> Unit, onSave: (String, String, String, String) -> Unit) {
    var label by remember { mutableStateOf("") }
    var origin by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("login") }
    var secret by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("vault-add-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.Lock, stringResource(R.string.vault_title), stringResource(R.string.vault_add), stringResource(R.string.vault_sub))
            }
            AppTextField(label, { label = it }, Modifier.fillMaxWidth().testTag("vault-add-label"), label = { Text(stringResource(R.string.vault_label)) }, singleLine = true)
            AppTextField(origin, { origin = it; consent = false }, Modifier.fillMaxWidth().testTag("vault-add-origin"), label = { Text(stringResource(R.string.vault_origin)) }, singleLine = true)
            AppTextField(kind, { kind = it }, Modifier.fillMaxWidth().testTag("vault-add-kind"), label = { Text(stringResource(R.string.vault_kind)) }, singleLine = true)
            AppTextField(secret, { secret = it }, Modifier.fillMaxWidth().testTag("vault-add-secret"), label = { Text(stringResource(R.string.vault_secret)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation())
            Row(
                Modifier.fillMaxWidth().testTag("vault-add-consent").clickable { consent = !consent },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = consent, onCheckedChange = { consent = it })
                Text(stringResource(R.string.vault_consent, origin.trim().ifBlank { "origin" }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(R.string.vault_no_cards), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            Button(
                onClick = { onSave(label.trim(), origin.trim(), kind.trim(), secret) },
                enabled = label.isNotBlank() && origin.isNotBlank() && kind.isNotBlank() && secret.isNotBlank() && consent,
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("vault-add-save"),
            ) { Text(stringResource(R.string.vault_save)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}
