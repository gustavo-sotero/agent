package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The default minutes to get ready and to travel, which the calendar's commitment marks read. A per-event override
 * saved through commitment_plan stays untouched; 0 turns that mark off.
 */
class CommitmentDefaultsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("commitment_defaults",
        "See or set the default minutes to get ready and travel for commitments (default 20 and 25). Per-event overrides stay in commitment_plan; 0 turns that mark off.",
        schema(emptyList(),
            "prep_minutes" to int("Minutes to get ready before a meeting, 0..240"),
            "travel_minutes" to int("Minutes to travel before a meeting, 0..240")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val store = App.graph(context).settings
        val prep = if (input.has("prep_minutes")) wholeMinutes(input.opt("prep_minutes")) else null
        val travel = if (input.has("travel_minutes")) wholeMinutes(input.opt("travel_minutes")) else null
        val prepValid = !input.has("prep_minutes") || (prep != null && prep in 0..240)
        val travelValid = !input.has("travel_minutes") || (travel != null && travel in 0..240)
        if (!prepValid || !travelValid)
            return "Not changed: prep_minutes and travel_minutes must be between 0 and 240."
        prep?.let { store.setPrepMinutes(it) }
        travel?.let { store.setTravelMinutes(it) }
        return "Commitment defaults: get ready ${store.prepMinutes()} minutes before, leave ${store.travelMinutes()} minutes before."
    }

    /** Only a JSON whole number counts; a string, boolean, fraction or null is not silently coerced. */
    private fun wholeMinutes(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
        is Short -> value.toInt()
        is Byte -> value.toInt()
        is BigInteger -> if (value.bitLength() <= 31) value.toInt() else null
        is BigDecimal -> try {
            value.intValueExact()
        } catch (_: ArithmeticException) {
            null
        }
        else -> null
    }
}
