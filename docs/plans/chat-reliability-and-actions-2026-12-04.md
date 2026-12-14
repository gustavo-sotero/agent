# Plan: Chat reliability, retry, message actions and quiet background work

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-12-04
- **Scope:** TODO #38 (no stuck "Thinking/Working"), #33 (Retry/Regenerate reuse the turn and its attachments), #32 (actions on the user's own message), #35 (text selection in bubbles), #36 (no raw JSON in triage/watcher notifications) — phone `app` module only.

## Decisions to veto

- **Regenerate only on the latest exchange.** Older answers keep Copy/Share, no Regenerate. Flip: allow it anywhere and append a second answer instead of replacing.
- **Delete uses Undo (10 s), not a confirm dialog.** Flip: require a confirm sheet before deleting.
- **Watchdog numbers: 4 min without progress, 45 min absolute, 6 identical tool calls.** Flip: change the three constants in `AgentLoop` / `TurnWatchdog`.
- **Retry continues the failed turn** (it reuses the partial tool work already in the transcript). Flip: make Retry drop that exchange's transcript rows and start it over.
- **User message actions open from a three-dot button**, not long-press, so long-press stays with text selection. Flip: use `combinedClickable` long-press and drop selection on user bubbles.
- **Watcher fire notifies with the script's own `message`**, not with the model's answer. Flip: notify with the model's first human sentence instead.
- **Inbox triage posts no chat message and notifies once** with the first triaged item's title and its `why`; no notification when `why` is blank. Flip: keep one notification per triaged item.

## 1. Context

The five items share one area: the main chat turn and the background runs that report into it.

- The tool loop has no time bound: `AgentLoop` defaults to `maxSteps = Int.MAX_VALUE` (`agent/AgentLoop.kt:47-53`) and waits for `provider.complete(...)` (`:75`) or a tool's `run(...)` (`:92-103`) for as long as either takes. `AgentStatus` is only returned to idle in the turn's `finally` (`agent/AgentRuntime.kt:1164-1168`, `lineEnded` at `:959-962`), so a silent provider leaves "Thinking" on screen forever (TODO #38).
- Provider HTTP waits are bounded per call (`connectTimeout(20s).readTimeout(180s).writeTimeout(60s)`, `agent/Providers.kt:20-22`), but `postJson` issues a blocking `http.newCall(req).execute()` (`:25-44`): cancelling the coroutine does not cancel the socket, and nothing bounds a single call from the turn's point of view.
- A question pauses the turn by awaiting a `CompletableDeferred` (`AgentRuntime.kt:1852-1868`) after setting the label to "Waiting for you" (`:1858`); a watchdog must not count that wait.
- Retry and Regenerate both go through `runtime.send(text)` (`MainActivity.kt:1109-1113`, `:1115-1119`). `send` → `admit` inserts a **new** user `ChatItem` (`AgentRuntime.kt:723-724`) and `runTurn` appends a new user turn (`:1139-1140`). `regenerationPrompt` picks the previous user row and nothing else (`ui/ChatWindow.kt:66-68`). Attachments live only in the user row's meta (`images`, `files`) and in the text's embedded document block built at `MainActivity.kt:1077-1080`, so `send(text)` loses them and duplicates the bubble (TODO #33).
- `UserBubble` receives only the item (`ui/screens/Chat.kt:469`, definition `:870-909`); the response sheet exists only for agent rows (`:470-471`, `:532-559`, `AgentMessage` at `:995-1019` with a 48 dp `MoreHoriz` button). No bubble text is inside a `SelectionContainer` (`UserBubble` `Text` at `:900`; agent `Markdown` at `:1006`), and `Markdown` already accepts a `modifier` (`ui/Markdown.kt:36`).
- Turn errors are already first-class rows: `kind = "notice"` with `meta.error = true` (`Chat.kt:563-564`), rendered as `TurnError` with a Retry action (`:571-580`) using `ErrorState` (`ui/Components.kt:321-330`).
- `runBackground` posts the model's raw output as an `agent` chat row and announces its first non-blank line (`AgentRuntime.kt:1678-1679`); `announce` (`:1693-1696`) either rings the routine reminder or calls `phone.notify`. `InboxTriage` calls it with a prompt whose answer **is a JSON array** (`inbox/InboxTriage.kt:41-43`, prompt `:98-107`, parser `:112-136`), so the chat and the notification show `[{"id":1,...}]`. `Watchers.tick` calls it for a fire and for a script repair (`triggers/Watchers.kt:60-84`) with the same effect.
- `Phone.notify` renders whatever body it is given (`system/Phone.kt:33-54`); it has no idea that some callers hand it machine text.
- `turns` has no link to the chat row of its exchange: `TurnRow(id, thread, json, createdAt)` only (`data/Db.kt:32-38`). Regenerate and delete therefore cannot address "the model rows of this exchange" without a new column.
- The Room schema is version 9 with additive, defaulted migrations 5→6 … 8→9 (`data/Db.kt:498-506`, `:522-581`); `Schema9MigrationTest` is the model for an upgrade test.

## 2. Goal and Non-Goals

**Goal.** A turn that stops making progress always ends in a visible, localized failure with Retry, inside a bounded time, leaving the status clean — for chat turns, helpers, branches and background runs. Retry and Regenerate reuse the user's own row, keeping text, photos and documents, without creating a second bubble or a second answer. The user's messages get the same action sheet as the agent's (copy, resend, quote, delete with undo), and any bubble's text can be selected and copied. Background runs that exist to feed code stop posting raw output; when they notify, the notification is built from human fields.

**Non-goals.**
- No streaming, no provider-level retry policy change beyond making cancellation real.
- No watchdog inside the subscription engines themselves (`SubscriptionEngine` flows): those get an absolute ceiling around the collection only, because their progress events are not consumed by `AgentLoop`.
- No editing of a sent message (TODO M2), no reply-from-notification (M3), no new inbox behaviour beyond notification text (the manual inbox screen is untouched).
- No visual redesign of the chat.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | Add `TurnWatchdog` (stall + ceiling) in `AgentLoop`, not in each runtime caller | evidence `AgentRuntime.kt:1113-1169`, `:1645-1686`, `:1515-1591`; `AgentLoop.kt:56-114` | Per-caller `withTimeout` | Every API-key turn (chat, branch, helper, routine, watcher) runs through `AgentLoop`; one guard covers all, and the limits are constructor defaults. |
| D2 | Stall limit 4 min of no progress; absolute ceiling 45 min; 6 identical tool calls in a row | judgment, tuned against `Providers.kt:20-22` (180 s read) | 2 min / 10 min / 3 repeats | The stall limit must sit above the provider read timeout so it only fires when the provider is truly stuck; 45 min keeps a legitimate long tool-driven turn alive. |
| D3 | Progress = step start, provider reply, tool start, tool finish, and any `Said` event; a paused question resets the stall clock on resume | evidence `AgentLoop.kt:73-110`, `AgentRuntime.kt:1852-1868` | Count wall time only | The user's own unanswered question must not be treated as a stall. |
| D4 | `postJson` switches from `execute()` to `enqueue` + `suspendCancellableCoroutine` | evidence `Providers.kt:25-44` | Leave it; rely on the watchdog | Without real cancellation the watchdog would report a failure while an OkHttp thread keeps a dead call alive for up to 180 s; cancelled calls must release their socket. |
| D5 | Add `turns.chatId` (schema 10) linking every model row of an exchange to its opening chat row | evidence `Db.kt:32-38`, `:498-506` | Match user text in the transcript | Text matching breaks with duplicate messages; a column makes Regenerate and Delete exact and is additive/defaulted. |
| D6 | `runTurn` gains a `resend` mode: no new chat bubble, RETRY continues the loaded transcript, AGAIN drops the group's turns and re-asks | evidence `AgentRuntime.kt:1113-1169`, `ChatWindow.kt:66-68` | Keep calling `send(text)` | Reusing the row is the only way one bubble and one answer survive; the transcript stays consistent because the group is addressed by `chatId`. |
| D7 | Regenerate is offered only on the latest answer of the main line; older answers show Copy/Share | product-visible, `default — vetoable` | Regenerate anywhere | Replacing an old answer is only unambiguous when nothing follows it; a mid-history replace would need a rewrite of later turns. |
| D8 | Delete removes the visible exchange (the user row and the rows up to the next user row) and its `chatId` turns, with Undo for 10 s | product-visible, `default — vetoable`; evidence `AppNotice.say(text, action, durationMs, onAction)` `Sheets.kt:231-247` | Confirm dialog | The app already prefers undo over confirmation (`ui_undo` exists) and a delete of one's own message is cheap to reverse. |
| D9 | `resend` refuses while a turn, a helper or a question is active | evidence `AgentRuntime.kt:980-988` (`stop` clears `mainQuestions`), `:1852-1868` | Queue behind the running turn | Two model loops writing the same transcript would interleave; refusing is honest and cheap. |
| D10 | The user action sheet opens from a 40 dp three-dot button in the bubble's meta row | product-visible, `default — vetoable`; evidence `Chat.kt:1006-1016` | Long-press on the bubble | `SelectionContainer` owns long-press; a visible control is testable and accessible. |
| D11 | Copy takes the bubble's visible text (document/share blocks trimmed); media-only messages hide Copy | evidence `Chat.kt:870-909` (the same trim), `Outgoing.label` | Copy the raw row | The user asked to copy what they see. |
| D12 | Quote writes `> <name>: <excerpt>` into the composer draft and focuses it (excerpt ≤ 280 chars, one `>` per line) | evidence composer draft callback `ChatScreen(onDraft)`, `composerFocus` | New "reply" state in the message model | A quote is just text; no schema, no reply graph. |
| D13 | `runBackground(post = Post.CHAT_AND_NOTIFY | NONE)`; `NONE` neither posts nor announces | evidence `AgentRuntime.kt:1678-1679` | A boolean `quiet` | An enum names the behaviour at each call site and leaves room for a future "notify only". |
| D14 | `humanLine(raw)` returns null for JSON (`{`/`[` or a parseable object/array), otherwise the first non-blank line with markdown stripped | evidence `InboxTriage.kt:112-136`, `Phone.kt:33-54` | Sanitize inside `Phone.notify` | The runtime knows which runs are machine-consumed; `Phone` stays a renderer. |
| D15 | Inbox triage posts nothing and notifies once from `Advice` (first item's title + its `why`); invalid JSON logs and notifies nothing | product-visible, `default — vetoable` | Notify per item | One batch is one event; `why` is the only human field that survives parsing (`task` is already applied silently). |
| D16 | Watcher fire runs quietly and notifies with the script's `message`; a repair notifies only when the model returned text | evidence `Watchers.kt:60-84` (contract `:20-27`), `:37-57` | Keep announcing the model answer | The script's `message` is written for the user; the model's answer is a work log. |
| D17 | Helpers and branches inherit the watchdog; helpers keep `maxSteps = 120` | evidence `AgentRuntime.kt:1515-1591` | Separate limits per role | Same failure mode, same guard; the step cap already exists. |
| D18 | Subscription turns and subscription background runs get only an absolute ceiling via `withTimeout` | judgment | Full stall detection over the flow | Their progress is a flow of events outside `AgentLoop`; a ceiling still guarantees an end. |

Every `default — vetoable` row above is listed in **Decisions to veto** with its flip path.

## 4. Architecture

```mermaid
flowchart TB
    subgraph Chat turn
        RT[AgentRuntime.runTurn] -->|history + system prompt| LOOP[AgentLoop.run]
        LOOP -->|guarded call| WD[TurnWatchdog]
        LOOP -->|provider.complete| PR[LlmProvider.postJson]
        LOOP -->|tool.run| TOOL[Tool]
        WD -->|TurnStalled| RT
        RT -->|notice meta.error + detail| UI[Chat.kt TurnError + Retry]
        UI -->|onRetryTurn| RS[AgentRuntime.resend]
        RS -->|chatId group| RT
    end
    subgraph Own message
        UB[UserBubble] -->|three dots| SHEET[ChoiceSheet: copy / resend / quote / delete]
        SHEET -->|delete| DEL[AgentRuntime.deleteTurn]
        DEL -->|undo| REST[restoreTurn]
    end
    subgraph Background
        INB[InboxTriage] -->|Post.NONE| RB[AgentRuntime.runBackground]
        WAT[Watchers.tick] -->|Post.NONE| RB
        INB -->|human fields| NOTIFY[Phone.notify]
        WAT -->|script message| NOTIFY
    end
```

New files:

- `app/src/main/java/com/past9/phoneaos/agent/TurnWatchdog.kt` — the clock, the three limits and `TurnStalled`.
- `app/src/main/java/com/past9/phoneaos/agent/HumanLine.kt` — `humanLine(raw)` and the triage notification text builder (pure, testable).

Changed files: `agent/AgentLoop.kt`, `agent/Providers.kt`, `agent/AgentRuntime.kt`, `agent/Model.kt` (only if the doc block helper lives there — not expected), `data/Db.kt`, `ui/ChatWindow.kt`, `ui/screens/Chat.kt`, `MainActivity.kt`, `inbox/InboxTriage.kt`, `triggers/Watchers.kt`, the `values*/strings_*.xml` files, and tests.

Decomposition rationale: the watchdog is a pure clock with no Android and no coroutines, so it is unit-tested directly; `AgentLoop` owns the guard because it owns the calls being guarded; the runtime only translates the failure into a row and a localized line; the UI only renders it. Retry/Regenerate live in the runtime because only it can write the transcript; the screen stays a renderer with callbacks. Background quieting is a parameter of the one function that posts, not a flag checked by each caller.

## 5. Contracts

### 5.1 `agent/TurnWatchdog.kt` (new)

```kotlin
enum class Stall { NO_PROGRESS, TOO_LONG, REPEATED }

class TurnStalled(
    val stall: Stall,
    /** Human, English, already specific: "no progress for 4 min", "ran longer than 45 min". */
    val detail: String,
) : Exception(detail)

/**
 * The clock of one turn. Progress is an explicit pulse; time spent waiting for the user does not count, and the
 * ceiling is extended by exactly the paused time so a question does not eat the turn's budget.
 */
class TurnWatchdog(
    val stallMs: Long = 4 * 60_000,
    val ceilingMs: Long = 45 * 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun start(now: Long = clock())
    fun pulse(now: Long = clock())
    fun pause(now: Long = clock())
    fun resume(now: Long = clock())
    fun stall(now: Long = clock()): Stall?   // NO_PROGRESS or TOO_LONG, ceiling checked first
    fun startedAt(): Long
}
```

Rules: `pulse()` moves `lastProgress`; `pause()` records `pausedAt` once; `resume()` shifts `startedAt` and `lastProgress` forward by the paused duration and clears `pausedAt`; `stall()` returns null while paused; `TOO_LONG` wins over `NO_PROGRESS`.

### 5.2 `agent/AgentLoop.kt`

```kotlin
class AgentLoop(
    private val provider: LlmProvider,
    private val model: String,
    private val tools: List<Tool>,
    private val maxSteps: Int = Int.MAX_VALUE,
    private val stallMs: Long = 4 * 60_000,
    private val ceilingMs: Long = 45 * 60_000,
    private val repeatLimit: Int = 6,
    private val clock: () -> Long = System::currentTimeMillis,
)
```

`ToolContext` gains:

```kotlin
/** True while a question this turn asked is still on screen; the watchdog must not count that wait. */
val waitingForUser: Boolean get() = false
```

New private helpers in `AgentLoop`:

```kotlin
private suspend fun <T> guarded(
    watchdog: TurnWatchdog,
    waiting: () -> Boolean,
    detail: () -> String,
    block: suspend () -> T,
): T
```

It runs `block` in a child `async` and a poller `launch` that every 250 ms pauses on `waiting()`, resumes otherwise, and on `stall()` records the reason in a `CompletableDeferred<Stall>` and cancels the child. `await()` then throws the child's `CancellationException`; `guarded` checks the deferred and converts that into `TurnStalled(stall, detail())` — a `RuntimeException`, never a `CancellationException` — so the turn's `catch (Exception)` sees a failure and the parent scope is not cancelled. `Job.cancel()` only accepts a `CancellationException`, which is exactly why the reason travels in the deferred instead of as the cancellation cause.

Repetition: keep `lastKey: String?` and `sameInARow: Int` over `call.name + "\u0000" + call.input.toString()`. Reset on any non-blank reply text. At `sameInARow == repeatLimit` (checked before executing the call) throw `TurnStalled(Stall.REPEATED, "the same step repeated: $name")`.

### 5.3 `agent/Providers.kt`

`postJson` keeps its signature and retry loop. Only the call transport changes:

```kotlin
private suspend fun execute(http: OkHttpClient, request: Request): Response =
    suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback { /* onFailure/onResponse -> cont.resume/close */ })
    }
```

`attempts`, the 429/5xx/IOException retry and the delay stay as they are.

### 5.4 `data/Db.kt`

```kotlin
@Entity(tableName = "turns")
data class TurnRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thread: String = "main",
    val json: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** The chat row this model row belongs to, 0 for rows written before schema 10 or by a quiet run. */
    val chatId: Long = 0,
)
```

`@Database(version = 10)`; `MIGRATION_9_10` = `ALTER TABLE turns ADD COLUMN chatId INTEGER NOT NULL DEFAULT 0`; add it to `addMigrations(...)`. Export `app/schemas/com.past9.phoneaos.data.AppDb/10.json` (KSP writes it during the build).

New `ChatDao` queries:

```kotlin
@Query("SELECT * FROM turns WHERE chatId = :chatId ORDER BY id")
suspend fun turnsOf(chatId: Long): List<TurnRow>

@Query("DELETE FROM turns WHERE id = :id")
suspend fun deleteTurn(id: Long)

@Query("SELECT * FROM chat_items WHERE id > :id AND kind = 'user' ORDER BY id LIMIT 1")
suspend fun nextUserAfter(id: Long): ChatItem?

@Query("DELETE FROM chat_items WHERE id > :after AND id < :before AND kind <> 'branch'")
suspend fun deleteAnswersBetween(after: Long, before: Long): Int
```

### 5.5 `agent/AgentRuntime.kt`

```kotlin
data class DeletedTurn(val items: List<ChatItem>, val turns: List<TurnRow>)

/** Retry/Regenerate: reuse the user's own row. Null when the row is gone or the chat is busy. */
suspend fun resend(userItemId: Long, again: Boolean): Boolean

/** Delete one exchange (the user row and what answered it), with what it takes to undo. */
suspend fun deleteTurn(userItemId: Long): DeletedTurn?

/** Put a deleted exchange back with the same ids. */
suspend fun restoreTurn(deleted: DeletedTurn)
```

`runTurn` becomes:

```kotlin
private data class Resend(val userRow: Long, val again: Boolean)

private suspend fun runTurn(
    userText: String,
    images: List<String>,
    fromUser: Boolean = true,
    replyTo: Long? = null,
    group: Long = 0,
    resend: Resend? = null,
)
```

Behaviour:
- `resend == null`: current behaviour, `insertTurn(..., chatId = group)`.
- `resend.again`: when `db.chat().turnsOf(resend.userRow)` is non-empty, delete those rows before `loadHistory`; then append `Msg.user(userText, images)` and insert it with `chatId = resend.userRow`.
- `resend` retry: `loadHistory`; if `turnsOf(resend.userRow)` is empty (the turn failed before writing any model row, e.g. a route failure), behave like `again` and append the real user message; otherwise append `Msg.user(RETRY_NOTE)` and insert it with `chatId = resend.userRow`. The failed user message and its partial tool work are already in the history.
- No user `ChatItem` is ever inserted from `runTurn`; that stays in `admit` (`AgentRuntime.kt:723-724`), so a resend cannot create a bubble.
- `mainTurn.origin = replyTo; mainTurn.late = false` for a resend.

`send` and `admit`: `admit` already owns the user row id in `origin`; pass it as `group` to `runTurn` (`AgentRuntime.kt:728-731`). Quiet sends keep `group = 0`.

`runBackground`:

```kotlin
enum class Post { CHAT_AND_NOTIFY, NONE }

suspend fun runBackground(
    name: String,
    prompt: String,
    silentIf: ((String) -> Boolean)? = null,
    role: Role = Role.ROUTINE,
    route: ModelRoute = ...,
    routine: TriggerRow? = null,
    post: Post = Post.CHAT_AND_NOTIFY,
): String
```

With `Post.NONE`: the model's output is never inserted as a chat row and never announced; the returned string is unchanged. A failure still notifies with the existing human failure line (`rt_routine_didnt_run` + reason) and logs through `Crashes.record`; it never posts the raw output or the raw error into the chat. Callers that need total silence (none today) can check `silentIf`.

### 5.6 `ui/ChatWindow.kt`

```kotlin
/** The user row a Regenerate resumes: the answer's quoted row when it has one, else the previous user row. */
fun regenerationPrompt(item: ChatItem, items: List<ChatItem>): ChatItem? {
    val byId = items.associateBy { it.id }
    val quoted = runCatching { JSONObject(item.meta).optLong("replyTo") }.getOrNull()
    val row = quoted?.let { byId[it] }?.takeIf { it.kind == "user" }
    return row ?: items.lastOrNull { it.id < item.id && it.kind == "user" }
}
```

### 5.7 `ui/screens/Chat.kt`

`ChatActions` adds four nullable callbacks (kept nullable so the existing tests and callers compile):

```kotlin
val onCopyMessage: ((ChatItem) -> Unit)? = null,
val onResendUser: ((ChatItem) -> Unit)? = null,
val onQuoteUser: ((ChatItem) -> Unit)? = null,
val onDeleteTurn: ((ChatItem) -> Unit)? = null,
```

`UserBubble(item: ChatItem, onActions: (() -> Unit)? = null)`.

New state in `ChatScreen`: `var userFor by remember { mutableStateOf<Long?>(null) }`. After the response sheet, a second `ChoiceSheet` for `userFor` with `SheetChoice`s in this order: `copy`, `resend`, `quote`, `delete` (delete with `mark = MaterialTheme.colorScheme.error`).

### 5.8 Notifications

```kotlin
/** The first line a person can read, or null when the text is machine output. */
fun humanLine(raw: String): String?
```

`InboxTriage` keeps its parser private and exposes the notice builder itself, because `Advice` is an implementation detail:

```kotlin
internal data class Advice(val priority: String, val why: String, val task: String)

/** One notification for a triage batch, from parsed fields only; null when there is nothing human to say. */
fun notice(items: List<InboxItemRow>, advice: Map<Long, Advice>): Pair<String, String>?
```

Both are pure and unit-tested.

## 6. Data Flow

**A turn that stalls.** `AgentLoop` starts the watchdog before step 1. Every guarded call pulses on entry and exit; the poller checks `ctx.waitingForUser`. If no progress for 4 min (or 45 min total, or the sixth identical tool call), the child is cancelled with `TurnStalled`. `runTurn`'s `catch (Exception)` (`AgentRuntime.kt:1159-1163`) calls `friendlyError(e, context)` and inserts a `notice` row with `meta = {"error":true,"detail":"<technical>"}`. `finally` runs `lineEnded` and `turnEnded`, so `AgentStatus.working` goes false even though the failure happened inside the loop. `Chat.kt` renders `TurnError` with `chat_turn_failed`, the localized reason, and Retry.

**Retry.** `TurnError` → `onRetryTurn(notice)` → MainActivity resolves the user row (`items.lastOrNull { it.id < notice.id && it.kind == "user" }`) → `runtime.resend(user.id, again = false)`. The runtime deletes `error` notices of that exchange, sets `mainLine.userText`, and runs the loop on the stored history (which already ends with the user message and partial tools), appending one hidden `RETRY_NOTE` row with the same `chatId`. No chat row is written.

**Regenerate.** Agent sheet → `onRegenerateResponse(agentItem)` → `regenerationPrompt` → `runtime.resend(user.id, again = true)`. The runtime deletes the group's model rows and the visible answer rows (`deleteAnswersBetween(user.id, nextUserAfter)`), then re-appends the real `Msg.user` (text + `meta.images`) and reruns. Exactly one bubble, exactly one answer.

**Delete / undo.** Long-press is not used; the user taps the bubble's three dots → Delete → `runtime.deleteTurn(row.id)` reads the visible rows and the `chatId` turns, deletes them in one transaction, and returns `DeletedTurn`. MainActivity shows `AppNotice.say(chat_turn_deleted, ui_undo, 10_000) { scope.launch { runtime.restoreTurn(deleted) } }`, which re-inserts both lists with their original ids in one transaction.

**Quote.** Sheet → `onQuoteUser(row)` → builds the excerpt from the same text the bubble shows and calls `onDraft(existing + quoteBlock)` then `composerFocus.requestFocus()`.

**Quiet background.** `InboxTriage.run` calls `runBackground(..., post = NONE)`, parses the answer; on success it updates items and calls `phone.notify(title, why)` through `InboxTriage.notice`; on parse failure it logs and does nothing else. `Watchers.tick` calls `runBackground(..., post = NONE)` for fire and repair; on fire it notifies with `outcome.message`; on a repair it notifies only when the model returned a non-blank line, passed through `humanLine`.

## 7. Integrations and Dependencies

- **OkHttp** (`agent/Providers.kt`): `enqueue` needs a `Callback`; the client is shared, no version change. Hermetic tests use `MockWebServer` already on the classpath.
- **Room**: version bump to 10 and one additive migration; `fallbackToDestructiveMigration(true)` remains as the last resort but is not exercised by the upgrade path.
- **WorkManager**: unchanged; background runs keep their existing scheduling.
- **Wear/remote**: `send` is delegated before `admit` for a paired computer (`AgentRuntime.kt:673-677`), so `resend` must be refused when a remote session owns the chat (the same guard `newConversation` uses, `:1783-1784`) and the UI must hide Regenerate/Resend in that case. Detection: `RemoteHub.session.value != null`.
- **Strings**: three new keys for #38 (`rt_turn_stalled`, `rt_turn_stalled_repeated`, `rt_turn_too_long`), three for #32 (`chat_resend`, `chat_quote`, `chat_turn_deleted`), one for D9 (`chat_turn_busy`), all added to `values/` and to all 54 `values-*` folders.

## 8. Business Rules

1. A turn may wait for the user indefinitely; the watchdog is paused exactly while a question is on screen, and no other wait is exempt.
2. Progress is an explicit pulse; a provider reply that contains only tool calls still counts (it arrived).
3. A repeated identical tool call is a stall after 6 in a row, even though it "makes progress".
4. Retry and Regenerate never create a user bubble and never write a second user turn; one exchange has one opening row and one visible answer family.
5. Regenerate is offered only when the answer is the last answer of the main line, no turn or helper is running, no question is open, and the phone owns the chat.
6. Delete removes exactly the opening row, the non-user rows before the next user row, and the model rows with that `chatId`; Undo restores the same ids within the notice's lifetime.
7. A resend whose row is no longer a `user` row, or whose chat is busy, does nothing and says why; it never queues a second loop.
8. Copy copies the bubble's visible text; a media-only message has no Copy choice.
9. A quote block never exceeds 280 characters of excerpt and prefixes every line with `> `.
10. Background output that starts with `{`/`[` (or parses as JSON) is never shown to the user; a failed parse is logged, not displayed.
11. `Post.NONE` still performs the work and returns the text; it only suppresses the chat row and the announcement.
12. The 45-minute ceiling applies to every turn, including subscription turns; the 4-minute stall applies to `AgentLoop` turns only.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| Provider silent past `stallMs` | Cancel the call, throw `TurnStalled(NO_PROGRESS)`, notice + Retry, status cleared. |
| Turn past `ceilingMs` | `TurnStalled(TOO_LONG)`, same path. |
| Sixth identical tool call | `TurnStalled(REPEATED)` **before** running it, notice + Retry. |
| Tool throws | Unchanged: the tool's error text becomes its result (`AgentLoop.kt:92-103`). |
| Question on screen | Poller pauses; on resume the clock shifts by the paused time. |
| Resend with no provider/route | `runTurn`'s existing route-failure notice applies; no bubble is added. |
| Resend while busy | Return false; MainActivity shows `AppNotice` with `chat_turn_busy`. |
| Delete while busy | Refused the same way; nothing is written. |
| Undo after the notice expired | No-op; the rows are already gone (there is no other reference). |
| Triage JSON invalid | `parse` returns null (unchanged); log via `Crashes.record`; no chat row, no notification. |
| Triage `why` blank | No notification for that item; the item is still marked triaged. |
| Watcher repair returns prose | One notification with `humanLine(out)`; if null, none. |
| Watcher fire model run fails | The fire notification still uses the script's `message`; the failure is logged as a notice only when `Post.CHAT_AND_NOTIFY` (never for `NONE`). |
| Subscription turn over the ceiling | `withTimeoutOrNull` returns null, the runtime throws `TurnStalled(TOO_LONG)`, and the normal failure notice reports it (not `rt_stopped`). |

## 10. Security

- No new external input: the watchdog only cancels work the app already started.
- Cancelling an HTTP call must not leak the response body: `enqueue`'s `onResponse` closes the response when the continuation is already cancelled.
- `resend` re-reads the row from Room and re-validates `kind == "user"`, so a stale UI callback cannot address an arbitrary id.
- Undo re-inserts only rows captured by the delete it reverses; ids are local to this database and never leave the device.
- `humanLine` is display filtering, not a security boundary: it only prevents machine text from reaching a notification; no HTML/URL is rendered by `Phone.notify`.
- Notifications keep the existing channel and permission checks (`Phone.kt:33-54`).
- Remote-paired chats are excluded from resend and delete (D5, §7) to avoid rewriting the computer's transcript locally.

## 11. Performance

- The poller wakes every 250 ms per guarded call; a turn with 20 tools adds ~80 wakeups over its life. It is a single coroutine with no allocation per tick beyond the loop; acceptable on a foreground turn.
- `guarded` adds one `async` per provider call and per tool, not per token.
- `resend` reads `items()` (`ChatDao.all` is a Flow; use the suspend `items()` list, `Db.kt:315+`) once per action, not per frame.
- Delete touches one indexed range by primary key; `turnsOf(chatId)` needs no index for the expected tens of rows, but add `@Index("chatId")` on `TurnRow` if the query plan ever scans (schema addition, not needed now).
- Selection adds no measurable cost; `SelectionContainer` is already used elsewhere (`Components.kt:342`).
- `humanLine` runs once per background run, on a bounded string (the output is already clipped to 20 000 chars by `Watchers.execute`).

## 12. Observability

- Log a single line when the watchdog trips: `Log.w("AgentLoop", "turn stalled: $stall after ${elapsed}ms (step $step)")`, plus the tool name for `REPEATED`. No prompt or message content.
- Record the trip in `Crashes.record` with the stall kind and elapsed time (not the text) so a recurring stall shows up in the existing crash log.
- `deleteTurn`/`restoreTurn` log at debug with row ids only.
- Triage parse failures log the first 200 chars of the raw answer at warn (it is model output, not user data) and never post it.
- No new metrics or alerts: the app has no telemetry backend.

## 13. Migrations

- `AppDb` version 9 → 10, `MIGRATION_9_10`: `ALTER TABLE turns ADD COLUMN chatId INTEGER NOT NULL DEFAULT 0`.
- Existing rows keep `chatId = 0`: they are readable and loadable. For an exchange written before the upgrade, Regenerate/Delete still remove the visible rows (the transcript is not truncated because there is nothing linked), and a retry with no linked turns re-asks the message instead of continuing. This is a documented, harmless gap for pre-upgrade history.
- Commit the generated `app/schemas/com.past9.phoneaos.data.AppDb/10.json`.
- Add `AppDb.MIGRATION_9_10` to the linked-mirror builder in `remote/RemoteSession.kt:1739` so a paired computer's local mirror does not wipe; the mirror already lists only `MIGRATION_5_6`, so add the full chain there (`5_6, 6_7, 7_8, 8_9, 9_10`) in the same step — without it the mirror would destructively reset on this bump.
- Rollback: not supported (Room). The migration is additive, so a downgrade would only fail the schema hash check; the app is sideloaded and the shipped build is the source of truth.

## 14. Implementation Steps

### Step 1 — Watchdog core and its unit test

- **What:** Create the clock and the failure type, with no Android and no coroutines.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/TurnWatchdog.kt` (create); `app/src/test/java/com/past9/phoneaos/TurnWatchdogTest.kt` (create).
- **How:** Implement §5.1 exactly: `start/pulse/pause/resume/stall`, ceiling checked before stall, pause shifts both timestamps, `stall()` null while paused. `TurnStalled` extends `RuntimeException` and carries `stall` + `detail`.
- **Why:** A pure clock can be tested to the millisecond without Robolectric or a provider, and every later step depends on its semantics.
- **Dependencies/Impacts:** None.
- **Validation:** `TurnWatchdogTest` covers: no stall before `stallMs`; `NO_PROGRESS` exactly at the limit; `TOO_LONG` wins past the ceiling; a 10-minute pause does not trip either limit after `resume`; `pulse` resets only the stall timer.

### Step 2 — Guard the provider call and the tools in `AgentLoop`

- **What:** Add the limits to the constructor, the `waitingForUser` context property, `guarded`, the repetition detector, and a pulse at each progress point.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentLoop.kt` (modify); tests in `app/src/test/java/com/past9/phoneaos/AgentLoopWatchdogTest.kt` (create).
- **How:** §5.2. `guarded` wraps `provider.complete(...)` (`:75`) and every `tool.run(...)` (`:92-103`). Wrap the whole `run` body in `watchdog.start()`; pulse before step 1, after the reply, before and after each tool. The repetition check runs before `onEvent(ToolStarted)` so a refused call never starts.
- **Why:** The loop is the only place that sees both the call and the progress events; putting the guard here covers chat, branches, helpers, routines and watchers with one implementation.
- **Dependencies/Impacts:** Step 1. `ToolContext` implementors: only `ChatContext` overrides the new property; the default keeps every existing fake compiling.
- **Validation:** `AgentLoopWatchdogTest` with a fake provider and a fake clock: silent provider → `TurnStalled(NO_PROGRESS)`; slow but replying 30-step turn completes; 6 identical calls → `REPEATED`; a tool whose `ctx.waitingForUser` stays true for 5 minutes of virtual time is not cancelled and completes after.

### Step 3 — Make provider cancellation real

- **What:** Replace the blocking `execute()` with an enqueue-based suspend call that cancels the socket.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/Providers.kt` (modify); `app/src/test/java/com/past9/phoneaos/ProviderCancellationTest.kt` (create).
- **How:** §5.3. Keep the retry classification and delays untouched; only the transport changes. Close the response when the continuation is already cancelled.
- **Why:** Without it, a watchdog trip leaves the request running on an OkHttp thread; cancelling the coroutine must release the connection and stop the read timeout from keeping the process working.
- **Dependencies/Impacts:** Step 2. `postJson` callers are unchanged.
- **Validation:** `MockWebServer` with a delayed body: cancel the enclosing job, assert the call ends promptly (no 180 s wait) and the test completes under a 2 s timeout; a 500 response still retries and succeeds on the second attempt.

### Step 4 — Turn the failure into a visible, localized notice

- **What:** `friendlyError` learns `TurnStalled`; the runtime passes its context; subscription turns get a ceiling.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (modify); `app/src/main/res/values/strings_more.xml` and all 54 `values-*/strings_more.xml` (modify); `app/src/test/java/com/past9/phoneaos/TurnStalledNoticeTest.kt` (create).
- **How:** `friendlyError(e: Exception, context: Context? = null)`; for `TurnStalled` return `context?.getString(...)` for `NO_PROGRESS` (`rt_turn_stalled`), `TOO_LONG` (`rt_turn_too_long`) and `REPEATED` (`rt_turn_stalled_repeated`, with the tool name as `%1$s`); append the English `detail` as the notice's `meta.detail`. Pass `context` from the four `catch` sites (`runTurn`, `branchApi`, `runHelper`, `runBackground`) and keep the default null for other callers. In `runSubscriptionTurn` and the subscription branch of `runBackground`, wrap the collection in `withTimeoutOrNull(45 * 60_000)` and, when it returns null, throw `TurnStalled(Stall.TOO_LONG, ...)` so the existing error path reports it; never let a bare `TimeoutCancellationException` reach the `catch (CancellationException)` branches, which would report it as a user stop.
- **Why:** The loop's exception already lands in the right `catch`; only the message and the detail were missing, so the UI needs no new failure path.
- **Dependencies/Impacts:** Step 2. `friendlyError` is used by tests directly (`ChatActionsTest` does not), so keep the old single-arg call working.
- **Validation:** `TurnStalledNoticeTest` builds the runtime with a fake provider that hangs, runs a turn with a virtual clock, and asserts: one `notice` row with `meta.error = true`, text equals the localized string, `status.working == false` afterwards, and `resend` from that notice produces an answer without a new user row.

### Step 5 — Link model rows to their exchange (schema 10)

- **What:** Add `chatId` to `TurnRow`, the migration, the DAO queries and the upgrade test.
- **Where:** `app/src/main/java/com/past9/phoneaos/data/Db.kt` (modify); `app/schemas/com.past9.phoneaos.data.AppDb/10.json` (generated, commit); `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt` (modify); `app/src/test/java/com/past9/phoneaos/Schema10MigrationTest.kt` (create).
- **How:** §5.4 and §13. Pass `chatId` at the four main-line write points: `runTurn`'s first insert and `onAppend` (`AgentRuntime.kt:1140`, `:1154`), `admit` → `runTurn(group = origin)`, and the resend paths. Leave branch/helper/quiet inserts at the default 0.
- **Why:** Regenerate and Delete must address exactly the model rows of one exchange; text matching is unsound with repeated messages.
- **Dependencies/Impacts:** Every `TurnRow(...)` construction keeps compiling because the new field is defaulted. `Checkpoint.kt:18` and the branch writes need no change.
- **Validation:** `Schema10MigrationTest` mirrors `Schema9MigrationTest`: create a v9 database, run `MIGRATION_9_10`, assert the column exists and defaults to 0, and assert old rows survive; build emits `10.json` and the Room schema assertion passes.

### Step 6 — `resend` and Regenerate at the runtime layer

- **What:** Implement `resend`, the `Resend` mode in `runTurn`, and the new `regenerationPrompt`.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (modify); `app/src/main/java/com/past9/phoneaos/ui/ChatWindow.kt` (modify); `app/src/test/java/com/past9/phoneaos/ResendTest.kt` (create).
- **How:** §5.5 and §5.6. `resend` validates the row, refuses when `status.value.working || helpers.isNotEmpty() || mainQuestions.isNotEmpty() || RemoteHub.session.value != null`, deletes the error notices of the family (retry) or the visible answer family and the group's turns (again), sets `mainLine.userText`, and launches through `launchMain`/`turnLock` exactly like `admit`. Keep `send` untouched for new messages.
- **Why:** Only the runtime can keep the bubble count, the visible rows and the transcript consistent; the UI must not guess.
- **Dependencies/Impacts:** Step 5. `admit` passes `group = origin`; `runTurn` callers that are not the main chat (branches) keep `group = 0`.
- **Validation:** `ResendTest` with an in-memory `AppDb` and a fake provider: a failed turn with one image → retry → one `user` row, the image path still in the retried `Msg`, one answer row; retry twice → still one user row and one answer; regenerate → the old answer row is gone and the new one is present; a second regenerate leaves one answer.

### Step 7 — Wire Retry and Regenerate in `MainActivity`

- **What:** Replace `send(...)` with `resend(...)`, and gate Regenerate to the latest answer.
- **Where:** `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (modify, chat composable `:1051-1125`).
- **How:** `onRetryTurn` → `scope.launch { if (!g.runtime.resend(said.id, again = false)) AppNotice.say(getString(R.string.chat_turn_busy)) }`; `onRegenerateResponse` → the same with `again = true`. In `Chat.kt`, build the `regen` choice only when `answered.id == items.lastOrNull { it.kind == "agent" }?.id`. Remove the now-unused `send(prompt.text)` calls.
- **Why:** The screen owns which row the user touched; the runtime owns the write. Gating in the sheet keeps hidden actions true.
- **Dependencies/Impacts:** Step 6. `ChatActionsTest`'s Regenerate assertion still passes because the test item is the latest answer.
- **Validation:** `./gradlew.bat testDebugUnitTest`; `ChatActionsTest` green; a new Robolectric test taps Retry on a turn error and asserts the `onRetryTurn` callback carries the notice (the runtime call itself is covered by Step 6).

### Step 8 — The user's own message actions

- **What:** Add the three-dot button, the second `ChoiceSheet`, and Copy/Resend/Quote/Delete.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt` (modify); `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (add `deleteTurn`/`restoreTurn`/`DeletedTurn`); `app/src/main/res/values/strings_chat.xml` + 54 locales (new keys); `app/src/test/java/com/past9/phoneaos/ChatActionsTest.kt` (extend).
- **How:** `UserBubble(item, onActions)` puts a 40 dp `IconButton(MoreHoriz)` with `testTag("own-actions-${item.id}")` and `contentDescription = chat_response_actions` in the time row after the bubble. `ChatScreen` keeps `userFor`; on pick: copy → `onCopyMessage(item)`; resend → `onResendUser(item)`; quote → `onQuoteUser(item)`; delete → `onDeleteTurn(item)`. Copy in MainActivity uses the same trim helper as the bubble (extract it as a private `fun visibleText(item: ChatItem): String` in `Chat.kt` and reuse it). Quote builds the block from `visibleText`, one `>` per line, ≤ 280 chars, prefixed with the screen's `userName` (falling back to the existing `chat_you` string). Delete: `runtime.deleteTurn`, then `AppNotice.say(chat_turn_deleted, ui_undo) { scope.launch { runtime.restoreTurn(deleted) } }`. `deleteTurn` runs in `db.withTransaction`, refuses while busy/paired, and captures `items` (the user row plus `deleteAnswersBetween`) and `turnsOf(chatId)` before deleting.
- **Why:** The same sheet component and the same actions the agent's sheet uses keeps the two bubbles consistent; the transaction + snapshot makes Undo exact.
- **Dependencies/Impacts:** Step 5 for `chatId`; Step 6 for `resend`. New strings: `chat_resend`, `chat_quote`, `chat_turn_deleted`, `chat_turn_busy`, all in every locale.
- **Validation:** Extend `ChatActionsTest`: the three-dot button opens the sheet with four choices; Copy carries only the visible text (not the embedded document block); Delete calls back with the row; the sheet closes on pick. `python scripts/check-translations.py` passes.

### Step 9 — Text selection in both bubbles

- **What:** Wrap the bubble text in `SelectionContainer`.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt` (modify); `app/src/test/java/com/past9/phoneaos/ChatActionsTest.kt` (extend).
- **How:** `UserBubble`: `SelectionContainer { Text(...) }` inside the surface, still `testTag("own-message-bubble")` on the surface. `AgentMessage`: `SelectionContainer { Markdown(Tts.stripEmoji(item.text), modifier = Modifier.fillMaxWidth()) }`. The three-dot button and the agent's MoreHoriz stay outside the container. No `clickable` on the bubbles.
- **Why:** Long-press belongs to selection; the action menus are explicit buttons, so both work at once.
- **Dependencies/Impacts:** Step 8 (button placement).
- **Validation:** A Robolectric test asserts typing/selection does not crash and that the sheet still opens from the button; manual check on device: long-press drag selects, toolbar copies, menu still opens.

### Step 10 — Quiet background runs and human notifications

- **What:** Add `Post`, `humanLine`, `InboxTriage.notice`; switch `InboxTriage` and `Watchers`; test.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`, `agent/HumanLine.kt` (create), `inbox/InboxTriage.kt`, `triggers/Watchers.kt` (modify); `app/src/test/java/com/past9/phoneaos/HumanLineTest.kt`, `TriageNoticeTest.kt` (create).
- **How:** §5.5 and §5.8. In `InboxTriage.run`, pass `post = Post.NONE`, then build and send one notification from the first parsed `Advice` with a non-blank `why` (title = that item's `title`, body = `why`); on `parse` null, `Crashes.record` and return. In `Watchers.tick`, pass `post = Post.NONE` for both calls; on fire, notify with the script's own message through the same `announce`-equivalent the routine path uses (`App.graph(context).phone.notify(t.name, o.message)`, or `Reminders.alertRoutine` when the trigger carries a reminder — `App.kt:31` exposes `val phone`); on repair, notify only when `humanLine(out) != null`. Do not change the manual inbox screen or `Watchers.execute`.
- **Why:** The raw JSON is a producer bug (a code-consumed run published as chat), so the fix belongs at the producer, not in a notification filter.
- **Dependencies/Impacts:** `runBackground` has many callers; the default `CHAT_AND_NOTIFY` keeps them identical. `Phone.kt` is unchanged (it already renders what it is given); no new strings.
- **Validation:** `HumanLineTest`: JSON array/object → null; fenced code → first prose line; markdown-stripped. `TriageNoticeTest`: blank `why` → null; non-blank → title + why, never `{`/field names. A runtime-level test (or the existing `RoutineToolsTest` harness) asserts a `Post.NONE` run writes no `agent` row.

### Step 11 — Full verification

- **What:** Run the whole gate and check the recorded screenshots still render.
- **Where:** — (commands only).
- **How:** `./gradlew.bat testDebugUnitTest`, then `python scripts/check-translations.py`, then a debug build and a device pass over the five acceptance flows.
- **Why:** The chat is the app's main surface; a compile-clean change is not a working chat.
- **Dependencies/Impacts:** All steps.
- **Validation:** Green suite, translation gate green, `assembleDebug` green, and the acceptance list in §17 reproduced on a device.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|---|---|---|
| The watchdog kills a legitimate long provider call | Medium / high (a lost answer) | Stall limit at 4 min sits above OkHttp's 180 s read; ceiling at 45 min; a trip is visibly retryable and the history is kept. |
| `TurnStalled` is swallowed as cancellation | Low / high (`stop()` path would show "stopped") | It extends `RuntimeException`, not `CancellationException`; test asserts the notice appears, not `rt_stopped`. |
| `SelectionContainer` + the three-dot button change bubble height | Low / low | Button is 40 dp in the meta row; existing screenshots are re-recorded (`roborazzi.test.record=true`) and reviewed. |
| Schema 10 wipes a paired mirror | Medium / medium (re-sync) | Add the full migration chain to `RemoteSession.kt:1739` in Step 5. |
| Delete of a mid-history exchange leaves the transcript coherent but odd | Low / low | The group is self-contained; `Repair.repair` handles orphan tool results; Undo restores exactly. |
| `resend` while a turn is finishing writes after the guard | Low / medium | The guard and the launch happen on the runtime's single-threaded turn path; the `turnLock` serializes the actual run. |
| `humanLine` hides a useful message that is valid JSON | Low / low | It only applies to `Post.NONE`/watcher callers, which are code-consumed by contract. |
| Automation (MCP/remote) relies on `runBackground` posting to the chat | Low / medium | The default stays `Post.CHAT_AND_NOTIFY`; only the triage and watcher call sites switch. |
| A tool swallows `CancellationException` and keeps running | Low / medium (the turn can still hang) | Documented residual: cancelling a child is cooperative. The provider path is made truly cancellable in Step 3, and the app's tools do not catch `CancellationException`; a hostile tool is out of scope. |

Blast radius: the chat screen, the turn loop and the `turns` table; no other feature reads `chatId`, and no other caller changes `runBackground`'s default behaviour.

## 16. Test Strategy

- **Unit, pure:** `TurnWatchdogTest`, `HumanLineTest`, `TriageNoticeTest` — no Robolectric.
- **Loop under virtual time:** `AgentLoopWatchdogTest` with a fake `LlmProvider` (suspend-forever / delayed reply) and a fake `Tool`; `runTest` + `advanceTimeBy`; the clock is `{ testScheduler.currentTime }`.
- **Transport:** `ProviderCancellationTest` with `MockWebServer` (already a test dependency).
- **Runtime + Room:** `ResendTest`, `TurnStalledNoticeTest`, `Schema10MigrationTest` with `AppDb.inMemory()` / a v9 file; fake provider and `PhoneBridge` capturing notifications.
- **UI:** extend `ChatActionsTest` (Robolectric + Compose UI, `w390dp-h844dp-xxhdpi`) for the user sheet, Copy text, Delete callback and selection coexistence; `ChatScreen` is already constructed there.
- **Screenshots:** no new screenshot is required; re-record the existing chat ones because the meta row gains a button.
- **Gate:** `./gradlew.bat testDebugUnitTest` + `python scripts/check-translations.py`.

## 17. Acceptance Criteria

- [ ] A provider that never answers ends the turn in under 5 minutes with a visible error, a reason and Retry; the status stops showing "Thinking".
- [ ] A turn that calls the same tool with the same arguments 6 times ends with a visible error, not an endless "Working".
- [ ] A 25-step turn whose tools answer throughout completes normally.
- [ ] A question on screen for 10 minutes is not cancelled, and the turn resumes afterwards.
- [ ] Retry on a failed turn with a photo carries the photo, keeps one user bubble and produces one answer; retrying again adds nothing.
- [ ] Regenerate on the latest answer removes the previous answer and shows exactly one new one; older answers show no Regenerate.
- [ ] The user's bubble offers Copy, Resend, Quote and Delete; Copy carries only that message's visible text.
- [ ] Delete removes the exchange immediately and Undo restores it with the same content.
- [ ] Text in both bubbles can be selected and partially copied, in light and dark.
- [ ] Inbox triage shows no chat message and no notification containing `{`, `[` or field names; an invalid answer logs and notifies nothing.
- [ ] A watcher fire notifies with the script's message; a watcher repair notifies only when the model reported a problem.
- [ ] The existing manual inbox flow, routines and helpers behave as before.

## 18. Final Checklist

- [ ] All steps executed and validated.
- [ ] Tests added/updated and passing (`./gradlew.bat testDebugUnitTest`).
- [ ] Translation gate green (`python scripts/check-translations.py`) with the seven new keys in all 54 locales.
- [ ] `assembleDebug` green; schema `10.json` committed.
- [ ] Docs updated: `TODO.md` items #32, #33, #35, #36, #38 marked done and moved out per the file's own rule; `docs/` note only if behaviour changed for the user beyond the items.
- [ ] No project convention violated (no targetSdk change, no force-unlock, no new repository, no edit of generated assets).
