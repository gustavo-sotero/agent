package com.past9.phoneaos

import com.past9.phoneaos.machines.MachineHistory
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The machine command ring: bounded, newest first, redacted before it is ever kept, and never persisted. */
class MachineHistoryTest {
    @Test fun historyKeepsNewestFifty() = runTest {
        val h = MachineHistory()
        repeat(51) { i -> h.record("m", "command $i", 0, false, 1) }
        val list = h.load("m")
        assertEquals(50, list.size)
        assertEquals("command 50", list[0].command)
        assertEquals("command 1", list.last().command)
    }

    @Test fun historyShortensEachCommandToThousandCharacters() = runTest {
        val h = MachineHistory()
        h.record("m", "x".repeat(2_000), 0, false, 1)
        val command = h.load("m").single().command
        assertEquals(1_000, command.length)
        assertTrue(command.endsWith("\u2026"))
    }

    @Test fun historyRedactsSecretsAndNeverStoresOutput() = runTest {
        val h = MachineHistory()
        h.record("m", "TOKEN=sk-secret curl -H \"Authorization: Bearer abc\" \"https://u:p@example.test/?api_key=hidden\"", 0, false, 1)
        val command = h.load("m").single().command
        listOf("sk-secret", "Bearer abc", "u:p", "hidden").forEach { assertFalse("$it leaked: $command", command.contains(it)) }
        assertTrue(command.contains("[redacted]"))
        // A command has no output field at all; only its exit code and timing survive.
        assertEquals(0, h.load("m").single().exit)
    }

    @Test fun pemBlocksAreRedacted() {
        val text = MachineHistory.redact("cat key\n-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\ndone")
        assertFalse(text.contains("AAAA"))
        assertTrue(text.contains("[redacted private key]"))
    }

    @Test fun processDeathClearsHistory() = runTest {
        val first = MachineHistory()
        first.record("m", "ls", 0, false, 1)
        val fresh = MachineHistory()
        assertTrue(fresh.load("m").isEmpty())
    }

    @Test fun concurrentRecordsKeepNewestFiftyWithoutLostUpdates() = runTest {
        val h = MachineHistory()
        (0 until 60).map { i -> async { h.record("m", "c$i", 0, false, 1) } }.awaitAll()
        val commands = h.load("m").map { it.command }
        assertEquals(50, commands.size)
        assertEquals(50, commands.distinct().size)
    }

    @Test fun removingMachineEvictsItsHistory() = runTest {
        val h = MachineHistory()
        h.record("m", "one", 0, false, 1)
        h.record("m", "two", 0, false, 1)
        h.remove("m")
        assertTrue(h.load("m").isEmpty())
    }
}
