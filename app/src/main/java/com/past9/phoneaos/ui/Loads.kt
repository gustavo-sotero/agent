package com.past9.phoneaos.ui

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where [rememberLoaded] runs its work. The app uses [Dispatchers.IO]; screenshot tests set this to
 * `Dispatchers.Unconfined` so a shot renders the loaded state instead of a spinner.
 */
object Loads {
    @VisibleForTesting
    @Volatile
    var io: CoroutineDispatcher = Dispatchers.IO
}

/**
 * Runs [load] once per set of [keys], off the main thread, and returns [initial] until the first value lands.
 *
 * The keys are the only inputs that can start another load: a recomposition with the same keys does not run [load]
 * again. A key change (or the composable leaving) cancels the running load, so a call site that suspends must not
 * swallow `CancellationException`.
 */
@Composable
fun <T : Any> rememberLoaded(vararg keys: Any?, initial: T? = null, load: suspend () -> T): T? =
    produceState<T?>(initial, *keys) {
        value = withContext(Loads.io) { load() }
    }.value

/** Like [rememberLoaded], for a read that legitimately has no row to return (a deleted page, an absent id). */
@Composable
fun <T : Any> rememberLoadedOrNull(vararg keys: Any?, load: suspend () -> T?): T? =
    produceState<T?>(null, *keys) {
        value = withContext(Loads.io) { load() }
    }.value
