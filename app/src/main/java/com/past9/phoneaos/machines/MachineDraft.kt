package com.past9.phoneaos.machines

import org.json.JSONObject
import java.net.URI

/**
 * Field a validation error belongs to.
 */
enum class MachineField { HOST, PORT, USER, AUTH, SECRET, ENDPOINT }

/** Why the draft cannot be tested or saved. */
enum class MachineValidationError { HOST_REQUIRED, HOST_INVALID, PORT_INVALID, USER_REQUIRED, SECRET_REQUIRED, ENDPOINT_DUPLICATE }

/** What went wrong talking to (or storing) a machine, in typed form: the UI supplies the words. */
enum class MachineFailure { UNREACHABLE, TIMEOUT, AUTH, HOST_KEY_CHANGED, KEY_INVALID, STORAGE, CONFLICT, UNKNOWN }

sealed interface MachineValidation {
    data object Valid : MachineValidation
    data class Invalid(val field: MachineField, val reason: MachineValidationError) : MachineValidation
}

sealed interface MachineTestResult {
    data class Success(val about: String, val hostKey: String, val testedAt: Long, val durationMs: Long) : MachineTestResult
    data class Failure(val reason: MachineFailure, val testedAt: Long, val durationMs: Long) : MachineTestResult
}

data class MachineTestAttempt(val draft: MachineDraft, val result: MachineTestResult, val before: Machine? = null)

sealed interface MachineCommitResult {
    data class Saved(val machine: Machine) : MachineCommitResult
    data class Failed(val reason: MachineFailure) : MachineCommitResult
}

/** A key made on the phone. Its private half never appears in a log line or a screenshot. */
data class GeneratedKey(val privateKey: String, val publicKey: String) {
    override fun toString(): String = "GeneratedKey(publicKey=$publicKey)"
}

/** Everything one credential commit needs, encrypted under one fresh pointer. */
data class MachineCredentialBlob(
    val version: Int = 1,
    val ptr: String,
    val machineId: String,
    val password: String?,
    val privateKey: String?,
    val passphrase: String?,
) {
    fun toJson(): JSONObject = JSONObject().put("version", version).put("ptr", ptr).put("machineId", machineId)
        .put("password", password ?: JSONObject.NULL).put("privateKey", privateKey ?: JSONObject.NULL)
        .put("passphrase", passphrase ?: JSONObject.NULL)

    override fun toString(): String = "MachineCredentialBlob(version=$version, ptr=$ptr, machineId=$machineId)"

    companion object {
        fun fromJson(raw: String?): MachineCredentialBlob? = runCatching {
            val o = JSONObject(raw ?: return null)
            MachineCredentialBlob(
                version = o.optInt("version", 0), ptr = o.optString("ptr"), machineId = o.optString("machineId"),
                password = o.optString("password").takeIf { it.isNotBlank() && it != "null" },
                privateKey = o.optString("privateKey").takeIf { it.isNotBlank() && it != "null" },
                passphrase = o.optString("passphrase").takeIf { it.isNotBlank() && it != "null" },
            )
        }.getOrNull()
    }
}

/** One executed command, redacted before it is ever stored. No output, ever. */
data class MachineCommand(val at: Long, val command: String, val exit: Int?, val timedOut: Boolean, val durationMs: Long)

/** What the UI shows for a machine: the typed outcome and when it was checked. */
data class MachineStatus(val result: MachineTestResult, val checkedAt: Long)

/** "Linux 6.8 · 16 cores" split into its agent-facing text and the core count, without inventing either. */
data class MachineAbout(val os: String, val cores: Int?) {
    companion object {
        private val SHAPE = Regex("^(.*?)(?: · (\\d+) cores)?$")
        fun parse(stored: String): MachineAbout {
            val text = stored.trim()
            val match = SHAPE.matchEntire(text) ?: return MachineAbout(text, null)
            return MachineAbout(match.groupValues[1].trim(), match.groupValues[2].toIntOrNull())
        }
    }
}

enum class KeyImportError { TOO_LARGE, EMPTY, NUL, UNSUPPORTED_ENVELOPE, MALFORMED, PASSPHRASE, READ_FAILED }

sealed interface PrivateKeyValidation {
    data object Valid : PrivateKeyValidation
    data class Invalid(val reason: KeyImportError) : PrivateKeyValidation
}

sealed interface KeyImportResult {
    data class Validated(val privateKey: String, val passphrase: String?) : KeyImportResult {
        override fun toString(): String = "Validated"
    }

    data class Invalid(val reason: KeyImportError) : KeyImportResult
}

/**
 * A machine being edited. Nothing here is persisted: the draft is normalized and validated, then probed without
 * touching the store, and only a successful probe can be committed.
 *
 * Passwords, private keys and passphrases live here only until the sheet closes or the commit succeeds; the
 * [toString] never contains them.
 */
data class MachineDraft(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val auth: MachineAuth,
    val via: String? = null,
    val trusted: Boolean = false,
    val hostKey: String? = null,
    val about: String = "",
    val password: String? = null,
    val privateKey: String? = null,
    val passphrase: String? = null,
    val publicKey: String? = null,
    val savedSecretAvailable: Boolean = false,
) {
    override fun toString(): String = "MachineDraft(id=$id, host=$host, port=$port, user=$user, auth=$auth, trusted=$trusted)"

    /** The host exactly as it will be stored, or null when it is not a host. */
    fun normalizedHost(): String? = normalizeHost(host)

    fun validate(others: List<Machine>): MachineValidation {
        val normalized = normalizedHost() ?: return MachineValidation.Invalid(
            MachineField.HOST, if (host.isBlank()) MachineValidationError.HOST_REQUIRED else MachineValidationError.HOST_INVALID,
        )
        if (port !in 1..65535) return MachineValidation.Invalid(MachineField.PORT, MachineValidationError.PORT_INVALID)
        if (user.isBlank()) return MachineValidation.Invalid(MachineField.USER, MachineValidationError.USER_REQUIRED)
        if (auth != MachineAuth.NEW_KEY && secretBlank() && !savedSecretAvailable) {
            return MachineValidation.Invalid(MachineField.SECRET, MachineValidationError.SECRET_REQUIRED)
        }
        val duplicate = others.any { other ->
            other.id != id && normalizeHost(other.host)?.equals(normalized, ignoreCase = true) == true && other.port == port
        }
        if (duplicate) return MachineValidation.Invalid(MachineField.ENDPOINT, MachineValidationError.ENDPOINT_DUPLICATE)
        return MachineValidation.Valid
    }

    private fun secretBlank(): Boolean = when (auth) {
        MachineAuth.PASSWORD -> password.isNullOrBlank() && !savedSecretAvailable
        MachineAuth.KEY -> privateKey.isNullOrBlank() && !savedSecretAvailable
        MachineAuth.NEW_KEY -> false
    }

    /** The machine a successful probe may be committed as. Inactive secrets are never carried over. */
    fun toMachine(probe: MachineTestResult.Success): Machine = Machine(
        id = id,
        name = name.trim().ifBlank { normalizeHost(host)?.substringBefore('.') ?: host.trim() },
        host = normalizedHost() ?: host.trim(),
        port = port,
        user = user.trim(),
        auth = if (auth == MachineAuth.NEW_KEY) MachineAuth.KEY else auth,
        via = via,
        trusted = trusted,
        hostKey = probe.hostKey.takeIf { it.isNotBlank() } ?: hostKey,
        about = probe.about.ifBlank { about },
    )

    /** The same draft with the secrets the probe must use, resolved off-main. */
    fun withSecret(password: String?, privateKey: String?, passphrase: String?): MachineDraft =
        copy(password = password, privateKey = privateKey, passphrase = passphrase)

    companion object {
        private val LABEL = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
        private val SCHEME_OR_PATH = Regex("[:/@?#]")

        /**
         * DNS (a single label or dotted labels), IPv4, or a bracketed IPv6 address, normalized for comparison and
         * storage. Rejects schemes, paths, userinfo and whitespace. No DNS lookup happens here.
         */
        fun normalizeHost(raw: String): String? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            if (text.any { it.isWhitespace() }) return null
            if (text.startsWith("[")) {
                if (!text.endsWith("]")) return null
                val inner = text.substring(1, text.length - 1).lowercase()
                if (inner.isEmpty() || '[' in inner || ']' in inner) return null
                return runCatching { URI("https://[$inner]").host }.getOrNull()?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() }
            }
            if (text.contains("://") || text.startsWith("[")) return null
            if (SCHEME_OR_PATH.containsMatchIn(text)) return null
            val host = text.trimEnd('.').lowercase()
            if (host.isEmpty() || host.length > 253) return null
            IPV4.matchEntire(host)?.let { m ->
                val octets = m.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
                return host.takeIf { octets.all { o -> o in 0..255 } }
            }
            val labels = host.split('.')
            if (labels.isEmpty() || labels.any { !LABEL.matches(it) }) return null
            return host
        }
    }
}
