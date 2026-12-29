package com.past9.phoneaos.handoff

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.Graph
import com.past9.phoneaos.agent.Post
import com.past9.phoneaos.server.CommandPoller
import com.past9.phoneaos.server.PushSync
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.server.WatchEvidenceSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How a result from a machine reaches the phone, with no one in the middle and nothing running in the background: while the
 * app is open on screen it checks the user's own sync service once and then waits on it, so a result lands within a second.
 * When the app is closed, nothing runs and nothing drains the battery; whatever finished is waiting in the user's own log and
 * arrives the moment the app is opened. No push network, no periodic job, no foreground service.
 *
 * Optional FCM (build property `-Pfcm=true`) only wakes an immediate one-shot check of the same sync endpoints; the push
 * message itself is a data-only `{type:"sync"}` hint and never carries a result, command or secret. Without FCM, long-poll
 * still covers the app-open case.
 */
object Handoffs {
    @Volatile private var loop: Job? = null
    private val gate = Mutex()

    fun inbox(context: Context): HandoffInbox {
        val g = App.graph(context)
        return HandoffInbox(HandoffStore(g.settings), HandoffClient()) { note -> g.runtime.hearFromMachine(note) }
    }

    private fun poller(context: Context, g: Graph): CommandPoller = CommandPoller(g.settings) { cmd ->
        if (cmd.prompt.isNotBlank()) g.runtime.runBackground("Server command", cmd.prompt, post = Post.NONE)
        else if (!cmd.routineId.isNullOrBlank()) {
            val key = cmd.routineId.trim()
            val all = kotlinx.coroutines.runBlocking { g.db.triggers().list() }
            val numeric = key.toLongOrNull()
            val match = if (numeric != null) all.filter { it.id == numeric }
                else all.filter { it.name.equals(key, ignoreCase = true) }
            val routine = match.singleOrNull() ?: error("routine not found: $key")
            com.past9.phoneaos.triggers.Routines.runNow(context, routine.id, "server command",
                origin = "server-command", chain = com.past9.phoneaos.agent.LoopGuard.currentChain())
            "routine ${routine.id} scheduled"
        } else ""
    }

    /** The app came on screen (or the user just signed in): catch up now, then wait for more. Safe to call again. */
    fun onScreen(context: Context) {
        val g = App.graph(context)
        loop?.cancel()
        if (!HandoffStore(g.settings).signedIn) return
        // Optional FCM: register/rotate this device's push token when the build has Firebase config. Failure never blocks sync.
        PushSync.refreshAsync(context)
        loop = g.scope.launch(Dispatchers.IO) {
            coroutineScope {
                launch {
                    val inbox = inbox(context); var failures = 0
                    while (isActive) {
                        try { gate.withLock { inbox.check(waitSec = if (failures == 0) 50 else 0) }; failures = 0 }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6)))) }
                    }
                }
                launch {
                    val poller = poller(context, g)
                    var failures = 0
                    while (isActive) {
                        try { gate.withLock { poller.pollOnce(if (failures == 0) 25 else 0) }; failures = 0 }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6)))) }
                    }
                }
                launch {
                    // Read-only sync summaries for topic sentinels (watch_evidence); independent cursor/entity.
                    val evidence = WatchEvidenceSync(g.settings, ServerLink.cache(context))
                    var failures = 0
                    while (isActive) {
                        try { evidence.pull(if (failures == 0) 25 else 0); failures = 0 }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6)))) }
                    }
                }
            }
        }
    }

    /**
     * FCM data-only `{type:"sync"}` hint: pull handoffs and commands once right now. If the foreground loops are already
     * running they are restarted so they catch up immediately; otherwise one one-shot pass runs and no loop keeps going.
     */
    fun wakeSync(context: Context) {
        val g = App.graph(context)
        if (!HandoffStore(g.settings).signedIn) {
            PushSync.forget(context)
            return
        }
        if (loop?.isActive == true) {
            onScreen(context)
            return
        }
        g.scope.launch(Dispatchers.IO) {
            gate.withLock {
                runCatching { inbox(context).check(waitSec = 0) }
                runCatching { poller(context, g).pollOnce(waitSec = 0) }
                runCatching { WatchEvidenceSync(g.settings, ServerLink.cache(context)).pull(waitSec = 0) }
            }
        }
    }

    /** Sign out locally and drop the optional FCM registration; the server token is revoked/cleared separately. */
    fun signOut(context: Context) {
        offScreen()
        PushSync.forget(context)
        val g = App.graph(context)
        HandoffStore(g.settings).signOut()
        // Signing out clears every server-owned summary cache and in-memory remote browser/takeover/token state.
        com.past9.phoneaos.server.McpTokenReveal.clear()
        ServerLink.clearCachedDevices(context)
        com.past9.phoneaos.server.RemoteBrowserBackend.clearShared()
        com.past9.phoneaos.server.RemoteTakeoverGrants.clearAll()
    }

    /** The app left the screen: stop completely. */
    fun offScreen() { loop?.cancel(); loop = null }
}
