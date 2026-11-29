package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.tools.breakdown.StepPlan
import org.json.JSONArray
import org.json.JSONObject

/**
 * Validates the steps a turn wants to propose, and returns them unchanged when they pass. It writes nothing and
 * calls no model: the chat then offers the proposal card, and the actual rows still go through task_add.
 */
class TaskBreakdownTool : Tool {
    override val spec = ToolSpec("task_breakdown",
        "Check a task breakdown before it is offered: 3 to 7 steps, each with a title, the first one 15 minutes or less. Returns the steps in order; it never adds anything.",
        schema(listOf("steps"),
            "steps" to JSONObject().put("type", "array").put("description", "The steps, in the order they should be done").put("items",
                JSONObject().put("type", "object").put("properties", JSONObject().apply {
                    put("title", str("A short, concrete action"))
                    put("estimate_min", int("Minutes it takes"))
                    put("difficulty", JSONObject().put("type", "string").put("description", "How hard it feels").put("enum", JSONArray(StepPlan.DIFFICULTIES)))
                    put("prereq", str("What must exist first, in the user's words; empty when nothing"))
                }).put("required", JSONArray(listOf("title")))),
            "task_id" to int("The task being broken down, for the error wording only"),
            "goal_id" to int("The goal the task belongs to, when it has one: the proposal keeps it"),
            "title" to str("The task's title, for the error wording only")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val array = input.optJSONArray("steps") ?: return error(input, "steps is an array of 3 to 7 steps")
        val steps = StepPlan.parse(array)
        StepPlan.validate(steps)?.let { return error(input, it) }
        val out = JSONArray()
        steps.forEach { s ->
            out.put(JSONObject().put("title", s.title).put("estimate_min", s.estimateMin)
                .put("difficulty", s.difficulty).put("prereq", s.prereq))
        }
        val goal = input.optLong("goal_id", 0L).takeIf { it > 0L }
        val shown = ctx.propose(input.optString("title").ifBlank { "Steps" }, steps, goal)
        return JSONObject().put("steps", out).put("shown", shown).toString()
    }

    /** The task's title or id only sharpens the sentence the model retries with. */
    private fun error(input: JSONObject, message: String): String {
        val who = input.optString("title").trim().ifBlank {
            if (input.has("task_id")) "task #${input.optLong("task_id")}" else ""
        }
        return JSONObject().put("error", if (who.isBlank()) message else "$who: $message").toString()
    }
}
