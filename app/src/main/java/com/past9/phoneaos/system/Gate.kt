package com.past9.phoneaos.system

/** Counts the connections being served so an accept loop can refuse instead of spawning without bound. */
internal class Gate(private val max: Int) {
    private var open = 0

    @Synchronized
    fun enter(): Boolean = if (open >= max) false else { open++; true }

    @Synchronized
    fun leave() {
        if (open > 0) open--
    }
}
