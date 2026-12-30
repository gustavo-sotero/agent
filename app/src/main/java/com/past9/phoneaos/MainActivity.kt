package com.past9.phoneaos

import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AddComment

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import org.json.JSONObject
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.past9.phoneaos.agent.ActSource
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.chatSearchTerm
import com.past9.phoneaos.agent.AnthropicProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.OpenAiCompatProvider
import com.past9.phoneaos.browser.BrowserService
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.system.Speaker
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.ui.screens.*
import com.past9.phoneaos.ui.CardSheet
import com.past9.phoneaos.ui.CardSheetActions
import com.past9.phoneaos.ui.goShell
import com.past9.phoneaos.ui.openChat
import com.past9.phoneaos.ui.Routes
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    /** Text shared in from another app, or a route asked for by a notification. */
    private val incoming = MutableStateFlow<Pair<String?, String?>>(null to null)

    /** This launch is a reminder's full-screen intent: it brings the app up, but it is not the user answering. */
    private var fsiLaunch = false

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(com.past9.phoneaos.system.AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A launch intent is a command: rotation recreates the Activity with the same one, and replaying it would
        // navigate twice or duplicate a shared text (#47).
        if (savedInstanceState == null) handle(intent)
        val g = App.graph(this)
        // A phone linked to a computer picks its link up again (remote/RemoteSession.kt).
        com.past9.phoneaos.remote.RemoteHub.init(this)
        // Mini-apps from the linked computer (miniapps/MiniApps.kt): listed slim, opened in a locked-down WebView.
        com.past9.phoneaos.miniapps.MiniAppsHub.start(g.scope)
        setContent {
            val st by g.settings.state.collectAsStateWithLifecycle()
            AppTheme(accent = st.accent, mascot = st.mascot) {
                androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.screens.LocalStopHelper provides { id: Long -> g.runtime.stopHelper(id); Unit },
                    com.past9.phoneaos.ui.screens.LocalDismissHelper provides { id: Long -> g.runtime.dismissHelper(id) },
                    com.past9.phoneaos.ui.screens.LocalCards provides App.graph(this).cards.cards.collectAsStateWithLifecycle().value) {
                        // A picture or video opened from a card is drawn here, above every screen, never in a window of its own.
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                            Root(g)
                            com.past9.phoneaos.ui.MediaViewerHost()
                        }
                    }
            }
        }
    }

    private var idleCompactionJob: kotlinx.coroutines.Job? = null

    /** B-G7: one cancellable foreground timer to lastUserAt + 2 h; recomputed after turns and on resume. */
    private fun scheduleIdleCompaction() {
        idleCompactionJob?.cancel()
        val runtime = App.graph(this).runtime
        idleCompactionJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
            runCatching {
                val last = runtime.db.chat().latestUserItem() ?: return@launch
                val wait = (last.createdAt + com.past9.phoneaos.agent.IdleCompaction.IDLE_MS - System.currentTimeMillis()).coerceAtLeast(0L)
                if (wait > 0) kotlinx.coroutines.delay(wait)
                com.past9.phoneaos.agent.IdleCompaction.maybeCompact(runtime, this@MainActivity)
            }
        }
    }

    override fun onDestroy() {
        idleCompactionJob?.cancel(); idleCompactionJob = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        // B-G7: idle incremental compaction runs only while the app is in front (onStart..onStop/onDestroy), never WorkManager.
        scheduleIdleCompaction()
        // Results of jobs handed to the user's machines: caught up and awaited only while the app is on screen.
        com.past9.phoneaos.handoff.Handoffs.onScreen(this)
        runCatching { com.past9.phoneaos.server.PushWakeHandler.ensureFallback(this) }
        com.past9.phoneaos.App.graph(this).scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.past9.phoneaos.server.PushRegistration.refresh(this@MainActivity) }
            runCatching { com.past9.phoneaos.maintenance.QuietCleanup.runIfDue(this@MainActivity) }
        }
        com.past9.phoneaos.App.graph(this).scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.past9.phoneaos.server.MeetingCalendarHook.sync(this@MainActivity) }
            runCatching { com.past9.phoneaos.library.LibraryUploads.resume(this@MainActivity) }
        }
        com.past9.phoneaos.remote.RemoteHub.onForeground()
        // The wake word listener starts (or tries again) while the app is on screen, which is when Android always allows it.
        runCatching { com.past9.phoneaos.wakeword.WakeWord.sync(this) }
    }

    override fun onResume() {
        super.onResume()
        // A finished turn asks this before it buzzes the phone (system/ChatOnScreen.kt, issue #15).
        com.past9.phoneaos.system.ChatOnScreen.resumed = true
        // Back on the chat with a reply waiting in the shade: it has been read.
        if (com.past9.phoneaos.system.ChatOnScreen.route == "chat") com.past9.phoneaos.system.AndroidPhone.clearReply(this)
        com.past9.phoneaos.triggers.Overnight.onAppOpen(this)
        // Opening the app is the user seeing the reminder: the ring stops here, so it never outlasts
        // being noticed. The task and its next attempt are untouched (triggers/Reminders.ringStopped).
        settleReminderRing()
        // A memory pack pushed over adb (Android/data/<pkg>/files/memory-pack.json) is imported once, on open.
        val g = App.graph(this)
        if (com.past9.phoneaos.data.MemoryPack.pending(this).isNotEmpty()) g.scope.launch {
            val n = com.past9.phoneaos.data.MemoryPack.importPending(this@MainActivity, g.db)
            if (n > 0) g.db.chat().insert(com.past9.phoneaos.data.ChatItem(kind = "notice", text = resources.getQuantityString(R.plurals.main_memory_pack_added, n, n)))
        }
    }

    override fun onPause() {
        super.onPause()
        com.past9.phoneaos.system.ChatOnScreen.resumed = false
        // The next resume is an opening again, whatever this one was.
        fsiLaunch = false
        // Leaving the screen: what is in the message boxes and the dictation's words are on disk now.
        com.past9.phoneaos.data.DraftStore.flush()
        com.past9.phoneaos.voice.Dictations.of(this).flush()
    }

    override fun onStop() {
        super.onStop()
        idleCompactionJob?.cancel(); idleCompactionJob = null
        if (com.past9.phoneaos.voice.shouldPauseNotesOnStop(isChangingConfigurations,
                getSystemService(android.os.PowerManager::class.java).isInteractive)) {
            App.graph(this).voiceNotes.stopAll()
        }
        com.past9.phoneaos.handoff.Handoffs.offScreen()
        com.past9.phoneaos.remote.RemoteHub.onBackground()
        // Swap the home-screen icon to the user's character only once they've left the app.
        val st = App.graph(this).settings.state.value
        if (st.onboarded) runCatching { com.past9.phoneaos.system.Identity.applyLauncherIcon(this, st.mascot, st.accent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // `handle` acts on it and installs the consumed copy, so a rotation cannot replay what was just consumed.
        handle(intent)
        // A resumed activity gets no second onResume, so a tap on an ordinary notification is settled
        // here; a paused one is settled by the onResume that follows this call.
        if (com.past9.phoneaos.system.ChatOnScreen.resumed) settleReminderRing()
    }

    /**
     * The app was opened: a ring still playing stops, because the user has seen the reminder. A
     * full-screen launch is the exception — the reminder brings the app up by itself, often on a
     * locked phone, so that launch alone leaves the sound running; the next real open stops it.
     */
    private fun settleReminderRing() {
        if (!fsiLaunch) com.past9.phoneaos.triggers.ReminderRingService.stop(this)
        fsiLaunch = false
    }

    private fun handle(intent: Intent?) {
        val i = intent ?: return
        try {
        // A capture (widget, launcher shortcut): open the new-task sheet, once. The extras are stripped and the
        // action reset, so a rotation or a recreated activity cannot open a second sheet or save twice (#47).
        if (com.past9.phoneaos.capture.CaptureIntent.isCapture(i)) {
            val text = com.past9.phoneaos.capture.CaptureIntent.text(i)
            val due = com.past9.phoneaos.capture.CaptureIntent.due(i)
            com.past9.phoneaos.capture.CaptureIntent.cleaned(i)?.let { setIntent(it) }
            com.past9.phoneaos.capture.CaptureNav.ask(text, due)
            return
        }
        fsiLaunch = i.getBooleanExtra(EXTRA_FSI, false)
        // A home-screen shortcut to one mini-app.
        i.getStringExtra("miniapp")?.let { com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.value = it }
        // An important date's reminder (People): open that person's page.
        i.getStringExtra("person")?.toLongOrNull()?.let { id -> com.past9.phoneaos.people.PeopleNav.open.value = id }
        // A link code (agent://pair?...) from the phone's own camera app, a shared QR, or adb.
        i.data?.takeIf { it.scheme == "agent" && it.host == "pair" }?.let { com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = it.toString(); return }
        // The focus notification opens the session screen.
        if (i.getStringExtra("open") == "focus") com.past9.phoneaos.ui.screens.FocusNav.open.value = true
        // A multi/custom question notification opens the chat at that card instead of offering impossible inline options.
        chatItemFocus(i)?.let { id -> com.past9.phoneaos.ui.screens.ChatFocus.id.value = id }
        // A mini-app card in the chat, or the computer opening one here (miniapp_open): agent://miniapp/<id>.
        com.past9.phoneaos.miniapps.MiniAppRules.idFromLink(i.data?.toString())?.let { com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.value = it; return }
        // adb hook for checking how notifications look: am start -n <pkg>/.MainActivity --es open testnotify
        // adb hook for checking sites in the agent's browser: am start -n <pkg>/.MainActivity --es open browser --es url https://...
        i.getStringExtra("url")?.takeIf { i.getStringExtra("open") == "browser" }?.let { u ->
            App.graph(this).scope.launch { runCatching { BrowserService.await(this@MainActivity, "main", App.graph(this@MainActivity).settings.state.value.browserProfiles.first()).goto(u) } }
        }
        // adb hook for checking how a site behaves in the browser (what it does by itself when a site refuses it):
        //   am start -n <pkg>/.MainActivity --es open probe --es url https://...   then read: logcat -s SiteProbe
        // It opens the site twice in its own throwaway browser (the second visit shows what was learned), logs both, and forgets the site again.
        i.getStringExtra("url")?.takeIf { i.getStringExtra("open") == "probe" }?.let { u ->
            val g = App.graph(this)
            g.scope.launch {
                runCatching {
                    val e = BrowserService.await(this@MainActivity, "probe", g.settings.state.value.browserProfiles.first())
                    val c = com.past9.phoneaos.browser.SiteCatalog(g.settings)
                    c.forget(u)
                    for (visit in 1..2) {
                        val o = com.past9.phoneaos.browser.SiteAdapt.open(e.port, c, u, null)
                        android.util.Log.i("SiteProbe", "visit $visit $u -> ok=${o.verdict.ok} refusal=${o.verdict.refusal} desktop=${o.desktop} triedBoth=${o.triedBoth} status=${e.lastStatus} final=${e.page.value.url.take(60)} title=${e.page.value.title.take(40)} evidence=${o.verdict.evidence.take(80)} | textNow=[${e.visibleText().let { t -> "${t.length}:" + t.replace(Regex("\\s+"), " ").take(110) }}] navSeq=${e.navSeq} | catalog=${c.get(u)?.line()} | notes=${o.notes.lines().firstOrNull().orEmpty().take(160)}")
                    }
                    c.forget(u)
                }.onFailure { android.util.Log.e("SiteProbe", "failed", it) }
            }
            return
        }
        // The background screen's notification, or adb: am start -n <pkg>/.MainActivity --es open screen | screen_setup | screen_runs
        if (com.past9.phoneaos.screen.Screens.on(this)) when (i.getStringExtra("open")) {
            "screen" -> { com.past9.phoneaos.screen.ScreenUi.show.value = com.past9.phoneaos.screen.ScreenUi.PEEK; return }
            "screen_setup" -> { com.past9.phoneaos.screen.ScreenUi.show.value = com.past9.phoneaos.screen.ScreenUi.SETUP; return }
            "screen_runs" -> { com.past9.phoneaos.screen.ScreenUi.show.value = com.past9.phoneaos.screen.ScreenUi.RUNS; return }
        }
        if (i.getStringExtra("open") == "testnotify") {
            App.graph(this).phone.notifyLegacy(getString(R.string.main_testnotify_title), getString(R.string.main_testnotify_body))
            moveTaskToBack(true); return
        }
        // A Settings section to open (open_settings): one shot, cleared by the Settings screen once it has scrolled.
        i.getStringExtra("settings_section")?.let { com.past9.phoneaos.agent.SettingsSectionId.fromWire(it) }?.let { com.past9.phoneaos.ui.screens.SettingsNav.pending.value = it }
        // A notification's tap asks for the screen it is about (open=tasks, open=inbox): consumed like the rest.
        // A value that only brings the app up (the wake-word nudge) names no screen: onStart starts the listener.
        val open = i.getStringExtra("open")?.takeIf { it.trim() !in com.past9.phoneaos.ui.BringUpOnlyOpenValues }
        if (i.action != Intent.ACTION_SEND) open?.let { incoming.value = null to it }
        val shared = if (i.action == Intent.ACTION_SEND) listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT)).joinToString("\n").ifBlank { null } else null
        incoming.value = shared to open
        } finally {
            // Whatever path acted on it, the intent left behind has nothing to act on again.
            setIntent(com.past9.phoneaos.system.LaunchIntent.consumed(i))
        }
    }

    @Composable
    private fun Root(g: Graph) {
        val settings by g.settings.state.collectAsStateWithLifecycle()
        if (!settings.onboarded) { Onboarding(g); return }
        val offer by com.past9.phoneaos.remote.RemoteHub.pendingOffer.collectAsStateWithLifecycle()

        // A pairing offer is a destination inside the shell, not a replacement of it: dismissing it returns to the
        // screen the user was on (#61).
        // Linked to a computer: the same screens show the computer's data, and edits and messages go there.
        val remote by com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle()
        val dataDb = remote?.db ?: g.db
        // The phone's own structured card submit, or the linked session's (lent phone cards and mirrored computer cards).
        val linkedSession = remote
        val questionSubmit: suspend (Long, com.past9.phoneaos.agent.QuestionAnswer) -> com.past9.phoneaos.agent.AnswerOutcome =
            if (linkedSession != null) {
                { id, a -> linkedSession.submitQuestionAnswer(id, a) }
            } else {
                { id, a -> g.runtime.submitQuestionAnswer(id, a) }
            }

        // Once: if the phone would hold back reminders (battery optimisation, a sleeping Samsung app), say so with the fix.
        var offerReliability by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (g.settings.extra("reliability_offered") == null && com.past9.phoneaos.system.Background.problems(com.past9.phoneaos.system.Background.check(this@MainActivity)).isNotEmpty()) {
                g.settings.setExtra("reliability_offered", "1"); offerReliability = true
            }
        }
        if (offerReliability) com.past9.phoneaos.ui.screens.ReliabilitySheet { offerReliability = false }
        var chatWindow by remember(dataDb) { mutableStateOf(400) }
        val items by remember(dataDb, chatWindow) { dataDb.chat().chatWindow(chatWindow) }.collectAsStateWithLifecycle(emptyList())
        // Deep link to one card: when the target is outside the current window (or in a paired mirror), load a window
        // around it; a missing card opens the normal chat at the end with the existing notice and no stuck focus.
        val focusId by com.past9.phoneaos.ui.screens.ChatFocus.id.collectAsStateWithLifecycle()
        var aroundItems by remember(dataDb) { mutableStateOf<List<com.past9.phoneaos.data.ChatItem>?>(null) }
        LaunchedEffect(focusId, dataDb) {
            val f = focusId ?: return@LaunchedEffect
            val dao = dataDb.chat()
            val target = runCatching { dao.get(f) }.getOrNull()
            if (target == null) {
                com.past9.phoneaos.ui.screens.ChatFocus.id.value = null
                aroundItems = null
                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_message_not_loaded))
                return@LaunchedEffect
            }
            if (target.kind == "notification" && runCatching { org.json.JSONObject(target.meta).optString("type") }.getOrDefault("") == "morning") {
                com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity)
            }
            aroundItems = runCatching {
                val before = dao.rowsUpTo(f, 200).reversed()
                val after = dao.rowsAfter(f, 200)
                (before + after).distinctBy { it.id }
            }.getOrNull()
        }
        val olderHidden by remember(dataDb, chatWindow) { dataDb.chat().olderCount(chatWindow) }.collectAsStateWithLifecycle(0)
        // A local approval is decidable only while its waiting turn is alive; the set drives both the badge and the screen.
        val pendingApprovalIds by g.runtime.pendingIds.collectAsStateWithLifecycle(emptySet())
        val localDb = g.db
        // The inbox is this phone's own (notifications never leave it), so it is read from the local database even
        // when the chat on screen comes from a linked computer.
        val inboxNeeds by remember(localDb) { localDb.inbox().needsFlow(5) }.collectAsStateWithLifecycle(emptyList())
        val inboxCount by remember(localDb) { localDb.inbox().newCountFlow() }.collectAsStateWithLifecycle(0)
        val remoteStatus by (remote?.status ?: g.runtime.status).collectAsStateWithLifecycle()
        val liveCards = remote?.cards?.collectAsStateWithLifecycle()?.value
        // ONE working number for the whole app: the Home header, the agents pill and the Working list all count the same
        // card list, so the header can never say Free while helpers are listed (30 Oct 2026: "8 working" beside "Free").
        // Cards are only "working" while the computer that published them is answering: no brain, nothing at work.
        val alive = remote?.brainAlive() ?: false
        val status = if (remote != null && liveCards != null)
            remoteStatus.copy(
                working = com.past9.phoneaos.remote.LiveCards.anyWorking(liveCards, alive),
                helpers = com.past9.phoneaos.remote.LiveCards.workingCount(liveCards, alive),
            )
        else remoteStatus
        // Opening a chat from a card: a project chat goes on top of the main thread (Back always lands there), "main"
        // is the main thread itself.
        var openFromCard by remember { mutableStateOf<Pair<String, String>?>(null) }
        // New project, asked for from the project switcher on a chat title: the same sheet as on the profile, then its first chat.
        var newProject by remember { mutableStateOf(false) }
        val projectsApi = com.past9.phoneaos.ui.rememberProjectsApi()
        val newProjectScope = rememberCoroutineScope()
        if (newProject) com.past9.phoneaos.ui.NewProjectSheet(onDismiss = { newProject = false }, onCreated = { id ->
            newProject = false
            newProjectScope.launch {
                runCatching {
                    val api = projectsApi ?: return@runCatching
                    val p = api.list().firstOrNull { it.id == id } ?: return@runCatching
                    openFromCard = api.startChat(p).chat to p.name
                }
            }
        })
        val liveUi = remote?.let { r -> liveCards?.let { list -> com.past9.phoneaos.remote.LiveCardsUi(list, r::cardView, r::stopCard, r::dismissCard) { chat, name -> openFromCard = chat to name } } }
        val goals by remember(dataDb) { dataDb.tasks().goals() }.collectAsStateWithLifecycle(emptyList())
        val tasks by remember(dataDb) { dataDb.tasks().tasks() }.collectAsStateWithLifecycle(emptyList())
        val habits by remember(dataDb) { dataDb.habits().flow() }.collectAsStateWithLifecycle(emptyList())
        val habitCheckinRows by remember(dataDb) {
            // Bounded at the screen's longest window (90 days on the detail sheet), never the whole table.
            dataDb.habits().checkinsFlow(java.time.LocalDate.now().minusDays(89).toString())
        }.collectAsStateWithLifecycle(emptyList())
        val habitMarks = remember(habitCheckinRows) {
            habitCheckinRows.groupBy { it.habitId }.mapValues { (_, rows) ->
                rows.mapNotNull { row -> runCatching { java.time.LocalDate.parse(row.date) }.getOrNull()?.let { it to com.past9.phoneaos.habits.HabitMark(row.state, row.count) } }.toMap()
            }
        }
        val reminderStates by remember(dataDb) { dataDb.reminders().states() }.collectAsStateWithLifecycle(emptyList())
        // The Memory route reads keyset pages per filter; the rest of the app only needs the exact total.
        val memoryCount by remember(dataDb) { dataDb.memory().countFlow() }.collectAsStateWithLifecycle(0)
        val memoryStore = remember(dataDb) { com.past9.phoneaos.data.RoomMemoryQueryStore(dataDb.memory()) }
        // Six pinned-first pages for the Profile, plus the exact total: never the whole table.
        val memoryPreview = com.past9.phoneaos.ui.rememberLoaded(dataDb, memoryCount) { memoryStore.preview(com.past9.phoneaos.data.MemoryLimits.PREVIEW) }
        // People (issue #13): Home counts who is going quiet. The rows come from the database, the names from the one
        // repository that opens them, so Home never holds a copy in plain text either.
        val personRows by remember(g.db) { g.db.people().all() }.collectAsStateWithLifecycle(emptyList())
        var everyPerson by remember { mutableStateOf<List<com.past9.phoneaos.people.Person>>(emptyList()) }
        LaunchedEffect(personRows) { everyPerson = runCatching { g.people.people() }.getOrDefault(emptyList()) }
        val allRoutines by remember(dataDb) { dataDb.triggers().all() }.collectAsStateWithLifecycle(emptyList())
        // A card's refresh schedule is part of the card, and a wake is a one-off follow-up (see wake_list), not a routine of its own.
        val routines = allRoutines.filter { it.kind != com.past9.phoneaos.cards.CardScripts.KIND && it.kind != com.past9.phoneaos.triggers.Wakes.KIND }
        val browserLive by BrowserService.running.collectAsStateWithLifecycle()
        val nav = rememberNavController()
        LaunchedEffect(offer) {
            if (offer != null) nav.navigate("link") { launchSingleTop = true }
            else if (nav.currentBackStackEntry?.destination?.route == "link") nav.popBackStack("link", inclusive = false)
        }
        val personToOpen by com.past9.phoneaos.people.PeopleNav.open.collectAsStateWithLifecycle()
        LaunchedEffect(personToOpen) {
            val id = personToOpen ?: return@LaunchedEffect
            com.past9.phoneaos.people.PeopleNav.open.value = null
            nav.navigate("person/$id") { launchSingleTop = true }
        }
        val focusToOpen by com.past9.phoneaos.ui.screens.FocusNav.open.collectAsStateWithLifecycle()
        LaunchedEffect(focusToOpen) {
            if (!focusToOpen) return@LaunchedEffect
            com.past9.phoneaos.ui.screens.FocusNav.open.value = false
            nav.navigate(Routes.Focus) { launchSingleTop = true }
        }
        LaunchedEffect(openFromCard) {
            val (chat, name) = openFromCard ?: return@LaunchedEffect
            openFromCard = null
            if (chat == "main" || chat.isBlank()) nav.openChat()
            else nav.navigate("pchat/" + Uri.encode(chat) + "?name=" + Uri.encode(name)) {
                // One project chat on top of the main thread at a time: Back from it is the main thread.
                if (nav.currentDestination?.route?.startsWith("pchat/") == true) nav.currentBackStackEntry?.destination?.id?.let { popUpTo(it) { inclusive = true } }
                launchSingleTop = true
            }
        }
        val notifRows by g.db.notifications().recent(200).collectAsStateWithLifecycle(emptyList())
        val backEntry by nav.currentBackStackEntryAsState()
        // An observation, never a guess: null means the stack really is empty, and the shell shows its fallback.
        val route = backEntry?.destination?.route
        // Whether the graph has ever produced an entry. Before that first frame the NavHost is what mounts it; after
        // an empty stack it is the fallback that must show instead of a blank window.
        var started by remember { mutableStateOf(false) }
        if (backEntry != null) started = true
        LaunchedEffect(started, backEntry) {
            if (started && backEntry == null) android.util.Log.w("Shell", "back stack empty; showing fallback")
        }
        // Is the chat itself on screen? A finished turn reads that before it notifies (issue #15), and a chat opened
        // under a reply notification takes it away: it has been read.
        LaunchedEffect(route) {
            com.past9.phoneaos.system.ChatOnScreen.route = route
            if (route == com.past9.phoneaos.ui.ChatRoute) com.past9.phoneaos.system.AndroidPhone.clearReply(this@MainActivity)
        }
        // A call does not outlive its screen: leaving it for anything except the in-call browser ends it (#49).
        var previousRoute by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(route) {
            if (com.past9.phoneaos.ui.endsCallOnLeave(previousRoute, route)) {
                android.util.Log.i("Call", "ended by leaving the call screen")
                g.call.end()
            }
            previousRoute = route
        }
        val scope = rememberCoroutineScope()
        val ops = remember(remote) { com.past9.phoneaos.remote.DataOps(applicationContext, remote, g.scope) }
        // The main chat's message box; a project or helper chat has its own (ui/Composer.kt). Its words live on disk, not
        // in this screen. The pickers below fill the box that asked ([boxFor]), so a photo picked in a project chat goes
        // with that chat's message.
        val mainBox = remember { com.past9.phoneaos.ui.ComposerBoxes.box("main") }
        var draft by mainBox.state
        var boxFor by remember { mutableStateOf<com.past9.phoneaos.ui.ComposerBox?>(null) }
        val attachments = mainBox.attachments
        /** Where the camera button is, while the in-place camera card is open (it grows out of there). */
        var cameraOrigin by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        // Documents attached in chat: name -> (extracted text, page images)
        val docs = mainBox.docs
        val docPaths = mainBox.docPaths
        val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val reader = com.past9.phoneaos.tools.FilesPickTool(this@MainActivity)
            val box = boxFor ?: mainBox
            scope.launch { uris.forEach { u -> val name = reader.displayName(u); reader.keepCopy(u, name)?.let { box.docPaths[name] = it.path }; box.docs[name] = reader.readDocument(u) } }
        }
        var modelSheet by remember { mutableStateOf(false) }
        /** The picker is choosing the helpers' model rather than the main agent's. */
        var pickingHelper by remember { mutableStateOf(false) }
        var modelList by remember { mutableStateOf<List<com.past9.phoneaos.agent.ModelInfo>?>(null) }
        var modelErr by remember { mutableStateOf<String?>(null) }
        val onSub = settings.mode == PowerMode.SUBSCRIPTION
        fun reloadModels() {
            modelList = null; modelErr = null
            scope.launch {
                runCatching {
                    modelList = if (onSub) com.past9.phoneaos.agent.ModelCatalog.forSubscription(this@MainActivity, settings.subKind)
                    else com.past9.phoneaos.agent.ModelCatalog.forKey(this@MainActivity, settings.provider, g.settings.apiKey(settings.provider).orEmpty(), settings.baseUrl, settings.allowHttp)
                }.onFailure { modelErr = com.past9.phoneaos.agent.AgentRuntime.friendlyError(it as? Exception ?: RuntimeException(it)) }
            }
        }
        fun openModels(forHelpers: Boolean = false) {
            // Linked: the computer picks its own model.
            if (remote != null) return
            pickingHelper = forHelpers
            modelSheet = true
            reloadModels()
        }
        val linkState = remote?.state?.collectAsStateWithLifecycle()?.value
        // Linked: no model pill and no machine name in the chat; the computer picks its own model.
        val modelLabel = if (remote != null) ""
            else if (onSub) prettyModel(settings.subModel) else settings.model.substringAfterLast('/')
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
            val box = boxFor ?: mainBox
            // Through `addPhoto`, not straight into the list: the same picture picked twice (or pasted after picking)
            // is one attachment, and the import names its file by content so the two paths meet on the same path.
            scope.launch { uris.forEach { u -> importImage(u)?.let { box.addPhoto(it) } } }
        }
        var conn by remember { mutableStateOf(ConnectionsState(hasKey = settings.composioEnabled)) }
        // OAuth attempts: encrypted, bounded, pruned; polling runs only while Connections is resumed.
        val pendingStore = remember { com.past9.phoneaos.connections.PendingAuthStore({ g.settings.pendingAuthJson() }, { g.settings.setPendingAuthJson(it) }) }
        // Linked to a computer: an app being added, waiting for which of the computer's profiles it goes into.
        var pendingRemote by remember { mutableStateOf<Pair<String, List<Pair<String, String>>>?>(null) }
        val profileList by g.runtime.profiles.profiles.collectAsStateWithLifecycle()
        val accountRules by g.runtime.profiles.rules.collectAsStateWithLifecycle()
        val ps = g.runtime.profiles
        val profileActions = com.past9.phoneaos.ui.screens.AccountProfileActions(
            onCreate = { n, a, b, c -> ps.create(n, a, c).let { p -> if (b.isNotBlank()) p.copy(browser = b).also { ps.update(it) } else p } },
            onSave = { ps.update(it) },
            onDelete = { id ->
                val gone = profileList.firstOrNull { it.id == id }
                val at = profileList.indexOfFirst { it.id == id }
                ps.delete(id)
                // Reversible: put the exact profile back at its place while its id is still free.
                if (gone != null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.profile_deleted), getString(R.string.ui_undo), 10_000) {
                    if (!ps.restore(gone, at)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict))
                }
            },
            onMember = { pid, a, on -> ps.setMember(pid, a, on) }, onRules = { id, r -> ps.setRules(id, r) },
            onDuplicate = { id, suffix -> ps.duplicate(id, suffix) },
            onExport = { uri, finish -> scope.launch {
                val known = conn.connected.map { c -> com.past9.phoneaos.data.AccountRef(c.id, c.toolkit, c.label) }
                val n: Int = runCatching {
                    this@MainActivity.contentResolver.openOutputStream(uri)!!.use { com.past9.phoneaos.data.ProfileTransfer.export(ps.profiles.value, known, it) }
                    ps.profiles.value.size
                }.getOrDefault(-1)
                finish(n)
            } },
            onImport = { uri, suffix, finish -> scope.launch {
                val known = conn.connected.map { c -> com.past9.phoneaos.data.AccountRef(c.id, c.toolkit, c.label) }
                // Validated whole before one commit; a malformed or oversized file changes nothing.
                val outcome = runCatching {
                    this@MainActivity.contentResolver.openInputStream(uri)!!.use { com.past9.phoneaos.data.ProfileTransfer.read("profiles.json", it) }
                }.fold({ ps.importProfiles(it, known, suffix) }, { e ->
                    com.past9.phoneaos.data.ProfileImportOutcome.Rejected((e as? com.past9.phoneaos.data.ProfileTransferException)?.error ?: com.past9.phoneaos.data.ProfileTransferError.Malformed)
                })
                finish(outcome)
            } })
        /** An account that was just connected (here or by a helper): ask which profiles it belongs to. */
        var justConnected by remember { mutableStateOf<com.past9.phoneaos.data.AccountRef?>(null) }
        LaunchedEffect(Unit) {
            com.past9.phoneaos.system.UiBus.addToProfile.collect { a -> com.past9.phoneaos.system.UiBus.addToProfile.resetReplayCache(); justConnected = a }
        }
        val sub = remember(settings.subKind) { g.subRuntime() }
        val speaker = remember { Speaker(this) }

        // The agent wants a page (e.g. an app sign-in) shown in the built-in browser.
        LaunchedEffect(Unit) {
            com.past9.phoneaos.system.UiBus.openInBrowser.collect { req ->
                com.past9.phoneaos.system.UiBus.openInBrowser.resetReplayCache()
                runCatching { BrowserService.await(this@MainActivity, "main", req.profile ?: settings.browserProfiles.first()).goto(req.url) }
                nav.navigate("browser") { launchSingleTop = true }
            }
        }
        // B-G7: after any foreground turn ends, recompute the idle compaction timer for the latest user message.
        val mainStatusNow by g.runtime.status.collectAsStateWithLifecycle()
        var wasWorking by remember { mutableStateOf(mainStatusNow.working) }
        LaunchedEffect(mainStatusNow.working) {
            if (wasWorking && !mainStatusNow.working) scheduleIdleCompaction()
            wasWorking = mainStatusNow.working
        }
        // First open of a new day: straight to the morning screen the night shift wrote.
        val morningNow by com.past9.phoneaos.triggers.Overnight.morning.collectAsStateWithLifecycle()
        val brief by com.past9.phoneaos.triggers.Overnight.brief.collectAsStateWithLifecycle()
        val preparingBrief by com.past9.phoneaos.triggers.Overnight.working.collectAsStateWithLifecycle()
        LaunchedEffect(morningNow) { if (morningNow && com.past9.phoneaos.ui.shouldAutoOpenChat(route, com.past9.phoneaos.system.ChatOnScreen.resumed)) nav.openChat() }
        val speakingNow by g.speaking.collectAsStateWithLifecycle()
        val incomingNow by incoming.collectAsStateWithLifecycle()
        LaunchedEffect(incomingNow) {
            val (text, open) = incomingNow
            if (text != null) { draft = com.past9.phoneaos.voice.Words.join(draft, text); nav.openChat() }
            // An unknown screen name (from a shortcut, an adb call or another app) is named and ignored, never a crash.
            if (open != null) {
                val dest = com.past9.phoneaos.ui.parseOpen(open)
                if (dest == null) {
                    android.util.Log.i("Open", "unknown open=$open")
                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.open_unknown, open))
                } else nav.navigate(dest) { launchSingleTop = true }
            }
            if (text != null || open != null) incoming.value = null to null
        }
        // The background screen's sheets (peek, setup, recordings): slide-up, drawn once here.
        com.past9.phoneaos.ui.screens.ScreenSheetsHost(settings.agentName.ifBlank { getString(R.string.svc_your_agent) })
        // Agent voice notes play by themselves from the app's own scope (Graph.watchVoiceNotes), in front or not.

        // Start CameraX early (no camera is opened, no permission is asked) so the camera card opens fast.
        LaunchedEffect(route) { if (route == "chat") com.past9.phoneaos.camera.CameraWarm.warm(this@MainActivity) }
        val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { nav.navigate("call") { launchSingleTop = true } } // refused: the call screen says why and offers to ask again
        // The call button always shows. When this phone can't place the call, a tap says why instead of hiding it.
        var callWhy by remember { mutableStateOf<String?>(null) }
        fun startCall() { g.call.unavailableReason(remote != null)?.let { callWhy = it; return }
            com.past9.phoneaos.voice.MicAsk.asked = true
            if (androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) nav.navigate("call") else micPerm.launch(Manifest.permission.RECORD_AUDIO) }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { conn = conn.copy(notificationsAllowed = it) }
        // The agent asked for a permission mid-task: show Android's prompt and hand the answer back.
        val permReq by com.past9.phoneaos.system.PermissionBroker.pending.collectAsStateWithLifecycle()
        var activeReq by remember { mutableStateOf<com.past9.phoneaos.system.PermissionBroker.Request?>(null) }
        val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            activeReq?.let { com.past9.phoneaos.system.PermissionBroker.answer(it, res.values.any { v -> v }) }; activeReq = null
        }
        val fileReq by com.past9.phoneaos.tools.FilePickBroker.pending.collectAsStateWithLifecycle()
        var activeFile by remember { mutableStateOf<com.past9.phoneaos.tools.FilePickBroker.Request?>(null) }
        val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            activeFile?.let { com.past9.phoneaos.tools.FilePickBroker.answer(it, uris) }; activeFile = null
        }
        LaunchedEffect(fileReq) { fileReq?.let { if (activeFile == null) { activeFile = it; filePicker.launch(it.mimeTypes) } } }
        LaunchedEffect(permReq) { permReq?.let { if (activeReq == null) { activeReq = it; permLauncher.launch(it.permissions) } } }
        // Dictation: the phone's own speech recogniser (the keyboard's and the assistant's, Google's on most phones), live
        // into the message box in the phone's language. Only a phone with no recogniser at all uses the Gemini
        // transcription stream instead (with a Gemini key), and the person is told so.
        var dictation by remember { mutableStateOf<com.past9.phoneaos.voice.Dictating?>(null) }
        var dictating by remember { mutableStateOf(false) }
        /** The message box the mic is writing into. */
        var dictBox by remember { mutableStateOf<com.past9.phoneaos.ui.ComposerBox?>(null) }
        // The app's own long dictation (voice/DictationHub) lives outside this activity: leaving the app for good stops it
        // (its words still land), a rotation does not.
        DisposableEffect(Unit) { onDispose { dictation?.cancel(); if (!isChangingConfigurations) com.past9.phoneaos.voice.DictationHub.stop() } }
        val hubUi by com.past9.phoneaos.voice.DictationHub.ui.collectAsStateWithLifecycle()
        // A dictation the last run of the app was cut off in: its audio and words are safe, say where.
        LaunchedEffect(Unit) { if (com.past9.phoneaos.voice.DictationHub.takeInterrupted()) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.main_dictation_cut_off)) }
        // Storage ceiling and a full take queue happen while talking: one localized line each, never a blocked Send.
        LaunchedEffect(Unit) {
            com.past9.phoneaos.voice.DictationHub.events.collect { e ->
                com.past9.phoneaos.ui.AppNotice.say(getString(when (e) {
                    com.past9.phoneaos.voice.DictationHubEvent.StorageFull -> R.string.rec_storage_stop
                    com.past9.phoneaos.voice.DictationHubEvent.TakeQueueFull -> R.string.rec_queue_full
                }))
            }
        }
        // A dictation that needs room says exactly what would be deleted, and deletes nothing until confirmed.
        var dictCleanup by remember { mutableStateOf<com.past9.phoneaos.voice.RecordingCleanupPlan?>(null) }
        // The microphone refusal: one sheet for a first Try again and for the permanent Open Settings route.
        var micSheet by remember { mutableStateOf(false) }
        var micPermanent by remember { mutableStateOf(false) }
        val hubActive = hubUi?.view?.ended == false
        // The screen stays on while he dictates (the mic service also keeps it going if he locks the phone).
        LaunchedEffect(hubActive) {
            if (hubActive) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        fun say(text: String) = com.past9.phoneaos.ui.AppNotice.say(text)
        fun online(): Boolean = runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
        fun startDictation() {
            g.stopSpeaking()
            val box = dictBox ?: mainBox
            // Only ever adds: a shorter result is ignored, and what he typed or sent since is left alone (voice/Words.kt).
            val writer = com.past9.phoneaos.voice.BoxWriter(box.draft) { android.util.Log.i("AosDictation", it) }
            fun write(t: String, final: Boolean = false) { writer.next(box.draft, t, final)?.let { box.draft = it } }
            val done: (String?) -> Unit = { err -> runOnUiThread { dictating = false; dictation = null; if (err != null) say(err) } }
            // Since 0.15.17 the app records the mic itself, saves it as it goes, and only his tap ends it: the phone's
            // recogniser is fed from that audio, and whatever it drops (mobile data, silence) is written down from the
            // saved audio (voice/DictationEngine.kt). The older paths below are for phones that can do neither.
            if (com.past9.phoneaos.voice.DictationHub.supported(this@MainActivity)) {
                val owner: Any = if (box === mainBox) "main" else box
                when (val started = com.past9.phoneaos.voice.DictationHub.start(this@MainActivity, owner, box.key) { t, final -> write(t, final) }) {
                    com.past9.phoneaos.voice.DictationStart.Started -> return
                    is com.past9.phoneaos.voice.DictationStart.NeedsCleanup -> { dictBox = box; dictCleanup = started.plan; return }
                    is com.past9.phoneaos.voice.DictationStart.Blocked -> {
                        say(getString(when (started.reason) {
                            com.past9.phoneaos.voice.RecordingStorageBlock.PROTECTED_AUDIO -> R.string.rec_blocked_protected
                            com.past9.phoneaos.voice.RecordingStorageBlock.NOTE_COUNT -> R.string.rec_blocked_notes
                            com.past9.phoneaos.voice.RecordingStorageBlock.AUDIO_BYTES -> R.string.rec_blocked_bytes
                            com.past9.phoneaos.voice.RecordingStorageBlock.AUDIO_COUNT -> R.string.rec_blocked_audio
                        }))
                        return
                    }
                    is com.past9.phoneaos.voice.DictationStart.Failed -> { say(started.reason); return }
                }
            }
            if (com.past9.phoneaos.voice.SystemDictation.available(this@MainActivity)) {
                val d = com.past9.phoneaos.voice.SystemDictation(this@MainActivity, onText = { t -> runOnUiThread { write(t) } }, onEnd = done)
                dictation = d; dictating = true; d.start(); return
            }
            val key = g.settings.voiceKey("gemini")
            if (key == null || !online()) { say(getString(R.string.main_no_recogniser)); return }
            say(getString(R.string.main_no_recogniser_gemini))
            val vocab = listOf(settings.agentName, settings.userName).filter { it.isNotBlank() && it != "Your agent" }
            val d = com.past9.phoneaos.voice.Dictation(key, vocab, onText = { t -> runOnUiThread { write(t) } }, onEnd = done)
            dictation = d; dictating = true; d.start()
        }
        val dictPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startDictation() else {
                // The draft and any call stay exactly as they were; only the way back is offered.
                val rationale = runCatching { androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(this@MainActivity, Manifest.permission.RECORD_AUDIO) }.getOrDefault(true)
                micPermanent = com.past9.phoneaos.voice.micRecovery(granted = false, asked = true, rationale = rationale) == com.past9.phoneaos.voice.MicRecoveryAction.SETTINGS
                micSheet = true
            }
        }
        fun toggleMic(box: com.past9.phoneaos.ui.ComposerBox = mainBox) {
            if (com.past9.phoneaos.voice.DictationHub.active) { com.past9.phoneaos.voice.DictationHub.stop(); return }
            val d = dictation
            if (d != null) { d.finish(); return }
            // A dictation that kept unsent audio: a new one starts fresh (that audio stays on the phone).
            com.past9.phoneaos.voice.DictationHub.dismiss()
            dictBox = box
            com.past9.phoneaos.voice.MicAsk.asked = true
            if (androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) startDictation()
            else dictPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
        val composerTools = remember {
            object : com.past9.phoneaos.ui.ComposerTools {
                override fun pickPhotos(box: com.past9.phoneaos.ui.ComposerBox) { boxFor = box; picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                override fun pickDocs(box: com.past9.phoneaos.ui.ComposerBox) { boxFor = box; docPicker.launch(arrayOf("*/*")) }
                override fun camera(box: com.past9.phoneaos.ui.ComposerBox, origin: androidx.compose.ui.geometry.Rect) { boxFor = box; cameraOrigin = origin }
                override fun mic(box: com.past9.phoneaos.ui.ComposerBox) = toggleMic(box)
                override fun listening(box: com.past9.phoneaos.ui.ComposerBox): Boolean =
                    (dictating && (dictBox ?: mainBox) === box) || (hubUi?.view?.ended == false && hubUi?.owner == (if (box === mainBox) "main" else box))
                override fun recordings(box: com.past9.phoneaos.ui.ComposerBox) { nav.navigate("recordings?box=" + Uri.encode(box.key)) }
                override fun pasteImage(box: com.past9.phoneaos.ui.ComposerBox, uri: Uri) {
                    // The clipboard's read grant ends with it, so the bytes become a file of ours right away.
                    scope.launch {
                        val path = runCatching { importImage(uri) }
                            .onFailure { android.util.Log.w("Clipboard", "unreadable image") }
                            .getOrNull()
                        if (path == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.composer_paste_failed)) else box.addPhoto(path)
                    }
                }
                override fun instantTake(box: com.past9.phoneaos.ui.ComposerBox): String? =
                    com.past9.phoneaos.voice.DictationHub.handOff(if (box === mainBox) "main" else box, box.draft)
            }
        }
        fun refreshConnections() = scope.launch {
            // Linked to a computer: its connected apps are the phone's apps. Read when this screen opens, small, and no key is asked for.
            val linked = com.past9.phoneaos.remote.RemoteHub.session.value
            if (linked != null) {
                conn = conn.copy(remote = true, hasKey = true, loading = true, error = null, notificationsAllowed = notificationsAllowed())
                try { val (c, t) = linked.connectedApps(); conn = conn.copy(connected = c, toolkits = t, loading = false) }
                catch (e: Exception) { conn = conn.copy(loading = false, error = getString(R.string.main_computer_apps_failed, e.message)) }
                // His machines and the computer's learned apps: small lists, read when the screen opens.
                runCatching { linked.meshDevices() }.onSuccess { conn = conn.copy(devices = it) }
                runCatching { linked.learnedApps() }.onSuccess { conn = conn.copy(learned = it) }
                runCatching { linked.computerProfiles() }.onSuccess { conn = conn.copy(remoteProfiles = it) }
                return@launch
            }
            val has = g.settings.composioKey() != null
            conn = conn.copy(remote = false, hasKey = has, loading = has, error = null, notificationsAllowed = notificationsAllowed(), pendingAuth = pendingStore.all())
            if (!has) return@launch
            val ck = g.settings.composioKey()?.trim()
            if (ck != null && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) {
                // Composio Connect can't list its catalogue: show the popular apps (plus anything found by search) and ask for their status.
                val cc = com.past9.phoneaos.tools.ComposioConnect
                // The app tools may never have loaded in this process: opening Connections loads them too.
                cc.ensureLoaded(ck)
                // Plus the account's own apps and anything connected beyond the popular list, as Composio's replies showed them.
                val catalog = com.past9.phoneaos.tools.AppCatalog
                val apps = (catalog.popular + catalog.known(g.settings.composioApps()) + conn.toolkits).distinctBy { it.slug }
                conn = conn.copy(consumer = true, toolkits = apps)
                // Every account, ACTIVE or not: a pending or failed sign-in is shown truthfully, not dropped.
                fun rows(st: Map<String, List<com.past9.phoneaos.tools.ComposioConnect.Account>>) = st.values.flatten().distinctBy { it.id }
                    .map { a -> com.past9.phoneaos.tools.Connection(a.id, a.slug, a.status, a.label.ifBlank { a.slug }) }
                try {
                    val st = cc.accounts(ck, apps.map { it.slug })
                    // A reconnected app has a new account id: profiles move onto it.
                    st.forEach { (slug, accs) -> g.runtime.profiles.followReconnected(slug, accs.filter { it.status == "ACTIVE" }.map { com.past9.phoneaos.data.AccountRef(it.id, slug, it.label.ifBlank { com.past9.phoneaos.tools.AppCatalog.name(slug) }) }) }
                    // One row per signed-in account: four Gmails show as four lines, each with its email.
                    conn = conn.copy(loading = false, connected = rows(st), pendingAuth = pendingStore.all())
                    // A started-but-unfinished sign-in is just an expired link here: the app stays in the list with Connect.
                } catch (e: Exception) { conn = conn.copy(loading = false, error = getString(R.string.main_composio_unreachable, e.message)) }
                // Then look for apps made for this account (they're in no catalogue) and add any new ones with their accounts.
                runCatching {
                    cc.discoverOwnApps(ck)
                    val found = catalog.known(g.settings.composioApps()).filter { t -> conn.toolkits.none { it.slug == t.slug } }
                    if (found.isNotEmpty()) conn = conn.copy(toolkits = conn.toolkits + found, connected = conn.connected + rows(cc.accounts(ck, found.map { it.slug })))
                }
                return@launch
            }
            try {
                val c = g.runtime.composio.connections(); conn = conn.copy(connected = c)
                val t = g.runtime.composio.toolkits(); conn = conn.copy(toolkits = t, loading = false)
            } catch (e: Exception) { conn = conn.copy(loading = false, error = getString(R.string.main_composio_unreachable, e.message)) }
        }
        val drawer = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
        // One navigation entry point for the sidebar: the chat stays underneath, every screen keeps its state, and a
        // tap on the route you are already on only closes the drawer.
        fun go(r: String) { nav.goShell(r, route) }
        val cards by g.cards.cards.collectAsStateWithLifecycle()
        val miniApps by com.past9.phoneaos.miniapps.MiniAppsHub.apps.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.collect { id -> if (id != null) { nav.navigate("miniapp/$id") { launchSingleTop = true }; com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.value = null } } }
        // The watcher only proposes; the morning summary only reads the plan the user applied.
        LaunchedEffect(Unit) {
            com.past9.phoneaos.triggers.Replanner.install(applicationContext)
            com.past9.phoneaos.triggers.MorningSummary.sync(applicationContext)
            // Opening the app is the one moment the watcher can look at today's plan without waiting for its
            // half-hour tick; it still only posts the offer, never writes.
            runCatching { com.past9.phoneaos.triggers.Replanner.check(applicationContext) }
        }
        var openCard by remember { mutableStateOf<String?>(null) }
        // One capture request, however it arrived: Home, a widget, a launcher shortcut, or dictation.
        val captureAsk by com.past9.phoneaos.capture.CaptureNav.asks.collectAsStateWithLifecycle()
        // The capture sheet's mic: the phone's own recogniser, one request, never the model.
        val captureDictation = remember { arrayOfNulls<com.past9.phoneaos.voice.SystemDictation>(1) }
        val captureMicPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        val captureContext = androidx.compose.ui.platform.LocalContext.current
        val captureDictate: ((String) -> Unit) -> Unit = { receive ->
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(captureContext, Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                captureMicPerm.launch(Manifest.permission.RECORD_AUDIO)
            } else if (captureDictation[0] == null && com.past9.phoneaos.voice.SystemDictation.available(captureContext)) {
                val spoken = StringBuilder()
                captureDictation[0] = com.past9.phoneaos.voice.SystemDictation(
                    captureContext,
                    onText = { t -> spoken.setLength(0); spoken.append(t) },
                    onEnd = { error ->
                        captureDictation[0] = null
                        if (error != null) com.past9.phoneaos.ui.AppNotice.say(error)
                        else if (spoken.isNotBlank()) receive(spoken.toString())
                    },
                    oneShot = true,
                ).also { it.start() }
            }
        }
        // A new conversation started here or from Settings: its undo is an in-memory snapshot, and a paired phone
        // asks first because the chat being cleared is the computer's.
        var askNewChat by remember { mutableStateOf(false) }
        var newChatSheet by remember { mutableStateOf(false) }
        val profileProjects = rememberProfileProjects()
        val needStore = com.past9.phoneaos.ui.rememberLoaded(Unit) { NeedStore.of(applicationContext) }
        // A failed calendar read is retried in place: bumping this restarts the minute loop instead of waiting it out.
        var commitmentRetry by remember { mutableIntStateOf(0) }
        val nextCommitment = nextCommitmentCard(commitmentRetry)
        var planReload by remember { mutableStateOf(0) }
        // An apply that happens outside this composition (the replan notice, the watcher) still has to move the card.
        val planChange by com.past9.phoneaos.plan.PlanSignals.changes.collectAsStateWithLifecycle()
        // One state machine, never a boolean: loading, a day to apply, a failure with Retry, or why not here (D2).
        var planState by androidx.compose.runtime.saveable.rememberSaveable(
            stateSaver = com.past9.phoneaos.ui.cards.PlanSheetStateSaver,
        ) { mutableStateOf<com.past9.phoneaos.ui.cards.PlanSheetState>(com.past9.phoneaos.ui.cards.PlanSheetState.Closed) }
        // Which day the plan sheet is planning: the calendar opens it on the day he tapped, everything else on today.
        // Saved as an epoch day: a rotation between "Plan this day" and Retry must not fall back to today.
        var planEpochDay by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(java.time.LocalDate.now().toEpochDay()) }
        fun planDay(): java.time.LocalDate = java.time.LocalDate.ofEpochDay(planEpochDay)
        // A linked computer owns the day: a local plan would diverge from it, so planning is not offered (H4).
        val linkedNow = com.past9.phoneaos.remote.RemoteHub.link.collectAsStateWithLifecycle().value?.on == true
        val planBlocks = com.past9.phoneaos.ui.rememberLoaded(planReload, planChange) {
            val row = runCatching { g.db.plans().plan(java.time.LocalDate.now().toString()) }.getOrNull()
            row?.let { com.past9.phoneaos.tools.PlanTools.decode(it.json) } ?: emptyList()
        } ?: emptyList()
        var refreshingCard by remember { mutableStateOf<String?>(null) }
        val needsYouDay = remember { java.time.LocalDate.now().toString() }
        val needsYouFlow = remember(needsYouDay) { g.db.needsYou().flowForDay(needsYouDay) }
        val needsYouRows by needsYouFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val needsYouVisible = com.past9.phoneaos.agent.NeedsYouStore.visible(needsYouRows, System.currentTimeMillis())
        // Lazy audit when Home opens (at most every 30 minutes); quiet hours defer it without touching rows.
        LaunchedEffect(route) {
            if (route == "home") {
                val now = System.currentTimeMillis()
                val last = g.settings.extra("needs_you_audited_at")?.toLongOrNull() ?: 0L
                if (now - last > 30 * 60_000L) {
                    g.settings.setExtra("needs_you_audited_at", now.toString())
                    scope.launch {
                        runCatching {
                            val quiet = com.past9.phoneaos.triggers.Wakes.state(applicationContext).hours.isQuiet(java.time.ZonedDateTime.now())
                            com.past9.phoneaos.agent.NeedsYouAudit.auditFor(applicationContext, g.db, g.settings, g.runtime, needsYouDay, now, quiet)
                        }
                    }
                }
            }
        }
        val serverGuardian = com.past9.phoneaos.ui.rememberLoaded(route == "home") {
            com.past9.phoneaos.ui.screens.GuardianServer.load(g.settings)
        }
        val home = HomeState(settings.agentName, settings.userName, status, items, goals, tasks, routines,
            notifRows.count { it.postedAt > System.currentTimeMillis() - 86_400_000L }, settings.notifApps.size, browserLive, cards = cards.filter { it.pinned }, miniApps = miniApps,
            people = everyPerson, inbox = inboxNeeds, nextCommitment = nextCommitment.card, commitmentFailed = nextCommitment.failed,
            commitmentLoading = !nextCommitment.loaded, timeline = planBlocks,
            habits = habits, habitMarks = habitMarks,
            quiet = com.past9.phoneaos.triggers.Wakes.state(applicationContext),
            focusNextOnly = g.settings.focusNextOnly(), needsYou = needsYouVisible,
            guardianLocal = com.past9.phoneaos.guardian.LocalGuardian(g.settings).list(),
            guardianSubscriptions = serverGuardian?.subscriptions.orEmpty(),
            guardianObligations = serverGuardian?.obligations.orEmpty())
        fun loadPlan(useCalendar: Boolean) {
            planState = com.past9.phoneaos.ui.cards.PlanSheetState.Loading
            scope.launch {
                val outcome = runCatching {
                    com.past9.phoneaos.tools.PlanTools(applicationContext, dataDb).preview(date = planDay(), useCalendar = useCalendar)
                }.fold(
                    { preview -> com.past9.phoneaos.ui.cards.PlanSheetState.Ready(preview) },
                    { e -> com.past9.phoneaos.ui.cards.PlanSheetState.Failed(e.message ?: getString(R.string.plan_failed_line)) },
                )
                // A sheet dismissed while the preview was loading must not pop back open when it lands.
                if (planState is com.past9.phoneaos.ui.cards.PlanSheetState.Loading) planState = outcome
            }
        }
        fun openPlan(date: java.time.LocalDate = java.time.LocalDate.now()) {
            // The plan is for a day, not for "today": the calendar asks for the day he tapped. Every other entry point
            // says "today" explicitly, so a plan asked for next Tuesday never leaks into the Home and Tasks buttons.
            planEpochDay = date.toEpochDay()
            if (linkedNow) {
                planState = com.past9.phoneaos.ui.cards.PlanSheetState.Unavailable(linked = true)
                return
            }
            loadPlan(useCalendar = true)
        }
        fun applyPlan(preview: com.past9.phoneaos.plan.PlanPreview) {
            // The preview carries the day it was made for: applying it can never land on a day the sheet was not
            // showing, even if another entry point moved `planDate` while this preview was loading.
            val date = preview.date
            scope.launch {
                runCatching {
                    com.past9.phoneaos.tools.PlanTools(applicationContext, dataDb)
                        .apply(com.past9.phoneaos.plan.Proposal(preview.blocks, preview.notFit), date)
                }.onSuccess { receipt ->
                    planReload++
                    planState = com.past9.phoneaos.ui.cards.PlanSheetState.Closed
                    // The receipt says what changed; the undo puts exactly those rows back, and only while they still match.
                    com.past9.phoneaos.ui.AppNotice.say(
                        getString(R.string.plan_applied_rows, receipt.scheduled, receipt.cleared),
                        getString(R.string.ui_undo), 10_000,
                    ) {
                        scope.launch {
                            val undone = runCatching { com.past9.phoneaos.tools.PlanTools(applicationContext, dataDb).undo() }.getOrNull()
                            planReload++
                            when {
                                undone == null || !undone.found -> com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict))
                                undone.conflicts > 0 -> com.past9.phoneaos.ui.AppNotice.say(getString(R.string.plan_undo_conflict, undone.conflicts))
                            }
                        }
                    }
                }.onFailure { planState = com.past9.phoneaos.ui.cards.PlanSheetState.Failed(it.message ?: getString(R.string.plan_failed_line)) }
            }
        }
        // A sheet restored mid-load (rotation during the preview) restarts that load exactly once.
        com.past9.phoneaos.ui.cards.RestartRestoredPlanLoad(planState) { loadPlan(useCalendar = true) }
        // Nothing floats over the content: the sidebar is the way around, so a list only needs a breath below its last
        // row. Pages built on SubScreen already get the system inset from their scaffold; Home draws to the screen
        // edge, and a screen with a FAB passes the inset down too, because the button's padding is what lifts it off a
        // three-button bar (48dp).
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listPad = 24.dp
        val navToday = java.time.LocalDate.now()
        val dueHabits = habits.filter { it.active && com.past9.phoneaos.habits.HabitPlan.applies(it, navToday) }
        val habitsDone = dueHabits.count { com.past9.phoneaos.habits.HabitPlan.reached(it, habitMarks[it.id]?.get(navToday)) }
        val counts = com.past9.phoneaos.ui.NavCounts(
            tasks = tasks.count { it.owner == "user" && it.status != "done" },
            memories = memoryCount,
            routines = routines.count { it.enabled },
            apps = conn.connected.size,
            habits = habitsDone,
            habitsTarget = dueHabits.size,
            approvals = com.past9.phoneaos.ui.screens.Approvals.views(items, pendingApprovalIds).count { !it.expired },
            inbox = inboxCount,
        )
        // The one completion path: a write through DataOps (so a linked computer sees it too), and an undo that puts
        // the exact previous row back.
        fun setStatus(t: TaskRow, status: String) {
            val before = t
            // The exact row this write produces: the undo may only fire while the stored row still equals it.
            val mutated = t.copy(status = status, updatedAt = System.currentTimeMillis())
            // A repeating task advances the series: the occurrence stays done and the next one opens beside it, both in
            // one transaction, with an undo that deletes exactly the row this completion inserted.
            val repeating = com.past9.phoneaos.tasks.RepeatRule.parse(before.repeatRule) != com.past9.phoneaos.tasks.RepeatRule.None
            val plan = if (status == "done" && before.status != "done" && repeating) {
                com.past9.phoneaos.tasks.planCompletion(before, mutated.updatedAt, java.time.ZoneId.systemDefault())
            } else null
            if (plan != null) {
                ops.completeTask(plan) { com.past9.phoneaos.ui.AppNotice.say(getString(R.string.tasks_next_failed)) }
                // The rule is there but no next date could be computed (a due date too far back for the step cap).
                if (plan.next == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.tasks_next_failed))
                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.tasks_done), getString(R.string.ui_undo)) {
                    scope.launch {
                        val rows = runCatching { dataDb.tasks().allTasks() }.getOrNull().orEmpty()
                        val current = runCatching { dataDb.tasks().task(before.id) }.getOrNull()
                        // Only while the stored occurrence is still the one this tap produced: an agent edit in between
                        // keeps its newer state instead of being silently reverted.
                        if (current == plan.done) {
                            ops.undoCompletion(plan, com.past9.phoneaos.tasks.findInserted(plan, rows)?.id) {
                                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.memory_failed))
                            }
                        }
                    }
                }
                return
            }
            runCatching { ops.updateTask(mutated) }
                .onFailure { com.past9.phoneaos.ui.AppNotice.say(getString(R.string.memory_failed)) }
                .onSuccess {
                    if (status != "done") return@onSuccess
                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.tasks_done), getString(R.string.ui_undo)) {
                        // The undo puts the captured row back only while nothing else moved it: a task the agent changed in
                        // between keeps the newer state instead of being silently reverted.
                        scope.launch {
                            val now = runCatching { dataDb.tasks().task(before.id) }.getOrNull()
                            com.past9.phoneaos.ui.undoCompletion(before, mutated, now)?.let { runCatching { ops.updateTask(it) } }
                        }
                    }
                }
        }
        /** One way to start fresh, from the profile, the chat overflow and Settings. */
        fun startNewChat() {
            scope.launch {
                val snap = g.runtime.newConversation()
                if (snap == null) { askNewChat = true; return@launch }
                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_new_conversation), getString(R.string.ui_undo), 10_000) {
                    scope.launch {
                        // A restore that cannot put every row back must not crash the app or leave a half chat.
                        runCatching { g.runtime.restoreConversation(snap) }
                            .onFailure { com.past9.phoneaos.ui.AppNotice.say(getString(R.string.memory_failed)) }
                    }
                }
                nav.openChat()
            }
        }
        val profileChatActions = ProfileActions(onBack = { nav.popBackStack() }, onChat = { nav.openChat() },
            onMemory = { nav.navigate("memory") }, onOpenMemory = { id -> nav.navigate("page/$id") }, onRoutines = { go("routines") }, onStyle = { nav.navigate("style") }, onGoals = { go("tasks") },
            onProjectChat = { chat, name -> nav.navigate("pchat/" + Uri.encode(chat) + "?name=" + Uri.encode(name)) },
            onNewMainChat = { startNewChat() })

        com.past9.phoneaos.ui.AppShell(
            agentName = settings.agentName, counts = counts, current = route, onGo = ::go, drawer = drawer,
        ) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
        // Linked: no bar at all while something answers (failover is silent); a bar only when nothing can.
        remote?.let { com.past9.phoneaos.remote.RemoteTroubleBar(it, onDevices = { nav.navigate("linked") { launchSingleTop = true } }) }
        callWhy?.let { why ->
            com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.Call, getString(R.string.main_calls), getString(R.string.main_calls_need_key), why,
                confirm = getString(R.string.main_open_settings), onConfirm = { callWhy = null; nav.navigate("settings") { launchSingleTop = true } }, onDismiss = { callWhy = null })
        }
        // Before a dictation when the phone is at a recording cap: the exact files, then the person's OK.
        dictCleanup?.let { plan ->
            com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.Delete, getString(R.string.rec_cleanup_eyebrow),
                getString(R.string.rec_cleanup_title),
                getString(R.string.rec_cleanup_line, plan.audioOnlyCount, plan.recordingCount),
                confirm = getString(R.string.rec_cleanup_confirm), destructive = true,
                onConfirm = {
                    val target = dictCleanup ?: return@ConfirmSheet
                    dictCleanup = null
                    scope.launch {
                        val cleaned = runCatching { com.past9.phoneaos.voice.Dictations.of(this@MainActivity).applyCleanup(target) }
                        if (cleaned.isFailure) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.rec_cleanup_failed))
                        else startDictation()
                    }
                },
                onDismiss = { dictCleanup = null })
        }
        if (micSheet) com.past9.phoneaos.voice.MicRecoverySheet(
            permanent = micPermanent,
            onTryAgain = { micSheet = false; dictPerm.launch(Manifest.permission.RECORD_AUDIO) },
            onDismiss = { micSheet = false })
        if (askNewChat) com.past9.phoneaos.ui.ConfirmSheet(androidx.compose.material.icons.Icons.Rounded.AddComment,
            getString(R.string.proj_new_chat), getString(R.string.settings_clear_chat), getString(R.string.settings_clear_chat_sub),
            confirm = getString(R.string.proj_new_chat),
            onConfirm = { askNewChat = false; g.runtime.clearConversation(); nav.openChat() },
            onDismiss = { askNewChat = false })
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxWidth().weight(1f)
            .then(if (linkState?.let { com.past9.phoneaos.remote.RemoteTrouble.shows(it) } == true) androidx.compose.ui.Modifier.consumeWindowInsets(WindowInsets.statusBars) else androidx.compose.ui.Modifier)) {
            androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalComposerTools provides composerTools,
                com.past9.phoneaos.ui.LocalNewProject provides (if (projectsApi != null) ({ newProject = true }) else null)) {
            captureAsk?.let { ask ->
                com.past9.phoneaos.ui.screens.AddTaskSheet(
                    initial = com.past9.phoneaos.ui.TaskDraft(
                        title = ask.text,
                        dueAt = ask.dueAt,
                        reminder = com.past9.phoneaos.triggers.ReminderEscalation.OFF,
                    ),
                    onDismiss = { com.past9.phoneaos.capture.CaptureNav.take() },
                    onDictate = captureDictate,
                    onAsk = { prompt ->
                        com.past9.phoneaos.capture.CaptureNav.take()
                        g.runtime.send(prompt)
                        nav.openChat()
                    },
                    onAdd = { row ->
                        val title = row.title.trim()
                        val duplicate = tasks.any {
                            it.owner == "user" && it.status != "done" &&
                                it.title.trim().equals(title, ignoreCase = true) && it.dueAt == row.dueAt
                        }
                        if (duplicate) {
                            com.past9.phoneaos.ui.AppNotice.say(getString(R.string.capture_duplicate))
                        } else {
                            com.past9.phoneaos.capture.CaptureNav.take()
                            ops.insertTask(row.copy(reminder = "none", source = "capture"))
                        }
                    },
                )
            }
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
            NavHost(nav, startDestination = com.past9.phoneaos.ui.ChatRoute) {
                composable("home") {
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                        HomeScreen(home, HomeActions(
                            onProfile = { nav.navigate("profile") }, onChat = { nav.openChat() },
                            onAnswer = { id, o -> g.runtime.answer(id, o) },
                            onQuestionSubmit = questionSubmit,
                            onToggleTask = { t -> setStatus(t, if (t.status == "done") "todo" else "done") },
                            onTasks = { go(Routes.Tasks) },
                            // The strip names a goal, so it opens that goal: the agent tab, scoped to it.
                            onGoal = { goal -> TaskFocus.openGoal(goal.id); nav.navigate(Routes.Tasks) { launchSingleTop = true } },
                            onRoutines = { go("routines") },
                            onCapture = { com.past9.phoneaos.capture.CaptureNav.ask() },
                            onSettings = { nav.navigate("settings") }, onCall = { startCall() }, onBrowser = { nav.navigate("browser") }, onNotifications = { nav.navigate("notifications") },
                            onCard = { openCard = it.id },
                            onPeople = { nav.navigate("people") { launchSingleTop = true } }, onPerson = { p -> nav.navigate("person/${p.id}") { launchSingleTop = true } },
                            onMiniApp = { nav.navigate("miniapp/$it") }, onMiniApps = { nav.navigate("miniapps") },
                            onNeed = { t -> when (t) {
                                is NeedTarget.ChatAt -> { ChatFocus.id.value = t.itemId; nav.openChat() }
                                is NeedTarget.ProjectChat -> openFromCard = t.chat to getString(R.string.main_project_chat)
                                is NeedTarget.Task -> { TaskFocus.open(t); nav.navigate(Routes.Tasks) { launchSingleTop = true } }
                                is NeedTarget.Approvals -> nav.navigate(Routes.Approvals)
                                is NeedTarget.Inbox -> nav.navigate(Routes.Inbox)
                                is NeedTarget.Gone -> Unit
                            } },
                            needs = needStore,
                            onInbox = { nav.navigate(Routes.Inbox) },
                            // The card shows a meeting from the calendar, so its tap opens the calendar.
                            onNextCommitment = { go(Routes.Calendar) },
                            onPlanMyDay = { openPlan() },
                            onReloadCommitment = { commitmentRetry++ },
                            onFocus = { nav.navigate(Routes.Focus) { launchSingleTop = true } },
                            onNeedsYouOpen = { row -> when (row.kind) {
                                "overdue_task" -> {
                                    val id = runCatching { JSONObject(row.targetJson).optString("target") }.getOrDefault("").substringAfter("task:").toLongOrNull()
                                    if (id != null) { TaskFocus.open(NeedTarget.Task(id, agentTab = false)); nav.navigate(Routes.Tasks) { launchSingleTop = true } }
                                    else nav.openChat()
                                }
                                "calendar_conflict" -> go(Routes.Calendar)
                                "unanswered_email" -> nav.navigate(Routes.Inbox) { launchSingleTop = true }
                                else -> nav.openChat()
                            } },
                            onNeedsYouSnooze = { row -> scope.launch { com.past9.phoneaos.agent.NeedsYouStore.snooze(g.db.needsYou(), row.id, System.currentTimeMillis() + com.past9.phoneaos.agent.NeedsYouStore.DEFAULT_SNOOZE_MS) } },
                            onNeedsYouResolve = { row -> scope.launch { com.past9.phoneaos.agent.NeedsYouStore.resolve(g.db.needsYou(), row.id, System.currentTimeMillis()) } },
                            onGuardian = { nav.navigate("guardian") },
                        ), bottomPadding = listPad + navInset)
                    }
                    com.past9.phoneaos.ui.cards.PlanSheetHost(
                        state = planState,
                        onRetry = { loadPlan(useCalendar = true) },
                        onWithoutCalendar = { loadPlan(useCalendar = false) },
                        onApply = { (planState as? com.past9.phoneaos.ui.cards.PlanSheetState.Ready)?.let { applyPlan(it.preview) } },
                        onDismiss = { planState = com.past9.phoneaos.ui.cards.PlanSheetState.Closed },
                    )
                }
                composable(Routes.Focus) {
                    var focusReload by remember { mutableStateOf(0) }
                    val zone = java.time.ZoneId.systemDefault()
                    val day = java.time.LocalDate.now(zone)
                    val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
                    // Calendar day boundaries, not +24h: a DST day is 23 or 25 hours long.
                    val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val focusLoad = com.past9.phoneaos.ui.rememberLoad(focusReload) {
                        val db = g.db
                        com.past9.phoneaos.ui.screens.FocusUi(com.past9.phoneaos.triggers.FocusAlarms.current(this@MainActivity), db.focus().day(from, until))
                    }
                    val focusUi = (focusLoad as? com.past9.phoneaos.ui.Loaded.Ready)?.value
                    val focusError = (focusLoad as? com.past9.phoneaos.ui.Loaded.Failed)?.let { it.message ?: "" }
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.FocusScreen(
                            focusUi ?: com.past9.phoneaos.ui.screens.FocusUi(null, emptyList()),
                            com.past9.phoneaos.ui.screens.FocusActionsUi(
                                onBack = { nav.popBackStack() },
                                onStart = { label, minutes -> scope.launch { com.past9.phoneaos.triggers.FocusAlarms.start(this@MainActivity, minutes, label, null); focusReload++ } },
                                onPause = { scope.launch { com.past9.phoneaos.triggers.FocusActions(this@MainActivity).pause(); focusReload++ } },
                                onResume = { scope.launch { com.past9.phoneaos.triggers.FocusActions(this@MainActivity).resume(); focusReload++ } },
                                onExtend = {
                                    scope.launch {
                                        // At 120 the +5 has nowhere to go: say why instead of doing nothing (H3).
                                        if (com.past9.phoneaos.triggers.FocusActions(this@MainActivity).extend() == com.past9.phoneaos.triggers.ExtendOutcome.AtCeiling) {
                                            com.past9.phoneaos.ui.AppNotice.say(getString(R.string.focus_ceiling))
                                        }
                                        focusReload++
                                    }
                                },
                                onStop = { outcome, note -> scope.launch { com.past9.phoneaos.triggers.FocusActions(this@MainActivity).stop(outcome, note); focusReload++ } },
                            ),
                            bottomPadding = listPad + navInset,
                            loading = focusLoad is com.past9.phoneaos.ui.Loaded.Loading,
                            error = focusError,
                            onRetry = { focusReload++ },
                        )
                    }
                }
                composable("profile") {
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                        // The range is a view of the same data: goals/routines stay current, steps/memories use updatedAt.
                        var statsRange by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(com.past9.phoneaos.ui.screens.ProfileRange.MONTH) }
                        val inRange = com.past9.phoneaos.ui.rememberLoaded(statsRange, memoryCount, dataDb) {
                            if (statsRange == com.past9.phoneaos.ui.screens.ProfileRange.ALL) memoryCount else memoryStore.countUpdatedSince(statsRange.from())
                        }
                        ProfileScreen(home, memoryPreview?.rows.orEmpty(), profileChatActions, profileProjects, memoryTotal = memoryCount,
                            memoryInRange = inRange, range = statsRange, onRange = { statsRange = it })
                    }
                }
                composable("notifications") {
                    val apps by com.past9.phoneaos.system.AppIndex.apps(this@MainActivity).collectAsStateWithLifecycle(emptyList())
                    // A Binder read; once per entry, off the main thread. Re-entering the route reads it again.
                    val accessState = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this@MainActivity).contains(packageName)
                    }
                    NotificationsScreen(accessState ?: false, apps, settings.notifApps, notifRows, NotificationsActions(
                        onBack = { nav.popBackStack() },
                        onToggle = { pkg, on -> g.settings.setNotifApp(pkg, on); if (!on) scope.launch { g.db.notifications().forget(pkg) } },
                        onGrantAccess = { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } },
                        onInbox = { nav.navigate(Routes.Inbox) },
                    ), loading = accessState == null)
                }
                composable(Routes.Inbox) {
                    LaunchedEffect(Unit) {
                        scope.launch {
                            com.past9.phoneaos.inbox.InboxTriage.ensure(applicationContext)
                            com.past9.phoneaos.inbox.InboxTriage.run(applicationContext)
                        }
                    }
                    // One query for the whole screen, grown on demand: the list starts at 50 rows and
                    // asks for 50 more when the reader reaches the end, so hundreds of items cost
                    // hundreds only if the user actually scrolls that far.
                    var inboxLimit by rememberSaveable { mutableIntStateOf(50) }
                    var inboxRetry by rememberSaveable { mutableIntStateOf(0) }
                    val inboxFlow = remember(g.db, inboxLimit) { g.db.inbox().flow(inboxLimit) }
                    val inboxLoad = com.past9.phoneaos.ui.rememberFlowLoad(inboxFlow, inboxRetry)
                    val inboxRows = (inboxLoad as? com.past9.phoneaos.ui.FlowLoad.Ready)?.value.orEmpty()
                    com.past9.phoneaos.ui.screens.InboxScreen(
                        items = inboxRows,
                        hasMore = inboxRows.size >= inboxLimit,
                        onMore = { inboxLimit += 50; inboxRetry++ },
                        loading = inboxLoad is com.past9.phoneaos.ui.FlowLoad.Loading,
                        error = (inboxLoad as? com.past9.phoneaos.ui.FlowLoad.Failed)?.let { it.message ?: "" },
                        onRetry = { inboxRetry++ },
                        actions = com.past9.phoneaos.ui.screens.InboxActions(
                            onBack = { nav.popBackStack() },
                            onToTask = { item -> scope.launch { com.past9.phoneaos.inbox.InboxActions(applicationContext, g.db).toTask(item.id) } },
                            onSnooze = { item, minutes -> scope.launch { com.past9.phoneaos.inbox.InboxActions(applicationContext, g.db).snooze(item.id, minutes) } },
                            onArchive = { item ->
                                scope.launch {
                                    com.past9.phoneaos.inbox.InboxActions(applicationContext, g.db).archive(item.id)
                                    // Archive is reversible for ten seconds; Mute is not, so it confirms instead.
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.inbox_archived), getString(R.string.ui_undo), 10_000) {
                                        scope.launch { com.past9.phoneaos.inbox.InboxActions(applicationContext, g.db).restore(item.id) }
                                    }
                                }
                            },
                            onMute = { item -> scope.launch { com.past9.phoneaos.inbox.InboxActions(applicationContext, g.db).mute(item.id) } },
                        ),
                        bottomPadding = listPad + navInset,
                    )
                }
                composable(Routes.Places) {
                    var placeBump by remember { mutableIntStateOf(0) }
                    val placesFlow = remember(g.db) { g.db.places().placesFlow() }
                    val placesLoad = com.past9.phoneaos.ui.rememberFlowLoad(placesFlow, placeBump)
                    val places = (placesLoad as? com.past9.phoneaos.ui.FlowLoad.Ready)?.value.orEmpty()
                    // C.11: the collected list starts empty; only a first emission means "no places".
                    val triggersLoad = com.past9.phoneaos.ui.rememberLoad(placeBump) { g.db.places().triggers() }
                    val triggers = (triggersLoad as? com.past9.phoneaos.ui.Loaded.Ready)?.value
                    // Re-read on every return: the user may have just allowed location all the time.
                    val placeLife = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle().value
                    val envLoad = com.past9.phoneaos.ui.rememberLoad(placeBump, placeLife) {
                        com.past9.phoneaos.places.PlaceLocation.environment(applicationContext)
                    }
                    val environment = (envLoad as? com.past9.phoneaos.ui.Loaded.Ready)?.value
                        ?: com.past9.phoneaos.places.PlaceEnvironment(loading = true)
                    val placeError: String? = when {
                        placesLoad is com.past9.phoneaos.ui.FlowLoad.Failed -> placesLoad.message ?: ""
                        triggersLoad is com.past9.phoneaos.ui.Loaded.Failed -> triggersLoad.message ?: ""
                        envLoad is com.past9.phoneaos.ui.Loaded.Failed -> envLoad.message ?: ""
                        else -> null
                    }
                    val placeStore = remember(g.db) { com.past9.phoneaos.places.PlaceStore(applicationContext, g.db) }
                    var syncMessage by remember { mutableStateOf<String?>(null) }
                    fun reportFence(r: com.past9.phoneaos.places.Geofences.SyncResult) {
                        syncMessage = when (r) {
                            is com.past9.phoneaos.places.Geofences.SyncResult.Registered -> null
                            is com.past9.phoneaos.places.Geofences.SyncResult.Unavailable -> getString(R.string.places_sync_unavailable)
                            com.past9.phoneaos.places.Geofences.SyncResult.Failed -> getString(R.string.places_saved_no_sync)
                        }
                    }
                    com.past9.phoneaos.ui.screens.PlacesScreen(
                        places = places,
                        triggers = triggers ?: emptyList(),
                        environment = environment,
                        placesLoading = placesLoad is com.past9.phoneaos.ui.FlowLoad.Loading,
                        triggersLoading = triggersLoad is com.past9.phoneaos.ui.Loaded.Loading,
                        error = placeError,
                        onRetry = { placeBump++ },
                        actions = com.past9.phoneaos.ui.screens.PlaceActions(
                            onBack = { nav.popBackStack() },
                            onAdd = { draft, done -> scope.launch {
                                val result = placeStore.save(draft)
                                if (result is com.past9.phoneaos.places.PlaceSaveResult.Saved) reportFence(result.fenceSync)
                                placeBump++
                                done(result)
                            } },
                            onEdit = { draft, done -> scope.launch {
                                val result = placeStore.save(draft)
                                if (result is com.past9.phoneaos.places.PlaceSaveResult.Saved) reportFence(result.fenceSync)
                                placeBump++
                                done(result)
                            } },
                            onDelete = { place ->
                                scope.launch {
                                    // Captured before the delete: exactly this place and its triggers come back.
                                    val snapshot = placeStore.delete(place) ?: return@launch
                                    placeBump++
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.place_removed), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            if (!placeStore.restore(snapshot).restored) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict))
                                            placeBump++
                                        }
                                    }
                                }
                            },
                            onSimulate = { place, event -> scope.launch { placeStore.simulate(place.id, event); placeBump++ } },
                            onOpenSettings = { com.past9.phoneaos.tools.PhoneLocation.openAppSettings(this@MainActivity) },
                            onLookupAddress = { lat, lng, done -> scope.launch {
                                done(com.past9.phoneaos.places.PlaceAddress.of(applicationContext, lat, lng).takeIf { it.isNotBlank() })
                            } },
                            onAddTrigger = { place, draft, done -> scope.launch {
                                val result = placeStore.saveTrigger(draft)
                                if (result is com.past9.phoneaos.places.TriggerSaveResult.Saved) reportFence(result.fenceSync)
                                placeBump++
                                done(result)
                            } },
                            onDeleteTrigger = { _, trigger ->
                                scope.launch {
                                    // One trigger, reversible for ten seconds; its fences are resynced by the restore.
                                    val sync = placeStore.deleteTrigger(trigger)
                                    reportFence(sync)
                                    placeBump++
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.places_trigger_removed), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            val restored = placeStore.restoreTrigger(trigger)
                                            if (!restored.restored) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict))
                                            restored.fenceSync?.let(::reportFence)
                                            placeBump++
                                        }
                                    }
                                }
                            },
                            onToggleTrigger = { trigger, on -> scope.launch { reportFence(placeStore.toggleTrigger(trigger, on)); placeBump++ } },
                            simulatePlan = { id, event, done -> scope.launch { done(placeStore.simulation(id, event)) } },
                        ),
                        bottomPadding = listPad + navInset,
                        onLocate = { done -> scope.launch { done(com.past9.phoneaos.places.PlaceLocation.current(applicationContext)) } },
                        onOpenLocationSettings = { com.past9.phoneaos.places.PlaceLocation.openLocationSettings(this@MainActivity) },
                        onOpenMap = { place ->
                            if (!com.past9.phoneaos.places.PlaceMap.open(this@MainActivity, place.lat, place.lng, place.name)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.people_no_app))
                        },
                        syncMessage = syncMessage,
                        onRetrySync = { scope.launch { reportFence(com.past9.phoneaos.places.Geofences.syncNowResult(applicationContext)) } },
                    )
                }
                composable("recordings?box={box}") { e ->
                    com.past9.phoneaos.ui.screens.RecordingsScreen(e.arguments?.getString("box")?.ifBlank { null } ?: "main", onBack = { nav.popBackStack() },
                        onOpenComposer = { nav.openChat() })
                }
                composable("chat") {
                    // A new or restored conversation is a new chat: the epoch key throws away the scroll, the pin and
                    // the seen set, so the first-open positioning runs again instead of trusting the old baseline.
                    val conversationEpoch by g.runtime.conversationEpoch.collectAsStateWithLifecycle()
                    key(conversationEpoch) {
                    suspend fun beforeSend() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); aroundItems = null }
                    val mainActs = com.past9.phoneaos.ui.composerActionsFor(mainBox, composerTools, status.working, g.scope, send = { text, pics, files ->
                        beforeSend()
                        g.runtime.sendAccepted(text, pics, files, dictation = kotlin.coroutines.coroutineContext[com.past9.phoneaos.voice.TakeContext]?.id)
                    }, stop = { g.runtime.stop() }, sendVoice = { text, pics, files ->
                        beforeSend()
                        g.runtime.sendAccepted(text, pics, files, voiceReply = true, dictation = kotlin.coroutines.coroutineContext[com.past9.phoneaos.voice.TakeContext]?.id)
                    }, onFailed = {
                        // He may have left the chat while the turn was running: the box cannot reach him there.
                        com.past9.phoneaos.ui.notifySendFailure(this@MainActivity, com.past9.phoneaos.system.ChatOnScreen.showing(), settings.agentName) { title, body -> g.phone.notify(title, body) }
                    })
                    var morningCardUi by remember(dataDb) { mutableStateOf<com.past9.phoneaos.ui.screens.MorningUi?>(null) }
                    LaunchedEffect(dataDb, morningNow) {
                        if (!morningNow) { morningCardUi = null; return@LaunchedEffect }
                        val today = java.time.LocalDate.now().toString()
                        val card = runCatching { dataDb.chat().latestMorningCard() }.getOrNull()
                        val meta = card?.let { runCatching { org.json.JSONObject(it.meta) }.getOrNull() }
                        morningCardUi = if (card != null && meta != null && meta.optString("key") == "morning:$today") {
                            val ideas = meta.optJSONArray("ideas")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                            val ref = meta.optJSONObject("ref")
                            val greeting = ref?.optString("greeting").orEmpty().ifBlank { meta.optString("title") }
                            val line = ref?.optString("line").orEmpty()
                            val body = ref?.optString("body").orEmpty().ifBlank { meta.optString("text") }
                            com.past9.phoneaos.ui.screens.MorningUi(
                                greeting, line, body,
                                ideas.map { "" to it }, preparingBrief,
                                { com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity) },
                            )
                        } else null
                    }
                    var resumeStrip by remember(conversationEpoch, dataDb) { mutableStateOf<com.past9.phoneaos.plan.ResumeStrip?>(null) }
                    LaunchedEffect(conversationEpoch, dataDb, aroundItems, focusId, morningNow) {
                        resumeStrip = if (aroundItems != null || focusId != null || morningNow) null
                            else runCatching { com.past9.phoneaos.plan.ResumeLoader.load(this@MainActivity, dataDb) }.getOrNull()
                    }
                    val composerFocus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
                    val linkedNow by com.past9.phoneaos.remote.RemoteHub.link.collectAsStateWithLifecycle()
                    val remoteSession by com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle()
                    val setupReady = com.past9.phoneaos.ui.rememberLoaded(settings.mode, settings.hasKey, settings.subKind, linkedNow?.on, linkedNow?.nodeName, remoteSession != null) {
                        val signed = settings.mode == PowerMode.SUBSCRIPTION && com.past9.phoneaos.runtime.SubscriptionRuntime(this@MainActivity, settings.subKind).signedIn
                        com.past9.phoneaos.runtime.PowerSetup.ready(settings.mode, settings.hasKey, signed, linkedNow != null || remoteSession != null)
                    }
                    ChatScreen(aroundItems ?: items, status, settings.agentName, settings.userName, browserLive, draft, { draft = it },
                        focusPending = focusId != null || aroundItems != null,
                        onResumeShown = { id -> runCatching { g.settings.setResumeSeenUserId(id) } },
                        listening = composerTools.listening(mainBox), live = liveUi, composerFocus = composerFocus,
                        setupReady = setupReady, onFinishSetup = { nav.navigate("finish-setup") { launchSingleTop = true } },
                        olderHidden = olderHidden > 0, onShowOlder = { chatWindow += 400 },
                        resume = resumeStrip,
                        onResumeChip = { chip ->
                            resumeStrip = null
                            aroundItems = null
                            val phrase = com.past9.phoneaos.ui.screens.resumeChipPhrase(this@MainActivity, chip)
                            g.scope.launch {
                                beforeSend()
                                g.runtime.sendAccepted(phrase)
                            }
                        },
                        readMark = { g.settings.extra("chatRead")?.toLongOrNull() ?: Long.MAX_VALUE },
                        onRead = { id -> if (id > (g.settings.extra("chatRead")?.toLongOrNull() ?: 0L)) g.settings.setExtra("chatRead", id.toString()) },
                        actions = ChatActions(
                            composerSend = mainActs.onSend, composerVoice = mainActs.onSendVoice, sending = { mainBox.sending }, waiting = { mainBox.finishing }, onRecordings = mainActs.onRecordings,
                            composerFailed = mainBox.failed, onComposerRetry = mainBox.retry,
                            onDismissTurnError = { id ->
                                scope.launch {
                                    val row = runCatching { dataDb.chat().get(id) }.getOrNull() ?: return@launch
                                    val meta = runCatching { org.json.JSONObject(row.meta) }.getOrDefault(org.json.JSONObject())
                                        .put("dismissed", true)
                                    runCatching { dataDb.chat().update(row.copy(meta = meta.toString())) }
                                }
                            },
                            onCard = { openCard = it },
                            onOpenRoute = { route ->
                                aroundItems = null
                                resumeStrip = null
                                if (route.startsWith("person:")) com.past9.phoneaos.people.PeopleNav.open.value = route.removePrefix("person:").toLongOrNull()
                                else runCatching { nav.navigate(route) { launchSingleTop = true } }
                            },
                            onAct = { g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); g.runtime.sendQuiet(it) },
                            onActKeyed = { src -> g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); g.runtime.sendQuiet(src.text, src) },
            // Step 25: the history search says it only covers what is loaded, and this is the way to ask for the rest.
            // The chat on screen is the store that has it: a paired phone searches the computer's mirror, not its own.
            allSearch = { term ->
            val found = dataDb.chat().search(chatSearchTerm(term), 51)
            found.take(50) to (found.size > 50)
        },
                            // A step proposal's answer is the instruction alone: the box's photos and documents stay put.
                            onStepProposal = { src -> g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); g.runtime.sendQuiet(src.text, src) },
            // A save is remembered on the message, so the card still says Saved in a chat opened tomorrow.
            // The row on screen is the one to write: on a paired phone that is the computer's mirror.
            onMarkSaved = { item ->
                scope.launch {
                    runCatching {
                        val row = dataDb.chat().get(item.id) ?: return@launch
                        val meta = org.json.JSONObject(row.meta).put("saved", true)
                        dataDb.chat().update(row.copy(meta = meta.toString()))
                    }
                }
            },
                            onSend = { g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); aroundItems = null; resumeStrip = null
                                val docText = docs.entries.joinToString("") { (n, d) -> "\n\n[Attached document: $n${docPaths[n]?.let { p -> ", file saved at $p (you can upload it with browser_upload)" }.orEmpty()}]\n${d.first.take(30_000)}" }
                                g.runtime.send(it + docText, attachments.toList() + docs.values.flatMap { d -> d.second }.take(12), docPaths.values.toList())
                                attachments.clear(); docs.clear() },
                            onSendVoice = { g.stopSpeaking(); com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity); aroundItems = null; resumeStrip = null
                                val docText = docs.entries.joinToString("") { (n, d) -> "\n\n[Attached document: $n${docPaths[n]?.let { p -> ", file saved at $p (you can upload it with browser_upload)" }.orEmpty()}]\n${d.first.take(30_000)}" }
                                g.runtime.send(it + docText, attachments.toList() + docs.values.flatMap { d -> d.second }.take(12), docPaths.values.toList(), voiceReply = true)
                                attachments.clear(); docs.clear() }, onStop = { g.runtime.stop() },
                            onAttachDoc = { composerTools.pickDocs(mainBox) }, onCamera = { composerTools.camera(mainBox, it) }, onRemoveDoc = { docs.remove(it); docPaths.remove(it) },
                            onAttach = { composerTools.pickPhotos(mainBox) },
                            onPasteImage = { uri -> composerTools.pasteImage(mainBox, uri) },
                            onRemoveAttachment = { attachments.remove(it) }, onModel = { openModels() }, onCall = { startCall() }, callReady = settings.let { g.call.unavailableReason(remote != null) == null },onStopSpeaking = if (speakingNow) ({ g.stopSpeaking() }) else null,
                            onAnswer = { id, o -> g.runtime.answer(id, o) },
                            onQuestionSubmit = questionSubmit,
                            onReport = { path -> nav.navigate("report?path=" + Uri.encode(path)) },
                            onOpenChat = { chat, name -> nav.navigate("pchat/" + Uri.encode(chat) + "?name=" + Uri.encode(name)) },
                            onMenu = { aroundItems = null; scope.launch { drawer.open() } }, onBrowser = { aroundItems = null; nav.navigate("browser") }, onProfile = { aroundItems = null; nav.navigate("profile") },
                            onNewConversation = { profileChatActions.onNewMainChat() },
            // The project sheet is still there, one item down (decision 12).
            onNewProjectConversation = { newChatSheet = true },
                            onMic = { toggleMic(mainBox) },
                            // A tapped suggestion fills the box and puts the cursor there; sending stays the user's tap.
                            onSuggest = { text -> mainBox.draft = text },
                            onCopyResponse = { item ->
                                (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.chat_response_actions), com.past9.phoneaos.ui.plainForCopy(item.text)))
                                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.machines_copied))
                            },
                            onShareResponse = { item ->
                                runCatching {
                                    startActivity(android.content.Intent.createChooser(
                                        android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                            .putExtra(android.content.Intent.EXTRA_TEXT, com.past9.phoneaos.ui.plainForCopy(item.text)), getString(R.string.report_share)))
                                }.onFailure { com.past9.phoneaos.ui.AppNotice.say(getString(R.string.report_share_failed, it.message.orEmpty())) }
                            },
                            // Regenerate only on the latest answer: it reuses the user's own row and replaces that answer.
                            // A paired computer owns the transcript, so the phone cannot rewrite it.
                            onRegenerateResponse = if (remoteSession != null) null else { item ->
                                val prompt = com.past9.phoneaos.ui.regenerationPrompt(item, items)
                                if (prompt == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_message_not_loaded))
                                else scope.launch { if (!g.runtime.resend(prompt.id, again = true)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_turn_busy)) }
                            },
                            // Retry continues the failed exchange from the transcript, keeping the one bubble.
                            onRetryTurn = if (remoteSession != null) null else { item ->
                                val said = items.lastOrNull { it.id < item.id && it.kind == "user" }
                                if (said == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_message_not_loaded))
                                else scope.launch { if (!g.runtime.resend(said.id, again = false)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_turn_busy)) }
                            },
                            onCopyMessage = { item ->
                                (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.chat_response_actions), com.past9.phoneaos.ui.screens.visibleText(item)))
                                com.past9.phoneaos.ui.AppNotice.say(getString(R.string.machines_copied))
                            },
                            onEditUser = if (remoteSession != null) null else { item, text -> g.runtime.editAndResend(item.id, text) },
                            onResendUser = if (remoteSession != null) null else { item -> scope.launch { if (!g.runtime.resend(item.id, again = true)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_turn_busy)) } },
                            onQuoteUser = { item ->
                                val excerpt = com.past9.phoneaos.ui.screens.visibleText(item).take(280)
                                val name = settings.userName.ifBlank { getString(R.string.chat_you) }
                                val block = excerpt.lineSequence().joinToString("\n") { "> $it" }
                                draft = (if (draft.isBlank()) "" else draft.trimEnd() + "\n\n") + "> " + name + ":\n" + block + "\n\n"
                                scope.launch { composerFocus.requestFocus() }
                            },
                            onDeleteTurn = if (remoteSession != null) null else { item ->
                                scope.launch {
                                    val deleted = g.runtime.deleteTurn(item.id)
                                    if (deleted == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_turn_busy))
                                    else com.past9.phoneaos.ui.AppNotice.say(getString(R.string.chat_turn_deleted), getString(R.string.ui_undo), 10_000) {
                                        scope.launch { g.runtime.restoreTurn(deleted) }
                                    }
                                }
                            },
                        ), openCount = tasks.count { it.status != "done" }, attachments = attachments, modelLabel = modelLabel, docs = docs.keys.toList(),
                        morning = if (!morningNow || focusId != null || aroundItems != null) null else (morningCardUi ?: brief?.takeIf { it.greeting.isNotBlank() || it.line.isNotBlank() || it.body.isNotBlank() || it.ideas.isNotEmpty() }?.let { b ->
                            com.past9.phoneaos.ui.screens.MorningUi(b.greeting, b.line, b.body, b.ideas.map { it.icon to it.text }, preparingBrief, { com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity) })
                        } ?: com.past9.phoneaos.ui.screens.MorningUi(preparing = preparingBrief, onBackToChat = { com.past9.phoneaos.triggers.Overnight.dismissMorning(this@MainActivity) })))
                    if (newChatSheet) NewChatChoice(profileProjects, profileChatActions, onDismiss = { newChatSheet = false })
                    }
                }
                composable("pchat/{chat}?name={name}") { e ->
                    com.past9.phoneaos.ui.screens.ProjectChatScreen(e.arguments?.getString("chat").orEmpty(), e.arguments?.getString("name").orEmpty(),
                        onBack = { if (!nav.popBackStack("chat", inclusive = false)) { nav.popBackStack(); nav.openChat() } }, live = liveUi,
                        onLinkDevice = { nav.navigate("linked") { launchSingleTop = true } })
                }
                composable("report?path={path}") { e ->
                    // A button in a report's cards asks the agent, like in the chat.
                    androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.openui.LocalOpenUiSend provides { msg -> g.runtime.send(msg); nav.openChat() },
                        com.past9.phoneaos.ui.openui.LocalOpenUiAct provides { msg -> g.runtime.sendQuiet(msg); nav.openChat() }) {
                        ReportScreen(e.arguments?.getString("path").orEmpty(), onBack = { nav.popBackStack() },
                            onRegenerate = { title ->
                                // One English model instruction: a NEW report, never overwriting the old file.
                                g.runtime.send("Write a new report titled \"$title\", using the most current information. Create a new report; do not overwrite or edit the previous one.")
                                if (!nav.popBackStack("chat", inclusive = false)) { nav.popBackStack(); nav.openChat() }
                            })
                    }
                }
                composable("tasks") {
                    LaunchedEffect(Unit) { com.past9.phoneaos.remote.RemoteHub.session.value?.need("task", "goal") }
                    TasksScreen(goals, tasks, bottomPadding = listPad + navInset, states = reminderStates, nextOnly = g.settings.focusNextOnly(), actions = TaskActions(
                        onBack = { nav.popBackStack() },
                        onToggle = { t -> setStatus(t, if (t.status == "done") "todo" else "done") },
                        onSave = { t -> ops.updateTask(t) },
                        onAdd = { row -> ops.insertTask(row) },
                        onDelete = { t ->
                            // One tap deletes and one Undo puts it back: the sheet is kept for what cannot be restored.
                            ops.deleteTask(t.id)
                            com.past9.phoneaos.ui.AppNotice.say(getString(R.string.tasks_deleted), getString(R.string.ui_undo), 10_000) {
                                ops.restoreTask(t) { AppNotice.say(getString(R.string.ui_undo_conflict)) }
                            }
                        },
                        onAsk = { prompt -> g.runtime.send(prompt); nav.openChat() },
                        onReminder = { t, intensity, snooze -> ops.updateTask(t.copy(reminder = intensity,
                            dueAt = snooze?.let { System.currentTimeMillis() + it * 60_000 } ?: t.dueAt, updatedAt = System.currentTimeMillis())) },
                        // Focus is not a drawer row: push it so Back returns to Tasks, never to the chat under it.
                        onFocus = { t -> scope.launch { com.past9.phoneaos.triggers.FocusAlarms.start(this@MainActivity, 25, t.title, t.id) }; nav.navigate(Routes.Focus) { launchSingleTop = true } },
                        onPlan = { openPlan() },
                    ))
                    com.past9.phoneaos.ui.cards.PlanSheetHost(
                        state = planState,
                        onRetry = { loadPlan(useCalendar = true) },
                        onWithoutCalendar = { loadPlan(useCalendar = false) },
                        onApply = { (planState as? com.past9.phoneaos.ui.cards.PlanSheetState.Ready)?.let { applyPlan(it.preview) } },
                        onDismiss = { planState = com.past9.phoneaos.ui.cards.PlanSheetState.Closed },
                    )
                }
                // The calendar is a projection: tasks by due date, habits by the days they apply to.
                composable(Routes.Calendar) {
                    var calendarHabits by rememberSaveable { mutableStateOf(g.settings.calendarShowHabits()) }
                    var calendarDay by remember { mutableStateOf(java.time.LocalDate.now()) }
                    var calendarPrep by remember { mutableStateOf<com.past9.phoneaos.ui.screens.CalendarMeetingPrep?>(null) }
                    LaunchedEffect(calendarDay) {
                        calendarPrep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                val zone = java.time.ZoneId.systemDefault()
                                val from = calendarDay.atStartOfDay(zone).toInstant().toEpochMilli()
                                val to = calendarDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                                val read = com.past9.phoneaos.triggers.Calendar.read(this@MainActivity, from, to, 20, zone)
                                val events = (read as? com.past9.phoneaos.triggers.Calendar.ReadResult.Events)?.events.orEmpty()
                                val event = events.filter { it.isMeeting }.minByOrNull { it.begin } ?: return@runCatching null
                                val link = com.past9.phoneaos.server.ServerLink(g.settings)
                                val res = com.past9.phoneaos.calendar.MeetingCalendar.prepForEvent(g.settings, link, event)
                                val items = com.past9.phoneaos.ui.screens.MeetingParse.briefItems(res.brief)
                                com.past9.phoneaos.ui.screens.CalendarMeetingPrep(
                                    title = event.title.ifBlank { getString(R.string.home_next_commitment) },
                                    items = items,
                                    citations = res.brief?.optInt("citationsCount") ?: items.size,
                                    empty = res.brief == null || res.brief?.optBoolean("empty") == true || items.isEmpty(),
                                    note = res.brief?.optString("note").orEmpty(),
                                    offline = res.offline,
                                )
                            }.getOrNull()
                        }
                    }
                    com.past9.phoneaos.ui.screens.CalendarScreen(
                        tasks = tasks,
                        habits = habits.filter { it.active },
                        habitMarks = habitMarks,
                        weekStart = g.settings.habitWeekStart(),
                        showHabits = calendarHabits,
                        onShowHabitsChange = { on ->
                            calendarHabits = on
                            g.settings.setCalendarShowHabits(on)
                        },
                        meetingPrep = calendarPrep,
                        onDaySelected = { calendarDay = it },
                        actions = com.past9.phoneaos.ui.screens.CalendarActions(
                            onBack = { nav.popBackStack() },
                            onOpenTask = { t ->
                                com.past9.phoneaos.ui.screens.TaskFocus.open(com.past9.phoneaos.ui.screens.NeedTarget.Task(t.id, t.owner != "user"))
                                nav.navigate("tasks") { launchSingleTop = true }
                            },
                            // Opens that habit's own detail sheet; the Habits route falls back to the list if it is gone.
                            onOpenHabit = { id -> nav.navigate(Routes.habitsWith(id)) { launchSingleTop = true } },
                            onNewTask = { d ->
                                com.past9.phoneaos.capture.CaptureNav.ask(dueAt = d.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
                            },
                            onPlanDay = { d -> openPlan(d) },
                        ),
                    )
                    // A plan started from the calendar is answered where it was asked: the sheet belongs to the route
                    // that opened it, or "Plan this day" silently waits for Home to be opened again.
                    com.past9.phoneaos.ui.cards.PlanSheetHost(
                        state = planState,
                        onRetry = { loadPlan(useCalendar = true) },
                        onWithoutCalendar = { loadPlan(useCalendar = false) },
                        onApply = { (planState as? com.past9.phoneaos.ui.cards.PlanSheetState.Ready)?.let { applyPlan(it.preview) } },
                        onDismiss = { planState = com.past9.phoneaos.ui.cards.PlanSheetState.Closed },
                    )
                }
                composable(Routes.Approvals) {
                    val views = com.past9.phoneaos.ui.screens.Approvals.views(
                        items,
                        pendingApprovalIds,
                        androidx.compose.ui.platform.LocalContext.current,
                    )
                    com.past9.phoneaos.ui.screens.ApprovalsScreen(
                        views = views,
                        actions = com.past9.phoneaos.ui.screens.ApprovalsActions(
                            onBack = { nav.popBackStack() },
                            onAnswer = { id, option -> g.runtime.answer(id, option) },
                            onClear = { id ->
                                scope.launch {
                                    val row = dataDb.chat().get(id) ?: return@launch
                                    val meta = runCatching { org.json.JSONObject(row.meta) }.getOrDefault(org.json.JSONObject())
                                    meta.put(com.past9.phoneaos.ui.screens.Approval.CLEARED_KEY, true)
                                    dataDb.chat().update(row.copy(meta = meta.toString()))
                                }
                            },
                        ),
                        bottomPadding = listPad + navInset,
                    )
                }
                // Lists are local to this phone (plan D32): the screen reads the app database even when a computer is linked.
                composable(Routes.Lists) {
                    val lists by g.db.listDao().lists().collectAsStateWithLifecycle(emptyList())
                    val counts by g.db.listDao().counts().collectAsStateWithLifecycle(emptyList())
                    val scope = rememberCoroutineScope()
                    com.past9.phoneaos.ui.screens.ListsScreen(
                        lists = lists,
                        counts = counts.associate { it.listId to it.count },
                        actions = com.past9.phoneaos.ui.screens.ListsActions(
                            onBack = { nav.popBackStack() },
                            onOpen = { nav.navigate(Routes.listDetail(it.id)) },
                            onCreate = { title ->
                                scope.launch {
                                    val now = System.currentTimeMillis()
                                    g.db.listDao().insertList(com.past9.phoneaos.data.ListRow(title = title, createdAt = now, updatedAt = now))
                                }
                            },
                            onDeleteList = { row ->
                                val dao = g.db.listDao()
                                scope.launch {
                                    // Snapshot first: the Undo has to put the rows back with their ids and order.
                                    val items = dao.itemsOnce(row.id)
                                    dao.deleteListWithItems(row.id)
                                    AppNotice.say(getString(R.string.lists_deleted), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            if (!ops.restoreList(row, items)) AppNotice.say(getString(R.string.ui_undo_conflict))
                                        }
                                    }
                                }
                            },
                            onRenameList = { row, title ->
                                scope.launch {
                                    val dao = g.db.listDao()
                                    val clean = title.trim()
                                    val conflict = dao.lists().first().any { it.id != row.id && it.title.trim().equals(clean, ignoreCase = true) }
                                    if (clean.isNotBlank() && !conflict) {
                                        dao.updateList(row.copy(title = clean, updatedAt = System.currentTimeMillis()))
                                    }
                                }
                            },
                        ),
                        bottomPadding = listPad + navInset,
                    )
                }
                composable(Routes.ListDetail) { entry ->
                    val id = entry.arguments?.getString("id")?.toLongOrNull() ?: 0L
                    val list by g.db.listDao().list(id).collectAsStateWithLifecycle(null)
                    val items by g.db.listDao().items(id).collectAsStateWithLifecycle(emptyList())
                    val scope = rememberCoroutineScope()
                    com.past9.phoneaos.ui.screens.ListDetailScreen(
                        list = list,
                        items = items,
                        actions = com.past9.phoneaos.ui.screens.ListsActions(
                            onBack = { nav.popBackStack() },
                            onAddItem = { l, text ->
                                scope.launch {
                                    val dao = g.db.listDao()
                                    val now = System.currentTimeMillis()
                                    dao.insertItem(
                                        com.past9.phoneaos.data.ListItemRow(
                                            listId = l.id,
                                            text = text,
                                            position = dao.nextPosition(l.id),
                                            createdAt = now,
                                            updatedAt = now,
                                        ),
                                    )
                                    dao.updateList(l.copy(updatedAt = now))
                                }
                            },
                            onToggle = { item ->
                                scope.launch {
                                    g.db.listDao().updateItem(item.copy(checked = !item.checked, updatedAt = System.currentTimeMillis()))
                                }
                            },
                            onMove = { item, up -> scope.launch { g.db.listDao().moveItem(item.listId, item.id, up) } },
                            onDeleteItem = { item ->
                                scope.launch {
                                    g.db.listDao().deleteItem(item.id)
                                    // The row keeps its id and position, so Undo re-inserts it where it was.
                                    AppNotice.say(getString(R.string.lists_item_deleted), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            runCatching { g.db.listDao().insertItem(item) }
                                                .onFailure { AppNotice.say(getString(R.string.ui_undo_conflict)) }
                                        }
                                    }
                                }
                            },
                            onEditItem = { item, text ->
                                scope.launch {
                                    val dao = g.db.listDao()
                                    val clean = text.trim()
                                    if (clean.isBlank()) return@launch
                                    val duplicate = dao.itemsOnce(item.listId).any { it.id != item.id && it.text.trim().equals(clean, ignoreCase = true) }
                                    if (duplicate) return@launch
                                    val now = System.currentTimeMillis()
                                    dao.updateItem(item.copy(text = clean, updatedAt = now))
                                    dao.lists().first().firstOrNull { it.id == item.listId }?.let { dao.updateList(it.copy(updatedAt = now)) }
                                }
                            },
                        ),
                        bottomPadding = listPad + navInset,
                    )
                }
                // Habits: small regular things. The drawer row, the Home digest and the reminders are the surfaces;
                // a target habit counts on its card, so the screen and the notification never drift.
                composable(Routes.HabitsPattern, arguments = listOf(
                    androidx.navigation.navArgument("habitId") {
                        type = androidx.navigation.NavType.LongType
                        defaultValue = -1L
                    },
                )) { habitEntry ->
                    val habitsFlow = remember(dataDb) { dataDb.habits().flow() }
                    var habitsRetry by rememberSaveable { mutableIntStateOf(0) }
                    val habitsLoad = com.past9.phoneaos.ui.rememberFlowLoad(habitsFlow, habitsRetry to dataDb)
                    val routeHabits = (habitsLoad as? com.past9.phoneaos.ui.FlowLoad.Ready)?.value ?: habits
                    HabitsScreen(
                        habits = routeHabits,
                        initialHabitId = habitEntry.arguments?.getLong("habitId")?.takeIf { it >= 0L },
                        marks = habitMarks,
                        weekStart = g.settings.habitWeekStart(),
                        quiet = com.past9.phoneaos.triggers.Wakes.state(this@MainActivity),
                        bottomPadding = listPad + navInset,
                        loading = habitsLoad is com.past9.phoneaos.ui.FlowLoad.Loading,
                        error = (habitsLoad as? com.past9.phoneaos.ui.FlowLoad.Failed)?.let { it.message ?: "" },
                        onRetry = { habitsRetry++ },
                        actions = HabitActions(
                            onBack = { nav.popBackStack() },
                            onCheck = { habit, date, state ->
                                scope.launch {
                                    val dao = dataDb.habits()
                                    // Completing a counter must not erase the progress it replaced: Undo puts the exact
                                    // prior state back (3/8 stays 3/8), and only a day with no row is deleted.
                                    val prior = dao.checkins(habit.id, date.toString()).firstOrNull { it.date == date.toString() }
                                    com.past9.phoneaos.triggers.HabitReminders.ack(this@MainActivity, habit.id, state, date.toString())
                                    com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), if (state == com.past9.phoneaos.habits.HabitPlan.DONE) "done" else null)
                                    // What the check wrote, so Undo only applies while the day still looks like this:
                                    // a second mark in those ten seconds is newer work and must not be erased.
                                    val after = dao.checkins(habit.id, date.toString()).firstOrNull { it.date == date.toString() }
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.habits_marked_done), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            val now = dao.checkins(habit.id, date.toString()).firstOrNull { it.date == date.toString() }
                                            if (now == after) {
                                                if (prior != null) dao.upsertCheckin(prior) else dao.deleteCheckin(habit.id, date.toString())
                                                com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                                com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), "reset")
                                            } else {
                                                AppNotice.say(getString(R.string.ui_undo_conflict))
                                            }
                                        }
                                    }
                                }
                            },
                            onStep = { habit, date, delta ->
                                scope.launch {
                                    com.past9.phoneaos.triggers.HabitReminders.record(this@MainActivity, habit, date, delta)
                                    com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), null)
                                }
                            },
                            onSilence = { habit, date ->
                                scope.launch {
                                    com.past9.phoneaos.triggers.HabitReminders.silence(this@MainActivity, habit.id, date)
                                    com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), "silence")
                                }
                            },
                            onUndo = { habit, date ->
                                scope.launch {
                                    val dao = dataDb.habits()
                                    // Snapshot first: Undo must put back the same state, count and note, not a new "done".
                                    val gone = dao.checkins(habit.id, date.toString()).firstOrNull { it.date == date.toString() }
                                    dao.deleteCheckin(habit.id, date.toString())
                                    com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                    com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), "reset")
                                    AppNotice.say(getString(R.string.habit_undone), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            // Only while the day still looks like what the undo captured: a re-mark in
                                            // those ten seconds is newer work and must not be overwritten by REPLACE.
                                            val now = dao.checkins(habit.id, date.toString()).firstOrNull { it.date == date.toString() }
                                            if (gone == null || now == null || now == gone) {
                                                gone?.let { dao.upsertCheckin(it) }
                                                com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                                com.past9.phoneaos.triggers.HabitReminders.refreshCard(this@MainActivity, habit.id, date.toString(), "reset")
                                            } else {
                                                AppNotice.say(getString(R.string.ui_undo_conflict))
                                            }
                                        }
                                    }
                                }
                            },
                            onSave = { habit ->
                                scope.launch {
                                    if (habit.id == 0L) dataDb.habits().insert(habit) else dataDb.habits().update(habit)
                                    com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                }
                            },
                            onArchive = { habit ->
                                scope.launch {
                                    val at = System.currentTimeMillis()
                                    dataDb.habits().archive(habit.id, at)
                                    com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                    // A row can be put back, so it gets one tap and one Undo, never a sheet (decision 7).
                                    AppNotice.say(getString(R.string.habits_archived), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            // The archive this undo belongs to is the one it wrote: if the row was
                                            // archived again (or restored elsewhere) meanwhile, it is newer work.
                                            val now = dataDb.habits().habit(habit.id)
                                            if (now != null && now.archivedAt == at) {
                                                // Restore only the two fields the archive touched: an edit made in the
                                                // ten seconds is newer work, so a full row write would silently undo it.
                                                if (now.copy(active = habit.active, archivedAt = habit.archivedAt) == habit) {
                                                    dataDb.habits().update(now.copy(active = true, archivedAt = null))
                                                    com.past9.phoneaos.triggers.HabitReminders.syncAll(this@MainActivity, force = true)
                                                } else {
                                                    AppNotice.say(getString(R.string.ui_undo_conflict))
                                                }
                                            } else {
                                                AppNotice.say(getString(R.string.ui_undo_conflict))
                                            }
                                        }
                                    }
                                }
                            },
                        ),
                    )
                }
                // People: the personal CRM (GitHub issue #13). The permission for contacts is asked when Import is
                // tapped, never at app start.
                composable("people") {
                    val peopleRows by remember(g.db) { g.db.people().all() }.collectAsStateWithLifecycle(emptyList())
                    // One bounded read per change, off the main thread: at most 5,000 sealed rows, unreadable ids reported.
                    val peopleUi = com.past9.phoneaos.ui.rememberLoad(peopleRows) { g.people.load() }
                    val peopleRead = (peopleUi as? com.past9.phoneaos.ui.Loaded.Ready)?.value
                    var contactsDenied by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                    var peopleError by remember { mutableStateOf<String?>(null) }
                    val importContacts: () -> Unit = {
                        scope.launch {
                            when (val r = com.past9.phoneaos.people.ContactsImport.into(this@MainActivity, g.people)) {
                                is com.past9.phoneaos.people.ContactsImportResult.Added -> {
                                    contactsDenied = false; peopleError = null
                                    com.past9.phoneaos.ui.AppNotice.say(resources.getQuantityString(R.plurals.people_imported, r.count, r.count))
                                }
                                com.past9.phoneaos.people.ContactsImportResult.Denied -> contactsDenied = true
                                com.past9.phoneaos.people.ContactsImportResult.Failed -> peopleError = getString(R.string.people_import_failed)
                            }
                        }
                    }
                    val askContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                        if (ok) importContacts() else contactsDenied = true
                    }
                    PeopleScreen(peopleRead?.people.orEmpty(), bottomPadding = listPad + navInset,
                        corruptIds = peopleRead?.corruptIds.orEmpty(), totalCount = peopleRead?.totalCount ?: 0, scanCapped = peopleRead?.scanCapped ?: false,
                        importDenied = contactsDenied, errorLine = peopleError,
                        loading = peopleUi is com.past9.phoneaos.ui.Loaded.Loading,
                        actions = PeopleActions(
                            onBack = { nav.popBackStack() },
                            onOpen = { nav.navigate("person/${it.id}") },
                            onAdd = { name, note, done -> scope.launch { done(g.people.tryAdd(name, note)) } },
                            onFavorite = { p -> scope.launch { g.people.setFavorite(p.id, !p.favorite) } },
                            onOpenSettings = { com.past9.phoneaos.system.Background.openAppDetails(this@MainActivity) },
                            onImport = { contactsDenied = false; peopleError = null; if (com.past9.phoneaos.people.ContactsImport.allowed(this@MainActivity)) importContacts() else askContacts.launch(android.Manifest.permission.READ_CONTACTS) },
                            onDeleteCorrupt = { ids, done -> scope.launch { g.people.deleteCorrupt(ids); done() } },
                            onAsk = { prompt -> g.runtime.send(prompt); nav.openChat() },
                        ))
                }
                composable("person/{id}") { e ->
                    val id = e.arguments?.getString("id")?.toLongOrNull() ?: -1L
                    // The rows are only a refresh key: the lookup itself runs off the main thread, keyed by the id.
                    val peopleRows by remember(g.db) { g.db.people().all() }.collectAsStateWithLifecycle(emptyList())
                    val ui = com.past9.phoneaos.ui.rememberLoaded(id, peopleRows) {
                        when (val l = g.people.personLookup(id)) {
                            is com.past9.phoneaos.people.PersonLookup.Found -> com.past9.phoneaos.ui.screens.PersonUi.Ready(l.person)
                            com.past9.phoneaos.people.PersonLookup.Missing -> com.past9.phoneaos.ui.screens.PersonUi.Missing
                            is com.past9.phoneaos.people.PersonLookup.Corrupt -> com.past9.phoneaos.ui.screens.PersonUi.Corrupt(l.id)
                        }
                    } ?: com.past9.phoneaos.ui.screens.PersonUi.Loading
                    val p = (ui as? com.past9.phoneaos.ui.screens.PersonUi.Ready)?.person
                    // The timeline is read only once there is a person, and only again when that person changes.
                    val logsPair = p?.let { person ->
                        com.past9.phoneaos.ui.rememberLoaded(person.id) { g.people.logsPage(person.id, null) to g.people.logCount(person.id) }
                    }
                    // Older pages asked for here, on top of the first one; cleared when the route changes person.
                    var extraLogs by remember(id) { mutableStateOf<List<com.past9.phoneaos.people.PersonLog>>(emptyList()) }
                    val logs = logsPair?.first.orEmpty() + extraLogs
                    com.past9.phoneaos.ui.screens.PersonRoute(ui, logs, logsPair?.second ?: 0, bottomPadding = listPad,
                        actions = PersonActions(
                            onBack = { nav.popBackStack() },
                            onLog = { kind, text -> p?.let { person -> scope.launch { g.people.log(person.id, kind, text) } } },
                            onAddDate = { label, yearly, date, days -> p?.let { person -> scope.launch {
                                val day = com.past9.phoneaos.people.parsePersonDate(date)
                                if (day == null) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.main_date_unreadable))
                                else { g.people.addDate(person.id, label, day, yearly, days); g.runtime.peopleChanged() }
                            } } },
                            onAddGift = { idea, occasion -> p?.let { person -> scope.launch { g.people.addGift(person.id, idea, occasion) } } },
                            onRemoveDate = { key -> p?.let { person -> scope.launch {
                                val removed = g.people.removeDate(person.id, key)
                                if (removed != null) {
                                    g.runtime.peopleChanged()
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.undo_removed, removed.label), getString(R.string.ui_undo), 10_000) {
                                        scope.launch { g.people.restoreDate(person.id, removed); g.runtime.peopleChanged() }
                                    }
                                }
                            } } },
                            onRemoveGift = { key -> p?.let { person -> scope.launch {
                                val removed = g.people.removeGift(person.id, key)
                                if (removed != null) {
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.undo_removed, removed.text), getString(R.string.ui_undo), 10_000) {
                                        scope.launch { g.people.restoreGift(person.id, removed) }
                                    }
                                }
                            } } },
                            onDelete = { p?.let { person -> scope.launch { g.people.delete(person.id); g.runtime.peopleChanged(); nav.popBackStack() } } },
                            onAsk = { prompt -> g.runtime.send(prompt); nav.openChat() },
                            onSaveContact = { phone, email, done -> p?.let { person -> scope.launch { done(g.people.saveContact(person.id, phone, email)) } } },
                            onFavorite = { on -> p?.let { person -> scope.launch { g.people.setFavorite(person.id, on) } } },
                            onDial = { phone -> if (!com.past9.phoneaos.people.ContactIntents.dial(this@MainActivity, phone)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.people_no_app)) },
                            onSendMessage = { phone -> if (!com.past9.phoneaos.people.ContactIntents.message(this@MainActivity, phone)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.people_no_app)) },
                            onEmail = { email -> if (!com.past9.phoneaos.people.ContactIntents.email(this@MainActivity, email)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.people_no_app)) },
                            onLoadMoreLogs = { p?.let { person -> scope.launch {
                                val more = g.people.logsPage(person.id, logs.lastOrNull()).filter { l -> logs.none { it.id == l.id } }
                                extraLogs = extraLogs + more
                            } } },
                        ))
                }
                composable("memory") {
                    LaunchedEffect(Unit) { com.past9.phoneaos.remote.RemoteHub.session.value?.need("memory") }
                    // A landscape tablet shows the list and a page side by side; a phone opens the page full screen.
                    val twoPane = com.past9.phoneaos.ui.widthClass() == com.past9.phoneaos.ui.WidthClass.EXPANDED
                    var openId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }
                    // Query/filter/page state is the route's, so it survives rotation and a load does not restart on recomposition.
                    var memQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
                    var memKind by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
                    var memUnsorted by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                    var memLimit by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(com.past9.phoneaos.data.MemoryLimits.PAGE) }
                    var memNote by remember { mutableStateOf<com.past9.phoneaos.ui.screens.TransferNote?>(null) }
                    val memState = com.past9.phoneaos.ui.screens.rememberMemoryList(memoryStore, com.past9.phoneaos.ui.screens.MemoryQueryState(memQuery, memKind, memUnsorted, memLimit))
                    val onMemQuery: (com.past9.phoneaos.ui.screens.MemoryQueryState) -> Unit = { q ->
                        // A narrower filter starts again at one page; "load more" only grows the current one.
                        if (q.query != memQuery || q.kind != memKind || q.unsortedOnly != memUnsorted) {
                            memQuery = q.query; memKind = q.kind; memUnsorted = q.unsortedOnly; memLimit = com.past9.phoneaos.data.MemoryLimits.PAGE
                        } else memLimit = q.limit
                    }
                    val memoryActions = MemoryActions(
                        onBack = { nav.popBackStack() },
                        onOpen = { m -> if (twoPane) openId = m.id else nav.navigate("page/${m.id}") },
                        onSave = { m, allowDuplicate, done -> scope.launch { done(ops.saveMemory(m, allowDuplicate)) } },
                        onDelete = { rows, done -> scope.launch {
                            val result = if (rows.size == 1) ops.deleteMemory(rows[0].id) else ops.deleteMemories(rows.map { it.id }, rows.size)
                            when (result) {
                                is com.past9.phoneaos.data.MemoryDeleteResult.Deleted -> {
                                    // Reversible: exactly the captured rows go back, only while their ids are free.
                                    val count = result.rows.size
                                    com.past9.phoneaos.ui.AppNotice.say(resources.getQuantityString(R.plurals.memory_deleted, count, count), getString(R.string.ui_undo), 10_000) {
                                        scope.launch {
                                            val conflicts = if (count == 1) (if (ops.restoreMemory(result.rows[0])) 0 else 1)
                                            else ops.restoreMemories(result.rows).conflicts
                                            if (conflicts > 0) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict))
                                        }
                                    }
                                }
                                is com.past9.phoneaos.data.MemoryDeleteResult.Permanent ->
                                    if (result.count > 0) com.past9.phoneaos.ui.AppNotice.say(resources.getQuantityString(R.plurals.memory_deleted, result.count, result.count))
                                else -> Unit
                            }
                            done(result)
                        } },
                        onExport = { uri, done -> scope.launch {
                            val note = runCatching { this@MainActivity.contentResolver.openOutputStream(uri)!!.use { com.past9.phoneaos.data.MemoryTransfer.export(dataDb.memory(), it) } }
                                .fold({ com.past9.phoneaos.ui.screens.TransferNote.exported(it, this@MainActivity) }, { com.past9.phoneaos.ui.screens.TransferNote.failed(getString(R.string.main_zip_save_failed), it.message) })
                            done(note) } },
                        onImport = { uri, done -> scope.launch {
                            // Linked import is off: there is no atomic per-page remote contract, and a mirror import would split it.
                            if (remote != null) { done(com.past9.phoneaos.ui.screens.TransferNote.failed(getString(R.string.memory_linked_import), null)); return@launch }
                            val name = runCatching { this@MainActivity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull() ?: uri.lastPathSegment ?: "memory.zip"
                            val note = runCatching { this@MainActivity.contentResolver.openInputStream(uri)!!.use { com.past9.phoneaos.data.MemoryTransfer.importFrom(name, it, dataDb) } }
                                .fold({ com.past9.phoneaos.ui.screens.TransferNote.imported(it, this@MainActivity) }, { com.past9.phoneaos.ui.screens.TransferNote.failed(getString(R.string.main_file_read_failed), it.message) })
                            done(note) } },
                    )
                    if (!twoPane) com.past9.phoneaos.ui.screens.MemoryScreen(memState ?: com.past9.phoneaos.ui.screens.MemoryListState(), com.past9.phoneaos.ui.screens.MemoryQueryState(memQuery, memKind, memUnsorted, memLimit), onMemQuery, memoryActions,
                        bottomPadding = listPad + navInset, initialNote = memNote, linked = remote != null, loading = memState == null)
                    else {
                        val pageState = com.past9.phoneaos.ui.rememberLoad(openId, dataDb) { openId?.let { dataDb.memory().get(it) } }
                        val openPage = when (val s = pageState) {
                            is com.past9.phoneaos.ui.Loaded.Ready -> s.value
                            else -> null
                        }
                        val backPage = com.past9.phoneaos.ui.rememberLoaded(openPage?.id, openPage?.updatedAt) { openPage?.let { memoryStore.backlinks(it, 0, com.past9.phoneaos.data.MemoryLimits.BACKLINK_PAGE).rows } ?: emptyList() }
                        val known = com.past9.phoneaos.ui.rememberLoaded(openPage?.id, openPage?.body) { openPage?.let { memoryStore.titlesFor(it) } ?: emptySet() }
                        com.past9.phoneaos.ui.screens.MemoryTwoPane(memState ?: com.past9.phoneaos.ui.screens.MemoryListState(), com.past9.phoneaos.ui.screens.MemoryQueryState(memQuery, memKind, memUnsorted, memLimit), onMemQuery, openId, { openId = it },
                            openPage, backPage ?: emptyList(), known ?: emptySet(), memoryActions, listPad + navInset,
                            onOpenTitle = { t ->
                                scope.launch {
                                    val target = memoryStore.titleMatches(t, 1).firstOrNull()
                                    if (target != null) openId = target.id else { g.runtime.send("Start a memory page about $t with what you know."); nav.openChat() }
                                }
                            },
                            onAsk = { p -> g.runtime.send(p); nav.openChat() }, loading = memState == null, linked = remote != null,
                            pageLoading = pageState is com.past9.phoneaos.ui.Loaded.Loading,
                            pageFailed = pageState is com.past9.phoneaos.ui.Loaded.Failed)
                    }
                }
                composable("page/{id}") { e ->
                    val id = e.arguments?.getString("id")?.toLongOrNull()
                    // Retry bumps the key, so a failed read can be asked again instead of looking like a deleted page.
                    var pageTry by remember(id) { mutableIntStateOf(0) }
                    val pageState = com.past9.phoneaos.ui.rememberLoad(id, dataDb, pageTry) { id?.let { dataDb.memory().get(it) } }
                    val page = when (val s = pageState) {
                        is com.past9.phoneaos.ui.Loaded.Ready -> s.value
                        else -> null
                    }
                    val backlinks = com.past9.phoneaos.ui.rememberLoaded(page?.id, page?.updatedAt) { page?.let { memoryStore.backlinks(it, 0, com.past9.phoneaos.data.MemoryLimits.BACKLINK_PAGE).rows } ?: emptyList() }
                    val known = com.past9.phoneaos.ui.rememberLoaded(page?.id, page?.body) { page?.let { memoryStore.titlesFor(it) } ?: emptySet() }
                    com.past9.phoneaos.ui.screens.WikiPageScreen(page, backlinks ?: emptyList(), known ?: emptySet(), onBack = { nav.popBackStack() },
                        onOpenTitle = { t -> scope.launch {
                            val target = memoryStore.titleMatches(t, 1).firstOrNull()
                            if (target != null) nav.navigate("page/${target.id}") else { g.runtime.send("Start a memory page about $t with what you know."); nav.openChat() }
                        } },
                        onSave = { m, allowDuplicate, done -> scope.launch { done(ops.saveMemory(m, allowDuplicate)) } },
                        onDelete = { rows, done ->
                            scope.launch {
                                val row = rows.first()
                                val result = ops.deleteMemory(row.id)
                                if (result is com.past9.phoneaos.data.MemoryDeleteResult.Deleted) {
                                    nav.popBackStack()
                                    com.past9.phoneaos.ui.AppNotice.say(getString(R.string.memory_forgotten), getString(R.string.ui_undo), 10_000) {
                                        scope.launch { if (!ops.restoreMemory(row)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict)) }
                                    }
                                }
                                done(result)
                            } },
                        onAsk = { p -> g.runtime.send(p); nav.openChat() }, linked = remote != null, loading = pageState is com.past9.phoneaos.ui.Loaded.Loading, failed = pageState is com.past9.phoneaos.ui.Loaded.Failed, onRetry = { pageTry++ })
                }
                composable("agents") {
                    val teamProfiles by g.runtime.profiles.profiles.collectAsStateWithLifecycle()
                    val pinnedTeam by g.runtime.pins.agents.collectAsStateWithLifecycle()
                    com.past9.phoneaos.ui.screens.AgentsScreen(
                        teamProfiles, pinnedTeam,
                        com.past9.phoneaos.ui.screens.AgentTeamActions(
                            onAdd = { p -> g.runtime.profiles.create(p.name, p.accounts, p.color, p.role, p.instructions, p.memoryScope, p.model, p.avatar, p.enabled) },
                            onSave = { p -> g.runtime.profiles.update(p) },
                            onDelete = { id -> g.runtime.profiles.delete(id) },
                            onToggle = { p, on -> g.runtime.profiles.setEnabled(p.id, on) },
                            onTogglePinned = { a, on -> g.runtime.pins.setEnabled(a.id, on) },
                            onDropPinned = { a -> g.runtime.pins.remove(a.id) },
                        ),
                        bottomPadding = listPad + navInset,
                    )
                }
                composable("routines") {
                    LaunchedEffect(Unit) { com.past9.phoneaos.remote.RemoteHub.session.value?.need("trigger") }
                    val routinesFlow = remember(dataDb) { dataDb.triggers().all() }
                    var routinesRetry by rememberSaveable { mutableIntStateOf(0) }
                    val routinesLoad = com.past9.phoneaos.ui.rememberFlowLoad(routinesFlow, routinesRetry to dataDb)
                    // The route's own Ready value is the list it draws: a failed read or retry is visible here, not
                    // only in the Loading/Failed flags while an unrelated outer flow feeds the rows.
                    val routeRoutines = ((routinesLoad as? com.past9.phoneaos.ui.FlowLoad.Ready)?.value ?: routines)
                        .filter { it.kind != com.past9.phoneaos.cards.CardScripts.KIND && it.kind != com.past9.phoneaos.triggers.Wakes.KIND }
                    RoutinesScreen(routeRoutines, bottomPadding = listPad + navInset,
                        loading = routinesLoad is com.past9.phoneaos.ui.FlowLoad.Loading,
                        error = (routinesLoad as? com.past9.phoneaos.ui.FlowLoad.Failed)?.let { it.message ?: "" },
                        onRetry = { routinesRetry++ }, actions = RoutineActions(
                        onBack = { nav.popBackStack() },
                        onToggle = { r -> ops.saveRoutine(r.copy(enabled = !r.enabled)) },
                        onRunNow = { r -> ops.runRoutine(r.id) },
                        onDelete = { r ->
                            ops.deleteRoutine(r.id)
                            com.past9.phoneaos.ui.AppNotice.say(getString(R.string.routine_deleted), getString(R.string.ui_undo), 10_000) {
                                scope.launch { if (!ops.restoreRoutine(r)) com.past9.phoneaos.ui.AppNotice.say(getString(R.string.ui_undo_conflict)) }
                            }
                        },
                        onSave = { r -> ops.saveRoutine(r) },
                    ), serverLinked = com.past9.phoneaos.server.ServerLink(g.settings).configured)
                }
                composable("activity") {
                    val now = remember { System.currentTimeMillis() }
                    val events = com.past9.phoneaos.ui.rememberLoaded { g.db.agentEvents().recent(200) }
                    val status = com.past9.phoneaos.ui.rememberLoaded {
                        val policy = com.past9.phoneaos.policy.PolicyStore(g.settings)
                        val doc = policy.document()
                        val pending = com.past9.phoneaos.policy.ApprovalStore(g.settings).list().count { it.state == "pending" }
                        val recent = g.db.agentEvents().recent(200)
                        com.past9.phoneaos.ui.screens.ActivityStatus(
                            policyVersion = doc.version,
                            policyRules = doc.rules.size,
                            paused = policy.paused("global"),
                            pendingApprovals = pending,
                            externalRequests = recent.count { it.kind == "policy" || it.kind == "checkout" },
                        )
                    }
                    val server = com.past9.phoneaos.ui.rememberLoadedOrNull {
                        val link = com.past9.phoneaos.server.ServerLink(g.settings)
                        if (!link.configured) null else runCatching {
                            val client = com.past9.phoneaos.server.ServerClient()
                            val end = System.currentTimeMillis()
                            val report = link.activity(end - 7L * 24 * 60 * 60 * 1000, end)
                            val approvals = com.past9.phoneaos.policy.ServerApprovals.list(link, client)
                            val pending = approvals.count { it.state == "pending" }
                            val denials = report.optJSONObject("summary")?.optInt("denialsCount", 0) ?: 0
                            com.past9.phoneaos.ui.screens.ActivityServerSnapshot(report, pending, pending + denials, null)
                        }.getOrElse { e ->
                            com.past9.phoneaos.ui.screens.ActivityServerSnapshot(error = e.message ?: e.javaClass.simpleName)
                        }
                    }
                    ActivityScreen(
                        events = events,
                        now = now,
                        onBack = { nav.popBackStack() },
                        onOpen = { route -> if (route == "chat") nav.openChat() else nav.navigate(route) },
                        policyVersion = status?.policyVersion,
                        policyRules = status?.policyRules ?: 0,
                        paused = status?.paused ?: false,
                        pendingApprovals = (status?.pendingApprovals ?: 0) + (server?.pendingApprovals ?: 0),
                        externalRequests = (status?.externalRequests ?: 0) + (server?.externalRequests ?: 0),
                        onOpenRooms = { nav.navigate("rooms") },
                        serverActivity = server?.report,
                        serverError = server?.error,
                    )
                }
                composable("connections") {
                    // Read when the screen opens and when he comes back from the sign-in in the browser; never in the background.
                    val routeLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                    val lifeState = routeLifecycle.currentStateFlow.collectAsStateWithLifecycle().value
                    LaunchedEffect(lifeState) { if (lifeState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) refreshConnections() }
                    // One status read at a time, every 5s, only while this screen is resumed; each attempt stops at its expiry.
                    LaunchedEffect(lifeState) {
                        if (!lifeState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@LaunchedEffect
                        routeLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                            while (true) {
                                val now = System.currentTimeMillis()
                                pendingStore.all().forEach { p ->
                                    val poll = com.past9.phoneaos.connections.pollPendingAuth(p, now) { pendingCheck(g, p) }
                                    when (poll) {
                                        is com.past9.phoneaos.connections.PendingAuthPoll.Active -> {
                                            pendingStore.remove(p.toolkit, p.accountId)
                                            if (!conn.remote) justConnected = com.past9.phoneaos.data.AccountRef(poll.accountId, p.toolkit, com.past9.phoneaos.tools.AppCatalog.name(p.toolkit))
                                            refreshConnections()
                                        }
                                        com.past9.phoneaos.connections.PendingAuthPoll.Expired -> pendingStore.remove(p.toolkit, p.accountId)
                                        else -> Unit
                                    }
                                }
                                conn = conn.copy(pendingAuth = pendingStore.all())
                                kotlinx.coroutines.delay(com.past9.phoneaos.connections.PendingAuthStore.POLL_MS)
                            }
                        }
                    }
                    pendingRemote?.let { (slug, profs) ->
                        // One slide-up sheet of the computer's profiles. 'No profile' IS General (an account in no profile is
                        // in General), so it is offered once, as General.
                        com.past9.phoneaos.ui.ChoiceSheet(androidx.compose.material.icons.Icons.Rounded.Apps, com.past9.phoneaos.tools.AppCatalog.name(slug), getString(R.string.main_which_profile),
                            com.past9.phoneaos.ui.screens.profileChoices(profs, this@MainActivity),
                            onPick = { c -> pendingRemote = null; com.past9.phoneaos.remote.RemoteHub.session.value?.let { rs -> scope.launch {
                                runCatching { rs.connectApp(slug, c.id) }.onSuccess { url ->
                                    val now = System.currentTimeMillis()
                                    val p = com.past9.phoneaos.connections.PendingAuth("", slug, url, now, now + com.past9.phoneaos.connections.PendingAuthStore.TTL_MS)
                                    runCatching { pendingStore.put(p) }.onSuccess { conn = conn.copy(pendingAuth = pendingStore.all(), error = null); open(url) }
                                }.onFailure { conn = conn.copy(error = getString(R.string.main_remote_signin_failed, it.message)) }
                            } } },
                            onDismiss = { pendingRemote = null }, line = getString(R.string.main_which_profile_line))
                    }
                    var paypalLabel by remember { mutableStateOf(g.settings.paypal()?.let { "Sandbox · " + it.clientId.take(6) + "…" }) }
                    val machines by g.runtime.machines.store.machines.collectAsStateWithLifecycle()
                    val learnedApps by g.runtime.learned.apps.collectAsStateWithLifecycle()
                    // Re-read on every return to this screen: the user may have just switched All files access on.
                    val resumed = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle().value
                    val phoneFiles = com.past9.phoneaos.ui.rememberLoaded(resumed) { com.past9.phoneaos.tools.phoneFilesAllowed() } ?: false
                    ConnectionsScreen(conn.copy(machines = machines, phoneFiles = phoneFiles, profiles = profileList, rules = accountRules, browserProfiles = settings.browserProfiles, learned = if (conn.remote) conn.learned else learnedApps, miniApps = miniApps, paypal = paypalLabel), bottomPadding = listPad, actions = ConnectionsActions(
                        onMiniApps = { nav.navigate("miniapps") { launchSingleTop = true } }, onLinkedDevices = { nav.navigate("linked") { launchSingleTop = true } },
                        profile = profileActions,
                        onTrustLearned = { id, on -> g.runtime.learned.setTrusted(id, on) },
                        onRemoveLearned = { id -> g.runtime.learned.remove(id) },
                        learnedEdit = com.past9.phoneaos.ui.screens.LearnedEdit({ id, name -> g.runtime.learned.rename(id, name) }, { id, tool, with -> g.runtime.learned.replaceTool(id, tool, with) }),
                        onTeach = { what -> g.runtime.send("Teach yourself this web app so you can use it without clicking through it every time: $what. Read webapp_guide first, check webapp_list, then map it in the browser and save the tools you write with webapp_save."); nav.openChat() },
                        onKeepOne = { keep, remove -> scope.launch {
                            val ck = g.settings.composioKey()?.trim()
                            // Only work that really left the service is forgotten here: a failed disconnect keeps its
                            // account, its rules and its profiles, and is named in the message at the end.
                            val failed = mutableListOf<String>()
                            remove.forEach { c ->
                                val done = runCatching {
                                    if (ck != null && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) com.past9.phoneaos.tools.ComposioConnect.disconnect(ck, c.toolkit, c.id)
                                    else g.runtime.composio.disconnect(c.id)
                                }
                                if (done.isFailure) { failed += c.label.ifBlank { c.toolkit }; return@forEach }
                                // The copy's profiles and rules move to the one that stays, then its local row goes.
                                ps.profilesWith(c.id).forEach { p -> ps.setMember(p.id, keep.ref(), true) }
                                val mine = ps.rules(c.id)
                                if (ps.rules(keep.id) == com.past9.phoneaos.data.AccountRules.DEFAULT && mine != com.past9.phoneaos.data.AccountRules.DEFAULT) ps.setRules(keep.id, mine)
                                ps.forgetAccount(c.id)
                            }
                            if (failed.isNotEmpty()) conn = conn.copy(error = getString(R.string.conn_keep_one_partial, failed.joinToString(", ")))
                            refreshConnections()
                        } },
                        onNotifications = { nav.navigate("notifications") },
                        onBack = { nav.popBackStack() },
                        onSaveKey = { k -> saveComposio(g, k).also { if (it == null) refreshConnections() } },
                        onRemoveKey = { g.settings.setComposioKey(null); conn = ConnectionsState(hasKey = false) },
                        onLoadCatalog = { com.past9.phoneaos.remote.RemoteHub.session.value?.let { rs -> scope.launch { runCatching { rs.appCatalog() }.onSuccess { c -> conn = conn.copy(consumer = true, toolkits = (c + conn.toolkits).distinctBy { it.slug }) } } } },
                        onSavePayPal = { id, secret ->
                            // Prove the pair works (a token call to the sandbox) before keeping it.
                            val probe = com.past9.phoneaos.paypal.PayPalApi({ com.past9.phoneaos.paypal.PayPalCreds(id, secret) })
                            val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { probe.accessToken() }.exceptionOrNull() }
                            if (err != null) err.message ?: "PayPal didn't accept those." else { g.settings.setPayPal(id, secret); paypalLabel = "Sandbox · " + id.take(6) + "…"; null }
                        },
                        onRemovePayPal = { g.settings.setPayPal(null, null); paypalLabel = null },
                        onConnect = { slug -> scope.launch {
                            val linkedRs = com.past9.phoneaos.remote.RemoteHub.session.value
                            if (linkedRs != null) {
                                // The computer starts the sign-in; its link opens here, and completion stays on the computer.
                                val profs = runCatching { linkedRs.agentProfiles() }.getOrDefault(emptyList())
                                if (profs.isNotEmpty()) pendingRemote = slug to profs
                                else runCatching { linkedRs.connectApp(slug, "") }.onSuccess { url ->
                                    val now = System.currentTimeMillis()
                                    val p = com.past9.phoneaos.connections.PendingAuth("", slug, url, now, now + com.past9.phoneaos.connections.PendingAuthStore.TTL_MS)
                                    runCatching { pendingStore.put(p) }.onSuccess { conn = conn.copy(pendingAuth = pendingStore.all(), error = null); open(url) }
                                }.onFailure { conn = conn.copy(error = getString(R.string.main_remote_signin_failed, it.message)) }
                                return@launch
                            }
                            val ck = g.settings.composioKey()?.trim()
                            val start = if (ck != null && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) {
                                runCatching { com.past9.phoneaos.tools.ComposioConnect.connectLink(ck, slug) }
                            } else runCatching { g.runtime.composio.connect(slug) }
                            start.onSuccess { st ->
                                val now = System.currentTimeMillis()
                                val p = com.past9.phoneaos.connections.PendingAuth(st.accountId, slug, st.redirectUrl, now, now + com.past9.phoneaos.connections.PendingAuthStore.TTL_MS)
                                // Persist before the browser opens: a restart can resume or expire it honestly.
                                runCatching { pendingStore.put(p) }.onSuccess {
                                    conn = conn.copy(pendingAuth = pendingStore.all(), error = null)
                                    open(st.redirectUrl)
                                }.onFailure { conn = conn.copy(error = it.message) }
                            }.onFailure { conn = conn.copy(error = it.message) }
                        } },
                        onResumePending = { p ->
                            val url = pendingStore.resumeUrl(p)
                            if (url == null) {
                                pendingStore.remove(p.toolkit, p.accountId)
                                conn = conn.copy(pendingAuth = pendingStore.all())
                            } else open(url)
                        },
                        onCheck = { c ->
                            // Read-only: status/list reads only, never connect, disconnect or a rule change.
                            suspend fun match(list: List<com.past9.phoneaos.tools.Connection>): com.past9.phoneaos.connections.ConnectionCheckResult {
                                val hit = list.firstOrNull { c.id.isNotBlank() && it.id == c.id } ?: list.firstOrNull { it.toolkit == c.toolkit }
                                    ?: return com.past9.phoneaos.connections.ConnectionCheckResult.Failed(null)
                                return when (hit.status.uppercase()) {
                                    "ACTIVE" -> com.past9.phoneaos.connections.ConnectionCheckResult.Active(hit)
                                    "INITIATED", "INITIALIZING" -> com.past9.phoneaos.connections.ConnectionCheckResult.Pending
                                    else -> com.past9.phoneaos.connections.ConnectionCheckResult.Failed(hit.status)
                                }
                            }
                            val linked = com.past9.phoneaos.remote.RemoteHub.session.value
                            if (linked != null) {
                                runCatching { linked.connectedApps().first }.fold({ match(it) }, { com.past9.phoneaos.connections.ConnectionCheckResult.Failed(it.message) })
                            } else {
                                val ck = g.settings.composioKey()?.trim()
                                if (ck == null) com.past9.phoneaos.connections.ConnectionCheckResult.Failed(null)
                                else {
                                    val result = runCatching {
                                        if (com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) com.past9.phoneaos.tools.ComposioConnect.accounts(ck, listOf(c.toolkit))[c.toolkit].orEmpty()
                                            .map { com.past9.phoneaos.tools.Connection(it.id, it.slug, it.status, it.label) }
                                        else g.runtime.composio.connections()
                                    }
                                    result.fold({ match(it) }, { com.past9.phoneaos.connections.ConnectionCheckResult.Failed(it.message) })
                                }
                            }
                        },
                        onDisconnect = { c -> scope.launch {
                            val ck = g.settings.composioKey()?.trim()
                            val done = runCatching {
                                if (ck != null && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) com.past9.phoneaos.tools.ComposioConnect.disconnect(ck, c.toolkit, c.id)
                                else g.runtime.composio.disconnect(c.id)
                            }
                            // A disconnect that failed leaves the account, its rules and its profiles in place: an app
                            // that still works on the service must not vanish from this phone's list.
                            if (done.isSuccess) { ps.forgetAccount(c.id); refreshConnections() }
                            else conn = conn.copy(error = done.exceptionOrNull()?.message ?: getString(R.string.ui_action_failed))
                        } },
                        machine = machineActions(g),
                        onAllowPhoneFiles = { com.past9.phoneaos.tools.openAllFilesSettings(this@MainActivity) },
                        onSearchAll = { q -> scope.launch {
                            val linkedRs = com.past9.phoneaos.remote.RemoteHub.session.value
                            if (linkedRs != null) {
                                conn = conn.copy(searching = true)
                                val hits = runCatching { linkedRs.searchApps(q) }.getOrDefault(emptyList())
                                conn = conn.copy(searching = false, searched = q, toolkits = (conn.toolkits + hits).distinctBy { it.slug }, hits = hits.map { it.slug }.toSet())
                                return@launch
                            }
                            val ck = g.settings.composioKey()?.trim() ?: return@launch
                            conn = conn.copy(searching = true, error = null)
                            runCatching { com.past9.phoneaos.tools.ComposioConnect.searchApps(ck, q) }.onSuccess { found ->
                                conn = conn.copy(searching = false, searched = q, hits = found.map { it.first.slug }.toSet(), toolkits = (conn.toolkits + found.map { it.first }).distinctBy { it.slug })
                                if (found.any { it.second }) refreshConnections() // a connected app we didn't know about: fetch its account
                            }.onFailure { conn = conn.copy(searching = false, searched = q, error = getString(R.string.main_search_failed, it.message)) }
                        } },
                        onRefresh = { refreshConnections() }, onOpenUrl = ::open,
                        onAllowNotifications = { if (com.past9.phoneaos.system.Background.canAskNotifications(this@MainActivity)) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else com.past9.phoneaos.system.Background.openNotificationSettings(this@MainActivity) },
                    ))
                }
                composable("settings") {
                    var runtimeBump by remember { mutableIntStateOf(0) }
                    var tokenBump by remember { mutableIntStateOf(0) }
                    var problemsBump by remember { mutableIntStateOf(0) }
                    val info = com.past9.phoneaos.ui.rememberLoaded(runtimeBump) { sub.info() }
                    val automation = com.past9.phoneaos.ui.rememberLoaded(tokenBump) {
                        com.past9.phoneaos.ui.screens.AutomationInfo(
                            url = g.automation.url.ifBlank { "http://127.0.0.1:" + g.settings.automationPort() },
                            token = g.settings.automationToken(),
                            allowed = g.settings.automationAllowed(),
                            running = g.automation.running,
                        )
                    }
                    val language = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.system.AppLocale.current(this@MainActivity) } ?: ""
                    // peek() is null when nothing is handed off; loading draws the row's own subtitle, so both are "no line".
                    val handoff = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.handoff.HandoffStore.peek(this@MainActivity) ?: "" }?.takeIf { it.isNotBlank() }
                    val problems = com.past9.phoneaos.ui.rememberLoaded(problemsBump) {
                        val hasPlaces = runCatching { kotlinx.coroutines.runBlocking { g.db.places().places().isNotEmpty() } }.getOrDefault(false)
                        com.past9.phoneaos.system.Background.problems(com.past9.phoneaos.system.Background.check(this@MainActivity), this@MainActivity, hasPlaces = hasPlaces)
                    }
                    val screensOn = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.screen.Screens.on(this@MainActivity) }
                    val nextOnlyOn = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.focusNextOnly() }
                    val spokenOn = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.speakAlerts() }
                    val morningOn = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.morningSummary() }
                    val morningAt = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.morningSummaryAt() }
                    val assistantHeld = com.past9.phoneaos.ui.rememberLoaded(Unit) { com.past9.phoneaos.assist.AssistRole.held(this@MainActivity) }
                    val weekStartDay = com.past9.phoneaos.ui.rememberLoaded(Unit) { g.settings.habitWeekStart() }
                    val languageLines = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                        com.past9.phoneaos.system.AppLocale.choices.filter { it.machine }.associate { it.tag to com.past9.phoneaos.system.AppLocale.machineLine(this@MainActivity, it.tag) }
                    }.orEmpty()
                    val serverLoaded = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                        val l = com.past9.phoneaos.server.ServerLink(g.settings)
                        if (l.configured) (l.url ?: "") to true else null to false
                    }
                    val pausedNow = com.past9.phoneaos.ui.rememberLoaded(Unit) {
                        com.past9.phoneaos.policy.PolicyStore(g.settings).paused("global")
                    }
                    val linkedLine = com.past9.phoneaos.remote.RemoteHub.link.collectAsStateWithLifecycle().value.let { l ->
                        when { l == null -> getString(R.string.main_linked_none); l.on -> getString(R.string.main_linked_using, l.nodeName.ifBlank { getString(R.string.main_your_computer) }); else -> getString(R.string.main_linked_own, l.nodeName.ifBlank { getString(R.string.main_a_computer) }) } }
                    val acts = remember(g, nav, language, linkedLine) { SettingsActions(
                        onBack = { nav.popBackStack() },
                        setUserName = g.settings::setUserName, setAgentName = g.settings::setAgentName,
                        setMode = g.settings::setMode, setProvider = g.settings::setProvider, setModel = g.settings::setModel, setHelperModel = g.settings::setHelperModel,
                        onChangeKey = { nav.navigate("key") }, setSpeak = g.settings::setSpeakReplies,
                        onClaudeSetup = { nav.navigate("sub") },
                        onDeleteRuntime = {
                            // Files: off the main thread, and only the Boolean result decides whether the sheet closes.
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sub.delete() }.also { if (it) runtimeBump++ }
                        },
                        onStyle = { nav.navigate("style") },
                        onModel = { openModels() }, onHelperModel = { openModels(forHelpers = true) },
                        voice = VoiceActions(
                            setTts = { p, v -> g.settings.setTts(p, v) }, setKey = { p, k -> g.settings.setVoiceKey(p, k) },
                            hasKey = { p -> g.settings.voiceKey(p) != null }, setSpeak = g.settings::setSpeakReplies, setLive = g.settings::setLive, setAutoPlay = g.settings::setAutoPlayEarphones,
                            openSystemVoiceSettings = {
                                listOf(
                                    Intent("com.android.settings.TTS_SETTINGS"),
                                    Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                                    Intent(android.provider.Settings.ACTION_SETTINGS),
                                ).any { i -> runCatching { startActivity(i); true }.getOrDefault(false) }
                            },
                            preview = { g.speak(if (g.settings.state.value.userName.isBlank()) getString(R.string.main_voice_preview_anon) else getString(R.string.main_voice_preview, g.settings.state.value.userName)) }),
                        onChooseSub = { k ->
                            if (k == com.past9.phoneaos.data.SubKind.OPENCODE) { g.settings.setProvider(Provider.OPENCODE_GO); nav.navigate("key") }
                            else { g.settings.setSubKind(k); nav.navigate("sub") } },
                        onPinHome = { com.past9.phoneaos.system.Identity.pinNamedShortcut(this@MainActivity, g.settings.state.value.agentName, g.settings.state.value.mascot, g.settings.state.value.accent) },
                        onClearChat = { startNewChat() },
                        onResetAll = { scope.launch { g.automation.stop(); g.runtime.stop(); g.db.clearAllTables(); g.settings.resetAll() } },
                        onBattery = { runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } },
                        language = language,
                        setLanguage = { com.past9.phoneaos.system.AppLocale.set(this@MainActivity, it) },
                        onLinked = { nav.navigate("linked") },
                        onRecordings = { nav.navigate("recordings?box=main") },
                        onPlaces = { nav.navigate(Routes.Places) },
                        linkedLine = linkedLine,
                        onServer = { nav.navigate("server") },
                        onMail = { nav.navigate("mail") },
                        onLibrary = { nav.navigate("library") },
                        onSentinels = { nav.navigate("sentinels") },
                        onGuardian = { nav.navigate("guardian") },
                        onServerConnections = { nav.navigate("server-connections") },
                        onMeetings = { nav.navigate("meetings") },
                        onRooms = { nav.navigate("rooms") },
                        onRemoteBrowser = { nav.navigate("remote-browser") },
                        onVault = { nav.navigate("vault") },
                        onAutonomy = { nav.navigate("autonomy") },
                        onAutonomyApprovals = { nav.navigate("autonomy") },
                        setAutomationAllowed = { on -> g.settings.setAutomationAllowed(on) },
                        rotateAutomationToken = { g.settings.rotateAutomationToken() },
                        macro = com.past9.phoneaos.ui.screens.MacroActions(
                            allowlist = g.settings::macroAllowlistText, setAllowlist = g.settings::setMacroAllowlistText,
                            webhookOn = g.settings::macroWebhookOn, setWebhookOn = g.settings::setMacroWebhookOn,
                            webhookId = g.settings::macroWebhookId, setWebhookId = g.settings::setMacroWebhookId,
                            intents = g.settings::intentAllowlistText, setIntents = g.settings::setIntentAllowlistText,
                            testMaps = { com.past9.phoneaos.automation.IntentSender(this@MainActivity) { true }.send(com.past9.phoneaos.automation.IntentSpec(
                                com.past9.phoneaos.automation.IntentRules.ACTIVITY, Intent.ACTION_VIEW, data = "geo:0,0?q=Sandton+City")) },
                            test = { name -> com.past9.phoneaos.automation.MacroSender(this@MainActivity).broadcast(com.past9.phoneaos.automation.MacroCall(name, v1 = "hello")) },
                        ),
                        media = com.past9.phoneaos.ui.screens.MediaAppsActions(
                            rows = {
                                val deps = com.past9.phoneaos.media.AndroidMediaDeps(this@MainActivity)
                                val now = (deps.sessions() as? com.past9.phoneaos.media.Sessions.Ok)?.list.orEmpty().map { it.pkg }.toSet()
                                deps.installed().filter { it.any }.map { com.past9.phoneaos.ui.screens.MediaAppRow.of(it, it.pkg in now) }.sortedBy { it.label.lowercase() }
                            },
                            music = { g.settings.mediaDefault(false).orEmpty() }, setMusic = { g.settings.setMediaDefault(false, it) },
                            video = { g.settings.mediaDefault(true).orEmpty() }, setVideo = { g.settings.setMediaDefault(true, it) },
                            hasSessionAccess = { this@MainActivity.packageName in androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this@MainActivity) },
                            openSessionAccess = { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                        ),
                        routing = com.past9.phoneaos.ui.screens.RoutingActions(
                            accounts = g.settings::accounts,
                            models = { p -> val st = g.settings.state.value; val mine = p == st.provider
                                com.past9.phoneaos.agent.ModelCatalog.forKey(this@MainActivity, p, g.settings.apiKey(p).orEmpty(), if (mine) st.baseUrl else p.baseUrl, mine && st.allowHttp) },
                            // Retry runs the same config-aware catalogue read, never a different provider or default.
                            retry = { p -> val st = g.settings.state.value; val mine = p == st.provider
                                com.past9.phoneaos.agent.ModelCatalog.forKey(this@MainActivity, p, g.settings.apiKey(p).orEmpty(), if (mine) st.baseUrl else p.baseUrl, mine && st.allowHttp) },
                            set = g.settings::setRoute, clear = g.settings::clearRoute,
                            onAddKey = { nav.navigate("key") },
                        ),
                        browser = com.past9.phoneaos.ui.screens.BrowserSettingsActions(
                            origins = g.settings::isolatedOrigins,
                            addOrigin = { typed -> g.settings.addIsolatedOriginTyped(typed).also { if (it == null) com.past9.phoneaos.browser.BrowserService.applyIsolation(g.settings.isolatedOrigins()) } },
                            removeOrigin = { origin ->
                                g.settings.removeIsolatedOrigin(origin)
                                com.past9.phoneaos.browser.BrowserService.applyIsolation(g.settings.isolatedOrigins())
                            },
                            // The sheet owns the 10-second undo; a newer list keeps its state and reports the conflict.
                            canRestore = { true },
                            restoreOrigin = { origin, index ->
                                g.settings.restoreIsolatedOriginAt(origin, index).also { if (it) com.past9.phoneaos.browser.BrowserService.applyIsolation(g.settings.isolatedOrigins()) }
                            },
                            callVoiceOn = g.settings::callBridgeOn,
                            setCallVoiceOn = { on -> g.settings.setCallBridgeOn(on); com.past9.phoneaos.browser.BrowserService.applyCallBridge(on) },
                            testNumbers = g.settings::callTestNumbers,
                            addTestNumber = { typed -> g.settings.addCallTestNumberTyped(typed) },
                            removeTestNumber = g.settings::removeCallTestNumber,
                            canRestoreTestNumber = { true },
                            restoreTestNumber = { number, index, wasOn -> g.settings.restoreCallTestNumber(number, index, wasOn) },
                            testCallingOn = g.settings::callTestOn, setTestCallingOn = { on -> g.settings.setCallTestOn(on) },
                        ),
                    ) }
                    val loaders = remember(acts) {
                        com.past9.phoneaos.ui.screens.SettingsLoaders(
                            macro = { com.past9.phoneaos.ui.screens.MacroRulesUi.allowedLine(g.settings.macroAllowlistText(), g.settings.intentAllowlistText(), this@MainActivity) },
                            media = { com.past9.phoneaos.ui.screens.MediaAppsUi.line(acts.media.rows(), acts.media.music(), acts.media.video(), this@MainActivity) },
                            browser = { g.settings.isolatedOrigins() },
                        )
                    }
                    val pendingSection by com.past9.phoneaos.ui.screens.SettingsNav.pending.collectAsStateWithLifecycle()
                    SettingsScreen(
                        settings, info, BuildConfig.VERSION_NAME, acts,
                        automation = automation ?: com.past9.phoneaos.ui.screens.AutomationInfo(),
                        lines = com.past9.phoneaos.ui.screens.SettingsLines(
                            handoff = handoff, problems = problems, screensOn = screensOn,
                            assistantHeld = assistantHeld, languageLines = languageLines,
                            nextOnly = nextOnlyOn,
                            spoken = spokenOn,
                            morning = morningOn,
                            morningAt = morningAt,
                            weekStartDay = weekStartDay,
                            serverConfigured = serverLoaded?.second,
                            serverAddress = serverLoaded?.first,
                            paused = pausedNow,
                        ),
                        loaders = loaders,
                        onReload = { problemsBump++; tokenBump++ },
                        focusSection = pendingSection,
                        onFocusHandled = { com.past9.phoneaos.ui.screens.SettingsNav.pending.value = null },
                    )
                }
                composable("linked") { com.past9.phoneaos.remote.LinkedDevicesScreen(onBack = { nav.popBackStack() }) }
                composable("server") {
                    com.past9.phoneaos.ui.screens.ServerSettingsRoute(onBack = { nav.popBackStack() })
                }
                composable("autonomy") {
                    com.past9.phoneaos.ui.screens.AutonomyRoute(onBack = { nav.popBackStack() })
                }
                composable("mail") {
                    com.past9.phoneaos.ui.screens.MailRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("library") {
                    com.past9.phoneaos.ui.screens.LibraryRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("sentinels") {
                    com.past9.phoneaos.ui.screens.SentinelRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("guardian") {
                    com.past9.phoneaos.ui.screens.GuardianRoute(onBack = { nav.popBackStack() })
                }
                composable("server-connections") {
                    com.past9.phoneaos.ui.screens.ServerConnectionsRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("meetings") {
                    com.past9.phoneaos.ui.screens.MeetingRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("rooms") {
                    com.past9.phoneaos.ui.screens.RoomsRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("remote-browser") {
                    com.past9.phoneaos.ui.screens.RemoteBrowserRoute(onBack = { nav.popBackStack() }, onOpenServer = { nav.navigate("server") { launchSingleTop = true } })
                }
                composable("vault") {
                    com.past9.phoneaos.ui.screens.VaultRoute(onBack = { nav.popBackStack() })
                }
                composable("link") {
                    // The pairing offer drawn inside the shell; either way out clears it and returns to where the user was.
                    androidx.activity.compose.BackHandler {
                        com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = null
                        nav.popBackStack()
                    }
                    com.past9.phoneaos.remote.LinkScreen(
                        onBack = { com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = null; nav.popBackStack() },
                        onLinked = { com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = null; nav.popBackStack() },
                        offerText = offer.orEmpty(),
                    )
                }
                composable("key") {
                    // Changing the key of an Other server: its address and model are already filled in. Continue commits
                    // the validated draft once; nothing is written before that check passes.
                    val other = settings.provider == Provider.CUSTOM
                    val draft = com.past9.phoneaos.ui.screens.rememberProviderDraft(settings.provider,
                        if (other) settings.baseUrl else "", if (other) settings.model else "", if (other) settings.allowHttp else false)
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.systemBarsPadding().imePadding()) {
                            KeyStep(draft, onboardingActions(g) { nav.popBackStack() }) { nav.popBackStack() }
                        }
                    }
                }
                composable("finish-setup") {
                    Onboarding(g, onClose = { nav.popBackStack() }, start = com.past9.phoneaos.ui.screens.OnbStep.POWER, onExit = { nav.popBackStack() })
                }
                composable("sub") {
                    SubSetupFlow(g, settings.subKind, onBack = { nav.popBackStack() }, onDone = { nav.openChat() },
                        onUseKey = { g.settings.setMode(PowerMode.API_KEY); nav.navigate("key") }, modelLabel = modelLabel, onModel = { openModels() })
                }
                composable("call") {
                    val cst by g.call.state.collectAsStateWithLifecycle()
                    CallScreen(settings.agentName, cst, onMute = { g.call.toggleMute() }, onEnd = { g.call.end(); nav.popBackStack() }, onStart = { g.call.start() }, onRoute = { g.call.nextRoute() }, onStopSpeaking = { g.call.stopSpeaking() },
                        actions = items.filter { it.kind == "activity" && it.createdAt >= g.call.callStart && g.call.callStart > 0 }.map { it.text },
                        // Any card waiting on him (a question or an approval, from the agent or a helper), linked or not.
                        question = com.past9.phoneaos.voice.CallController.openQuestion(items),
                        onAnswer = { id, o -> g.runtime.answer(id, o) },
                        onQuestionSubmit = questionSubmit,
                        onBrowser = { nav.navigate("browser") { launchSingleTop = true } })
                }
                composable("style") {
                    com.past9.phoneaos.ui.SubScreen(androidx.compose.ui.res.stringResource(R.string.main_style_title), androidx.compose.ui.res.stringResource(R.string.main_style_sub), { nav.popBackStack() }) { pad ->
                        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 48.dp)) {
                            StylePicker(settings.userName, settings.agentName, settings.accent, settings.mascot, g.settings::setAccent, g.settings::setMascot)
                        }
                    }
                }
                composable("miniapps") {
                    com.past9.phoneaos.miniapps.MiniAppsScreen(miniApps, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("miniapp/$it") },
                        onPin = { id, on -> g.scope.launch { runCatching { com.past9.phoneaos.miniapps.MiniAppsHub.pin(id, on) } } })
                }
                composable("miniapp/{id}") { e ->
                    com.past9.phoneaos.miniapps.MiniAppFrame(e.arguments?.getString("id").orEmpty(), miniApps, androidx.compose.foundation.isSystemInDarkTheme(), settings.accent, onBack = { nav.popBackStack() })
                }
                composable("browser") {
                    val engines by BrowserService.live.collectAsStateWithLifecycle()
                    BrowserScreen(engines, settings.browserProfiles, BrowserActions(
                        onClose = { nav.popBackStack() },
                        onHandBack = { target, key ->
                            val engineUrl = key?.let { engines[it]?.page?.value?.url }.orEmpty()
                            when (val v = com.past9.phoneaos.browser.BrowserHandoffNav.shared.validateCurrent(
                                target, key,
                                { engineKey -> com.past9.phoneaos.browser.BrowserService.existing(engineKey.substringBefore('/'), engineKey.substringAfter('/')) != null },
                                engineUrl, items,
                            )) {
                                is com.past9.phoneaos.browser.HandoffValidation.Valid -> {
                                    g.runtime.answer(v.questionId, "Done")
                                    com.past9.phoneaos.browser.BrowserHandoffNav.shared.clear(target)
                                    nav.popBackStack()
                                }
                                is com.past9.phoneaos.browser.HandoffValidation.Invalid -> com.past9.phoneaos.ui.AppNotice.say(
                                    getString(when (v.reason) {
                                        com.past9.phoneaos.browser.HandoffFailure.PROFILE -> R.string.browser_handoff_profile
                                        com.past9.phoneaos.browser.HandoffFailure.ENGINE -> R.string.browser_handoff_engine
                                        com.past9.phoneaos.browser.HandoffFailure.URL -> R.string.browser_handoff_url
                                        com.past9.phoneaos.browser.HandoffFailure.HOST -> R.string.browser_handoff_host
                                        com.past9.phoneaos.browser.HandoffFailure.ACTIVE -> R.string.browser_handoff_active
                                        com.past9.phoneaos.browser.HandoffFailure.QUESTION -> R.string.browser_handoff_question
                                    }),
                                )
                            }
                        },
                        onProfile = { p -> scope.launch { runCatching { BrowserService.await(this@MainActivity, "main", p).goto("https://www.google.com") } } },
                        onAddProfile = { n -> g.settings.addBrowserProfile(n); scope.launch { runCatching { BrowserService.await(this@MainActivity, "main", n).goto("https://www.google.com") } } },
                        onWebBack = { k -> engines[k]?.let { e -> scope.launch { e.back() } } },
                        onWebForward = { k -> engines[k]?.let { e -> scope.launch { e.forward() } } },
                        onReload = { k -> engines[k]?.let { e -> scope.launch { e.reload() } } },
                        onOpenUrl = { k, url -> engines[k]?.let { e -> scope.launch { e.goto(url) } } },
                        onDismissError = { k -> engines[k]?.dismissError() },
                        onDismissNotice = { k -> engines[k]?.dismissNotice() },
                        onNoteToggle = { k, on -> engines[k]?.let { e -> scope.launch { BrowserService.setElementNote(e, on, userInitiated = true) } } },
                        onNoteDismiss = { k -> engines[k]?.clearElementNote() },
                        onElementNote = { _, message ->
                            mainBox.draft = (if (mainBox.draft.isBlank()) "" else mainBox.draft.trimEnd() + "\n\n") + message + "\n"
                            nav.popBackStack(); nav.openChat()
                        },
                        onTeachStart = { k -> engines[k]?.let { e -> scope.launch { BrowserService.startTeach(e, userInitiated = true, consent = true) } } },
                        onTeachStop = { k -> engines[k]?.let { e -> scope.launch {
                            val draft = BrowserService.stopTeach(e)
                            if (draft != null) {
                                g.runtime.proposeTaughtSkill(draft)
                                nav.popBackStack(); nav.openChat()
                            }
                        } } },
                    ), handoff = com.past9.phoneaos.browser.BrowserHandoffNav.shared.pending.collectAsStateWithLifecycle().value)
                }
            }
            }
            }
            justConnected?.let { a ->
                com.past9.phoneaos.ui.screens.AddToProfileSheet(a, conn.toolkits.firstOrNull { it.slug == a.slug }?.logo ?: com.past9.phoneaos.tools.AppCatalog.logo(a.slug),
                    accountRules[a.id] ?: com.past9.phoneaos.data.AccountRules.DEFAULT, profileList, profileActions) { justConnected = null }
            }
            cards.firstOrNull { it.id == openCard }?.let { c ->
                CardSheet(c, androidx.compose.foundation.isSystemInDarkTheme(), settings.accent, CardSheetActions(
                    onRefresh = { card -> refreshingCard = card.id; scope.launch {
                        val r = com.past9.phoneaos.cards.CardScripts.run(this@MainActivity, card)
                        g.cards.update(card.id) { x -> if (r.ok) x.withData(r.data!!) else x.copy(error = r.log.takeLast(400)) }
                        refreshingCard = null } },
                    onPin = { card, on -> g.cards.update(card.id) { it.copy(pinned = on) } },
                    onAsk = { card, text -> openCard = null; g.runtime.send("[About the card \"${card.title}\" (id ${card.id})] $text"); nav.openChat() },
                    onAct = { card, text -> g.runtime.sendQuiet("[About the card \"${card.title}\" (id ${card.id})] $text") },
                    onOpenLink = { url -> scope.launch { com.past9.phoneaos.system.UiBus.openInBrowser.emit(com.past9.phoneaos.system.UiBus.OpenInBrowser(url)) } },
                    onRun = { card, input -> val r = com.past9.phoneaos.cards.CardScripts.run(this@MainActivity, card, input)
                        if (r.ok) { g.cards.update(card.id) { it.withData(r.data!!) }; true to r.data!! } else false to org.json.JSONObject().put("error", r.log.takeLast(300)).toString() },
                ), onDismiss = { openCard = null }, refreshing = refreshingCard == c.id)
            }
            if (modelSheet && pickingHelper) HelperRosterSheet(
                if (onSub) modelList?.map { if (it.id.isBlank()) it.copy(name = getString(R.string.main_same_as_agent), note = getString(R.string.main_whatever_agent_runs)) else it } else modelList,
                modelErr, g.runtime.helperRoster().filter { settings.helperRoster.isNotEmpty() },
                onSave = { g.settings.setHelperRoster(it) }, onDismiss = { modelSheet = false }, kept = g.runtime.pins.agents.collectAsStateWithLifecycle().value,
                onRetry = { reloadModels() })
            else if (modelSheet) ModelPickerSheet(
                if (pickingHelper) androidx.compose.ui.res.stringResource(R.string.main_helper_model) else androidx.compose.ui.res.stringResource(R.string.main_provider_model, if (onSub) settings.subKind.label else settings.provider.label),
                if (pickingHelper && onSub) modelList?.map { if (it.id.isBlank()) it.copy(name = getString(R.string.main_same_as_agent), note = getString(R.string.main_helpers_use_agent)) else it } else modelList,
                when { pickingHelper && onSub -> settings.subHelperModel; pickingHelper -> settings.helperModel; onSub -> settings.subModel; else -> settings.model }, modelErr,
                onPick = { m ->
                    when { pickingHelper && onSub -> g.settings.setSubHelperModel(m.id); pickingHelper -> g.settings.setHelperModel(m.id); onSub -> g.settings.setSubModel(m.id); else -> g.settings.setModel(m.id) }
                    modelSheet = false
                }, onDismiss = { modelSheet = false },
                subtitle = if (pickingHelper) androidx.compose.ui.res.stringResource(R.string.main_helper_picker_sub) else null,
                onRetry = { openModels(pickingHelper) })
            LaunchedEffect(route) { if (route != "chat" && route?.startsWith("pchat") != true) { cameraOrigin = null } }
            cameraOrigin?.let { o ->
                com.past9.phoneaos.camera.CameraCard(o, onClosed = { cameraOrigin = null },
                    // The shot lands in the message box of the chat whose camera button opened it, as a photo he can
                    // remove. Nothing is sent and no words are written: he sends it himself, with or without words.
                    onUse = { path -> (boxFor ?: mainBox).addPhoto(path) },
                    onGallery = { cameraOrigin = null; composerTools.pickPhotos(boxFor ?: mainBox) })
            }
            // Keep the graph composed under the overlay: an empty stack is a state of the shell, not a reason
            // to throw the whole NavHost (and its saved state) away.
            if (started && backEntry == null) {
                com.past9.phoneaos.ui.screens.EmptyStackScreen(onReload = {
                    android.util.Log.i("Shell", "reload after empty stack")
                    runCatching { nav.navigate(com.past9.phoneaos.ui.ChatRoute) { popUpTo(0) } }
                })
            }
        }
        }
        }
    }

    /** The whole subscription setup (install, sign in, done), shared by Settings and onboarding. */
    @Composable
    private fun SubSetupFlow(g: Graph, kind: com.past9.phoneaos.data.SubKind, onBack: () -> Unit, onDone: () -> Unit, onUseKey: () -> Unit, modelLabel: String = "", onModel: () -> Unit = {}) {
        val scope = rememberCoroutineScope()
        val sub = remember(kind) { com.past9.phoneaos.runtime.SubscriptionRuntime(this, kind) }
        var infoBump by remember(kind) { mutableIntStateOf(0) }
        val info = com.past9.phoneaos.ui.rememberLoaded(kind, infoBump) { sub.info() to sub.installed }
        val log = remember(kind) { mutableStateListOf<String>() }
        var installing by remember { mutableStateOf(false) }
        var signErr by remember { mutableStateOf<String?>(null) }
        var verifying by remember { mutableStateOf(false) }
        val login by sub.loginState.collectAsStateWithLifecycle()
        val needsCode = (login as? com.past9.phoneaos.runtime.SubscriptionLoginState.Running)?.needsCode == true
        if (info == null) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { androidx.compose.material3.LoadingIndicator() }
            return
        }
        SubSetupScreen(sub.kind, (when (sub.kind) { com.past9.phoneaos.data.SubKind.CLAUDE -> R.string.main_signin_help_claude; com.past9.phoneaos.data.SubKind.CODEX -> R.string.main_signin_help_codex; com.past9.phoneaos.data.SubKind.OPENCODE -> R.string.main_signin_help_opencode; else -> null })?.let { androidx.compose.ui.res.stringResource(it) } ?: sub.spec.signInHelp, info.first, info.second, log, installing, onBack = onBack,
            signInError = signErr, needsCode = needsCode, verifying = verifying,
            onCode = { c -> verifying = true; sub.submitCode(c); verifying = false },
            onDone = onDone, modelLabel = modelLabel, onModel = onModel,
            login = login, onCancelLogin = { sub.cancelLogin() },
            onReopenLogin = { sub.reopenLogin { url -> runOnUiThread { open(url) } } },
            onSignIn = { scope.launch { signErr = null
                // While you're in the browser this app is in the background, and Android cuts a
                // background app's network. A foreground service keeps it online for the hand-back.
                g.phone.workStarted()
                val err = try { sub.login(onUrl = { url -> runOnUiThread { open(url) } }, progress = { l -> scope.launch { log += l } }) } finally { g.phone.workFinished() }
                verifying = false; infoBump++
                // Only a real signed-in runtime commits SUBSCRIPTION; a cancelled or timed-out attempt never does.
                val final = sub.loginState.value
                if (sub.signedIn) { g.settings.setSubKind(kind); g.settings.setMode(PowerMode.SUBSCRIPTION) }
                else if (final is com.past9.phoneaos.runtime.SubscriptionLoginState.Cancelled || final is com.past9.phoneaos.runtime.SubscriptionLoginState.TimedOut || final is com.past9.phoneaos.runtime.SubscriptionLoginState.Interrupted) signErr = null
                else signErr = err ?: getString(R.string.main_signin_not_finished) } },
            onInstall = { scope.launch { installing = true; runCatching { sub.install { l -> scope.launch { log += l } } }.onFailure { log += getString(R.string.main_install_failed, it.message) }; installing = false; infoBump++ } },
            onSaveToken = { t -> runCatching { sub.setToken(t); g.settings.setSubKind(kind); g.settings.setMode(PowerMode.SUBSCRIPTION) }.onFailure { signErr = it.message }; infoBump++ },
            onSignOut = { sub.cancelLogin(); sub.signOut(); signErr = null
                // A signed-out subscription is not a power source any more.
                if (g.settings.state.value.mode == PowerMode.SUBSCRIPTION && g.settings.state.value.subKind == kind) g.settings.setMode(PowerMode.NONE)
                infoBump++ },
            onUseKey = onUseKey)
    }

    @Composable
    private fun Onboarding(g: Graph, onClose: (() -> Unit)? = null, start: com.past9.phoneaos.ui.screens.OnbStep = com.past9.phoneaos.ui.screens.OnbStep.HELLO, onExit: () -> Unit = {}) {
        var notificationResult by remember { mutableStateOf<Boolean?>(null) }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> notificationResult = granted }
        val st = g.settings.state.value
        var linking by remember { mutableStateOf(false) }
        val offer by com.past9.phoneaos.remote.RemoteHub.pendingOffer.collectAsStateWithLifecycle()
        if (linking || offer != null) {
            com.past9.phoneaos.remote.LinkScreen(onBack = { linking = false; com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = null },
                onLinked = { com.past9.phoneaos.remote.RemoteHub.pendingOffer.value = null; g.settings.setOnboarded(true); onExit() }, offerText = offer)
            return
        }
        OnboardingScreen(onboardingActions(g, onExit).copy(
            linkDevice = { linking = true },
            subSetup = { kind, back, next -> SubSetupFlow(g, kind, onBack = back, onDone = next, onUseKey = back) },
            requestNotifications = { if (com.past9.phoneaos.system.Background.canAskNotifications(this@MainActivity)) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else com.past9.phoneaos.system.Background.openNotificationSettings(this@MainActivity) },
            openNotificationSettings = { com.past9.phoneaos.system.Background.openNotificationSettings(this@MainActivity) },
            finish = { g.settings.setOnboarded(true); onExit() },
        ), start = start, onClose = onClose, notificationResult = notificationResult, onNotificationResult = { notificationResult = it },
            initialAccent = st.accent, initialMascot = st.mascot, initialUser = st.userName, initialAgent = if (st.agentName == "Your agent") "" else st.agentName,
            initialBaseUrl = if (st.provider == Provider.CUSTOM) st.baseUrl else "", initialModel = if (st.provider == Provider.CUSTOM) st.model else "")
    }

    private fun onboardingActions(g: Graph, onDone: () -> Unit = {}) = OnboardingActions(
        saveNames = { u, a -> g.settings.setUserName(u); if (a.isNotBlank()) g.settings.setAgentName(a) },
        chooseStyle = { a, m -> g.settings.setAccent(a); g.settings.setMascot(m) },
        chooseSub = g.settings::setSubKind,
        subAvailable = { k -> com.past9.phoneaos.runtime.SubscriptionRuntime(this, k).available },
        checkKey = { cfg ->
            com.past9.phoneaos.agent.checkProviderKey(cfg,
                providerFactory = { p, k, b, h -> com.past9.phoneaos.agent.AgentRuntime.providerFor(p, k, b, h) },
                message = { error, detail -> providerCheckMessage(error, detail) })
        },
        listModels = { cfg -> com.past9.phoneaos.agent.ModelCatalog.forKey(this, cfg.provider, cfg.apiKey, cfg.baseUrl.ifBlank { cfg.provider.baseUrl }, cfg.allowHttp) },
        commitProvider = { cfg, model -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { g.settings.commitProviderConfig(cfg, model) } },
        configureLater = {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val st = g.settings.state.value
                val hasKey = g.settings.apiKey(st.provider)?.isNotBlank() == true
                val signed = st.mode == PowerMode.SUBSCRIPTION && com.past9.phoneaos.runtime.SubscriptionRuntime(this@MainActivity, st.subKind).signedIn
                val linked = com.past9.phoneaos.remote.RemoteHub.session.value != null || com.past9.phoneaos.remote.RemoteHub.link.value != null
                g.settings.setMode(com.past9.phoneaos.runtime.PowerSetup.keepMode(st.mode, hasKey, signed, linked))
                g.settings.setOnboarded(true)
            }
            onDone()
        },
        saveComposio = { k -> saveComposio(g, k) },
        openUrl = ::open,
    )

    /** One bounded status read for a pending sign-in; it never mutates the account. */
    private suspend fun pendingCheck(g: Graph, p: com.past9.phoneaos.connections.PendingAuth): com.past9.phoneaos.connections.PendingAuthPoll {
        fun poll(c: com.past9.phoneaos.tools.Connection): com.past9.phoneaos.connections.PendingAuthPoll = when (c.status.uppercase()) {
            "ACTIVE" -> com.past9.phoneaos.connections.PendingAuthPoll.Active(c.id)
            "INITIATED", "INITIALIZING" -> com.past9.phoneaos.connections.PendingAuthPoll.StillPending
            else -> com.past9.phoneaos.connections.PendingAuthPoll.Failed(c.status)
        }
        val linked = com.past9.phoneaos.remote.RemoteHub.session.value
        if (linked != null) {
            val list = runCatching { linked.connectedApps().first }.getOrElse { return com.past9.phoneaos.connections.PendingAuthPoll.Failed(it.message) }
            val hit = list.firstOrNull { p.accountId.isNotBlank() && it.id == p.accountId } ?: list.firstOrNull { it.toolkit == p.toolkit }
                ?: return com.past9.phoneaos.connections.PendingAuthPoll.Failed(null)
            return poll(hit)
        }
        val ck = g.settings.composioKey()?.trim() ?: return com.past9.phoneaos.connections.PendingAuthPoll.Failed(null)
        val list = runCatching {
            if (com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(ck)) com.past9.phoneaos.tools.ComposioConnect.accounts(ck, listOf(p.toolkit))[p.toolkit].orEmpty()
                .map { com.past9.phoneaos.tools.Connection(it.id, it.slug, it.status, it.label) }
            else g.runtime.composio.connections()
        }.getOrElse { return com.past9.phoneaos.connections.PendingAuthPoll.Failed(it.message) }
        val hit = list.firstOrNull { p.accountId.isNotBlank() && it.id == p.accountId } ?: list.firstOrNull { it.toolkit == p.toolkit }
            ?: return com.past9.phoneaos.connections.PendingAuthPoll.Failed(null)
        return poll(hit)
    }

    private fun providerCheckMessage(error: com.past9.phoneaos.agent.ProviderCheckError, detail: String?): String = when (error) {
        com.past9.phoneaos.agent.ProviderCheckError.REJECTED -> getString(R.string.main_key_rejected)
        com.past9.phoneaos.agent.ProviderCheckError.MODEL_UNAVAILABLE -> getString(R.string.main_key_model_unavailable, detail.orEmpty())
        com.past9.phoneaos.agent.ProviderCheckError.NO_CREDIT -> getString(R.string.main_key_no_credit)
        com.past9.phoneaos.agent.ProviderCheckError.NETWORK, com.past9.phoneaos.agent.ProviderCheckError.BLOCKED -> getString(R.string.main_key_check_failed, detail.orEmpty())
    }

    private fun machineActions(g: Graph): MachineActions {
        val service = g.runtime.machines
        val store = service.store
        return MachineActions(
            onPrepareKey = { id ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val (priv, pub) = com.past9.phoneaos.machines.Crypto.newKey("agent-" + id)
                    com.past9.phoneaos.machines.GeneratedKey(priv, pub)
                }
            },
            onTest = { draft ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val before = store.get(draft.id)
                    // A blank secret for the same auth keeps the saved one: resolve it here, off the main thread.
                    val saved = before?.let { store.credentials(it.id) }
                    val resolved = draft.copy(
                        password = draft.password ?: saved?.password,
                        privateKey = draft.privateKey ?: saved?.privateKey,
                        passphrase = draft.passphrase ?: saved?.passphrase,
                    )
                    val gateway = draft.via?.let { store.get(it) }?.let {
                        it to (store.credentials(it.id) ?: com.past9.phoneaos.machines.Creds(null, null, null))
                    }
                    val result = com.past9.phoneaos.machines.MachineProbe.probe(resolved, gateway)
                    com.past9.phoneaos.machines.MachineTestAttempt(resolved, result, before)
                }
            },
            onCommit = { attempt -> store.commit(attempt) },
            onRetest = { m -> service.test(m) },
            onHistory = { id -> service.history.load(id) },
            onPublicKey = { id -> store.publicKey(id) },
            onSavedSecretAvailable = { id, auth -> store.savedSecretAvailable(id, auth) },
            onDelete = { id ->
                store.remove(id)
                g.scope.launch { service.history.remove(id) }
            },
            onCopy = { t -> (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Public key", t)) },
            reload = { id -> store.get(id) },
        )
    }

    private suspend fun testKey(p: Provider, key: String): String? {
        val g = App.graph(this)
        val st = g.settings.state.value
        val model = if (st.provider == p && st.model.isNotBlank()) st.model else p.defaultModel
        val provider = com.past9.phoneaos.agent.AgentRuntime.providerFor(p, key, if (p == Provider.CUSTOM) st.baseUrl else p.baseUrl, p == Provider.CUSTOM && st.allowHttp)
        suspend fun ping(m: String) = provider.complete("Reply with OK.", listOf(Msg.user("ping")), emptyList(), m, 16)
        return try { ping(model); null } catch (e: com.past9.phoneaos.agent.ProviderException) {
            // A retired model (Google refuses Gemini 2.5 to new keys) shouldn't block setup: switch to the provider's default.
            if (e.status == 404 && model != p.defaultModel) {
                try { ping(p.defaultModel); g.settings.setModel(p.defaultModel); return null } catch (_: Exception) {}
            }
            when (e.status) { 401, 403 -> getString(R.string.main_key_rejected); 404 -> getString(R.string.main_key_model_unavailable, model); 429 -> getString(R.string.main_key_no_credit); else -> e.message }
        } catch (e: Exception) { getString(R.string.main_key_check_failed, e.message) }
    }

    private suspend fun saveComposio(g: Graph, key: String): String? {
        g.settings.setComposioKey(key)
        val err = if (com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(key)) com.past9.phoneaos.tools.ComposioConnect.load(key.trim()) else g.runtime.composio.verify()
        return err?.also { g.settings.setComposioKey(null) }
    }

    private fun notificationsAllowed() = androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()

    /** Copy a picked photo into app storage, scaled to at most 1568px (what vision models use) as JPEG. */
    private suspend fun importImage(uri: Uri): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val src = android.graphics.ImageDecoder.createSource(contentResolver, uri)
            val bmp = android.graphics.ImageDecoder.decodeBitmap(src) { d, info, _ ->
                val w = info.size.width; val h = info.size.height; val scale = minOf(1f, 1568f / maxOf(w, h))
                d.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1)); d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val bytes = java.io.ByteArrayOutputStream().use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
            // Named by content, not by clock: the same picture imported twice is one file, so `addPhoto` can drop the
            // duplicate instead of attaching it again (plan Review Focus 5).
            val name = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val f = java.io.File(filesDir, "uploads/$name.jpg").apply { parentFile?.mkdirs() }
            if (!f.exists()) f.writeBytes(bytes)
            f.path
        }.getOrNull()
    }

    /** "claude-opus-5-5" -> "Opus 5.5", "sonnet" -> "Sonnet", "" -> "Default". */
    private fun prettyModel(id: String): String {
        if (id.isBlank()) return getString(R.string.main_model_default)
        val m = Regex("claude-([a-z]+)-(\\d+)(?:-(\\d+))?").find(id) ?: return id.replaceFirstChar { it.uppercase() }
        val (tier, a, b) = m.destructured
        return tier.replaceFirstChar { it.uppercase() } + " " + a + (if (b.isNotBlank() && b.length <= 2) ".$b" else "")
    }

    private fun open(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    companion object {
        /** Put on a reminder's full-screen intent: this launch opens the app but is not the user answering. */
        const val EXTRA_FSI = "reminder_fsi"
        /** Accepts both the Long written by gate/card intents and a legacy String extra. */
        internal fun chatItemFocus(intent: Intent): Long? =
            intent.getLongExtra("chat_item", -1L).takeIf { it > 0L }
                ?: intent.getStringExtra("chat_item")?.toLongOrNull()?.takeIf { it > 0L }
    }
}

/**
 * The next commitment for the Home countdown card: the soonest meeting still ahead, read off the phone's calendar.
 * It ticks a minute only while the screen is resumed, so the screen being off costs nothing and there is no
 * persistent notification (V16). B7's late notice is the scheduler's, not this card's.
 */
@androidx.compose.runtime.Composable
private fun nextCommitmentCard(retry: Int = 0): CommitmentUi {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val ui by androidx.compose.runtime.produceState<CommitmentUi>(CommitmentUi(), lifecycle, retry) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                val now = System.currentTimeMillis()
                val read = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    // Leaving the screen cancels this read; a cancellation is not a calendar that failed to open.
                    try {
                        val events = com.past9.phoneaos.triggers.Calendar.eventsOrNull(context, now)
                        if (events == null) Result.failure(IllegalStateException("calendar unavailable")) else Result.success(events)
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val events = read.getOrElse { emptyList() }
                val event = events.filter { it.isMeeting && it.begin > now }.minByOrNull { it.begin }
                val card = event?.let { e ->
                    val settings = App.graph(context).settings
                    val marks = com.past9.phoneaos.triggers.CommitmentMarks.marks(e.begin, settings.prepMinutesFor(e.id), settings.travelMinutesFor(e.id))
                    val next = listOf(marks.getReady, marks.leave, marks.start).firstOrNull { it > now } ?: e.begin
                    com.past9.phoneaos.ui.screens.CommitmentCard(
                        title = e.title.ifBlank { context.getString(R.string.home_next_commitment) },
                        begin = e.begin,
                        nextMarkLabel = android.text.format.DateUtils.getRelativeTimeSpanString(next, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString(),
                        minutesLeft = ((e.begin - now) / 60_000L).coerceAtLeast(0).toInt(),
                    )
                }
                // A failed read keeps saying so instead of turning into "nothing today"; the next tick tries again.
                value = CommitmentUi(card, read.isFailure, loaded = true)
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }
    return ui
}

/** The commitment slot's whole state: the next meeting, whether the calendar could be read at all, and whether it has answered yet. */
private data class CommitmentUi(
    val card: com.past9.phoneaos.ui.screens.CommitmentCard? = null,
    val failed: Boolean = false,
    val loaded: Boolean = false,
)

