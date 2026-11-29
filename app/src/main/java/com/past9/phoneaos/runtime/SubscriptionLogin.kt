package com.past9.phoneaos.runtime

import com.past9.phoneaos.data.SubKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.Writer

/** One process-owned sign-in, with every waiting state named so the screen can offer a real next action. */
sealed interface SubscriptionLoginState {
    data object Idle : SubscriptionLoginState
    data class Running(val startedAt: Long, val url: String?, val needsCode: Boolean) : SubscriptionLoginState
    data object Succeeded : SubscriptionLoginState
    data object Cancelled : SubscriptionLoginState
    data object TimedOut : SubscriptionLoginState
    data object Interrupted : SubscriptionLoginState
    data class Failed(val cause: LoginFailure, val detail: String?) : SubscriptionLoginState
}

enum class LoginFailure { PROCESS, SIGN_IN, TIMEOUT, CANCELLED, INTERRUPTED }

/**
 * The per-kind process registry: a second screen attaches to the same handle instead of starting another CLI. The
 * caller supplies the process factory, scope and clock, so the whole state machine is testable with virtual time.
 */
internal class SubscriptionLoginRegistry(
    private val processFactory: (SubKind) -> Process,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val timeoutMs: Long = 300_000L,
    initial: SubscriptionLoginState = SubscriptionLoginState.Idle,
) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<SubscriptionLoginState> = _state

    private var process: Process? = null
    private var stdin: Writer? = null
    private var activeKind: SubKind? = null
    private var currentUrl: String? = null
    private var timeoutJob: Job? = null
    @Volatile private var reading: Job? = null

    /** Start one process per kind. A second call while the same kind runs returns the same handle. */
    @Synchronized
    fun start(kind: SubKind): SubscriptionLoginState {
        val cur = _state.value
        if (cur is SubscriptionLoginState.Running && activeKind == kind) return cur
        destroy()
        activeKind = kind
        currentUrl = null
        val p = runCatching { processFactory(kind) }.getOrElse {
            _state.value = SubscriptionLoginState.Failed(LoginFailure.PROCESS, it.message)
            return _state.value
        }
        attachInternal(kind, p, onUrl = {}, progress = {}, needsCode = {})
        return _state.value
    }

    /** Runtime hook: it already built the CLI process (assets, env), so attach rather than build it twice. */
    internal fun attach(kind: SubKind, p: Process, onUrl: (String) -> Unit, progress: (String) -> Unit, needsCode: () -> Unit) {
        destroy()
        activeKind = kind
        currentUrl = null
        attachInternal(kind, p, onUrl, progress, needsCode)
    }

    private fun attachInternal(kind: SubKind, p: Process, onUrl: (String) -> Unit, progress: (String) -> Unit, needsCode: () -> Unit) {
        process = p
        stdin = runCatching { p.outputStream.bufferedWriter() }.getOrNull()
        _state.value = SubscriptionLoginState.Running(now(), null, false)
        timeoutJob = scope.launch {
            delay(timeoutMs)
            if (_state.value is SubscriptionLoginState.Running) { destroy(); _state.value = SubscriptionLoginState.TimedOut }
        }
        reading = scope.launch(Dispatchers.IO) {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    progress(line.take(200))
                    val url = Regex("https://\\S+").find(line)?.value?.trimEnd('.', ')')
                    if (url != null && currentUrl == null) {
                        currentUrl = url
                        val code = kind == SubKind.CLAUDE || kind == SubKind.ANTIGRAVITY
                        _state.value = SubscriptionLoginState.Running(now(), url, code)
                        onUrl(url)
                        if (code) needsCode()
                    }
                }
            } catch (_: Exception) {
                if (_state.value is SubscriptionLoginState.Running) _state.value = SubscriptionLoginState.Interrupted
            }
        }
    }

    /** A URL the runtime saw outside stdout (the CLI's .open-url hook); it is what Reopen reopens. */
    internal fun noteUrl(url: String, needsCode: Boolean) {
        if (_state.value !is SubscriptionLoginState.Running) return
        currentUrl = url
        _state.value = SubscriptionLoginState.Running(now(), url, needsCode)
    }

    fun cancel() {
        if (_state.value !is SubscriptionLoginState.Running) return
        destroy()
        _state.value = SubscriptionLoginState.Cancelled
    }

    /** Reopen the current valid URL without starting a second process. */
    fun reopen(onUrl: (String) -> Unit) {
        val url = currentUrl
        if (_state.value is SubscriptionLoginState.Running && url != null) onUrl(url)
    }

    internal fun submit(code: String) {
        runCatching { stdin?.apply { write(code.trim() + "\n"); flush() } }
    }

    fun succeed() {
        if (_state.value is SubscriptionLoginState.Cancelled || _state.value is SubscriptionLoginState.TimedOut) return
        destroy()
        _state.value = SubscriptionLoginState.Succeeded
    }

    fun fail(cause: LoginFailure, detail: String?) {
        if (_state.value is SubscriptionLoginState.Cancelled || _state.value is SubscriptionLoginState.TimedOut) return
        destroy()
        _state.value = SubscriptionLoginState.Failed(cause, detail)
    }

    private fun destroy() {
        timeoutJob?.cancel(); timeoutJob = null
        reading?.cancel(); reading = null
        runCatching { stdin?.close() }; stdin = null
        runCatching { process?.destroy() }; process = null
    }
}
