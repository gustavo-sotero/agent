package com.past9.phoneaos

import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.tools.breakdown.StepPlan
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** B9: a breakdown the model proposes is checked before anything is added. */
class StepPlanTest {
    @Test fun rejectsEightStepsAndASlowFirstStep() {
        assertEquals("max 7 steps", StepPlan.validate((1..8).map { ProposedStep("p$it", 10, "easy", "") }))
        assertEquals("first step over 15 min", StepPlan.validate(listOf(ProposedStep("a", 30, "medium", ""), ProposedStep("b", 10, "easy", ""), ProposedStep("c", 10, "easy", ""))))
        assertNull(StepPlan.validate(listOf(ProposedStep("a", 10, "easy", ""), ProposedStep("b", 20, "medium", "comprar caixas"), ProposedStep("c", 15, "easy", "b"))))
    }

    @Test fun needsThreeStepsAtLeast() {
        assertEquals("min 3 steps", StepPlan.validate(listOf(ProposedStep("a", 5, "easy", ""), ProposedStep("b", 5, "easy", ""))))
    }

    @Test fun everyStepNeedsATitle() {
        assertEquals("every step needs a title",
            StepPlan.validate(listOf(ProposedStep("a", 5, "easy", ""), ProposedStep(" ", 5, "easy", ""), ProposedStep("c", 5, "easy", ""))))
    }

    @Test fun parsesAndNormalizesTheModelArray() {
        val arr = JSONArray("""[{"title":" A ","estimate_min":10,"difficulty":"EASY","prereq":" caixas "},{"title":"B","estimate_min":-5,"difficulty":"weird"},{"title":"C","estimate_min":20}]""")
        val steps = StepPlan.parse(arr)
        assertEquals("A", steps[0].title)
        assertEquals("easy", steps[0].difficulty)
        assertEquals("caixas", steps[0].prereq)
        assertEquals(0, steps[1].estimateMin)
        assertEquals("medium", steps[1].difficulty)
        assertEquals("", steps[2].prereq)
    }
}
