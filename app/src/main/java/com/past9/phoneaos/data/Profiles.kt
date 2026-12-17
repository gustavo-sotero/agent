package com.past9.phoneaos.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One signed-in account of a connected app (work Gmail, personal Gmail...), by its Composio account id. */
data class AccountRef(val id: String, val slug: String, val label: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("slug", slug).put("label", label)
    companion object { fun from(o: JSONObject) = AccountRef(o.optString("id"), o.optString("slug"), o.optString("label")) }
}

/**
 * A part of the user's life ("Acme work", "Personal"): the connected accounts that belong to it and,
 * optionally, which browser profile is signed in for it. A helper handed a profile can only use those
 * accounts. One account can sit in any number of profiles.
 */
data class AgentProfile(val id: String, val name: String, val accounts: List<AccountRef> = emptyList(), val browser: String = "",
                        /** One of the app's accent ids (ui.theme.Accents): its helpers show in this colour. */
                        val color: String = "iris",
                        /** Named team agent fields, additive with defaults so older profiles stay valid. */
                        val role: String = "", val instructions: String = "", val memoryScope: String = "all",
                        val model: String = "", val avatar: String = "", val enabled: Boolean = true) {
    fun has(accountId: String) = accounts.any { it.id == accountId }
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("browser", browser).put("color", color)
        .put("accounts", JSONArray(accounts.map { it.toJson() }))
        .put("role", role).put("instructions", instructions).put("memoryScope", memoryScope)
        .put("model", model).put("avatar", avatar).put("enabled", enabled)
    companion object {
        fun from(o: JSONObject) = AgentProfile(o.optString("id"), o.optString("name"),
            o.optJSONArray("accounts")?.let { a -> (0 until a.length()).map { AccountRef.from(a.getJSONObject(it)) } }.orEmpty(), o.optString("browser"),
            o.optString("color").ifBlank { COLORS[Math.floorMod(o.optString("name").lowercase().hashCode(), COLORS.size)] },
            role = o.optString("role"), instructions = o.optString("instructions"),
            memoryScope = o.optString("memoryScope").ifBlank { "all" }, model = o.optString("model"), avatar = o.optString("avatar"),
            enabled = o.optBoolean("enabled", true))
        /** profiles.list from a linked computer: its profiles as the phone draws them, General left out. */
        fun fromComputer(raw: Any?): List<AgentProfile> {
            val a = raw as? JSONArray ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() && !it.optBoolean("general") }.map { o ->
                val acc = o.optJSONArray("accounts") ?: JSONArray()
                val refs = (0 until acc.length()).mapNotNull { acc.optJSONObject(it) }.map { r -> AccountRef(r.optString("id"), r.optString("app").ifBlank { r.optString("slug") }, r.optString("label")) }
                from(JSONObject().put("id", o.optString("id")).put("name", o.optString("name").ifBlank { "Profile" }).put("color", o.optString("color")).put("browser", o.optString("browser")).put("accounts", JSONArray(refs.map { it.toJson() })))
            }
        }
        /** The colours a profile can take, in the order new profiles get them. */
        val COLORS = listOf("ocean", "ember", "mint", "violet", "rose", "sunflower", "teal", "red", "sky", "forest", "magenta", "tangerine", "lime", "iris", "graphite")
        /** Jobs that need none of the user's accounts (web research, the phone's own tools) run here. */
        const val GENERAL = "General"
    }
}

/** What the agent may do in one account without the user. */
enum class Rule(val label: String) { ALLOW("Allowed"), ASK("Ask me"), NEVER("Never") }

/** Per account: reading (search, list, fetch) and changing things (send, post, create, delete...). */
data class AccountRules(val read: Rule = Rule.ALLOW, val change: Rule = Rule.ASK) {
    fun toJson(): JSONObject = JSONObject().put("read", read.name).put("change", change.name)
    companion object {
        val DEFAULT = AccountRules()
        fun from(o: JSONObject) = AccountRules(runCatching { Rule.valueOf(o.optString("read")) }.getOrDefault(Rule.ALLOW), runCatching { Rule.valueOf(o.optString("change")) }.getOrDefault(Rule.ASK))
    }
}

/** Profiles and per-account rules, kept on the phone in plain prefs (no secrets in here). */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    private val _profiles = MutableStateFlow(readProfiles())
    val profiles: StateFlow<List<AgentProfile>> = _profiles
    private val _rules = MutableStateFlow(readRules())
    val rules: StateFlow<Map<String, AccountRules>> = _rules

    private fun readProfiles(): List<AgentProfile> = runCatching {
        val a = JSONArray(prefs.getString("profiles", "[]")); (0 until a.length()).map { AgentProfile.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    private fun readRules(): Map<String, AccountRules> = runCatching {
        val o = JSONObject(prefs.getString("rules", "{}")!!); o.keys().asSequence().associateWith { AccountRules.from(o.getJSONObject(it)) }
    }.getOrDefault(emptyMap())

    private fun saveProfiles(list: List<AgentProfile>) { prefs.edit().putString("profiles", JSONArray(list.map { it.toJson() }).toString()).apply(); _profiles.value = list }

    fun find(nameOrId: String?): AgentProfile? = nameOrId?.trim()?.takeIf { it.isNotEmpty() }?.let { w ->
        _profiles.value.firstOrNull { it.id == w } ?: _profiles.value.firstOrNull { it.name.equals(w, true) }
    }

    /** A colour no other profile has yet, so each one is easy to tell apart at a glance. */
    fun nextColor(): String = AgentProfile.COLORS.firstOrNull { c -> _profiles.value.none { it.color == c } } ?: AgentProfile.COLORS[_profiles.value.size % AgentProfile.COLORS.size]

    /** The profile for jobs that touch none of the user's accounts; made the first time it's needed. */
    fun general(): AgentProfile = find(AgentProfile.GENERAL) ?: create(AgentProfile.GENERAL, color = "graphite")

    fun create(name: String, accounts: List<AccountRef> = emptyList(), color: String? = null,
               role: String = "", instructions: String = "", memoryScope: String = "all", model: String = "",
               avatar: String = "", enabled: Boolean = true): AgentProfile {
        val p = AgentProfile("p" + java.util.UUID.randomUUID().toString().take(8), name.trim(), accounts.distinctBy { it.id }, color = color?.takeIf { it in AgentProfile.COLORS } ?: nextColor(),
            role = role.take(80), instructions = instructions.take(4_000), memoryScope = memoryScope.trim().ifBlank { "all" }.take(200),
            model = model.trim().take(120), avatar = avatar.trim().take(32), enabled = enabled)
        saveProfiles(_profiles.value + p); return p
    }
    fun update(p: AgentProfile) = saveProfiles(_profiles.value.map { if (it.id == p.id) p.copy(accounts = p.accounts.distinctBy { a -> a.id },
        role = p.role.take(80), instructions = p.instructions.take(4_000), memoryScope = p.memoryScope.trim().ifBlank { "all" }.take(200),
        model = p.model.trim().take(120), avatar = p.avatar.trim().take(32)) else it })
    fun delete(id: String) = saveProfiles(_profiles.value.filter { it.id != id })
    /** The user turns one team agent on or off; off blocks delegation. */
    fun setEnabled(id: String, enabled: Boolean) = _profiles.value.firstOrNull { it.id == id }?.let { update(it.copy(enabled = enabled)) }

    /**
     * Put a deleted profile back at the place it held, for the undo of a delete. Only while its id is still free:
     * a profile created or renamed into that slot since is newer work and is never overwritten.
     */
    fun restore(profile: AgentProfile, index: Int): Boolean {
        val list = _profiles.value
        if (list.any { it.id == profile.id }) return false
        saveProfiles(list.toMutableList().apply { add(index.coerceIn(0, list.size), profile) })
        return true
    }

    /**
     * Copy a profile under a new id and the UI's localized copy suffix. Null at the 100-profile cap, for a missing
     * profile, or for General, which is not a profile a person owns. Account rules stay with the accounts.
     */
    fun duplicate(id: String, copySuffix: String): AgentProfile? = synchronized(this) {
        val list = _profiles.value
        if (list.size >= ProfileTransfer.MAX_PROFILES) return null
        val source = list.firstOrNull { it.id == id } ?: return null
        if (source.name.equals(AgentProfile.GENERAL, true)) return null
        val copy = source.copy(id = newId(), name = uniqueName("${source.name} $copySuffix", list))
        if (!commitProfiles(list + copy)) return null
        copy
    }

    /**
     * Import a validated file in one preferences commit: every row gets a fresh id (an exported id can never alias or
     * overwrite a local profile), a colliding name gets the UI's imported suffix, unknown accounts are omitted and
     * counted, and General is left out. All-or-nothing: nothing is published unless the commit succeeds.
     */
    fun importProfiles(file: ProfileTransferFile, knownAccounts: List<AccountRef>, importedSuffix: String): ProfileImportOutcome = synchronized(this) {
        val list = _profiles.value
        if (list.size >= ProfileTransfer.MAX_PROFILES) return ProfileImportOutcome.Rejected(ProfileTransferError.CapReached(ProfileTransfer.MAX_PROFILES))
        val known = knownAccounts.map { it.id }.toSet()
        val names = list.map { it.name.trim().lowercase() }.toMutableSet()
        var copied = 0; var skipped = 0; var unknown = 0
        val added = mutableListOf<AgentProfile>()
        for (p in file.profiles) {
            if (p.name.equals(AgentProfile.GENERAL, true)) { skipped++; continue }
            val accounts = p.accounts.filter { a -> a.id in known }.distinctBy { it.id }.take(ProfileTransfer.MAX_ACCOUNTS)
            unknown += (p.accounts.distinctBy { it.id }.size - accounts.size).coerceAtLeast(0)
            val collision = p.name.trim().lowercase() in names
            val name = if (collision) { copied++; uniqueName("${p.name.trim()} $importedSuffix", list + added) } else p.name.trim()
            names += name.trim().lowercase()
            added += p.copy(id = newId(), name = name.take(ProfileTransfer.MAX_NAME), accounts = accounts)
        }
        if (list.size + added.size > ProfileTransfer.MAX_PROFILES) return ProfileImportOutcome.Rejected(ProfileTransferError.CapReached(ProfileTransfer.MAX_PROFILES))
        if (!commitProfiles(list + added)) return ProfileImportOutcome.Rejected(ProfileTransferError.WriteFailed)
        ProfileImportOutcome.Imported(ProfileTransferResult(added.size, copied, skipped, unknown))
    }

    private fun newId(): String = "p" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)

    private fun uniqueName(base: String, taken: List<AgentProfile>): String {
        val used = taken.map { it.name.trim().lowercase() }.toSet()
        if (base.trim().lowercase() !in used) return base.trim()
        var n = 2
        while ("${base.trim()} $n".lowercase() in used) n++
        return "${base.trim()} $n"
    }

    /** One preferences commit; the published list only changes when the disk write did. */
    private fun commitProfiles(list: List<AgentProfile>): Boolean {
        val ok = prefs.edit().putString("profiles", JSONArray(list.map { it.toJson() }).toString()).commit()
        if (ok) _profiles.value = list
        return ok
    }
    fun setMember(profileId: String, account: AccountRef, member: Boolean) = _profiles.value.firstOrNull { it.id == profileId }?.let { p ->
        update(p.copy(accounts = if (member) p.accounts.filter { it.id != account.id } + account else p.accounts.filter { it.id != account.id }))
    }
    /** A disconnected account leaves every profile. */
    fun forgetAccount(accountId: String) {
        saveProfiles(_profiles.value.map { p -> p.copy(accounts = p.accounts.filter { it.id != accountId }) })
        val r = _rules.value - accountId; prefs.edit().putString("rules", JSONObject(r.mapValues { it.value.toJson() }).toString()).apply(); _rules.value = r
    }
    fun profilesWith(accountId: String) = _profiles.value.filter { it.has(accountId) }

    /**
     * Reconnecting an app (in Composio, or after its sign-in expired) makes a new account with a new id, and profiles
     * still name the old one, so helpers in them are refused the app. Given an app's live accounts: a profile's account
     * of that app that no longer exists is replaced by the app's one account no profile has yet, with its rules.
     * With several such accounts it can't tell which is which, so nothing changes. Returns whether anything did.
     */
    fun followReconnected(slug: String, live: List<AccountRef>): Boolean {
        if (live.isEmpty()) return false
        val fresh = live.filter { a -> _profiles.value.none { it.has(a.id) } }.singleOrNull() ?: return false
        var changed = false
        val list = _profiles.value.map { p ->
            val stale = p.accounts.filter { it.slug.equals(slug, true) && live.none { a -> a.id == it.id } }
            if (stale.isEmpty()) p else {
                changed = true
                stale.firstNotNullOfOrNull { _rules.value[it.id] }?.takeIf { _rules.value[fresh.id] == null }?.let { setRules(fresh.id, it) }
                p.copy(accounts = p.accounts.filter { it !in stale } + fresh)
            }
        }
        if (changed) saveProfiles(list)
        return changed
    }

    fun rules(accountId: String?): AccountRules = accountId?.let { _rules.value[it] } ?: AccountRules.DEFAULT
    fun setRules(accountId: String, r: AccountRules) {
        val all = _rules.value + (accountId to r)
        prefs.edit().putString("rules", JSONObject(all.mapValues { it.value.toJson() }).toString()).apply(); _rules.value = all
    }
}
