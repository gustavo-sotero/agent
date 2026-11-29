package com.past9.phoneaos.voice

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.system.Background
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.ErrorState
import com.past9.phoneaos.ui.SheetHead

enum class MicRecoveryAction { NONE, ASK, SETTINGS }

/**
 * What a refused microphone may do next. Granted: nothing. A first refusal (never asked, or the system still explains
 * why it is needed): ask again. A refusal after the prompt where the phone no longer offers a rationale: only Settings
 * can bring it back, so the prompt is never relaunched in a loop.
 */
fun micRecovery(granted: Boolean, asked: Boolean, rationale: Boolean): MicRecoveryAction = when {
    granted -> MicRecoveryAction.NONE
    !asked || rationale -> MicRecoveryAction.ASK
    else -> MicRecoveryAction.SETTINGS
}

/** Process memory of "the system prompt was shown", filled when any launcher asks, read when a refusal is explained. */
object MicAsk {
    @Volatile var asked: Boolean = false
}

/**
 * The microphone refusal, as one sheet for the call and the dictation: Try again for a first refusal, Open Settings
 * once the phone will no longer ask. Nothing behind it (a draft, a call) is changed or cleared.
 */
@Composable
fun MicRecoverySheet(permanent: Boolean, onTryAgain: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var settingsFailed by remember { mutableStateOf(false) }
    AgentSheet(onDismiss) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.MicOff, stringResource(R.string.mic_recovery_eyebrow),
                stringResource(if (permanent) R.string.mic_recovery_settings_title else R.string.mic_recovery_title))
            Spacer(Modifier.height(12.dp))
            ErrorState(
                title = stringResource(if (permanent) R.string.mic_recovery_settings_title else R.string.mic_recovery_title),
                line = stringResource(if (permanent) R.string.mic_recovery_settings_line else R.string.mic_recovery_line),
                onRetry = if (permanent) null else onTryAgain,
                onDismiss = onDismiss,
            )
            if (permanent) {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val opened = runCatching { Background.openAppDetails(context) }.getOrDefault(false)
                        settingsFailed = !opened
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(stringResource(R.string.mic_recovery_open_settings), style = MaterialTheme.typography.titleMedium) }
                if (settingsFailed) {
                    Spacer(Modifier.height(8.dp))
                    ErrorState(
                        title = stringResource(R.string.mic_recovery_settings_title),
                        line = stringResource(R.string.mic_recovery_settings_failed),
                        onRetry = {
                            val opened = runCatching { Background.openAppDetails(context) }.getOrDefault(false)
                            settingsFailed = !opened
                        },
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }
}
