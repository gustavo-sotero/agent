package com.past9.phoneaos.people

import com.past9.phoneaos.data.PeopleDao
import com.past9.phoneaos.data.PersonLogRow
import com.past9.phoneaos.data.PersonRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.Month
import java.time.Year
import java.time.ZoneId
import java.time.ZonedDateTime

/** A birthday, an anniversary or any date the person cares about. [date]'s year may be 0 when it is not known. */
data class ImportantDate(
    /** Stable id inside the person's row, so a reminder can name the same date after a restart. */
    val key: String,
    val label: String,
    val date: LocalDate,
    /** True for a birthday or anniversary: it comes round every year. */
    val yearly: Boolean = true,
    /** How many days ahead the reminder comes. */
    val daysBefore: Int = 3,
) {
    val hasYear: Boolean get() = date.year > 0
    fun monthDay(): String = "%02d-%02d".format(date.monthValue, date.dayOfMonth)

    /** The next time this date comes round on or after [day] (29 February falls on the 28th in other years). */
    fun occurrenceOnOrAfter(day: LocalDate): LocalDate {
        if (!yearly) return date
        val thisYear = inYear(day.year)
        return if (thisYear.isBefore(day)) inYear(day.year + 1) else thisYear
    }

    fun inYear(year: Int): LocalDate =
        LocalDate.of(year, date.month, date.dayOfMonth.coerceAtMost(Month.of(date.monthValue).length(Year.isLeap(year.toLong()))))

    /** "14 Nov" when the year is not known, "14 Nov 1985" when it is. */
    fun short(): String = if (hasYear) "%d %s %d".format(date.dayOfMonth, date.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }, date.year)
        else "%d %s".format(date.dayOfMonth, date.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() })
}

/** One present the person could give, and the occasion it is for. */
data class GiftIdea(val key: String, val text: String, val occasion: String = "", val given: Boolean = false)

/** A person, as the app sees them once one row has been opened. */
data class Person(
    val id: Long,
    val name: String,
    val note: String = "",
    val dates: List<ImportantDate> = emptyList(),
    val gifts: List<GiftIdea> = emptyList(),
    /** When the person was last spoken to (ms), or null when there is no entry yet. */
    val lastLogAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** Optional, sealed with the rest of the row, masked by default and never sent to tools or reminders. */
    val phone: String? = null,
    val email: String? = null,
    val favorite: Boolean = false,
) {
    /** Never let a contact value reach a log, crash report or console through a data-class toString. */
    override fun toString(): String =
        "Person(id=$id, name=$name, favorite=$favorite, dates=${dates.size}, gifts=${gifts.size}, hasPhone=${phone != null}, hasEmail=${email != null})"
}

/** Every row a People read could open, plus the ids it could not: unreadable rows are reported, never dropped. */
data class PeopleReadResult(val people: List<Person>, val corruptIds: List<Long>, val totalCount: Int, val scanCapped: Boolean)

/** One person by id: a row that is gone is different from a row that will not open. */
sealed interface PersonLookup {
    data class Found(val person: Person) : PersonLookup
    data object Missing : PersonLookup
    data class Corrupt(val id: Long) : PersonLookup
}

/** A validated phone/email pair; a blank value means "not set", never an empty string in the row. */
sealed interface ContactValidation {
    data class Valid(val phone: String?, val email: String?) : ContactValidation
    data object InvalidPhone : ContactValidation
    data object InvalidEmail : ContactValidation
}

/** What adding a person did. A duplicate carries the person already there, so the sheet can offer it. */
sealed interface PersonWriteResult {
    data class Added(val person: Person) : PersonWriteResult
    data class Duplicate(val existing: Person) : PersonWriteResult
    data object Invalid : PersonWriteResult
}

/** What reading the phone's contacts did: denial and a provider failure are not "nobody new". */
sealed interface ContactsImportResult {
    data class Added(val count: Int) : ContactsImportResult
    data object Denied : ContactsImportResult
    data object Failed : ContactsImportResult
}

/** Thrown by a direct repository write so a caller cannot silently double a name. */
class DuplicatePersonException(val existing: Person) : Exception("A person called ${existing.name} is already there")

/**
 * Phone and email are personal data: optional, bounded, structurally checked, and masked until asked for. The rules
 * are the app's own (no libphonenumber, no server): a leading + then digits with ordinary punctuation, 3-20 digits.
 */
object PersonContacts {
    const val MAX_PHONE = 64
    const val MAX_EMAIL = 254
    const val MAX_LOCAL = 64

    fun validate(rawPhone: String?, rawEmail: String?): ContactValidation {
        val phone = rawPhone?.trim().orEmpty().ifBlank { null }
        if (phone != null) {
            if (phone.length > MAX_PHONE) return ContactValidation.InvalidPhone
            val body = phone.removePrefix("+")
            if ('+' in body) return ContactValidation.InvalidPhone
            if (body.any { it !in "0123456789 ()-." }) return ContactValidation.InvalidPhone
            if (body.count { it.isDigit() } !in 3..20) return ContactValidation.InvalidPhone
        }
        val email = rawEmail?.trim().orEmpty().ifBlank { null }
        if (email != null) {
            if (email.length > MAX_EMAIL) return ContactValidation.InvalidEmail
            if (email.any { it.isWhitespace() || it.isISOControl() }) return ContactValidation.InvalidEmail
            val at = email.indexOf('@')
            if (at <= 0 || at != email.lastIndexOf('@') || at == email.length - 1) return ContactValidation.InvalidEmail
            val local = email.substring(0, at)
            val domain = email.substring(at + 1)
            if (local.length > MAX_LOCAL) return ContactValidation.InvalidEmail
            val labels = domain.split('.')
            if (labels.size < 2) return ContactValidation.InvalidEmail
            if (labels.any { it.isEmpty() || it.length > 63 }) return ContactValidation.InvalidEmail
            if (labels.any { l -> l.any { c -> !(c.isLetterOrDigit() || c == '-') } }) return ContactValidation.InvalidEmail
            if (labels.any { it.startsWith('-') || it.endsWith('-') }) return ContactValidation.InvalidEmail
        }
        return ContactValidation.Valid(phone, email)
    }

    /** Shown until the person taps Reveal: the last two digits, or the shape of the address. */
    fun maskPhone(phone: String?): String? = phone?.let { p -> val s = p.filter { it.isDigit() }; if (s.length <= 2) "•••" else "••• " + s.takeLast(2) }
    fun maskEmail(email: String?): String? = email?.let { e ->
        val at = e.indexOf('@')
        if (at <= 0) "•••" else e.take(1) + "•••" + e.substring(at)
    }
}

/** One entry on a person's timeline. */
data class PersonLog(val id: Long, val personId: Long, val kind: String, val text: String, val at: Long) {
    companion object {
        /** call | message | note | met | other */
        val KINDS = listOf("call", "message", "note", "met", "other")
        fun label(kind: String) = when (kind) {
            "call" -> "Called"
            "message" -> "Messaged"
            "met" -> "Met up"
            "note" -> "Note"
            else -> "Contact"
        }
        fun normalise(kind: String) = if (kind.lowercase() in KINDS) kind.lowercase() else "other"
    }
}

/**
 * The one way in and out of the people tables (GitHub issue #13). Every write goes through [PersonCipher.seal] and
 * every read through [PersonCipher.open], so nothing readable about a person is ever stored or logged, and the rest
 * of the app only ever sees [Person] and [PersonLog].
 */
class PeopleRepository(
    private val dao: PeopleDao,
    private val cipher: PersonCipher = PersonCipher.keystore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** One write at a time: a name check and the insert that follows it can never interleave. */
    private val writeLock = Mutex()

    suspend fun people(): List<Person> = load(SCAN_LIMIT).people

    /** Bounded read: at most [limit] sealed rows, with the ids that would not open reported beside the valid ones. */
    suspend fun load(limit: Int = SCAN_LIMIT): PeopleReadResult {
        val capped = limit.coerceIn(1, SCAN_LIMIT)
        val total = dao.count()
        val rows = dao.page(0L, capped)
        val valid = ArrayList<Person>(rows.size)
        val corrupt = ArrayList<Long>()
        for (row in rows) runCatching { open(row) }.fold({ valid += it }, { corrupt += row.id })
        return PeopleReadResult(valid, corrupt, total, total > rows.size)
    }

    /** [PersonLookup.Missing] and [PersonLookup.Corrupt] are different answers: a row that will not open is not gone. */
    suspend fun personLookup(id: Long): PersonLookup {
        val row = dao.person(id) ?: return PersonLookup.Missing
        return runCatching { open(row) }.fold({ PersonLookup.Found(it) }, { PersonLookup.Corrupt(id) })
    }

    suspend fun person(id: Long): Person? = (personLookup(id) as? PersonLookup.Found)?.person

    /** A person by id, or by name (exact first, then any page whose name contains what was said). */
    suspend fun find(idOrName: String): Person? {
        idOrName.trim().toLongOrNull()?.let { n -> person(n)?.let { return it } }
        val want = idOrName.trim()
        if (want.isEmpty()) return null
        val all = people()
        return all.firstOrNull { it.name.equals(want, true) }
            ?: all.firstOrNull { it.name.startsWith(want, true) }
            ?: all.firstOrNull { it.name.contains(want, true) }
    }

    suspend fun logs(personId: Long): List<PersonLog> = dao.logs(personId).mapNotNull(::logOf)

    /** A 50-row keyset page of a timeline: pass null for the first page. */
    suspend fun logsPage(personId: Long, after: PersonLog?, limit: Int = 50): List<PersonLog> {
        val rows = dao.logsPage(personId, after?.at ?: Long.MAX_VALUE, after?.id ?: Long.MAX_VALUE, limit.coerceIn(1, 50))
        return rows.mapNotNull(::logOf)
    }

    suspend fun logCount(personId: Long): Int = dao.logCount(personId)

    private fun logOf(row: PersonLogRow): PersonLog? = runCatching {
        val o = JSONObject(cipher.open(row.sealed))
        PersonLog(row.id, row.personId, PersonLog.normalise(o.optString("kind")), o.optString("text"), row.at)
    }.getOrNull()

    /**
     * Add a person. A name that is already there (trimmed, case-insensitive) is refused with the existing person
     * rather than doubled; the UI turns that into Open existing / Edit name.
     */
    suspend fun add(name: String, note: String = "", phone: String? = null, email: String? = null, favorite: Boolean = false): Long {
        val clean = name.trim().ifBlank { "Someone" }
        val contacts = PersonContacts.validate(phone, email)
        val p = contacts as? ContactValidation.Valid ?: throw IllegalArgumentException("invalid contact")
        return writeLock.withLock {
            existingNamed(clean, exceptId = null)?.let { throw DuplicatePersonException(it) }
            val now = clock()
            val sealed = cipher.seal(body(person = null, name = clean, note = note, phone = p.phone, email = p.email, favorite = favorite))
            dao.insertPerson(PersonRow(sealed = sealed, createdAt = now, updatedAt = now))
        }
    }

    /** The UI's add: a duplicate is a result, never an exception escaping the route. */
    suspend fun tryAdd(name: String, note: String = "", phone: String? = null, email: String? = null): PersonWriteResult = try {
        val id = add(name, note, phone, email)
        val p = person(id)
        if (p == null) PersonWriteResult.Invalid else PersonWriteResult.Added(p)
    } catch (e: DuplicatePersonException) {
        PersonWriteResult.Duplicate(e.existing)
    } catch (e: IllegalArgumentException) {
        PersonWriteResult.Invalid
    }

    /** Replace a person's optional contacts. Invalid input writes nothing; blank clears the field. */
    suspend fun saveContact(personId: Long, phone: String?, email: String?, favorite: Boolean? = null): ContactValidation {
        val valid = PersonContacts.validate(phone, email)
        if (valid !is ContactValidation.Valid) return valid
        writeLock.withLock {
            edit(personId) { p -> p.copy(phone = valid.phone, email = valid.email, favorite = favorite ?: p.favorite) to null }
        }
        return valid
    }

    suspend fun setFavorite(personId: Long, on: Boolean) = writeLock.withLock {
        edit(personId) { p -> p.copy(favorite = on) to null }
    }

    /** Delete only the exact ids the user saw and that still refuse to open. Anything readable is kept. */
    suspend fun deleteCorrupt(ids: List<Long>): Int = writeLock.withLock {
        var deleted = 0
        for (id in ids.distinct()) {
            val row = dao.person(id) ?: continue
            if (runCatching { open(row) }.isFailure) { dao.deleteLogs(id); dao.deletePerson(id); deleted++ }
        }
        deleted
    }

    /** The people whose trimmed name equals [name] case-insensitively, ignoring [exceptId]. */
    private suspend fun existingNamed(name: String, exceptId: Long?): Person? =
        load(SCAN_LIMIT).people.firstOrNull { it.id != exceptId && it.name.trim().equals(name.trim(), true) }

    suspend fun log(personId: Long, kind: String, text: String, at: Long = clock()): Long {
        val row = JSONObject().put("kind", PersonLog.normalise(kind)).put("text", text.trim())
        val id = dao.insertLog(PersonLogRow(personId = personId, sealed = cipher.seal(row.toString()), at = at))
        dao.touch(personId, at)
        return id
    }

    /** Add an important date. Returns its key. */
    suspend fun addDate(personId: Long, label: String, date: LocalDate, yearly: Boolean = true, daysBefore: Int = 3): String? =
        edit(personId) { p ->
            val key = "d" + java.util.UUID.randomUUID().toString().take(8)
            p.copy(dates = p.dates + ImportantDate(key, label.trim().ifBlank { "Date" }, date, yearly, daysBefore.coerceIn(0, 60))) to key
        }

    suspend fun addGift(personId: Long, text: String, occasion: String = ""): String? =
        edit(personId) { p ->
            val key = "g" + java.util.UUID.randomUUID().toString().take(8)
            p.copy(gifts = p.gifts + GiftIdea(key, text.trim(), occasion.trim())) to key
        }

    /** Change one important date in place, keeping its key so reminders name the same date before and after. */
    suspend fun updateDate(personId: Long, key: String, label: String? = null, date: LocalDate? = null,
                           yearly: Boolean? = null, daysBefore: Int? = null): ImportantDate? = writeLock.withLock {
        val row = dao.person(personId) ?: return@withLock null
        val current = open(row)
        val existing = current.dates.firstOrNull { it.key == key } ?: return@withLock null
        val updated = existing.copy(
            label = label?.trim()?.ifBlank { "Date" } ?: existing.label,
            date = date ?: existing.date,
            yearly = yearly ?: existing.yearly,
            daysBefore = daysBefore?.coerceIn(0, 60) ?: existing.daysBefore,
        )
        val next = current.copy(dates = current.dates.map { if (it.key == key) updated else it })
        val now = clock()
        dao.updatePerson(row.copy(sealed = cipher.seal(body(next, next.name, next.note, next.phone, next.email, next.favorite)), updatedAt = now))
        updated
    }

    /** Change one gift idea in place; a provided text must not be blank, and the key stays stable. */
    suspend fun updateGift(personId: Long, key: String, text: String? = null,
                           occasion: String? = null, given: Boolean? = null): GiftIdea? = writeLock.withLock {
        val row = dao.person(personId) ?: return@withLock null
        val current = open(row)
        val existing = current.gifts.firstOrNull { it.key == key } ?: return@withLock null
        if (text != null && text.trim().isEmpty()) return@withLock null
        val updated = existing.copy(
            text = text?.trim() ?: existing.text,
            occasion = occasion?.trim() ?: existing.occasion,
            given = given ?: existing.given,
        )
        val next = current.copy(gifts = current.gifts.map { if (it.key == key) updated else it })
        val now = clock()
        dao.updatePerson(row.copy(sealed = cipher.seal(body(next, next.name, next.note, next.phone, next.email, next.favorite)), updatedAt = now))
        updated
    }

    suspend fun removeDate(personId: Long, key: String): ImportantDate? {
        var removed: ImportantDate? = null
        edit(personId) { p ->
            removed = p.dates.firstOrNull { it.key == key }
            p.copy(dates = p.dates.filterNot { it.key == key }) to null
        }
        return removed
    }

    suspend fun removeGift(personId: Long, key: String): GiftIdea? {
        var removed: GiftIdea? = null
        edit(personId) { p ->
            removed = p.gifts.firstOrNull { it.key == key }
            p.copy(gifts = p.gifts.filterNot { it.key == key }) to null
        }
        return removed
    }

    /** Undo for [removeDate]: puts the same date back, key and reminder settings included, unless it is already there. */
    suspend fun restoreDate(personId: Long, date: ImportantDate) = writeLock.withLock {
        edit(personId) { p -> if (p.dates.any { it.key == date.key }) p to null else p.copy(dates = p.dates + date) to null }
    }

    /** Undo for [removeGift]: puts the same idea back, occasion included, unless it is already there. */
    suspend fun restoreGift(personId: Long, gift: GiftIdea) = writeLock.withLock {
        edit(personId) { p -> if (p.gifts.any { it.key == gift.key }) p to null else p.copy(gifts = p.gifts + gift) to null }
    }

    suspend fun rename(personId: Long, name: String) = writeLock.withLock {
        val clean = name.trim().ifBlank { "Someone" }
        existingNamed(clean, exceptId = personId)?.let { throw DuplicatePersonException(it) }
        edit(personId) { p -> p.copy(name = clean) to null }
    }

    /** Replace the person's free-text note; used by the lightweight CRM contact upsert. */
    suspend fun updateNote(personId: Long, note: String) {
        writeLock.withLock { edit(personId) { p -> p.copy(note = note.trim()) to null } }
    }

    suspend fun delete(personId: Long) { dao.deleteLogs(personId); dao.deletePerson(personId) }
    suspend fun deleteLog(id: Long) = dao.deleteLog(id)

    /**
     * The reminder moments for every date of every person: the day's lead time, recomputed from the dates themselves,
     * so nothing about a date is stored beside the sealed row.
     */
    suspend fun dueReminders(now: Long = clock()): List<PersonReminderPlan.Due> {
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone()).toLocalDate()
        return people().flatMap { p ->
            p.dates.mapNotNull { d ->
                val occurrence = d.occurrenceOnOrAfter(today)
                // A yearly date whose reminder moment has gone by comes round again next year, so a reminder is set
                // once and never re-armed for a moment already past.
                val at = occurrence.minusDays(d.daysBefore.toLong()).atTime(9, 0).atZone(zone()).toInstant().toEpochMilli()
                if (at <= now && d.yearly) return@mapNotNull null
                val key = "${p.id}:${d.key}:$at"
                PersonReminderPlan.Due(key, p.id, d.key, d.label, occurrence.atStartOfDay(zone()).toInstant().toEpochMilli(), at)
            }
        }
    }

    private suspend fun edit(personId: Long, change: (Person) -> Pair<Person, String?>): String? {
        val row = dao.person(personId) ?: return null
        val current = open(row)
        val (next, key) = change(current)
        val now = clock()
        dao.updatePerson(row.copy(sealed = cipher.seal(body(next, next.name, next.note, next.phone, next.email, next.favorite)), updatedAt = now))
        return key
    }

    private fun open(row: PersonRow): Person {
        val o = JSONObject(cipher.open(row.sealed))
        val dates = o.optJSONArray("dates")?.let { a -> (0 until a.length()).mapNotNull { i ->
            val d = a.optJSONObject(i) ?: return@mapNotNull null
            runCatching { ImportantDate(d.optString("key"), d.optString("label"), LocalDate.parse(d.optString("date")), d.optBoolean("yearly", true), d.optInt("daysBefore", 3)) }.getOrNull()
        } }.orEmpty()
        val gifts = o.optJSONArray("gifts")?.let { a -> (0 until a.length()).mapNotNull { i ->
            val g = a.optJSONObject(i) ?: return@mapNotNull null
            GiftIdea(g.optString("key"), g.optString("text"), g.optString("occasion"), g.optBoolean("given"))
        } }.orEmpty()
        // Old rows carry no contacts: they open as null/null/false and keep working.
        return Person(row.id, o.optString("name"), o.optString("note"), dates, gifts, row.lastLogAt, row.createdAt, row.updatedAt,
            o.optString("phone").takeIf { it.isNotBlank() },
            o.optString("email").takeIf { it.isNotBlank() },
            o.optBoolean("favorite", false))
    }

    private fun body(person: Person?, name: String, note: String, phone: String? = null, email: String? = null, favorite: Boolean = false): String {
        val o = JSONObject().put("name", name).put("note", note)
        phone?.takeIf { it.isNotBlank() }?.let { o.put("phone", it) }
        email?.takeIf { it.isNotBlank() }?.let { o.put("email", it) }
        o.put("favorite", favorite)
        o.put("dates", JSONArray().apply { person?.dates?.forEach { d ->
            put(JSONObject().put("key", d.key).put("label", d.label).put("date", d.date.toString()).put("yearly", d.yearly).put("daysBefore", d.daysBefore)) } })
        o.put("gifts", JSONArray().apply { person?.gifts?.forEach { g ->
            put(JSONObject().put("key", g.key).put("text", g.text).put("occasion", g.occasion).put("given", g.given)) } })
        return o.toString()
    }

    companion object {
        /** The audit's read ceiling: at most 5,000 sealed rows opened per load. */
        const val SCAN_LIMIT = 5_000
    }
}

/** "How long since" in the words the list uses. */
fun spokeLine(lastLogAt: Long?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    if (lastLogAt == null) return "No entry yet"
    val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(lastLogAt).atZone(zone).toLocalDate(),
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    return when {
        days <= 0L -> "Spoke today"
        days == 1L -> "Spoke yesterday"
        days < 7 -> "Spoke ${days} days ago"
        days < 14 -> "Spoke last week"
        days < 60 -> "Spoke ${days / 7} weeks ago"
        days < 730 -> "Spoke ${days / 30} months ago"
        else -> "Spoke over ${days / 365} years ago"
    }
}

/** Going quiet: nobody has spoken to them for this long. */
const val QUIET_DAYS = 30

/** Days since the last entry (a very large number when there has never been one). */
fun daysQuiet(lastLogAt: Long?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long {
    if (lastLogAt == null) return Long.MAX_VALUE / 4
    return java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(lastLogAt).atZone(zone).toLocalDate(),
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()).coerceAtLeast(0)
}

/** The next date coming up for a person, with how many days away it is. */
data class UpcomingDate(val date: ImportantDate, val day: LocalDate, val inDays: Long)

fun nextDate(p: Person, now: ZonedDateTime = ZonedDateTime.now()): UpcomingDate? {
    val today = now.toLocalDate()
    return p.dates.map { d -> val day = d.occurrenceOnOrAfter(today); UpcomingDate(d, day, java.time.temporal.ChronoUnit.DAYS.between(today, day)) }
        .minByOrNull { it.inDays }
}

/**
 * A date as people write it: "1985-04-12", "12 April 1985", "12 April", "12/04/1985" or "April 12". A date with no
 * year is real (a birthday you don't know the year of) and comes back with year 0.
 */
fun parsePersonDate(text: String, today: LocalDate = LocalDate.now()): LocalDate? {
    val t = text.trim().replace(",", " ").replace(Regex("\\s+"), " ")
    if (t.isEmpty()) return null
    val month = { name: String -> Month.entries.firstOrNull { it.name.lowercase().startsWith(name.take(3).lowercase()) } }
    runCatching { LocalDate.parse(t) }.getOrNull()?.let { return it.takeIf { d -> d.year == 0 || d.year.isPersonYear() } }
    Regex("""^(\d{1,2})[/-](\d{1,2})(?:[/-](\d{4}))?$""").find(t)?.let { m ->
        val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); val y = m.groupValues[3].ifBlank { "0" }.toInt()
        return runCatching { LocalDate.of(y, mo, d) }.getOrNull()?.takeIf { it.year.isPersonYear() }
    }
    Regex("""^(\d{1,2})[\s-]+([A-Za-z]+)(?:[\s-]+(\d{4}))?$""").find(t)?.let { m ->
        val d = m.groupValues[1].toInt(); val mo = month(m.groupValues[2]) ?: return null
        val y = m.groupValues[3].ifBlank { "0" }.toInt()
        return runCatching { LocalDate.of(y, mo, d) }.getOrNull()?.takeIf { it.year.isPersonYear() }
    }
    Regex("""^([A-Za-z]+)[\s-]+(\d{1,2})(?:[\s-]+(\d{4}))?$""").find(t)?.let { m ->
        val mo = month(m.groupValues[1]) ?: return null
        val d = m.groupValues[2].toInt(); val y = m.groupValues[3].ifBlank { "0" }.toInt()
        return runCatching { LocalDate.of(y, mo, d) }.getOrNull()?.takeIf { it.year.isPersonYear() }
    }
    return null
}

/**
 * The years a person can mean on a birthday or an anniversary: none at all (0, a date whose year he never knew), or
 * one a person could have lived through. A pasted 1850 or 3000 is a typo, not a date, and the field says so.
 */
private fun Int.isPersonYear(): Boolean = this == 0 || this in 1900..2100

/** A calendar day in words for the agent's own notes: "8 Nov", or "8 Nov 2025" when it is not this year. */
fun addDateLabel(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val d = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val f = if (d.year == LocalDate.now(zone).year) java.time.format.DateTimeFormatter.ofPattern("d MMM")
    else java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")
    return d.format(f)
}

/** The same day in the app's language, for the screen a person reads. */
fun addDateLabel(context: android.content.Context, ms: Long): String {
    val date = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    val thisYear = LocalDate.now().year == date.year
    return if (thisYear) com.past9.phoneaos.system.DateText.shortDate(context, ms)
    else com.past9.phoneaos.system.DateText.mediumDate(context, ms)
}

/** Where a reminder's tap asks the app to go: that person's page. */
object PeopleNav {
    val open = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
}
