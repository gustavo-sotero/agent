package com.past9.phoneaos.ui.screens

import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserHandoffTarget
import com.past9.phoneaos.browser.BrowserUiState

/**
 * Watch any of the agent's browsers live, or take over (sign in, solve a captcha) and hand it back.
 * Each profile is its own set of signed-in accounts; helpers get their own browsers too.
 */
@Composable
fun BrowserScreen(engines: Map<String, BrowserEngine>, profiles: List<String>, actions: BrowserActions,
                  handoff: BrowserHandoffTarget? = null) {
    // A handoff names the exact browser (owner/profile) it was opened for: opening the screen on another engine
    // would make Hand back answer an address the user never looked at, so that engine wins when it exists.
    var selected by remember(engines.keys, handoff?.engineKey) {
        mutableStateOf(
            handoff?.engineKey?.takeIf { engines.containsKey(it) }
                ?: engines.keys.firstOrNull { it.startsWith("main/") }
                ?: engines.keys.firstOrNull(),
        )
    }
    val engine = selected?.let { engines[it] }
    val empty = remember { kotlinx.coroutines.flow.MutableStateFlow(BrowserUiState()) }
    val state by (engine?.ui ?: empty).collectAsState()
    BrowserUi(
        state = state,
        selectedKey = selected,
        profiles = profiles,
        handoff = handoff,
        actions = actions,
        onSelect = { key -> if (engines.containsKey(key)) selected = key else actions.onProfile(key.removePrefix("main/")) },
        onAddProfile = {},
    ) { inner ->
        if (engine != null) key(selected) {
            AndroidView(
                factory = { ctx -> FrameLayout(ctx).also { engine.attachTo(it) } },
                onRelease = { engine.detachFrom(it) },
                modifier = Modifier.padding(inner).fillMaxSize(),
            )
        }
    }
}
