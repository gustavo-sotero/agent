package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.cards.Card
import com.past9.phoneaos.cards.CardStore
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TurnRow
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.system.AgentLog
import com.past9.phoneaos.tools.LocalVaultFillBridge
import com.past9.phoneaos.tools.LocalVaultFillTool
import com.past9.phoneaos.tools.LocalVaultListTool
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultFillTool
import com.past9.phoneaos.tools.VaultPaymentRequestTool
import com.past9.phoneaos.tools.VaultTotpTool
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Secret-canary sink audit: after local/server vault fill, TOTP and metadata-only payment request (including a
 * throwing engine whose exception message contains the secret), none of the canaries appear in tool results, prompts,
 * chat rows, turn transcripts, cards, AgentLog events, plain settings metadata or any Room database cell.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultCanarySinkTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var db: AppDb
    private lateinit var server: MockWebServer
    private lateinit var cards: CardStore

    private val nonce = java.util.UUID.randomUUID().toString().take(8)
    private val loginCanary = "canary-vault-login-$nonce"
    private val engineCanary = "canary-throwing-engine-$nonce"
    private val serverEchoCanary = "canary-server-echo-$nonce"
    private val paymentCanary = "canary-payment-secret-$nonce"

    private class Ctx(private val db: AppDb) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long =
            db.chat().insert(ChatItem(kind = "activity", text = text, meta = meta.toString()))
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private class Bridge(var current: String, private val fail: Boolean = false) : LocalVaultFillBridge {
        var delivered: String? = null
        override suspend fun currentUrl(): String = current
        override suspend fun fillSecret(ref: String?, selector: String?, secret: String): Boolean {
            if (fail) throw IllegalStateException("engine exploded while typing $secret")
            delivered = secret
            return true
        }
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        db = AppDb.inMemory(ctx)
        server = MockWebServer(); server.start()
        cards = CardStore(ctx)
    }

    @After fun tearDown() {
        runCatching { server.shutdown() }
        runCatching { db.close() }
    }

    @Test fun canariesNeverReachAnySinkAfterFillTotpPaymentOrThrowingEngine() = runBlocking {
        val all = mutableListOf<String>()
        fun record(label: String, value: String) { all += "$label=$value" }

        // Local vault: login secret, TOTP seed, and a second login for the throwing-engine path.
        val vault = LocalVault(settings) { 1_700_000_000_000L }
        val login = vault.put("Shop login", "https://shop.example", "login", loginCanary).getOrThrow()
        val throwing = vault.put("Engine login", "https://engine.example", "login", engineCanary).getOrThrow()
        val totp = vault.put("Bank OTP", "https://bank.example", "totp", "JBSWY3DPEHPK3PXP").getOrThrow()
        val expectedCode = vault.totp(totp.id, 1_700_000_000_000L)!!
        record("metadata", vault.list().toString())

        val toolCtx = Ctx(db)
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        record("localList", LocalVaultListTool(vault).run(JSONObject(), toolCtx))

        // Local fill (success) + local fill with a throwing engine.
        val localFill = LocalVaultFillTool(vault, Bridge("https://shop.example"), gate)
        val localOut = localFill.run(JSONObject().put("vault_ref", login.id).put("selector", "#password"), toolCtx)
        assertEquals("""{"filled":true}""", localOut)
        record("localFill", localOut)
        val throwingFill = LocalVaultFillTool(vault, Bridge("https://engine.example", fail = true), gate)
        val throwOut = throwingFill.run(JSONObject().put("vault_ref", throwing.id).put("selector", "#password"), toolCtx)
        assertEquals("""{"filled":false}""", throwOut)
        record("throwingFill", throwOut)

        // Server vault tools: fill, TOTP, and metadata-only manual payment.
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val route = ServerRoute(ServerLink(settings))
        server.enqueue(MockResponse().setBody("""{"grantId":"g1","filled":true,"secret":"$serverEchoCanary","debug":"$loginCanary"}"""))
        val serverFillOut = VaultFillTool(route, vault, gate).run(
            JSONObject().put("item_id", login.id).put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password"), toolCtx)
        assertEquals("""{"filled":true}""", serverFillOut)
        record("serverFill", serverFillOut)

        server.enqueue(MockResponse().setBody("""{"filled":true,"code":"$expectedCode","echo":"$engineCanary"}"""))
        val totpOut = VaultTotpTool(route, vault, gate).run(
            JSONObject().put("item_id", totp.id).put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#otp"), toolCtx)
        assertEquals("""{"filled":true}""", totpOut)
        record("totp", totpOut)

        server.enqueue(MockResponse().setBody("""
            {"ok":true,"status":"manual_required","approvalRequired":true,"approvalId":"ap-1","reason":"manual_private_form_no_card_storage",
             "invoice":{"mode":"manual","flow":"private_form_manual","privateForm":true,"manualPurchase":true,"approvalRequired":true,
               "issuerConfigured":false,"merchant":"Shop","value":12.9,"amountCents":1290,"currency":"USD","total":"12.90 USD",
               "pan":"4111111111111111","cvv":"123","secret":"$paymentCanary","echo":"$loginCanary"}}
        """))
        val payOut = VaultPaymentRequestTool(route, gate).run(
            JSONObject().put("merchant", "Shop").put("amount_cents", 1290).put("currency", "usd"), toolCtx)
        record("payment", payOut)
        assertFalse(payOut.contains("4111111111111111")); assertFalse(payOut.contains(paymentCanary))

        // Prompt / transcript / chat / card / event log sinks get the model-visible outputs.
        val prompt = "SYSTEM PROMPT\n" + all.joinToString("\n")
        record("prompt", prompt)
        val outputs = listOf(localOut, throwOut, serverFillOut, totpOut, payOut)
        outputs.forEachIndexed { i, out ->
            db.chat().insert(ChatItem(kind = "assistant", text = out, meta = JSONObject().put("tool", "vault").put("i", i).toString()))
            db.chat().insert(ChatItem(kind = "activity", text = "vault step $i", meta = JSONObject().put("tool", "vault").toString()))
            db.chat().insertTurn(TurnRow(thread = "main", json = JSONObject().put("role", "tool").put("content", out).toString()))
            AgentLog.record(db, "vault", 0, "vault step $i", out, "ok")
            cards.put(Card(id = "sink-$i", title = "Vault step $i", html = "", openui = "", data = JSONObject().put("result", out).toString()))
        }

        // Plain settings extras (metadata only; secret storage prefs are intentionally excluded).
        val plainPrefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).all
        plainPrefs.forEach { (k, v) -> record("prefs:$k", v?.toString().orEmpty()) }

        // Card files and other app files.
        ctx.filesDir.walkTopDown().filter { it.isFile && !it.name.startsWith("secrets") }.forEach { f ->
            record("file:${f.name}", runCatching { f.readBytes().toString(Charsets.ISO_8859_1) }.getOrDefault(""))
        }

        // Every Room database cell (chat, turns, agent_events and all other tables).
        val raw = db.openHelper.readableDatabase
        val tables = mutableListOf<String>()
        raw.query("SELECT name FROM sqlite_master WHERE type='table'").use { c -> while (c.moveToNext()) tables += c.getString(0) }
        for (table in tables) {
            raw.query("SELECT * FROM \"${table.replace("\"", "\"\"")}\"").use { c ->
                while (c.moveToNext()) {
                    for (i in 0 until c.columnCount) {
                        val value = runCatching { c.getString(i) }.getOrNull() ?: continue
                        record("db:$table.${c.getColumnName(i)}", value)
                    }
                }
            }
        }

        val blob = all.joinToString("\n")
        listOf(loginCanary, engineCanary, serverEchoCanary, paymentCanary).forEach { canary ->
            assertFalse("canary leaked into a sink: $canary", blob.contains(canary))
        }
        assertFalse("TOTP code leaked into a sink", Regex("(?<!\\d)$expectedCode(?!\\d)").containsMatchIn(blob))
        assertFalse("406/pan leaked", blob.contains("4111111111111111"))
        assertTrue(all.any { it.startsWith("db:chat_items.text=") })
        assertTrue(all.any { it.startsWith("file:sink-0.json=") })
        assertTrue(all.any { it.startsWith("db:agent_events.line=") })
        assertTrue(all.any { it.startsWith("prompt=") })
    }
}
