# Reliability and data — batch 3

**Status:** READY FOR IMPLEMENTATION
**Date:** 2026-12-05
**Scope:** D1, D3, D4, D5, D6, D7, D9, D10, D11, D12, D13, D14, D15, D16, D17 from `TODO.md`. D2 and lote 4 (#39–#72) are already delivered and are out of scope (`TODO.md`). Ideas M2/M3/M5/M7/M8/M9 are out of scope.

## Decisions to veto

These are the defaults this plan picks where the request leaves a choice. Each can be flipped without invalidating the rest; the flip path is listed.

| # | Default | Flip path |
|---|---|---|
| 10 | `MediaServe` allows 4 concurrent connections and answers `503` to the rest. | Raise/lower `MAX_CONNECTIONS` in `remote/MediaServe.kt`; use `close()` instead of `503` if clients should not see a body. |
| 11 | File caps: 64 KB text, 256 KB DOCX entry, 8 MB PDF, with an explicit truncation note. | Change the three constants in `tools/FileTools.kt`; the cap helper and tests stay. |
| 13 | Chat retention defaults to 90 days, `0` keeps forever, the visible window starts at 400 rows and doubles on demand. | Change `ChatRetention.DEFAULT_DAYS` and the window constant in `MainActivity`; the setting and disclosure stay. |
| 14 | D9 rewires `AgentRuntime` and `MainActivity`; `CallController`, `Overnight` and `RemoteSession` keep their whole-table reads. | Apply the same bounded queries there in a follow-up, or add it to this batch before starting group I. |

## For agentic workers

Use `implement-spec` for this plan. Implement one workstream (A–K) at a time, keep each workstream independently shippable, and run its validation before moving on. Do not rewrite the dirty working tree: several items below are already partly fixed in it (D10, D16) and must be verified, not reimplemented. Every task says which lines to read first and which command proves it.

## Goal

Close the correctness and resource-leak defects that survive in the phone app after lote 4: locale-broken clock storage, one-day habit alerts, false geofence arrivals, stuck inbox snoozes, zombie focus sessions, habits that keep reminding after the weekly quota, unbounded chat growth, un-dismissed notifications, hangs in SSH/HTTP/watch/file reads, routines that cancel themselves, full-size screenshot decodes, and two screens that never left English.

## Architecture

The work is deliberately local to the owning package of each defect:

- Pure engines stay pure and gain testable helpers (`habits/HabitPlan.kt`, `focus/FocusPlan.kt`, `places/GeofencePlan.kt`, `triggers/Routines.kt` policy helper, `data/ChatRetention.kt`).
- Thin Android shells only wire those helpers to `SharedPreferences`, `AlarmManager`, `WorkManager`, notifications and Room.
- The agent loop (`agent/AgentRuntime.kt`) swaps whole-table reads for targeted DAO queries; the chat UI (`MainActivity.kt` → `ChatScreen`) receives a bounded window plus a "show older" action.
- No schema migration is needed: retention lives in `SettingsStore` "extra" prefs, exactly like `inbox_retention_days` (`data/Settings.kt:261-262`).
- All user-visible text moves to `values/strings_screens.xml` and the ~55 locale folders; no logic changes in the two screens beyond resource lookup.

## Tech Stack

Kotlin 2.2.10, Jetpack Compose (BOM 2026.09.00), Room 2.7.0 + KSP, WorkManager 2.10.0, DataStore/SharedPreferences, `androidx.core` notifications, Play Services geofencing, SSHJ 0.39.0, Apache sshd test jars, JUnit4 + Robolectric 4.16.1. JDK 17, minSdk 28 / targetSdk 28 (deliberate, do not change).

## Spec

`TODO.md` in the repository root, batch "Confiabilidade e dados" (D1, D3–D7, D9–D17). The original table is the acceptance source; this plan restates each item with code evidence.

## Global Constraints

- Only edit `app/src/main/java/com/past9/phoneaos/**`, `app/src/main/res/**`, `app/src/test/java/com/past9/phoneaos/**`, `scripts/translation-allowlist.txt`, and this plan. Do not touch generated files (`app/src/main/jniLibs/`, runtime packs, `cacert.pem`).
- No Room schema change and no new dependency. Room is at schema 11 (`app/schemas/com.past9.phoneaos.data.AppDb/`).
- Do not raise `targetSdk` and do not "fix" the expired-SDK lint (`app/build.gradle.kts`).
- Any clock text that is stored or parsed uses `Locale.ROOT` ASCII digits. Display-only clocks may use the same helper for consistency.
- Any new string exists in `values/` and every `values-*` locale, with placeholders, HTML and escaping preserved (`scripts/check-translations.py`).
- Tests run on the JVM: `./gradlew testDebugUnitTest`. Translations: `python scripts/check-translations.py` (Windows has `python`, not `python3`).
- A workstream is done only when its new tests fail before the change and pass after it, and the full unit suite is green.

## Review Focus

- D1: an Arabic/Persian default locale must still round-trip a stored `HH:mm`.
- D3: a single-slot habit alerts on day 2, and a second slot on day 1 stays quiet.
- D4: re-syncing while already inside a place must not post "arrived"; the first-ever sync must still do so.
- D5: after a reboot, a future snooze re-arms and a past snooze returns to the inbox.
- D6: a running row whose `endAt` has passed never blocks a new block.
- D7: a 3×/week habit stops reminding after the third completion and resumes next week.
- D9: pruning never removes branch rows, pending questions, working helpers, or auto-answer history; the visible chat says when it is bounded.
- D10: both the in-app path and the remote path cancel the shade notification.
- D11–D14: timeouts are bounded, honest, and do not break long SSH commands, HTTP streaming, watch takes, or file copies.
- D15: rescheduling from inside a running routine appends instead of cancelling.
- D16: the card preview decodes sampled, off the main thread, and reuses a tiny cache; the full view still uses Coil.
- D17: no English literals remain in the two screens; all locales pass the checker.

---

## 1. Context

The app has 300 JVM tests (`app/src/test/java/com/past9/phoneaos/`) and a deliberately small CI surface: only upstream's gitleaks workflow exists. Reliability defects therefore have to be pinned by unit tests, not by CI coverage. The working tree already contains uncommitted fixes from the previous batch: `AgentRuntime.answer` calls `AndroidPhone.clear` (`agent/AgentRuntime.kt:1088`), `Phone.clear` exists (`system/Phone.kt:127`), and the screenshot loader already runs `exists()` and decode inside `Dispatchers.IO` (`ui/screens/Chat.kt:1276-1325`). Those two items are therefore verification tasks with one residual each (remote clear, sampled decode), not greenfield work.

The other defects are live:

- Clock text is built with Kotlin's default-locale `String.format` in `habits/HabitSchedule.kt:119`, `triggers/Routines.kt:43` and `:68`, `ui/screens/Habits.kt:491/608/619/625`, and `ui/screens/Routines.kt:263`. `HabitSchedule.parseTime` parses the same text back with `LocalTime.parse` (`:116-117`), and `triggers/Routines.kt` parses with an ASCII-only regex (`:37-40`). Under a locale with native digits the value is stored as `٠٨:٠٠` and never parses again.
- `HabitReminders` uses one fixed notification id per habit (`triggers/HabitReminders.kt:45`) and always sets `setOnlyAlertOnce(slotCount == 1)` (`:268`). A one-slot habit therefore re-posts the same id next day without an alert.
- `Geofences.sync()` and `syncNowResult()` remove all fences and re-add them with `INITIAL_TRIGGER_ENTER` on every sync (`places/Geofences.kt:100-103`, `:142`). Play then fires ENTER for a fence the device is already inside.
- `Rearm.all` re-arms routines, reminders, people, wakes, habits, focus, geofences, wakeups, wake word and catch-up (`system/Alarms.kt:150-166`) but never an inbox snooze. `InboxActions.snooze` relies on `ExactAlarms.ACTION_INBOX` (`inbox/InboxActions.kt:41-46`), which a reboot clears.
- `FocusAlarms.start` returns any row from `FocusDao.running()` (`triggers/FocusAlarms.kt:41`; query at `data/Db.kt:474`) before checking `endAt`. A row left `running` after a force-stop blocks every new block.
- `HabitPlan.applies` returns `true` for every non-`weekly` habit (`habits/HabitPlan.kt:31-34`), so `times_per_week` habits keep reminding after their quota; `weeklyProgress` already knows the target (`:114-124`).
- The chat table grows forever; the UI collects `dataDb.chat().all()` (`MainActivity.kt:263`) and the runtime reads whole tables for recovery and reports (`agent/AgentRuntime.kt:291,309,339,994,1004,1700`). `ChatDao` has `recentTalk` and `recentTurns`, but no bounded item window (`data/Db.kt:341,349`).
- `Ssh.client` sets `timeout = 0` (`machines/Ssh.kt:70`); `open()` performs connect + auth with no read bound (`:76-94`). `MediaServe` accepts unlimited connections with no `soTimeout` (`remote/MediaServe.kt:30-42`). `FileTools` reads whole text, DOCX and PDF files before truncating output (`tools/FileTools.kt:70-71,88-94,157-173`). The watch reader loops on a blocking `read` with no deadline (`wear/WatchRelayService.kt:84-88`).
- `Routines.schedule` uses `ExistingWorkPolicy.REPLACE` for overnight and clock routines (`triggers/Routines.kt:163-180`), and `runBody` calls it from inside the running worker (`:272/:312`).
- `AnsweredForYou` and `PayPalConnect` hardcode every string (`ui/screens/AnsweredForYou.kt:42-100`, `ui/screens/PayPalConnect.kt:32-67`).

## 2. Goal and non-goals

**Goal:** every item in the batch is fixed, test-pinned, and ships without a schema migration or a new dependency; each workstream can be reviewed and merged alone.

**Non-goals:**
- No redesign of the habit, focus, places or inbox feature models.
- No new chat pagination API for the paired computer (`RemoteSession` contract unchanged; `snapshotConversation` at `agent/AgentRuntime.kt:1873` stays whole-table).
- No translation-quality audit beyond what `scripts/check-translations.py` enforces.
- No changes to D2 or lote 4.
- No change to the phone/watch application id or signing key.

## 3. Decisions

| # | Decision | Source | Alternatives | Rationale |
|---|---|---|---|---|
| 1 | One plan file with 11 independent workstreams (A–K), not one plan per subsystem. | user-confirmed | Split per package | The skill recommends splitting, but the user asked for one batch; independent groups preserve the ability to stop between any two. |
| 2 | Add `system/TimeText.kt` with `clock(hour, minute)` using `String.format(Locale.ROOT, …)`, and use it at all stored/parsed clock points. | evidence `habits/HabitSchedule.kt:119`, `triggers/Routines.kt:43,68`, `ui/screens/Habits.kt:491,608,619,625`, `ui/screens/Routines.kt:263` | Inline `Locale.ROOT` at each call site | One helper makes the invariant obvious and prevents a new default-locale format from creeping in. |
| 3 | Fix D3 inside `HabitReminders.post`: read the stored `last_day` and set `onlyAlertOnce` only when it equals `date`. | evidence `triggers/HabitReminders.kt:118` (write), `:268` (flag), `:204-217` (`clearOtherDays`) | Cancel the notification id at day rollover | No new pref and no race: the notification builder decides from the same state the next sync reads. |
| 4 | Add `HabitPlan.quotaReached(...)` and pass the week's marks into `HabitSchedule.nextSlot`; keep `applies` for UI eligibility. | evidence `habits/HabitPlan.kt:31-34,114-127`, `triggers/HabitReminders.kt:63,97,99,156-157,195,201` | Make `applies` quota-aware without marks | `applies` is used by the home digest and habits screen (`ui/HomeDigest.kt:35`, `ui/screens/Habits.kt:108`), where the week's marks are not loaded; changing its signature would ripple. |
| 5 | D4: persist registered fence ids and add new fences with `INITIAL_TRIGGER_ENTER`, known fences without an initial trigger, in two requests. | evidence `places/Geofences.kt:90,100-103,139,142` | Ignore an ENTER received within N seconds of sync | The persisted set distinguishes the first-ever registration from a resync without a timing heuristic; it also survives process death. |
| 6 | D5: add `InboxDao.snoozed()` and an `InboxActions.rearm(context)` companion called from `Rearm.all`. | evidence `system/Alarms.kt:150-166`, `inbox/InboxActions.kt:41-46,77-102`, `data/Db.kt:489-504` | Reconstruct snoozes from the notification table | The inbox row is the source of truth for `snoozedUntil`; the notification table only records what was shown. |
| 7 | D6: `FocusPlan.isStale` plus `FocusAlarms.current(context)` that expires a stale row; `start`, the screen and `FocusActions` use it. | evidence `triggers/FocusAlarms.kt:39-52,84-107`, `focus/FocusPlan.kt:26,79-100`, `data/Db.kt:474` | Special-case only `start` | The screen would still show a zombie and actions would act on it; one `current` keeps every entry point honest. |
| 8 | D15: use `ExistingWorkPolicy.APPEND_OR_REPLACE` when the unique work is RUNNING, `REPLACE` otherwise. | evidence `triggers/Routines.kt:149-182,272,312`, `:140-147` (existing state check) | `KEEP` always | `KEEP` would drop a legitimate reschedule after a user edits the time; append preserves the running execution and queues the next one. |
| 9 | D11: set a handshake-only socket read timeout, then reset `timeout = 0` after auth succeeds. | evidence `machines/Ssh.kt:70,76-94,127-141` | A global read timeout | A global timeout would kill long quiet SSH commands that currently succeed; only connect/auth needs the bound. |
| 10 | D12: `soTimeout = 25_000`, at most 4 concurrent connections, `503` with `Retry-After: 5` for excess. | default — vetoable | Close excess connections silently | A bounded response is easier for the desktop client and for support logs; 4 is enough for a phone serving one card at a time. |
| 11 | D13: cap text at 64 KB, DOCX `document.xml` at 256 KB, PDF raw at 8 MB, and append a visible truncation note. | default — vetoable | No cap and rely on `take(30_000)` after the read | The current code allocates the whole file before truncating; the caps bound peak memory while keeping realistic documents intact. |
| 12 | D14: bound the watch read at 20 s, close the channel on timeout, and report "The watch went quiet." | judgment | Rely on the existing 10 s `Tasks.await` for stream acquisition | That await only bounds the stream lookup; the blocking read after it is unbounded. |
| 13 | D9: retention default 90 days (`0` = forever), visible window 400 rows with a "Show older messages" action, prune at most once per 24 h. | default — vetoable | Fixed 400-row delete, or no UI control | A configurable retention matches the item; the window keeps the first paint bounded without hiding old messages permanently. |
| 14 | D9 scope: rewire `AgentRuntime` + `MainActivity`; leave `CallController`, `Overnight` and `RemoteSession` whole-table reads. | default — vetoable | Rewire every collector in this batch | The named files are the hot paths and the TODO's scope; the other readers are short-lived call/merge paths that retention bounds over time. |
| 15 | D10: hoist `AndroidPhone.clear(context, itemId)` above the remote early-return and delete the duplicate in the coroutine. | evidence `agent/AgentRuntime.kt:1080-1116`, `system/Phone.kt:127` | Add a second clear in the remote branch | One clear before the branch covers both paths and keeps the receiver behaviour unchanged. |
| 16 | D16: sample the card preview to ~1080 px wide and cache 3 decoded bitmaps keyed by path+size+mtime; leave `FullImage` on Coil. | evidence `ui/screens/Chat.kt:1276-1325` | Replace the preview with Coil | The preview is decoded imperatively today; a sampled decode is a smaller change and the full view already uses Coil. |
| 17 | D17: add all strings to `values/strings_screens.xml`, translate every locale, and allowlist the `PayPal` brand. | evidence `ui/screens/AnsweredForYou.kt:42-100`, `ui/screens/PayPalConnect.kt:32-67`, `scripts/check-translations.py` | Leave PayPal English and accept checker failures | The checker enforces key parity and flags English in Latin locales; the allowlist is the supported escape hatch for brands. |

## 4. Architecture

```
system/TimeText.kt ──> HabitSchedule, triggers/Routines, ui/screens/{Habits,Routines}
habits/HabitPlan (quotaReached) ──> habits/HabitSchedule (marks) ──> triggers/HabitReminders
focus/FocusPlan (isStale) ──> triggers/FocusAlarms.current ──> MainActivity load, FocusActions, start
places/GeofencePlan (split) ──> places/Geofences (prefs "places"/fences_registered)
inbox/InboxActions.rearm ──> system/Alarms.Rearm.all
data/ChatRetention (cutoff/prune) ──> Reminders.syncAll, Rearm.all
data/ChatDao (recent/branches/activityFor/itemsBetween) ──> AgentRuntime, MainActivity
remote/MediaServe (Gate) ──> loopback clients
```

Each arrow is a plain Kotlin call; no new module and no DI change. `App.graph(context)` remains the only process graph (`App.kt`).

## 5. Contracts

### 5.1 `system/TimeText.kt` (new)
```kotlin
object TimeText {
    fun clock(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    fun clock(time: java.time.LocalTime): String = clock(time.hour, time.minute)
}
```
Postcondition: output matches `^([01]\d|2[0-3]):[0-5]\d$` for every valid time, independent of `Locale.getDefault()`.

### 5.2 `habits/HabitPlan.kt`
```kotlin
fun weekStartDate(today: LocalDate, first: DayOfWeek = DayOfWeek.MONDAY): LocalDate
fun quotaReached(h: HabitRow, marks: Map<LocalDate, HabitMark>, date: LocalDate, first: DayOfWeek = DayOfWeek.MONDAY): Boolean
```
`quotaReached` is true only when `h.frequency == "times_per_week"` and `weeklyProgress(...).first >= weeklyProgress(...).second`. `weekStart` becomes an alias of `weekStartDate` (or is made public with the same body, `habits/HabitPlan.kt:126-127`).

### 5.3 `habits/HabitSchedule.kt`
```kotlin
fun nextSlot(
    habit: HabitRow, now: LocalDateTime, date: LocalDate, mark: HabitMark?,
    quiet: Boolean, marks: Map<LocalDate, HabitMark> = emptyMap(),
    weekStart: DayOfWeek = DayOfWeek.MONDAY,
): Slot?
```
Behaviour change: a candidate day whose `HabitPlan.quotaReached(...)` is true is skipped, so the search moves to the next eligible day (normally next week).

### 5.4 `places/Geofences.kt`
```kotlin
internal data class FenceSplit(val fresh: List<FencePlan>, val known: List<FencePlan>)
internal fun splitFences(plans: List<FencePlan>, registered: Set<String>): FenceSplit
```
`fenceId` is the existing id function in `GeofencePlan`. Sync adds `fresh` with `INITIAL_TRIGGER_ENTER` and `known` with no `setInitialTrigger`. **Each successful request's ids are persisted immediately**, so a failure of the second request cannot leave the first request registered-but-unrecorded (the next sync would then treat those fences as fresh and fire a false ENTER). Ids for places that are no longer planned are removed after both requests.

### 5.5 `inbox/InboxActions.kt`
```kotlin
suspend fun rearm(context: Context, database: AppDb = App.graph(context).db, now: Long = System.currentTimeMillis())
```
For every `state = "snoozed"` row: `snoozedUntil > now` → `ExactAlarms.set(context, ACTION_INBOX, id, at)`; otherwise → `unsnooze(context, id, database)`. Idempotent.

### 5.6 `focus/FocusPlan.kt` and `triggers/FocusAlarms.kt`
```kotlin
fun isStale(s: FocusSessionRow, now: Long): Boolean = s.state == "running" && endAt(s) <= now
suspend fun current(context: Context): FocusSessionRow?
```
`current` expires a stale row (same update/cancel path as `fire`, `triggers/FocusAlarms.kt:55-81`), cancels its alarm and notification, and returns null. `start`, `FocusActions` and the screen loader use `current` instead of `running()`.

### 5.7 `triggers/Routines.kt`
```kotlin
internal fun policyFor(running: Boolean): ExistingWorkPolicy =
    if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
```
`schedule` computes `running` from `getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING }` (wrapped in `runCatching`), and uses `policyFor` in both the overnight and clock branches.

### 5.8 `data/ChatRetention.kt` (new) and `data/Db.kt`
```kotlin
object ChatRetention {
    const val DEFAULT_DAYS = 90
    fun cutoff(now: Long, days: Int): Long?          // null when days == 0
    suspend fun prune(db: AppDb, now: Long, days: Int): Int
    /** Uses the "chat_retention" prefs file, key "last_prune"; at most once per 24 h. */
    suspend fun pruneIfDue(context: Context, settings: SettingsStore, db: AppDb, now: Long = System.currentTimeMillis())
}
```
DAO additions:
```kotlin
// The recent window plus every row a feature must not lose: pending/answered questions and
// approvals, branches, working helpers, and auto-answer history. `AnsweredForYou` is fed by this
// same list (ui/screens/Chat.kt:467), so bounding must not hide an old pending card.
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
// Ordinary rows older than the oldest row of the recent window; protected rows are excluded so the
// "show older" button disappears once the window covers all chatter.
@Query("""
    SELECT COUNT(*) FROM chat_items
    WHERE id < COALESCE((SELECT MIN(id) FROM (SELECT id FROM chat_items ORDER BY id DESC LIMIT :limit)), 0)
      AND kind NOT IN ('question','approval')
      AND NOT (kind = 'branch' AND meta NOT LIKE '%"merged":true%')
      AND NOT (kind = 'helper' AND meta LIKE '%"state":"working"%')
      AND meta NOT LIKE '%"autoAnswer"%'
""")
fun olderCount(limit: Int): Flow<Int>
@Query("SELECT * FROM (SELECT * FROM chat_items ORDER BY id DESC LIMIT :limit) ORDER BY id")
suspend fun recentItems(limit: Int): List<ChatItem>
@Query("SELECT * FROM chat_items WHERE kind = 'branch' ORDER BY id")
suspend fun branches(): List<ChatItem>
@Query("SELECT * FROM chat_items WHERE kind = 'helper' ORDER BY id DESC LIMIT :limit")
suspend fun recentHelpers(limit: Int): List<ChatItem>
@Query("SELECT * FROM chat_items WHERE kind = 'activity' AND meta LIKE :like ORDER BY id DESC LIMIT :limit")
suspend fun activityFor(helperId: Long, limit: Int): List<ChatItem> // like = "%\"helper\":$helperId%", exact-filtered in Kotlin
@Query("SELECT * FROM chat_items WHERE id > :after AND id < :before ORDER BY id")
suspend fun itemsBetween(after: Long, before: Long): List<ChatItem>
@Query("SELECT * FROM chat_items WHERE meta LIKE :like ORDER BY id LIMIT :limit")
suspend fun withMetaLike(like: String, limit: Int = 2000): List<ChatItem>
@Query("DELETE FROM chat_items WHERE createdAt < :before AND kind NOT IN ('question','approval') AND NOT (kind = 'branch' AND meta NOT LIKE '%\"merged\":true%') AND NOT (kind = 'helper' AND (meta LIKE '%\"state\":\"working\"%' OR meta LIKE '%\"state\":\"interrupted\"%')) AND meta NOT LIKE '%\"autoAnswer\"%'")
suspend fun pruneItems(before: Long): Int
@Query("DELETE FROM turns WHERE createdAt < :before AND (thread NOT LIKE 'branch-%' OR thread IN (SELECT 'branch-' || id FROM chat_items WHERE kind = 'branch' AND meta NOT LIKE '%\"merged\":true%'))")
suspend fun pruneTurns(before: Long): Int
```

### 5.9 `remote/MediaServe.kt`
```kotlin
private const val READ_TIMEOUT_MS = 25_000
private const val MAX_CONNECTIONS = 4
internal class Gate(private val max: Int) { fun enter(): Boolean; fun leave() }
```
`plain` gains a `503` reason and `Retry-After: 5`. A timeout while reading the head closes the socket without a response.

### 5.10 `tools/FileTools.kt`
```kotlin
internal data class Capped(val bytes: ByteArray, val truncated: Boolean)
internal fun readCapped(input: InputStream, maxBytes: Int): Capped
internal fun pdfTextFrom(raw: ByteArray): String
```
Text output is at most 30,000 chars plus a truncation note; DOCX and PDF output get the same note when their raw read was capped.

### 5.11 `wear/WatchRelayService.kt`
```kotlin
internal fun readAudio(input: InputStream, maxBytes: Int = Limits.AUDIO_MAX_BYTES, timeoutMs: Long = 20_000): ByteArray
```
Runs the blocking read on a worker future; on timeout closes the channel and throws `IOException("The watch went quiet.")`. The call site already runs in the service's background `scope`; keep the `future.get` off the main thread.

### 5.12 `machines/Ssh.kt`
```kotlin
fun open(
    m: Machine, cr: Creds, via: Pair<Machine, Creds>? = null,
    handshakeTimeoutMs: Int = 20_000,
): Session
```
`client(pin, timeoutMs)` sets `timeout = timeoutMs`; after a successful hop/main `auth`, set `timeout = 0` so long commands keep working. `connectTimeout` stays `15_000`.

## 6. Data flow

- **Clock:** UI picker -> `TimeText.clock` -> `HabitRow.preferredTime` / `TriggerRow.spec` -> `LocalTime.parse` / `Routine.parseClock`. All stored values stay ASCII.
- **Habit reminder:** `HabitReminders.syncAll` reads `checkins(habitId, weekStart)` -> `marks` map -> `HabitSchedule.nextSlot(..., marks)` -> slot -> `post` -> notification id. Quota is evaluated per candidate day, so a completed week jumps to the next week.
- **Geofence:** place save / boot -> `Geofences.sync` -> remove all -> split planned vs `fences_registered` -> add fresh with initial trigger, known without -> persist union. `handle()` unchanged.
- **Inbox:** snooze -> row `snoozed` + `ExactAlarms.ACTION_INBOX` -> receiver -> `unsnooze` -> inbox row `new` + notification. Boot -> `Rearm.all` -> `InboxActions.rearm` repeats the same decision.
- **Focus:** start -> `current()` expires a stale row -> insert -> end alarm. Screen load and actions -> `current()`.
- **Routine:** schedule -> state query -> policy -> enqueue. Worker end -> schedule -> append after itself.
- **Chat:** Room -> `ChatDao.chatWindow(window)` -> `ChatScreen`; `olderCount(window)` drives the disclosure, and "show older" doubles the window. Prune runs daily from `Reminders.syncAll` and on boot, never deleting retained kinds.
- **Screenshot:** image item -> `produceState` -> `Dispatchers.IO` -> cache lookup -> bounds decode -> sampled decode -> `ImageBitmap`.
- **Media:** loopback accept -> gate -> `soTimeout` -> handle -> 206/200/503.

## 7. Integrations

- Play Services geofencing (`places/Geofences.kt`) — two `addGeofences` requests instead of one; no API change.
- `AlarmManager` via `ExactAlarms` (`system/Alarms.kt`, `inbox/InboxActions.kt`) — same action and request code, re-armed after boot.
- WorkManager (`triggers/Routines.kt`) — `APPEND_OR_REPLACE` is available in WorkManager 2.10.0.
- SSHJ (`machines/Ssh.kt`) — `SSHClient.timeout` is the socket read timeout; it is set for handshake and reset after auth.
- Wearable Data Layer (`wear/WatchRelayService.kt`) — no wire change; only the local read deadline.
- Room (`data/Db.kt`) — queries only; no schema change.
- Compose resources (`ui/screens/*.kt`) — `stringResource` lookups; translations in `values-*`.

## 8. Business rules

1. A stored clock is always `HH:mm` with ASCII digits; a user sees the same digits regardless of system locale.
2. A one-slot habit alerts once per day; later posts that day update quietly. A multi-slot habit behaves exactly as today.
3. A `times_per_week` habit has no reminder left once the week's completed count reaches `perWeek`; the count resets on the configured week start (default Monday, `Settings.kt:269`).
4. A geofence ENTER is emitted on first registration only. Re-syncs never synthesize an arrival.
5. A snoozed inbox item returns at its `snoozedUntil`; after a reboot that is either a re-armed alarm (future) or an immediate inbox return (past).
6. A focus block is live only while `state == "running"` and `endAt > now`; a paused block is live regardless of wall clock until resumed.
7. A routine reschedule never cancels the execution that requested it.
8. Retention never deletes **unmerged** branch rows (merge/undo), question/approval rows, working/interrupted helpers, or rows carrying `autoAnswer` (Answered for you). Merged branches are not forced into the visible window and age out with retention. A `0` setting disables pruning.
9. The visible chat is bounded and says so; older rows remain on the phone until retention deletes them.
10. Answering anywhere (chat, notification, remote) removes the question from the shade.
11. A screenshot preview is decoded at no more than ~1080 px wide; the full view is unchanged.
12. No screen text is a hardcoded English literal.

## 9. Error handling

- **Locale:** `TimeText` cannot fail; `parseTime`/`parseClock` keep their current fallbacks. A malformed stored value remains a "no time" case, not a crash.
- **Geofence:** if the first (fresh) add fails, do not persist ids and keep the old set; if the second (known) add fails, leave the fresh ids persisted only after both succeed. The method returns the existing failure count.
- **Inbox rearm:** each row is processed in `runCatching`; one bad row cannot stop the others. A past `unsnooze` is idempotent (`state == "snoozed"` guard).
- **Focus:** `current` uses `runCatching` around alarm/notification cancellation; a failure still returns null after the row is expired.
- **Routines:** a failed `getWorkInfosForUniqueWork` defaults to `running = false`, i.e. the old `REPLACE` behaviour, and logs nothing (WorkManager already reports).
- **SSH:** a handshake timeout surfaces as `SshException(UNREACHABLE)` through the existing wrapper; after auth, `timeout = 0` restores the current long-command behaviour. If auth fails, the client is closed.
- **Media:** `SocketTimeoutException` closes the connection silently; over-cap clients get `503`; a missing token still gets `404`.
- **Files:** a capped read returns the bytes read plus `truncated`; the caller appends the note. A malformed PDF/DOCX still returns whatever text was parsed, as today.
- **Watch:** a timeout closes the channel and returns `Heard(id, false, reason)`, which the existing `getOrElse` path already maps (`wear/WatchRelayService.kt:56-82`).
- **Retention:** prune runs in `runCatching`; a failure is retried at the next daily tick and never blocks reminders.
- **Strings:** the checker is the gate; a missing key fails the build step, not the app.

## 10. Security

- No new network surface. `MediaServe` remains loopback-only (`remote/MediaServe.kt:30-42`) and the secret prefix check is unchanged.
- Retention only deletes local rows; it does not touch `linked.db` or the remote mirror.
- SSH credentials handling is unchanged (`machines/Ssh.kt:29`); the new timeout does not log passwords or keys.
- File caps reduce memory-exhaustion exposure from a malicious large share; the content is still untrusted and treated as text.
- No secret is added to strings or prefs. `chatRetentionDays` is a non-secret integer.

## 11. Performance

- D1 removes a parse failure, not a hot path.
- D7 loads at most one week of check-ins per habit sync (a handful of rows).
- D4 keeps the same number of fences, split across two requests on sync only.
- D5 reads only `state = 'snoozed'` rows.
- D6 is one indexed lookup by state (`FocusDao.running()`).
- D9 is the large win: the chat UI stops observing the whole table and the runtime stops materializing it for reports. Queries use existing indexes (`chat_items` primary key, `createdAt`; `turns` primary key). Prune runs at most daily.
- D11–D14 add constants, not polling loops (the watch uses a future + timeout, not a busy loop).
- D16 decodes a preview at ≤1080 px and caches 3 bitmaps, cutting both memory and main-thread work.

## 12. Observability

- Debug builds already log via `android.util.Log`; add one line per prune (`ChatRetention: deleted N items, M turns`), one per geofence split (`fresh=X known=Y`), and one per focus expiry. Do not log message text, credentials, tokens or file paths.
- No new analytics or telemetry; the project has no server.
- Test names are the primary observability for these fixes; each workstream names its test in section 16.

## 13. Migrations

None. `chat_retention_days` is a `SettingsStore` extra (`data/Settings.kt:574-578`), like `inbox_retention_days` (`:261-262`). `ChatRetention` only issues `DELETE`s. The Room schema stays at 11; do not add a column and do not bump the version.

## 14. Implementation steps

Each workstream is independently shippable. Read the cited lines before editing. Follow TDD: add the failing test, watch it fail, implement, watch it pass, then run the full suite.

### A. D1 — locale-safe clock text

| Field | Detail |
|---|---|
| **What** | Add `system/TimeText.kt`; replace every stored/parsed `"%02d:%02d".format(...)` with `TimeText.clock(...)`. |
| **Where** | `system/TimeText.kt` (new), `habits/HabitSchedule.kt:119`, `triggers/Routines.kt:43,68`, `ui/screens/Habits.kt:491,608,619,625`, `ui/screens/Routines.kt:263`. |
| **How** | Object with `clock(Int, Int)` and `clock(LocalTime)` using `Locale.ROOT`. In `HabitSchedule.format`, delegate. In `triggers/Routines.clockSpec` and `weeklyLabel`, delegate. In the two screens, delegate at the four `Habits.kt` points and the one `Routines.kt` point. Leave `Focus.kt:304/308` alone (display-only, not stored). |
| **Why** | `LocalTime.parse` (`habits/HabitSchedule.kt:116-117`) and the ASCII regex (`triggers/Routines.kt:37-40`) reject native digits. |
| **Dependencies** | None. |
| **Validation** | `TimeTextTest` under `Locale("ar","EG")` and `Locale("fa","IR")`: `clock(8, 5) == "08:05"`, `HabitSchedule.normalise/parseTime` round-trips, `Routine.clockSpec/parseClock` round-trips; restore the default locale in `finally`. `./gradlew testDebugUnitTest --tests "*TimeTextTest" --tests "*HabitTimeTest" --tests "*RoutinesTest"`. |

- [ ] Add `TimeTextTest` (fails on the old formatting under `ar-EG`).
- [ ] Add `TimeText.kt` and delegate all eight call sites.
- [ ] Grep for `%02d:%02d` and confirm only display-only code remains (or is delegated).
- [ ] Run the filtered tests, then the full suite.

### B. D3 — one-slot habit alerts on the next day

| Field | Detail |
|---|---|
| **What** | Make `post` set `onlyAlertOnce` only when the stored `last_day` is today. |
| **Where** | `triggers/HabitReminders.kt:223-276` (read at the top, write at `:118`). |
| **How** | `post` only has `context`; read the same prefs the caller uses: `val prefs = context.getSharedPreferences("habits", Context.MODE_PRIVATE)` (`:51` uses this file). Then `val sameDay = prefs.getString("last_day_${habit.id}", null) == date.toString()`. Replace `.setOnlyAlertOnce(slotCount == 1)` at `:268` with `.setOnlyAlertOnce(slotCount == 1 && sameDay)`. Keep the `last_day` write at `:118`; `clearOtherDays` (`:204-217`) removes yesterday's key before the first post, so the first post of a new day alerts. |
| **Why** | A fixed id (`:45`) plus a permanently quiet flag suppresses day 2; the flag should mean "the same day's later slot". |
| **Dependencies** | None. D2 is already implemented; do not change its silencing logic. |
| **Validation** | Extend `HabitReminderFlowTest` with two posts for the same habit id: day 2's `Notification.flags` must not contain `FLAG_ONLY_ALERT_ONCE`; a second post on day 1 must contain it. `./gradlew testDebugUnitTest --tests "*HabitReminderFlowTest"`. |

- [ ] Add the failing assertion using `ShadowNotificationManager`.
- [ ] Apply the one-line flag change.
- [ ] Run the test and the full suite.

### C. D7 — weekly quota stops the reminders

| Field | Detail |
|---|---|
| **What** | Teach the scheduler the week's completed count. |
| **Where** | `habits/HabitPlan.kt:31-34,114-127`; `habits/HabitSchedule.kt:47-67`; `triggers/HabitReminders.kt:63,96-110,156-157,195-201`. |
| **How** | Make the week start helper public (`weekStartDate`). Add `quotaReached`. Add `marks` + `weekStart` parameters to `nextSlot` and skip a candidate day when quota is reached. In `HabitReminders`, build `marks` from `db.habits().checkins(habit.id, HabitPlan.weekStartDate(today, graph.settings.habitWeekStart()).toString())` and pass it to every `nextSlot` call; add `quotaReached` to the `fire` skip at `:96/:104` and the reason at `:105-110`. `ack` passes the same map. |
| **Why** | `applies` cannot see marks; the scheduler can. The UI keeps `applies` (`ui/HomeDigest.kt:35`, `ui/screens/Habits.kt:108`). |
| **Dependencies** | None. `HabitDao.checkins(habitId, from)` already exists (`data/Db.kt:465`). |
| **Validation** | `HabitPlanTest`: 3×/week, three marks in the week, `quotaReached` true, `nextSlot` jumps to next week. `HabitScheduleTest`: marks on Mon/Wed/Fri, `nextSlot` on Fri after the third completion is next Monday. `HabitReminderFlowTest`: no post after the quota. Filtered tests + full suite. |

- [ ] Add failing pure tests for `quotaReached` and `nextSlot(marks=…)`.
- [ ] Implement the plan helpers and thread `marks` through `HabitReminders`.
- [ ] Run the three filtered tests; check the Monday default and the settings override (`Settings.kt:269`).

### D. D4 — geofence initial trigger only on first registration

| Field | Detail |
|---|---|
| **What** | Split planned fences into fresh/known and add them in two requests. |
| **Where** | `places/Geofences.kt:75-107,125-159`; `places/GeofencePlan.kt` (`fenceId`). |
| **How** | Add `splitFences(plans, registered)`. Read `context.getSharedPreferences("places", MODE_PRIVATE).getStringSet("fences_registered", emptySet())`. After removing all, add `fresh` with `.setInitialTrigger(INITIAL_TRIGGER_ENTER)` and `known` with a request that does not call `setInitialTrigger` (default none). Persist each request's ids as soon as that request succeeds (fresh first, then known); drop ids of places no longer planned. Keep the existing cap and empty-plan early return. |
| **Why** | `INITIAL_TRIGGER_ENTER` on every re-add fires ENTER for a device already inside (`places/Geofences.kt:100-103,142`). |
| **Dependencies** | None. |
| **Validation** | New pure `GeofencesSplitTest`: fresh/known partition, stale ids dropped, empty list yields no adds. Manual: save a place while inside it (arrival fires once), resync twice (no arrival). `./gradlew testDebugUnitTest --tests "*Geofence*"`. |

- [ ] Add the failing split test.
- [ ] Implement the split and two requests in both sync paths.
- [ ] Verify the pref is written only after success and stale ids are removed.
- [ ] Run the geofence tests and a manual resync check.

### E. D5 — re-arm inbox snoozes after reboot

| Field | Detail |
|---|---|
| **What** | Add the snoozed query and `InboxActions.rearm`, call it from `Rearm.all`. |
| **Where** | `data/Db.kt:489-504`; `inbox/InboxActions.kt:41-46,77-102`; `system/Alarms.kt:150-166`. |
| **How** | Add `snoozed()` to `InboxDao`. Add `rearm` with the future/past branch from section 5.5. Call `runCatching { InboxActions.rearm(context) }` at the end of `Rearm.all`, next to the geofence/focus re-arms. |
| **Why** | `ExactAlarms` does not survive a reboot; the inbox row is the only durable state. |
| **Dependencies** | None. |
| **Validation** | New `InboxRearmTest` (in-memory Room + Robolectric): future snooze schedules an `ACTION_INBOX` alarm; past snooze becomes `new` and posts a notification; a non-snoozed row is untouched. `./gradlew testDebugUnitTest --tests "*Inbox*" --tests "*AlarmsTest"`. |

- [ ] Add the failing rearm test.
- [ ] Add the DAO query, `rearm`, and the `Rearm.all` call.
- [ ] Run the inbox and alarm tests.

### F. D6 — a stale focus block stops blocking

| Field | Detail |
|---|---|
| **What** | Add `FocusPlan.isStale` and `FocusAlarms.current`; use `current` in `start`, the screen load and `FocusActions`. |
| **Where** | `focus/FocusPlan.kt:26,79-100`; `triggers/FocusAlarms.kt:39-52,55-81,84-107,204-290`; `MainActivity.kt` focus load; `ui/screens/Focus.kt` receives `FocusUi`. |
| **How** | Implement `isStale` and `current` as in section 5.6. `start` calls `current(context)`; if null, insert. `FocusActions` pause/resume/extend/stop call `current` and no-op if null. Load `FocusUi` with `current`. `rearm(boot = false)` expires an overdue running row instead of arming at `now`. |
| **Why** | `running()` includes `running` and `paused` without an `endAt` check (`data/Db.kt:474`); a lost end alarm leaves a permanent zombie. |
| **Dependencies** | None. |
| **Validation** | `FocusPlanTest`: `isStale` true only for running + past end; false for paused and future. `FocusFlowTest`: insert a running row with `endAt` in the past, call `start`, assert a new id and the old row expired. `FocusToolsTest`: pause on a stale row returns null/no-op. Filtered + full suite. |

- [ ] Add the failing pure and flow tests.
- [ ] Implement `isStale`/`current` and route all entry points through it.
- [ ] Run the focus tests.

### G. D15 — a reschedule appends to the running routine

| Field | Detail |
|---|---|
| **What** | Choose `APPEND_OR_REPLACE` while the unique work is RUNNING. |
| **Where** | `triggers/Routines.kt:149-182` (both branches), `:272/:312` (callers). |
| **How** | Add `policyFor`. In `schedule`, compute `running` once from `getWorkInfosForUniqueWork(name(t.id))`, wrapped in `runCatching { … }.getOrDefault(false)`, and pass `policyFor(running)` to both `enqueueUniqueWork` calls. Keep `UPDATE` for periodic work and keep the explicit cancel paths. |
| **Why** | `REPLACE` from inside the running worker cancels the worker that is trying to schedule the next run (`:272/:312`). |
| **Dependencies** | None. |
| **Validation** | `RoutinesTest`: `policyFor(true) == APPEND_OR_REPLACE`, `policyFor(false) == REPLACE`; a WorkManager test (if `WorkManagerTestInitHelper` is already used) enqueues a running work and asserts the next request is appended. Filtered + full suite. |

- [ ] Add the failing policy test.
- [ ] Apply `policyFor` in both branches.
- [ ] Run the routine tests and confirm no `REPLACE` remains in the overnight/clock paths.

### H. I/O resilience — D11, D12, D13, D14

#### H1. D11 — SSH handshake bound
| Field | Detail |
|---|---|
| **What** | Add a handshake-only read timeout, then reset it to `0` after auth. |
| **Where** | `machines/Ssh.kt:54-70,76-94,127-141`. |
| **How** | `HANDSHAKE_TIMEOUT_MS = 20_000`; `client(pin, timeoutMs)` sets `timeout = timeoutMs`; `open(m, cr, via, handshakeTimeoutMs = HANDSHAKE_TIMEOUT_MS)` passes it. After the hop and main `auth` succeed, set `c.timeout = 0`. Keep `connectTimeout = 15_000`. |
| **Why** | `timeout = 0` means a silent peer blocks auth forever; a global timeout would break long commands with no output. |
| **Dependencies** | None. |
| **Validation** | New `SshHandshakeTimeoutTest`: a `ServerSocket` accepts and stays silent; `Ssh.open(machine, Creds(password="x"), null, handshakeTimeoutMs = 300)` throws `SshException` with `UNREACHABLE` in < 3 s. `./gradlew testDebugUnitTest --tests "*Ssh*"`. |

- [ ] Add the failing silent-socket test.
- [ ] Implement the parameter and reset.
- [ ] Run the SSH test.

#### H2. D12 — MediaServe bounded
| Field | Detail |
|---|---|
| **What** | Add `soTimeout`, a 4-connection gate, and `503`. |
| **Where** | `remote/MediaServe.kt:30-42,57-111,125-134`; `remote/MediaFiles.kt:60,89,100,106`. |
| **How** | Set `socket.soTimeout = READ_TIMEOUT_MS` before `handle`. Wrap accepts in `Gate(4)`: over-cap writes `503` + `Retry-After: 5` and closes; `leave()` in `finally`. Extend `plain` for `503`. Catch `SocketTimeoutException` and close silently. |
| **Why** | A loopback client can open unlimited threads and hold them with no bytes; the head read is otherwise unbounded only by 8192 chars. |
| **Dependencies** | None. |
| **Validation** | `MediaGateTest` pure enter/leave; `MediaServeConcurrencyTest` with `MediaFiles(tempDir)` + a fake `ask`, opens 5 sockets, asserts one `503`; `MediaRangeTest`/`MediaHoldTest` still pass. |

- [ ] Add the failing gate and concurrency tests.
- [ ] Implement the gate, timeout and 503.
- [ ] Run all media tests.

#### H3. D13 — capped file reads
| Field | Detail |
|---|---|
| **What** | Read at most 64 KB of text, 256 KB of DOCX XML, 8 MB of PDF; append an honest note. |
| **Where** | `tools/FileTools.kt:62-97,157-173`. |
| **How** | Add `readCapped` and `pdfTextFrom`. Replace the text `readBytes()` (`tools/FileTools.kt:71`), the DOCX `readBytes()` (`:91`), and the PDF `readBytes()` (`:159`). Keep `copyTo`/`keepCopy` as streaming copies (they never hold the file in memory). Append "(the file is larger than X; only the first part was read)" once. |
| **Why** | The current code allocates the whole file before `.take(30_000)`; a shared file can be hundreds of MB. |
| **Dependencies** | None. |
| **Validation** | `FileToolsCapTest`: `readCapped` returns at most `maxBytes`, flags truncation, and does not throw on a split UTF-8 sequence; `pdfTextFrom` parses a tiny synthetic PDF stream; `read` output ends with the note when capped. Filtered + full suite. |

- [ ] Add the failing cap tests.
- [ ] Implement the helper and the three call sites.
- [ ] Run the file tests.

#### H4. D14 — watch read deadline
| Field | Detail |
|---|---|
| **What** | Bound the blocking audio read at 20 s and close the channel on timeout. |
| **Where** | `wear/WatchRelayService.kt:55-88`. |
| **How** | Add `readAudio` on a shared worker executor with `future.get(20_000, MILLISECONDS)`; on `TimeoutException`, close the channel via `client.close(channel)` and throw `IOException`. Use the existing `getOrElse` mapping to `Heard(false, reason)`. |
| **Why** | `input.read(buf)` has no deadline; a stalled watch holds the coroutine and the service. |
| **Dependencies** | None. |
| **Validation** | `WatchAudioReadTest`: a fake `InputStream` blocks until `close()`, `readAudio(..., timeoutMs = 100)` throws within ~1 s and the fake records the close; a normal stream returns the bytes. Filtered + full suite. |

- [ ] Add the failing fake-stream test.
- [ ] Implement `readAudio` and the channel close.
- [ ] Run the watch tests.

### I. D9 — chat retention and bounded reads

| Field | Detail |
|---|---|
| **What** | Configurable retention, a daily prune, bounded DAO queries, and a bounded chat window. |
| **Where** | `data/Settings.kt:261-262,574-578`; `data/Db.kt:326-359,489-504`; `data/ChatRetention.kt` (new); `agent/AgentRuntime.kt:291,309,339,730,747,994,1004,1700`; `MainActivity.kt:263`; `ui/screens/Chat.kt` list header; `ui/screens/Settings.kt:687-704`; `triggers/Reminders.kt:297`. |
| **How** | 1) Add `chatRetentionDays()`/`setChatRetentionDays` (default 90, `0` = forever, `coerceIn(0, 3650)`). 2) Add the `ChatRetention` object and the DAO queries from section 5.8; `pruneIfDue` uses a `chat_retention` pref file, key `last_prune`, and a 24 h guard. 3) Launch it fire-and-forget on `App.graph(context).scope` after the notification prune in `Reminders.syncAll` (`triggers/Reminders.kt:297`) so the reminder lock is not held for a delete, and call it in `Rearm.all`. 4) Replace the runtime whole-table reads: `branches()`, `activityFor`, `itemsBetween`, `recentHelpers(10)`, `withMetaLike` + exact JSON filter. Keep `snapshotConversation` whole (`:1873`). 5) `MainActivity` holds `var window by remember { mutableStateOf(400) }` and collects `chat().chatWindow(window)`, which keeps questions/approvals, unmerged branches, working helpers and auto-answer rows regardless of age; collect `chat().olderCount(window)` for the disclosure and pass `onShowOlder = { window += 400 }` + `olderHidden = older > 0` to `ChatScreen` (add optional parameters with defaults, `ui/screens/Chat.kt:255`); render a top "Show older messages" button when `olderHidden`. 6) Add a "Chat history" subsection below the inbox block (same Settings screen, reusing the `ChoiceChips` pattern at `ui/screens/Settings.kt:687-704`), using the `settings_chat_retention_*` keys from section 17.2. |
| **Why** | The chat table and its readers grow without bound; the UI observes every row (`MainActivity.kt:263`). |
| **Dependencies** | None (Settings extra, no migration). |
| **Validation** | `ChatRetentionTest`: cutoff for 90/0, prune preserves branch/question/working-helper/autoAnswer rows and deletes old plain rows; `ChatRetentionDaoTest` with in-memory Room; `ChatWindowTest` (or the existing `ChatLimitDisclosureTest`) asserts the window and the older button; `NewChatTest`/`ResendTest`/`BranchingTest` unchanged. Filtered + full suite. |

- [ ] Add failing pure/DAO retention tests: keep question/approval, unmerged branch, working helper and autoAnswer rows; prune old plain rows and merged-branch rows.
- [ ] Add the settings, DAO queries and `ChatRetention`.
- [ ] Rewire `AgentRuntime` and `MainActivity`; add the disclosure.
- [ ] Add the Settings row.
- [ ] Run the chat, retention and settings tests; confirm no whole-table read remains in the named runtime lines.

### J. D10 + D16 — notification clear and sampled screenshots

#### J1. D10 — verify and hoist the clear
| Field | Detail |
|---|---|
| **What** | Clear the question notification before the remote early-return. |
| **Where** | `agent/AgentRuntime.kt:1080-1116`; `system/Phone.kt:127,135-143`. |
| **How** | Add `com.past9.phoneaos.system.AndroidPhone.clear(context, itemId)` as the first statement of `answer`, then delete the duplicate inside the coroutine. Keep the remote `return` and the local meta update unchanged. |
| **Why** | The local path already clears (`:1088`), but the remote path returns at `:1081`; the shade copy can survive a remote answer. |
| **Dependencies** | The dirty tree already has `clear`; verify it before editing. |
| **Validation** | Extend `ReplyNotificationTest` and `RemoteReplyNotificationTest`: after `answer`, `ShadowNotificationManager` has no notification with the question id. Filtered + full suite. |

- [ ] Confirm the current working-tree behaviour with the existing tests.
- [ ] Hoist the clear and remove the duplicate.
- [ ] Run both reply tests.

#### J2. D16 — sampled preview decode
| Field | Detail |
|---|---|
| **What** | Decode the card preview at ~1080 px with a 3-entry cache; keep the full view on Coil. |
| **Where** | `ui/screens/Chat.kt:1276-1325`. |
| **How** | Add `internal fun sampleSize(width, height, target = 1080)` and a synchronized `LinkedHashMap` LRU keyed by `path:length:lastModified`. In the `produceState`, keep the whole load in `withContext(Dispatchers.IO)`: check `exists`, read bounds with `inJustDecodeBounds`, decode with `inSampleSize`, cache the `Bitmap`/`ImageBitmap`. Leave `FullImage`/`ChatImage` untouched. |
| **Why** | The preview currently decodes full size and re-decodes on recomposition; the exists check is already off-main, so only sampling and caching remain. |
| **Dependencies** | None. |
| **Validation** | `ScreenshotSampleTest`: `sampleSize(4000, 3000, 1080) == 2` (or the largest power of two that keeps ≥1080), `sampleSize(800, 600, 1080) == 1`; cache evicts a fourth entry; a Robolectric decode of a generated PNG yields `width <= 1080`. Filtered + full suite. |

- [ ] Add the failing pure sample/cache tests.
- [ ] Implement the sampled loader.
- [ ] Run the screenshot tests.

### K. D17 — move the two screens to resources

| Field | Detail |
|---|---|
| **What** | Add `answered_*` and `paypal_*` keys to the base strings and every locale; replace all literals; allowlist `PayPal`. |
| **Where** | `app/src/main/res/values/strings_screens.xml`; all `values-*/strings_screens.xml` (or the locale's existing split file); `ui/screens/AnsweredForYou.kt:42-100`; `ui/screens/PayPalConnect.kt:32-67`; `scripts/translation-allowlist.txt`. |
| **How** | Add the keys listed in section 17.2 with the current English text; replace each literal with `stringResource(R.string.…)` (composables) or `context.getString(…)`. In `AnsweredForYou`, the error strings live inside `LaunchedEffect`, where `stringResource` cannot be called: capture `val context = LocalContext.current` before the effect and use `context.getString(...)` there. Add `PayPal` to the allowlist. Translate the keys for every locale; keep `%s`/`%d`, HTML and `\'` intact. |
| **Why** | The checker requires key parity and flags English in Latin locales; these two screens currently bypass the resource system entirely. |
| **Dependencies** | None. |
| **Validation** | `python scripts/check-translations.py` green; `./gradlew testDebugUnitTest` green; grep the two files for `Text("` and confirm only resource lookups remain (brand names may stay as data). |

- [ ] Add the base keys and replace the literals (screen compiles).
- [ ] Add the allowlist entry.
- [ ] Translate all locales and run the checker.
- [ ] Run the full suite.

## 15. Risks

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| A stored clock still contains native digits from an old install. | Low | Medium | `parseTime`/`parseClock` keep their current fallback; the fix prevents new bad writes. Do not attempt a data migration in this batch. |
| The D3 `last_day` read races the `clearOtherDays` cleanup. | Low | Medium | `post` reads the pref immediately before building; `clearOtherDays` runs earlier in the same sync; a null value means "new day" and alerts. Test both orders. |
| D4 false negatives: a genuinely new place added during the same sync as a resync. | Low | Medium | The split is by persisted id; a new place is fresh and gets the initial trigger. Test fresh+known in one plan set. |
| D5 posts several notifications at boot after a long downtime. | Medium | Low | Only past snoozes return, each with the existing id; `unsnooze` is idempotent. Accept for this batch; note in the PR. |
| D6 expires a session the user paused at the exact end time. | Low | Medium | `isStale` only applies to `state == "running"`; paused rows are untouched (`FocusPlan.remainingMs` uses `pausedAt`). |
| D7 quota uses the wrong week start. | Medium | Medium | Pass `settings.habitWeekStart()` (`Settings.kt:269`, default Monday) and test with a non-Monday start. |
| D9 prune deletes a row a feature still needs. | Medium | High | The SQL preserves `branch`, `question`, working/interrupted helpers and `autoAnswer`; the DAO test asserts each. Retention defaults to 90 days and can be set to 0. |
| D9 bounded window hides a message the user expects, or an old pending question. | Medium | High | `chatWindow` always includes questions/approvals, unmerged branches, working helpers and auto-answer rows; only ordinary chatter is windowed. The window starts at 400, doubles with one tap, and `olderCount` drives an accurate disclosure. |
| D11 handshake timeout breaks a slow keyboard-interactive auth. | Low | Medium | 20 s is generous; the reset to 0 keeps post-auth commands unchanged. The test uses 300 ms to stay fast. |
| D12 `503` breaks the desktop client. | Low | Medium | `MediaRangeTest`/`MediaHoldTest` stay green; the desktop already treats non-2xx as a failed fetch and can retry. |
| D13 truncating a PDF mid-stream loses text silently. | Medium | Medium | The note says the file was larger; the parser returns what it could read; test a synthetic stream. |
| D14 closing the channel races a valid final chunk. | Low | Medium | The timeout is 20 s of inactivity; a normal take finishes far sooner. The close is in the timeout branch only. |
| D15 `APPEND_OR_REPLACE` runs the queued routine twice after a time edit. | Low | Low | The unique name and the existing `ensureScheduled` guard bound it; the appended request carries the new delay. |
| D16 the 1080 px preview looks soft on a tablet. | Low | Low | The card is capped at 420 dp; full view is Coil. Raise the target if the screenshots look soft. |
| D17 translation volume causes placeholder errors. | Medium | Medium | The checker catches placeholders/HTML; translate file by file and run it after each locale. |
| The dirty working tree conflicts with the plan's line numbers. | High | Medium | Read the cited lines before editing; prefer symbols over line numbers. The plan's D10/D16 sections explicitly account for the dirty tree. |

## 16. Test strategy

- **Unit/pure:** `TimeTextTest`, `HabitPlanTest`, `HabitScheduleTest`, `GeofencesSplitTest`, `FocusPlanTest`, `ChatRetentionTest`, `ScreenshotSampleTest`, `SshHandshakeTimeoutTest`, `MediaGateTest`, `FileToolsCapTest`, `WatchAudioReadTest`, `RoutinesTest` policy case.
- **Robolectric/in-memory Room:** `HabitReminderFlowTest` (notifications), `InboxRearmTest`, `FocusFlowTest`, `ChatRetentionDaoTest`, `MediaServeConcurrencyTest`, `ReplyNotificationTest`/`RemoteReplyNotificationTest`, `ChatWindowTest`/`ChatLimitDisclosureTest`.
- **Existing suites that must stay green:** `NewChatTest`, `ResendTest`, `BranchingTest`, `ChatClearTest`, `RuntimeTest`, `SurviveTest`, `FocusToolsTest`, `HabitTimeTest`, `RoutineReminderTest`, `RoutineToolsTest`, `MediaRangeTest`, `MediaHoldTest`, plus the wear module tests.
- **Commands:**
  ```bash
  ./gradlew testDebugUnitTest
  python scripts/check-translations.py
  ```
- **Manual checks (device, not CI):** geofence first-entry vs resync; reboot with a future snooze; one-slot habit across midnight; a stale focus row after force-stop; chat "show older" at 400 rows; SSH to a slow host; two parallel media fetches plus over-cap clients.
- **No screenshot baselines are required** for D17; the existing Compose tests cover the two screens structurally. If a screen test exists, update its text assertions to the resources.

## 17. Acceptance criteria

### 17.1 Per item
- **D1:** `TimeText` produces ASCII `HH:mm` under `ar-EG`/`fa-IR`; habit and routine specs round-trip; no `"%02d:%02d".format` remains in stored/parsed paths.
- **D3:** day 2's single-slot notification alerts; a same-day second slot is quiet; D2's silencing still re-arms the next day.
- **D4:** a resync while inside a place produces no ENTER; the first registration still does; the pref persists and stale ids are dropped.
- **D5:** after `Rearm.all`, future snoozes have an alarm and past snoozes are back in the inbox; non-snoozed rows untouched.
- **D6:** a running row past `endAt` is expired by `start`, the screen and every action; a paused row is untouched.
- **D7:** a 3×/week habit posts no reminder after the third completion and resumes next week; a non-Monday week start is honored.
- **D9:** retention is configurable (30/90/180/keep), prune preserves branch/question/working-helper/autoAnswer rows, the UI window is 400 with a working "show older", and the named runtime reads are bounded.
- **D10:** answering locally or remotely removes the notification; the chosen option is not overwritten.
- **D11:** a silent SSH peer fails in ~20 s (300 ms in the test), and a long quiet command still works after auth.
- **D12:** at most 4 concurrent connections; excess gets `503`; idle sockets time out at 25 s.
- **D13:** text/DOCX/PDF reads are capped with a note; no branch reads a whole large file into memory.
- **D14:** a stalled watch read fails at 20 s, closes the channel, and reports a reason.
- **D15:** rescheduling while running appends; the running work is not cancelled.
- **D16:** the preview decodes at ≤1080 px, off-main, with a 3-entry cache; the full view is unchanged.
- **D17:** no hardcoded English in the two screens; every locale has the keys and passes the checker.

### 17.2 String keys for D17
`answered_load_failed`, `answered_title`, `answered_loading`, `answered_retry`, `answered_empty`, `answered_approved`, `answered_declined`, `answered_undone`, `answered_not_connected`, `answered_undo_failed`, `answered_undoing`, `answered_undo`, `answered_no_undo`, `answered_close`, `paypal_title`, `paypal_subtitle`, `paypal_on`, `paypal_description`, `paypal_remove`, `paypal_sandbox`, `paypal_instructions`, `paypal_client_id`, `paypal_secret`, `paypal_checking`, `paypal_connect`, `chat_show_older`, `settings_chat_retention`, `settings_chat_retention_note`, `settings_chat_retention_keep`, `settings_chat_retention_30`, `settings_chat_retention_90`, `settings_chat_retention_180`.

## 18. Final checklist

- [ ] All 15 items are checked against section 17.1.
- [ ] `./gradlew testDebugUnitTest` is green, and the new tests genuinely failed before the change.
- [ ] `python scripts/check-translations.py` is green.
- [ ] No Room schema version change and no new dependency (`git diff app/schemas`, `gradle/libs.versions.toml`).
- [ ] No generated file was edited (`app/src/main/jniLibs/`, runtime packs, `cacert.pem`).
- [ ] No `targetSdk` change and no lint suppression added.
- [ ] The D10/D16 working-tree changes were verified, not duplicated.
- [ ] Each workstream is one commit with a message naming the item(s), e.g. `Habits: keep one-slot alerts across days (D3)`.
- [ ] Manual checks from section 16 are run on a device where the feature exists (geofence, reboot, focus, watch, media).
- [ ] The plan's "Decisions to veto" defaults were either accepted or flipped before implementation started.
