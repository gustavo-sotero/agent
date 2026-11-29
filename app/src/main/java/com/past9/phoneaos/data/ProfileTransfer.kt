package com.past9.phoneaos.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

/** The versioned file a profile export writes and an import validates: personal labels only, no rules or secrets. */
data class ProfileTransferFile(
    val format: String = ProfileTransfer.FORMAT,
    val version: Int = ProfileTransfer.VERSION,
    val profiles: List<AgentProfile>,
)

/** What an import changed, so the result card can say it exactly. */
data class ProfileTransferResult(val added: Int, val copied: Int, val skipped: Int, val unknownAccounts: Int)

sealed interface ProfileTransferError {
    data object Malformed : ProfileTransferError
    data object TooLarge : ProfileTransferError
    data object TooManyProfiles : ProfileTransferError
    data class InvalidField(val field: String) : ProfileTransferError
    data class CapReached(val max: Int) : ProfileTransferError
    /** The one preferences write failed: the stored list and the published list are unchanged. */
    data object WriteFailed : ProfileTransferError
}

sealed interface ProfileImportOutcome {
    data class Imported(val result: ProfileTransferResult) : ProfileImportOutcome
    data class Rejected(val error: ProfileTransferError) : ProfileImportOutcome
}

/** The typed rejection a [ProfileTransfer.read] raises; the store turns it into [ProfileImportOutcome.Rejected]. */
class ProfileTransferException(val error: ProfileTransferError) : Exception("profile transfer: $error")

/**
 * Profile portability as bounded JSON: names, account labels, browser sign-in names and colours — never account rules,
 * API keys, tokens, ids the current live account list does not know, or General itself.
 */
object ProfileTransfer {
    const val FORMAT = "agent-profiles"
    const val VERSION = 1
    const val MAX_BYTES = 1024 * 1024
    const val MAX_PROFILES = 100
    const val MAX_ACCOUNTS = 50
    const val MAX_NAME = 80
    const val MAX_BROWSER = 80
    const val MAX_LABEL = 200

    fun export(profiles: List<AgentProfile>, knownAccounts: List<AccountRef>, out: OutputStream) {
        val known = knownAccounts.map { it.id }.toSet()
        val arr = JSONArray()
        profiles.filter { !it.name.equals(AgentProfile.GENERAL, true) }.take(MAX_PROFILES).forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name.take(MAX_NAME))
                put("browser", p.browser.take(MAX_BROWSER))
                put("color", p.color.takeIf { it in AgentProfile.COLORS } ?: "iris")
                put("accounts", JSONArray().apply {
                    p.accounts.filter { it.id in known }.take(MAX_ACCOUNTS).forEach { a ->
                        put(JSONObject().put("id", a.id).put("slug", a.slug).put("label", a.label.take(MAX_LABEL)))
                    }
                })
            })
        }
        val root = JSONObject().put("format", FORMAT).put("version", VERSION).put("profiles", arr)
        out.write(root.toString().toByteArray(Charsets.UTF_8))
        out.flush()
    }

    /** Reads at most the byte cap + 1, then validates the whole file before a single profile is considered. */
    fun read(name: String, input: InputStream): ProfileTransferFile {
        val bytes = readCapped(input) ?: throw ProfileTransferException(ProfileTransferError.TooLarge)
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").trim()
        if (!text.startsWith("{")) throw ProfileTransferException(ProfileTransferError.Malformed)
        val root = runCatching { JSONObject(text) }.getOrElse { throw ProfileTransferException(ProfileTransferError.Malformed) }
        if (root.optString("format") != FORMAT) throw ProfileTransferException(ProfileTransferError.Malformed)
        if (root.optInt("version", -1) != VERSION) throw ProfileTransferException(ProfileTransferError.Malformed)
        val arr = root.optJSONArray("profiles") ?: throw ProfileTransferException(ProfileTransferError.Malformed)
        if (arr.length() > MAX_PROFILES) throw ProfileTransferException(ProfileTransferError.TooManyProfiles)
        val profiles = ArrayList<AgentProfile>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: throw ProfileTransferException(ProfileTransferError.Malformed)
            profiles += profile(o)
        }
        return ProfileTransferFile(profiles = profiles)
    }

    private fun profile(o: JSONObject): AgentProfile {
        val name = o.optString("name").trim()
        if (name.isEmpty() || name.length > MAX_NAME) throw ProfileTransferException(ProfileTransferError.InvalidField("name"))
        val browser = o.optString("browser").trim()
        if (browser.length > MAX_BROWSER) throw ProfileTransferException(ProfileTransferError.InvalidField("browser"))
        val color = o.optString("color").ifBlank { "iris" }
        if (color !in AgentProfile.COLORS) throw ProfileTransferException(ProfileTransferError.InvalidField("color"))
        val accArr = o.optJSONArray("accounts") ?: JSONArray()
        if (accArr.length() > MAX_ACCOUNTS) throw ProfileTransferException(ProfileTransferError.InvalidField("accounts"))
        val accounts = ArrayList<AccountRef>(accArr.length())
        for (i in 0 until accArr.length()) {
            val a = accArr.optJSONObject(i) ?: throw ProfileTransferException(ProfileTransferError.InvalidField("accounts"))
            val id = a.optString("id").trim(); val slug = a.optString("slug").trim(); val label = a.optString("label").trim()
            if (id.isEmpty() || slug.isEmpty() || label.length > MAX_LABEL) throw ProfileTransferException(ProfileTransferError.InvalidField("accounts"))
            accounts += AccountRef(id, slug, label)
        }
        val id = o.optString("id").trim()
        return AgentProfile(id, name, accounts, browser, color)
    }

    private fun readCapped(input: InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() > MAX_BYTES) return null
        }
        return out.toByteArray()
    }
}
