package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import kotlinx.coroutines.launch

/**
 * PayPal in Connections: the user pastes their own PayPal app's client ID and secret (sandbox), checked with a
 * token call before it's saved. [connected] is a short label when set ("Sandbox · AbC1…"), null when not.
 */
@Composable
fun PayPalLine(connected: String?, save: suspend (String, String) -> String?, remove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Payments, null, tint = cs.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.paypal_title), style = MaterialTheme.typography.titleSmall)
                Text(connected ?: stringResource(R.string.paypal_subtitle), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (connected != null) Icon(Icons.Rounded.CheckCircle, stringResource(R.string.paypal_on), tint = LocalExtra.current.success)
            else Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            if (connected != null) {
                Text(stringResource(R.string.paypal_description), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                TextButton(onClick = { remove(); open = false }) { Text(stringResource(R.string.paypal_remove), color = cs.error) }
            } else PayPalKeyForm(save) { open = false }
        }
    }
}

@Composable
fun PayPalKeyForm(save: suspend (String, String) -> String?, onSaved: () -> Unit) {
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column {
        Text(stringResource(R.string.paypal_sandbox), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.paypal_instructions), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        com.past9.phoneaos.ui.AppTextField(id, { id = it.trim(); error = null }, label = { Text(stringResource(R.string.paypal_client_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
        Spacer(Modifier.height(8.dp))
        com.past9.phoneaos.ui.AppTextField(secret, { secret = it.trim(); error = null }, label = { Text(stringResource(R.string.paypal_secret)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, isError = error != null, supportingText = error?.let { { Text(it) } })
        Spacer(Modifier.height(8.dp))
        Button(onClick = { scope.launch { busy = true; error = save(id, secret); busy = false; if (error == null) onSaved() } },
            enabled = id.length > 10 && secret.length > 10 && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) stringResource(R.string.paypal_checking) else stringResource(R.string.paypal_connect)) }
    }
}
