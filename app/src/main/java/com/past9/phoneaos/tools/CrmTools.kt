package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.DealRow
import com.past9.phoneaos.people.DuplicatePersonException
import com.past9.phoneaos.people.PeopleRepository
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * P2.5 lightweight CRM / pipeline. Contacts link the existing sealed People rows (never a duplicate person), and
 * deals are explicit local data in the `deals` table. There is no external sync, no email and no network call here.
 * Feature-flagged off by default; AgentRuntime registers these tools only while SettingsStore.crmEnabled() is on.
 */
object CrmStages {
    const val LEAD = "lead"
    const val QUALIFIED = "qualified"
    const val PROPOSAL = "proposal"
    const val NEGOTIATION = "negotiation"
    const val WON = "won"
    const val LOST = "lost"
    val ALL = listOf(LEAD, QUALIFIED, PROPOSAL, NEGOTIATION, WON, LOST)
    /** Weighted forecast in basis points of 100%: 10%, 30%, 60%, 80%, 100%, 0%. */
    val WEIGHT_BPS: Map<String, Long> = mapOf(
        LEAD to 1_000L, QUALIFIED to 3_000L, PROPOSAL to 6_000L, NEGOTIATION to 8_000L, WON to 10_000L, LOST to 0L,
    )
    fun normalize(raw: String): String = raw.trim().lowercase()
    fun isValid(stage: String): Boolean = stage in ALL
    fun weightedCents(stage: String, valueCents: Long): Long {
        val bps = WEIGHT_BPS[stage] ?: 0L
        return (valueCents * bps + 5_000L) / 10_000L
    }
}

private const val MAX_TITLE = 200
private const val MAX_NOTES = 4_000
private const val MAX_VALUE_CENTS = 1_000_000_000_000L

private fun parseValueCents(input: JSONObject, key: String = "valueCents"): Pair<Long?, String?> {
    if (!input.has(key) || input.isNull(key)) return 0L to null
    val raw = input.opt(key)
    val n = when (raw) {
        is Number -> raw.toLong()
        is String -> raw.trim().toLongOrNull()
        else -> null
    } ?: return null to "invalid_input: valueCents must be a whole number of cents"
    if (n < 0 || n > MAX_VALUE_CENTS) return null to "invalid_input: valueCents is out of range"
    return n to null
}

private fun parseCurrency(raw: Any?, current: String = "USD"): Pair<String?, String?> {
    if (raw == null || raw == JSONObject.NULL) return current to null
    val s = raw.toString().trim().uppercase()
    if (!Regex("^[A-Z]{3}$").matches(s)) return null to "invalid_input: currency must be a 3-letter code such as USD"
    return s to null
}

private fun parseNextStep(input: JSONObject, key: String = "nextStepAt"): Pair<Long?, String?> {
    if (!input.has(key)) return null to "absent"
    val raw = input.opt(key)
    if (raw == null || raw == JSONObject.NULL) return null to null
    val ms = when (raw) {
        is Number -> raw.toLong()
        is String -> {
            val text = raw.trim()
            if (text.isEmpty()) return null to null
            text.toLongOrNull()
                ?: runCatching { LocalDate.parse(text).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()
        }
        else -> null
    } ?: return null to "invalid_input: nextStepAt must be an epoch or ISO date"
    if (ms < 0) return null to "invalid_input: nextStepAt is out of range"
    return ms to null
}

private suspend fun contactCheck(people: PeopleRepository, id: Long): Boolean = people.person(id) != null

private fun dealJson(row: DealRow, contactName: String? = null): JSONObject = JSONObject()
    .put("id", row.id)
    .put("title", row.title)
    .put("contactId", row.contactId ?: JSONObject.NULL)
    .put("contactName", contactName ?: JSONObject.NULL)
    .put("stage", row.stage)
    .put("valueCents", row.valueCents)
    .put("currency", row.currency)
    .put("nextStepAt", row.nextStepAt ?: JSONObject.NULL)
    .put("notes", row.notes)
    .put("createdAt", row.createdAt)
    .put("updatedAt", row.updatedAt)

class CrmContactUpsertTool(private val people: PeopleRepository) : Tool {
    override val spec = ToolSpec("crm_contact_upsert",
        "Create or link a contact for the local CRM. Links an existing People person with the same name (case-insensitive) instead of making a duplicate; otherwise adds them to People. Returns personId and whether it was created. Local only: no external sync and no email.",
        schema(listOf("name"), "name" to str("The contact's name"), "note" to str("Optional note (only set on create)"),
            "phone" to str("Optional phone in international-ish format"), "email" to str("Optional email address")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val name = input.optString("name").trim()
        if (name.isEmpty()) return "invalid_input: name is required"
        val existing = people.people().firstOrNull { it.name.trim().equals(name, true) }
        val phone = if (input.has("phone")) input.optString("phone").trim().ifBlank { null } else null
        val email = if (input.has("email")) input.optString("email").trim().ifBlank { null } else null
        if (existing != null) {
            if (input.has("phone") || input.has("email")) {
                val saved = people.saveContact(existing.id, phone ?: existing.phone, email ?: existing.email)
                if (saved is com.past9.phoneaos.people.ContactValidation.InvalidEmail) return "invalid_input: email is not valid"
                if (saved is com.past9.phoneaos.people.ContactValidation.InvalidPhone) return "invalid_input: phone is not valid"
            }
            if (input.has("note") && input.optString("note").trim() != existing.note) people.updateNote(existing.id, input.optString("note"))
            ctx.activity("Linked CRM contact ${existing.name}", JSONObject().put("tool", "crm"))
            return JSONObject().put("personId", existing.id).put("name", existing.name).put("created", false).toString()
        }
        val id = try {
            people.add(name, input.optString("note").trim(), phone, email)
        } catch (e: DuplicatePersonException) {
            val p = e.existing
            return JSONObject().put("personId", p.id).put("name", p.name).put("created", false).toString()
        } catch (e: IllegalArgumentException) {
            return "invalid_input: phone or email is not valid"
        }
        ctx.activity("Added CRM contact $name", JSONObject().put("tool", "crm"))
        return JSONObject().put("personId", id).put("name", name).put("created", true).toString()
    }
}

class CrmDealCreateTool(private val dao: com.past9.phoneaos.data.DealDao, private val people: PeopleRepository, private val clock: () -> Long = System::currentTimeMillis) : Tool {
    override val spec = ToolSpec("crm_deal_create",
        "Create a deal in the local lightweight pipeline. Stages: lead, qualified, proposal, negotiation, won, lost. valueCents is whole cents; currency is a 3-letter code. Optionally links an existing People contactId and a nextStepAt epoch/ISO date. Local explicit data only: never syncs externally or sends email.",
        schema(listOf("title", "stage"), "title" to str("Deal title"), "contactId" to int("Optional People person id"),
            "stage" to enumOf("Pipeline stage", "lead", "qualified", "proposal", "negotiation", "won", "lost"),
            "valueCents" to int("Deal value in whole cents (0 or more)"), "currency" to str("3-letter currency code, default USD"),
            "nextStepAt" to str("Next follow-up: epoch millis or ISO date (2026-12-20)"), "notes" to str("Notes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val title = input.optString("title").trim()
        if (title.isEmpty()) return "invalid_input: title is required"
        if (title.length > MAX_TITLE) return "invalid_input: title is too long"
        val stage = CrmStages.normalize(input.optString("stage"))
        if (!CrmStages.isValid(stage)) return "invalid_stage: stage must be one of ${CrmStages.ALL.joinToString()}"
        val (value, valueErr) = parseValueCents(input)
        if (valueErr != null) return valueErr
        val (currency, currencyErr) = parseCurrency(input.opt("currency"))
        if (currencyErr != null) return currencyErr
        val (nextStepAt, nextErr) = parseNextStep(input)
        if (nextErr != null && nextErr != "absent") return nextErr
        val contactId = if (input.has("contactId") && !input.isNull("contactId")) input.optLong("contactId") else null
        if (contactId != null) {
            if (contactId <= 0) return "invalid_input: contactId must be a positive person id"
            if (!contactCheck(people, contactId)) return "contact_not_found: no person with id $contactId"
        }
        val notes = input.optString("notes").trim()
        if (notes.length > MAX_NOTES) return "invalid_input: notes are too long"
        val now = clock()
        val row = DealRow(id = 0, title = title, contactId = contactId, stage = stage, valueCents = value ?: 0L,
            currency = currency ?: "USD", nextStepAt = nextStepAt, notes = notes, createdAt = now, updatedAt = now)
        val id = dao.insert(row)
        ctx.activity("Created deal $title ($stage)", JSONObject().put("tool", "crm"))
        val contactName = contactId?.let { people.person(it)?.name }
        return dealJson(row.copy(id = id), contactName).toString()
    }
}

class CrmDealUpdateTool(private val dao: com.past9.phoneaos.data.DealDao, private val people: PeopleRepository, private val clock: () -> Long = System::currentTimeMillis) : Tool {
    override val spec = ToolSpec("crm_deal_update",
        "Update one local deal by id. Only the fields you pass change: title, contactId (null clears), stage (lead/qualified/proposal/negotiation/won/lost), valueCents, currency, nextStepAt, notes. Local only: no external sync or email.",
        schema(listOf("id"), "id" to int("Deal id"), "title" to str("New title"), "contactId" to int("People person id; null clears"),
            "stage" to enumOf("Pipeline stage", "lead", "qualified", "proposal", "negotiation", "won", "lost"),
            "valueCents" to int("Deal value in whole cents"), "currency" to str("3-letter currency code"),
            "nextStepAt" to str("Next follow-up epoch/ISO date; empty or null clears"), "notes" to str("Notes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optLong("id", 0L)
        val current = dao.get(id) ?: return "not_found: no deal with id $id"
        var next = current
        if (input.has("title")) {
            val title = input.optString("title").trim()
            if (title.isEmpty()) return "invalid_input: title cannot be empty"
            if (title.length > MAX_TITLE) return "invalid_input: title is too long"
            next = next.copy(title = title)
        }
        if (input.has("stage")) {
            val stage = CrmStages.normalize(input.optString("stage"))
            if (!CrmStages.isValid(stage)) return "invalid_stage: stage must be one of ${CrmStages.ALL.joinToString()}"
            next = next.copy(stage = stage)
        }
        if (input.has("valueCents")) {
            val (value, err) = parseValueCents(input)
            if (err != null) return err
            next = next.copy(valueCents = value ?: 0L)
        }
        if (input.has("currency")) {
            val (currency, err) = parseCurrency(input.opt("currency"), current.currency)
            if (err != null) return err
            next = next.copy(currency = currency ?: current.currency)
        }
        if (input.has("nextStepAt")) {
            val (at, err) = parseNextStep(input)
            if (err != null && err != "absent") return err
            next = next.copy(nextStepAt = at)
        }
        if (input.has("contactId")) {
            val raw = input.opt("contactId")
            if (raw == null || raw == JSONObject.NULL || raw.toString().trim().isEmpty()) next = next.copy(contactId = null)
            else {
                val cid = input.optLong("contactId")
                if (cid <= 0) return "invalid_input: contactId must be a positive person id"
                if (!contactCheck(people, cid)) return "contact_not_found: no person with id $cid"
                next = next.copy(contactId = cid)
            }
        }
        if (input.has("notes")) {
            val notes = input.optString("notes").trim()
            if (notes.length > MAX_NOTES) return "invalid_input: notes are too long"
            next = next.copy(notes = notes)
        }
        val updated = next.copy(updatedAt = clock())
        dao.update(updated)
        ctx.activity("Updated deal ${updated.title}", JSONObject().put("tool", "crm"))
        return dealJson(updated, updated.contactId?.let { people.person(it)?.name }).toString()
    }
}

class CrmDealListTool(private val dao: com.past9.phoneaos.data.DealDao, private val people: PeopleRepository) : Tool {
    override val spec = ToolSpec("crm_deal_list",
        "List local deals, newest updated first (max 100). Optional filters: stage, contactId, query (title contains). Returns id, title, contactId, contactName, stage, valueCents, currency, nextStepAt, notes and timestamps. No external sync.",
        schema(emptyList(), "stage" to enumOf("Filter by stage", "lead", "qualified", "proposal", "negotiation", "won", "lost"),
            "contactId" to int("Only deals linked to this person id"), "query" to str("Only deals whose title contains this"), "limit" to int("Max rows 1-100, default 50")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val stage = input.optString("stage").trim().takeIf { it.isNotEmpty() }?.let { CrmStages.normalize(it) }
        if (stage != null && !CrmStages.isValid(stage)) return "invalid_stage: stage must be one of ${CrmStages.ALL.joinToString()}"
        val contactId = if (input.has("contactId") && !input.isNull("contactId")) input.optLong("contactId") else null
        val q = input.optString("query").trim()
        val limit = input.optInt("limit", 50).coerceIn(1, 100)
        val rows = dao.list(200).asSequence()
            .filter { stage == null || it.stage == stage }
            .filter { contactId == null || it.contactId == contactId }
            .filter { q.isEmpty() || it.title.contains(q, true) }
            .take(limit).toList()
        val names = runCatching { people.people().associate { it.id to it.name } }.getOrDefault(emptyMap())
        val arr = JSONArray()
        rows.forEach { arr.put(dealJson(it, it.contactId?.let { id -> names[id] })) }
        return JSONObject().put("deals", arr).toString()
    }
}

class CrmPipelineSummaryTool(private val dao: com.past9.phoneaos.data.DealDao) : Tool {
    override val spec = ToolSpec("crm_pipeline_summary",
        "Summarise the local pipeline by stage: count, valueCents and weightedValueCents (lead 10%, qualified 30%, proposal 60%, negotiation 80%, won 100%, lost 0%), plus totals and totals per currency. No external sync or email.",
        schema(emptyList(), "currency" to str("Optional 3-letter currency filter (e.g. USD)")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val filter = input.optString("currency").trim().uppercase().takeIf { it.isNotEmpty() }
        if (filter != null && !Regex("^[A-Z]{3}$").matches(filter)) return "invalid_input: currency must be a 3-letter code"
        val rows = dao.all().filter { filter == null || it.currency == filter }
        val stages = JSONArray()
        var totalCount = 0
        var totalValue = 0L
        var totalWeighted = 0L
        for (stage in CrmStages.ALL) {
            val list = rows.filter { it.stage == stage }
            val value = list.sumOf { it.valueCents }
            val weighted = list.sumOf { CrmStages.weightedCents(it.stage, it.valueCents) }
            totalCount += list.size; totalValue += value; totalWeighted += weighted
            stages.put(JSONObject().put("stage", stage).put("count", list.size).put("valueCents", value)
                .put("weightedValueCents", weighted).put("weightBps", CrmStages.WEIGHT_BPS[stage] ?: 0L))
        }
        val byCurrency = JSONObject()
        rows.groupBy { it.currency }.toSortedMap().forEach { (currency, list) ->
            byCurrency.put(currency, JSONObject().put("count", list.size).put("valueCents", list.sumOf { it.valueCents })
                .put("weightedValueCents", list.sumOf { CrmStages.weightedCents(it.stage, it.valueCents) }))
        }
        return JSONObject()
            .put("stages", stages)
            .put("total", JSONObject().put("count", totalCount).put("valueCents", totalValue).put("weightedValueCents", totalWeighted))
            .put("byCurrency", byCurrency)
            .toString()
    }
}

object CrmTools {
    fun all(db: AppDb, people: PeopleRepository, clock: () -> Long = System::currentTimeMillis): List<Tool> = listOf(
        CrmContactUpsertTool(people),
        CrmDealCreateTool(db.deals(), people, clock),
        CrmDealUpdateTool(db.deals(), people, clock),
        CrmDealListTool(db.deals(), people),
        CrmPipelineSummaryTool(db.deals()),
    )
}
