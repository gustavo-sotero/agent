package com.past9.phoneaos.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.voice.CallState
import com.past9.phoneaos.voice.MicAsk
import com.past9.phoneaos.voice.MicRecoveryAction
import com.past9.phoneaos.voice.Tts
import com.past9.phoneaos.voice.micRecovery
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R

data class VoiceActions(
    val setTts: (provider: String, voice: String) -> Unit = { _, _ -> },
    val setKey: (provider: String, key: String) -> Unit = { _, _ -> },
    val hasKey: (provider: String) -> Boolean = { false },
    val preview: () -> Unit = {},
    val setSpeak: (Boolean) -> Unit = {},
    val setLive: (Boolean) -> Unit = {},
    val setAutoPlay: (Boolean) -> Unit = {},
    /** Opens the phone-wide text-to-speech settings; false when no Settings activity could be opened. */
    val openSystemVoiceSettings: () -> Boolean = { false },
)

/** Slide-up: who speaks for your agent, with which key, and whether you can call it. */
@Composable
fun VoiceSheet(s: AgentSettings, actions: VoiceActions, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val providers = listOf("system" to stringResource(R.string.voice_provider_phone), "gemini" to "Google", "openai" to "OpenAI", "elevenlabs" to "ElevenLabs")
    com.past9.phoneaos.ui.AgentSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = com.past9.phoneaos.ui.sidePad(24.dp, com.past9.phoneaos.ui.Readable.FORM)).padding(bottom = 32.dp)) {
            Text(stringResource(R.string.voice_eyebrow), style = Eyebrow, color = cs.primary)
            Text(stringResource(R.string.voice_how_sounds, s.agentName), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.voice_intro), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                providers.forEachIndexed { i, (id, label) ->
                    ToggleButton(s.ttsProvider == id, { actions.setTts(id, "") }, modifier = Modifier.weight(1f),
                        shapes = when (i) { 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes(); providers.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes(); else -> ButtonGroupDefaults.connectedMiddleButtonShapes() }) {
                        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (s.ttsProvider != "system") {
                Spacer(Modifier.height(16.dp))
                var key by remember(s.ttsProvider) { mutableStateOf("") }
                val has = actions.hasKey(s.ttsProvider)
                com.past9.phoneaos.ui.AppTextField(key, { key = it.trim() }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                    label = { Text(when (s.ttsProvider) { "gemini" -> stringResource(R.string.voice_key_google); "openai" -> stringResource(R.string.voice_key_openai); else -> stringResource(R.string.voice_key_eleven) }) },
                    supportingText = { Text(if (has) stringResource(R.string.voice_key_saved) else stringResource(R.string.voice_key_needed)) },
                    trailingIcon = { if (key.length > 10) TextButton(onClick = { actions.setKey(s.ttsProvider, key); key = "" }) { Text(stringResource(R.string.voice_save)) } })
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.voice_eyebrow), style = Eyebrow, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tts.voices[s.ttsProvider].orEmpty().forEachIndexed { i, v ->
                        val sel = s.ttsVoice == v.id || (s.ttsVoice.isBlank() && i == 0)
                        com.past9.phoneaos.ui.AppFilterChip(sel, { actions.setTts(s.ttsProvider, v.id) }, label = { Text(v.label) }, shape = RoundedCornerShape(50))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = actions.preview, enabled = has, shapes = ButtonDefaults.shapes()) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.voice_hear)) }
            } else {
                // The phone's own voice is chosen in the phone's Settings, not hidden: say where and offer the route.
                Spacer(Modifier.height(16.dp))
                Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text(stringResource(R.string.voice_system_title), style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.voice_system_line), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        var failed by remember { mutableStateOf(false) }
                        OutlinedButton(
                            onClick = { failed = !actions.openSystemVoiceSettings() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.voice_system_open)) }
                        if (failed) {
                            Spacer(Modifier.height(8.dp))
                            com.past9.phoneaos.ui.ErrorState(
                                title = stringResource(R.string.voice_system_title),
                                line = stringResource(R.string.voice_system_failed),
                                onRetry = { failed = !actions.openSystemVoiceSettings() },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.voice_autoplay_notes), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.voice_autoplay_notes_sub), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(s.autoPlayEarphones, actions.setAutoPlay)
            }
            Spacer(Modifier.height(16.dp))
            Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Call, null, tint = cs.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.voice_live), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.voice_live_sub, s.agentName), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }

                    }
                    Spacer(Modifier.height(8.dp))
                    // No switch: the phone button in the chat is always there, and works whenever a Google key is saved.
                    if (actions.hasKey("gemini")) Text(stringResource(R.string.voice_live_ready), style = MaterialTheme.typography.bodySmall, color = cs.primary)
                    else Text(stringResource(R.string.voice_live_needs), style = MaterialTheme.typography.bodySmall, color = cs.tertiary)
                }
            }
        }
    }
}

/** What the call is doing right now, in a word or two. Always one of these, never blank. Without a Context (tests) it stays English. */
fun callStatusLabel(st: CallState, ctx: android.content.Context? = null): String {
    fun t(id: Int, en: String, vararg a: Any) = ctx?.getString(id, *a) ?: en
    val base = when (st.phase) {
        "listening" -> if (st.muted) t(R.string.voice_muted, "Muted") else t(R.string.voice_listening, "Listening")
        "thinking" -> t(R.string.svc_work_on_it, "Working on it")
        "speaking" -> t(R.string.voice_talking, "Talking")
        "reconnecting" -> t(R.string.voice_reconnecting, "Reconnecting")
        "failed" -> if (st.needsMic) t(R.string.voice_mic_needed, "Microphone needed") else t(R.string.voice_failed, "Couldn't connect")
        "ended" -> if (st.error.isNotBlank()) t(R.string.voice_cut_off, "Call cut off") else t(R.string.voice_ended, "Call ended")
        else -> t(R.string.voice_connecting_short, "Connecting")
    }
    return if (st.muted && st.active && st.phase != "listening") t(R.string.voice_status_muted, "$base, you're muted", base) else base
}

/** The sound button's label and icon for where the sound comes out. */
@Composable
private fun routeLabel(route: String): String = when (route) {
    "EARPIECE" -> stringResource(R.string.voice_route_earpiece); "BLUETOOTH" -> stringResource(R.string.voice_route_bluetooth); "WIRED" -> stringResource(R.string.voice_route_earphones); "USB" -> stringResource(R.string.voice_route_headset); "HEARING_AID" -> stringResource(R.string.voice_route_hearing_aid); else -> stringResource(R.string.voice_route_speaker)
}

/** The call: the character, breathing with whoever is talking, what was said, and the controls. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallScreen(name: String, st: CallState, onMute: () -> Unit, onEnd: () -> Unit, onStart: () -> Unit, actions: List<String> = emptyList(),
               /** What the main agent is waiting on: shown right here so the call never hides it. */
               question: com.past9.phoneaos.data.ChatItem? = null, onAnswer: (Long, String) -> Unit = { _, _ -> },
               onQuestionSubmit: (suspend (Long, com.past9.phoneaos.agent.QuestionAnswer) -> com.past9.phoneaos.agent.AnswerOutcome)? = null,
               onBrowser: () -> Unit = {},
               /** Moves the sound to the next place it can go (earphones, loudspeaker, earpiece). */
               onRoute: () -> Unit = {},
               /** Stops the agent's current reply without ending the call. */
               onStopSpeaking: () -> Unit = {},
               /** Only screenshot tests pass these; the app asks the phone and its own memory of the prompt. */
               micAsked: Boolean? = null, micRationale: Boolean? = null) {
    val cs = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val level by animateFloatAsState(maxOf(st.mine, st.theirs), spring(0.6f, 800f), label = "lvl")
    LaunchedEffect(Unit) { if (!st.active) onStart() }
    // The duration counts from the moment the call began connecting, once a second while it is on.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(st.active, st.startedAt) {
        while (st.active) { nowMs = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) }
        if (!st.active) nowMs = System.currentTimeMillis()
    }
    // Back during a live call asks first; End stays one direct tap. An ended call's Back just leaves.
    var confirmBack by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = st.active) { confirmBack = true }
    // The microphone was refused: a first refusal asks again, a permanent one goes to Settings once.
    val registry = androidx.activity.compose.LocalActivityResultRegistryOwner.current
    val askMic = if (registry != null) androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { onStart() } else null
    val activity = context.findActivity()
    val asked = micAsked ?: MicAsk.asked
    val rationale = micRationale ?: runCatching {
        activity != null && androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, android.Manifest.permission.RECORD_AUDIO)
    }.getOrDefault(true)
    val recovery = if (st.needsMic) micRecovery(granted = false, asked = asked, rationale = rationale) else MicRecoveryAction.NONE
    val again: () -> Unit = {
        when {
            recovery == MicRecoveryAction.SETTINGS -> runCatching { com.past9.phoneaos.system.Background.openAppDetails(context) }
            st.needsMic && askMic != null -> { MicAsk.asked = true; askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
            else -> onStart()
        }
    }
    Surface(color = cs.primaryContainer, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(8.dp))
            Text(name, style = MaterialTheme.typography.headlineMedium, color = cs.onPrimaryContainer, textAlign = TextAlign.Center, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            CallStatus(st)
            if (st.startedAt > 0) Text(humanDuration(st.elapsedMs(nowMs)), style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer.copy(alpha = 0.8f))
            // A card waiting on him makes the call compact: a small avatar, the card scrolling in the middle, and the
            // mute and end buttons always on screen (22 Oct 2026: a big approval card pushed Decline and End call off it).
            val compact = question != null
            // Compact mode may start with the captions out of the way, but the conversation is always reachable here.
            var showTranscript by remember(compact) { mutableStateOf(false) }
            if (compact) {
                val expandedLabel = stringResource(if (showTranscript) R.string.voice_hide_transcript else R.string.voice_show_transcript)
                val transcriptState = stringResource(if (showTranscript) R.string.voice_transcript_expanded else R.string.voice_transcript_collapsed)
                TextButton(
                    onClick = { showTranscript = !showTranscript },
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        role = androidx.compose.ui.semantics.Role.Button
                        selected = showTranscript
                        stateDescription = transcriptState
                    },
                ) { Text(expandedLabel, style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer) }
            }
            val captions = st.lines.isNotEmpty() && (!compact || showTranscript)
            Column(Modifier.weight(1f).fillMaxWidth().then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = if (compact || captions) Arrangement.Top else Arrangement.Center) {
            Spacer(Modifier.height(if (compact) 8.dp else if (captions) 20.dp else 0.dp))
            AgentAvatar(working = st.phase == "speaking" || st.phase == "connecting" || st.phase == "thinking" || st.phase == "reconnecting" || (st.active && st.phase.isEmpty()),
                size = if (compact) 88.dp else if (captions) 96.dp else if (st.reply.isNotBlank() || actions.isNotEmpty() || st.error.isNotBlank()) 150.dp else 200.dp,
                modifier = Modifier.graphicsLayer { val sc = 1f + 0.18f * level; scaleX = sc; scaleY = sc })
            Spacer(Modifier.height(if (compact) 16.dp else 20.dp))
            if (st.delegated.isNotBlank()) Surface(shape = RoundedCornerShape(50), color = cs.surface.copy(alpha = 0.85f)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(16.dp), tint = cs.primary); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.voice_working_on, st.delegated.take(60)), style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            // The agent's latest reply to what the call handed it, so the outcome is on screen as well as said.
            if (st.reply.isNotBlank() && (!compact || showTranscript)) {
                Spacer(Modifier.height(10.dp))
                Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surface.copy(alpha = 0.85f), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(stringResource(R.string.ui_drawer_your_agent), style = Eyebrow, color = cs.primary)
                        Text(st.reply, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = if (captions) 2 else 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            // The agent needs him: the same card as in the chat, on top of the call. Answer by tapping, or out loud.
            if (question != null) {
                Spacer(Modifier.height(12.dp))
                when {
                    Approval.isApproval(question) -> CallApprovalCard(question, onAnswer)
                    question.text.startsWith(com.past9.phoneaos.tools.ConnectRequest.PREFIX) -> ConnectCard(question, onAnswer)
                    else -> QuestionCard(question, onAnswer, onBrowser,
                        onSubmit = onQuestionSubmit?.let { submit -> { a -> submit(question.id, a) } })
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.voice_or_say_it), style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer.copy(alpha = 0.7f))
            } else
            // What the agent is doing while you talk. The captions take its place once there is talk to show.
            if (actions.isNotEmpty() && !captions) {
                Spacer(Modifier.height(10.dp))
                Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surface.copy(alpha = 0.85f), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(stringResource(R.string.voice_doing), style = Eyebrow, color = cs.primary)
                        actions.takeLast(2).forEach { a ->
                            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(14.dp), tint = cs.primary); Spacer(Modifier.width(8.dp))
                                Text(a, style = MaterialTheme.typography.bodySmall, color = cs.onSurface, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            // Why the call is not on (no key, no microphone, no network, cut off), in plain words.
            if (st.error.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = cs.onErrorContainer); Spacer(Modifier.width(12.dp))
                        Text(com.past9.phoneaos.voice.CallCore.plainError(st.error, context), style = MaterialTheme.typography.bodyMedium, color = cs.onErrorContainer)
                    }
                }
            }
            if (captions) {
                Spacer(Modifier.height(12.dp))
                CallCaptions(st.lines, name, Modifier.weight(1f).fillMaxWidth())
            }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp), maxItemsInEachRow = 4) {
                if (st.active) {
                    CallControl(if (st.muted) stringResource(R.string.voice_unmute) else stringResource(R.string.voice_mute)) {
                        FilledTonalIconButton(onClick = onMute, modifier = Modifier.size(64.dp),
                            colors = if (st.muted) IconButtonDefaults.filledTonalIconButtonColors(containerColor = cs.inverseSurface, contentColor = cs.inverseOnSurface) else IconButtonDefaults.filledTonalIconButtonColors()) {
                            Icon(if (st.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (st.muted) stringResource(R.string.voice_unmute_mic) else stringResource(R.string.voice_mute_mic))
                        }
                    }
                    CallControl(stringResource(R.string.voice_end)) {
                        FilledIconButton(onClick = onEnd, modifier = Modifier.size(80.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = com.past9.phoneaos.ui.theme.Lights.endCall, contentColor = com.past9.phoneaos.ui.theme.Lights.onEndCall)) {
                            Icon(Icons.Rounded.CallEnd, stringResource(R.string.voice_end_call), Modifier.size(34.dp))
                        }
                    }
                    // Only while there is speech to stop: the control never promises more than it can do.
                    if (st.phase == "speaking") CallControl(stringResource(R.string.voice_stop_speaking)) {
                        FilledTonalIconButton(onClick = onStopSpeaking, modifier = Modifier.size(64.dp)) {
                            Icon(Icons.Rounded.VolumeOff, stringResource(R.string.voice_stop_speaking))
                        }
                    }
                    CallControl(routeLabel(st.route)) {
                        FilledTonalIconButton(onClick = onRoute, enabled = st.route.isNotBlank(), modifier = Modifier.size(64.dp)) {
                            Icon(when (st.route) { "EARPIECE" -> Icons.Rounded.PhoneInTalk; "BLUETOOTH" -> Icons.Rounded.Bluetooth; "WIRED", "USB" -> Icons.Rounded.Headset; "HEARING_AID" -> Icons.Rounded.Hearing; else -> Icons.Rounded.Speaker },
                                stringResource(R.string.voice_route_desc, routeLabel(st.route)))
                        }
                    }
                } else {
                    val label = when {
                        st.needsMic && recovery == MicRecoveryAction.SETTINGS -> stringResource(R.string.mic_recovery_open_settings)
                        st.needsMic -> stringResource(R.string.voice_allow_mic)
                        st.phase == "failed" || st.error.isNotBlank() -> stringResource(R.string.camera_try_again)
                        else -> stringResource(R.string.voice_call_again)
                    }
                    CallControl(label) {
                        FilledIconButton(onClick = again, modifier = Modifier.size(80.dp)) { Icon(if (st.needsMic) Icons.Rounded.Mic else Icons.Rounded.Call, label, Modifier.size(34.dp)) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (confirmBack) com.past9.phoneaos.ui.ConfirmSheet(
            Icons.Rounded.CallEnd, stringResource(R.string.voice_end), stringResource(R.string.voice_end_confirm_title), stringResource(R.string.voice_end_confirm_line),
            confirm = stringResource(R.string.voice_end), destructive = true,
            onConfirm = { confirmBack = false; onEnd() }, onDismiss = { confirmBack = false })
    }
}

/** The state pill under the name: a dot and a word, read out when it changes. */
@Composable
private fun CallStatus(st: CallState) {
    val cs = MaterialTheme.colorScheme
    val dot = when {
        st.phase == "failed" || (st.phase == "ended" && st.error.isNotBlank()) -> cs.error
        st.phase == "ended" || st.muted -> cs.outline
        st.phase == "listening" || st.phase == "speaking" -> cs.primary
        else -> cs.tertiary
    }
    Surface(shape = RoundedCornerShape(50), color = cs.surface.copy(alpha = 0.7f), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(callStatusLabel(st, androidx.compose.ui.platform.LocalContext.current), style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1)
        }
    }
}

/** One call button with its name under it. */
@Composable
private fun CallControl(label: String, button: @Composable () -> Unit) {
    Column(Modifier.widthIn(min = 88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(80.dp), contentAlignment = Alignment.Center) { button() }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1)
    }
}

/**
 * The activity behind a Compose Context (a dialog wrapper, a ContextWrapper), or null outside one (a screenshot test).
 */
internal fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return c as? android.app.Activity
}

/**
 * What was said, both sides, newest at the bottom: the user's words on the right, the agent's on the left. It holds
 * the bottom as text grows, so a line being spoken fills in place and nothing jumps.
 */
@Composable
private fun CallCaptions(lines: List<Pair<String, String>>, name: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.verticalScroll(rememberScrollState(), reverseScrolling = true), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        lines.forEach { (who, text) ->
            val me = who == "in" || who == "user" || who == "you"
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (me) Alignment.End else Alignment.Start) {
                Text(if (me) stringResource(R.string.chat_you) else name, style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.75f), maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp))
                Spacer(Modifier.height(2.dp))
                Surface(shape = MaterialTheme.shapes.large, color = if (me) cs.primary else cs.surface.copy(alpha = 0.9f), modifier = Modifier.widthIn(max = 300.dp)) {
                    Text(text.trim(), style = MaterialTheme.typography.bodyMedium, color = if (me) cs.onPrimary else cs.onSurface, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
    }
}

/**
 * An approval on the call screen: what it wants to do, the start of the details, and Decline beside Hold to approve,
 * so both answers fit on screen with the call's own buttons (the chat's card, with its full details, is taller).
 */
@Composable
private fun CallApprovalCard(item: com.past9.phoneaos.data.ChatItem, onAnswer: (Long, String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val parts = item.text.split("|", limit = 3)
    val action = parts.getOrElse(1) { "" }.trim().replaceFirstChar { it.uppercase() }
    val details = parts.getOrElse(2) { "" }.trim()
    val by = runCatching { org.json.JSONObject(item.meta).optString("whyBy") }.getOrDefault("")
    var deciding by remember(item.id) { mutableStateOf(false) }
    com.past9.phoneaos.ui.AppCard(container = cs.tertiaryContainer) {
        Text(if (by.isNotBlank()) stringResource(R.string.voice_by_needs_ok, by).uppercase(java.util.Locale.getDefault()) else stringResource(R.string.voice_needs_ok), style = Eyebrow, color = cs.onTertiaryContainer)
        Spacer(Modifier.height(6.dp))
        Text(action, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer)
        if (details.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(shape = MaterialTheme.shapes.medium, color = cs.surface.copy(alpha = 0.9f), modifier = Modifier.fillMaxWidth()) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = cs.onSurface, maxLines = 12, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        // One tap each, equal widths: the call screen behaves exactly like the chat and the sheet (D9).
        ApprovalDecisionButtons(enabled = !deciding, onDecide = { deciding = true; onAnswer(item.id, it) })
    }
}

/**
 * A call held through the computer, as the computer logged it (one "call" row): how long it was and the last thing
 * said, tap for the whole conversation. A row with no transcript in it still shows its own line of text.
 */
@Composable
fun CallLogRow(item: com.past9.phoneaos.data.ChatItem, agentName: String, startOpen: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val meta = remember(item.meta) { runCatching { org.json.JSONObject(item.meta) }.getOrDefault(org.json.JSONObject()) }
    val lines = remember(item.meta) {
        meta.optJSONArray("lines")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("who") to it.optString("text").trim() } }.orEmpty().filter { it.second.isNotBlank() }
    }
    var open by remember { mutableStateOf(startOpen) }
    val live = meta.optString("kind") == com.past9.phoneaos.assist.LiveAssistCore.KIND || meta.optString("source") == com.past9.phoneaos.assist.LiveAssistCore.SOURCE
    val hands = remember(item.meta) { LiveCallParts.fromMeta(meta) }
    val last = if (hands.isNotEmpty()) LiveCallParts.summary("", hands) else (lines.lastOrNull()?.second ?: "")
    val hasDetails = lines.isNotEmpty() || hands.isNotEmpty()
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.md), color = cs.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (hasDetails) Modifier.clickable { open = !open } else Modifier)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).background(cs.primaryContainer, RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Call, null, Modifier.size(16.dp), tint = cs.onPrimaryContainer)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(LiveCallParts.title(com.past9.phoneaos.voice.CallCore.callTitle(lines.size, 0L, meta.optLong("durationMs")), live, hands.size), style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                    if (!open && last.isNotBlank()) Text(last, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    else if (!open && !hasDetails) Text(stringResource(R.string.chat_no_transcript), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                if (hasDetails) Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) stringResource(R.string.chat_hide_call) else stringResource(R.string.chat_show_call), tint = cs.onSurfaceVariant)
            }
            if (open) Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lines.forEach { (who, text) ->
                    val me = who == "you" || who == "in" || who == "user"
                    Text(if (me) stringResource(R.string.chat_you) else agentName, style = MaterialTheme.typography.labelMedium, color = if (me) cs.onSurfaceVariant else cs.primary)
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                }
                hands.forEach { HandoffEntry(it.request, it.spoken) }
            }
        }
    }
}
