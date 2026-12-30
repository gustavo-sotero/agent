package com.past9.phoneaos.handoff

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.Graph
import com.past9.phoneaos.agent.Post
import com.past9.phoneaos.server.CommandPoller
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
 * arrives the moment the app is opened. No push network by default, no periodic job, no foreground service. The
 * optional FCM (compiled in, enabled by the four -Pfirebase* build properties) only adds a data-only
 * `{type:"sync"}` wake for the same command poll, with a 15-minute fallback when disabled; the 25s long-poll
 * stays the default.
 */
object Handoffs {
    @Volatile private var loop: Job? = null
    private val pollLock = Mutex()

    fun inbox(context: Context): HandoffInbox {
        val g = App.graph(context)
        return HandoffInbox(HandoffStore(g.settings), HandoffClient()) { note -> g.runtime.hearFromMachine(note) }
    }

    /** The app came on screen (or the user just signed in): catch up now, then wait for more. Safe to call again. */
    fun onScreen(context: Context) {
        val g = App.graph(context)
        loop?.cancel()
        if (!HandoffStore(g.settings).signedIn) return
        loop = g.scope.launch(Dispatchers.IO) {
            coroutineScope {
                launch {
                    val inbox = inbox(context); var failures = 0
                    while (isActive) {
                        try { inbox.check(waitSec = if (failures == 0) 50 else 0); failures = 0 }
                        catch (e: CancellationException) { throw e }
                        catch (e: HandoffException) {
                            if (e.status == 401) { com.past9.phoneaos.server.ServerLink(g.settings).handleUnauthorized(); break }
                            failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6))))
                        }
                        catch (e: Exception) { failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6)))) }
                    }
                }
                launch {
                    val poller = commandPoller(g)
                    var failures = 0
                    while (isActive) {
                        try { pollLock.withLock { poller.pollOnce(if (failures == 0) 25 else 0) }; failures = 0 }
                        catch (e: CancellationException) { throw e }
                        catch (e: com.past9.phoneaos.server.ServerException) {
                            if (e.code == "unauthorized") { com.past9.phoneaos.server.ServerLink(g.settings).handleUnauthorized(); break }
                            failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6))))
                        }
                        catch (e: Exception) { failures++; delay(minOf(5 * 60_000L, 5_000L * (1L shl minOf(failures, 6)))) }
                    }
                }
            }
        }
    }

    /** The app left the screen: stop completely. */
    fun offScreen() { loop?.cancel(); loop = null }

    /** Runs one immediate command poll and inbox check for a data-only push wake or periodic fallback. */
    suspend fun wakeOnce(context: Context): Boolean {
        val g = App.graph(context)
        if (!HandoffStore(g.settings).signedIn) return false
        return try {
            pollLock.withLock { commandPoller(g).pollOnce(0) }
            inbox(context).check(0)
            com.past9.phoneaos.server.ServerWakeHub.tick()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * One immediate command poll, used only by an optional push sync hint. Same idempotent poller and lock as the
     * on-screen loop, so the hint can never execute a command twice; no server means no-op and failures stay quiet.
     */
    fun pollCommandsNow(context: Context) {
        val g = App.graph(context)
        if (!HandoffStore(g.settings).signedIn) return
        g.scope.launch(Dispatchers.IO) {
            try { pollLock.withLock { commandPoller(g).pollOnce(0) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {}
        }
    }

    private fun commandPoller(g: Graph) = CommandPoller(g.settings) { cmd ->
        if (cmd.prompt.isNotBlank()) g.runtime.runBackground("Server command", cmd.prompt, post = Post.NONE)
        else if (!cmd.routineId.isNullOrBlank()) g.runtime.runBackground("Routine command", "Run routine ${cmd.routineId}", post = Post.NONE)
        else ""
    }
}
