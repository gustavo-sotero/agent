package com.past9.phoneaos.system

import android.content.Context
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.data.AppDb
import java.util.concurrent.TimeUnit

/**
 * What the agent did on its own, in one durable line per job run. Logging is best-effort: a database problem must
 * never fail the routine that was already finishing, and it is recorded in [Crashes] when the caller has a Context.
 */
object AgentLog {
    const val KEEP_DAYS = 30
    const val MAX_ROWS = 500

    suspend fun record(
        db: AppDb,
        kind: String,
        refId: Long,
        title: String,
        line: String,
        status: String,
        context: Context? = null,
    ) {
        runCatching {
            val now = System.currentTimeMillis()
            val dao = db.agentEvents()
            dao.insert(AgentEventRow(at = now, kind = kind, refId = refId, title = title, line = line.take(500), status = status))
            dao.prune(now - TimeUnit.DAYS.toMillis(KEEP_DAYS.toLong()))
            dao.pruneBeyond(MAX_ROWS)
        }.onFailure {
            if (context != null) Crashes.record(context, "agentlog: could not record $kind: ${it.message}", it)
            else android.util.Log.e("AgentLog", "could not record $kind: ${it.message}")
        }
    }
}
