package com.past9.phoneaos.machines

import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** How the agent signs in to a machine. */
enum class MachineAuth(val label: String) { PASSWORD("Password"), KEY("Private key"), NEW_KEY("New key") }

/**
 * A computer or server the user has credentials for (a VPS, a university server, a PC at home).
 * The agent runs commands there and hands it the heavy work. Secrets live in encrypted storage, not here.
 */
data class Machine(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 22,
    val user: String,
    val auth: MachineAuth = MachineAuth.PASSWORD,
    /** Reach it through another machine first (a gateway or bastion), by id. */
    val via: String? = null,
    /** Run commands that change things without asking each time. Off by default. */
    val trusted: Boolean = false,
    /** SHA256 fingerprint of the host key, pinned on first connect. A change refuses the connection. */
    val hostKey: String? = null,
    /** What the last test found, e.g. "Linux 6.8 · 16 cores". */
    val about: String = "",
    /** Nonsecret pointer to the encrypted credential blob. Absent on rows written by an older build. */
    val credVersion: Int? = null,
    val credPtr: String? = null,
) {
    val address get() = "$user@$host" + if (port != 22) ":$port" else ""

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("host", host).put("port", port).put("user", user)
        .put("auth", auth.name).put("via", via ?: JSONObject.NULL).put("trusted", trusted).put("hostKey", hostKey ?: JSONObject.NULL).put("about", about)
        .put("credVersion", credVersion ?: JSONObject.NULL).put("credPtr", credPtr ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Machine(
            o.getString("id"), o.optString("name"), o.optString("host"), o.optInt("port", 22), o.optString("user"),
            runCatching { MachineAuth.valueOf(o.optString("auth")) }.getOrDefault(MachineAuth.PASSWORD),
            o.optString("via").takeIf { it.isNotBlank() && it != "null" }, o.optBoolean("trusted"),
            o.optString("hostKey").takeIf { it.isNotBlank() && it != "null" }, o.optString("about"),
            o.optInt("credVersion", 0).takeIf { it > 0 },
            o.optString("credPtr").takeIf { it.isNotBlank() && it != "null" })
    }
}

/** The user's machines. Passwords, private keys and passphrases go to SettingsStore's encrypted secrets. */
class MachineStore(private val settings: SettingsStore) {
    private val _machines = MutableStateFlow(load())
    val machines: StateFlow<List<Machine>> = _machines

    private fun load(): List<Machine> = runCatching {
        val a = JSONArray(settings.extra("machines") ?: "[]")
        // NEW_KEY is a draft intent ("make me a key"), never a stored mode: a row saved with it did keep a
        // private key, so it reads back as a plain key machine instead of a row whose secret can never load.
        (0 until a.length()).map { Machine.fromJson(a.getJSONObject(it)) }
            .map { if (it.auth == MachineAuth.NEW_KEY) it.copy(auth = MachineAuth.KEY) else it }
    }.getOrDefault(emptyList())

    private fun encode(list: List<Machine>) = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    private fun persist(list: List<Machine>) { settings.setExtra("machines", encode(list)); _machines.value = list }

    fun get(id: String) = _machines.value.firstOrNull { it.id == id }
    /** By id or (case-insensitive) name, the way the agent refers to them. */
    fun find(ref: String): Machine? = _machines.value.firstOrNull { it.id == ref } ?: _machines.value.firstOrNull { it.name.equals(ref.trim(), true) }

    fun save(m: Machine) = persist(_machines.value.filter { it.id != m.id } + m)
    fun update(id: String, f: (Machine) -> Machine) { get(id)?.let { save(f(it)) } }
    fun remove(id: String) {
        val removed = get(id) ?: return
        // The row goes first: after this, nothing can use the secrets even if the cleanup below fails.
        persist(_machines.value.filter { it.id != id }.map { if (it.via == id) it.copy(via = null) else it })
        listOf("pw", "key", "pass").forEach { settings.setSecret("machine_${it}_$id", null) }
        removed.credPtr?.let { settings.setSecret("machine_creds_v1_$it", null) }
    }

    /**
     * The credentials to connect with. A row with a pointer reads its versioned blob and fails closed when the blob is
     * missing, corrupt or names another machine; only rows written before the pointer existed read the legacy keys.
     */
    fun credentials(id: String): Creds? {
        val machine = get(id) ?: return null
        val ptr = machine.credPtr
        if (ptr != null) {
            if (machine.credVersion != BLOB_VERSION) return null
            val blob = MachineCredentialBlob.fromJson(settings.secret("machine_creds_v1_$ptr")) ?: return null
            if (blob.ptr != ptr || blob.machineId != id || blob.version != BLOB_VERSION) return null
            return Creds(blob.password, blob.privateKey, blob.passphrase)
        }
        return Creds(password(id), privateKey(id), passphrase(id))
    }

    /** True only when the stored row's auth still matches and its encrypted secret is nonblank. */
    fun savedSecretAvailable(id: String, auth: MachineAuth): Boolean {
        val machine = get(id) ?: return false
        if (machine.auth != auth) return false
        val creds = credentials(id) ?: return false
        return when (auth) {
            MachineAuth.PASSWORD -> !creds.password.isNullOrBlank()
            MachineAuth.KEY -> !creds.privateKey.isNullOrBlank()
            MachineAuth.NEW_KEY -> false
        }
    }

    fun password(id: String) = settings.secret("machine_pw_$id")
    fun privateKey(id: String) = settings.secret("machine_key_$id")
    fun passphrase(id: String) = settings.secret("machine_pass_$id")
    fun setCredentials(id: String, password: String?, privateKey: String?, passphrase: String?) {
        settings.setSecret("machine_pw_$id", password); settings.setSecret("machine_key_$id", privateKey); settings.setSecret("machine_pass_$id", passphrase)
    }
    /** The public half of a key the app generated, to paste into the machine's ~/.ssh/authorized_keys. */
    fun publicKey(id: String) = settings.extra("machine_pub_$id")
    fun setPublicKey(id: String, pub: String?) = settings.setExtra("machine_pub_$id", pub)

    /**
     * Publishes a successfully tested draft.
     *
     * The complete encrypted blob is written durably under a fresh pointer first, then the row plus `credVersion` and
     * `credPtr` are written in one preference commit: that commit is the point of no return. A failure before it leaves
     * the old row, pointer and secrets usable and only an orphan blob; a failure after it leaves a complete new state.
     * The commit is refused when the row changed since [MachineTestAttempt.before] was captured.
     */
    suspend fun commit(attempt: MachineTestAttempt): MachineCommitResult = withContext(Dispatchers.IO) {
        val success = attempt.result as? MachineTestResult.Success
            ?: return@withContext MachineCommitResult.Failed(MachineFailure.STORAGE)
        synchronized(this@MachineStore) {
            if (get(attempt.draft.id) != attempt.before) return@synchronized MachineCommitResult.Failed(MachineFailure.CONFLICT)
            val draft = attempt.draft
            val password = draft.password.takeIf { draft.auth == MachineAuth.PASSWORD && !it.isNullOrBlank() }
            val privateKey = draft.privateKey.takeIf { draft.auth != MachineAuth.PASSWORD && !it.isNullOrBlank() }
            val passphrase = draft.passphrase.takeIf { draft.auth == MachineAuth.KEY && !it.isNullOrBlank() }
            val ptr = UUID.randomUUID().toString().replace("-", "").take(24)
            val blob = MachineCredentialBlob(BLOB_VERSION, ptr, draft.id, password, privateKey, passphrase)
            if (!settings.setSecretNow("machine_creds_v1_$ptr", blob.toJson().toString())) {
                return@synchronized MachineCommitResult.Failed(MachineFailure.STORAGE)
            }
            val machine = draft.toMachine(success).copy(credVersion = BLOB_VERSION, credPtr = ptr)
            val list = _machines.value.filter { it.id != machine.id } + machine
            if (!settings.setExtraNowResult("machines", encode(list))) {
                // The pointer was never published: drop the orphan and keep the old state usable.
                settings.setSecret("machine_creds_v1_$ptr", null)
                return@synchronized MachineCommitResult.Failed(MachineFailure.STORAGE)
            }
            _machines.value = list
            // Best effort from here on: the new blob is already the one the pointer names.
            listOf("pw", "key", "pass").forEach { settings.setSecret("machine_${it}_${machine.id}", null) }
            attempt.before?.credPtr?.takeIf { it != ptr }?.let { settings.setSecret("machine_creds_v1_$it", null) }
            if (draft.auth == MachineAuth.NEW_KEY) settings.setExtra("machine_pub_${machine.id}", draft.publicKey)
            else settings.setExtra("machine_pub_${machine.id}", null)
            MachineCommitResult.Saved(machine)
        }
    }

    private companion object {
        const val BLOB_VERSION = 1
    }
}
