package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.people.ContactValidation
import com.past9.phoneaos.people.DuplicatePersonException
import com.past9.phoneaos.people.PeopleRepository
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.people.PersonContacts
import com.past9.phoneaos.people.PersonLog
import com.past9.phoneaos.people.QUIET_DAYS
import com.past9.phoneaos.people.addDateLabel
import com.past9.phoneaos.people.daysQuiet
import com.past9.phoneaos.people.nextDate
import com.past9.phoneaos.people.parsePersonDate
import com.past9.phoneaos.people.spokeLine
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * The personal CRM as the agent uses it (GitHub issue #13): people, when you last spoke to them, the dates that
 * matter and the presents to buy. The phone's People screen and these tools are the same repository, so whatever the
 * user logged by hand is what the agent reads and writes.
 */

/** One line for a person in a list: who they are, when you last spoke, what is coming up. */
fun personLine(p: Person, now: Long = System.currentTimeMillis()): String {
    val quiet = daysQuiet(p.lastLogAt, now)
    val bits = mutableListOf("#${p.id} ${p.name}", spokeLine(p.lastLogAt, now))
    if (quiet >= QUIET_DAYS) bits += "going quiet"
    nextDate(p)?.let { u -> bits += "${u.date.label} ${u.date.short()} (in ${u.inDays} days)" }
    if (p.gifts.isNotEmpty()) bits += "${p.gifts.size} gift idea${if (p.gifts.size == 1) "" else "s"}"
    return bits.joinToString(" · ")
}

class PersonAddTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_add", "Add a person to the user's own People list (family, friends, anyone they want to keep up with). Refuses a name that is already there and says which page it is.",
        schema(listOf("name"), "name" to str("Their name, as the user says it"), "note" to str("Anything worth remembering: who they are, how they know each other")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val name = input.optString("name").trim()
        if (name.isEmpty()) return "Not added: I need a name."
        // The repository refuses an exact duplicate itself; the sentence it becomes is the delivered one.
        val id = try {
            repo.add(name, input.optString("note"))
        } catch (e: com.past9.phoneaos.people.DuplicatePersonException) {
            return "Already there as #${e.existing.id} ${e.existing.name}. Use person_get or person_log on it."
        }
        ctx.activity("Added ${name} to People", JSONObject().put("tool", "people"))
        return "Added ${name} as person #$id. Add a birthday with person_date_add, and present ideas with gift_add."
    }
}

class PersonLogTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_log", "Write one entry on a person's timeline: a call, a message, meeting up, or a note. This is how the app knows when you last spoke to someone.",
        schema(listOf("person", "kind"), "person" to str("Their name or the person id"), "kind" to str("call, message, met, note or other"),
            "text" to str("What was said or what to remember, in one line"), "when" to str("When it happened: 'now' (the default), or a date like 2026-11-08")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = repo.find(input.optString("person")) ?: return "No person called \"${input.optString("person")}\". Add them first with person_add."
        val whenText = input.optString("when").trim()
        val at = if (whenText.isEmpty() || whenText.equals("now", true) || whenText.equals("today", true)) System.currentTimeMillis()
        else parsePersonDate(whenText)?.let { d -> d.atTime(9, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() } ?: return "Not logged: I couldn't read the date \"$whenText\"."
        val id = repo.log(p.id, input.optString("kind").ifBlank { "note" }, input.optString("text"), at)
        ctx.activity("Logged ${PersonLog.label(input.optString("kind"))} with ${p.name}", JSONObject().put("tool", "people"))
        return "Logged on ${p.name} (#${p.id}) as entry #$id."
    }
}

class PersonListTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_list", "Everyone on the user's People list: when they last spoke to each, who is going quiet, and the next date coming up.",
        schema(emptyList(), "quiet" to bool("Only the people going quiet (no contact for 30 days or more)"), "query" to str("Only people whose name contains this")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val now = System.currentTimeMillis()
        val q = input.optString("query").trim()
        val all = repo.people().filter { q.isEmpty() || it.name.contains(q, true) }
        val list = if (input.optBoolean("quiet")) all.filter { daysQuiet(it.lastLogAt, now) >= QUIET_DAYS } else all
        if (list.isEmpty()) return if (all.isEmpty()) "Nobody on the list yet. Add someone with person_add." else "Nobody matches."
        return list.sortedByDescending { daysQuiet(it.lastLogAt, now) }.joinToString("\n") { personLine(it, now) }
    }
}

class PersonGetTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_get", "One person in full: the note, every important date with its reminder, the gift ideas, and the last few entries on their timeline.",
        schema(listOf("person"), "person" to str("Their name or the person id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = repo.find(input.optString("person")) ?: return "No person called \"${input.optString("person")}\"."
        val logs = repo.logs(p.id).take(8)
        return buildString {
            append("# ${p.name} (#${p.id})\n")
            append(spokeLine(p.lastLogAt))
            if (p.note.isNotBlank()) append("\n\n${p.note}")
            append("\n\nImportant dates:")
            append(if (p.dates.isEmpty()) " none. Add one with person_date_add." else "")
            p.dates.forEach { d -> append("\n- ${d.label} [${d.key}]: ${d.short()}" + (if (d.yearly) " (every year)" else "") + ", reminder ${d.daysBefore} days before") }
            append("\n\nGift ideas:")
            append(if (p.gifts.isEmpty()) " none. Add one with gift_add." else "")
            p.gifts.forEach { g -> append("\n- ${g.text} [${g.key}]" + (if (g.occasion.isNotBlank()) " (for ${g.occasion})" else "") + (if (g.given) " (given)" else "")) }
            append("\n\nTimeline:")
            append(if (logs.isEmpty()) " nothing logged yet." else "")
            logs.forEach { l -> append("\n- ${addDateLabel(l.at)} #${l.id}: ${PersonLog.label(l.kind)}" + (if (l.text.isNotBlank()) " · ${l.text}" else "")) }
        }
    }
}

/** The person addressed by `person_id` (wins) or `person` (name or id), like the read tools. */
private suspend fun personFrom(repo: PeopleRepository, input: JSONObject): Person? {
    if (input.has("person_id") && !input.isNull("person_id")) return repo.person(input.optLong("person_id", -1L))
    return repo.find(input.optString("person"))
}

private suspend fun noPersonJson(repo: PeopleRepository, input: JSONObject): String {
    val byId = input.has("person_id") && !input.isNull("person_id")
    val query = if (byId) input.optString("person_id").trim() else input.optString("person").trim()
    val all = repo.people()
    val matches = if (byId) all.take(20) else all.filter { it.name.contains(query, true) }.take(20).ifEmpty { all.take(20) }
    val candidates = JSONArray(matches.map { JSONObject().put("id", it.id).put("name", it.name) })
    val message = if (query.isBlank()) "which person?" else if (byId) "no person with id $query" else "no person called $query"
    return JSONObject().put("error", message).put("candidates", candidates).toString()
}

class PersonUpdateTool(private val repo: PeopleRepository, private val onChange: suspend () -> Unit = {}) : Tool {
    override val spec = ToolSpec("person_update",
        "Change one or more things about a person already on the People list: their name, note, phone, email or favourite flag. Only the fields you pass change.",
        schema(emptyList(), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "name" to str("Their new name"), "note" to str("Replace their note"), "phone" to str("Replace their phone number, or empty to clear it"),
            "email" to str("Replace their email, or empty to clear it"), "favorite" to bool("Mark them as a favourite")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val hasName = input.has("name")
        val hasNote = input.has("note")
        val hasPhone = input.has("phone")
        val hasEmail = input.has("email")
        val hasFavorite = input.has("favorite")
        if (!hasName && !hasNote && !hasPhone && !hasEmail && !hasFavorite) {
            return JSONObject().put("error", "nothing to update")
                .put("candidates", JSONArray().put(JSONObject().put("id", p.id).put("name", p.name))).toString()
        }
        val cleanName = if (hasName) input.optString("name").trim() else null
        if (cleanName != null && cleanName.isBlank()) return JSONObject().put("error", "a person needs a name").toString()
        if (cleanName != null) {
            val duplicate = repo.people().firstOrNull { it.id != p.id && it.name.trim().equals(cleanName, ignoreCase = true) }
            if (duplicate != null) {
                return JSONObject().put("error", "name already used")
                    .put("candidates", JSONArray().put(JSONObject().put("id", duplicate.id).put("name", duplicate.name))).toString()
            }
        }
        val phone = if (hasPhone) input.optString("phone") else p.phone.orEmpty()
        val email = if (hasEmail) input.optString("email") else p.email.orEmpty()
        if (hasPhone || hasEmail) {
            when (PersonContacts.validate(phone, email)) {
                is ContactValidation.InvalidPhone -> return JSONObject().put("error", "invalid phone").toString()
                is ContactValidation.InvalidEmail -> return JSONObject().put("error", "invalid email").toString()
                is ContactValidation.Valid -> Unit
            }
        }
        if (hasNote) repo.updateNote(p.id, input.optString("note"))
        if (cleanName != null && cleanName != p.name) {
            try {
                repo.rename(p.id, cleanName)
            } catch (e: DuplicatePersonException) {
                return JSONObject().put("error", "name already used")
                    .put("candidates", JSONArray().put(JSONObject().put("id", e.existing.id).put("name", e.existing.name))).toString()
            }
        }
        if (hasPhone || hasEmail || hasFavorite) {
            val favorite = if (hasFavorite) input.optBoolean("favorite") else null
            when (val v = repo.saveContact(p.id, phone, email, favorite)) {
                is ContactValidation.InvalidPhone -> return JSONObject().put("error", "invalid phone").toString()
                is ContactValidation.InvalidEmail -> return JSONObject().put("error", "invalid email").toString()
                is ContactValidation.Valid -> Unit
            }
        }
        if (hasName || hasNote || hasPhone || hasEmail || hasFavorite) onChange()
        val after = repo.person(p.id) ?: p
        return "Updated ${after.name} (#${after.id})."
    }
}

class PersonFavoriteTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_favorite", "Marks or unmarks one person as a favourite.",
        schema(listOf("on"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "on" to bool("True marks them as a favourite, false removes it")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        if (!input.has("on")) return JSONObject().put("error", "on is required").toString()
        val on = input.optBoolean("on")
        repo.setFavorite(p.id, on)
        return if (on) "Marked ${p.name} as favorite." else "Removed favorite from ${p.name}."
    }
}

class PersonDeleteTool(private val repo: PeopleRepository, private val onChange: suspend () -> Unit = {}) : Tool {
    override val spec = ToolSpec("person_delete", "Deletes a person and every entry on their timeline. This cannot be undone, so it asks first.",
        schema(emptyList(), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val answer = ctx.ask("APPROVAL|Delete ${p.name} (#${p.id})?|Deletes the person and all their timeline logs. This cannot be undone.", listOf("Approve", "Decline"))
            ?: return "approval_required: no interactive answer in a background run."
        if (answer != "Approve") return "policy_denied: the user declined."
        repo.delete(p.id)
        onChange()
        return "Deleted ${p.name} (#${p.id})."
    }
}

private fun dateCandidates(p: Person): JSONArray = JSONArray(p.dates.map { JSONObject().put("key", it.key).put("label", it.label) })
private fun giftCandidates(p: Person): JSONArray = JSONArray(p.gifts.map { JSONObject().put("key", it.key).put("text", it.text) })

class PersonDateUpdateTool(private val repo: PeopleRepository, private val onChange: suspend () -> Unit = {}) : Tool {
    override val spec = ToolSpec("person_date_update",
        "Change an important date already on a person (their label, date, yearly repeat or reminder days). The date's key stays the same.",
        schema(listOf("key"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "key" to str("The date's key from person_get"), "label" to str("New label"), "date" to str("New date as YYYY-MM-DD"),
            "yearly" to bool("Comes round every year"), "days_before" to int("Days before to remind, 0-60")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val key = input.optString("key").trim()
        if (key.isBlank()) return JSONObject().put("error", "which date?").put("candidates", dateCandidates(p)).toString()
        val existing = p.dates.firstOrNull { it.key == key }
            ?: return JSONObject().put("error", "no date with key $key").put("candidates", dateCandidates(p)).toString()
        val hasLabel = input.has("label")
        val hasDate = input.has("date")
        val hasYearly = input.has("yearly")
        val hasDays = input.has("days_before")
        if (!hasLabel && !hasDate && !hasYearly && !hasDays) {
            return JSONObject().put("error", "nothing to update").put("candidates", dateCandidates(p)).toString()
        }
        val label = if (hasLabel) input.optString("label").trim().ifBlank { "Date" } else null
        val date = if (hasDate) {
            val text = input.optString("date").trim()
            runCatching { LocalDate.parse(text) }.getOrNull() ?: return JSONObject().put("error", "invalid date $text").toString()
        } else null
        val daysBefore = if (hasDays) {
            val n = input.optInt("days_before", Int.MIN_VALUE)
            if (n !in 0..60) return JSONObject().put("error", "days_before must be 0..60").toString()
            n
        } else null
        val yearly = if (hasYearly) input.optBoolean("yearly") else null
        val updated = repo.updateDate(p.id, key, label, date, yearly, daysBefore)
            ?: return JSONObject().put("error", "no date with key $key").put("candidates", dateCandidates(p)).toString()
        onChange()
        ctx.activity("Updated ${updated.label} for ${p.name}", JSONObject().put("tool", "people"))
        return "Updated ${updated.label} for ${p.name}: ${updated.short()}" + (if (updated.yearly) " (every year)" else "") +
            ", reminder ${updated.daysBefore} days before."
    }
}

class PersonDateRemoveTool(private val repo: PeopleRepository, private val onChange: suspend () -> Unit = {}) : Tool {
    override val spec = ToolSpec("person_date_remove", "Removes an important date from a person. The reminder goes too; this can be added again later.",
        schema(listOf("key"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "key" to str("The date's key from person_get")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val key = input.optString("key").trim()
        if (key.isBlank()) return JSONObject().put("error", "which date?").put("candidates", dateCandidates(p)).toString()
        val existing = p.dates.firstOrNull { it.key == key }
            ?: return JSONObject().put("error", "no date with key $key").put("candidates", dateCandidates(p)).toString()
        repo.removeDate(p.id, key)
        onChange()
        return "Removed ${existing.label} from ${p.name}."
    }
}

class GiftUpdateTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("gift_update", "Change a gift idea already on a person: its text, occasion, or whether it was given.",
        schema(listOf("key"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "key" to str("The gift's key from person_get"), "text" to str("New idea text"), "occasion" to str("New occasion"),
            "given" to bool("Whether it was already given")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val key = input.optString("key").trim()
        if (key.isBlank()) return JSONObject().put("error", "which gift?").put("candidates", giftCandidates(p)).toString()
        val existing = p.gifts.firstOrNull { it.key == key }
            ?: return JSONObject().put("error", "no gift with key $key").put("candidates", giftCandidates(p)).toString()
        val hasText = input.has("text")
        val hasOccasion = input.has("occasion")
        val hasGiven = input.has("given")
        if (!hasText && !hasOccasion && !hasGiven) {
            return JSONObject().put("error", "nothing to update").put("candidates", giftCandidates(p)).toString()
        }
        val text = if (hasText) input.optString("text").trim() else null
        if (text != null && text.isBlank()) return JSONObject().put("error", "a gift needs text").toString()
        val occasion = if (hasOccasion) input.optString("occasion") else null
        val given = if (hasGiven) input.optBoolean("given") else null
        repo.updateGift(p.id, key, text, occasion, given)
            ?: return JSONObject().put("error", "no gift with key $key").put("candidates", giftCandidates(p)).toString()
        return "Updated gift for ${p.name}."
    }
}

class GiftRemoveTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("gift_remove", "Removes a gift idea from a person's list.",
        schema(listOf("key"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "key" to str("The gift's key from person_get")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val key = input.optString("key").trim()
        if (key.isBlank()) return JSONObject().put("error", "which gift?").put("candidates", giftCandidates(p)).toString()
        p.gifts.firstOrNull { it.key == key }
            ?: return JSONObject().put("error", "no gift with key $key").put("candidates", giftCandidates(p)).toString()
        repo.removeGift(p.id, key)
        return "Removed gift from ${p.name}."
    }
}

class PersonLogDeleteTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("person_log_delete", "Deletes one entry from a person's timeline. This cannot be undone, so it asks first.",
        schema(listOf("log_id"), "person" to str("Their name or the person id"), "person_id" to str("Their id, preferred when known"),
            "log_id" to int("The entry's id from person_get")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = personFrom(repo, input) ?: return noPersonJson(repo, input)
        val logs = repo.logs(p.id)
        val logId = if (input.has("log_id") && !input.isNull("log_id")) input.optLong("log_id", -1L) else -1L
        val candidates = JSONArray(logs.map { JSONObject().put("id", it.id).put("kind", it.kind).put("at", it.at) })
        if (logId <= 0L) return JSONObject().put("error", "log_id is required").put("candidates", candidates).toString()
        val log = logs.firstOrNull { it.id == logId }
            ?: return JSONObject().put("error", "no log #$logId for ${p.name}").put("candidates", candidates).toString()
        val answer = ctx.ask("APPROVAL|Delete log from ${p.name}?|This cannot be undone.", listOf("Approve", "Decline"))
            ?: return "approval_required: no interactive answer in a background run."
        if (answer != "Approve") return "policy_denied: the user declined."
        repo.deleteLog(log.id)
        return "Deleted log #${log.id} from ${p.name}."
    }
}

class PersonDateAddTool(private val repo: PeopleRepository, private val onChange: suspend () -> Unit) : Tool {
    override val spec = ToolSpec("person_date_add", "Add an important date to a person: a birthday, an anniversary, or any one-off date. A reminder is set that many days before, using the phone's own alarm clock (no routine needed).",
        schema(listOf("person", "label", "date"), "person" to str("Their name or the person id"),
            "label" to str("What it is: Birthday, Anniversary, Wedding, Matric dance..."),
            "date" to str("The date, as the user says it: 1985-04-12, 12 April 1985, or just 12 April when the year doesn't matter"),
            "yearly" to bool("Comes round every year. Default true; a one-off date sets false"),
            "days_before" to int("How many days ahead to be reminded. Default 3")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = repo.find(input.optString("person")) ?: return "No person called \"${input.optString("person")}\". Add them first with person_add."
        val day: LocalDate = parsePersonDate(input.optString("date")) ?: return "Not added: I couldn't read the date \"${input.optString("date")}\"."
        val yearly = if (input.has("yearly")) input.optBoolean("yearly") else true
        val label = input.optString("label").ifBlank { "Date" }
        val key = repo.addDate(p.id, label, day, yearly, input.optInt("days_before", 3)) ?: return "Not added: that person is gone."
        onChange()
        ctx.activity("${label} saved for ${p.name}", JSONObject().put("tool", "people"))
        val next = nextDate(repo.person(p.id) ?: p)
        return "${p.name}: $label on ${day.let { if (it.year > 0) it.toString() else "%02d-%02d (year not known)".format(it.monthValue, it.dayOfMonth) }}" +
            (if (next != null) ". The reminder will come ${next.inDays} days from today." else ".")
    }
}

class GiftAddTool(private val repo: PeopleRepository) : Tool {
    override val spec = ToolSpec("gift_add", "Add a present idea for a person. The reminder for their birthday brings the list up, so the ideas are there when they are needed.",
        schema(listOf("person", "idea"), "person" to str("Their name or the person id"), "idea" to str("The present idea"),
            "occasion" to str("What it is for: Birthday, Christmas, Anniversary...")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = repo.find(input.optString("person")) ?: return "No person called \"${input.optString("person")}\"."
        val idea = input.optString("idea").trim()
        if (idea.isEmpty()) return "Not added: I need the idea itself."
        if (p.gifts.any { it.text.equals(idea, true) }) return "Already on ${p.name}'s list."
        repo.addGift(p.id, idea, input.optString("occasion"))
        ctx.activity("Gift idea for ${p.name}: $idea", JSONObject().put("tool", "people"))
        return "Added to ${p.name}'s gift ideas."
    }
}
