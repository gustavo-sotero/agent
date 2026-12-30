package com.past9.phoneaos.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject

/** One row in the chat the user sees. `kind` decides how it renders. */
@Entity(tableName = "chat_items")
data class ChatItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** user | agent | activity | helper | question | notice | branch */
    val kind: String,
    val text: String,
    /** Free JSON: tool name, status, options, chosen answer... */
    val meta: String = "{}",
    val createdAt: Long = System.currentTimeMillis(),
)

/** One provider-neutral message of the model's own transcript (JSON of agent.Msg). */
@Entity(tableName = "turns")
data class TurnRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thread: String = "main",
    val json: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** The chat row this model row belongs to, 0 for rows written before schema 10 or by a quiet run. */
    val chatId: Long = 0,
)

@Entity(tableName = "memories", indices = [Index("site")])
data class MemoryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    /** fact | preference | person | decision | how-to | event */
    val kind: String = "fact",
    val topics: String = "",
    val pinned: Boolean = false,
    /** agent | user | import (MemoryTransfer writes "import"); anything else is shown as Unknown, never guessed. */
    val source: String = "agent",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Part of the small always-injected <agent_memories> block (capped 8 KB). */
    @ColumnInfo(defaultValue = "0") val essential: Boolean = false,
    /** Normalized host+parent domain for a site fact; null for ordinary memories. */
    val site: String? = null,
    /** Optimistic concurrency check; bumped on every update. */
    @ColumnInfo(defaultValue = "0") val revision: Int = 0,
    /** Owned by the user: agent tools may not modify or delete it. */
    @ColumnInfo(name = "user_controlled", defaultValue = "0") val userControlled: Boolean = false,
)

@Entity(tableName = "goals")
data class GoalRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val why: String = "",
    /** open | achieved | dropped */
    val status: String = "open",
    val createdAt: Long = System.currentTimeMillis(),
)

/** The ring length a task starts with: 3.5 s, the delivered default (see [com.past9.phoneaos.triggers.ReminderDnd]). */
const val DEFAULT_RING_MS: Int = 3_500

@Entity(tableName = "tasks")
data class TaskRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goalId: Long? = null,
    val title: String,
    val notes: String = "",
    /** todo | doing | done | blocked */
    val status: String = "todo",
    val dueAt: Long? = null,
    /** user = on the person's to-do list; agent = the agent's own working steps. */
    val owner: String = "user",
    /** Why it is blocked and what would unblock it. */
    val blocker: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Passes the app's quiet hours only in Let urgent through mode; an insistent urgent reminder can break Do Not Disturb with access and the Total silence answer on. */
    val urgent: Boolean = false,
    /** gentle | normal | insistent | none */
    val reminder: String = "normal",
    /** default | soft | alarm; null keeps the intensity's own sound. */
    val reminderSound: String? = null,
    /** Minutes between attempts; null keeps the intensity's default. */
    val reminderRepeatMin: Int? = null,
    /** Attempts before it stops; null keeps the intensity's default. */
    val reminderMaxTries: Int? = null,
    /** How long one ring plays, in milliseconds. Clamped to 1..120000 where a ring is started. */
    val reminderRingMs: Int = DEFAULT_RING_MS,
    /** Minutes the task should take; null = unknown. */
    val estimateMin: Int? = null,
    /** easy | medium | hard */
    val difficulty: String? = null,
    /** Short text of the task that must come first; empty = none. */
    val prereq: String = "",
    /** Position inside a goal. Quoted as `` `order` `` in hand-written SQL (SQLite keyword). */
    val order: Int = 0,
    /** high | normal | low */
    val priority: String = "normal",
    /** Epoch millis of the day-plan block start; null = unscheduled. */
    val scheduledAt: Long? = null,
    /** none | daily | every:N | monthly:D | weekdays (see [com.past9.phoneaos.tasks.RepeatRule]). */
    val repeatRule: String = "none",
    /** UUID shared by every occurrence of one repeating task; blank when it does not repeat. */
    val seriesId: String = "",
    /** you | agent | routine | capture | geofence | inbox; blank = not recorded (an older row). */
    val source: String = "",
    /** Opaque origin detail: a place id, an inbox item id, ... Blank when there is none. */
    val sourceRef: String = "",
)

/**
 * One open reminder's escalation, so the attempt sequence survives reboot and app update. A task or a
 * routine has at most one reminder, so its id is the key (see [com.past9.phoneaos.triggers.Reminders.routineKey]
 * for the routine key space); the row is deleted when the thing closes, is snoozed or is turned off.
 */
@Entity(tableName = "reminder_state")
data class ReminderStateRow(
    @PrimaryKey val taskId: Long,
    /** The due time this escalation belongs to; a moved deadline starts a new occurrence. */
    val dueAt: Long,
    /** escalation | checkin */
    val phase: String = "escalation",
    val tries: Int = 0,
    /** The one armed attempt; null = nothing armed. */
    val nextAt: Long? = null,
    /** pending | acked | started | done | exhausted */
    val ack: String = "pending",
    val lastFiredAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
    /** What a routine's run reported, so a later attempt can repeat it after a restart. Empty for tasks. */
    val body: String = "",
)

/** A workflow: WHEN (a time or an event) + WHAT (a prompt the agent runs). */
@Entity(tableName = "triggers")
data class TriggerRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** at | daily | interval | email | notification */
    val kind: String,
    /** at: ISO time; daily: "HH:mm"; interval: minutes; email: gmail search query; notification: "pkg|keyword" */
    val spec: String,
    val prompt: String,
    val enabled: Boolean = true,
    val lastRunAt: Long? = null,
    val lastResult: String = "",
    /** event triggers remember what they already saw (e.g. newest Gmail message id) */
    val cursor: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    /** The alert this routine fires when it runs: gentle | normal | insistent | none. `none` = a plain notification. */
    val reminder: String = "none",
    /** default | soft | alarm; null keeps the intensity's own sound. */
    val reminderSound: String? = null,
    /** Minutes between attempts; null keeps the intensity's default. */
    val reminderRepeatMin: Int? = null,
    /** Attempts before it stops; null keeps the intensity's default. */
    val reminderMaxTries: Int? = null,
    /** How long one ring plays, in milliseconds. Clamped to 1..120000 where a ring is started. */
    val reminderRingMs: Int = DEFAULT_RING_MS,
    /** Passes the app's quiet hours only in Let urgent through mode; an insistent urgent reminder can break Do Not Disturb with access and the Total silence answer on. */
    val urgent: Boolean = false,
    /** Optional pre-check script: last stdout JSON {"wakeAgent":false} skips the model run silently. */
    val predicate: String = "",
    /** P2.6 routine flow: JSON array of 2+ steps ({prompt|routineId}); empty = the single prompt run. */
    val flowJson: String = "",
    /** Where this routine runs when a personal server is linked: phone (default), server, or auto. */
    val location: String = "phone",
)

/** A phone notification from an app the user allowed the agent to read. */
@Entity(tableName = "notifications")
data class NotificationRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val postedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "habits")
data class HabitRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val icon: String = "",
    /** daily | weekly | times_per_week */
    val frequency: String,
    /** "1,3,5" ISO-8601 (Mon = 1), weekly only */
    val daysOfWeek: String = "",
    /** times_per_week only */
    val perWeek: Int = 0,
    val preferredTime: String = "08:00",
    /** Window start when [windowEnd] is set; "" when there is no window. */
    val windowEnd: String = "",
    /** 0 = one reminder; 15..720 = a slot every N minutes inside the window. */
    val everyMin: Int = 0,
    /** 1 = done/not done (today's behaviour); 8 = eight glasses. */
    val dailyTarget: Int = 1,
    /** "glasses", "pages"; "" = no unit. */
    val unit: String = "",
    /** 0 = derive from the window, never above 96. */
    val maxPerDay: Int = 0,
    /** gentle | normal | insistent | none */
    val reminderIntensity: String = "normal",
    /** Insistent only: the alert breaks through Do Not Disturb and quiet hours. */
    val urgent: Boolean = false,
    val active: Boolean = true,
    val createdAt: Long,
    val archivedAt: Long? = null,
)

/** One check-in per habit per local day; the unique index makes the upsert replace. */
@Entity(tableName = "habit_checkins", indices = [Index(value = ["habitId", "date"], unique = true)])
data class HabitCheckinRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val habitId: Long,
    /** YYYY-MM-DD, local */
    val date: String,
    /** done | partial | paused | not_applicable */
    val state: String,
    /** The truth for dailyTarget > 1; done/partial are presentation. */
    val count: Int = 0,
    val note: String = "",
    val at: Long,
)

@Entity(tableName = "focus_sessions")
data class FocusSessionRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val taskId: Long? = null,
    val plannedMin: Int,
    val startedAt: Long,
    val endedAt: Long? = null,
    /** running | paused | done | abandoned */
    val state: String,
    /** When the current pause began; null = not paused. */
    val pausedAt: Long? = null,
    val completedMin: Int = 0,
    /** advanced | stuck | partial */
    val outcome: String? = null,
    val note: String = "",
)

/** The applied plan of one local day; the unique date means applying twice replaces. */
@Entity(tableName = "day_plans", indices = [Index(value = ["date"], unique = true)])
data class DayPlanRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** YYYY-MM-DD, local */
    val date: String,
    /** The applied blocks. */
    val json: String,
    val version: Int = 1,
    val createdAt: Long,
)

@Entity(
    tableName = "inbox_items",
    indices = [Index(value = ["source", "sourceRef"], unique = true), Index(value = ["state", "receivedAt"])],
)
data class InboxItemRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** notification | email */
    val source: String,
    val sourceRef: String,
    val app: String = "",
    val title: String,
    val body: String = "",
    val receivedAt: Long,
    val priority: String = "normal",
    /** new | seen | actioned | dismissed | snoozed */
    val state: String = "new",
    /** 0 = the model has not classified it; set with priority/why so a run never reprocesses it. */
    val triagedAt: Long = 0,
    val taskId: Long? = null,
    val snoozedUntil: Long? = null,
    val why: String = "",
    val createdAt: Long,
)

@Entity(tableName = "places")
data class PlaceRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val lat: Double,
    val lng: Double,
    val radiusM: Int = 150,
    /** home | work | custom */
    val kind: String = "custom",
    val address: String = "",
    val createdAt: Long,
)

@Entity(tableName = "geofence_triggers", indices = [Index(value = ["placeId"])])
data class GeofenceTriggerRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val placeId: Long,
    /** enter | exit */
    val event: String,
    /** remind | task | wake */
    val action: String = "remind",
    val text: String,
    val taskId: Long? = null,
    val enabled: Boolean = true,
    val lastFiredAt: Long = 0,
    /** YYYY-MM-DD of the last `task` action: one task per trigger per day. */
    val lastTaskDay: String = "",
    val cooldownMin: Int = 30,
)

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notifications ORDER BY postedAt DESC LIMIT :limit") fun recent(limit: Int = 200): Flow<List<NotificationRow>>
    @Query("SELECT * FROM notifications WHERE id = :id") suspend fun byId(id: Long): NotificationRow?
    @Query("SELECT * FROM notifications WHERE app = :app ORDER BY postedAt DESC LIMIT 1") suspend fun latestByLabel(app: String): NotificationRow?
    @Query("SELECT * FROM notifications WHERE postedAt > :since ORDER BY postedAt DESC LIMIT :limit") suspend fun since(since: Long, limit: Int = 300): List<NotificationRow>
    @Insert suspend fun insert(n: NotificationRow): Long
    @Query("DELETE FROM notifications WHERE postedAt < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM notifications WHERE pkg = :pkg") suspend fun forget(pkg: String)
    @Query("SELECT COUNT(*) FROM notifications WHERE pkg = :pkg AND title = :title AND text = :text AND postedAt > :since") suspend fun dupes(pkg: String, title: String, text: String, since: Long): Int
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_items ORDER BY id") fun all(): Flow<List<ChatItem>>
    /** Every row, once, for the undo snapshot: a clear followed by a restore puts the same ids back. */
    @Query("SELECT * FROM chat_items ORDER BY id") suspend fun items(): List<ChatItem>
    @Insert suspend fun insert(item: ChatItem): Long
    @Update suspend fun update(item: ChatItem)
    @Query("SELECT * FROM chat_items WHERE id = :id") suspend fun get(id: Long): ChatItem?
    /** The newest user message whose meta matches [like] (an instant-send take's message, found by its recording id). */
    @Query("SELECT * FROM chat_items WHERE kind = 'user' AND meta LIKE :like ORDER BY id DESC LIMIT 1") suspend fun byMeta(like: String): ChatItem?
    @Query("SELECT * FROM chat_items WHERE kind = 'notification' ORDER BY id DESC LIMIT 500") suspend fun notificationCards(): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'notification' AND meta LIKE :like ORDER BY id DESC LIMIT 1") suspend fun notificationByKey(like: String): ChatItem?
    @Query("SELECT id FROM chat_items WHERE kind = 'notification' AND meta LIKE '%\"local\":true%'") suspend fun localNotificationIds(): List<Long>
    @Query("SELECT * FROM chat_items WHERE kind = 'user' ORDER BY id DESC LIMIT 1") suspend fun latestUserItem(): ChatItem?
    @Query("SELECT * FROM chat_items WHERE id <= :anchor ORDER BY id DESC LIMIT :limit") suspend fun rowsUpTo(anchor: Long, limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE id > :anchor ORDER BY id ASC LIMIT :limit") suspend fun rowsAfter(anchor: Long, limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'notification' AND meta LIKE '%\"type\":\"morning\"%' ORDER BY id DESC LIMIT 1") suspend fun latestMorningCard(): ChatItem?
    @Query("SELECT * FROM chat_items WHERE kind = 'notification' AND createdAt >= :since ORDER BY id DESC LIMIT :limit") suspend fun notificationCardsSince(since: Long, limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'notice' AND meta LIKE '%\"type\":\"compact_marker\"%' ORDER BY id DESC LIMIT 1") suspend fun latestCompactionMarker(): ChatItem?
    @Query("""SELECT COUNT(*) FROM chat_items WHERE id > :afterId AND kind IN ('user','agent','report','voice_note','voice','media')
        AND meta NOT LIKE '%"quiet":true%' AND meta NOT LIKE '%"helper"%'""") suspend fun visibleMessageCountAfter(afterId: Long): Int
    @Query("SELECT COUNT(*) FROM turns WHERE thread = :thread") suspend fun turnCount(thread: String): Int
    @Query("DELETE FROM chat_items") suspend fun clear()
    @Query("DELETE FROM chat_items WHERE id = :id") suspend fun delete(id: Long)
    /** How many messages the user sent at or after [since] (a share waits for its message to be stored). */
    @Query("SELECT COUNT(*) FROM chat_items WHERE kind = 'user' AND createdAt >= :since") suspend fun userSince(since: Long): Int
    /** The last few lines of the conversation, without loading the whole chat. */
    @Query("SELECT * FROM chat_items WHERE kind IN ('user', 'agent') ORDER BY id DESC LIMIT :limit") suspend fun recentTalk(limit: Int): List<ChatItem>
    @Query("SELECT COUNT(*) FROM chat_items WHERE kind = 'helper' AND (meta LIKE '%\"state\":\"working\"%' OR meta LIKE '%\"state\":\"interrupted\"%')") suspend fun workingHelpers(): Int
    /** The helper rows that still say working, so the phone can write back the ones whose computer went away (HelperLive). */
    @Query("SELECT * FROM chat_items WHERE kind = 'helper' AND meta LIKE '%\"state\":\"working\"%'") suspend fun workingHelperRows(): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'question' AND createdAt >= :since ORDER BY id DESC LIMIT 30") suspend fun questionsSince(since: Long): List<ChatItem>

    /**
     * The newest [limit] ordinary rows plus everything a feature must not lose: pending/answered
     * questions and approvals, unmerged branches, working helpers and Answered-for-you history.
     */
    @Query("""
        SELECT * FROM chat_items WHERE id IN (
            SELECT id FROM chat_items ORDER BY id DESC LIMIT :limit
        ) OR kind IN ('question','approval')
          OR (kind = 'branch' AND meta NOT LIKE '%"merged":true%')
          OR (kind = 'helper' AND meta LIKE '%"state":"working"%')
          OR meta LIKE '%"autoAnswer"%'
        ORDER BY id
    """)
    fun chatWindow(limit: Int): Flow<List<ChatItem>>

    /** Ordinary rows older than the recent window; protected rows are excluded so the button disappears. */
    @Query("""
        SELECT COUNT(*) FROM chat_items
        WHERE id < COALESCE((SELECT MIN(id) FROM (SELECT id FROM chat_items ORDER BY id DESC LIMIT :limit)), 0)
          AND kind NOT IN ('question','approval')
          AND NOT (kind = 'branch' AND meta NOT LIKE '%"merged":true%')
          AND NOT (kind = 'helper' AND meta LIKE '%"state":"working"%')
          AND meta NOT LIKE '%"autoAnswer"%'
    """)
    fun olderCount(limit: Int): Flow<Int>

    /**
     * Every stored message that matches [term]. This is the search's second step (plan step 25): the first pass only
     * reads the loaded slice, and a partial search must say so instead of answering "no match" for the whole chat.
     * The limit keeps the newest matches (a chat is read from the bottom), then the rows come back in the order the
     * chat draws them; [limit] + 1 is how a caller learns there are more.
     */
    @Query("""
        SELECT * FROM (
            SELECT * FROM chat_items
            WHERE kind IN ('user','agent','report') AND text LIKE '%' || :term || '%' ESCAPE '\'
            ORDER BY id DESC LIMIT :limit
        ) ORDER BY id
    """)
    suspend fun search(term: String, limit: Int = 50): List<ChatItem>

    @Query("SELECT * FROM (SELECT * FROM chat_items ORDER BY id DESC LIMIT :limit) ORDER BY id") suspend fun recentItems(limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'branch' ORDER BY id") suspend fun branches(): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'helper' ORDER BY id DESC LIMIT :limit") suspend fun recentHelpers(limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE kind = 'activity' AND meta LIKE :like ORDER BY id DESC LIMIT :limit") suspend fun activityFor(like: String, limit: Int): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE id > :after AND id < :before ORDER BY id") suspend fun itemsBetween(after: Long, before: Long): List<ChatItem>
    @Query("SELECT * FROM chat_items WHERE meta LIKE :like ORDER BY id LIMIT :limit") suspend fun withMetaLike(like: String, limit: Int = 2000): List<ChatItem>
    /** Helpers left working/interrupted by a restart, without loading the whole conversation. */
    @Query("SELECT * FROM chat_items WHERE kind = 'helper' AND (meta LIKE '%\"state\":\"working\"%' OR meta LIKE '%\"state\":\"interrupted\"%') ORDER BY id") suspend fun resumableHelpers(): List<ChatItem>

    @Query("""
        DELETE FROM chat_items WHERE createdAt < :before
          AND kind NOT IN ('question','approval')
          AND NOT (kind = 'branch' AND meta NOT LIKE '%"merged":true%')
          AND NOT (kind = 'helper' AND (meta LIKE '%"state":"working"%' OR meta LIKE '%"state":"interrupted"%'))
          AND meta NOT LIKE '%"autoAnswer"%'
    """)
    suspend fun pruneItems(before: Long): Int

    @Query("""
        DELETE FROM turns WHERE createdAt < :before
          AND (thread NOT LIKE 'branch-%' OR thread IN (SELECT 'branch-' || id FROM chat_items WHERE kind = 'branch' AND meta LIKE '%"merged":true%'))
    """)
    suspend fun pruneTurns(before: Long): Int

    /** Every thread's turns, branches included: the clear wipes all of them, so the undo keeps all of them. */
    @Query("SELECT * FROM turns ORDER BY id") suspend fun turns(): List<TurnRow>
    @Query("SELECT * FROM turns WHERE thread = :thread ORDER BY id DESC LIMIT :limit") suspend fun recentTurns(thread: String, limit: Int): List<TurnRow>
    @Insert suspend fun insertTurn(t: TurnRow): Long
    @Query("SELECT * FROM turns WHERE chatId = :chatId ORDER BY id") suspend fun turnsOf(chatId: Long): List<TurnRow>
    @Query("DELETE FROM turns WHERE id = :id") suspend fun deleteTurn(id: Long)
    @Query("SELECT * FROM chat_items WHERE id > :id AND kind = 'user' ORDER BY id LIMIT 1") suspend fun nextUserAfter(id: Long): ChatItem?
    @Query("DELETE FROM chat_items WHERE id > :after AND id < :before AND kind <> 'branch'") suspend fun deleteAnswersBetween(after: Long, before: Long): Int

    /** Every "You chose: …" line ever left: read whole and filtered here, so no JSON function is needed in SQL. */
    @Query("SELECT * FROM chat_items WHERE kind = 'choice'") suspend fun choices(): List<ChatItem>

    /** The lines reporting a turn: `meta.of` names the item they belong to, whichever id the line itself landed on. */
    suspend fun choicesOf(after: Long, before: Long): List<ChatItem> =
        choices().filter { item -> val of = ofChoice(item); of > after && of < before }

    /** The one line a tap left, if it left one: a retry after a failed turn must not add a second. */
    suspend fun choiceOf(itemId: Long, key: String): ChatItem? =
        choices().firstOrNull { item -> ofChoice(item) == itemId && keyOfChoice(item) == key }

    private fun ofChoice(item: ChatItem): Long = runCatching { JSONObject(item.meta).optLong("of") }.getOrDefault(0L)
    private fun keyOfChoice(item: ChatItem): String = runCatching { JSONObject(item.meta).optString("key") }.getOrDefault("")

    @Query("DELETE FROM turns WHERE thread = :thread") suspend fun clearTurns(thread: String)
    @Query("DELETE FROM turns WHERE thread LIKE 'branch-%'") suspend fun clearBranchTurns()
    /** A new conversation clears every thread, helpers included: their turns carry ids the undo puts back. */
    @Query("DELETE FROM turns") suspend fun clearAllTurns()
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY pinned DESC, updatedAt DESC") fun all(): Flow<List<MemoryRow>>
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC") suspend fun list(): List<MemoryRow>
    @Query("SELECT * FROM memories WHERE pinned = 1 ORDER BY updatedAt DESC") suspend fun pinned(): List<MemoryRow>
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun get(id: Long): MemoryRow?
    @Query("SELECT * FROM memories WHERE lower(title) = lower(:title) LIMIT 1") suspend fun byTitle(title: String): MemoryRow?
    @Insert suspend fun insert(m: MemoryRow): Long
    @Update suspend fun update(m: MemoryRow)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM memories WHERE essential = 1 ORDER BY updatedAt DESC, id") suspend fun essential(): List<MemoryRow>
    @Query("SELECT * FROM memories WHERE site = :site ORDER BY updatedAt DESC LIMIT :limit") suspend fun bySite(site: String, limit: Int = 5): List<MemoryRow>

    /** The whole table's size, for the Memory header and Profile totals: never the rows themselves. */
    @Query("SELECT COUNT(*) FROM memories") fun countFlow(): Flow<Int>
    @Query("SELECT COUNT(*) FROM memories") suspend fun count(): Int
    /** Profile stats: exact memory count touched at or after [from] (0 = all time). */
    @Query("SELECT COUNT(*) FROM memories WHERE updatedAt >= :from") suspend fun countUpdatedSince(from: Long): Int

    /**
     * One filtered keyset page. Order is pinned, then newest, then id, and the cursor carries all three so a page
     * never repeats or skips a row while other rows change. Nothing user-written is concatenated into this SQL.
     */
    @Query(
        "SELECT * FROM memories WHERE (:kind IS NULL OR kind = :kind) " +
            "AND (:unsorted = 0 OR (',' || lower(replace(topics, ' ', '')) || ',') LIKE '%,unsorted,%') " +
            "AND (:afterId = 0 OR pinned < :afterPinned OR (pinned = :afterPinned AND (updatedAt < :afterUpdated OR (updatedAt = :afterUpdated AND id < :afterId)))) " +
            "ORDER BY pinned DESC, updatedAt DESC, id DESC LIMIT :limit"
    )
    suspend fun pageFiltered(kind: String?, unsorted: Int, afterId: Long, afterPinned: Int, afterUpdated: Long, limit: Int): List<MemoryRow>

    @Query(
        "SELECT COUNT(*) FROM memories WHERE (:kind IS NULL OR kind = :kind) " +
            "AND (:unsorted = 0 OR (',' || lower(replace(topics, ' ', '')) || ',') LIKE '%,unsorted,%')"
    )
    suspend fun countFiltered(kind: String?, unsorted: Int): Int

    /** Exact-title matches, in id order: the app UI's duplicate-title authority (no unique index exists). */
    @Query("SELECT * FROM memories WHERE lower(title) = lower(:title) ORDER BY id LIMIT :limit") suspend fun titleMatches(title: String, limit: Int): List<MemoryRow>

    /** Candidate backlinks by exact `[[title]]` / `[[title|...]]` text; the caller verifies them with linksIn. */
    @Query("SELECT * FROM memories WHERE id > :afterId AND id != :pageId AND (body LIKE :exact ESCAPE '\\' OR body LIKE :prefixed ESCAPE '\\') ORDER BY id LIMIT :limit")
    suspend fun backlinkCandidates(pageId: Long, afterId: Long, exact: String, prefixed: String, limit: Int): List<MemoryRow>

    /** A bounded batch read used by bulk delete/restore and the selection snapshot. */
    @Query("SELECT * FROM memories WHERE id IN (:ids) ORDER BY id") suspend fun byIds(ids: List<Long>): List<MemoryRow>
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM goals ORDER BY status = 'open' DESC, createdAt DESC") fun goals(): Flow<List<GoalRow>>
    @Query("SELECT * FROM tasks ORDER BY status = 'done', createdAt DESC") fun tasks(): Flow<List<TaskRow>>
    @Query("SELECT * FROM goals WHERE status = 'open'") suspend fun openGoals(): List<GoalRow>
    @Query("SELECT * FROM goals") suspend fun allGoalsOnce(): List<GoalRow>
    @Query("SELECT * FROM tasks WHERE status != 'done' ORDER BY createdAt") suspend fun openTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks ORDER BY createdAt") suspend fun allTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks") suspend fun allTasksOnce(): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE goalId = :goalId") suspend fun tasksFor(goalId: Long): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun task(id: Long): TaskRow?
    @Query("SELECT * FROM goals WHERE id = :id") suspend fun goal(id: Long): GoalRow?
    @Insert suspend fun insertGoal(g: GoalRow): Long
    @Insert suspend fun insertTask(t: TaskRow): Long
    @Update suspend fun updateGoal(g: GoalRow)
    @Update suspend fun updateTask(t: TaskRow)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: Long)

    /**
     * Finish one occurrence and create the next in one transaction, so a repeating task can never half-happen (a done
     * row with no next occurrence, or the reverse).
     */
    @Transaction
    suspend fun applyCompletion(done: TaskRow, next: TaskRow?) {
        updateTask(done)
        next?.let { insertTask(it) }
    }
    @Query("DELETE FROM goals WHERE id = :id") suspend fun deleteGoal(id: Long)
}

@Dao
interface ReminderStateDao {
    @Query("SELECT * FROM reminder_state") fun states(): Flow<List<ReminderStateRow>>
    @Query("SELECT * FROM reminder_state") suspend fun all(): List<ReminderStateRow>
    @Query("SELECT * FROM reminder_state WHERE taskId = :taskId") suspend fun state(taskId: Long): ReminderStateRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: ReminderStateRow)
    @Query("DELETE FROM reminder_state WHERE taskId = :taskId") suspend fun delete(taskId: Long)
    @Query("DELETE FROM reminder_state WHERE updatedAt < :before") suspend fun prune(before: Long)
}

@Dao
interface TriggerDao {
    @Query("SELECT * FROM triggers ORDER BY createdAt DESC") fun all(): Flow<List<TriggerRow>>
    @Query("SELECT * FROM triggers") suspend fun list(): List<TriggerRow>
    @Query("SELECT * FROM triggers WHERE id = :id") suspend fun get(id: Long): TriggerRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(t: TriggerRow): Long
    @Query("DELETE FROM triggers WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface HabitDao {
    @Query("SELECT * FROM habits ORDER BY createdAt") fun flow(): Flow<List<HabitRow>>
    @Query("SELECT * FROM habits ORDER BY createdAt") suspend fun all(): List<HabitRow>
    @Query("SELECT * FROM habits WHERE active = 1 ORDER BY createdAt") suspend fun active(): List<HabitRow>
    @Query("SELECT * FROM habits WHERE id = :id") suspend fun habit(id: Long): HabitRow?
    @Insert suspend fun insert(h: HabitRow): Long
    @Update suspend fun update(h: HabitRow)
    @Query("UPDATE habits SET active = 0, archivedAt = :at WHERE id = :id") suspend fun archive(id: Long, at: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertCheckin(c: HabitCheckinRow): Long
    @Query("DELETE FROM habit_checkins WHERE habitId = :habitId AND date = :date") suspend fun deleteCheckin(habitId: Long, date: String)
    @Query("SELECT * FROM habit_checkins WHERE habitId = :habitId AND date >= :from ORDER BY date") suspend fun checkins(habitId: Long, from: String): List<HabitCheckinRow>
    /** One window read for the whole screen, never a query per habit. */
    @Query("SELECT * FROM habit_checkins WHERE date >= :from ORDER BY habitId, date") suspend fun checkinsSince(from: String): List<HabitCheckinRow>
    /** The whole history for the screen, one subscription instead of a query per habit. */
    @Query("SELECT * FROM habit_checkins WHERE date >= :from ORDER BY habitId, date") fun checkinsFlow(from: String = ""): Flow<List<HabitCheckinRow>>
}

@Dao
interface FocusDao {
    @Query("SELECT * FROM focus_sessions WHERE state IN ('running', 'paused') ORDER BY startedAt DESC LIMIT 1") suspend fun running(): FocusSessionRow?
    @Query("SELECT * FROM focus_sessions WHERE id = :id") suspend fun session(id: Long): FocusSessionRow?
    @Insert suspend fun insert(s: FocusSessionRow): Long
    @Update suspend fun update(s: FocusSessionRow)
    @Query("SELECT * FROM focus_sessions WHERE startedAt >= :from AND startedAt < :to ORDER BY startedAt") suspend fun day(from: Long, to: Long): List<FocusSessionRow>
}

@Dao
interface PlanDao {
    @Query("SELECT * FROM day_plans WHERE date = :date") suspend fun plan(date: String): DayPlanRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(p: DayPlanRow): Long
    @Query("DELETE FROM day_plans WHERE date = :date") suspend fun deleteFor(date: String)
}

@Dao
interface InboxDao {
    @Query("SELECT * FROM inbox_items WHERE state = :state AND (:after = 0 OR id < :after) ORDER BY receivedAt DESC LIMIT :limit")
    suspend fun page(state: String, limit: Int, after: Long = 0): List<InboxItemRow>
    @Query("SELECT * FROM inbox_items WHERE state = 'new' ORDER BY receivedAt DESC LIMIT :limit") fun needsFlow(limit: Int = 3): Flow<List<InboxItemRow>>
    @Query("SELECT COUNT(*) FROM inbox_items WHERE state = 'new'") fun newCountFlow(): Flow<Int>
    @Query("SELECT * FROM inbox_items WHERE state = 'new' AND triagedAt = 0 ORDER BY receivedAt DESC LIMIT :limit") suspend fun untriaged(limit: Int): List<InboxItemRow>
    @Query("SELECT * FROM inbox_items ORDER BY receivedAt DESC LIMIT :limit") fun flow(limit: Int = 300): Flow<List<InboxItemRow>>
    @Query("SELECT * FROM inbox_items ORDER BY receivedAt DESC LIMIT :limit") suspend fun recent(limit: Int): List<InboxItemRow>
    @Query("SELECT * FROM inbox_items WHERE state = 'snoozed'") suspend fun snoozed(): List<InboxItemRow>
    @Query("SELECT COUNT(*) FROM inbox_items WHERE state = :state") suspend fun count(state: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: InboxItemRow): Long
    @Query("SELECT * FROM inbox_items WHERE source = :source AND sourceRef = :ref") suspend fun byRef(source: String, ref: String): InboxItemRow?
    @Query("SELECT * FROM inbox_items WHERE id = :id") suspend fun byId(id: Long): InboxItemRow?
    @Update suspend fun update(item: InboxItemRow)
    @Query("UPDATE inbox_items SET app = :name WHERE app = :old") suspend fun updateApp(old: String, name: String)
    @Query("DELETE FROM inbox_items WHERE receivedAt < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM inbox_items WHERE app = :app") suspend fun forget(app: String)
}

@Dao
interface PlaceDao {
    @Query("SELECT * FROM places ORDER BY createdAt") suspend fun places(): List<PlaceRow>
    @Query("SELECT * FROM places ORDER BY createdAt") fun placesFlow(): Flow<List<PlaceRow>>
    @Query("SELECT * FROM places WHERE id = :id") suspend fun place(id: Long): PlaceRow?
    @Insert suspend fun insert(p: PlaceRow): Long
    @Update suspend fun update(p: PlaceRow)
    @Query("DELETE FROM places WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM geofence_triggers WHERE placeId = :placeId") suspend fun deleteTriggersFor(placeId: Long)
    @Query("SELECT * FROM geofence_triggers WHERE placeId = :placeId ORDER BY id") suspend fun triggersFor(placeId: Long): List<GeofenceTriggerRow>
    @Query("SELECT * FROM geofence_triggers ORDER BY id") suspend fun triggers(): List<GeofenceTriggerRow>
    @Query("SELECT * FROM geofence_triggers WHERE id = :id") suspend fun trigger(id: Long): GeofenceTriggerRow?
    @Insert suspend fun insertTrigger(t: GeofenceTriggerRow): Long
    @Update suspend fun updateTrigger(t: GeofenceTriggerRow)
    @Query("DELETE FROM geofence_triggers WHERE id = :id") suspend fun deleteTrigger(id: Long)
}

/**
 * A user's own checklist — groceries, packing, ideas. It has no due date or reminder: those belong to tasks. It is
 * local to the phone even while a computer is linked (lists have no desktop counterpart yet).
 */
@Entity(tableName = "lists")
data class ListRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "list_items", indices = [Index("listId")])
data class ListItemRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val listId: Long,
    val text: String,
    val checked: Boolean = false,
    /** Sparse and increasing; deleting an item never renumbers the others. */
    val position: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** How many items a list holds, for the index without loading every item. */
data class ListCount(val listId: Long, val count: Int)

@Dao
interface ListDao {
    @Query("SELECT * FROM lists ORDER BY updatedAt DESC, id DESC") fun lists(): Flow<List<ListRow>>
    @Query("SELECT * FROM lists WHERE id = :id") fun list(id: Long): Flow<ListRow?>
    @Query("SELECT * FROM list_items WHERE listId = :listId ORDER BY position, id") fun items(listId: Long): Flow<List<ListItemRow>>
    @Query("SELECT listId, COUNT(*) AS count FROM list_items GROUP BY listId") fun counts(): Flow<List<ListCount>>
    @Query("SELECT * FROM list_items WHERE listId = :listId ORDER BY position, id") suspend fun itemsOnce(listId: Long): List<ListItemRow>
    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM list_items WHERE listId = :listId") suspend fun nextPosition(listId: Long): Int
    @Insert suspend fun insertList(row: ListRow): Long
    @Update suspend fun updateList(row: ListRow)
    @Query("DELETE FROM list_items WHERE listId = :listId") suspend fun deleteItems(listId: Long)
    @Query("DELETE FROM lists WHERE id = :id") suspend fun deleteList(id: Long)
    @Transaction suspend fun deleteListWithItems(id: Long) { deleteItems(id); deleteList(id) }
    @Insert suspend fun insertItem(row: ListItemRow): Long
    @Update suspend fun updateItem(row: ListItemRow)
    @Query("DELETE FROM list_items WHERE id = :id") suspend fun deleteItem(id: Long)
    @Query("UPDATE list_items SET position = :position WHERE id = :id") suspend fun setPosition(id: Long, position: Int)

    /** Swaps the item with its neighbour; false at either end, so a stray tap never moves anything. */
    @Transaction suspend fun moveItem(listId: Long, itemId: Long, up: Boolean): Boolean {
        val rows = itemsOnce(listId)
        val i = rows.indexOfFirst { it.id == itemId }
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j < 0 || j >= rows.size) return false
        setPosition(rows[i].id, rows[j].position)
        setPosition(rows[j].id, rows[i].position)
        return true
    }
}

/**
 * "Precisa de você": one proactive thing the daily audit thinks needs the person (overdue task, calendar conflict,
 * unanswered email). Unique (day,key) dedupes within the day; [status] is new | snoozed | resolved | dropped.
 */
@Entity(tableName = "needs_you", indices = [Index(value = ["day", "key"], unique = true)])
data class NeedsYouRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val day: String,
    val key: String,
    val kind: String,
    val title: String,
    @ColumnInfo(defaultValue = "''") val why: String = "",
    @ColumnInfo(defaultValue = "'{}'") val targetJson: String = "{}",
    @ColumnInfo(defaultValue = "'new'") val status: String = "new",
    val createdAt: Long,
    val resolvedAt: Long? = null,
    val snoozedUntil: Long? = null,
)

@Dao
interface NeedsYouDao {
    @Query("SELECT * FROM needs_you WHERE day = :day ORDER BY id") fun flowForDay(day: String): Flow<List<NeedsYouRow>>
    @Query("SELECT * FROM needs_you WHERE day = :day ORDER BY id") suspend fun forDay(day: String): List<NeedsYouRow>
    @Query("SELECT * FROM needs_you WHERE id = :id") suspend fun byId(id: Long): NeedsYouRow?
    @Query("SELECT * FROM needs_you WHERE day = :day AND key = :key") suspend fun byKey(day: String, key: String): NeedsYouRow?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: NeedsYouRow): Long
    @Update suspend fun update(row: NeedsYouRow)
    @Query("UPDATE needs_you SET status = :status, resolvedAt = :resolvedAt, snoozedUntil = :snoozedUntil WHERE id = :id") suspend fun setStatus(id: Long, status: String, resolvedAt: Long? = null, snoozedUntil: Long? = null)
    @Query("DELETE FROM needs_you WHERE day < :before") suspend fun prune(before: String)
}

/** One line about work the agent did on its own. Append-only, pruned by age and count. */
/** P2.5 lightweight CRM deal: explicit user data only, no external sync, no automatic email. */
@Entity(tableName = "deals", indices = [Index("contactId"), Index("stage")])
data class DealRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    /** Links people.id when the deal belongs to a person; null for an unlinked deal. */
    val contactId: Long? = null,
    /** lead | qualified | proposal | negotiation | won | lost */
    val stage: String = "lead",
    val valueCents: Long = 0,
    val currency: String = "USD",
    /** Epoch millis of the next follow-up; null when there is none. */
    val nextStepAt: Long? = null,
    val notes: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
interface DealDao {
    @Query("SELECT * FROM deals ORDER BY updatedAt DESC, id DESC LIMIT :limit") suspend fun list(limit: Int = 200): List<DealRow>
    @Query("SELECT * FROM deals ORDER BY updatedAt DESC, id DESC") suspend fun all(): List<DealRow>
    @Query("SELECT * FROM deals WHERE stage = :stage ORDER BY updatedAt DESC, id DESC") suspend fun byStage(stage: String): List<DealRow>
    @Query("SELECT * FROM deals WHERE id = :id") suspend fun get(id: Long): DealRow?
    @Insert suspend fun insert(row: DealRow): Long
    @Update suspend fun update(row: DealRow)
    @Query("DELETE FROM deals WHERE id = :id") suspend fun delete(id: Long)
}

/** P2.7 DAG workflow definition: validated nodes JSON, fail policy and timestamps. */
@Entity(tableName = "workflows", indices = [Index(value = ["name"], unique = true)])
data class WorkflowRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val definitionJson: String,
    /** fail | continue */
    val failPolicy: String = "fail",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** One persisted execution of a workflow with per-node statuses JSON. */
@Entity(tableName = "workflow_runs", indices = [Index("workflowId"), Index("status")])
data class WorkflowRunRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workflowId: Long,
    /** running | succeeded | failed | cancelled */
    val status: String = "running",
    val nodeStatusesJson: String = "[]",
    val output: String = "",
    val error: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
)

@Dao
interface WorkflowDao {
    @Query("SELECT * FROM workflows ORDER BY updatedAt DESC, id DESC") suspend fun list(): List<WorkflowRow>
    @Query("SELECT * FROM workflows WHERE id = :id") suspend fun get(id: Long): WorkflowRow?
    @Query("SELECT * FROM workflows WHERE name = :name") suspend fun byName(name: String): WorkflowRow?
    @Insert suspend fun insert(row: WorkflowRow): Long
    @Update suspend fun update(row: WorkflowRow)
    @Query("DELETE FROM workflows WHERE id = :id") suspend fun delete(id: Long)
    @Insert suspend fun insertRun(row: WorkflowRunRow): Long
    @Query("SELECT * FROM workflow_runs WHERE id = :id") suspend fun runById(id: Long): WorkflowRunRow?
    @Query("SELECT * FROM workflow_runs WHERE workflowId = :workflowId ORDER BY id DESC LIMIT :limit") suspend fun runs(workflowId: Long, limit: Int = 20): List<WorkflowRunRow>
    @Query("SELECT * FROM workflow_runs WHERE workflowId = :workflowId ORDER BY id DESC LIMIT 1") suspend fun latestRun(workflowId: Long): WorkflowRunRow?
    @Query("SELECT * FROM workflow_runs WHERE status = 'running' ORDER BY id") suspend fun running(): List<WorkflowRunRow>
    @Query("UPDATE workflow_runs SET status = :status, nodeStatusesJson = :nodes, output = :output, error = :error, finishedAt = :finishedAt WHERE id = :id")
    suspend fun finishRun(id: Long, status: String, nodes: String, output: String, error: String, finishedAt: Long?)
    @Query("UPDATE workflow_runs SET status = :status, error = :error, finishedAt = :finishedAt WHERE id = :id")
    suspend fun finishRunStatus(id: Long, status: String, error: String, finishedAt: Long?)
}

/** P2.8 channel/mailbox thread: a task thread has one solo owner and serialized dependencies/resources. */
@Entity(tableName = "channel_threads", indices = [Index("taskId"), Index("status")])
data class ChannelThreadRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long? = null,
    val channel: String = "local",
    val title: String,
    val owner: String = "user",
    val membersJson: String = "[]",
    val instructions: String = "",
    val dependenciesJson: String = "[]",
    val resourcesJson: String = "[]",
    val powersJson: String = "[]",
    /** active | archived | cancelled */
    val status: String = "active",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** P2.8 append-only message. DAO has no update or delete: tombstones record removal, rows stay immutable. */
@Entity(tableName = "channel_messages", indices = [Index("threadId"), Index("replyToMessageId"), Index(value = ["threadId", "requestId"], unique = true), Index("createdAt")])
data class ChannelMessageRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val threadId: Long,
    val channel: String = "local",
    /** user | agent | routine | system */
    val sender: String,
    val body: String,
    val replyToMessageId: Long? = null,
    val expectsReply: Boolean = false,
    val requestId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** P2.8 deterministic idempotency key -> message id mapping. */
@Entity(tableName = "channel_idempotency")
data class ChannelIdempotencyRow(
    @PrimaryKey val key: String,
    val messageId: Long,
    val createdAt: Long,
)

/** P2.8 delivery state per channel: pending | delivered | retrying | failed. */
@Entity(tableName = "channel_deliveries", indices = [Index("messageId"), Index("status"), Index(value = ["messageId", "channel"], unique = true)])
data class ChannelDeliveryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val channel: String,
    val status: String = "pending",
    val attempts: Int = 0,
    val lastError: String = "",
    val nextAttemptAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** P2.8 monotonic read cursor per channel and reader. */
@Entity(tableName = "channel_cursors", primaryKeys = ["channel", "reader"])
data class ChannelCursorRow(
    val channel: String,
    val reader: String,
    val lastMessageId: Long = 0,
    val updatedAt: Long = 0,
)

/** P2.8 append-only tombstone; removing a message never rewrites or deletes the message row. */
@Entity(tableName = "channel_tombstones", indices = [Index(value = ["entityType", "entityId"], unique = true), Index("channel")])
data class ChannelTombstoneRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** message | thread | delivery */
    val entityType: String,
    val entityId: Long,
    val channel: String = "local",
    val reason: String = "",
    val deletedAt: Long = System.currentTimeMillis(),
)

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channel_threads ORDER BY updatedAt DESC, id DESC") suspend fun threads(): List<ChannelThreadRow>
    @Query("SELECT * FROM channel_threads WHERE id = :id") suspend fun thread(id: Long): ChannelThreadRow?
    @Query("SELECT * FROM channel_threads WHERE taskId = :taskId AND status = 'active' ORDER BY id LIMIT 1") suspend fun activeThreadForTask(taskId: Long): ChannelThreadRow?
    @Query("SELECT * FROM channel_threads WHERE status = 'active' ORDER BY id") suspend fun activeThreads(): List<ChannelThreadRow>
    @Insert suspend fun insertThread(row: ChannelThreadRow): Long
    @Update suspend fun updateThread(row: ChannelThreadRow)
    @Query("SELECT * FROM channel_threads WHERE taskId = :taskId ORDER BY id DESC LIMIT 1") suspend fun latestThreadForTask(taskId: Long): ChannelThreadRow?

    @Insert suspend fun insertMessage(row: ChannelMessageRow): Long
    @Query("SELECT * FROM channel_messages WHERE id = :id") suspend fun message(id: Long): ChannelMessageRow?
    @Query("SELECT * FROM channel_messages WHERE threadId = :threadId ORDER BY id LIMIT :limit") suspend fun messages(threadId: Long, limit: Int = 200): List<ChannelMessageRow>
    @Query("SELECT * FROM channel_messages WHERE channel = :channel AND id > :afterId ORDER BY id LIMIT :limit") suspend fun messagesAfter(channel: String, afterId: Long, limit: Int = 200): List<ChannelMessageRow>
    @Query("SELECT * FROM channel_messages WHERE threadId = :threadId AND requestId = :requestId LIMIT 1") suspend fun messageByRequestId(threadId: Long, requestId: String): ChannelMessageRow?
    @Query("SELECT * FROM channel_messages WHERE threadId = :threadId AND expectsReply = 1 AND id NOT IN (SELECT replyToMessageId FROM channel_messages WHERE replyToMessageId IS NOT NULL) ORDER BY id") suspend fun pendingReplies(threadId: Long): List<ChannelMessageRow>
    @Query("SELECT MAX(id) FROM channel_messages WHERE channel = :channel") suspend fun latestMessageId(channel: String): Long?

    @Query("SELECT * FROM channel_idempotency WHERE key = :key") suspend fun idempotency(key: String): ChannelIdempotencyRow?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertIdempotency(row: ChannelIdempotencyRow): Long

    @Insert suspend fun insertDelivery(row: ChannelDeliveryRow): Long
    @Query("SELECT * FROM channel_deliveries WHERE id = :id") suspend fun delivery(id: Long): ChannelDeliveryRow?
    @Query("SELECT * FROM channel_deliveries WHERE messageId = :messageId ORDER BY id") suspend fun deliveriesForMessage(messageId: Long): List<ChannelDeliveryRow>
    @Query("SELECT * FROM channel_deliveries WHERE status IN ('pending', 'retrying') AND (nextAttemptAt IS NULL OR nextAttemptAt <= :now) ORDER BY id LIMIT :limit") suspend fun dueDeliveries(now: Long, limit: Int = 50): List<ChannelDeliveryRow>
    @Update suspend fun updateDelivery(row: ChannelDeliveryRow)
    @Query("SELECT * FROM channel_deliveries ORDER BY id DESC LIMIT :limit") suspend fun recentDeliveries(limit: Int = 200): List<ChannelDeliveryRow>

    @Query("SELECT * FROM channel_cursors WHERE channel = :channel AND reader = :reader") suspend fun cursor(channel: String, reader: String): ChannelCursorRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putCursor(row: ChannelCursorRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertTombstone(row: ChannelTombstoneRow): Long
    @Query("SELECT * FROM channel_tombstones WHERE channel = :channel AND id > :afterId ORDER BY id LIMIT :limit") suspend fun tombstonesAfter(channel: String, afterId: Long, limit: Int = 200): List<ChannelTombstoneRow>
    @Query("SELECT * FROM channel_tombstones WHERE entityType = :entityType AND entityId = :entityId LIMIT 1") suspend fun tombstoneFor(entityType: String, entityId: Long): ChannelTombstoneRow?
    @Query("SELECT * FROM channel_tombstones ORDER BY id DESC LIMIT :limit") suspend fun recentTombstones(limit: Int = 200): List<ChannelTombstoneRow>
}

/** One line about work the agent did on its own. Append-only, pruned by age and count. */
@Entity(tableName = "agent_events", indices = [Index("at")])
data class AgentEventRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    val refId: Long,
    val title: String,
    val line: String,
    val status: String,
)

@Dao
interface AgentEventDao {
    @Query("SELECT * FROM agent_events ORDER BY at DESC LIMIT :limit") suspend fun recent(limit: Int): List<AgentEventRow>
    @Query("SELECT * FROM agent_events WHERE at >= :since ORDER BY at DESC LIMIT :limit") suspend fun since(since: Long, limit: Int): List<AgentEventRow>
    @Insert suspend fun insert(row: AgentEventRow): Long
    @Query("DELETE FROM agent_events WHERE at < :before") suspend fun prune(before: Long): Int
    @Query("DELETE FROM agent_events WHERE id NOT IN (SELECT id FROM agent_events ORDER BY at DESC, id DESC LIMIT :max)") suspend fun pruneBeyond(max: Int): Int
    @Query("SELECT COUNT(*) FROM agent_events WHERE at >= :since") suspend fun countSince(since: Long): Int
}

@Database(
    entities = [
        ChatItem::class, TurnRow::class, MemoryRow::class, GoalRow::class, TaskRow::class, TriggerRow::class,
        NotificationRow::class, PersonRow::class, PersonLogRow::class, ReminderStateRow::class,
        HabitRow::class, HabitCheckinRow::class, FocusSessionRow::class, DayPlanRow::class, InboxItemRow::class,
        PlaceRow::class, GeofenceTriggerRow::class, ListRow::class, ListItemRow::class, AgentEventRow::class,
        NeedsYouRow::class, DealRow::class, WorkflowRow::class, WorkflowRunRow::class,
        ChannelThreadRow::class, ChannelMessageRow::class, ChannelIdempotencyRow::class, ChannelDeliveryRow::class,
        ChannelCursorRow::class, ChannelTombstoneRow::class,
    ],
    version = 20,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    abstract fun chat(): ChatDao
    abstract fun memory(): MemoryDao
    abstract fun tasks(): TaskDao
    abstract fun reminders(): ReminderStateDao
    abstract fun triggers(): TriggerDao
    abstract fun notifications(): NotificationDao
    abstract fun people(): PeopleDao
    abstract fun habits(): HabitDao
    abstract fun focus(): FocusDao
    abstract fun plans(): PlanDao
    abstract fun inbox(): InboxDao
    abstract fun places(): PlaceDao
    abstract fun listDao(): ListDao
    abstract fun agentEvents(): AgentEventDao
    abstract fun needsYou(): NeedsYouDao
    abstract fun deals(): DealDao
    abstract fun workflows(): WorkflowDao
    abstract fun channels(): ChannelDao

    companion object {
        /**
         * 5 → 6: a task can say how long its own reminder rings. Additive and defaulted, so every existing task keeps
         * the 3.5 second ring it already had; the linked mirror runs the same step.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN reminderRingMs INTEGER NOT NULL DEFAULT $DEFAULT_RING_MS")
            }
        }

        /**
         * 6 → 7: a habit can ask for a target, a window and a cadence, and a check-in can count. Every column is
         * defaulted, so existing rows keep today's behaviour exactly; a done check-in becomes one count.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE habits ADD COLUMN windowEnd TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE habits ADD COLUMN everyMin INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE habits ADD COLUMN dailyTarget INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE habits ADD COLUMN unit TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE habits ADD COLUMN maxPerDay INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE habit_checkins ADD COLUMN `count` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE habit_checkins SET `count` = 1 WHERE state = 'done'")
            }
        }

        /**
         * 7 → 8: a routine can escalate the alert it posts when it runs, with the same values a task reminder
         * has, and an escalation keeps the routine's text so later attempts can repeat it. Every column is
         * defaulted: an existing routine keeps today's plain notification (`none`) and no task changes.
         */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE triggers ADD COLUMN reminder TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE triggers ADD COLUMN reminderSound TEXT")
                db.execSQL("ALTER TABLE triggers ADD COLUMN reminderRepeatMin INTEGER")
                db.execSQL("ALTER TABLE triggers ADD COLUMN reminderMaxTries INTEGER")
                db.execSQL("ALTER TABLE triggers ADD COLUMN reminderRingMs INTEGER NOT NULL DEFAULT $DEFAULT_RING_MS")
                db.execSQL("ALTER TABLE triggers ADD COLUMN urgent INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE reminder_state ADD COLUMN body TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * 8 → 9: an insistent habit can ask to break through Do Not Disturb and quiet hours, the same word a
         * task reminder uses. Defaulted, so every existing habit keeps today's behaviour.
         */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE habits ADD COLUMN urgent INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 9 → 10: every model row of an exchange can name the user row that opened it, so Retry/Regenerate can
         * address exactly that exchange. Defaulted to 0: older rows stay readable and simply cannot be grouped.
         */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE turns ADD COLUMN chatId INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 10 → 11: a task can repeat and can say where it came from, and the person gets their own lists. Every task
         * column is defaulted (non-recurring, origin unknown), so an existing task keeps today's behaviour; lists
         * start empty. The linked mirror runs the same step.
         */
        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN repeatRule TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE tasks ADD COLUMN seriesId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN source TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN sourceRef TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS lists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS list_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "listId INTEGER NOT NULL, text TEXT NOT NULL, checked INTEGER NOT NULL, " +
                        "position INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_list_items_listId ON list_items (listId)")
            }
        }

        /** 11 → 12: the autonomous-work feed. Additive and disposable: an upgrade starts it empty. */
        val MIGRATION_11_12: Migration = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`at` INTEGER NOT NULL, `kind` TEXT NOT NULL, `refId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, `line` TEXT NOT NULL, `status` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_events_at` ON `agent_events` (`at`)")
            }
        }

        /** 12 → 13: essential memories, per-site facts, optimistic revision and user-owned rows. Additive only. */
        val MIGRATION_12_13: Migration = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `essential` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `site` TEXT")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `revision` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `user_controlled` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memories_site` ON `memories` (`site`)")
            }
        }

        /** 13 → 14: routine predicate pre-check script. Additive, default empty. */
        val MIGRATION_13_14: Migration = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `triggers` ADD COLUMN `predicate` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** 14 → 15: the proactive needs-you audit rows. Additive and disposable: an upgrade starts it empty. */
        val MIGRATION_14_15: Migration = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `needs_you` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`day` TEXT NOT NULL, `key` TEXT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`why` TEXT NOT NULL DEFAULT '', `targetJson` TEXT NOT NULL DEFAULT '{}', " +
                        "`status` TEXT NOT NULL DEFAULT 'new', `createdAt` INTEGER NOT NULL, " +
                        "`resolvedAt` INTEGER, `snoozedUntil` INTEGER)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_needs_you_day_key` ON `needs_you` (`day`, `key`)")
            }
        }

        /** 15 → 16 (P2.6): routine flow steps. Additive, default empty so every existing routine stays a single prompt. */
        val MIGRATION_15_16: Migration = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `triggers` ADD COLUMN `flowJson` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** 16 → 17 (P2.5): the lightweight CRM deals table. Additive and empty on upgrade. */
        val MIGRATION_16_17: Migration = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `deals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`title` TEXT NOT NULL, `contactId` INTEGER, `stage` TEXT NOT NULL, " +
                        "`valueCents` INTEGER NOT NULL, `currency` TEXT NOT NULL, `nextStepAt` INTEGER, " +
                        "`notes` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_deals_contactId` ON `deals` (`contactId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_deals_stage` ON `deals` (`stage`)")
            }
        }

        /** 17 -> 18 (P2.7): DAG workflow definitions and persisted runs. Additive and empty on upgrade. */
        val MIGRATION_17_18: Migration = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `workflows` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `definitionJson` TEXT NOT NULL, `failPolicy` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_workflows_name` ON `workflows` (`name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `workflow_runs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`workflowId` INTEGER NOT NULL, `status` TEXT NOT NULL, `nodeStatusesJson` TEXT NOT NULL, " +
                        "`output` TEXT NOT NULL, `error` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `finishedAt` INTEGER)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_runs_workflowId` ON `workflow_runs` (`workflowId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workflow_runs_status` ON `workflow_runs` (`status`)")
            }
        }

        /** 18 -> 19 (P2.8): append-only channel messages, deliveries, threads, cursors, tombstones and idempotency keys. */
        val MIGRATION_18_19: Migration = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_threads` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`taskId` INTEGER, `channel` TEXT NOT NULL, `title` TEXT NOT NULL, `owner` TEXT NOT NULL, " +
                        "`membersJson` TEXT NOT NULL, `instructions` TEXT NOT NULL, `dependenciesJson` TEXT NOT NULL, " +
                        "`resourcesJson` TEXT NOT NULL, `powersJson` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_threads_taskId` ON `channel_threads` (`taskId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_threads_status` ON `channel_threads` (`status`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`threadId` INTEGER NOT NULL, `channel` TEXT NOT NULL, `sender` TEXT NOT NULL, `body` TEXT NOT NULL, " +
                        "`replyToMessageId` INTEGER, `expectsReply` INTEGER NOT NULL, `requestId` TEXT, `createdAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_messages_threadId` ON `channel_messages` (`threadId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_messages_replyToMessageId` ON `channel_messages` (`replyToMessageId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_channel_messages_threadId_requestId` ON `channel_messages` (`threadId`, `requestId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_messages_createdAt` ON `channel_messages` (`createdAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_idempotency` (`key` TEXT NOT NULL, `messageId` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`key`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_deliveries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`messageId` INTEGER NOT NULL, `channel` TEXT NOT NULL, `status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                        "`lastError` TEXT NOT NULL, `nextAttemptAt` INTEGER, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_deliveries_messageId` ON `channel_deliveries` (`messageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_deliveries_status` ON `channel_deliveries` (`status`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_channel_deliveries_messageId_channel` ON `channel_deliveries` (`messageId`, `channel`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_cursors` (`channel` TEXT NOT NULL, `reader` TEXT NOT NULL, " +
                        "`lastMessageId` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`channel`, `reader`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `channel_tombstones` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`entityType` TEXT NOT NULL, `entityId` INTEGER NOT NULL, `channel` TEXT NOT NULL, " +
                        "`reason` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_channel_tombstones_entityType_entityId` ON `channel_tombstones` (`entityType`, `entityId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channel_tombstones_channel` ON `channel_tombstones` (`channel`)")
            }
        }

        /** 19 → 20 (A6.2): where a routine runs when a personal server is linked. Additive, default phone. */
        val MIGRATION_19_20: Migration = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `triggers` ADD COLUMN `location` TEXT NOT NULL DEFAULT 'phone'")
            }
        }

        fun open(context: Context): AppDb =
            // Migrations are additive and explicit. Never drop a user's database on an unknown schema gap.
            Room.databaseBuilder(context, AppDb::class.java, "agent.db")
                .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20)
                .build()
        fun inMemory(context: Context): AppDb =
            Room.inMemoryDatabaseBuilder(context, AppDb::class.java).allowMainThreadQueries().build()
    }
}
