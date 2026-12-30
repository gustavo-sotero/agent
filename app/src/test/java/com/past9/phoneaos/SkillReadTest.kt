package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.tools.SKILL
import com.past9.phoneaos.tools.SkillReadTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SkillReadTest {
    private lateinit var db: AppDb
    private lateinit var tool: SkillReadTool

    @Before fun setUp() {
        db = AppDb.inMemory(ApplicationProvider.getApplicationContext())
        tool = SkillReadTool(db.memory())
    }

    private fun read(name: String) = runBlocking { tool.run(JSONObject().put("name", name), quiet) }

    @Test fun readsSavedSkillBodyByName() = runBlocking {
        val body = "**Use when:** reading a price\n\n1. Open the page\n2. Click each option"
        db.memory().insert(MemoryRow(title = "Takealot prices", body = body, kind = SKILL))
        val out = read("takealot prices")
        assertTrue(out.contains("Takealot prices"))
        assertTrue(out.contains("Open the page"))
    }

    @Test fun capsLongBodyAt8000Characters() = runBlocking {
        db.memory().insert(MemoryRow(title = "Long skill", body = "x".repeat(12_000), kind = SKILL))
        val out = read("Long skill")
        assertTrue("body is capped", out.length < 8_200)
        assertTrue("says it was trimmed", out.contains("trimmed"))
    }

    @Test fun reportsReplayResultAndFragileStepsFromEmbeddedMetadata() = runBlocking {
        val meta = com.past9.phoneaos.screen.SkillMeta.fromDraft(com.past9.phoneaos.screen.TeachDraft(
            name = "Reorder",
            description = "Repeat the order",
            body = "1. Search\n2. Click",
            steps = listOf(
                com.past9.phoneaos.screen.TeachStep(kind = "tap", name = "Search", text = "Search", selector = JSONObject().put("res", "com.shop:id/search").put("text", "Search")),
            ),
            expectations = listOf("text:shoes"),
        ))
        db.memory().insert(MemoryRow(title = "Reorder", body = "1. Search\n\n" + meta.toComment(), kind = SKILL))
        val frag = read("Reorder")
        assertTrue(frag, frag.contains("Fragile steps") || frag.contains("Replay:"))
        val replay = runBlocking { tool.run(JSONObject().put("name", "Reorder").put("current_url", "https://shop.test/").put("visible_texts", "Welcome"), quiet) }
        assertTrue(replay, replay.contains("Replay:") && replay.contains("failed"))
        assertTrue(replay, replay.contains("expectation_missing"))
    }

    @Test fun missingOrNonSkillIsClearNotFound() = runBlocking {
        db.memory().insert(MemoryRow(title = "A person", body = "Not a skill", kind = "person"))
        assertTrue(read("nope").startsWith("not_found"))
        assertTrue(read("A person").startsWith("not_found"))
    }
}
