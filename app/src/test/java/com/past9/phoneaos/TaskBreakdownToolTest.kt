package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.TaskBreakdownTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tool only checks the model's steps: it never writes and never calls a model. */
class TaskBreakdownToolTest {
    private val ctx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private fun run(input: JSONObject): JSONObject =
        JSONObject(runBlocking { TaskBreakdownTool().run(input, ctx) })

    @Test fun echoesValidStepsInOrder() {
        val out = run(JSONObject().put("steps", org.json.JSONArray()
            .put(JSONObject().put("title", "Comprar caixas").put("estimate_min", 10).put("difficulty", "easy").put("prereq", ""))
            .put(JSONObject().put("title", "Separar tudo").put("estimate_min", 20).put("difficulty", "medium").put("prereq", "comprar caixas"))
            .put(JSONObject().put("title", "Guardar").put("estimate_min", 15).put("difficulty", "easy").put("prereq", "separar tudo"))))
        assertEquals(3, out.getJSONArray("steps").length())
        assertEquals("Comprar caixas", out.getJSONArray("steps").getJSONObject(0).getString("title"))
        assertEquals("comprar caixas", out.getJSONArray("steps").getJSONObject(1).getString("prereq"))
    }

    @Test fun rejectsWithTheValidationMessage() {
        val steps = org.json.JSONArray()
        (1..8).forEach { steps.put(JSONObject().put("title", "p$it").put("estimate_min", 10).put("difficulty", "easy")) }
        assertEquals("max 7 steps", run(JSONObject().put("steps", steps)).getString("error"))
    }

    @Test fun namesTheTaskInTheErrorWhenItCan() {
        val steps = org.json.JSONArray().put(JSONObject().put("title", "a").put("estimate_min", 30))
            .put(JSONObject().put("title", "b").put("estimate_min", 10))
            .put(JSONObject().put("title", "c").put("estimate_min", 10))
        val out = run(JSONObject().put("steps", steps).put("task_id", 7).put("title", "Organizar o quarto"))
        assertEquals("Organizar o quarto: first step over 15 min", out.getString("error"))
    }

    @Test fun missingStepsIsAnErrorNotACrash() {
        assertTrue(run(JSONObject()).getString("error").isNotBlank())
    }
}
