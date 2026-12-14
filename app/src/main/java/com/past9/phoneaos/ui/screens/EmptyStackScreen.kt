package com.past9.phoneaos.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.ErrorState

/**
 * The shell's last resort: the back stack ran out of entries and there is no destination to draw. It is not an empty
 * screen pretending to be the chat — it says so and offers the one action that rebuilds the stack, hinged on the chat.
 */
@Composable
fun EmptyStackScreen(onReload: () -> Unit, modifier: Modifier = Modifier) {
    ErrorState(
        title = stringResource(R.string.shell_empty_title),
        line = stringResource(R.string.shell_empty_line),
        modifier = modifier,
        onRetry = onReload,
        retryTag = "shell-reload",
        // The same rebuild, named the way the user thinks of it: there is no screen to go back to, only the chat.
        secondaryLabel = stringResource(R.string.ui_nav_chat),
        onSecondary = onReload,
    )
}
