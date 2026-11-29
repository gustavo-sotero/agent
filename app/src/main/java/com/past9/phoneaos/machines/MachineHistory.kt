package com.past9.phoneaos.machines

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The commands run on a machine this session, newest first.
 *
 * Process memory only: no preference, no Room row, no output. Every command is redacted and shortened before it is
 * kept, and the ring holds at most [MAX] entries, so a long session cannot grow without bound.
 */
class MachineHistory {
    companion object {
        const val MAX = 50
        const val MAX_CHARS = 1_000

        private val PEM = Regex("-----BEGIN [^-]*PRIVATE KEY-----[\\s\\S]*?-----END [^-]*PRIVATE KEY-----")
        private val URL_USERINFO = Regex("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s@]+@")
        private val AUTHORIZATION = Regex("(?i)(authorization\\s*:\\s*(?:bearer|basic|token)?\\s*)[^\\s\"']+")
        private val QUERY_SECRET = Regex("(?i)([?&](?:api[_-]?key|key|token|secret|password|passwd|auth|access_token|sig|signature)=)[^&\\s\"'#]+")
        private val ASSIGNMENT = Regex("(?i)\\b([a-z0-9_]*(?:token|secret|password|passwd|pass|key|auth|credential)[a-z0-9_]*)=([^\\s\"'&;]+)")

        /** What a command may keep: no credentials, headers, URL userinfo or PEM blocks. */
        fun redact(command: String): String {
            var text = command.replace(PEM, "[redacted private key]")
            text = text.replace(URL_USERINFO, "$1[redacted]@")
            text = text.replace(AUTHORIZATION, "$1[redacted]")
            text = text.replace(QUERY_SECRET, "$1[redacted]")
            text = text.replace(ASSIGNMENT, "$1=[redacted]")
            return text
        }

        /** [redact], then at most [MAX_CHARS] characters with an ellipsis when anything was cut. */
        fun shorten(command: String): String {
            val redacted = redact(command)
            return if (redacted.length > MAX_CHARS) redacted.take(MAX_CHARS - 1) + "\u2026" else redacted
        }
    }

    private val mutex = Mutex()
    private val rings = HashMap<String, ArrayDeque<MachineCommand>>()

    suspend fun record(machineId: String, command: String, exit: Int?, timedOut: Boolean, durationMs: Long) = mutex.withLock {
        val ring = rings.getOrPut(machineId) { ArrayDeque() }
        ring.addFirst(MachineCommand(System.currentTimeMillis(), shorten(command), exit, timedOut, durationMs))
        while (ring.size > MAX) ring.removeLast()
    }

    /** A stable copy, newest first. */
    suspend fun load(machineId: String): List<MachineCommand> = mutex.withLock { rings[machineId]?.toList().orEmpty() }

    suspend fun remove(machineId: String) = mutex.withLock { rings.remove(machineId); Unit }

    /** Tests start from a clean process: nothing here survives a restart by design. */
    suspend fun clear() = mutex.withLock { rings.clear() }
}
