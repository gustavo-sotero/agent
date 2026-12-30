package com.past9.phoneaos.guardian

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Phone-only manual guardian entries (receipts, subscriptions and obligations the user types themselves).
 * They live encrypted in the app's secure preferences as one JSON document, never in Room, never synced and
 * never sent over the network. Financial content is not logged. Server-extracted lists stay on the personal server.
 */
class LocalGuardian(private val settings: SettingsStore, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Entry(
        val id: String,
        val kind: String,
        val name: String,
        val amountCents: Long? = null,
        val currency: String = "EUR",
        val dueAt: String? = null,
        val note: String = "",
        val state: String = "open",
        val createdAt: Long,
    )

    fun obligations(): List<Entry> = list().filter { it.kind == "obligation" }

    fun openObligations(): List<Entry> = obligations().filter { it.state == "open" || it.state == "snoozed" }

    fun list(): List<Entry> {
        val arr = runCatching { JSONArray(settings.secret(KEY) ?: "[]") }.getOrElse { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                Entry(
                    id = o.optString("id"),
                    kind = o.optString("kind"),
                    name = o.optString("name"),
                    amountCents = if (o.has("amountCents") && !o.isNull("amountCents")) o.optLong("amountCents") else null,
                    currency = o.optString("currency").ifBlank { "EUR" },
                    dueAt = o.optString("dueAt").takeIf { it.isNotBlank() },
                    note = o.optString("note"),
                    state = o.optString("state").ifBlank { "open" },
                    createdAt = o.optLong("createdAt"),
                )
            }
        }
    }

    fun add(kind: String, name: String, amount: String = "", currency: String = "EUR", dueAt: String = "", note: String = ""): Result<Entry> {
        if (kind !in KINDS) return Result.failure(IllegalArgumentException("invalid_input: kind must be receipt, subscription or obligation"))
        val cleanName = name.trim().take(160)
        if (cleanName.isBlank()) return Result.failure(IllegalArgumentException("invalid_input: name is required"))
        val cents = parseCents(amount) ?: if (amount.isBlank()) null else return Result.failure(IllegalArgumentException("invalid_input: amount must be a positive number"))
        val cur = currency.trim().uppercase().take(3).ifBlank { "EUR" }
        val entry = Entry(
            id = "lg-" + java.util.UUID.randomUUID().toString().take(10),
            kind = kind,
            name = cleanName,
            amountCents = cents,
            currency = cur,
            dueAt = dueAt.trim().take(64).takeIf { it.isNotBlank() },
            note = note.trim().take(600),
            state = "open",
            createdAt = clock(),
        )
        save(list() + entry)
        return Result.success(entry)
    }

    fun acknowledge(id: String): Boolean = update(id) { it.copy(state = "acknowledged") }

    fun snooze(id: String, until: String): Boolean {
        val whenTo = until.trim().take(64)
        if (whenTo.isBlank()) return false
        return update(id) { it.copy(state = "snoozed", dueAt = whenTo) }
    }

    fun remove(id: String): Boolean {
        val all = list()
        val keep = all.filterNot { it.id == id }
        if (keep.size == all.size) return false
        save(keep)
        return true
    }

    private fun update(id: String, change: (Entry) -> Entry): Boolean {
        val all = list()
        var changed = false
        val next = all.map { if (it.id == id) change(it).also { changed = true } else it }
        if (changed) save(next)
        return changed
    }

    private fun save(entries: List<Entry>) {
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject().put("id", e.id).put("kind", e.kind).put("name", e.name)
                .put("amountCents", e.amountCents ?: JSONObject.NULL)
                .put("currency", e.currency)
                .put("dueAt", e.dueAt ?: JSONObject.NULL)
                .put("note", e.note).put("state", e.state).put("createdAt", e.createdAt)
            arr.put(o)
        }
        settings.setSecret(KEY, arr.toString())
    }

    companion object {
        private const val KEY = "guardian_local_entries"
        val KINDS = setOf("receipt", "subscription", "obligation")

        /** Parses a human amount ("12.50") to cents without floating point; null for blank or invalid values. */
        fun parseCents(raw: String): Long? {
            val text = raw.trim().replace(',', '.')
            if (text.isEmpty()) return null
            val d = runCatching { BigDecimal(text) }.getOrNull() ?: return null
            if (d <= BigDecimal.ZERO) return null
            return runCatching { d.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact() }.getOrNull()
        }

        /**
         * Parses a stored due date/time (ISO instant, offset/local date-time or date-only) to epoch millis.
         * Date-only values use 09:00 local time so an obligation does not ring at midnight. Null when unparseable.
         */
        fun parseDueAt(raw: String?, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
            val text = raw?.trim().orEmpty(); if (text.isEmpty()) return null
            runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
            runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
            runCatching { java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
            runCatching { java.time.LocalDate.parse(text).atTime(9, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
            return null
        }
    }
}
