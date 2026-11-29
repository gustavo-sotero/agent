package com.past9.phoneaos.data

import android.content.Context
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
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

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
)

@Entity(tableName = "memories")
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
    /** Rings through quiet hours and, when insistent, through Do Not Disturb. */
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
    /** Rings through quiet hours and, when insistent, through Do Not Disturb. */
    val urgent: Boolean = false,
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

    /** Every thread's turns, branches included: the clear wipes all of them, so the undo keeps all of them. */
    @Query("SELECT * FROM turns ORDER BY id") suspend fun turns(): List<TurnRow>
    @Query("SELECT * FROM turns WHERE thread = :thread ORDER BY id DESC LIMIT :limit") suspend fun recentTurns(thread: String, limit: Int): List<TurnRow>
    @Insert suspend fun insertTurn(t: TurnRow): Long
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
    @Query("SELECT * FROM tasks WHERE status != 'done' ORDER BY createdAt") suspend fun openTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks ORDER BY createdAt") suspend fun allTasks(): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE goalId = :goalId") suspend fun tasksFor(goalId: Long): List<TaskRow>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun task(id: Long): TaskRow?
    @Query("SELECT * FROM goals WHERE id = :id") suspend fun goal(id: Long): GoalRow?
    @Insert suspend fun insertGoal(g: GoalRow): Long
    @Insert suspend fun insertTask(t: TaskRow): Long
    @Update suspend fun updateGoal(g: GoalRow)
    @Update suspend fun updateTask(t: TaskRow)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: Long)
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
    @Query("SELECT * FROM inbox_items WHERE state = 'new' AND triagedAt = 0 ORDER BY receivedAt DESC LIMIT :limit") suspend fun untriaged(limit: Int): List<InboxItemRow>
    @Query("SELECT * FROM inbox_items ORDER BY receivedAt DESC LIMIT :limit") fun flow(limit: Int = 300): Flow<List<InboxItemRow>>
    @Query("SELECT * FROM inbox_items ORDER BY receivedAt DESC LIMIT :limit") suspend fun recent(limit: Int): List<InboxItemRow>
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

@Database(
    entities = [
        ChatItem::class, TurnRow::class, MemoryRow::class, GoalRow::class, TaskRow::class, TriggerRow::class,
        NotificationRow::class, PersonRow::class, PersonLogRow::class, ReminderStateRow::class,
        HabitRow::class, HabitCheckinRow::class, FocusSessionRow::class, DayPlanRow::class, InboxItemRow::class,
        PlaceRow::class, GeofenceTriggerRow::class,
    ],
    version = 9,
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

        fun open(context: Context): AppDb =
            // Pre-release: no installed users yet, so a schema gap older than the last step simply rebuilds.
            // The shipped step itself is additive, so an upgrade keeps tasks, memory and routines.
            Room.databaseBuilder(context, AppDb::class.java, "agent.db")
                .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
                .fallbackToDestructiveMigration(true)
                .build()
        fun inMemory(context: Context): AppDb =
            Room.inMemoryDatabaseBuilder(context, AppDb::class.java).allowMainThreadQueries().build()
    }
}
