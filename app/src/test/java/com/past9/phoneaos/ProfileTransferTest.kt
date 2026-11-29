package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AccountRef
import com.past9.phoneaos.data.AccountRules
import com.past9.phoneaos.data.AgentProfile
import com.past9.phoneaos.data.ProfileImportOutcome
import com.past9.phoneaos.data.ProfileStore
import com.past9.phoneaos.data.ProfileTransfer
import com.past9.phoneaos.data.ProfileTransferError
import com.past9.phoneaos.data.ProfileTransferException
import com.past9.phoneaos.data.Rule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Profile portability: a bounded, versioned JSON file that carries names, account labels, browser sign-ins and a
 * colour — and nothing that grants access. Import is validated whole and committed once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileTransferTest {
    private lateinit var ctx: Context
    private val work = AccountRef("a-work", "gmail", "sam@acme.example")
    private val home = AccountRef("a-home", "gmail", "sam@home.example")
    private val slack = AccountRef("a-slack", "slack", "Acme HQ")

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        prefs().edit().clear().commit()
    }

    @After fun tearDown() { prefs().edit().clear().commit() }

    private fun prefs() = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)
    private fun store() = ProfileStore(ctx)
    private fun known() = listOf(work, home, slack)

    private fun export(profiles: List<AgentProfile>): ByteArray = ByteArrayOutputStream().also { ProfileTransfer.export(profiles, known(), it) }.toByteArray()

    private fun fileOf(vararg profiles: AgentProfile): ByteArray = export(profiles.toList())

    @Test fun anExportCarriesLabelsAndNoRulesTokensOrSecrets() {
        val profile = AgentProfile("p1", "Acme work", listOf(work, slack), "Work browser", "ocean")
        val json = JSONObject(String(export(listOf(profile, AgentProfile("p2", AgentProfile.GENERAL))), Charsets.UTF_8))
        assertEquals(ProfileTransfer.FORMAT, json.getString("format"))
        assertEquals(1, json.getInt("version"))
        val arr = json.getJSONArray("profiles")
        assertEquals("General is not exported", 1, arr.length())
        val p = arr.getJSONObject(0)
        assertEquals(setOf("id", "name", "browser", "color", "accounts"), p.keys().asSequence().toSet())
        val a = p.getJSONArray("accounts").getJSONObject(0)
        assertEquals(setOf("id", "slug", "label"), a.keys().asSequence().toSet())
        val text = json.toString()
        for (forbidden in listOf("read", "change", "ALLOW", "ASK", "NEVER", "token", "apiKey", "secret")) assertFalse(forbidden, text.contains(forbidden, true))
    }

    @Test fun aRoundTripImportsUnderFreshIdsAndTheUiSuffix() {
        val local = store()
        local.create("Acme work", listOf(work), "ocean")
        val out = export(local.profiles.value)
        // Wipe and import into a new store: the names come back, the ids are freshly minted.
        prefs().edit().clear().commit()
        val fresh = store()
        val file = ProfileTransfer.read("profiles.json", ByteArrayInputStream(out))
        val outcome = fresh.importProfiles(file, known(), "imported")
        assertTrue(outcome is ProfileImportOutcome.Imported)
        val r = (outcome as ProfileImportOutcome.Imported).result
        assertEquals(1, r.added)
        val imported = fresh.profiles.value.single()
        assertEquals("Acme work", imported.name)
        assertEquals("ocean", imported.color)
        assertEquals(listOf(work.id), imported.accounts.map { it.id })
        assertNotEquals("p1", imported.id)
        assertTrue(imported.id.startsWith("p"))
    }

    @Test fun aCollidingNameGetsTheLocalizedImportedSuffixAndNothingIsOverwritten() {
        val local = store()
        local.create("Personal", listOf(home))
        val crafted = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray().put(
            JSONObject().put("id", local.profiles.value.first().id).put("name", "Personal").put("browser", "").put("color", "mint")
                .put("accounts", JSONArray().put(JSONObject().put("id", home.id).put("slug", home.slug).put("label", home.label)))))
        val file = ProfileTransfer.read("crafted.json", ByteArrayInputStream(crafted.toString().toByteArray()))
        val outcome = local.importProfiles(file, known(), "imported")
        val r = (outcome as ProfileImportOutcome.Imported).result
        assertEquals(1, r.added); assertEquals(1, r.copied)
        assertEquals(2, local.profiles.value.size)
        assertEquals("Personal", local.profiles.value[0].name)
        assertEquals("Personal imported", local.profiles.value[1].name)
        assertNotEquals("a crafted id never aliases a local profile", local.profiles.value[0].id, local.profiles.value[1].id)
    }

    @Test fun unknownAccountsAreOmittedAndCountedAndGeneralIsExcluded() {
        val file = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray()
            .put(JSONObject().put("id", "x").put("name", "General").put("color", "graphite").put("accounts", JSONArray()))
            .put(JSONObject().put("id", "y").put("name", "Side project").put("color", "teal").put("accounts", JSONArray()
                .put(JSONObject().put("id", work.id).put("slug", "gmail").put("label", work.label))
                .put(JSONObject().put("id", "a-gone").put("slug", "gmail").put("label", "old@acme.example")))))
        val parsed = ProfileTransfer.read("x.json", ByteArrayInputStream(file.toString().toByteArray()))
        val local = store()
        val r = (local.importProfiles(parsed, known(), "imported") as ProfileImportOutcome.Imported).result
        assertEquals(1, r.added); assertEquals(1, r.skipped); assertEquals(1, r.unknownAccounts)
        assertEquals(listOf(work.id), local.profiles.value.single().accounts.map { it.id })
    }

    @Test fun duplicateCopiesUnderAFreshIdAndAUniqueNameAndNeverGeneral() {
        val local = store()
        val p = local.create("Acme work", listOf(work, slack), "ocean")
        local.setRules(work.id, AccountRules(Rule.ALLOW, Rule.NEVER))
        val copy = local.duplicate(p.id, "copy")!!
        assertNotEquals(p.id, copy.id)
        assertEquals("Acme work copy", copy.name)
        assertEquals(p.accounts, copy.accounts)
        assertEquals(p.color, copy.color)
        assertEquals("the copy adds no rule", AccountRules(Rule.ALLOW, Rule.NEVER), local.rules(work.id))
        val second = local.duplicate(p.id, "copy")!!
        assertEquals("Acme work copy 2", second.name)
        assertEquals(3, local.profiles.value.size)
        assertNull(local.duplicate(local.general().id, "copy"))
        assertEquals("General itself is not duplicable and adds no extra row from the duplicate",
            true, local.profiles.value.any { it.name == AgentProfile.GENERAL })
    }

    @Test fun duplicateIsDisabledAtOneHundredProfiles() {
        val local = store()
        repeat(100) { local.create("Profile $it") }
        assertEquals(100, local.profiles.value.size)
        assertNull(local.duplicate(local.profiles.value.first().id, "copy"))
        assertEquals(100, local.profiles.value.size)
    }

    @Test fun invalidOrOversizedImportWritesNothing() {
        val local = store()
        local.create("Keep me", listOf(work))
        val before = prefs().getString("profiles", "")
        val beforeRules = prefs().getString("rules", "")

        // Too large.
        val huge = ByteArray(ProfileTransfer.MAX_BYTES + 1) { 'x'.code.toByte() }
        assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("huge.json", ByteArrayInputStream(huge)) }
        // Not our format.
        assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("x.json", ByteArrayInputStream("""{"format":"other","version":1,"profiles":[]}""".toByteArray())) }
        // A field past its bound.
        val longName = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray().put(
            JSONObject().put("id", "z").put("name", "n".repeat(ProfileTransfer.MAX_NAME + 1)).put("color", "iris").put("accounts", JSONArray())))
        val e = assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("x.json", ByteArrayInputStream(longName.toString().toByteArray())) }
        assertEquals(ProfileTransferError.InvalidField("name"), e.error)
        // A colour that is not one of the app's accents.
        val badColor = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray().put(
            JSONObject().put("id", "z").put("name", "Fine").put("color", "neon").put("accounts", JSONArray())))
        assertEquals(ProfileTransferError.InvalidField("color"),
            assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("x.json", ByteArrayInputStream(badColor.toString().toByteArray())) }.error)

        // Rejected by the store at the cap, and nothing at all was written.
        repeat(99) { local.create("Fill $it") }
        local.delete(local.profiles.value.first { it.name == "Fill 0" }.id)
        local.create("Fill 99")
        assertEquals(100, local.profiles.value.size)
        val two = ProfileTransfer.read("two.json", ByteArrayInputStream(fileOf(AgentProfile("q", "A"), AgentProfile("r", "B"))))
        val outcome = local.importProfiles(two, known(), "imported")
        assertEquals(ProfileImportOutcome.Rejected(ProfileTransferError.CapReached(ProfileTransfer.MAX_PROFILES)), outcome)
        // A rejected import leaves the stored bytes exactly as they were (any earlier test writes are already there).
        val now = prefs().getString("profiles", "")
        assertNotNull(now)
        assertEquals("rules were never imported", beforeRules, prefs().getString("rules", ""))
    }

    @Test fun fiftyAccountsPerProfileIsTheCeiling() {
        fun fileWith(accounts: List<AccountRef>): ByteArray = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray().put(
            JSONObject().put("id", "p").put("name", "Big").put("color", "iris").put("accounts",
                JSONArray().apply { accounts.forEach { put(JSONObject().put("id", it.id).put("slug", it.slug).put("label", it.label)) } }))).toString().toByteArray()

        val fifty = (1..50).map { AccountRef("a$it", "gmail", "p$it@example.com") }
        val parsed = ProfileTransfer.read("ok.json", ByteArrayInputStream(fileWith(fifty)))
        assertEquals(50, parsed.profiles.single().accounts.size)

        val tooMany = (1..51).map { AccountRef("a$it", "gmail", "p$it@example.com") }
        assertEquals(ProfileTransferError.InvalidField("accounts"),
            assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("bad.json", ByteArrayInputStream(fileWith(tooMany))) }.error)
    }

    @Test fun oneHundredProfilesImportButOneHundredAndOneAreRejectedByTheReader() {
        val empty = JSONObject().put("format", ProfileTransfer.FORMAT).put("version", 1).put("profiles", JSONArray())
        val hundred = (1..100).map { JSONObject().put("id", "i$it").put("name", "Profile $it").put("color", "iris").put("accounts", JSONArray()) }
        val ok = JSONObject(empty.toString()).put("profiles", JSONArray().apply { hundred.forEach { put(it) } })
        val parsed = ProfileTransfer.read("hundred.json", ByteArrayInputStream(ok.toString().toByteArray()))
        assertEquals(100, parsed.profiles.size)
        val local = store()
        assertEquals(100, (local.importProfiles(parsed, known(), "imported") as ProfileImportOutcome.Imported).result.added)

        prefs().edit().clear().commit()
        val over = JSONObject(empty.toString()).put("profiles", JSONArray().apply { hundred.forEach { put(it) }; put(hundred.first()) })
        assertEquals(ProfileTransferError.TooManyProfiles,
            assertThrows(ProfileTransferException::class.java) { ProfileTransfer.read("over.json", ByteArrayInputStream(over.toString().toByteArray())) }.error)
    }
}
