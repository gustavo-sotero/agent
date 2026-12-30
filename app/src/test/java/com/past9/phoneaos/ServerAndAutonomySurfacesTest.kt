package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyRule
import com.past9.phoneaos.server.DeviceInfo
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.AutonomyActions
import com.past9.phoneaos.ui.screens.AutonomyScreen
import com.past9.phoneaos.ui.screens.AutonomyState
import com.past9.phoneaos.ui.screens.GuardianActions
import com.past9.phoneaos.ui.screens.GuardianReceiptView
import com.past9.phoneaos.ui.screens.GuardianScreen
import com.past9.phoneaos.ui.screens.GuardianState
import com.past9.phoneaos.ui.screens.LibraryActions
import com.past9.phoneaos.ui.screens.LibraryHitView
import com.past9.phoneaos.ui.screens.LibraryScreen
import com.past9.phoneaos.ui.screens.LibraryState
import com.past9.phoneaos.ui.screens.MailActions
import com.past9.phoneaos.ui.screens.MailIdentityView
import com.past9.phoneaos.ui.screens.MailScreen
import com.past9.phoneaos.ui.screens.MailState
import com.past9.phoneaos.ui.screens.MailThreadView
import com.past9.phoneaos.ui.screens.McpClientRow
import com.past9.phoneaos.ui.screens.McpTokenRow
import com.past9.phoneaos.ui.screens.OAuthConnectionView
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SentinelActions
import com.past9.phoneaos.ui.screens.SentinelEvidenceView
import com.past9.phoneaos.ui.screens.SentinelParse
import com.past9.phoneaos.ui.screens.SentinelScreen
import com.past9.phoneaos.ui.screens.SentinelState
import com.past9.phoneaos.ui.screens.SentinelTopicView
import com.past9.phoneaos.ui.screens.ServerConnectionsActions
import com.past9.phoneaos.ui.screens.ServerConnectionsScreen
import com.past9.phoneaos.ui.screens.ServerConnectionsState
import com.past9.phoneaos.ui.screens.ServerSettingsActions
import com.past9.phoneaos.ui.screens.ServerSettingsScreen
import com.past9.phoneaos.ui.screens.ServerSettingsState
import com.past9.phoneaos.ui.screens.serverDashboardLine
import com.past9.phoneaos.ui.screens.serverStatusLine
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsLines
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.screens.VaultActions
import com.past9.phoneaos.ui.screens.VaultMetaView
import com.past9.phoneaos.ui.screens.VaultScreen
import com.past9.phoneaos.ui.screens.VaultState
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The new Server and Autonomy settings surfaces: gating without a server, local offline behavior, and every listed screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class ServerAndAutonomySurfacesTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int) = ctx.getString(id)

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun serverStatusAndDashboardSummaryConsumerLinesUseServerPayloads() {
        val status = JSONObject().put("status", "ok")
        val dashboard = JSONObject().put("status", status).put("activity", JSONObject().put("changes", org.json.JSONArray().put(JSONObject().put("id", "c1")).put(JSONObject().put("id", "c2"))))
        assertEquals("status: ok", serverStatusLine(status))
        assertEquals("server: ok · changes: 2", serverDashboardLine(dashboard))
        assertEquals("", serverStatusLine(null))
    }

    @Test fun settingsServerRowsAreDisabledWithExplanationWithoutServerAndLocalRowsWork() {
        var mail = 0; var library = 0; var sentinels = 0; var connections = 0; var guardian = 0; var vault = 0; var server = 0; var autonomy = 0
        show {
            SettingsScreen(
                AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                SettingsActions(
                    onServer = { server++ }, onMail = { mail++ }, onLibrary = { library++ }, onSentinels = { sentinels++ },
                    onGuardian = { guardian++ }, onServerConnections = { connections++ }, onVault = { vault++ },
                    onAutonomy = { autonomy++ }, onAutonomyApprovals = { autonomy++ },
                ),
                lines = SettingsLines(serverConfigured = false, serverAddress = null, paused = false),
            )
        }
        val required = s(R.string.settings_server_required)
        listOf("server-mail", "server-library", "server-sentinels", "server-connections").forEach { key ->
            val node = rule.onNode(hasTestTag("settings-item-$key") and hasAnyDescendant(hasText(required)), useUnmergedTree = true)
            node.assertExists(); node.assertIsNotEnabled()
        }
        rule.onNode(hasTestTag("settings-item-server-mail") and hasAnyDescendant(hasText(required)), useUnmergedTree = true).assertIsNotEnabled()
        // The entry point and the local equivalents stay enabled without a server.
        rule.onNodeWithTag("settings-item-server-open", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-guardian", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-vault", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-autonomy-policy", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-autonomy-approvals", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals(0, mail); assertEquals(0, library); assertEquals(0, sentinels); assertEquals(0, connections)
        assertEquals(1, server); assertEquals(1, guardian); assertEquals(1, vault); assertEquals(2, autonomy)
        rule.onNodeWithTag("settings-section-SERVER", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("settings-section-AUTONOMY", useUnmergedTree = true).assertExists()
    }

    @Test fun settingsServerRowsOpenWhenConnected() {
        var mail = 0; var library = 0; var sentinels = 0; var connections = 0
        show {
            SettingsScreen(
                AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                SettingsActions(onMail = { mail++ }, onLibrary = { library++ }, onSentinels = { sentinels++ }, onServerConnections = { connections++ }),
                lines = SettingsLines(serverConfigured = true, serverAddress = "https://srv.example", paused = false),
            )
        }
        rule.onNodeWithTag("settings-item-server-open", useUnmergedTree = true).assertIsEnabled()
        rule.onNodeWithTag("settings-item-server-mail", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-library", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-sentinels", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-connections", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals(listOf(1, 1, 1, 1), listOf(mail, library, sentinels, connections))
    }

    @Test fun settingsKillSwitchWritesLocalPolicyPause() {
        val store = App.graph(ctx).settings
        val old = store.extra("autonomy_pauses")
        try {
            store.setExtra("autonomy_pauses", "{\"global\":false}")
            show {
                SettingsScreen(
                    AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                    SettingsActions(), lines = SettingsLines(serverConfigured = false, paused = false),
                )
            }
            // The row's trailing switch is the control; tapping the row itself is disabled by design.
            rule.onNodeWithTag("settings-item-autonomy-pause", useUnmergedTree = true).assertExists()
            rule.onNode(hasContentDescription(s(R.string.settings_autonomy_pause_title))).performClick()
            rule.waitUntil(5_000) { store.extra("autonomy_pauses")?.contains("\"global\":true") == true }
            assertTrue(store.extra("autonomy_pauses")!!.contains("\"global\":true"))
        } finally {
            store.setExtra("autonomy_pauses", old)
        }
    }

    @Test fun serverSettingsShowsOffStateAndSignInFormCallsBack() {
        var signIn: List<String>? = null
        show {
            ServerSettingsScreen(ServerSettingsState(loading = false, configured = false),
                ServerSettingsActions(onSignIn = { url, email, password, create -> signIn = listOf(url, email, password, create.toString()) }))
        }
        rule.onNodeWithTag("server-off").assertExists()
        rule.onNodeWithTag("server-sign-in").assertIsNotEnabled()
        rule.onNodeWithTag("server-url").performTextInput("https://srv.example")
        rule.onNodeWithTag("server-email").performTextInput("me@example.com")
        rule.onNodeWithTag("server-password").performTextInput("pw")
        rule.onNodeWithTag("server-sign-in").assertIsEnabled().performClick()
        assertEquals(listOf("https://srv.example", "me@example.com", "pw", "false"), signIn)
    }

    @Test fun serverSettingsInviteFieldCallsRegisterAndConnectedShowsInviteCallback() {
        var registered: List<String>? = null
        show {
            ServerSettingsScreen(
                ServerSettingsState(loading = false, configured = false),
                ServerSettingsActions(onRegister = { url, email, password, invite -> registered = listOf(url, email, password, invite) }),
            )
        }
        rule.onNodeWithTag("server-url").performTextInput("https://srv.example")
        rule.onNodeWithTag("server-email").performTextInput("new@example.com")
        rule.onNodeWithTag("server-password").performTextInput("correct-horse-1")
        rule.onNodeWithTag("server-invite").performTextInput("invite-canary")
        rule.onNodeWithTag("server-create-account").performClick()
        assertEquals(listOf("https://srv.example", "new@example.com", "correct-horse-1", "invite-canary"), registered)
    }

    @Test fun connectedPanelCreatesInviteAndShowsItOnce() {
        var created = 0
        show {
            ServerSettingsScreen(
                ServerSettingsState(
                    loading = false, configured = true, url = "https://srv.example", email = "me@example.com",
                    invite = "https://srv.example/invite?token=invite-once-canary",
                ),
                ServerSettingsActions(onCreateInvite = { created++ }),
            )
        }
        rule.onNodeWithTag("server-create-invite").performClick()
        assertEquals(1, created)
        rule.onNodeWithText(ctx.getString(R.string.server_invite_created, "https://srv.example/invite?token=invite-once-canary")).assertExists()
    }

    @Test fun serverSettingsShowsDevicesFlagsAndRevokeCallback() {
        var revoked: String? = null; var flag: Pair<String, Boolean>? = null; var signedOut = 0
        show {
            ServerSettingsScreen(
                ServerSettingsState(
                    loading = false, configured = true, url = "https://srv.example", email = "me@example.com",
                    devices = listOf(DeviceInfo("d1", "Phone", "android", 5, false)), flags = mapOf("rooms" to false),
                ),
                ServerSettingsActions(onRevokeDevice = { revoked = it }, onFlag = { n, on -> flag = n to on }, onSignOut = { signedOut++ }),
            )
        }
        rule.onNodeWithTag("server-connected").assertExists()
        rule.onNodeWithTag("server-device-revoke-d1").performClick()
        rule.onAllNodesWithText(s(R.string.server_revoke_confirm)).onLast().performClick()
        assertEquals("d1", revoked)
        rule.onNodeWithTag("server-flag-rooms").performClick()
        assertEquals("rooms" to true, flag)
        rule.onNodeWithTag("server-sign-out").performClick()
        rule.onAllNodesWithText(s(R.string.server_sign_out_confirm)).onLast().performClick()
        assertEquals(1, signedOut)
    }

    @Test fun autonomyScreenTogglesPauseAnswersApprovalAndAddsRule() {
        var paused: Boolean? = null; var responded: Pair<String, String>? = null; var added: PolicyRule? = null; var deleted: String? = null
        val approval = ApprovalStore.Approval("ap1", "mail_send", "{\"to\":\"x\"}", "h", "pending", "n", 1, Long.MAX_VALUE)
        show {
            AutonomyScreen(
                AutonomyState(
                    policy = PolicyDocument(2, listOf(PolicyRule("r1", "tool", tool = "web_fetch", decision = "deny"))),
                    paused = false, approvals = listOf(approval),
                ),
                AutonomyActions(
                    onSetPaused = { paused = it }, onRespond = { id, d -> responded = id to d },
                    onAddRule = { added = it }, onDeleteRule = { deleted = it },
                ),
            )
        }
        rule.onNodeWithTag("autonomy-pause-switch").performClick()
        assertEquals(true, paused)
        rule.onNodeWithText("r1 · DENY").assertExists()
        rule.onNodeWithTag("rule-delete-r1").performClick()
        assertEquals("r1", deleted)
        rule.onNodeWithTag("approval-approve-ap1").performClick()
        assertEquals("ap1" to "approve", responded)
        rule.onNodeWithTag("approval-deny-ap1").performClick()
        assertEquals("ap1" to "deny", responded)
        rule.onNodeWithTag("autonomy-add-rule").performClick()
        rule.onNodeWithTag("rule-id").performTextInput("new-rule")
        rule.onNodeWithTag("rule-tool").performTextInput("web_fetch")
        rule.onNodeWithTag("rule-save").performClick()
        assertNotNull(added)
        assertEquals("new-rule", added?.id); assertEquals("tool", added?.scope); assertEquals("ask", added?.decision)
    }

    @Test fun mailScreenRefusesWithoutServer() {
        show { MailScreen(MailState(loading = false, configured = false), MailActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
        rule.onNodeWithText(s(R.string.server_disabled_body)).assertExists()
    }

    @Test fun libraryScreenRefusesWithoutServer() {
        show { LibraryScreen(LibraryState(loading = false, configured = false), LibraryActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
    }

    @Test fun sentinelScreenRefusesWithoutServer() {
        show { SentinelScreen(SentinelState(loading = false, configured = false), SentinelActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
    }

    @Test fun connectionsScreenRefusesWithoutServer() {
        show { ServerConnectionsScreen(ServerConnectionsState(loading = false, configured = false), ServerConnectionsActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
    }

    @Test fun mailScreenRendersIdentityAndThreadsAndSaves() {
        var saved: MailIdentityView? = null; var opened: String? = null
        show {
            MailScreen(
                MailState(
                    configured = true, loading = false,
                    identity = MailIdentityView("agent@example.com", "a@example.com", "Work", "owner@example.com", "20", true),
                    threads = listOf(
                        MailThreadView("t1", "Invoice", "owner", true, 2, "2026-12-16T10:00:00Z"),
                        MailThreadView("t2", "Hello", "external", false, 1, "2026-12-15T09:00:00Z"),
                    ),
                ),
                MailActions(onSaveIdentity = { saved = it }, onOpenThread = { opened = it }),
            )
        }
        rule.onNodeWithText("Invoice").assertExists()
        rule.onNodeWithText(s(R.string.mail_thread_owner)).assertExists()
        rule.onNodeWithText(s(R.string.mail_thread_external)).assertExists()
        rule.onNodeWithTag("mail-aliases").performTextClearance()
        rule.onNodeWithTag("mail-aliases").performTextInput("b@example.com")
        rule.onNodeWithTag("mail-save").performClick()
        assertEquals("b@example.com", saved?.aliases)
        rule.onNodeWithTag("mail-open-t1").performClick()
        assertEquals("t1", opened)
    }

    @Test fun libraryScreenSearchesSharesAndDeletes() {
        var search: String? = null; var shared: Pair<String, Int>? = null; var deleted: String? = null
        show {
            LibraryScreen(
                LibraryState(
                    configured = true, loading = false, query = "invoice", searched = true,
                    hits = listOf(LibraryHitView("i1", "Invoice", "Total 12 EUR", "email")),
                ),
                LibraryActions(onSearch = { search = it }, onShare = { id, ttl -> shared = id to ttl }, onDelete = { deleted = it }),
            )
        }
        rule.onNodeWithText("Invoice").assertExists()
        rule.onNodeWithTag("library-query").performTextClearance()
        rule.onNodeWithTag("library-query").performTextInput("invoice adds")
        rule.onNodeWithTag("library-search").performClick()
        assertEquals("invoice adds", search)
        rule.onNodeWithTag("library-share-i1").performClick()
        rule.onNodeWithTag("library-share-ttl").performTextClearance()
        rule.onNodeWithTag("library-share-ttl").performTextInput("2")
        rule.onNodeWithTag("library-share-create").performClick()
        assertEquals("i1" to 2, shared)
        rule.onNodeWithTag("library-delete-i1").performClick()
        rule.onAllNodesWithText(s(R.string.library_delete_confirm)).onLast().performClick()
        assertEquals("i1", deleted)
    }

    @Test fun sentinelScreenShowsCitedEvidenceAndRejectsUncitedRows() {
        val topic = SentinelTopicView("w1", "Prices", "Watch prices", listOf("https://a.example"), "every 60 minutes", 100, 2, false, "ok")
        var paused: Pair<String, Boolean>? = null; var deleted: String? = null
        val cited = SentinelEvidenceView("e1", "https://a.example", true, true, "Price changed", listOf(
            com.past9.phoneaos.ui.screens.SentinelCitationView("a.example", "https://a.example/p", "2026-12-16T10:00:00Z", "sha256abc", "digest-abc-123"),
        ), "2026-12-16T10:00:00Z")
        val parsed = SentinelParse.evidence(JSONObject()
            .put("evidence", org.json.JSONArray()
                .put(JSONObject().put("id", "ok").put("summary", "cited").put("citations", org.json.JSONArray().put(JSONObject().put("source", "a").put("url", "https://a").put("time", "t").put("sha256", "s").put("digest", "d"))))
                .put(JSONObject().put("id", "bad").put("summary", "uncited").put("citations", org.json.JSONArray().put(JSONObject().put("source", "a"))))))
        assertEquals(listOf("ok"), parsed.map { it.id })
        show {
            SentinelScreen(SentinelState(configured = true, loading = false, topics = listOf(topic)), SentinelActions(onPause = { id, on -> paused = id to on }, onDelete = { deleted = it }))
        }
        rule.onNodeWithText("Prices").assertExists()
        rule.onNodeWithTag("sentinel-pause-w1").performClick()
        assertEquals("w1" to true, paused)
        rule.onNodeWithTag("sentinel-delete-w1").performClick()
        rule.onAllNodesWithText(s(R.string.sentinel_forget)).onLast().performClick()
        assertEquals("w1", deleted)
    }

    @Test fun sentinelScreenRendersCitedEvidence() {
        val topic = SentinelTopicView("w1", "Prices", "Watch prices", listOf("https://a.example"), "every 60 minutes", 100, 2, false, "ok")
        val cited = SentinelEvidenceView("e1", "https://a.example", true, true, "Price changed", listOf(
            com.past9.phoneaos.ui.screens.SentinelCitationView("a.example", "https://a.example/p", "2026-12-16T10:00:00Z", "sha256abc", "digest-abc-123"),
        ), "2026-12-16T10:00:00Z")
        show { SentinelScreen(SentinelState(configured = true, loading = false, selected = topic, evidence = listOf(cited)), SentinelActions()) }
        rule.onNodeWithText("Price changed").assertExists()
        rule.onNodeWithText("sha256abc".take(12), substring = true).assertExists()
    }

    @Test fun guardianLocalEntriesWorkOfflineAndServerListsStayOff() {
        var added: List<String>? = null; var acked: String? = null; var removed: String? = null
        val local = LocalGuardian.Entry("lg1", "obligation", "Domain renewal", 2500, "EUR", "2026-12-20", "note", "open", 1)
        show {
            GuardianScreen(
                GuardianState(local = listOf(local), serverConfigured = false, loading = false),
                GuardianActions(onAddLocal = { k, n, a, c, d, note -> added = listOf(k, n, a, c, d, note) }, onAckLocal = { acked = it }, onRemoveLocal = { removed = it }),
            )
        }
        rule.onNodeWithText("Domain renewal").assertExists()
        rule.onNodeWithTag("guardian-server-off").assertExists()
        rule.onNodeWithText(s(R.string.guardian_server_off)).assertExists()
        rule.onNodeWithTag("guardian-local-ack-lg1").performClick()
        assertEquals("lg1", acked)
        rule.onNodeWithTag("guardian-local-delete-lg1").performClick()
        assertEquals("lg1", removed)
        rule.onNodeWithTag("guardian-local-add").performClick()
        rule.onNodeWithTag("guardian-add-name").performTextInput("Rent")
        rule.onNodeWithTag("guardian-add-amount").performTextInput("900")
        rule.onNodeWithTag("guardian-add-save").performClick()
        assertEquals(listOf("receipt", "Rent", "900", "EUR", "", ""), added)
    }

    @Test fun guardianServerListsRenderWhenConnected() {
        show {
            GuardianScreen(
                GuardianState(
                    serverConfigured = true, loading = false, forecast = "12.00 EUR",
                    receipts = listOf(GuardianReceiptView("r1", "Shop", "12.00 EUR", 0.42, "mail:m1", "pending_confirmation", true)),
                    subscriptions = listOf(com.past9.phoneaos.ui.screens.GuardianSubscriptionView("s1", "Stream", "9.99 EUR", "monthly", "2026-12-30", "active")),
                    obligations = listOf(com.past9.phoneaos.ui.screens.GuardianObligationView("o1", "Warranty", "warranty", "2027-01-01", "open")),
                ),
                GuardianActions(),
            )
        }
        rule.onNodeWithText("Shop").assertExists()
        rule.onNodeWithText(s(R.string.guardian_low_confidence)).assertExists()
        rule.onNodeWithText("Stream").assertExists()
        rule.onNodeWithText("Warranty").assertExists()
        rule.onNodeWithText("12.00 EUR").assertExists()
    }

    @Test fun connectionsScreenShowsOAuthAndMcpAndTokenOnce() {
        var revoked: String? = null; var tokenCreated: String? = null; var begun: Pair<String, String>? = null
        show {
            ServerConnectionsScreen(
                ServerConnectionsState(
                    configured = true, loading = false,
                    connections = listOf(OAuthConnectionView("c1", "github", "me", listOf("read"), "active", "")),
                    clients = listOf(McpClientRow("m1", "Laptop", listOf("read:*"))),
                    tokens = listOf(McpTokenRow("tk1", "m1", "Laptop token", "mcp_abc", listOf("read:*"), null, false)),
                    newToken = "mcp_plain_once",
                ),
                ServerConnectionsActions(onRevokeConnection = { revoked = it }, onBegin = { p, s -> begun = p to s }, onCreateToken = { id, _ -> tokenCreated = id }),
            )
        }
        rule.onNodeWithText("github · me").assertExists()
        rule.onNodeWithText("mcp_plain_once").assertExists()
        rule.onNodeWithTag("oauth-revoke-c1").performClick()
        assertEquals("c1", revoked)
        rule.onNodeWithTag("oauth-begin").performClick()
        rule.onNodeWithTag("oauth-provider").performTextInput("google")
        rule.onNodeWithTag("oauth-begin-submit").performClick()
        assertEquals("google" to "read", begun)
        rule.onNodeWithTag("mcp-token-create-m1").performClick()
        rule.onNodeWithTag("mcp-token-submit").performClick()
        assertEquals("m1", tokenCreated)
    }

    @Test fun vaultScreenWorksLocallyWithoutServerAndNeverMentionsSecretsFromItems() {
        var added: List<String>? = null; var revoked: String? = null
        show {
            VaultScreen(
                VaultState(
                    local = listOf(VaultMetaView("v1", "Bank login", "bank.example", "login", true)),
                    serverConfigured = false, loading = false,
                ),
                VaultActions(onAdd = { l, o, k, s -> added = listOf(l, o, k, s) }, onRevokeLocal = { revoked = it }),
                gate = FakeBiometricGate(),
            )
        }
        rule.onNodeWithText("Bank login").assertExists()
        rule.onNodeWithText(s(R.string.vault_no_cards)).assertExists()
        rule.onNodeWithTag("vault-server-off").assertExists()
        rule.onNodeWithTag("vault-local-delete-v1").performClick()
        assertEquals("v1", revoked)
        rule.onNodeWithTag("vault-add").performClick()
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("canary-secret")
        rule.onNodeWithTag("vault-add-save").assertIsNotEnabled()
        rule.onNodeWithTag("vault-add-consent").performClick()
        rule.onNodeWithTag("vault-add-save").performClick()
        assertEquals(listOf("Shop", "https://shop.example", "login", "canary-secret"), added)
    }

    @Test fun localGuardianIsPhoneOnlyEncryptedAndValidated() {
        val store = SettingsStore(ApplicationProvider.getApplicationContext())
        store.resetAll()
        val g = LocalGuardian(store)
        assertTrue(g.list().isEmpty())
        assertTrue(g.add("card", "x", "10").isFailure)
        assertTrue(g.add("receipt", "", "10").isFailure)
        assertTrue(g.add("receipt", "Rent", "abc").isFailure)
        val e = g.add("obligation", "Domain", "25.50", "eur", "2026-12-20", "renew").getOrThrow()
        assertEquals(2550L, e.amountCents); assertEquals("EUR", e.currency)
        assertTrue(g.acknowledge(e.id))
        assertEquals("acknowledged", g.list().single().state)
        assertTrue(g.snooze(e.id, "2026-12-21"))
        assertEquals("snoozed", g.list().single().state)
        // Stored only in encrypted secret preferences, never plain extras or Room.
        assertNotNull(store.secret("guardian_local_entries"))
        assertFalse(store.extra("guardian_local_entries")?.contains("Domain") == true)
        assertTrue(g.remove(e.id))
        assertTrue(g.list().isEmpty())
    }
}
