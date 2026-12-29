package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.browser.Loaded
import com.past9.phoneaos.browser.SiteAdapt
import com.past9.phoneaos.browser.SiteCatalog
import com.past9.phoneaos.browser.SitePort
import com.past9.phoneaos.browser.SiteSkillRevision
import com.past9.phoneaos.connections.LearnedApp
import com.past9.phoneaos.connections.LearnedStore
import com.past9.phoneaos.connections.LearnedTool
import com.past9.phoneaos.connections.PageRunner
import com.past9.phoneaos.connections.WebAppRun
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A broken site or failed recorded site skill suggests revising it; nothing is auto-saved or edited. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SiteSkillRevisionTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var settings: SettingsStore
    private lateinit var store: LearnedStore

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = "Approve"
        override suspend fun notify(title: String, body: String) {}
    }

    private class Runner(var reply: String) : PageRunner {
        override suspend fun ensure(app: LearnedApp, ctx: ToolContext) {}
        override suspend fun run(body: String, args: JSONObject, ctx: ToolContext): String = reply
        override suspend fun syntaxError(body: String, ctx: ToolContext): String = ""
    }

    private class FakePort : SitePort {
        override var desktop: Boolean = false
        override suspend fun setDesktop(on: Boolean) { desktop = on }
        override suspend fun load(url: String): Loaded = Loaded(url, "", 403, null, "Access denied")
        override suspend fun snapshot(): String = ""
    }

    @Before fun setUp() {
        settings = SettingsStore(ctx); settings.resetAll()
        store = LearnedStore(settings)
    }

    private fun seedApp() {
        store.save(LearnedApp("shop", "Shop", "https://shop.example", tools = listOf(
            LearnedTool("search", "Search products", js = "return {items: []}"),
        )))
    }

    @Test fun failedLearnedSiteToolSuggestsRevisionAndLeavesSkillUntouched() = runBlocking {
        seedApp()
        val before = store.find("shop")!!.toJson().toString()
        val app = store.find("shop")!!
        val out = WebAppRun.call(app, app.tools.single(), JSONObject(), Ctx(), Runner("""{"ok":false,"e":"not signed in"}"""))
        assertTrue(out, out.startsWith("Error: not signed in"))
        assertTrue(out, out.contains("review and revise"))
        assertTrue(out, out.contains("suggested") || out.contains("suggestion only"))
        assertTrue(out, out.contains("web_shop_search"))
        assertTrue(out, out.contains("nothing was changed automatically"))
        assertEquals("failure must not auto-edit the saved skill", before, store.find("shop")!!.toJson().toString())
    }

    @Test fun brokenSiteDiagnosisMentionsSkillRevision() = runBlocking {
        val catalog = SiteCatalog(settings)
        val opened = SiteAdapt.open(FakePort(), catalog, "https://shop.example/checkout", null)
        assertFalse(opened.verdict.ok)
        assertTrue(opened.notes, opened.notes.contains("review and revise"))
        assertTrue(opened.notes, opened.notes.contains("suggestion only"))
    }

    @Test fun siteHintNamesMatchingLearnedAppWithoutEditingIt() {
        seedApp()
        val before = store.find("shop")!!.toJson().toString()
        val hint = SiteSkillRevision.forSite("https://www.shop.example/cart", store)
        assertTrue(hint, hint.contains("Shop"))
        assertTrue(hint, hint.contains("search"))
        assertTrue(hint, hint.contains("review and revise"))
        assertEquals(before, store.find("shop")!!.toJson().toString())
        assertNotNull(store.find("shop"))
        assertTrue(SiteSkillRevision.forSite("https://other.example", store).contains("suggestion only"))
    }
}
