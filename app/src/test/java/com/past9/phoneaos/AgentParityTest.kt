package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.policy.PolicyEnforcer
import com.past9.phoneaos.remote.DeviceTools
import com.past9.phoneaos.tools.ServerRev2Tools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Executable screen-action parity table (D13): every daily action the Lists, People, Places, Inbox, Tasks, Library and
 * Mail screens can do maps to a real registered tool, or is explicitly UI-only with a reason. The real runtime registry
 * (local tools + a fake linked server) is the authority, so a missing registration or a false capability fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentParityTest {
    data class Row(val domain: String, val action: String, val tool: String? = null, val uiOnly: String? = null)

    private val rows = listOf(
        Row("lists", "list lists", "list_lists"),
        Row("lists", "create list", "list_create"),
        Row("lists", "rename list", "list_rename"),
        Row("lists", "delete list", "list_delete"),
        Row("lists", "add items", "list_add"),
        Row("lists", "check item", "list_check"),
        Row("lists", "read items", "list_items"),
        Row("lists", "edit item text", "list_item_update"),
        Row("lists", "delete item", "list_item_delete"),
        Row("lists", "move item", "list_item_move"),
        Row("people", "list people", "person_list"),
        Row("people", "get person", "person_get"),
        Row("people", "add person", "person_add"),
        Row("people", "log contact", "person_log"),
        Row("people", "update person", "person_update"),
        Row("people", "favorite", "person_favorite"),
        Row("people", "delete person", "person_delete"),
        Row("people", "add date", "person_date_add"),
        Row("people", "update date", "person_date_update"),
        Row("people", "remove date", "person_date_remove"),
        Row("people", "add gift", "gift_add"),
        Row("people", "update gift", "gift_update"),
        Row("people", "remove gift", "gift_remove"),
        Row("people", "delete log", "person_log_delete"),
        Row("places", "add place", "place_add"),
        Row("places", "list places", "place_list"),
        Row("places", "update place", "place_update"),
        Row("places", "remove place", "place_remove"),
        Row("places", "add trigger", "geofence_add"),
        Row("places", "list triggers", "geofence_list"),
        Row("places", "update trigger/toggle", "geofence_update"),
        Row("places", "remove trigger", "geofence_remove"),
        Row("inbox", "list inbox", "inbox_list"),
        Row("inbox", "triage", "inbox_triage"),
        Row("inbox", "mute app", "inbox_mute"),
        Row("inbox", "unmute app", "inbox_unmute"),
        Row("inbox", "to task", "inbox_to_task"),
        Row("inbox", "snooze", "inbox_snooze"),
        Row("inbox", "archive", "inbox_archive"),
        Row("inbox", "restore", "inbox_restore"),
        Row("inbox", "auto-task for new items", uiOnly = "Setting stays UI-only."),
        Row("inbox", "retention", uiOnly = "Setting stays UI-only."),
        Row("inbox", "allowed apps", uiOnly = "Setting stays UI-only."),
        Row("tasks", "list open/done/all with filters", "task_list"),
        Row("tasks", "reopen done task", "task_update"),
        Row("tasks", "delete task approval retrofit H2", uiOnly = "Not retrofitted this round; prompt asks for approval only."),
        Row("routines", "run routine", "routine_run"),
        Row("library", "list shares", "library_share_list"),
        Row("library", "revoke share", "library_share_revoke"),
        Row("mail", "list drafts", "mail_draft_list"),
        Row("mail", "cancel draft", "mail_draft_cancel"),
        Row("mail", "edit draft", uiOnly = "No server update route and no draft UI panel this round."),
        Row("mail", "delete thread", uiOnly = "No tool this round."),
        Row("mail", "drafts panel", uiOnly = "Mail drafts UI panel deferred."),
        Row("meetings", "delete transcript", uiOnly = "Server-flag-only meetings; transcript delete is UI-only."),
        Row("workflows", "update/delete workflow", uiOnly = "UI-only this round."),
        Row("crm", "update/delete CRM deal", uiOnly = "UI-only this round."),
    )

    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private lateinit var runtime: AgentRuntime

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).apply { resetAll() }
        settings.setMode(PowerMode.API_KEY)
        settings.setProvider(Provider.ANTHROPIC)
        settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        com.past9.phoneaos.policy.PolicyStore(settings).save("""{"version":1,"rules":[{"id":"test-allow","scope":"global","decision":"allow"}]}""")
        // A fake linked server makes the server-gated tools register exactly as they do for a signed-in user.
        HandoffStore(settings).save("http://127.0.0.1:9", "u@example.test", "tok")
        runtime = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() })
    }

    private fun registry(): Set<String> = runtime.tools(forHelper = false).map { it.spec.name }.toSet()

    @Test fun everyMappedScreenActionHasARealRegisteredToolOrAnExplicitUiOnlyReason() {
        val names = registry()
        val problems = mutableListOf<String>()
        rows.forEach { row ->
            if (row.tool != null && row.uiOnly != null) problems += "${row.domain}/${row.action}: both tool and uiOnly"
            if (row.tool == null && row.uiOnly == null) problems += "${row.domain}/${row.action}: neither tool nor uiOnly"
            if (row.uiOnly != null && row.uiOnly.isBlank()) problems += "${row.domain}/${row.action}: blank uiOnly reason"
            if (row.tool != null && row.tool !in names) problems += "${row.domain}/${row.action}: tool '${row.tool}' missing from the runtime registry"
        }
        assertTrue("Parity table drift:\n" + problems.joinToString("\n"), problems.isEmpty())
        ServerRev2Tools.names.forEach { tool ->
            assertTrue("ServerRev2Tools.names entry $tool not registered when linked", tool in names)
        }
        listOf("library_share_list", "library_share_revoke", "mail_draft_list", "mail_draft_cancel", "routine_run").forEach {
            assertTrue("$it missing from the registry", it in names)
        }
        val linked = ServerRev2Tools.all(com.past9.phoneaos.server.ServerLink(settings)).map { it.spec.name }.toSet()
        listOf("library_share_list", "library_share_revoke", "mail_draft_list", "mail_draft_cancel").forEach {
            assertTrue("$it missing from ServerRev2Tools.all", it in linked)
        }
    }

    @Test fun everyCapabilityToolExistsAndDeferredDomainsAreRecordedAsUiOnly() {
        val names = registry()
        val bad = AppKnowledge.capabilities.flatMap { c -> c.tools.map { c.id to it } }.filter { (_, tool) ->
            tool !in names && AppKnowledge.dynamicPrefixes.none { tool.startsWith(it) }
        }
        assertTrue("Capabilities naming missing tools: $bad", bad.isEmpty())
        val screens = AppKnowledge.capabilities.first { it.id == "screens" }.text
        listOf("meetings are server-flag-only" to "Meetings are server-flag-only",
            "workflow/CRM" to "workflow/CRM",
            "Mail drafts panel" to "Mail drafts panel").forEach { (_, phrase) ->
            assertTrue("screens capability lacks '$phrase'", screens.contains(phrase, ignoreCase = true))
        }
    }

    @Test fun parityReadToolsArePolicyReadOnlyAndNewToolsAreClassifiedForDevices() {
        val readOnly = listOf("list_lists", "list_items", "person_list", "person_get", "place_list", "geofence_list", "inbox_list",
            "library_share_list", "mail_draft_list", "task_list")
        readOnly.forEach { assertTrue("$it not in READ_ONLY_TOOLS", PolicyEnforcer.isReadOnlyTool(it)) }
        listOf("list_lists", "list_create", "list_rename", "list_delete", "list_item_update", "list_item_delete", "list_item_move",
            "person_update", "person_favorite", "person_delete", "person_date_update", "person_date_remove", "gift_update", "gift_remove", "person_log_delete",
            "place_update", "place_remove", "geofence_update",
            "inbox_unmute", "inbox_to_task", "inbox_snooze", "inbox_archive", "inbox_restore",
            "library_share_list", "library_share_revoke", "mail_draft_list", "mail_draft_cancel").forEach { tool ->
            assertTrue("$tool is neither lent nor phone-only", tool in DeviceTools.LENT || tool in DeviceTools.PHONE_ONLY)
        }
        listOf("inbox_unmute", "inbox_to_task", "inbox_snooze", "inbox_archive", "inbox_restore").forEach {
            assertTrue("$it should be lent under notifications", it in DeviceTools.LENT && DeviceTools.groupOf(it) == "notifications")
        }
        listOf("place_update", "place_remove", "geofence_update").forEach {
            assertTrue("$it should be lent under location", it in DeviceTools.LENT && DeviceTools.groupOf(it) == "location")
        }
        listOf("list_lists", "list_create", "list_rename", "list_delete", "list_item_update", "list_item_delete", "list_item_move",
            "person_update", "person_favorite", "person_delete", "person_date_update", "person_date_remove", "gift_update", "gift_remove", "person_log_delete",
            "library_share_list", "library_share_revoke", "mail_draft_list", "mail_draft_cancel").forEach {
            assertTrue("$it must stay phone-only with a reason", it in DeviceTools.PHONE_ONLY && it !in DeviceTools.LENT)
            assertTrue("$it needs a phone-only reason", DeviceTools.PHONE_ONLY[it].orEmpty().isNotBlank())
        }
    }

    @Test fun featuresDocTellsTheTruthAboutParityAndDeferrals() {
        val doc = listOf(File("docs/features.md"), File("../docs/features.md")).firstOrNull { it.exists() }
            ?: error("docs/features.md not found from ${File(".").absolutePath}")
        val text = doc.readText()
        assertTrue("the old false lists parity sentence is still there", !text.contains("reaches the same rows with"))
        listOf("list_lists", "list_item_update", "person_update", "place_update", "inbox_restore", "task_list", "library_share_list", "mail_draft_list")
            .forEach { assertTrue("docs/features.md lacks $it", text.contains(it)) }
        listOf("meetings are server-flag-only", "workflow and CRM update/delete are UI-only", "Mail drafts UI panel remains pending")
            .forEach { phrase -> assertTrue("docs/features.md lacks deferral '$phrase'", text.contains(phrase, ignoreCase = true)) }
    }
}
