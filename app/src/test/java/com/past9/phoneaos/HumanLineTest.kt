package com.past9.phoneaos

import com.past9.phoneaos.agent.humanLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HumanLineTest {
    @Test fun `json array is not human`() = assertNull(humanLine("""[{"id":1,"why":"x"}]"""))

    @Test fun `json object is not human`() = assertNull(humanLine("""{"fire":true}"""))

    @Test fun `first prose line survives markdown`() {
        assertEquals("Price dropped", humanLine("**Price dropped**\n\nmore"))
    }

    @Test fun `a fenced line is skipped`() {
        assertEquals("Fixed the script", humanLine("```\nFixed the script\n```"))
    }

    @Test fun `blank is null`() = assertNull(humanLine("   \n  "))
}
