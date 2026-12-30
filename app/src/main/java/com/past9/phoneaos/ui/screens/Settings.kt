package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.util.Locale

data class SettingsActions(
    val onBack: () -> Unit = {},
    val setUserName: (String) -> Unit = {},
    val setAgentName: (String) -> Unit = {},
    /** The app's language tag, "" when it follows the phone. */
    val language: String = "",
    val setLanguage: (String) -> Unit = {},
    val setMode: (PowerMode) -> Unit = {},
    val setProvider: (Provider) -> Unit = {},
    val setModel: (String) -> Unit = {},
    val setHelperModel: (String) -> Unit = {},
    val onChangeKey: () -> Unit = {},
    val setSpeak: (Boolean) -> Unit = {},
    val onClaudeSetup: () -> Unit = {},
    val onStyle: () -> Unit = {},
    val onPinHome: () -> Unit = {},
    val onModel: () -> Unit = {},
    /** Opens the slide-up picker for the model helpers run on. */
    val onHelperModel: () -> Unit = {},
    /** Claude / ChatGPT open their sign-in; OpenCode goes to the key screen. */
    val onChooseSub: (com.past9.phoneaos.data.SubKind) -> Unit = {},
    val voice: VoiceActions = VoiceActions(),
    /**
     * Removes every downloaded runtime. Irreversible, so it only runs after the confirmation; true means the files
     * were gone when it returned, false keeps the sheet open with a retry.
     */
    val onDeleteRuntime: suspend () -> Boolean = { true },
    val onClearChat: () -> Unit = {},
    val onResetAll: () -> Unit = {},
    val onBattery: () -> Unit = {},
    /** Settings > Linked devices: use the agent on a computer or server. */
    val onLinked: () -> Unit = {},
    /** Settings > Recordings: the dictations kept on this phone. */
    val onRecordings: () -> Unit = {},
    /** Settings > Places: geofenced reminders. */
    val onPlaces: () -> Unit = {},
    /** Settings > Automation from other apps (GitHub issue #18): the switch that lets a macro fire a routine. */
    val setAutomationAllowed: (Boolean) -> Unit = {},
    /** A fresh token; every macro holding the old one stops working. */
    val rotateAutomationToken: () -> String = { "" },
    /** Settings > Automation, the other direction: macros the agent may run without asking, the test and the webhook. */
    val macro: MacroActions = MacroActions(),
    /** Settings > Media apps: which app plays music and which plays video. */
    val media: MediaAppsActions = MediaAppsActions(),
    /** Settings > Browser: sites that may use shared memory in the agent's browser, and the agent's voice in WhatsApp calls. */
    val browser: BrowserSettingsActions = BrowserSettingsActions(),
    /** Settings > Model routing: which account and model chat, routines and watchers run on (issue #64). */
    val routing: RoutingActions = RoutingActions(),
    val linkedLine: String = "",
    /** Settings > Server: the personal server connection and the screens behind it. */
    val onServer: () -> Unit = {},
    val onMail: () -> Unit = {},
    val onLibrary: () -> Unit = {},
    val onSentinels: () -> Unit = {},
    val onGuardian: () -> Unit = {},
    val onServerConnections: () -> Unit = {},
    val onVault: () -> Unit = {},
    val onMeetings: () -> Unit = {},
    val onRooms: () -> Unit = {},
    val onRemoteBrowser: () -> Unit = {},
    /** Settings > Autonomy: local policy, approvals and the kill switch. */
    val onAutonomy: () -> Unit = {},
    val onAutonomyApprovals: () -> Unit = {},
)

/** Settings > Automation from other apps: the address MacroDroid and Tasker reach, the token, and the switch. */
data class AutomationInfo(
    val url: String = "http://127.0.0.1:47321",
    val token: String = "",
    val allowed: Boolean = false,
    val running: Boolean = false,
)

/** The agent runs MacroDroid and Tasker macros: what the sheet reads and writes. */
data class MacroActions(
    val allowlist: () -> String = { "" },
    val setAllowlist: (String) -> Unit = {},
    val webhookOn: () -> Boolean = { false },
    val setWebhookOn: (Boolean) -> Unit = {},
    val webhookId: () -> String = { "" },
    val setWebhookId: (String) -> Unit = {},
    /** Allowed app intents, one "action | package" per line. */
    val intents: () -> String = { "" },
    val setIntents: (String) -> Unit = {},
    /** Opens Google Maps on a place through android_intent's own path, as a second app to try. */
    val testMaps: () -> String = { "failed: not available here" },
    /** Sends the test macro now and returns "sent" or "failed: why". */
    val test: (String) -> String = { "failed: not available here" },
)

data class RuntimeInfo(val available: Boolean, val installedBytes: Long, val signedIn: Boolean, val note: String)

/**
 * Values the settings route loads once on entry, off the main thread. `null` means "still loading":
 * the row then draws its own subtitle (or no second line), never an invented value.
 */
data class SettingsLines(
    val handoff: String? = null,
    /** null = loading (no second line), empty = all set, otherwise the first problem. */
    val problems: List<String>? = null,
    /** null = loading; the switch renders off and not interactive until it lands. */
    val screensOn: Boolean? = null,
    /** null = loading; one step at a time. */
    val nextOnly: Boolean? = null,
    /** null = loading; spoken commitment marks and focus notices. */
    val spoken: Boolean? = null,
    /** null = loading; the 07:30 summary is posted only while this is on. */
    val morning: Boolean? = null,
    /** null = loading; the time the morning summary posts, default 07:30 in storage. */
    val morningAt: java.time.LocalTime? = null,
    /** null = loading; the assistant row renders off. */
    val assistantHeld: Boolean? = null,
    /** Language tag -> its one-line machine-support note. */
    val languageLines: Map<String, String> = emptyMap(),
    /** null = loading: the week-start row shows no invented day and does not open. */
    val weekStartDay: DayOfWeek? = null,
    /** null = loading; true when a personal server is configured. Server-backed rows stay disabled until true. */
    val serverConfigured: Boolean? = null,
    /** The configured server address, for the connection row. */
    val serverAddress: String? = null,
    /** null = loading; true when the global kill switch pauses the agent. */
    val paused: Boolean? = null,
)

/**
 * Values the screen loads itself, because the sheet closing is what refreshes them.
 * Every call runs inside [com.past9.phoneaos.ui.rememberLoaded], so off the main thread.
 */
class SettingsLoaders(
    val macro: suspend () -> String = { "" },
    val media: suspend () -> String = { "" },
    /** The isolated origins, so the screen can put the summary in the user's language. */
    val browser: suspend () -> List<String> = { emptyList() },
)

/** Everything the Inbox sheet needs, read once off-main when it opens. */
data class InboxSettingsSnapshot(val autoTask: Boolean, val days: Int, val muted: Set<String>, val apps: List<String>, val chatDays: Int = com.past9.phoneaos.data.ChatRetention.DEFAULT_DAYS)

/**
 * One Settings row. [key] is stable and never localized; Compose tests address `settings-item-<key>`.
 * A row whose click would repeat its trailing Switch/RadioButton sets [rowClickable] false, so TalkBack hears one
 * actionable control instead of two.
 */
data class SettingsEntry(
    val key: String,
    val section: SettingsSectionId,
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val trailing: (@Composable () -> Unit)? = null,
    val rowClickable: Boolean = true,
    val onClick: () -> Unit,
)

enum class NameField { USER_NAME, AGENT_NAME }

/** A name being edited: trimmed before it is saved, and never saved blank. */
data class NameDraft(val value: String) {
    val trimmed: String get() = value.trim()
    val canSave: Boolean get() = trimmed.isNotEmpty()
}

@Composable
fun SettingsScreen(
    s: AgentSettings,
    runtime: RuntimeInfo?,
    version: String,
    actions: SettingsActions,
    automation: AutomationInfo = AutomationInfo(),
    lines: SettingsLines = SettingsLines(),
    loaders: SettingsLoaders = SettingsLoaders(),
    onReload: () -> Unit = {},
    focusSection: SettingsSectionId? = null,
    onFocusHandled: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var nameField by remember { mutableStateOf<NameField?>(null) }
    var nameDraft by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var confirmReset by remember { mutableStateOf(false) }
    // Freeing the downloaded runtimes removes files: it waits for an explicit yes instead of running on the tap.
    var confirmDeleteRuntime by remember { mutableStateOf(false) }
    var deleteBusy by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }
    var pickSub by remember { mutableStateOf(false) }
    var pickLanguage by remember { mutableStateOf(false) }
    var voiceSheet by remember { mutableStateOf(false) }
    var automationSheet by remember { mutableStateOf(false) }
    var macroSheet by remember { mutableStateOf(false) }
    var mediaSheet by remember { mutableStateOf(false) }
    var browserSheet by remember { mutableStateOf(false) }
    var checkoutContactSheet by remember { mutableStateOf(false) }
    var routeSheet by remember { mutableStateOf<com.past9.phoneaos.data.ModelRoute?>(null) }
    // The sheet keeps what it shows; null = the route's value has not landed yet.
    var automationAllowedNow by remember { mutableStateOf<Boolean?>(null) }
    var automationTokenNow by remember { mutableStateOf<String?>(null) }
    val automationAllowed = automationAllowedNow ?: automation.allowed
    val automationToken = automationTokenNow ?: automation.token
    // Each line whose sheet can change it reloads when that sheet closes, off the main thread.
    var macroBump by remember { mutableIntStateOf(0) }
    var mediaBump by remember { mutableIntStateOf(0) }
    var browserBump by remember { mutableIntStateOf(0) }
    val macroLine = rememberLoaded(macroBump) { loaders.macro() } ?: ""
    val mediaLine = rememberLoaded(mediaBump) { loaders.media() } ?: ""
    val browserOrigins = rememberLoaded(browserBump) { loaders.browser() }
    val browserLine = when (val origins = browserOrigins) {
        null -> ""
        else -> when {
            origins.isEmpty() -> stringResource(R.string.settings_browser_none)
            origins.size == 1 -> origins[0].removePrefix("https://")
            else -> pluralStringResource(R.plurals.settings_browser_many, origins.size, origins.size,
                origins.take(2).joinToString(", ") { it.removePrefix("https://") })
        }
    }
    // The switch keeps what the person just did; until the route's read lands it is off and not interactive.
    var screenNow by remember { mutableStateOf<Boolean?>(null) }
    val screenOn = screenNow ?: lines.screensOn ?: false
    val screenReady = screenNow != null || lines.screensOn != null
    var inboxSheet by remember { mutableStateOf(false) }
    var weekSheet by remember { mutableStateOf(false) }
    var weekStartNow by remember { mutableStateOf<DayOfWeek?>(null) }
    val weekStartDay = weekStartNow ?: lines.weekStartDay
    var morningPicker by remember { mutableStateOf(false) }
    var morningAtNow by remember { mutableStateOf<java.time.LocalTime?>(null) }
    val morningAt = morningAtNow ?: lines.morningAt
    if (voiceSheet) VoiceSheet(s, actions.voice) { voiceSheet = false }
    if (morningPicker) com.past9.phoneaos.ui.TimeSheet(
        morningAt ?: java.time.LocalTime.of(7, 30),
        stringResource(R.string.settings_morning_summary),
        stringResource(R.string.settings_morning_time),
    ) { time ->
        morningPicker = false
        if (time != null) {
            morningAtNow = time
            App.graph(ctx).settings.setMorningSummaryAt(time)
            com.past9.phoneaos.triggers.MorningSummary.sync(ctx)
        }
    }
    val youName = stringResource(R.string.settings_you)
    val nameYour = stringResource(R.string.settings_your_name)
    val nameAgent = stringResource(R.string.settings_agent_name)
    val startOfWeek = stringResource(R.string.settings_habit_week_start)
    val apiKeyTitle = stringResource(R.string.settings_api_key)
    val subscriptionTitle = stringResource(R.string.settings_subscription)

    // The same rows as before, now with a stable key each and grouped by section.
    val installedBytes = runtime?.installedBytes ?: 0L
    val entries = buildList {
        add(SettingsEntry("you-name", SettingsSectionId.YOU, nameYour,
            s.userName.ifBlank { stringResource(R.string.settings_not_set) }, Icons.Rounded.Person) { nameField = NameField.USER_NAME; nameDraft = s.userName })
        add(SettingsEntry("you-agent-name", SettingsSectionId.YOU, nameAgent, s.agentName, Icons.Rounded.Face) { nameField = NameField.AGENT_NAME; nameDraft = s.agentName })
        add(SettingsEntry("you-pin-home", SettingsSectionId.YOU, stringResource(R.string.settings_pin_home, s.agentName),
            stringResource(R.string.settings_pin_home_sub, s.agentName), Icons.Rounded.AddToHomeScreen) { actions.onPinHome() })
        add(SettingsEntry("you-style", SettingsSectionId.YOU, stringResource(R.string.settings_style),
            stringResource(R.string.settings_style_summary, com.past9.phoneaos.ui.theme.accentOf(s.accent).label, com.past9.phoneaos.ui.mascotOf(s.mascot).label),
            Icons.Rounded.Palette) { actions.onStyle() })
        add(SettingsEntry("you-language", SettingsSectionId.YOU, stringResource(R.string.settings_language),
            com.past9.phoneaos.system.AppLocale.choices.firstOrNull { it.tag == actions.language }?.name ?: stringResource(R.string.settings_language_phone),
            Icons.Rounded.Language) { pickLanguage = true })

        add(SettingsEntry("power-api-key", SettingsSectionId.POWER, apiKeyTitle,
            if (s.mode == PowerMode.API_KEY) stringResource(R.string.settings_key_summary, s.provider.label,
                stringResource(if (s.hasKey) R.string.settings_key_saved else R.string.settings_no_key))
            else stringResource(R.string.settings_not_in_use),
            Icons.Rounded.Key, trailing = {
                RadioButton(s.mode == PowerMode.API_KEY, { actions.setMode(PowerMode.API_KEY) },
                    modifier = Modifier.semantics { contentDescription = apiKeyTitle })
            }, rowClickable = false, onClick = {}))
        add(SettingsEntry("power-subscription", SettingsSectionId.POWER, subscriptionTitle,
            if (s.mode == PowerMode.SUBSCRIPTION) runtime?.let {
                stringResource(R.string.settings_subscription_summary, s.subKind.label, stringResource(s.subKind.plan), it.note)
            } ?: stringResource(R.string.settings_subscription_sub) else stringResource(R.string.settings_subscription_sub),
            Icons.Rounded.AutoAwesome, trailing = {
                RadioButton(s.mode == PowerMode.SUBSCRIPTION, { pickSub = true },
                    modifier = Modifier.semantics { contentDescription = subscriptionTitle })
            }, rowClickable = false, onClick = {}))

        if (SettingsCatalog.rowVisible("power-provider", s, installedBytes, screenOn)) {
            add(SettingsEntry("power-provider", SettingsSectionId.POWER, stringResource(R.string.settings_provider), s.provider.label, Icons.Rounded.Hub) { actions.onChangeKey() })
            add(SettingsEntry("power-model", SettingsSectionId.POWER, stringResource(R.string.settings_model), stringResource(R.string.settings_tap_to_switch, s.model), Icons.Rounded.Psychology) { actions.onModel() })
            add(SettingsEntry("power-helpers", SettingsSectionId.POWER, stringResource(R.string.settings_helpers),
                helpersLine(s.helperRoster, s.helperModel.substringAfterLast('/').ifBlank { stringResource(R.string.settings_same_as_agent) }), Icons.Rounded.Groups) { actions.onHelperModel() })
            add(SettingsEntry("power-change-key", SettingsSectionId.POWER, stringResource(R.string.settings_change_key), stringResource(R.string.settings_change_key_sub), Icons.Rounded.Password) { actions.onChangeKey() })
        }
        if (SettingsCatalog.sectionVisible(SettingsSectionId.ROUTING, s, installedBytes)) {
            com.past9.phoneaos.data.ModelRoute.entries.forEach { r ->
                add(SettingsEntry("routing-${r.name.lowercase()}", SettingsSectionId.ROUTING, routeName(r),
                    routeSummary(s.routes[r]) ?: stringResource(R.string.routing_default), routeIcon(r)) { routeSheet = r })
            }
        }

        if (SettingsCatalog.rowVisible("runtime-open", s, installedBytes, screenOn)) {
            add(SettingsEntry("runtime-open", SettingsSectionId.RUNTIME, stringResource(R.string.settings_runtime, s.subKind.label), runtime?.note.orEmpty(), Icons.Rounded.Terminal) { actions.onClaudeSetup() })
            if (SettingsCatalog.rowVisible("runtime-model", s, installedBytes, screenOn)) add(SettingsEntry("runtime-model", SettingsSectionId.RUNTIME, stringResource(R.string.settings_model),
                stringResource(R.string.settings_tap_to_switch, s.subModel.ifBlank { stringResource(R.string.settings_default) }.replaceFirstChar { it.titlecase(Locale.getDefault()) }), Icons.Rounded.Psychology) { actions.onModel() })
            if (SettingsCatalog.rowVisible("runtime-helpers", s, installedBytes, screenOn)) add(SettingsEntry("runtime-helpers", SettingsSectionId.RUNTIME, stringResource(R.string.settings_helpers),
                helpersLine(s.helperRoster, s.subHelperModel.ifBlank { stringResource(R.string.settings_same_as_agent) }.replaceFirstChar { it.titlecase(Locale.getDefault()) }), Icons.Rounded.Groups) { actions.onHelperModel() })
            if (SettingsCatalog.rowVisible("runtime-delete", s, installedBytes, screenOn)) add(SettingsEntry("runtime-delete", SettingsSectionId.RUNTIME, stringResource(R.string.settings_delete_runtime),
                stringResource(R.string.settings_delete_runtime_sub, installedBytes / 1_000_000), Icons.Rounded.DeleteSweep, danger = true) {
                deleteFailed = false
                confirmDeleteRuntime = true
            })
        }

        add(SettingsEntry("voice-open", SettingsSectionId.VOICE, stringResource(R.string.settings_voice),
            stringResource(mapOf("system" to R.string.settings_voice_phone, "gemini" to R.string.settings_voice_google, "openai" to R.string.settings_voice_openai, "elevenlabs" to R.string.settings_voice_elevenlabs)[s.ttsProvider] ?: R.string.settings_voice_phone),
            Icons.Rounded.RecordVoiceOver) { voiceSheet = true })
        var assistant by remember { mutableStateOf(false) }
        add(SettingsEntry("voice-assistant", SettingsSectionId.VOICE, stringResource(R.string.settings_default_assistant),
            stringResource(com.past9.phoneaos.assist.AssistRole.line(lines.assistantHeld ?: false)), Icons.Rounded.Assistant) { assistant = true })
        if (assistant) AssistantSheet(s.agentName, onDismiss = { assistant = false })
        var watchPair by remember { mutableStateOf(false) }
        add(SettingsEntry("voice-watch", SettingsSectionId.VOICE, stringResource(R.string.watch_pair_title), stringResource(R.string.watch_pair_row), Icons.Rounded.Watch) { watchPair = true })
        if (watchPair) WatchPairSheet(onDismiss = { watchPair = false })

        var reliability by remember { mutableStateOf(false) }
        val problems = lines.problems
        add(SettingsEntry("background-reliability", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_reminders_on_time),
            when {
                problems == null -> ""
                problems.isEmpty() -> stringResource(R.string.settings_reminders_all_set)
                else -> problems.first().replaceFirstChar { it.titlecase(Locale.getDefault()) }
            }, Icons.Rounded.NotificationsActive) { reliability = true })
        if (reliability) ReliabilitySheet { reliability = false; onReload() }
        var stuck by remember { mutableStateOf(false) }
        var stuckTick by remember { mutableIntStateOf(0) }
        val stuckCount = rememberLoaded(stuckTick) { com.past9.phoneaos.system.StuckInputs.count(ctx) }
        add(SettingsEntry("background-stuck", SettingsSectionId.BACKGROUND, stringResource(R.string.stuck_title),
            when {
                stuckCount == null -> ""
                stuckCount == 0 -> stringResource(R.string.stuck_all_clear)
                else -> stringResource(R.string.stuck_count, stuckCount)
            }, Icons.Rounded.History) { stuck = true })
        if (stuck) StuckSheet(onDismiss = { stuck = false; stuckTick++; onReload() })
        var handoffs by remember { mutableStateOf(false) }
        val handoff = lines.handoff
        add(SettingsEntry("background-handoffs", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_handoffs),
            handoff?.let { stringResource(R.string.settings_handoffs_signed_in, it) } ?: stringResource(R.string.settings_handoffs_sub), Icons.Rounded.Sync) { handoffs = true })
        if (handoffs) com.past9.phoneaos.handoff.HandoffSheet { handoffs = false }
        var wakeups by remember { mutableStateOf(false) }
        add(SettingsEntry("background-wakeups", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_wakeups), stringResource(R.string.settings_wakeups_sub), Icons.Rounded.Alarm) { wakeups = true })
        if (wakeups) WakeupsSheet { wakeups = false }
        var nextOnlyNow by remember { mutableStateOf<Boolean?>(null) }
        val nextOnlyOn = nextOnlyNow ?: lines.nextOnly ?: false
        val nextOnlyReady = nextOnlyNow != null || lines.nextOnly != null
        val nextOnlyDesc = stringResource(R.string.settings_focus_next_only)
        add(SettingsEntry("background-next-only", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_focus_next_only), stringResource(R.string.settings_focus_next_only_sub),
            Icons.Rounded.Checklist, enabled = nextOnlyReady, trailing = {
                Switch(nextOnlyOn, { on -> nextOnlyNow = on; App.graph(ctx).settings.setFocusNextOnly(on) }, enabled = nextOnlyReady,
                    modifier = Modifier.semantics { contentDescription = nextOnlyDesc })
            }, rowClickable = false, onClick = {}))
        var wakeWord by remember { mutableStateOf(false) }
        val wakeWordStore = remember(ctx) { com.past9.phoneaos.wakeword.WakeWord.store(ctx) }
        val wakeWordOn by wakeWordStore.state.collectAsState()
        add(SettingsEntry("background-wake-word", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_wake_word),
            if (wakeWordOn.enabled) stringResource(R.string.settings_wake_word_listening, wakeWordOn.customPhrase.ifBlank { com.past9.phoneaos.wakeword.WakePhrase.defaultFor(s.agentName) })
            else stringResource(R.string.settings_wake_word_off), Icons.Rounded.RecordVoiceOver) { wakeWord = true })
        if (wakeWord) WakeWordSheet { wakeWord = false }
        add(SettingsEntry("background-week-start", SettingsSectionId.BACKGROUND, startOfWeek,
            weekStartDay?.let { com.past9.phoneaos.system.DateText.weekday(ctx, weekdayMillis(it)) }.orEmpty(),
            Icons.Rounded.CalendarToday, enabled = weekStartDay != null) { if (weekStartDay != null) weekSheet = true })
        var spokenNow by remember { mutableStateOf<Boolean?>(null) }
        val spokenOn = spokenNow ?: lines.spoken ?: false
        val spokenReady = spokenNow != null || lines.spoken != null
        val spokenDesc = stringResource(R.string.settings_spoken_alerts)
        add(SettingsEntry("background-spoken", SettingsSectionId.BACKGROUND, spokenDesc, stringResource(R.string.settings_spoken_sub), Icons.AutoMirrored.Rounded.VolumeUp,
            enabled = spokenReady, trailing = {
                Switch(spokenOn, { on -> spokenNow = on; App.graph(ctx).settings.setSpeakAlerts(on) }, enabled = spokenReady,
                    modifier = Modifier.semantics { contentDescription = spokenDesc })
            }, rowClickable = false, onClick = {}))
        var morningNow by remember { mutableStateOf<Boolean?>(null) }
        val morningOn = morningNow ?: lines.morning ?: false
        val morningReady = morningNow != null || lines.morning != null
        val morningDesc = stringResource(R.string.settings_morning_summary)
        val morningSub = morningAt?.let { stringResource(R.string.settings_morning_sub, com.past9.phoneaos.system.TimeText.clock(it)) }.orEmpty()
        val morningTimeDesc = stringResource(R.string.settings_morning_time)
        add(SettingsEntry("background-morning", SettingsSectionId.BACKGROUND, morningDesc, morningSub, Icons.Rounded.WbSunny,
            enabled = morningReady, trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { morningPicker = true },
                        enabled = morningReady,
                        modifier = Modifier.testTag("morning-summary-time").semantics { contentDescription = morningTimeDesc },
                    ) { Text(morningAt?.let { com.past9.phoneaos.system.TimeText.clock(it) } ?: "") }
                    Switch(morningOn, { on ->
                        morningNow = on
                        App.graph(ctx).settings.setMorningSummary(on)
                        com.past9.phoneaos.triggers.MorningSummary.sync(ctx)
                    }, enabled = morningReady, modifier = Modifier.semantics { contentDescription = morningDesc })
                }
            }, rowClickable = false, onClick = {}))
        var uxHelpersNow by remember { mutableStateOf<Boolean?>(null) }
        val uxOn = uxHelpersNow ?: App.graph(ctx).settings.uxHelpers()
        val uxDesc = stringResource(R.string.settings_ux_helpers)
        add(SettingsEntry("background-ux-helpers", SettingsSectionId.BACKGROUND, uxDesc, stringResource(R.string.settings_ux_helpers_sub), Icons.Rounded.AutoAwesome,
            trailing = {
                Switch(uxOn, { on ->
                    uxHelpersNow = on; App.graph(ctx).settings.setUxHelpers(on)
                    runCatching { com.past9.phoneaos.maintenance.QuietCleanup.schedule(ctx) }
                }, modifier = Modifier.semantics { contentDescription = uxDesc })
            }, rowClickable = false, onClick = {}))
        add(SettingsEntry("background-battery", SettingsSectionId.BACKGROUND, stringResource(R.string.settings_battery), stringResource(R.string.settings_battery_sub), Icons.Rounded.BatteryChargingFull) { actions.onBattery() })

        add(SettingsEntry("inbox-open", SettingsSectionId.INBOX, stringResource(R.string.inbox_title), stringResource(R.string.settings_inbox_sub), Icons.Rounded.Inbox) { inboxSheet = true })
        add(SettingsEntry("places-open", SettingsSectionId.PLACES, stringResource(R.string.places_title), stringResource(R.string.settings_places_sub), Icons.Rounded.Place) { actions.onPlaces() })

        add(SettingsEntry("automation-open", SettingsSectionId.AUTOMATION, stringResource(R.string.settings_automation_title),
            when {
                !automation.running -> stringResource(R.string.settings_automation_not_listening)
                automationAllowed -> stringResource(R.string.settings_automation_on, automation.url)
                else -> stringResource(R.string.settings_automation_off)
            }, Icons.Rounded.Bolt) { automationSheet = true })
        add(SettingsEntry("macro-open", SettingsSectionId.AUTOMATION, stringResource(R.string.settings_macro_title), macroLine, Icons.Rounded.SmartToy) { macroSheet = true })
        add(SettingsEntry("media-open", SettingsSectionId.AUTOMATION, stringResource(R.string.settings_media_apps), mediaLine, Icons.Rounded.LibraryMusic) { mediaSheet = true })

        val screenState = if (screenOn) com.past9.phoneaos.screen.Screens.session(ctx).state.value else null
        val screenDesc = stringResource(R.string.settings_bg_screen)
        add(SettingsEntry("screen-open", SettingsSectionId.SCREEN, stringResource(R.string.settings_bg_screen),
            if (screenState?.stopped == true) stringResource(R.string.settings_bg_screen_stopped) else if (screenOn) stringResource(R.string.settings_bg_screen_on) else stringResource(R.string.settings_bg_screen_off),
            Icons.Rounded.Layers, trailing = {
                Switch(screenOn, { on -> screenNow = on; com.past9.phoneaos.screen.Screens.setOn(ctx, on) }, enabled = screenReady,
                    modifier = Modifier.semantics { contentDescription = screenDesc })
            }) {
            if (screenState?.stopped == true) { com.past9.phoneaos.screen.Screens.session(ctx).userAllow(); com.past9.phoneaos.ui.AppNotice.say(ctx.getString(R.string.settings_bg_screen_allowed)) }
            else if (screenOn) com.past9.phoneaos.screen.ScreenUi.show.value = com.past9.phoneaos.screen.ScreenUi.SETUP
        })
        if (SettingsCatalog.rowVisible("screen-runs", s, installedBytes, screenOn)) add(SettingsEntry("screen-runs", SettingsSectionId.SCREEN, stringResource(R.string.settings_bg_screen_runs), stringResource(R.string.settings_bg_screen_runs_sub), Icons.Rounded.Movie) {
            com.past9.phoneaos.screen.ScreenUi.show.value = com.past9.phoneaos.screen.ScreenUi.RUNS
        })

        add(SettingsEntry("browser-open", SettingsSectionId.BROWSER, stringResource(R.string.settings_browser_sites), browserLine, Icons.Rounded.Public) { browserSheet = true })
        add(SettingsEntry("checkout-contact", SettingsSectionId.BROWSER, stringResource(R.string.settings_checkout_contact_title), stringResource(R.string.settings_checkout_contact_sub), Icons.Rounded.Edit) { checkoutContactSheet = true })
        add(SettingsEntry("linked-open", SettingsSectionId.LINKED, stringResource(R.string.settings_linked), actions.linkedLine.ifBlank { stringResource(R.string.settings_linked_sub) }, Icons.Rounded.Devices) { actions.onLinked() })

        val serverReady = lines.serverConfigured == true
        add(SettingsEntry("server-open", SettingsSectionId.SERVER, stringResource(R.string.settings_server_open_title),
            if (serverReady) stringResource(R.string.settings_server_connected, lines.serverAddress.orEmpty().ifBlank { stringResource(R.string.server_signed_in) })
            else stringResource(R.string.settings_server_not_connected),
            Icons.Rounded.Cloud) { actions.onServer() })
        add(SettingsEntry("server-mail", SettingsSectionId.SERVER, stringResource(R.string.settings_server_mail_title),
            if (serverReady) stringResource(R.string.settings_server_mail_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Email, enabled = serverReady) { actions.onMail() })
        add(SettingsEntry("server-library", SettingsSectionId.SERVER, stringResource(R.string.settings_server_library_title),
            if (serverReady) stringResource(R.string.settings_server_library_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.LocalLibrary, enabled = serverReady) { actions.onLibrary() })
        add(SettingsEntry("server-sentinels", SettingsSectionId.SERVER, stringResource(R.string.settings_server_sentinels_title),
            if (serverReady) stringResource(R.string.settings_server_sentinels_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Visibility, enabled = serverReady) { actions.onSentinels() })
        add(SettingsEntry("server-guardian", SettingsSectionId.SERVER, stringResource(R.string.settings_server_guardian_title),
            if (serverReady) stringResource(R.string.settings_server_guardian_sub) else stringResource(R.string.settings_server_guardian_local_sub),
            Icons.Rounded.ReceiptLong) { actions.onGuardian() })
        add(SettingsEntry("server-connections", SettingsSectionId.SERVER, stringResource(R.string.settings_server_connections_title),
            if (serverReady) stringResource(R.string.settings_server_connections_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Hub, enabled = serverReady) { actions.onServerConnections() })
        add(SettingsEntry("server-meetings", SettingsSectionId.SERVER, stringResource(R.string.settings_server_meetings_title),
            if (serverReady) stringResource(R.string.settings_server_meetings_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Event, enabled = serverReady) { actions.onMeetings() })
        add(SettingsEntry("server-rooms", SettingsSectionId.SERVER, stringResource(R.string.settings_server_rooms_title),
            if (serverReady) stringResource(R.string.settings_server_rooms_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Groups, enabled = serverReady) { actions.onRooms() })
        add(SettingsEntry("server-remote-browser", SettingsSectionId.SERVER, stringResource(R.string.settings_server_remote_browser_title),
            if (serverReady) stringResource(R.string.settings_server_remote_browser_sub) else stringResource(R.string.settings_server_required),
            Icons.Rounded.Computer, enabled = serverReady) { actions.onRemoteBrowser() })
        add(SettingsEntry("server-vault", SettingsSectionId.SERVER, stringResource(R.string.settings_server_vault_title),
            stringResource(R.string.settings_server_vault_sub), Icons.Rounded.Lock) { actions.onVault() })

        var pausedNow by remember { mutableStateOf<Boolean?>(null) }
        val pausedOn = pausedNow ?: lines.paused ?: false
        val pausedReady = pausedNow != null || lines.paused != null
        val pauseDesc = stringResource(R.string.settings_autonomy_pause_title)
        add(SettingsEntry("autonomy-policy", SettingsSectionId.AUTONOMY, stringResource(R.string.settings_autonomy_policy_title),
            stringResource(R.string.settings_autonomy_policy_sub), Icons.Rounded.Shield) { actions.onAutonomy() })
        add(SettingsEntry("autonomy-approvals", SettingsSectionId.AUTONOMY, stringResource(R.string.settings_autonomy_approvals_title),
            stringResource(R.string.settings_autonomy_approvals_sub), Icons.Rounded.FactCheck) { actions.onAutonomyApprovals() })
        add(SettingsEntry("autonomy-pause", SettingsSectionId.AUTONOMY, pauseDesc,
            if (pausedOn) stringResource(R.string.settings_autonomy_pause_on) else stringResource(R.string.settings_autonomy_pause_sub),
            Icons.Rounded.PauseCircle, enabled = pausedReady, trailing = {
                Switch(pausedOn, { on ->
                    pausedNow = on
                    scope.launch(Dispatchers.IO) {
                        val store = com.past9.phoneaos.policy.PolicyStore(App.graph(ctx).settings)
                        if (on) store.pause("global") else store.resume("global")
                    }
                }, enabled = pausedReady, modifier = Modifier.semantics { contentDescription = pauseDesc })
            }, rowClickable = false, onClick = {}))

        add(SettingsEntry("data-recordings", SettingsSectionId.DATA, stringResource(R.string.settings_recordings), stringResource(R.string.settings_recordings_sub), Icons.Rounded.Mic) { actions.onRecordings() })
        add(SettingsEntry("data-clear-chat", SettingsSectionId.DATA, stringResource(R.string.settings_clear_chat), stringResource(R.string.settings_clear_chat_sub), Icons.Rounded.ChatBubbleOutline) { actions.onClearChat() })
        add(SettingsEntry("data-reset", SettingsSectionId.DATA, stringResource(R.string.settings_reset), stringResource(R.string.settings_reset_sub), Icons.Rounded.RestartAlt, danger = true) { confirmReset = true })
    }

    val sectionTitles = SettingsSectionId.entries.associateWith { id ->
        when (id) {
            SettingsSectionId.YOU -> youName
            SettingsSectionId.POWER -> stringResource(R.string.settings_power)
            SettingsSectionId.ROUTING -> stringResource(R.string.routing_title)
            SettingsSectionId.RUNTIME -> stringResource(R.string.settings_runtime, s.subKind.label)
            SettingsSectionId.VOICE -> stringResource(R.string.settings_voice)
            SettingsSectionId.BACKGROUND -> stringResource(R.string.settings_background)
            SettingsSectionId.INBOX -> stringResource(R.string.inbox_title)
            SettingsSectionId.PLACES -> stringResource(R.string.places_title)
            SettingsSectionId.AUTOMATION -> stringResource(R.string.settings_automation)
            SettingsSectionId.SCREEN -> stringResource(R.string.settings_bg_screen)
            SettingsSectionId.BROWSER -> stringResource(R.string.settings_browser)
            SettingsSectionId.LINKED -> stringResource(R.string.settings_linked)
            SettingsSectionId.SERVER -> stringResource(R.string.settings_server)
            SettingsSectionId.AUTONOMY -> stringResource(R.string.settings_autonomy)
            SettingsSectionId.DATA -> stringResource(R.string.settings_data)
        }
    }
    val sectionLines = SettingsSectionId.entries.associateWith { id ->
        when (id) {
            SettingsSectionId.YOU -> stringResource(R.string.settings_you_sub)
            SettingsSectionId.POWER -> stringResource(R.string.settings_power_sub)
            SettingsSectionId.ROUTING -> stringResource(R.string.routing_sub)
            SettingsSectionId.RUNTIME -> null
            SettingsSectionId.VOICE -> stringResource(R.string.settings_voice_sub)
            SettingsSectionId.BACKGROUND -> stringResource(R.string.settings_background_sub)
            SettingsSectionId.INBOX -> stringResource(R.string.settings_inbox_sub)
            SettingsSectionId.PLACES -> stringResource(R.string.settings_places_sub)
            SettingsSectionId.AUTOMATION -> stringResource(R.string.settings_automation_sub)
            SettingsSectionId.SCREEN -> stringResource(R.string.settings_bg_screen_sub)
            SettingsSectionId.BROWSER -> stringResource(R.string.settings_browser_sub)
            SettingsSectionId.LINKED -> stringResource(R.string.settings_linked_sub)
            SettingsSectionId.SERVER -> stringResource(R.string.settings_server_sub)
            SettingsSectionId.AUTONOMY -> stringResource(R.string.settings_autonomy_sub)
            SettingsSectionId.DATA -> stringResource(R.string.settings_data_sub)
        }
    }
    val query = search.trim()
    val visible = if (query.isEmpty()) entries else entries.filter {
        it.title.contains(query, ignoreCase = true) || it.summary.contains(query, ignoreCase = true) || sectionTitles[it.section].orEmpty().contains(query, ignoreCase = true)
    }

    val clearSearchDesc = stringResource(R.string.settings_search_clear)
    val listState = rememberLazyListState()
    LaunchedEffect(focusSection) {
        val target = focusSection ?: return@LaunchedEffect
        search = ""
        val index = settingsSectionIndex(entries.map { it.section }, target)
        if (index != null) {
            withFrameNanos { }
            listState.scrollToItem(index)
        }
        onFocusHandled()
    }
    SubScreen(stringResource(R.string.settings_title), null, actions.onBack, topLevel = true) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize().testTag("settings-list"),
            state = listState,
            contentPadding = PaddingValues(bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "settings-search") {
                com.past9.phoneaos.ui.AppTextField(
                    value = search, onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp)).testTag("settings-search"),
                    placeholder = { Text(stringResource(R.string.settings_search_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = if (search.isNotEmpty()) ({ IconButton({ search = "" }, modifier = Modifier.semantics { contentDescription = clearSearchDesc }) { Icon(Icons.Rounded.Close, null) } }) else null,
                    singleLine = true,
                )
            }
            if (visible.isEmpty()) {
                item(key = "settings-empty") {
                    EmptyState(stringResource(R.string.settings_no_results_title), stringResource(R.string.settings_no_results, query)) {
                        TextButton({ search = "" }, modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget)) { Text(stringResource(R.string.settings_search_clear)) }
                    }
                }
            }
            SettingsSectionId.entries.forEach { section ->
                val rows = visible.filter { it.section == section }
                if (rows.isNotEmpty()) {
                    item(key = "settings-section-${section.name}") {
                        SectionHeader(sectionTitles.getValue(section), sectionLines[section],
                            Modifier.padding(start = 4.dp, top = 12.dp).testTag("settings-section-${section.name}"))
                    }
                    item(key = "settings-card-${section.name}") {
                        AppCard(padding = PaddingValues(vertical = 4.dp)) { rows.forEach { SettingsRow(it) } }
                    }
                }
            }
            item(key = "settings-footer") {
                Text(stringResource(R.string.settings_footer, version),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 16.dp))
            }
        }
    }

    // Slide-up sheets, never pop-up dialogs.
    if (pickSub) com.past9.phoneaos.ui.ChoiceSheet(androidx.compose.material.icons.Icons.Rounded.Bolt, stringResource(R.string.settings_what_powers), stringResource(R.string.settings_which_sub),
        com.past9.phoneaos.data.SubKind.entries.map { k -> com.past9.phoneaos.ui.SheetChoice(k.name, "${k.label} ${stringResource(k.plan)}", if (k == com.past9.phoneaos.data.SubKind.OPENCODE) stringResource(R.string.settings_paste_opencode) else stringResource(R.string.settings_sign_in_with, k.label),
            selected = s.mode == PowerMode.SUBSCRIPTION && s.subKind == k) },
        onPick = { c -> pickSub = false; actions.onChooseSub(com.past9.phoneaos.data.SubKind.valueOf(c.id)) }, onDismiss = { pickSub = false })
    // The language picker slides up from the bottom (never a centred dialog) and is built from the app's own sheet.
    if (pickLanguage) com.past9.phoneaos.ui.ChoiceSheet(Icons.Rounded.Language, stringResource(R.string.settings_you), stringResource(R.string.settings_language),
        com.past9.phoneaos.system.AppLocale.choices.map { lang ->
            com.past9.phoneaos.ui.SheetChoice(lang.tag, lang.name ?: stringResource(R.string.settings_language_phone),
                line = if (lang.machine) lines.languageLines[lang.tag].orEmpty() else "",
                selected = lang.tag == actions.language) },
        onPick = { c -> pickLanguage = false; if (c.id != actions.language) actions.setLanguage(c.id) }, onDismiss = { pickLanguage = false })
    if (inboxSheet) InboxSettingsSheet { inboxSheet = false }
    if (weekSheet) com.past9.phoneaos.ui.ChoiceSheet(
        Icons.Rounded.CalendarToday,
        stringResource(R.string.habits_title),
        startOfWeek,
        DayOfWeek.entries.map { day ->
            com.past9.phoneaos.ui.SheetChoice(
                day.value.toString(),
                com.past9.phoneaos.system.DateText.weekday(ctx, weekdayMillis(day)),
                line = if (day == weekStartDay) stringResource(R.string.settings_habit_week_start_sub) else "",
                selected = day == weekStartDay,
            )
        },
        onPick = { choice ->
            weekSheet = false
            val day = DayOfWeek.of(choice.id.toIntOrNull() ?: 1)
            weekStartNow = day
            scope.launch(Dispatchers.IO) { App.graph(ctx).settings.setHabitWeekStart(day) }
        },
        onDismiss = { weekSheet = false },
    )
    nameField?.let { field ->
        val label = if (field == NameField.USER_NAME) nameYour else nameAgent
        val draft = NameDraft(nameDraft)
        com.past9.phoneaos.ui.AppSheet(Icons.Rounded.Edit, stringResource(R.string.settings_title), label, { nameField = null },
            primary = stringResource(R.string.settings_save), primaryEnabled = draft.canSave, onPrimary = {
                if (draft.canSave) {
                    when (field) {
                        NameField.USER_NAME -> actions.setUserName(draft.trimmed)
                        NameField.AGENT_NAME -> actions.setAgentName(draft.trimmed)
                    }
                    nameField = null
                }
            }) {
            com.past9.phoneaos.ui.SheetField(nameDraft, { nameDraft = it }, label, "", singleLine = true,
                isError = !draft.canSave, supportingText = if (!draft.canSave) stringResource(R.string.settings_name_required) else null)
        }
    }
    if (automationSheet) AutomationSheet(
        info = automation,
        token = automationToken,
        allowed = automationAllowed,
        onAllowed = { on -> automationAllowedNow = on; actions.setAutomationAllowed(on) },
        onToken = { t -> automationTokenNow = t },
        onRotate = { automationTokenNow = actions.rotateAutomationToken(); onReload() },
        onDismiss = { automationSheet = false },
    )
    if (macroSheet) MacroSheet(actions.macro) { macroSheet = false; macroBump++ }
    if (mediaSheet) MediaAppsSheet(actions.media) { mediaSheet = false; mediaBump++ }
    if (browserSheet) BrowserSheet(actions.browser) { browserSheet = false; browserBump++ }
    if (checkoutContactSheet) CheckoutContactSheet { checkoutContactSheet = false }
    routeSheet?.let { r -> ModelRoutingSheet(r, s.routes[r], actions.routing) { routeSheet = null } }
    if (confirmReset) com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.DeleteForever, stringResource(R.string.settings_this_phone), stringResource(R.string.settings_reset_confirm),
        stringResource(R.string.settings_reset_confirm_body),
        confirm = stringResource(R.string.settings_reset), onConfirm = { confirmReset = false; actions.onResetAll() }, onDismiss = { confirmReset = false }, cancel = stringResource(R.string.settings_keep), destructive = true)
    // The same gate for the runtime files: the sheet states the full effect, and a failure keeps it open to retry.
    if (confirmDeleteRuntime) com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.DeleteSweep, stringResource(R.string.settings_runtime),
        stringResource(R.string.settings_delete_runtime_confirm_title), stringResource(R.string.settings_delete_runtime_confirm_line),
        confirm = if (deleteBusy) stringResource(R.string.settings_delete_runtime_busy) else stringResource(R.string.settings_delete_runtime),
        onConfirm = {
            if (!deleteBusy) {
                deleteBusy = true
                deleteFailed = false
                scope.launch {
                    val ok = try {
                        actions.onDeleteRuntime()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
                    deleteBusy = false
                    if (ok) confirmDeleteRuntime = false else deleteFailed = true
                }
            }
        },
        onDismiss = { if (!deleteBusy) { confirmDeleteRuntime = false; deleteFailed = false } },
        destructive = true,
        error = if (deleteFailed) stringResource(R.string.settings_delete_runtime_failed) else null)
}

@Composable
private fun SettingsRow(e: SettingsEntry) {
    val danger = e.danger
    val content: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(e.icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(e.title, style = MaterialTheme.typography.titleSmall, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (e.summary.isNotBlank()) Text(e.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            e.trailing?.invoke()
        }
    }
    val routing = e.section == SettingsSectionId.ROUTING
    val rowTag = if (routing) "routing-row-" + e.key.removePrefix("routing-").uppercase(Locale.ROOT) else "settings-item-${e.key}"
    val row: @Composable () -> Unit = {
        if (e.rowClickable) {
            Surface(onClick = e.onClick, enabled = e.enabled, color = androidx.compose.ui.graphics.Color.Transparent,
                modifier = Modifier.testTag(rowTag)) { content() }
        } else {
            Surface(color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.testTag(rowTag)) { content() }
        }
    }
    // The routing rows keep their long-standing tag as well: routing-row-CHAT, routing-row-ROUTINE, routing-row-WATCHER.
    if (routing) Box(Modifier.testTag("settings-item-${e.key}")) { row() } else row()
}

@Composable
private fun Line(icon: ImageVector, title: String, value: String, danger: Boolean = false, trailing: @Composable (() -> Unit)? = null, tag: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent, modifier = if (tag != null) Modifier.testTag(tag) else Modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            trailing?.invoke()
        }
    }
}

/** "3 helpers: Sonnet, Haiku, DeepSeek" or the single default. */
@Composable
private fun helpersLine(roster: List<com.past9.phoneaos.data.HelperModel>, single: String): String =
    if (roster.isEmpty()) stringResource(R.string.settings_helpers_single, single)
    else pluralStringResource(R.plurals.settings_helpers_count, roster.size, roster.size, roster.joinToString(", ") { it.name.substringAfterLast('/') })

/** Inbox: how long items stay, whether triage may create tasks, and which apps are muted. Read once off-main. */
@Composable
private fun InboxSettingsSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = rememberLoaded(Unit) {
        val settings = App.graph(ctx).settings
        InboxSettingsSnapshot(settings.inboxAutoTask(), settings.inboxRetentionDays(), settings.inboxMuted(), settings.state.value.notifApps.sorted(), settings.chatRetentionDays())
    }
    var autoTaskNow by remember { mutableStateOf<Boolean?>(null) }
    var daysNow by remember { mutableStateOf<Int?>(null) }
    var chatDaysNow by remember { mutableStateOf<Int?>(null) }
    var mutedNow by remember { mutableStateOf<Set<String>?>(null) }

    com.past9.phoneaos.ui.AgentSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        ) {
            com.past9.phoneaos.ui.SheetHead(
                Icons.Rounded.Inbox,
                stringResource(R.string.settings_title),
                stringResource(R.string.inbox_title),
                stringResource(R.string.settings_inbox_sub),
            )
            Spacer(Modifier.height(20.dp))
            if (snapshot == null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
                return@AgentSheet
            }
            val autoTask = autoTaskNow ?: snapshot.autoTask
            val days = daysNow ?: snapshot.days
            val muted = mutedNow ?: snapshot.muted
            val apps = snapshot.apps
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Line(
                    Icons.Rounded.AutoMode,
                    stringResource(R.string.inbox_auto_task),
                    stringResource(R.string.inbox_auto_task_sub),
                    trailing = {
                        Switch(autoTask, { on ->
                            autoTaskNow = on
                            scope.launch(Dispatchers.IO) { App.graph(ctx).settings.setInboxAutoTask(on) }
                        })
                    },
                ) {}
            }
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.inbox_retention), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            com.past9.phoneaos.ui.ChoiceChips(
                listOf(Triple("7", "7", null), Triple("30", "30", null), Triple("90", "90", null)),
                days.toString(),
                { pick ->
                    val next = pick.toIntOrNull() ?: 30
                    daysNow = next
                    scope.launch(Dispatchers.IO) { App.graph(ctx).settings.setInboxRetentionDays(next) }
                },
            )
            // The Inbox keeps items for the days chosen above; the notification history is separate and always a week.
            Text(
                stringResource(R.string.settings_inbox_retention_note, com.past9.phoneaos.system.NotificationReader.RETENTION_DAYS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.settings_chat_retention), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            val chatDays = chatDaysNow ?: snapshot.chatDays
            com.past9.phoneaos.ui.ChoiceChips(
                listOf(
                    Triple("0", stringResource(R.string.settings_chat_retention_keep), null),
                    Triple("30", stringResource(R.string.settings_chat_retention_30), null),
                    Triple("90", stringResource(R.string.settings_chat_retention_90), null),
                    Triple("180", stringResource(R.string.settings_chat_retention_180), null),
                ),
                chatDays.toString(),
                { pick ->
                    val next = pick.toIntOrNull() ?: com.past9.phoneaos.data.ChatRetention.DEFAULT_DAYS
                    chatDaysNow = next
                    scope.launch(Dispatchers.IO) { App.graph(ctx).settings.setChatRetentionDays(next) }
                },
            )
            Text(
                stringResource(R.string.settings_chat_retention_note, com.past9.phoneaos.data.ChatRetention.DEFAULT_DAYS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (apps.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.inbox_muted_apps), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                AppCard(padding = PaddingValues(vertical = 4.dp)) {
                    apps.forEach { pkg ->
                        Line(
                            Icons.Rounded.NotificationsOff,
                            pkg,
                            "",
                            trailing = {
                                Switch(pkg in muted, { on ->
                                    val next = if (on) muted + pkg else muted - pkg
                                    mutedNow = next
                                    scope.launch(Dispatchers.IO) { App.graph(ctx).settings.setInboxMuted(next) }
                                })
                            },
                        ) {}
                    }
                }
            }
        }
    }
}

/**
 * Settings > Automation from other apps (GitHub issue #18): the address, the token and the switch. A slide-up sheet,
 * never a pop-up, built from the app's own pieces and tokens.
 */
@Composable
private fun AutomationSheet(
    info: AutomationInfo,
    token: String,
    allowed: Boolean,
    onAllowed: (Boolean) -> Unit,
    onToken: (String) -> Unit,
    onRotate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    var confirmRotate by remember { mutableStateOf(false) }
    com.past9.phoneaos.ui.AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            com.past9.phoneaos.ui.SheetHead(Icons.Rounded.Bolt, stringResource(R.string.settings_title), stringResource(R.string.settings_automation_title),
                stringResource(R.string.settings_automation_body))
            Spacer(Modifier.height(20.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                Line(Icons.Rounded.Link, stringResource(R.string.machines_address), info.url) {}
                Line(Icons.Rounded.Key, stringResource(R.string.settings_access), stringResource(R.string.settings_access_sub)) {
                    if (token.isNotBlank()) { clip.setText(AnnotatedString(token)); com.past9.phoneaos.ui.AppNotice.say(ctx.getString(R.string.settings_access_copied)) }
                }
                if (token.isNotBlank()) SelectionContainer {
                    Text(
                        token,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (token.isNotBlank()) { clip.setText(AnnotatedString(token)); com.past9.phoneaos.ui.AppNotice.say(ctx.getString(R.string.settings_access_copied)) }
                    }, enabled = token.isNotBlank()) { Text(stringResource(R.string.settings_copy_access), style = MaterialTheme.typography.labelLarge) }
                    OutlinedButton(onClick = { confirmRotate = true }) { Text(stringResource(R.string.settings_new_access), style = MaterialTheme.typography.labelLarge) }
                }
                if (confirmRotate) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                    Text(stringResource(R.string.settings_new_access_warning),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onRotate(); confirmRotate = false }) { Text(stringResource(R.string.settings_make_new_access), style = MaterialTheme.typography.labelLarge) }
                        TextButton(onClick = { confirmRotate = false }) { Text(stringResource(R.string.settings_keep_it), style = MaterialTheme.typography.labelLarge) }
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_allow_outside), style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (allowed) stringResource(R.string.settings_allow_outside_on)
                            else stringResource(R.string.settings_allow_outside_off),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(allowed, onAllowed)
                }
            }
            Spacer(Modifier.height(12.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                val intentRecipe = com.past9.phoneaos.automation.IntentTriggers.recipe(token)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(com.past9.phoneaos.ui.SendIcon, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_by_intent), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.settings_by_intent_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { clip.setText(AnnotatedString(intentRecipe)); com.past9.phoneaos.ui.AppNotice.say(ctx.getString(R.string.settings_recipe_copied)) }) { Text(stringResource(R.string.settings_copy), style = MaterialTheme.typography.labelLarge) }
                }
            }
            Text(stringResource(R.string.settings_automation_footer),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
        }
    }
}

/**
 * Settings > Browser > Checkout contact: optional non-secret name/address/contact fields stored encrypted on this
 * phone through CheckoutContacts. No card fields exist here; checkout fills only allowlisted non-secret fields.
 */
@Composable
private fun CheckoutContactSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember {
        runCatching { App.graph(ctx).settings }.getOrElse { com.past9.phoneaos.data.SettingsStore(ctx) }
    }
    val snapshot = rememberLoaded(Unit) { com.past9.phoneaos.checkout.CheckoutContacts.load(settings) }
    com.past9.phoneaos.ui.AgentSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        ) {
            com.past9.phoneaos.ui.SheetHead(
                Icons.Rounded.Edit,
                stringResource(R.string.settings_title),
                stringResource(R.string.settings_checkout_contact_title),
                stringResource(R.string.settings_checkout_contact_sub),
            )
            Spacer(Modifier.height(16.dp))
            if (snapshot == null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    LoadingIndicator(Modifier.size(28.dp))
                }
            } else {
                CheckoutContactForm(snapshot, settings, onDismiss)
            }
        }
    }
}

@Composable
private fun CheckoutContactForm(
    initial: com.past9.phoneaos.checkout.CheckoutContact,
    settings: com.past9.phoneaos.data.SettingsStore,
    onDismiss: () -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial.name) }
    var email by remember(initial) { mutableStateOf(initial.email) }
    var phone by remember(initial) { mutableStateOf(initial.phone) }
    var address1 by remember(initial) { mutableStateOf(initial.addressLine1) }
    var address2 by remember(initial) { mutableStateOf(initial.addressLine2) }
    var city by remember(initial) { mutableStateOf(initial.city) }
    var state by remember(initial) { mutableStateOf(initial.state) }
    var postal by remember(initial) { mutableStateOf(initial.postalCode) }
    var country by remember(initial) { mutableStateOf(initial.country) }
    CheckoutContactField(name, { name = it }, R.string.checkout_contact_name, "checkout-contact-name")
    CheckoutContactField(email, { email = it }, R.string.checkout_contact_email, "checkout-contact-email")
    CheckoutContactField(phone, { phone = it }, R.string.checkout_contact_phone, "checkout-contact-phone")
    CheckoutContactField(address1, { address1 = it }, R.string.checkout_contact_address1, "checkout-contact-address1")
    CheckoutContactField(address2, { address2 = it }, R.string.checkout_contact_address2, "checkout-contact-address2")
    CheckoutContactField(city, { city = it }, R.string.checkout_contact_city, "checkout-contact-city")
    CheckoutContactField(state, { state = it }, R.string.checkout_contact_state, "checkout-contact-state")
    CheckoutContactField(postal, { postal = it }, R.string.checkout_contact_postal, "checkout-contact-postal")
    CheckoutContactField(country, { country = it }, R.string.checkout_contact_country, "checkout-contact-country")
    Text(
        stringResource(R.string.checkout_no_card_storage),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp).testTag("checkout-contact-no-card"),
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                com.past9.phoneaos.checkout.CheckoutContacts.clear(settings)
                onDismiss()
            },
            modifier = Modifier.heightIn(min = com.past9.phoneaos.ui.MinTarget).testTag("checkout-contact-clear"),
        ) { Text(stringResource(R.string.home_need_clear)) }
        Button(
            onClick = {
                val contact = com.past9.phoneaos.checkout.CheckoutContact(
                    name = name, email = email, phone = phone,
                    addressLine1 = address1, addressLine2 = address2,
                    city = city, state = state, postalCode = postal, country = country,
                )
                com.past9.phoneaos.checkout.CheckoutContacts.save(settings, contact)
                onDismiss()
            },
            modifier = Modifier.weight(1f).heightIn(min = com.past9.phoneaos.ui.MinTarget).testTag("checkout-contact-save"),
        ) { Text(stringResource(R.string.settings_save)) }
    }
}

@Composable
private fun CheckoutContactField(value: String, onChange: (String) -> Unit, label: Int, tag: String) {
    com.past9.phoneaos.ui.AppTextField(
        value = value, onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        label = { Text(stringResource(label)) },
        singleLine = true,
    )
    Spacer(Modifier.height(4.dp))
}

private fun weekdayMillis(day: java.time.DayOfWeek): Long =
    java.time.LocalDate.of(2024, 1, 1).plusDays((day.value - 1).toLong())
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

/**
 * The LazyColumn index of a section header: the search item first, then a header and a card for each section its rows
 * show. Null when the section has no visible rows in the current mode.
 */
internal fun settingsSectionIndex(entrySections: List<SettingsSectionId>, target: SettingsSectionId): Int? {
    val shown = SettingsSectionId.entries.filter { id -> id in entrySections }
    val pos = shown.indexOf(target)
    return if (pos < 0) null else 1 + 2 * pos
}
