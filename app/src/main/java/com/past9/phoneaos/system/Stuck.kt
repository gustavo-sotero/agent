package com.past9.phoneaos.system

import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.triggers.RunEntry
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.triggers.RunLedger

enum class StuckKind { FOCUS, SNOOZE, ROUTINE, HELPER }

/** Named Item because [Stuck] is the object that scans; a data class and an object cannot share one name in a package. */
data class StuckItem(
    val kind: StuckKind,
    val id: Long,
    val at: Long,
    val since: Long,
    val name: String,
    val detail: String,
)

/** A helper as the pure scan sees it: the row's identity, state and last sign of life. */
data class StuckHelper(
    val id: Long,
    val name: String,
    val state: String,
    val startedAt: Long,
    val lastMove: Long,
)

/**
 * The four quiet failures the app can repair without a restart: a focus session left running or paused,
 * an inbox snooze whose time passed while the alarm was gone, a routine parked after its last try, and
 * a helper row whose job died. Pure, so every threshold is testable without a device.
 */
object Stuck {
    const val FOCUS_PAUSED_MS = 12 * 60 * 60_000L
    const val SNOOZE_GRACE_MS = 10 * 60_000L
    const val ROUTINE_LATE_MS = 2 * 60 * 60_000L
    const val HELPER_QUIET_MS = 30 * 60_000L

    fun scan(
        now: Long,
        focus: FocusSessionRow?,
        inbox: List<InboxItemRow>,
        routines: List<TriggerRow>,
        ledger: (Long) -> RunEntry?,
        lastDue: (TriggerRow, Long) -> Long?,
        helpers: List<StuckHelper>,
        liveHelperIds: Set<Long>,
        lastHelperMove: (Long) -> Long,
    ): List<StuckItem> {
        val out = mutableListOf<StuckItem>()
        focus?.let { f ->
            when {
                f.state == "running" && FocusPlan.endAt(f) <= now -> out += StuckItem(
                    StuckKind.FOCUS, f.id, FocusPlan.endAt(f), now - FocusPlan.endAt(f),
                    f.label, "focus ran past its end at ${FocusPlan.endAt(f)}",
                )
                f.state == "paused" && now - (f.pausedAt ?: f.startedAt) > FOCUS_PAUSED_MS -> out += StuckItem(
                    StuckKind.FOCUS, f.id, f.pausedAt ?: f.startedAt, now - (f.pausedAt ?: f.startedAt),
                    f.label, "focus paused for more than 12 hours",
                )
            }
        }
        for (i in inbox) {
            val until = i.snoozedUntil ?: continue
            if (i.state == "snoozed" && now - until > SNOOZE_GRACE_MS) out += StuckItem(
                StuckKind.SNOOZE, i.id, until, now - until, i.title.ifBlank { "Inbox item" },
                "snooze ended at $until and was never restored",
            )
        }
        for (t in routines) {
            if (!t.enabled) continue
            val e = ledger(t.id)
            val parked = e != null && e.status == "running" && e.attempts >= RunLedger.MAX_ATTEMPTS &&
                now - e.claimedAt > RunLedger.STALE_MS
            if (parked) {
                out += StuckItem(
                    StuckKind.ROUTINE, t.id, e!!.claimedAt, now - e.claimedAt, t.name,
                    "routine parked after ${e.attempts} attempts",
                )
                continue
            }
            val due = lastDue(t, now) ?: continue
            if (t.kind !in Routines.timed || due <= t.createdAt) continue
            if ((t.lastRunAt ?: 0L) >= due) continue
            if (now - due <= ROUTINE_LATE_MS) continue
            if (RunLedger.owed(e, due, now)) continue
            out += StuckItem(
                StuckKind.ROUTINE, t.id, due, now - due, t.name,
                "routine due at $due never ran",
            )
        }
        for (h in helpers) {
            if (h.id in liveHelperIds) continue
            if (h.state != "working" && h.state != "interrupted") continue
            val moved = lastHelperMove(h.id)
            val last = if (moved > 0) moved else h.lastMove.takeIf { it > 0 } ?: h.startedAt
            if (now - last <= HELPER_QUIET_MS) continue
            out += StuckItem(
                StuckKind.HELPER, h.id, last, now - last, h.name,
                "helper ${h.state} with no live job for more than 30 minutes",
            )
        }
        return out.sortedByDescending { it.since }
    }
}
