package com.past9.phoneaos

import android.app.Application
import android.content.Context
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.triggers.Routines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.debounce

/** Everything long-lived, built once per process. */
class Graph(context: Context) {
    val app: Context = context.applicationContext
    /** A failure in any background job is logged and stays in that job: it never reaches the process. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
        com.past9.phoneaos.agent.Crashes.record(context.applicationContext, "background job: ${t::class.java.simpleName} ${t.message}", t)
    })
    val db = AppDb.open(app)    /** People (the personal CRM, issue #13): every read and write goes through it, sealed with the device key. */
    val people get() = runtime.people
    val settings = SettingsStore(app)
    val phone = AndroidPhone(app)
    /** Live cards the agent built (HTML + data), on Home and in chat. */
    val cards = com.past9.phoneaos.cards.CardStore(app)
    val runtime = AgentRuntime(app, db, settings, scope, phone).apply {
        onRoutineChanged = { t ->
            if (t != null) {
                Routines.schedule(app, t)
                // Mirror server/auto-capable routines so the personal server can run a missed slot; no server = no-op.
                runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { com.past9.phoneaos.server.RoutineSync.push(com.past9.phoneaos.server.ServerLink(settings), t) } }
                    .onFailure { android.util.Log.w("RoutineSync", "push routine ${t.id} failed: ${it.message}") }
            }
        }
        onRoutineDeleted = { id ->
            Routines.cancel(app, id)
            runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { com.past9.phoneaos.server.RoutineSync.delete(com.past9.phoneaos.server.ServerLink(settings), id) } }
                .onFailure { android.util.Log.w("RoutineSync", "delete routine $id failed: ${it.message}") }
        }
    }
    init {
        com.past9.phoneaos.triggers.Routines.appContext = app
        runCatching { com.past9.phoneaos.system.Channels.ensureAll(app) }
        // Firebase must be initialized (or marked failed) before the fallback decision; a failed init keeps fallback on.
        runCatching { com.past9.phoneaos.server.FirebaseConfig.initialize(app) }
        scope.launch { runCatching { com.past9.phoneaos.server.PushWakeHandler.ensureFallback(app) } }
        // Initial/current FCM token is fetched off the main thread; stored token retries registration when signed in.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.past9.phoneaos.server.PushRegistration.refresh(app) } }
        // A paired Wear OS watch (only once it has said hello): keep its picture current. docs/wear.md.
        runCatching { com.past9.phoneaos.wear.WatchRelay.attach(this) }
        scope.launch { runCatching { com.past9.phoneaos.triggers.Overnight.ensureRoutine(this@Graph) } }
        // Workflow runs left running by a killed process must not lie as running; mark them cancelled on start.
        scope.launch { runCatching { runtime.recoverInterruptedWorkflows() } }
        // Important dates (People): one exact alarm per date, planned from the dates themselves on every start.
        scope.launch { runCatching { com.past9.phoneaos.people.PersonReminders.syncAll(app) } }
        // P2.8 local channels: retry due local deliveries while the feature flag is on (no-op otherwise, offline).
        scope.launch {
            while (isActive) {
                if (settings.channelsEnabled()) {
                    runCatching {
                        val svc = com.past9.phoneaos.channels.ChannelService(db, taskDone = { id -> db.tasks().task(id)?.status == "done" })
                        com.past9.phoneaos.channels.ChannelMaintenance.tick(settings, svc)
                    }.onFailure { android.util.Log.w("Channels", "reconcile failed: ${it.message}") }
                }
                kotlinx.coroutines.delay(if (settings.channelsEnabled()) 30_000 else 60_000)
            }
        }
        // Anything scheduled that was missed while the app was dead runs once now.
        scope.launch { runCatching { Routines.catchUp(app) } }
        // B6 quiet maintenance: the unique daily WorkManager job is scheduled here; the app-open pass runs in
        // MainActivity.onStart so headless/test processes do not race alarms and cards at graph creation.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.past9.phoneaos.maintenance.QuietCleanup.schedule(app) }
        }
        // Reminders follow the to-do list: any open to-do with a due time rings then, by itself.
        scope.launch { db.tasks().tasks().debounce(1500).collect { runCatching { com.past9.phoneaos.triggers.Reminders.syncAll(app) } } }
        // Wakes (reasoned, self-scheduled follow-ups and the calendar's meeting wakes): armed again on every start, so a
        // killed or updated app never loses its next one. Plain code, no AI.
        scope.launch { runCatching { com.past9.phoneaos.triggers.Wakes.rearm(app) } }
        // Restore a linked personal-server upload queue paused by a prior 401 (no-op when not configured).
        scope.launch { runCatching { com.past9.phoneaos.library.LibraryUploads.resume(app) } }
        // A consumer (ck_) Composio key: fetch Composio Connect's tools so the agent has them.
        com.past9.phoneaos.tools.ComposioConnect.onActiveApps = { settings.rememberComposioApps(it) }
        // Only the account's own apps need their tools spelled out; the catalogue ones are known by name.
        com.past9.phoneaos.tools.ComposioConnect.onAppTools = { t -> t.filterKeys { it.startsWith("custom_") }.takeIf { it.isNotEmpty() }?.let { settings.rememberComposioAppTools(it) } }
        settings.composioKey()?.takeIf { com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(it) }?.let { k -> scope.launch { com.past9.phoneaos.tools.ComposioConnect.load(k.trim()) } }
    }
    /**
     * The outside entry point (GitHub issue #18): MacroDroid and Tasker fire a routine or send an instruction over
     * 127.0.0.1. It lives exactly as long as this process does, which is the honest v1: no background service behind it.
     */
    val automationHandlers by lazy {
        com.past9.phoneaos.automation.PhoneAutomation(settings, runtime, scope) { db.triggers().list() }.handlers()
    }
    val webhookStore by lazy {
        com.past9.phoneaos.automation.WebhookStore(settings, java.io.File(app.filesDir, "webhook-receipts.json"))
    }
    val automation = com.past9.phoneaos.automation.AutomationServer(settings.automationPort(),
        com.past9.phoneaos.automation.AutomationIdempotency(java.io.File(app.filesDir, "automation-idempotency.json")),
        webhookStore, webhooksOn = { settings.webhooksEnabled() }).also { server ->
        server.start(scope, settings::automationToken, { automationHandlers })
    }

    val call by lazy { com.past9.phoneaos.voice.CallController(app, db, settings, runtime, scope) }

    val voiceNotes = com.past9.phoneaos.voice.NotePlayers(app)
    private val systemVoice by lazy { com.past9.phoneaos.system.Speaker(app) }
    /** Says a short system line (a commitment mark) with the phone's own voice, never the user's cloud voice. */
    fun speakSystem(text: String) { if (text.isNotBlank()) systemVoice.say(text) }

    /** Replies already read out (or that existed before), so nothing is ever spoken twice. */
    private val spoken = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    private val _speaking = kotlinx.coroutines.flow.MutableStateFlow(false)
    val speaking: kotlinx.coroutines.flow.StateFlow<Boolean> = _speaking
    private var speakJob: kotlinx.coroutines.Job? = null

    /** Mark everything already in the chat as heard (call once at start). */
    fun markHeard(ids: List<Long>) { spoken.addAll(ids) }
    fun heardIds(): Set<Long> = spoken.toSet()

    /**
     * Read a reply aloud with the user's cloud voice. Never the robotic phone voice: with no voice
     * set up we stay quiet. Each message is spoken at most once.
     */
    fun speak(text: String, id: Long? = null) {
        if (id != null && !spoken.add(id)) return
        if (settings.state.value.ttsProvider == "system") return
        stopSpeaking()
        speakJob = scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val f = com.past9.phoneaos.voice.Tts.synth(app, settings, text) ?: return@launch
            _speaking.value = true
            com.past9.phoneaos.voice.Tts.play(f) { _speaking.value = false }
        }
    }

    /** Earphones in (wired, USB or Bluetooth)? Then voice can play without disturbing anyone. */
    fun earphonesIn(): Boolean {
        val am = app.getSystemService(android.media.AudioManager::class.java)
        val kinds = setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */)
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in kinds }
    }

    /** Play a voice note the agent just sent, once. */
    fun autoPlayVoice(path: String, id: Long) {
        // Only a note whose audio is here counts as heard: one still on its way must be able to play once it lands.
        val f = java.io.File(path); if (!f.exists()) return
        if (!spoken.add(id)) return
        stopSpeaking()
        speakJob = scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            try {
                val note = voiceNotes.autoPlay(id, f.path)
                while (note.playing || note.preparing) {
                    _speaking.value = true
                    kotlinx.coroutines.delay(100)
                }
            } finally { _speaking.value = false }
        }
    }

    fun stopSpeaking() { speakJob?.cancel(); voiceNotes.stopAll(); com.past9.phoneaos.voice.Tts.stop(); systemVoice.stop(); _speaking.value = false }

    /**
     * Agent voice notes play by themselves as they arrive (Settings, Voice; on by default), on the speaker or earphones,
     * with his music dipped under them, whether the app is in front or not. The chat followed is this phone's own or the
     * linked computer's; a computer's note waits for its audio, which is fetched for it ([VoiceAutoPlay]). What was in
     * the chat when it is first read is history and never plays.
     */
    private fun watchVoiceNotes() = scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        com.past9.phoneaos.remote.RemoteHub.session.flatMapLatest { r ->
            val source = r?.db ?: db
            var primed = false
            val asked = HashSet<Long>()
            source.chat().all().map { items -> if (!primed) { primed = true; markHeard(items.map { it.id }); emptyList() } else items }
                .map { items -> Triple(r, items, asked) }
        }.collect { (r, items, asked) ->
            if (items.isEmpty()) return@collect
            // On a call the voice already says what matters: a note that lands meanwhile is not played over it.
            if (call.state.value.active) { markHeard(items.filter { it.kind == "voice" }.map { it.id }); return@collect }
            com.past9.phoneaos.voice.VoiceAutoPlay.steps(items, heardIds(), asked, settings.state.value.autoPlayEarphones) { java.io.File(it).let { f -> f.isFile && f.length() > 44 } }.forEach { step ->
                when (step) {
                    is com.past9.phoneaos.voice.VoiceAutoPlay.Step.Play -> {
                        markHeard(com.past9.phoneaos.voice.VoiceAutoPlay.skipped(items, heardIds(), step.id))
                        autoPlayVoice(step.path, step.id)
                    }
                    is com.past9.phoneaos.voice.VoiceAutoPlay.Step.Fetch -> { asked += step.id; r?.getNote(step.id) }
                }
            }
        }
    }
    init { watchVoiceNotes() }

    /** The runtime for whichever subscription the user picked (Claude, ChatGPT/Codex, OpenCode). */
    fun subRuntime() = com.past9.phoneaos.runtime.SubscriptionRuntime(app, settings.state.value.subKind)
    init {
        com.past9.phoneaos.tools.BrowserTool.profiles = { settings.state.value.browserProfiles }
        runtime.subscription = object : com.past9.phoneaos.agent.SubscriptionEngine {
            override val ready get() = subRuntime().let { it.available && it.installed && it.signedIn }
            override fun forgetBadSignIn() { subRuntime().setToken(null) }
            override fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String, images: List<String>, model: String?, role: String) =
                subRuntime().turn(prompt, system, resume, model ?: settings.state.value.subModel.ifBlank { null }, mcpUrl, mcpToken, images, role)
            // Claude Code can fork a running session (the Agent SDK's forkSession); Codex and OpenCode can only continue one.
            override val canFork get() = settings.state.value.subKind == com.past9.phoneaos.data.SubKind.CLAUDE
            override fun forkTurn(prompt: String, system: String, parent: String, mcpUrl: String, mcpToken: String, images: List<String>, model: String?, role: String) =
                subRuntime().turn(prompt, system, parent, model ?: settings.state.value.subModel.ifBlank { null }, mcpUrl, mcpToken, images, role, fork = true)
        }
        // After a start or an update, and whenever the AI in use changes: one trivial tool call, so a provider that can't run tools is found now.
        // After an update that moved the runtimes out of the APK (or brought a newer pack): fetch them in the background,
        // but only on an unmetered connection. On mobile data they wait for first use, which asks for the same download.
        scope.launch {
            kotlinx.coroutines.delay(15_000)
            runCatching {
                val sub = subRuntime()
                val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
                if (settings.state.value.mode == com.past9.phoneaos.data.PowerMode.SUBSCRIPTION && sub.available && !sub.installed && !cm.isActiveNetworkMetered) {
                    phone.workStarted()
                    try { sub.install {} } finally { phone.workFinished() }
                }
            }
        }
        scope.launch {
            kotlinx.coroutines.delay(20_000)
            runCatching { runtime.selfCheck(com.past9.phoneaos.BuildConfig.VERSION_CODE.toString()) }
            settings.state.map { runtime.powerKey() }.distinctUntilChanged().drop(1).collect {
                kotlinx.coroutines.delay(3_000)
                runCatching { runtime.selfCheck(com.past9.phoneaos.BuildConfig.VERSION_CODE.toString()) }
            }
        }
    }
}

class App : Application(), coil.ImageLoaderFactory {
    val graph by lazy { Graph(this) }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(com.past9.phoneaos.system.AppLocale.wrap(base))

    override fun onCreate() {
        super.onCreate()
        runCatching { com.past9.phoneaos.server.FirebaseConfig.initialize(this) }
        // Debug builds only: the first warning that a disk read, a write or a slow call landed on the main thread.
        // Logged, never crashed: a diagnostic for manual testing, and the seam tests are the gate (docs/screen-performance.md).
        if (com.past9.phoneaos.BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads().detectDiskWrites().detectCustomSlowCalls().penaltyLog().build()
            )
        }
        CrashGuard.install(this)
        // What is in the message boxes, and any dictation the last run was cut off in.
        com.past9.phoneaos.data.DraftStore.init(java.io.File(filesDir, "drafts"))
        // The drafts come off the disk once, here, on IO: the chat's first frame never reads a file.
        com.past9.phoneaos.data.DraftStore.preload(graph.scope)
        com.past9.phoneaos.voice.DictationHub.onProcessStart(this)
        // Dictated messages that were sent at once and still wait for their whole take to be written down carry on.
        kotlin.concurrent.thread(name = "aos-takes") { runCatching { com.past9.phoneaos.voice.Takes.start(this) } }
        // A project's answer to an @-mention is told in a notification while he is away (remote/Mentions.kt).
        com.past9.phoneaos.remote.MentionReplies.start(this)
    }

    /** App logos from Composio are SVGs; teach the image loader to draw them. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this).components { add(coil.decode.SvgDecoder.Factory()) }.crossfade(true).build()

    companion object {
        @Volatile private var fallback: Graph? = null
        fun graph(context: Context): Graph = (context.applicationContext as? App)?.graph
            ?: fallback ?: synchronized(this) { fallback ?: Graph(context).also { fallback = it } }
    }
}

/**
 * An exception on a background thread (a reader, a socket, a library's worker) must not take every helper down with
 * it. It is logged and that thread ends; only a failure on the UI thread is left to crash as Android would.
 */
object CrashGuard {
    /** True when the exception should be swallowed (logged only): anything not on the main thread. */
    fun contain(thread: Thread, mainThread: Thread? = android.os.Looper.getMainLooper()?.thread) = thread !== mainThread

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            com.past9.phoneaos.agent.Crashes.record(app, "thread ${t.name}: ${e::class.java.simpleName} ${e.message}", e)
            if (!contain(t)) previous?.uncaughtException(t, e)
        }
    }
}
