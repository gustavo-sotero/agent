package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import java.time.LocalTime

/** One clock, used by every editor that asks for a time: quiet hours and a habit's window start and end. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeSheet(initial: LocalTime, eyebrow: String, title: String, onDone: (LocalTime?) -> Unit) {
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    AgentSheet({ onDone(null) }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            SheetHead(androidx.compose.material.icons.Icons.Rounded.Bedtime, eyebrow, title)
            Spacer(Modifier.height(16.dp))
            TimePicker(state)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onDone(null) }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.machines_cancel)) }
                TextButton(onClick = { onDone(LocalTime.of(state.hour, state.minute)) }, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.settings_save)) }
            }
        }
    }
}
