package com.past9.phoneaos.tools.breakdown

import org.json.JSONArray

/** One step the model proposes for a task, before anything is written. */
data class ProposedStep(val title: String, val estimateMin: Int, val difficulty: String, val prereq: String)

/**
 * B9: a breakdown is checked before its steps become tasks. The first step is deliberately small (15 minutes or
 * less) so starting is easy; 3 to 7 steps keep the card readable. Pure, so the JVM suite pins every boundary.
 */
object StepPlan {
    const val MIN_STEPS = 3
    const val MAX_STEPS = 7
    const val FIRST_MAX_MIN = 15
    const val EASY = "easy"
    const val MEDIUM = "medium"
    const val HARD = "hard"
    val DIFFICULTIES = listOf(EASY, MEDIUM, HARD)

    /** Null when the steps are usable; otherwise the English sentence the model sees and retries with. */
    fun validate(steps: List<ProposedStep>): String? {
        if (steps.size < MIN_STEPS) return "min $MIN_STEPS steps"
        if (steps.size > MAX_STEPS) return "max $MAX_STEPS steps"
        if (steps.any { it.title.isBlank() }) return "every step needs a title"
        if (steps.first().estimateMin > FIRST_MAX_MIN) return "first step over $FIRST_MAX_MIN min"
        return null
    }

    /**
     * The model's `steps` array, normalized: trimmed text, negative estimates clamped to 0, an unknown difficulty
     * read as medium. A non-object entry becomes an empty title, so [validate] rejects it instead of crashing.
     */
    fun parse(array: JSONArray): List<ProposedStep> = (0 until array.length()).map { i ->
        val o = array.optJSONObject(i) ?: return@map ProposedStep("", 0, MEDIUM, "")
        ProposedStep(
            title = o.optString("title").trim(),
            estimateMin = o.optInt("estimate_min").coerceAtLeast(0),
            difficulty = o.optString("difficulty").trim().lowercase().takeIf { it in DIFFICULTIES } ?: MEDIUM,
            prereq = o.optString("prereq").trim(),
        )
    }
}
