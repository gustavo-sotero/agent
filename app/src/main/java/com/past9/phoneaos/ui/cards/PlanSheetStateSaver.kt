package com.past9.phoneaos.ui.cards

import androidx.compose.runtime.saveable.Saver
import com.past9.phoneaos.plan.PlanPreviewCodec
import org.json.JSONObject

/**
 * Saves the plan sheet across configuration changes. Closed is saved as null (the initial value on
 * restore); Loading as its own token so the route can restart the preview once; Ready carries the
 * full preview through [PlanPreviewCodec]. A corrupt payload restores as null, which means Closed.
 */
val PlanSheetStateSaver: Saver<PlanSheetState, String> = Saver(
    save = { state -> savePlanSheetState(state) },
    restore = { raw -> restorePlanSheetState(raw) },
)

fun savePlanSheetState(state: PlanSheetState): String? = when (state) {
    PlanSheetState.Closed -> null
    PlanSheetState.Loading -> JSONObject().put("state", "loading").toString()
    is PlanSheetState.Failed -> JSONObject().put("state", "failed").put("message", state.message).toString()
    is PlanSheetState.Unavailable -> JSONObject().put("state", "unavailable").put("linked", state.linked).toString()
    is PlanSheetState.Ready -> JSONObject()
        .put("state", "ready")
        .put("preview", JSONObject(PlanPreviewCodec.encode(state.preview)))
        .toString()
}

fun restorePlanSheetState(raw: String?): PlanSheetState? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = JSONObject(raw)
        when (o.getString("state")) {
            "loading" -> PlanSheetState.Loading
            "failed" -> PlanSheetState.Failed(o.getString("message"))
            "unavailable" -> PlanSheetState.Unavailable(o.optBoolean("linked", true))
            "ready" -> PlanSheetState.Ready(PlanPreviewCodec.decode(o.getJSONObject("preview").toString()) ?: return null)
            else -> null
        }
    }.getOrNull()
}
