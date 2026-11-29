package com.past9.phoneaos

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PersonRow
import com.past9.phoneaos.people.ContactValidation
import com.past9.phoneaos.people.ContactsImport
import com.past9.phoneaos.people.ContactsImportResult
import com.past9.phoneaos.people.DuplicatePersonException
import com.past9.phoneaos.people.PeopleReadResult
import com.past9.phoneaos.people.PeopleRepository
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.people.PersonCipher
import com.past9.phoneaos.people.PersonContacts
import com.past9.phoneaos.people.PersonKey
import com.past9.phoneaos.people.PersonLookup
import com.past9.phoneaos.tools.PersonAddTool
import com.past9.phoneaos.tools.PersonGetTool
import com.past9.phoneaos.tools.PersonListTool
import com.past9.phoneaos.tools.personLine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

/**
 * The sealed People store: optional contacts that never leave the sealed row, unique names at the repository
 * boundary, bounded reads and unreadable rows that are reported instead of dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeopleReadTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var repo: PeopleRepository

    private class TestKey : PersonKey {
        private val key = SecretKeySpec(ByteArray(32) { (it * 7 + 3).toByte() }, "AES")
        override fun key() = key
    }

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        repo = PeopleRepository(db.people(), PersonCipher(TestKey()))
        shadowOf(ctx as android.app.Application).denyPermissions(android.Manifest.permission.READ_CONTACTS)
    }

    /** A row sealed exactly the way the delivered app wrote it: name, note, dates, gifts, and nothing else. */
    private fun oldSealedRow(name: String, note: String): String =
        PersonCipher(TestKey()).seal(JSONObject().put("name", name).put("note", note).toString())

    @Test fun oldSealedRowsOpenWithNoContactsAndAreNotFavourites() = runBlocking {
        val id = db.people().insertPerson(PersonRow(sealed = oldSealedRow("Thandi", "Cousin"), createdAt = 1, updatedAt = 1))
        val p = repo.person(id)!!
        assertEquals("Thandi", p.name)
        assertEquals("Cousin", p.note)
        assertNull(p.phone)
        assertNull(p.email)
        assertFalse(p.favorite)
        // A read of the whole store keeps it too.
        assertEquals(1, repo.load().people.size)
    }

    @Test fun contactDetailsAreSealedAndNeverLeaveThePhoneUnlessTheUserActs() = runBlocking {
        val id = repo.add("Thandi", "Cousin", phone = "+27 82 555 0101", email = "thandi@example.co.za", favorite = true)
        val p = repo.person(id)!!
        assertEquals("+27 82 555 0101", p.phone)
        assertEquals("thandi@example.co.za", p.email)
        assertTrue(p.favorite)

        // The row is ciphertext: neither value is in it.
        val sealed = db.people().person(id)!!.sealed
        assertFalse(sealed.contains("555", true))
        assertFalse(sealed.contains("thandi@", true))
        // Nor in toString, the list line, the tool's own output, or a logged line.
        assertFalse(p.toString().contains("555"))
        assertFalse(p.toString().contains("example.co.za"))
        assertFalse(personLine(p).contains("555"))
        assertFalse(PersonListTool(repo).run(JSONObject(), toolCtx).contains("555"))
        assertFalse(PersonGetTool(repo).run(JSONObject().put("person", "Thandi"), toolCtx).contains("example.co.za"))
        assertFalse(PersonGetTool(repo).run(JSONObject().put("person", "Thandi"), toolCtx).contains("555"))

        // Masked until asked for, and never an empty string.
        assertEquals("••• 01", PersonContacts.maskPhone(p.phone))
        assertEquals("t•••@example.co.za", PersonContacts.maskEmail(p.email))
        assertNull(PersonContacts.maskPhone(null))
    }

    @Test fun phoneAndEmailAreValidatedStructurally() {
        assertTrue(PersonContacts.validate("", "  ") is ContactValidation.Valid)
        assertTrue(PersonContacts.validate("+27 (82) 555-0101", null) is ContactValidation.Valid)
        assertTrue(PersonContacts.validate("082 555 0101", null) is ContactValidation.Valid)
        assertTrue(PersonContacts.validate("12", null) is ContactValidation.InvalidPhone)
        assertTrue(PersonContacts.validate("+27 82 555 0101 22 33 44 55 66 77", null) is ContactValidation.InvalidPhone)
        assertTrue(PersonContacts.validate("+1+2 555", null) is ContactValidation.InvalidPhone)
        assertTrue(PersonContacts.validate("abc 555", null) is ContactValidation.InvalidPhone)
        assertTrue(PersonContacts.validate(null, "thandi@example.co.za") is ContactValidation.Valid)
        assertTrue(PersonContacts.validate(null, "thandi@@example.co.za") is ContactValidation.InvalidEmail)
        assertTrue(PersonContacts.validate(null, "thandi example@x.co.za") is ContactValidation.InvalidEmail)
        assertTrue(PersonContacts.validate(null, "thandi@localhost") is ContactValidation.InvalidEmail)
        assertTrue(PersonContacts.validate(null, "thandi@-x.co.za") is ContactValidation.InvalidEmail)
        assertTrue(PersonContacts.validate(null, "a".repeat(65) + "@example.co.za") is ContactValidation.InvalidEmail)
        // A blank phone clears it; the value stored is trimmed.
        val cleared = PersonContacts.validate("   ", "")
        assertNull((cleared as ContactValidation.Valid).phone)
        assertNull(cleared.email)
    }

    @Test fun addingOrRenamingToAnExactNameWritesNothingAndTheToolSaysWhichPage() = runBlocking {
        repo.add("Thandi Nkosi")
        assertThrows(DuplicatePersonException::class.java) { runBlocking { repo.add("  thandi nkosi ") } }
        assertEquals(1, repo.load().people.size)

        val other = repo.add("Sipho")
        assertThrows(DuplicatePersonException::class.java) { runBlocking { repo.rename(other, "THANDI NKOSI") } }
        assertEquals("Sipho", repo.person(other)!!.name)

        val tool = PersonAddTool(repo)
        val first = tool.run(JSONObject().put("name", "Lerato"), toolCtx)
        assertTrue(first, first.contains("Added Lerato"))
        val again = tool.run(JSONObject().put("name", "lerato"), toolCtx)
        assertTrue(again, again.contains("Already there"))
        assertEquals(3, repo.load().people.size)
    }

    @Test fun aRepositoryDuplicateIsAWriteResultForTheScreen() = runBlocking {
        repo.add("Thandi")
        val duplicate = repo.tryAdd("thandi")
        assertTrue(duplicate is com.past9.phoneaos.people.PersonWriteResult.Duplicate)
        assertEquals("Thandi", (duplicate as com.past9.phoneaos.people.PersonWriteResult.Duplicate).existing.name)
        assertEquals(1, repo.load().people.size)
    }

    @Test fun fiftyRowPagesAreStableAndTheCeilingIsDisclosed() = runBlocking {
        repeat(60) { i -> repo.add("Person ${'a'}${i}") }
        val first = db.people().page(0L, 50)
        assertEquals(50, first.size)
        val second = db.people().page(first.last().id, 50)
        assertEquals(10, second.size)
        assertEquals("no id repeats", 0, first.map { it.id }.toSet().intersect(second.map { it.id }.toSet()).size)
        assertEquals(60, db.people().count())

        // One row past the audit's ceiling is reported, never silently halved.
        db.clearAllTables()
        repeat(PeopleRepository.SCAN_LIMIT + 1) { i -> db.people().insertPerson(PersonRow(sealed = oldSealedRow("P$i", ""))) }
        val read: PeopleReadResult = repo.load()
        assertEquals(PeopleRepository.SCAN_LIMIT, read.people.size)
        assertEquals(PeopleRepository.SCAN_LIMIT + 1, read.totalCount)
        assertTrue(read.scanCapped)
        assertTrue(read.corruptIds.isEmpty())
    }

    @Test fun logsPageFiftyAtATime() = runBlocking {
        val id = repo.add("Thandi")
        db.withTransaction { repeat(51) { i -> repo.log(id, "note", "entry $i", at = 1_000L + i) } }
        val first = repo.logsPage(id, null)
        assertEquals(50, first.size)
        val rest = repo.logsPage(id, first.last())
        assertEquals(1, rest.size)
        assertEquals(51, repo.logCount(id))
    }

    @Test fun corruptAndMissingRowsAreDifferentAnswersAndCorruptRowsSurviveUntilConfirmed() = runBlocking {
        val good = repo.add("Thandi")
        val bad = db.people().insertPerson(PersonRow(sealed = "v1:not really ciphertext", createdAt = 1, updatedAt = 1))
        val read = repo.load()
        assertEquals(listOf(good), read.people.map { it.id })
        assertEquals(listOf(bad), read.corruptIds)
        assertTrue(repo.personLookup(good) is PersonLookup.Found)
        assertEquals(PersonLookup.Missing, repo.personLookup(9_999))
        assertEquals(PersonLookup.Corrupt(bad), repo.personLookup(bad))

        // Deleting with the wrong id set deletes nothing; the exact unreadable row goes only when named.
        assertEquals(0, repo.deleteCorrupt(listOf(good)))
        assertNotNull(db.people().person(bad))
        assertEquals(1, repo.deleteCorrupt(listOf(bad)))
        assertNull(db.people().person(bad))
        assertNotNull(db.people().person(good))
    }

    @Test fun contactImportIsNamesOnlyCappedAtFiveHundredAndReportsFailure() = runBlocking {
        assertTrue(ContactsImport.into(ctx, repo) is ContactsImportResult.Denied)
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.READ_CONTACTS)

        val names = (1..600).map { "Contact $it" }
        val result = ContactsImport.into(ctx, repo) { names }
        assertEquals(ContactsImportResult.Added(500), result)
        val people = repo.load().people
        assertEquals(500, people.size)
        assertTrue("names only: no contact value was invented", people.all { it.phone == null && it.email == null })

        val failed = ContactsImport.into(ctx, repo) { throw IllegalStateException("provider down") }
        assertEquals(ContactsImportResult.Failed, failed)
    }
}
