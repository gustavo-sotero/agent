package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.people.PeopleRepository
import com.past9.phoneaos.people.PersonCipher
import com.past9.phoneaos.people.PersonKey
import com.past9.phoneaos.tools.GiftRemoveTool
import com.past9.phoneaos.tools.GiftUpdateTool
import com.past9.phoneaos.tools.PersonDateRemoveTool
import com.past9.phoneaos.tools.PersonDateUpdateTool
import com.past9.phoneaos.tools.PersonDeleteTool
import com.past9.phoneaos.tools.PersonFavoriteTool
import com.past9.phoneaos.tools.PersonGetTool
import com.past9.phoneaos.tools.PersonLogDeleteTool
import com.past9.phoneaos.tools.PersonUpdateTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import javax.crypto.spec.SecretKeySpec

/** Every people screen write the agent can do; repository calls are the same ones the screen makes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeopleWriteToolsTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var repo: PeopleRepository
    private var changes = 0

    private class TestKey(seed: Byte = 7) : PersonKey {
        private val key = SecretKeySpec(ByteArray(32) { (it * seed + 3).toByte() }, "AES")
        override fun key() = key
    }

    private fun toolCtx(answer: String? = null, asked: MutableList<String>? = null) = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? {
            asked?.add(question)
            return answer
        }
        override suspend fun notify(title: String, body: String) {}
    }
    private val plain = toolCtx()
    private val onChange: suspend () -> Unit = { changes++ }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        repo = PeopleRepository(db.people(), PersonCipher(TestKey()))
        changes = 0
    }

    @Test fun repositoryUpdatesKeepKeysAndRefuseMissingOnes() = runBlocking {
        val id = repo.add("Thandi")
        val dateKey = repo.addDate(id, "Birthday", LocalDate.of(1990, 4, 12), true, 3)!!
        val giftKey = repo.addGift(id, "Book", "Birthday")!!

        val d = repo.updateDate(id, dateKey, label = "Anniversary", date = LocalDate.of(1991, 5, 1), yearly = false, daysBefore = 99)!!
        assertEquals(dateKey, d.key)
        assertEquals("Anniversary", d.label)
        assertEquals(LocalDate.of(1991, 5, 1), d.date)
        assertFalse(d.yearly)
        assertEquals(60, d.daysBefore)
        assertNull(repo.updateDate(id, "nope", label = "x"))

        val g = repo.updateGift(id, giftKey, text = "New book", occasion = "Christmas", given = true)!!
        assertEquals(giftKey, g.key)
        assertEquals("New book", g.text)
        assertEquals("Christmas", g.occasion)
        assertTrue(g.given)
        assertNull(repo.updateGift(id, "nope", text = "x"))
        assertNull(repo.updateGift(id, giftKey, text = "  "))

        val again = repo.person(id)!!
        assertEquals(dateKey, again.dates.single().key)
        assertEquals(giftKey, again.gifts.single().key)
    }

    @Test fun personGetExposesDateGiftKeysAndLogIds() = runBlocking {
        val id = repo.add("Thandi")
        val dk = repo.addDate(id, "Birthday", LocalDate.of(1990, 4, 12), true, 3)!!
        val gk = repo.addGift(id, "Book", "Birthday")!!
        val log = repo.log(id, "call", "Catch up")
        val out = PersonGetTool(repo).run(JSONObject().put("person", "Thandi"), plain)
        assertTrue(out, out.contains("[$dk]"))
        assertTrue(out, out.contains("[$gk]"))
        assertTrue(out, out.contains("#$log"))
    }

    @Test fun personUpdateChangesPartialsAndReportsConflicts() = runBlocking {
        val id = repo.add("Thandi")
        repo.add("Sipho")
        val tool = PersonUpdateTool(repo, onChange)

        assertEquals("Updated Thandi Nkosi (#$id).",
            tool.run(JSONObject().put("person", "Thandi").put("name", "Thandi Nkosi").put("note", "Cousin"), plain))
        assertEquals("Cousin", repo.person(id)!!.note)
        assertTrue(changes >= 1)

        assertEquals("Updated Thandi Nkosi (#$id).",
            tool.run(JSONObject().put("person_id", id).put("phone", "+27 82 555 1234").put("email", "t@example.com").put("favorite", true), plain))
        val p = repo.person(id)!!
        assertEquals("+27 82 555 1234", p.phone)
        assertEquals("t@example.com", p.email)
        assertTrue(p.favorite)

        val dup = JSONObject(tool.run(JSONObject().put("person", "Thandi").put("name", "Sipho"), plain))
        assertEquals("name already used", dup.getString("error"))
        assertEquals("Sipho", dup.getJSONArray("candidates").getJSONObject(0).getString("name"))
        assertEquals("Sipho", repo.person(repo.people().first { it.name == "Sipho" }.id)!!.name)

        val badEmail = JSONObject(tool.run(JSONObject().put("person", "Thandi").put("email", "not-an-email"), plain))
        assertEquals("invalid email", badEmail.getString("error"))
        val badPhone = JSONObject(tool.run(JSONObject().put("person", "Thandi").put("phone", "abc"), plain))
        assertEquals("invalid phone", badPhone.getString("error"))
        assertEquals("a person needs a name", JSONObject(tool.run(JSONObject().put("person", "Thandi").put("name", "  "), plain)).getString("error"))
        val nothing = JSONObject(tool.run(JSONObject().put("person", "Thandi"), plain))
        assertEquals("nothing to update", nothing.getString("error"))

        val missing = JSONObject(tool.run(JSONObject().put("person", "Nobody").put("note", "x"), plain))
        assertEquals("no person called Nobody", missing.getString("error"))
        assertTrue("name candidates are offered", missing.getJSONArray("candidates").length() > 0)
        val missingId = JSONObject(tool.run(JSONObject().put("person_id", 99999).put("note", "x"), plain))
        assertEquals("no person with id 99999", missingId.getString("error"))
        assertTrue("id candidates are offered so the model can retry", missingId.getJSONArray("candidates").length() > 0)
        assertEquals("Thandi Nkosi", missingId.getJSONArray("candidates").getJSONObject(0).getString("name"))
    }

    @Test fun favoriteAndDeleteSplitApproval() = runBlocking {
        val id = repo.add("Thandi")
        repo.log(id, "call", "Hello")
        val fav = PersonFavoriteTool(repo)
        assertEquals("Marked Thandi as favorite.", fav.run(JSONObject().put("person", "Thandi").put("on", true), plain))
        assertTrue(repo.person(id)!!.favorite)
        assertEquals("Removed favorite from Thandi.", fav.run(JSONObject().put("person_id", id).put("on", false), plain))
        assertFalse(repo.person(id)!!.favorite)
        assertTrue(JSONObject(fav.run(JSONObject().put("person", "Thandi"), plain)).has("error"))

        val del = PersonDeleteTool(repo, onChange)
        val asked = mutableListOf<String>()
        assertEquals("approval_required: no interactive answer in a background run.", del.run(JSONObject().put("person", "Thandi"), toolCtx(null, asked)))
        assertEquals("policy_denied: the user declined.", del.run(JSONObject().put("person", "Thandi"), toolCtx("Decline")))
        assertNotNull(repo.person(id))
        assertTrue(asked.single().contains("Delete Thandi (#$id)?"))
        assertEquals("Deleted Thandi (#$id).", del.run(JSONObject().put("person", "Thandi"), toolCtx("Approve")))
        assertNull(repo.person(id))
        assertTrue("logs go with the person", repo.logs(id).isEmpty())
        assertTrue(changes >= 1)
    }

    @Test fun dateUpdateAndRemoveRunDirectlyAndReschedule() = runBlocking {
        val id = repo.add("Thandi")
        val key = repo.addDate(id, "Birthday", LocalDate.of(1990, 4, 12), true, 3)!!
        val update = PersonDateUpdateTool(repo, onChange)
        val remove = PersonDateRemoveTool(repo, onChange)

        val out = update.run(JSONObject().put("person", "Thandi").put("key", key).put("date", "1992-06-01").put("yearly", false), plain)
        assertTrue(out, out.contains("Updated Birthday for Thandi"))
        assertTrue(out, out.contains("1 Jun 1992"))
        assertTrue(out, out.contains("reminder 3 days before"))
        assertEquals(LocalDate.of(1992, 6, 1), repo.person(id)!!.dates.single().date)
        assertEquals(1, changes)

        val blankLabel = update.run(JSONObject().put("person", "Thandi").put("key", key).put("label", "   "), plain)
        assertTrue(blankLabel, blankLabel.contains("Updated Date for Thandi"))
        assertEquals("Date", repo.person(id)!!.dates.single().label)
        assertTrue(JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", key).put("date", "nope"), plain)).has("error"))
        assertTrue(JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", key).put("days_before", 61), plain)).has("error"))
        assertTrue(JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", key), plain)).has("error"))
        val unknown = JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", "dZZZ").put("label", "x"), plain))
        assertEquals("no date with key dZZZ", unknown.getString("error"))
        assertEquals(key, unknown.getJSONArray("candidates").getJSONObject(0).getString("key"))

        assertEquals("Removed Date from Thandi.", remove.run(JSONObject().put("person", "Thandi").put("key", key), plain))
        assertTrue(repo.person(id)!!.dates.isEmpty())
        assertEquals(3, changes)
        assertTrue(JSONObject(remove.run(JSONObject().put("person", "Thandi").put("key", key), plain)).has("error"))
    }

    @Test fun giftUpdateAndRemoveRunDirectly() = runBlocking {
        val id = repo.add("Thandi")
        val key = repo.addGift(id, "Book", "")!!
        val update = GiftUpdateTool(repo)
        val remove = GiftRemoveTool(repo)

        assertEquals("Updated gift for Thandi.", update.run(JSONObject().put("person", "Thandi").put("key", key).put("occasion", "Birthday").put("given", true), plain))
        val g = repo.person(id)!!.gifts.single()
        assertEquals("Birthday", g.occasion)
        assertTrue(g.given)
        assertTrue(JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", key).put("text", " "), plain)).has("error"))
        val unknown = JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", "gZZZ").put("text", "x"), plain))
        assertEquals("no gift with key gZZZ", unknown.getString("error"))
        assertEquals(key, unknown.getJSONArray("candidates").getJSONObject(0).getString("key"))
        assertTrue(JSONObject(update.run(JSONObject().put("person", "Thandi").put("key", key), plain)).has("error"))

        assertEquals("Removed gift from Thandi.", remove.run(JSONObject().put("person", "Thandi").put("key", key), plain))
        assertTrue(repo.person(id)!!.gifts.isEmpty())
        assertTrue(JSONObject(remove.run(JSONObject().put("person", "Thandi").put("key", key), plain)).has("error"))
    }

    @Test fun logDeleteAsksFirstAndChecksOwnership() = runBlocking {
        val thandi = repo.add("Thandi")
        val sipho = repo.add("Sipho")
        val log = repo.log(thandi, "call", "Hello")
        val otherLog = repo.log(sipho, "call", "Hi")
        val tool = PersonLogDeleteTool(repo)

        val missing = JSONObject(tool.run(JSONObject().put("person", "Thandi").put("log_id", otherLog), plain))
        assertTrue(missing.getString("error").contains("no log #$otherLog"))
        assertEquals(log, missing.getJSONArray("candidates").getJSONObject(0).getLong("id"))
        assertEquals("approval_required: no interactive answer in a background run.", tool.run(JSONObject().put("person", "Thandi").put("log_id", log), plain))
        assertEquals("policy_denied: the user declined.", tool.run(JSONObject().put("person", "Thandi").put("log_id", log), toolCtx("Decline")))
        assertEquals(1, repo.logs(thandi).size)
        assertEquals("Deleted log #$log from Thandi.", tool.run(JSONObject().put("person", "Thandi").put("log_id", log), toolCtx("Approve")))
        assertTrue(repo.logs(thandi).isEmpty())
        assertEquals(1, repo.logs(sipho).size)
    }
}
