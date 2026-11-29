package com.past9.phoneaos.machines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Tests a draft over SSH without ever touching a store: it cannot save a row, pin a host key or write a secret.
 * The whole probe (and its gateway hop) is bounded by [DEADLINE_MS] in addition to the existing connect and command
 * timeouts.
 */
object MachineProbe {
    const val DEADLINE_MS = 40_000L

    suspend fun probe(draft: MachineDraft, gateway: Pair<Machine, Creds>? = null): MachineTestResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        fun failed(kind: MachineFailure): MachineTestResult {
            val now = System.currentTimeMillis()
            return MachineTestResult.Failure(kind, now, now - started)
        }
        try {
            withTimeout(DEADLINE_MS) {
                // The probe's machine carries no pinned key of its own: a changed key is still refused by Ssh.open when
                // the draft was editing one (draft.hostKey), and a first contact reports the seen key back.
                val machine = draft.toMachine(MachineTestResult.Success("", draft.hostKey.orEmpty(), started, 0))
                val creds = Creds(draft.password, draft.privateKey, draft.passphrase)
                Ssh.open(machine, creds, gateway).use { session ->
                    val r = Ssh.run(
                        session,
                        "uname -sr 2>/dev/null || ver; nproc 2>/dev/null || echo %NUMBER_OF_PROCESSORS%",
                        timeoutSec = 20,
                    )
                    val lines = r.output.lines().map { it.trim() }.filter { it.isNotBlank() }
                    val about = listOfNotNull(
                        lines.getOrNull(0)?.let(::prettyOs),
                        lines.getOrNull(1)?.toIntOrNull()?.let { "$it cores" },
                    ).joinToString(" · ")
                    val now = System.currentTimeMillis()
                    MachineTestResult.Success(about, session.hostKey, now, now - started)
                }
            }
        } catch (e: TimeoutCancellationException) {
            failed(MachineFailure.TIMEOUT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshException) {
            failed(
                when (e.kind) {
                    SshFailure.AUTH -> MachineFailure.AUTH
                    SshFailure.HOST_KEY_CHANGED -> MachineFailure.HOST_KEY_CHANGED
                    SshFailure.UNREACHABLE -> MachineFailure.UNREACHABLE
                    SshFailure.UNKNOWN -> MachineFailure.UNKNOWN
                },
            )
        } catch (e: Exception) {
            failed(MachineFailure.UNKNOWN)
        }
    }
}
