package com.past9.phoneaos.system

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.PrefsRunStore
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.triggers.RunEntry
import org.json.JSONObject

/** Everything [Stuck.scan] needs, read once when the sheet opens. */
data class StuckInputs(
    val now: Long,
    val focus: FocusSessionRow?,
    val inbox: List<InboxItemRow>,
    val routines: List<TriggerRow>,
    val ledger: (Long) -> RunEntry?,
    val lastDue: (TriggerRow, Long) -> Long?,
    val helpers: List<StuckHelper>,
    val liveHelperIds: Set<Long>,
    val lastHelperMove: (Long) -> Long,
) {
    fun scan(): List<StuckItem> = Stuck.scan(now, focus, inbox, routines, ledger, lastDue, helpers, liveHelperIds, lastHelperMove)

    companion object {
        suspend fun load(context: Context, now: Long = System.currentTimeMillis()): StuckInputs {
            val g = App.graph(context)
            // liveHelperIds asks the runtime which processes are actually alive, which is stricter than "a job object
            // exists in memory": after a process death that map is empty even though the row still says working.
            return from(g.db, PrefsRunStore(context).let { store -> { id: Long -> store.get(id) } }, g.runtime.liveHelperIds(), now)
        }

        suspend fun count(context: Context): Int = load(context).scan().size

        internal suspend fun from(
            db: AppDb,
            ledger: (Long) -> RunEntry?,
            liveHelperIds: Set<Long>,
            now: Long,
        ): StuckInputs {
            val helpers = db.chat().resumableHelpers().map { row ->
                val meta = runCatching { JSONObject(row.meta) }.getOrDefault(JSONObject())
                var last = row.createdAt
                for (key in listOf("startedAt", "updatedAt", "beat", "lastStepAt", "lastMove", "queuedAt")) {
                    val v = meta.optLong(key, 0L)
                    if (v > last) last = v
                }
                StuckHelper(
                    id = row.id,
                    name = meta.optString("label").ifBlank { "Helper" },
                    state = meta.optString("state"),
                    startedAt = meta.optLong("startedAt", row.createdAt),
                    lastMove = last,
                )
            }
            val moves = helpers.associate { it.id to it.lastMove }
            return StuckInputs(
                now = now,
                // One session at a time is the product's design (FocusPlan keeps a single running row), so the DAO's
                // LIMIT 1 cannot hide an older zombie behind a newer one.
                focus = db.focus().running(),
                inbox = db.inbox().snoozed(),
                routines = db.triggers().list(),
                ledger = ledger,
                lastDue = { t, at -> Routines.lastDue(t, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())) },
                helpers = helpers,
                liveHelperIds = liveHelperIds,
                lastHelperMove = { id -> moves[id] ?: 0L },
            )
        }
    }
}
