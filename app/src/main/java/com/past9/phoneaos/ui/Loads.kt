package com.past9.phoneaos.ui

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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

/**
 * One read's state, so a screen can say "still loading" instead of claiming "nothing here". [Absent] is a real answer
 * (the read found nothing); [Failed] carries why, for the error state.
 */
sealed interface Loaded<out T> {
    data object Loading : Loaded<Nothing>
    data class Ready<T>(val value: T) : Loaded<T>
    data object Absent : Loaded<Nothing>
    data class Failed(val message: String? = null) : Loaded<Nothing>
}

/** [rememberLoaded] wrapped as a [Loaded]: the same off-main read, with the absent/failed distinction kept. */
@Composable
fun <T : Any> rememberLoad(vararg keys: Any?, load: suspend () -> T?): Loaded<T> =
    produceState<Loaded<T>>(Loaded.Loading, *keys) {
        value = withContext(Loads.io) {
            try {
                load()?.let { Loaded.Ready(it) } ?: Loaded.Absent
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Loaded.Failed(e.message)
            }
        }
    }.value

/** Like [rememberLoaded], for a read that legitimately has no row to return (a deleted page, an absent id). */
@Composable
fun <T : Any> rememberLoadedOrNull(vararg keys: Any?, load: suspend () -> T?): T? =
    produceState<T?>(null, *keys) {
        value = withContext(Loads.io) { load() }
    }.value

/**
 * Whether [flow] has delivered its first value yet. A screen that collects a table gets `emptyList()` on its first
 * frame, which is indistinguishable from "the table is empty"; this is false until the query answers, so the first
 * frame can say it is reading instead of claiming nothing is there.
 */
@Composable
fun <T> flowArrived(flow: kotlinx.coroutines.flow.Flow<T>): Boolean {
    val arrived = androidx.compose.runtime.remember(flow) { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(flow) {
        flow.first()
        arrived.value = true
    }
    return arrived.value
}

/**
 * One flow read with a real failure branch. Unlike [flowArrived], a throwing query becomes [FlowLoad.Failed]
 * instead of leaving the screen on a spinner forever; changing [retryKey] restarts collection.
 */
sealed interface FlowLoad<out T> {
    data object Loading : FlowLoad<Nothing>
    data class Ready<T>(val value: T) : FlowLoad<T>
    data class Failed(val message: String? = null) : FlowLoad<Nothing>
}

@Composable
fun <T> rememberFlowLoad(flow: Flow<T>, retryKey: Any? = null): FlowLoad<T> {
    // Capture the flow for this retry key. A caller that rebuilds `flow` as a new object on recomposition must
    // not restart collection or loop Loading/Ready forever; flow-changing callers include the change in retryKey
    // (see MainActivity's inbox/routines/habits routes).
    val activeFlow = remember(retryKey) { flow }
    val state = remember(retryKey) { androidx.compose.runtime.mutableStateOf<FlowLoad<T>>(FlowLoad.Loading) }
    LaunchedEffect(retryKey) {
        state.value = FlowLoad.Loading
        try {
            activeFlow.collect { state.value = FlowLoad.Ready(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            state.value = FlowLoad.Failed(e.message)
        }
    }
    return state.value
}
