package com.past9.phoneaos

import com.past9.phoneaos.tools.RoomLimits
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomLimitsTest {
    @Test fun countsAgentsFromFlatAndNestedRoomPayloads() {
        assertEquals(0, RoomLimits.agentCount(JSONObject().put("agents", JSONArray()).toString()))
        val nested = JSONObject().put("room", JSONObject().put("agents", JSONArray().put(JSONObject().put("id", 1))))
        assertEquals(1, RoomLimits.agentCount(nested.toString()))
    }

    @Test fun capIsFourAgents() {
        assertEquals(4, RoomLimits.MAX_AGENTS)
        val agents = JSONArray()
        repeat(4) { agents.put(JSONObject().put("id", it)) }
        assertEquals(4, RoomLimits.agentCount(JSONObject().put("agents", agents).toString()))
    }

    @Test fun unparseableOrErrorPayloadsAreNull() {
        assertNull(RoomLimits.agentCount("not json"))
        assertNull(RoomLimits.agentCount(JSONObject().put("error", JSONObject().put("code", "not_found")).toString()))
    }
}
