package com.past9.phoneaos.plan

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Bumped whenever an applied plan changes on disk.
 *
 * The replan notice and the half-hour watcher write from the worker's scope, not from the screen that renders the
 * timeline, so Home had no key to re-read on and kept showing the blocks of the plan it replaced.
 */
object PlanSignals {
    val changes = MutableStateFlow(0)

    fun bump() {
        changes.value = changes.value + 1
    }
}
