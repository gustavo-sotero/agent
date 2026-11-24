package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.past9.phoneaos.assist.AssistEntry
import com.past9.phoneaos.assist.AssistPrefs
import com.past9.phoneaos.assist.AssistRole
import com.past9.phoneaos.ui.AppSheet

/**
 * Settings > Default assistant: whether the app is the phone's assistant, the two taps that make it so (Android has
 * no dialog for it, so this opens the phone's own page), how the assistant is then called on this phone, and the two
 * switches for what it may know about the screen. A slide-up sheet, never a pop-up.
 *
 * [held], [readScreen] and [readPicture] are only passed by screenshot tests; the app reads the real state.
 */
@Composable
fun AssistantSheet(agentName: String, onDismiss: () -> Unit, held: Boolean? = null, readScreen: Boolean? = null, readPicture: Boolean? = null,
                   steps: AssistRole.Guide? = null, liveVoice: Boolean? = null, liveSees: Boolean? = null) {
    val context = LocalContext.current
    // The phone's picker lists the app under its own label, which is not always the agent's name.
    // Reading it and asking the role manager both cross into the system: off the main thread, with a fallback until each lands.
    val label = com.past9.phoneaos.ui.rememberLoaded(Unit) { runCatching { context.applicationInfo.loadLabel(context.packageManager).toString() }.getOrDefault("").ifBlank { "this app" } }
    val guide = steps ?: remember(label) { AssistRole.guide(label ?: "this app") }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val loadedHeld = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistRole.held(context) }
    val isHeld = held ?: loadedHeld ?: false
    // The switches below read preferences: loaded once per resume, off the main thread, and the person's taps win.
    val loadedScreen = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistPrefs.readScreen(context) }
    val loadedPicture = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistPrefs.readScreenshot(context) }
    val loadedLock = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistPrefs.overLockScreen(context) }
    val loadedLive = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistPrefs.liveVoice(context) }
    val loadedSees = com.past9.phoneaos.ui.rememberLoaded(tick) { AssistPrefs.liveSees(context) }
    var screenNow by remember { mutableStateOf<Boolean?>(null) }
    var pictureNow by remember { mutableStateOf<Boolean?>(null) }
    var lockNow by remember { mutableStateOf<Boolean?>(null) }
    var liveNow by remember { mutableStateOf<Boolean?>(null) }
    var seesNow by remember { mutableStateOf<Boolean?>(null) }
    val screenOn = screenNow ?: readScreen ?: loadedScreen ?: false
    val pictureOn = pictureNow ?: readPicture ?: loadedPicture ?: false
    val lockOn = lockNow ?: loadedLock ?: false
    val liveOn = liveNow ?: liveVoice ?: loadedLive ?: false
    val seesOn = seesNow ?: liveSees ?: loadedSees ?: false
    val cs = MaterialTheme.colorScheme
    AppSheet(Icons.Rounded.Assistant, stringResource(R.string.settings_default_assistant), if (isHeld) stringResource(R.string.assist_is_assistant, agentName) else stringResource(R.string.assist_make_assistant, agentName),
        onDismiss = onDismiss, primary = if (isHeld) stringResource(R.string.assist_try_now) else stringResource(R.string.main_open_settings), primaryEnabled = true,
        onPrimary = { if (isHeld) { AssistEntry.open(context, AssistEntry.SHORTCUT); onDismiss() } else AssistRole.openSettings(context) },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_close)) } }) {
        Text(stringResource(R.string.assist_sheet_intro, agentName),
            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Assistant, null, tint = cs.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.assist_phones_assistant), style = MaterialTheme.typography.titleSmall)
                Text(if (isHeld) stringResource(R.string.rel_on) else stringResource(R.string.assist_off_two_taps), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Icon(if (isHeld) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (isHeld) cs.primary else cs.error)
        }
        if (!isHeld) {
            Spacer(Modifier.height(4.dp))
            guide.steps.forEachIndexed { i, s -> Step(i + 1, s) }
        }
        Spacer(Modifier.height(12.dp))
        Text(if (isHeld) stringResource(R.string.assist_how_to_call) else stringResource(R.string.assist_then_to_call), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        guide.triggers.forEach { t -> Text(t, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 3.dp)) }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.assist_screen_knowledge), style = MaterialTheme.typography.titleSmall)
        SwitchRow(Icons.Rounded.Visibility, stringResource(R.string.assist_read_screen),
            stringResource(R.string.assist_read_screen_line, agentName),
            screenOn) { on -> screenNow = on; if (!on) pictureNow = false; AssistPrefs.setReadScreen(context, on) }
        SwitchRow(Icons.Rounded.Image, stringResource(R.string.assist_send_picture), stringResource(R.string.assist_send_picture_line),
            pictureOn, enabled = screenOn) { on -> pictureNow = on; AssistPrefs.setReadScreenshot(context, on) }
        SwitchRow(Icons.Rounded.Lock, stringResource(R.string.assist_over_lock), stringResource(R.string.assist_over_lock_line),
            lockOn) { on -> lockNow = on; AssistPrefs.setOverLockScreen(context, on) }
        SwitchRow(Icons.Rounded.GraphicEq, stringResource(R.string.assist_live_voice), stringResource(R.string.assist_live_voice_line, agentName),
            liveOn) { on -> liveNow = on; AssistPrefs.setLiveVoice(context, on) }
        SwitchRow(Icons.Rounded.Visibility, "Live sees your screen", "While live voice is on, $agentName looks at your screen about once a second, so \"what is this?\" is answered at once. Needs \"read the screen\" above. Never banking or money apps.",
            seesOn, enabled = screenOn && liveOn) { on -> seesNow = on; AssistPrefs.setLiveSees(context, on) }
        LiveTurnTaking(enabled = liveOn)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.assist_never_reads_money),
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}

@Composable
private fun Step(n: Int, text: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, line: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (enabled) cs.primary else cs.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) cs.onSurface else cs.onSurfaceVariant)
            Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onChange, enabled = enabled)
    }
}

/**
 * Live voice: how long it waits for him to finish before it answers, an optional "wait for me" mode where he taps to talk
 * and taps again when done, and whether it follows his language instead of pinning English. These apply to the next Live
 * session. Inside the sheet, so no pop-up: chips and switches only.
 */
@Composable
internal fun LiveTurnTaking(enabled: Boolean) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    // Preferences: loaded once off the main thread; the person's taps win from then on.
    val loadedPatience = com.past9.phoneaos.ui.rememberLoaded(Unit) { AssistPrefs.livePatience(context) }
    val loadedWait = com.past9.phoneaos.ui.rememberLoaded(Unit) { AssistPrefs.liveWaitForMe(context) }
    val loadedAutoLang = com.past9.phoneaos.ui.rememberLoaded(Unit) { AssistPrefs.liveAutoLanguage(context) }
    var patienceNow by remember { mutableStateOf<String?>(null) }
    var waitNow by remember { mutableStateOf<Boolean?>(null) }
    var langNow by remember { mutableStateOf<Boolean?>(null) }
    val patience = patienceNow ?: loadedPatience ?: com.past9.phoneaos.voice.LiveTuning.Patience.PATIENT.key
    val waitOn = waitNow ?: loadedWait ?: false
    val autoLang = langNow ?: loadedAutoLang ?: false
    Spacer(Modifier.height(16.dp))
    Text("How Live takes turns", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(2.dp))
    Text("How long it waits in silence before it answers. Takes effect on the next Live session.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(com.past9.phoneaos.voice.LiveTuning.Patience.QUICK to "Quick", com.past9.phoneaos.voice.LiveTuning.Patience.PATIENT to "Patient", com.past9.phoneaos.voice.LiveTuning.Patience.VERY to "Very patient").forEach { (p, label) ->
            FilterChip(selected = patience == p.key && !waitOn, enabled = enabled && !waitOn, onClick = { patienceNow = p.key; AssistPrefs.setLivePatience(context, p.key) }, label = { Text(label) })
        }
    }
    SwitchRow(Icons.Rounded.GraphicEq, "Wait for me", "Live only listens between Tap to talk and I'm done, so it never answers before you say so.",
        waitOn, enabled = enabled) { on -> waitNow = on; AssistPrefs.setLiveWaitForMe(context, on) }
    SwitchRow(Icons.Rounded.GraphicEq, "Follow my language", "Understands several languages in one sentence instead of pinning English. Off keeps English pinned.",
        autoLang, enabled = enabled) { on -> langNow = on; AssistPrefs.setLiveAutoLanguage(context, on) }
}
