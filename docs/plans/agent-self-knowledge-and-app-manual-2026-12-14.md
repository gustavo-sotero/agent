# Plan: Agent self-knowledge, app manual and project rules

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-12-14
- **Scope:** Make the agent know the whole app, explain and open every Settings section without pretending to change what it cannot, and record both duties as project rules.
- **Goal:** A user who asks "what can you do?" gets the app as it is today; an ambiguous request makes the agent offer focus, the day plan, the inbox, places, lists and commitments unprompted; and a configuration question ("how do I change the model?", "where are quiet hours?") gets the right section, opens it, and never claims a UI-only setting was changed.
- **Spec:** `TODO.md`, sections "Auto-conhecimento do agente (2026-12-06) — pendente" and "Configuração e manual do app (2026-12-06) — pendente", plus the project-rule requirement ("as regras do projeto deve registrar isso do app se auto conhecer e também de saber instruir o usuário"). Supersedes the narrower `docs/plans/agent-self-knowledge-2026-12-09.md` (auto-knowledge only).
- **Architecture:** Two pure-Kotlin catalogues in `agent/`: `AppKnowledge.kt` holds the capability list, the described-elsewhere allowlist and per-surface blocks; `SettingsGuide.kt` owns `SettingsSectionId` and one guide entry per Settings section/row. `AgentRuntime.systemPrompt` appends both blocks for the main agent; `LiveAssistCore` and `CallController` append their capability block from `AppKnowledge`. New phone-only tools (`open_settings`, `settings_status`, `work_hours`, `commitment_defaults`) read/write through existing `SettingsStore`/`WakeWord`/`Screens` state, and `open_settings` deep-links into the single Settings `LazyColumn` through an Intent extra and a one-shot `SettingsNav` flow. Tests gate catalogue↔tool coverage, guide↔Settings-row coverage, navigation, state reads and tool validation. Project rules in `AGENTS.md` and `CORE.md` are updated in the same change.
- **Tech Stack:** Kotlin 2.2.10, Android Gradle Plugin 9.1.1, Jetpack Compose, JUnit 4.13.2, Robolectric 4.16.1 (`app/build.gradle.kts`). No new dependency.
- **Global Constraints:**
  - Model instructions and tool descriptions stay English on purpose (`README.md`; `AGENTS.md` §5); user-visible strings stay unchanged and localized via existing resources, so `python scripts/check-translations.py` must stay green with no new keys.
  - No tool is renamed or removed. Four new phone-only tools are added; every one must be in `DeviceTools.PHONE_ONLY` with a reason (`remote/DeviceTools.kt:61-90`; `LentToolsTest.kt:18-29`) and covered by `AppKnowledge`/`PromptCoverageTest`.
  - `AgentRuntime.systemPrompt` must keep returning one string; no caller may gain a suspend hop. `AgentRuntime` constructor, `tools()` and `systemPrompt(...)` signatures are unchanged (`RuntimeTest.kt:83` builds it positionally).
  - `AgentRuntime.systemPrompt` is the single main-prompt assembly point; no screen or tool builds a parallel Settings guide copy.
  - `SettingsSectionId` is moved to the pure `agent` file and imported by `ui/screens/Settings.kt`; no other module keeps a second enum.
  - No Room schema or DataStore migration; no new resource keys; no new exported component or broadcast.
  - Commit only the files this plan names; leave the existing untracked `.gradlew-lf.sh` untouched.

## Review Focus

1. **A configuration question is answered with the wrong section or a false claim.** A user asks how to change the model, wake word, pairing or quiet hours; the agent must name the right section, call `open_settings` for it, and never say a UI-only setting was changed. Pinned by `PromptCoverageTest`, `OpenSettingsToolTest` and the manual pass.
2. **A new Settings section or row silently drifts from the guide.** Adding `SettingsSectionId` or `SettingsEntry` without a guide line must fail a test that names the missing id/key. Pinned by `SettingsGuideTest` source scan.
3. **`open_settings` gets an invalid or currently hidden section, or runs from the background.** Unknown sections are rejected before any Activity launch; a section hidden by the current power mode lands on the Settings screen without crashing and clears the pending target; an Activity start failure returns a plain error. Pinned by `OpenSettingsToolTest`, `SettingsSectionIndexTest` and the Compose focus test.
4. **`settings_status` leaks a secret or reports stale state.** Its JSON must never contain API keys, auth tokens or the automation token, and must reflect live values after changing work hours, wake word, routes, retention, browser profiles, automation allowlist and background-screen setting. Pinned by `SettingsStatusToolTest`.
5. **A low-risk tool accepts a bad value or changes a per-event override.** `work_hours` rejects reversed/malformed/out-of-range ranges; `commitment_defaults` accepts only `0..240` and leaves per-event overrides untouched. Pinned by `WorkHoursToolTest` and `CommitmentDefaultsToolTest`.

## Decisions to veto

- **The main block is not rendered for helpers or routines.** Helpers and routines keep their own tool specs and do not get the capability or Settings maps. *Flip:* render `AppKnowledge.block(Surface.MAIN)` and `SettingsGuide.block()` for every role, at the cost of prompt size in each helper.
- **Vault is described, not armed.** The phone agent gets one sentence saying the Vault lives on a paired computer; it gets no Vault tool. *Flip:* drop the sentence and keep `vault_confirm`/`vault_enrol` only in `elsewhere`.
- **Only two low-risk settings are writable by tools.** `work_hours` and `commitment_defaults` (default prep/travel minutes) become tools; names, agent name, accent/mascot, retention, browser profiles, wake word, routing, voice, automation allowlists, pairing, permissions and reset stay UI-only. *Flip:* add dedicated tools for any listed UI-only setting with its own validation and guide line.
- **The prompt uses English canonical Settings labels; `open_settings` returns the localized header.** The prompt stays English without runtime locale substitution; the tool result names the localized section title the user will see, resolved with existing string resources under `AppLocale.wrap`. *Flip:* keep English titles in the tool result too (one-line change in `settingsSectionTitle`).
- **Settings state is read through a dedicated `settings_status` tool, not a larger prompt state block.** This keeps the prompt short and always current, at the cost of one tool call before a state question. *Flip:* append the same JSON snapshot to the main prompt state block.

## 1. Context

The agent knows how to operate — every tool arrives as a spec in the request — but not what the app *is*, and not how its own configuration is laid out.

- Registry: `AgentRuntime.tools(forHelper, turn)` at `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt:392`; the main agent's own list at `:395-438` includes `Focus*Tool`, `Inbox*Tool`, `Place*Tool`, `Geofence*Tool`, `Plan*`, `List*Tool`, `CommitmentPlanTool`, `TimeUntilTool`, `Person*Tool`, `GiftAddTool`, etc. Worker tools are filtered in from `:439-444`.
- Prompt: `suspend fun systemPrompt(...)` at `:525`; main branch `:544-596`, non-main branch `:597-604`, shared bullets from `:605`. It has **no** line for focus, plan, inbox, places, lists, `commitment_plan`/`time_until`, people/dates/gifts, the app's own calendar, the screens the user can open, or the Settings map/state.
- Stale lines: `:589` cites three of the five habit tools (`habit_update` and `habit_archive` missing); `:596` prints `WHAT YOUR HELPERS CAN DO (...)` and nothing under it; the habit line and dangling header are inside the main branch. The TODO's "Do the work yourself..." citation points at current `:599`, which is inside the non-main `else` branch (helpers/routines), not the main agent's branch. The main agent still has no instruction to explain configuration instead of only acting, so add that rule with the Settings block.
- Commitment claim: `:610` says "a heads-up 30 minutes before each meeting" while the code arms get ready / leave / start from `prepMinutes()` (20) and `travelMinutes()` (25), each overridable per event (`triggers/Wakes.kt:65-74,146-160`, `data/Settings.kt:211-218`).
- App calendar vs device calendar: `calendar/CalendarPlan.kt:27-30` projects task due dates and habits (`cells` at `:121-157`), `agenda` caps at 30 entries over 14 days (`:81-103`), routines are excluded, and nothing is stored (`docs/features.md:82-84`). Device calendar is read through `Calendar.events` for commitments.
- UI-only surfaces have no ToolSpec and no prompt line: `capture/CaptureNav.kt:5-24`, `ui/screens/{Calendar,Lists,Approvals,StuckSheet,TaskExplainSheet}.kt`, and drawer routes in `ui/AppUi.kt:127-128,282-308`.
- Two more hand-written app descriptions exist: `assist/LiveAssistCore.kt:351-367` and `voice/CallController.kt:87-103`. The call prompt claims "You can do ANYTHING they ask" with an open-ended list (`:95`).
- Weekly habit rule lives on one door only: the screen refuses the save (`ui/screens/Habits.kt:584-585,637`) and `HabitWeeklyValidationTest.kt:35-53` pins it, but `HabitAddTool` (`tools/HabitTools.kt:40`) and `HabitUpdateTool` (`:131-136`) accept `frequency=weekly` with empty `days_of_week`; `HabitPlan.applies` returns false forever (`habits/HabitPlan.kt:31-34`). `HabitSchedule.normalise` (`habits/HabitSchedule.kt:92-107`) does not touch `daysOfWeek`.
- Vault tools exist only for a linked computer: `remote/DeviceTools.kt:45-58` lists `vault_confirm`/`vault_enrol` at `:53`; they are not in `AgentRuntime.tools()`.
- Coverage pattern to copy: `LentToolsTest.kt:13-30` scans every `ToolSpec("name"` in `src/main/java` and fails a tool that is neither lent nor phone-only with a reason (`remote/DeviceTools.kt:40-43,60-90`).
- Settings screen: `ui/screens/Settings.kt:160` declares `enum class SettingsSectionId { YOU, POWER, ROUTING, RUNTIME, VOICE, BACKGROUND, INBOX, PLACES, AUTOMATION, SCREEN, BROWSER, LINKED, DATA }`; `SettingsScreen` at `:189` takes `s`, `runtime`, `version`, `actions`, `automation`, `lines`, `loaders`, `onReload`. `entries = buildList` at `:255-424` has 41 `add(SettingsEntry(...))` calls (some conditional: API-key/provider/routing rows, runtime rows, `screen-runs`); `sectionTitles` at `:426-442`, `sectionLines` at `:443-459`, `visible` filter at `:460-463`, one `LazyColumn(...testTag("settings-list"))` at `:467-471`, search item `:472-481`, per enum section header key/testTag `settings-section-${section.name}` `:492-495`, card `:496-499`, footer `:501-504`, sheets `:509+`.
- Settings entry keys in source: `you-name`, `you-agent-name`, `you-pin-home`, `you-style`, `you-language`; `power-api-key`, `power-subscription`, `power-provider`, `power-model`, `power-helpers`, `power-change-key`; `routing-chat`, `routing-routine`, `routing-watcher` (built with `"routing-${r.name.lowercase()}"` at `:292`); `runtime-open`, `runtime-model`, `runtime-helpers`, `runtime-delete`; `voice-open`, `voice-assistant`, `voice-watch`; `background-reliability`, `background-stuck`, `background-handoffs`, `background-wakeups`, `background-next-only`, `background-wake-word`, `background-week-start`, `background-spoken`, `background-morning`, `background-battery`; `inbox-open`; `places-open`; `automation-open`, `macro-open`, `media-open`; `screen-open`, `screen-runs`; `browser-open`; `linked-open`; `data-recordings`, `data-clear-chat`, `data-reset`.
- Section titles/summaries come from existing resources: `settings_you` "You" / `settings_you_sub` "How your agent knows you" (`app/src/main/res/values/strings_onboarding.xml:152-153`), `settings_power` "Power" / `settings_power_sub` "What your agent thinks with" (`:163-164`), `routing_title` "Model routing" / `routing_sub` (`strings_more.xml:767`), `settings_runtime` "%1$s runtime" (`strings_onboarding.xml:178`), `settings_voice` / `settings_background` / `settings_data` / their `_sub`, `inbox_title` / `settings_inbox_sub`, `places_title` / `settings_places_sub` (`strings_screens.xml:510-530,578-595`), `settings_automation` / `settings_bg_screen` / `settings_browser` / `settings_linked` / their `_sub` (`strings_more.xml:17-37`).
- Navigation: `ui/OpenRoute.kt:10-22` accepts `open=settings`; `MainActivity.handle(intent)` at `:178-245` parses the `open` extra at `:237-243` into `incoming`, then finally replaces the intent with `LaunchIntent.consumed(i)` (`system/LaunchIntent.kt:12-27` lists every launch extra that must be stripped). Root consumes `incoming` at `:499-511` and calls `nav.navigate(dest)`. `SettingsScreen` is wired at `:2174-2187`; there is no per-section route or scroll request today. `UiBus` (`system/UiBus.kt:6-10`) exists but is for foreground screen requests (browser, profile); an Activity Intent works whether the app is open or not.
- Existing configuration tools: `apps_connect` (`tools/Composio.kt:179`), `notifications_allow` (`tools/PhoneTools.kt:67`), `quiet_hours` (`tools/WakeTools.kt:101-111`), `profile_create` (`tools/ProfileTools.kt:19`), `machine_host_setup` (`handoff/HandoffTools.kt:76`). `work_hours` is read by `data/Settings.kt:240-245` with default `09:00-18:00` for `PlanTools.kt:53,88,187`, and `prepMinutes()`/`travelMinutes()` default 20/25 at `data/Settings.kt:211-218`; neither has a tool or a Settings row today.
- State not visible to the prompt today: `Screens.on(context)` (`screen/Screens.kt:90`, extra `bg_screen`), wake word (`wakeword/WakeWordStore.kt` `WakeWordSettings(enabled, customPhrase, userPaused)` via `WakeWord.store(context)`), `ModelRoute` entries and `settings.routes`, retention (`inboxRetentionDays()`/`chatRetentionDays()`), `browserProfiles`/`isolatedOrigins()`, automation allowlists (`macroAllowlist()`, `intentAllowlist()`, `automationAllowed()`), quiet hours (`Wakes.quiet(context)`), language (`AppLocale.current(context)`), name/accent/mascot (`data/Settings.kt:203-208`), `hasKey` (`data/Settings.kt:48-84`).
- Project rules soft spots: `AGENTS.md` §5 has the self-description bullet with line-number anchors and says `PromptCoverageTest` is pending; `CORE.md` "Rules that bite" has the same with `AgentRuntime.kt:524`; `AGENTS.md` §8 and §11 also mention the pending gate; neither records how the agent must instruct the user about configuration.

## 2. Goal and Non-Goals

**Goal**

1. A tested catalogue (`AppKnowledge`) that names every capability the app has, the tool each is reached through, and the UI-only screens; it covers every `ToolSpec` or explicitly excuses it with a reason.
2. A tested Settings guide (`SettingsGuide`) whose sections match `SettingsSectionId` and whose per-row notes match every `SettingsEntry` key; the main prompt carries the generated map.
3. `PromptCoverageTest` fails when a tool is undocumented, a mapped name is stale, or either catalogue block is missing from the main prompt; `SettingsGuideTest` fails when a section or row has no guide line.
4. Main prompt fixes the stale habit/tool lines, the dangling helpers header and the "30 minutes" claim; live voice and calls read the same capability catalogue.
5. `habit_add` and `habit_update` refuse `weekly` with no day, with the same rule in one parser (`HabitSchedule.daysOfWeek`).
6. `open_settings(section)` validates the section allowlist, opens Settings at that section and scrolls to its header (when visible); `settings_status` reports live non-secret configuration.
7. `work_hours` and `commitment_defaults` become validated, phone-only tools; every other configuration setting remains UI-only and is explained/opened, never claimed changed.
8. `AGENTS.md`, `CORE.md`, `docs/features.md` and `TODO.md` record the self-knowledge and instruct-the-user rules and gates.

**Non-Goals**

- No new Settings screen, route per section, or redesign of the single `LazyColumn`.
- No change to quiet-hours behavior/copy or the separate TODO sections.
- No translation work; existing localized strings are reused, no key added.
- No tool for keys, provider/model/subscription, routing, voice, wake word, retention, browser profiles, automation allowlists, pairing, permissions, reset, name, agent name, accent or mascot.
- No schema/DataStore migration; no change to per-event commitment overrides (`setEventMinutes` stays tool-free beyond `commitment_plan`).

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | One pure `agent/AppKnowledge.kt` with `Capability(id, tools, text, surfaces)` plus a `settings` capability for the four new tools | user-confirmed + judgment | Generate prompt from `ToolSpec` descriptions only; keep separate copies | Specs say *how to call*, not *when to offer*; one data list can be rendered per surface and tested without Android |
| 2 | Keep existing prompt lines in place; record every tool they already describe in `elsewhere` with a reason | judgment | Duplicate every tool in both the block and old bullets | Duplication is what drifts; `elsewhere` forces a reason per entry, like `DeviceTools.PHONE_ONLY` |
| 3 | Coverage test = source scan + live registry + rendered prompt | evidence `LentToolsTest.kt:14-16`, `RuntimeTest.kt:83` | Rendered prompt only | Source scan catches tools built behind a setting (`paypal_*`, `screen_*`); registry catches a renamed name; rendered check catches an unwired block |
| 4 | Allowlist is `Map<String, String>` of exact name or prefix ending `_` → why; prefixes skip staleness | evidence `remote/DeviceTools.kt:61-75` | Flat set of names | Dynamic families (`web_*`, `COMPOSIO_*`) cannot be enumerated; a prefix with a reason is one reviewable line |
| 5 | `AppKnowledge` block is main-agent only; helpers/routines keep their tool specs only | default — vetoable | Render for every role | Helpers have fewer tools; describing absent tools invites failed calls |
| 6 | Vault: one sentence saying it lives on a paired computer and the phone has no Vault tool | default — vetoable | Say nothing; give the phone a Vault tool | The fingerprint prompt appears on the phone, so the agent must explain it; lending the tool changes permissions |
| 7 | Weekly habit is refused at the tool, not silently defaulted | evidence `habits/HabitPlan.kt:31-34` | Fill Monday when days are empty | A wrong default day rings on the wrong day; the screen already refuses |
| 8 | `HabitSchedule.daysOfWeek(raw)` is the single ISO-day parser used by `HabitPlan.chosenDays` and both tools | judgment | A private copy in `HabitTools` | Two parsers let normalise/applies drift from the editors |
| 9 | Append both main blocks after the main/helper branch and before the shared bullets; block guarded by `if (main)` | judgment | Put before `YOUR JOB`; put at the end | Must not be buried under state or leak into helpers; voice/call get separate short blocks |
| 10 | Voice/call get short blocks rendered from the same capability list, not the main map | judgment | Give voice the full map | Speech prompts are read every turn; voice only needs to know what can be handed over |
| 11 | Move `SettingsSectionId` into pure `agent/SettingsGuide.kt`; `Settings.kt` imports it | judgment | Keep enum in `ui/screens` and duplicate ids in `agent` | One enum means `SettingsGuideTest` can prove sections and guide stay aligned, and `agent` stays Android-free |
| 12 | `SettingsGuide` owns one `SettingNote(key, label, effect)` per Settings row; `block()` is one compact bullet per section with row labels; `details(id)` lists per-row effects | evidence `Settings.kt:255-424` | Free-text section prose with no row mapping; per-row lines in every prompt | Test can scan `Settings.kt` for every `SettingsEntry` key; prompt stays short while `open_settings` returns details for the opened section |
| 13 | Prompt uses English canonical section titles/labels; `open_settings` result uses the localized header from existing string resources via `AppLocale.wrap` | default — vetoable | Keep English titles in tool result; localize the whole map in prompt | Model instructions stay English; user sees the same label the tool reports |
| 14 | Settings map is appended right after `AppKnowledge.block(MAIN)` in the main prompt, generated from `SettingsGuide.block()` | evidence `TODO.md:45` + judgment | Hand-written Settings lines in `AgentRuntime` | Test fails if enum/rows change without the guide; one source of truth |
| 15 | `open_settings` uses an explicit `Intent` (`open=settings` + `settings_section=<ID>`) with a one-shot `SettingsNav` flow and `SettingsScreen` `focusSection` scroll; not `UiBus` | evidence `MainActivity.kt:237-243,499-511`, `OpenRoute.kt:10-22`, `UiBus.kt:6-10` | Add a route per section; only use `UiBus` | One existing Settings route and `LazyColumn`; works from foreground/background; deep link allowlist validated; extra stripped by `LaunchIntent.consumed` |
| 16 | `open_settings` never mutates; unknown/missing section returns an error before launching; hidden section opens Settings without crash and clears pending target | judgment + evidence `Settings.kt:489-499` | Hide tool for conditional sections; create empty section header | Conditional sections (`ROUTING` only API-key mode, `RUNTIME` only subscription/installed) still need explanation; landing on Settings is honest |
| 17 | `settings_status` is a read-only tool returning one JSON snapshot of live configuration; no secret/token fields | default — vetoable | Expand prompt state block; multiple status tools | Always current, avoids prompt bloat, lets tests assert exact fields and absence of secrets |
| 18 | `work_hours` and `commitment_defaults` are the only new mutating config tools; all other Settings remain UI-only | default — vetoable | Also expose retention/browser profiles/name/color | `work_hours` has no UI and blocks the planner; prep/travel defaults are planning behavior; identity, data lifetime, isolation, wake word, routing, automation allowlists, secrets/permissions stay user-owned |
| 19 | `work_hours` accepts `HH:MM-HH:MM` with start < end; `commitment_defaults` accepts `0..240` minutes per field; invalid input changes nothing | judgment + evidence `Settings.kt:240-248,211-222` | Accept any string/clamp silently | Predictable failure; 0 is the existing "turn mark off" value, 240 gives a 4-hour ceiling for long travel |
| 20 | New settings tools are added to the main agent's `own` list only (not workers/routines) and all four to `DeviceTools.PHONE_ONLY` | judgment + evidence `AgentRuntime.kt:395-438`, `remote/DeviceTools.kt:61-90` | Put them in worker/routine tools or lend them | Configuration is the phone user's main-agent job; phone-only keeps the linked-computer contract explicit |
| 21 | Test on Settings rows scans `Settings.kt` source for `SettingsEntry("key", SettingsSectionId.X` and expands dynamic `routing-${r.name.lowercase()}` from `ModelRoute.entries` | evidence `Settings.kt:292` | Manually maintained test list | A new/renamed row must fail, not drift |
| 22 | Project rules record both duties without line-number anchors and name `PromptCoverageTest`/`SettingsGuideTest` as the gates | user request + judgment | Leave rules in TODO only | `AGENTS.md`/`CORE.md` are read every session; TODO is not a rule file |

## 4. Architecture

```
AgentRuntime.systemPrompt (MAIN only)
  ├─ delete stale habit line + dangling helpers header
  ├─ rewrite commitment marks sentence
  ├─ AppKnowledge.block(Surface.MAIN)      [capabilities + elsewhere allowlist]
  └─ SettingsGuide.block()                 [13 sections generated from SettingsSectionId]
        ├─ SettingsGuide.details(id) ──► OpenSettingsTool result
        └─ SettingsSectionIndex/settingsSectionTitle (UI helpers)

LiveAssistCore.systemPrompt ── AppKnowledge.block(Surface.VOICE)
CallController.systemPrompt ── AppKnowledge.block(Surface.CALL)

PromptCoverageTest ── ToolSpec scan + rt.tools() + rt.systemPrompt("x")
SettingsGuideTest ── Settings.kt SettingsEntry scan + SettingsSectionId + block/details

OpenSettingsTool ── Intent(open=settings, settings_section=ID)
  └─ MainActivity.handle ── SettingsNav.pending ── SettingsScreen(focusSection) ── LazyListState scroll
SettingsStatusTool / WorkHoursTool / CommitmentDefaultsTool ── SettingsStore/WakeWord/Screens/AppLocale
HabitTools ── HabitSchedule.daysOfWeek ── HabitPlan.chosenDays
```

`AppKnowledge` and `SettingsGuide` are objects with no Android imports, so their tests run as plain JUnit tests. `SettingsSectionId` lives in `SettingsGuide.kt`; `agent` never imports UI/Android for the catalogue. UI-only helpers (`settingsSectionTitle`, `settingsSectionIndex`, `SettingsNav`) stay in `ui/` and the tool collects live Android state from the existing app graph.

## 5. Contracts

### 5.1 `agent/AppKnowledge.kt` (new)

```kotlin
package com.past9.phoneaos.agent

/** Where a capability has to be described. */
enum class Surface { MAIN, VOICE, CALL }

data class Capability(
    val id: String,
    val tools: List<String>,
    val text: String,
    val surfaces: Set<Surface> = setOf(Surface.MAIN),
)

object AppKnowledge {
    val capabilities: List<Capability>
    val elsewhere: Map<String, String>
    fun covers(tool: String): Boolean
    fun block(surface: Surface): String
}
```

`block` returns bullets joined with `\n` (`"- " + text`), never null, never throws; empty surface returns `""`.

### 5.2 Capability content (final copy, English)

Order is the reading order of a day; each entry is one bullet in `block(MAIN)`.

1. **tasks** — `task_add, task_list, task_update, task_delete, task_breakdown` — "The user's own to-do list: what they must do or be reminded of, with due dates, repeats, owner user and, for anything vague or longer than 45 minutes, steps from task_breakdown."
2. **reminders** — `reminder_set` — "Reminders have three intensities (gentle, normal, insistent) and only insistent rings; `urgent` is for medicine, flights and hard deadlines, and it is the only thing that rings through quiet hours and Do Not Disturb."
3. **lists** — `list_add, list_check, list_items` — "Simple checklists with no date, no reminder and no owner: shopping, packing. Anything with a date belongs in task_add, and a list is never a task."
4. **habits** — `habit_add, habit_list, habit_checkin, habit_update, habit_archive` — "The user's own small routines. frequency is daily, weekly or times_per_week; weekly needs days_of_week (ISO 1-7) because a weekly habit with no day never rings; times_per_week needs per_week. Mark one done only when the user says they did it; partial, paused and not applicable are their own answers, and never mark a failure for them. `urgent` belongs to the insistent profile alone."
5. **focus** — `focus_start, focus_status, focus_stop, focus_extend` — "One block on the phone, 5 to 120 minutes, no break; starting on a task moves that task to doing, focus_extend adds five minutes, focus_stop ends it with advanced, stuck or partial. When the timer ends the phone asks the user advanced/stuck/partial and a 'stuck' sends the session back to you as a background job for one concrete next step. Offer it when someone is about to start work; never start one unasked."
6. **plan** — `plan_day, plan_apply, plan_show` — "plan_day proposes blocks around the phone's calendar, inside the work window and with a buffer, and writes nothing; plan_apply writes the blocks (the same rows the user's Apply button writes; applying a day again replaces it) and plan_show reads what was applied. Show the proposal and let the user apply it unless they already told you to."
7. **inbox** — `inbox_list, inbox_triage, inbox_mute` — "What arrived in the app's notification inbox from the apps the user allowed, newest first and already triaged locally; inbox_triage gives up to twenty new items a priority, a reason and a suggested task, and inbox_mute stops an app reaching the inbox. It holds notifications the user did not deal with, not the chat."
8. **places** — `place_add, place_list, geofence_add, geofence_list, geofence_remove` — "A saved place uses the phone's current position (150 m by default, 100 to 500) and never shows coordinates; a fence on it acts on enter or exit: remind, create a task, or wake you, with a cooldown of 30 minutes by default. Fences only work while location is allowed all the time."
9. **commitments** — `commitment_plan, time_until` — "time_until counts down to a moment, so never do clock arithmetic yourself. commitment_plan gives the get-ready, leave and start times of one event on the phone's calendar from the user's prep and travel minutes, and prep_min/travel_min save an override for that event; use it before telling the user when to leave."
10. **people** — `person_add, person_log, person_list, person_get, person_date_add, gift_add` — "Who someone is and what you know about them; person_date_add saves a birthday or anniversary and rings the phone that many days before (no routine), and gift_add records an idea or what was given. Look someone up before suggesting a present or a message."
11. **calendar_app** — no tools — "The app's own calendar (Calendário) is a view of tasks by due date and habits by the days they ask for, with a count per day and an agenda of at most 30 entries over 14 days; routines never appear there and nothing is stored in it. The phone's (device) calendar is the other one: commitments, time_until and its marks read it, and a meeting lives there. Say which one you mean when you send the user to look."
12. **screens** — no tools — "Screens you cannot open but can send them to by name: Hoje, Inbox, Focus, Places, People, Notifications, Approvals, Tasks, Calendar, Lists, Habits, Memory, Routines, Activity, Browser, Connections and Settings. Capture (the home-screen widget, the launcher shortcut and the capture button on Hoje) creates a task with source capture; Paste image is in the composer's paperclip; Explain is on the task sheet and Settings > Background has Stuck work to repair a stuck job."
13. **settings** — `open_settings, settings_status, work_hours, commitment_defaults` — "The Settings screen has 13 sections; the Settings map below names what each one changes. open_settings(section) opens one and scrolls to its header; settings_status reports the live configuration; work_hours reads or sets the day planner's work window; commitment_defaults reads or sets the default get-ready and travel minutes. You cannot change keys, provider, model, subscription, routing, voice, wake word, retention, browser profiles, automation allowlists, pairing, permissions or reset: explain where each lives, open its section when useful, and never claim you changed it."
14. **vault** — no tools — "The Vault is on a paired computer, not on this phone: when it unlocks, this phone shows the user a fingerprint prompt. You have no Vault tool; point them to the computer."

`block(VOICE)`:

```
- Once a job is handed over, the phone's agent can: run a focus session, propose and apply the day plan, read and triage the notification inbox, save places and geofenced reminders, keep checklists, habits, tasks and reminders, give the get-ready and leave times of a meeting, keep people and their dates and gifts, and see the app's own calendar of tasks and habits.
- You cannot do any of it in this session: hand the job over and say one short line.
```

`block(CALL)`:

```
- Once a job starts, it can do everything the phone's agent does: focus sessions, the day plan, the inbox, places and geofences, lists, habits, tasks and reminders, commitment times, people and their dates, files, cards, machines, the connected apps, and their computer when one is linked.
- Never claim a result; start_work and work_status are the only truth.
```

### 5.3 `agent/SettingsGuide.kt` (new; `SettingsSectionId` moves here)

```kotlin
package com.past9.phoneaos.agent

enum class SettingsSectionId {
    YOU, POWER, ROUTING, RUNTIME, VOICE, BACKGROUND, INBOX, PLACES, AUTOMATION, SCREEN, BROWSER, LINKED, DATA;
    val wire: String get() = name.lowercase()
    companion object {
        fun fromWire(raw: String?): SettingsSectionId? =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() }
    }
}

data class SettingNote(
    /** Stable key matching SettingsEntry.key in ui/screens/Settings.kt. */
    val key: String,
    /** English canonical label for the prompt. */
    val label: String,
    /** One English line: where it lives and what changes. */
    val effect: String,
)

data class SettingsSectionGuide(
    val id: SettingsSectionId,
    val title: String,
    val summary: String,
    val settings: List<SettingNote>,
)

object SettingsGuide {
    val sections: List<SettingsSectionGuide>            // enum order, all 13
    fun section(id: SettingsSectionId): SettingsSectionGuide
    fun block(): String                                 // one bullet per section
    fun details(id: SettingsSectionId): String          // summary + one line per SettingNote
}
```

Canonical section content (titles match the existing English resources; summaries and row labels are the guide's source):

| ID | Title | Summary / condition | Rows (keys) |
|---|---|---|---|
| YOU | You | Your name, the agent's name, home-screen shortcut, style (accent and mascot), app language. | `you-name`, `you-agent-name`, `you-pin-home`, `you-style`, `you-language` |
| POWER | Power | What the agent thinks with: API key, subscription, provider, model, helper model, change key; UI-only. | `power-api-key`, `power-subscription`, `power-provider`, `power-model`, `power-helpers`, `power-change-key` |
| ROUTING | Model routing | Separate provider/model for Chat, Routine and Watcher turns; used when the agent runs on an API key; only shown with an API key; UI-only. | `routing-chat`, `routing-routine`, `routing-watcher` |
| RUNTIME | Runtime | The subscription runtime: install/sign in, subscription model, helper model, delete runtime; shown with a subscription or an installed runtime; UI-only. | `runtime-open`, `runtime-model`, `runtime-helpers`, `runtime-delete` |
| VOICE | Voice | TTS provider and voice, default assistant, watch pairing. | `voice-open`, `voice-assistant`, `voice-watch` |
| BACKGROUND | Background | Reminders on time, stuck work, handoffs, wake-ups, next-step-only focus, wake word, habit week start, spoken alerts, morning summary, battery, quiet hours and after-meeting transcripts. | `background-reliability`, `background-stuck`, `background-handoffs`, `background-wakeups`, `background-next-only`, `background-wake-word`, `background-week-start`, `background-spoken`, `background-morning`, `background-battery` |
| INBOX | Inbox | Notification inbox settings: auto-task, inbox retention days, muted apps, allowed apps; opens the Inbox section sheet. | `inbox-open` |
| PLACES | Places | Saved places and geofenced reminders; opens the Places screen. | `places-open` |
| AUTOMATION | Automation | Automation listener for other apps, allowed macros, media apps. | `automation-open`, `macro-open`, `media-open` |
| SCREEN | Background screen | Experimental background screen: off/on, setup/rules/blocked apps, recordings and learned apps. | `screen-open`, `screen-runs` |
| BROWSER | Browser | Isolated browser origins/sites the agent's browser uses. | `browser-open` |
| LINKED | Linked devices | Linked computers and servers; pairing and Agent Host. | `linked-open` |
| DATA | Data | Recordings, clear chat, reset the app; destructive, UI-only. | `data-recordings`, `data-clear-chat`, `data-reset` |

`block()` format: `- <wire> (<Title>): <summary> Rows: <label>, <label>.` one per enum section, in enum order. `details(id)` returns the summary plus one `- <label> (<key>): <effect>` line per note; every `SettingNote.effect` is one short English sentence derived from the row's existing title/summary and sheet behavior (for example `power-model`: "Tap the Model row to pick a different model; this is UI-only."; `background-wake-word`: "Tap Wake word to open the wake-word sheet; this is UI-only."; `background-next-only`: "Switch to show only the next step in lists."; `data-reset`: "Reset erases local data after a confirmation; UI-only."). The guide has no Android imports and no `R.string` references; row titles/summary wording comes from the existing English strings/screen rows and is not localized here.

`SettingsGuideTest` pins the exact section keys: source scan `Settings.kt` with `Regex("""SettingsEntry\(\s*"([^"]+)"\s*,\s*SettingsSectionId\.([A-Z_]+)""")`; the scan finds 41 call sites, of which the dynamic `routing-` entry at `Settings.kt:292` matches the literal template key and is replaced in the test by `routing-${ModelRoute.entries.map { it.name.lowercase() }}` (3 keys), yielding 43 unique keys. The scanned map must equal the guide map `key -> section` (order inside a section irrelevant).

### 5.4 Prompt wiring (`agent/AgentRuntime.kt`)

In `systemPrompt`, inside the `if (main)` branch: delete the `- Habits are ...` line at `:589` and the dangling `WHAT YOUR HELPERS CAN DO (...)` header at `:596`. After the `if/else` closes at `:604`, before the shared bullet at `:605`, append for `main` only:

```kotlin
if (main) {
    appendLine()
    appendLine("WHAT THE APP CAN DO (yours; a helper gets its own tools and its brief names them)")
    appendLine(AppKnowledge.block(Surface.MAIN))
    appendLine()
    appendLine("SETTINGS: WHERE EVERYTHING LIVES (answer from this map; call open_settings(section) to open one and settings_status for live state. Your tools can change only work_hours and commitment_defaults here; never say you changed another setting.)")
    appendLine(SettingsGuide.block())
    appendLine()
}
```

Replace the `days` sentence at `:610` with: "For each meeting the phone's calendar arms three marks: get ready (prep minutes before, 20 by default), leave (travel minutes before, 25 by default, the only urgent one) and start (at the beginning); both minutes can be changed per event and 0 turns that mark off, and once the leave mark is dismissed one late notice follows ten minutes later." Keep the after-meeting transcript sentence unchanged.

`LiveAssistCore.systemPrompt` (`assist/LiveAssistCore.kt:366`) returns `...trimIndent() + "\n\n" + AppKnowledge.block(Surface.VOICE) + contextBlock(...) + previousCall`.

`CallController.systemPrompt` (`voice/CallController.kt:95`) replaces the whole sentence starting "You can do ANYTHING they ask:" with `"You can do far more than talk: " + AppKnowledge.block(Surface.CALL)`, keeping the following "So NEVER say you can't" sentence.

Main agent explanation rule lives in the Settings block header; the existing "Do the work yourself..." line at `:599` is in the helper/routine `else` branch and stays unchanged (helpers should act, not explain app settings).

### 5.5 Allowlist (`elsewhere`)

After all four new tools exist, the source scan yields **169** `ToolSpec("…")` names; 41 names are documented by `Capability.tools` (37 existing + `open_settings`, `settings_status`, `work_hours`, `commitment_defaults`); every other name is an exact key or prefix ending `_` in `elsewhere`, with why and the covering line:

| Key (name or prefix) | Why / where it is described |
|---|---|
| `browser_` (17), `site_` (2) | `AgentRuntime.kt:601,607-608` (updated after deletion shifts lines) |
| `webapp_` (5) | `AgentRuntime.kt:601` |
| `web_` | learned tools written at runtime from skills; family prefix, no literal spec (`connections/WebAppTools.kt:241` `learnedTools`) |
| `app_` | learned app tools written at runtime; family prefix |
| `COMPOSIO_` | toolkit tools loaded dynamically; prompt describes them in prose (`AgentRuntime.kt:623-639`) |
| `apps_` (4) | `AgentRuntime.kt:623-625` |
| `paypal_` (11) | `AgentRuntime.kt:620`, rendered only while PayPal is connected |
| `machine_` (9) | `AgentRuntime.kt:618,621-622` |
| `media_` (3), `play_media`, `media_control` | `AgentRuntime.kt:616`; `LiveAssistCore.kt:357` |
| `memory_` (4) | `AgentRuntime.kt:586` |
| `goal_` (3) | `AgentRuntime.kt:587` |
| `card_` (8) | `AgentRuntime.kt:592,615` |
| `skill_` (2) | `AgentRuntime.kt:666` |
| `routine_` (4), `watcher_save` | `AgentRuntime.kt:590,612` |
| `wake_` (3), `quiet_hours` | `AgentRuntime.kt:610-611` |
| `notifications_` (4), `notification_act` | `AgentRuntime.kt:591,604` |
| `screen_` (15) | background screen: tools only exist while it is on (`AgentRuntime.kt:507`); `screens` bullet names the feature |
| `android_` (2), `macrodroid_run`, `phone_logs`, `selfcheck_ping` | platform tools; each names itself in its own spec |
| `run_code`, `web_fetch`, `now`, `phone_location`, `location_get`, `files_pick`, `photos_recent`, `phone_files`, `send_file`, `receive_file`, `app_share` | `AgentRuntime.kt:604-605,614,618` |
| `ask_user`, `request_approval`, `notify_user`, `report`, `voice_note` | `AgentRuntime.kt:585,599,643-651` |
| `delegate`, `helper_` (4), `helpers_status`, `escalation_triage`, `agent_pin`, `agent_unpin`, `agents_pinned`, `profile_create` | `AgentRuntime.kt:545-568,564` |
| `place_whatsapp_call`, `browser_call_voice` | voice-call helpers the main agent never calls; no prompt line needed |
| `vault_confirm`, `vault_enrol` | computer-only, `remote/DeviceTools.kt:53`; the `vault` bullet explains the prompt to the user |

Rules enforced by tests: every non-prefix `elsewhere` key exists in the source scan; prefix keys are exempt from staleness; an `elsewhere` key may never also be documented by a capability.

### 5.6 New tools (`tools/`, phone-only)

All four are `Tool` classes with `ToolSpec` and `schema`, English descriptions, added to the main `own` list in `AgentRuntime.tools()` (`:395-438`), and added to `DeviceTools.PHONE_ONLY` with a reason (`remote/DeviceTools.kt:61-90`). None is in `workerTools()`/`routineTools()`/`LENT`.

**`OpenSettingsTool(private val context: Context)` — `open_settings`**

- Spec description: "Open this app's Settings and scroll to one section. This only opens a screen; it never changes a setting. Use when the user asks how to change something or where a setting lives. Sections: you, power, routing, runtime, voice, background, inbox, places, automation, screen, browser, linked, data."
- Schema: required `"section"` with `enumOf("Settings section", *SettingsSectionId.entries.map { it.wire }.toTypedArray())`.
- Run: `val id = SettingsSectionId.fromWire(input.optString("section")) ?: return "Not opened: section must be one of ${SettingsSectionId.entries.joinToString { it.wire }}."`
- Build `Intent(context, MainActivity::class.java).putExtra("open", "settings").putExtra("settings_section", id.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)`; `runCatching { context.startActivity(intent) }`.
- Success result: `"Opened Settings at ${settingsSectionTitle(context, id, App.graph(context).settings.subKind)} (${id.wire}).\n${SettingsGuide.details(id)}"`.
- Failure: `"Could not open Settings: ${it.message ?: "could not start the screen"}"`; no crash, no mutation.

**`SettingsStatusTool(private val context: Context)` — `settings_status`**

- Spec description: "Read the app's live non-secret configuration. Use before answering whether a setting is on or what is selected; never guess. Read-only."
- Schema: no inputs (`schema(emptyList())`).
- Returns one `JSONObject().toString()` with exactly these keys (no API key, no secrets, no `automationToken`):
  - `power`: `{mode: s.mode.name, provider: s.provider.name, model: s.model, helper_model: s.helperModel, has_key: s.hasKey, subscription: s.subKind.name or null}`
  - `routes`: each `ModelRoute.name` -> `RouteChoice.let { "${it.provider.name}/${it.model}" }` or `JSONObject.NULL` from `s.routes`
  - `identity`: `{user_name, agent_name, accent, mascot, language: AppLocale.current(context)}`
  - `work_hours`: `TimeText.range(start, end)` from `s.workHours()`
  - `prep_minutes`: `s.prepMinutes()`, `travel_minutes`: `s.travelMinutes()`
  - `wake_word`: `{enabled, phrase: WakePhrase.current(customPhrase, s.agentName), paused: state.userPaused}` from `WakeWord.store(context).state.value`
  - `background_screen`: `{enabled: Screens.on(context)}`
  - `quiet_hours`: `Wakes.quiet(context).toString()`, `after_meeting`: `Wakes.afterMeeting(context)`
  - `inbox_retention_days`: `s.inboxRetentionDays()`, `chat_retention_days`: `s.chatRetentionDays()`
  - `browser_profiles`: `s.browserProfiles.toList()`, `isolated_origins`: `s.isolatedOrigins().toList()`
  - `automation`: `{allowed: s.automationAllowed(), allowed_macros: s.macroAllowlist().toList(), allowed_intents: s.intentSettings.intentAllowlist().toList()}`

**`WorkHoursTool(private val context: Context)` — `work_hours`**

- Spec description: "See or set the work window the day planner packs into (default 09:00-18:00). With no range it reports the current window."
- Schema: optional `"range"` string: "Local time like 09:00-18:00; start must be before end."
- Run: blank option reports; non-blank must match `Regex("^([01]\\d|2[0-3]):[0-5]\\d-([01]\\d|2[0-3]):[0-5]\\d$")` and start `< end`, else return `"Not changed: use a range like 09:00-18:00 with start before end."`; on valid call `s.setWorkHours(start, end)` and return `"Work hours: 09:00-18:00."` with actual formatted range.

**`CommitmentDefaultsTool(private val context: Context)` — `commitment_defaults`**

- Spec description: "See or set the default minutes to get ready and travel for commitments (default 20 and 25). Per-event overrides stay in commitment_plan; 0 turns that mark off."
- Schema: optional `"prep_minutes"` int, `"travel_minutes"` int, both valid `0..240`.
- Run: validate each provided field is `in 0..240`; invalid returns `"Not changed: prep_minutes and travel_minutes must be between 0 and 240."` and changes nothing. Valid fields call `s.setPrepMinutes`/`s.setTravelMinutes`; result names both current defaults: `"Commitment defaults: get ready 20 minutes before, leave 25 minutes before."` Per-event extras (`prep_min:<id>`, `travel_min:<id>`) are untouched.

### 5.7 Settings navigation and scroll (`ui/`, `MainActivity`)

- `SettingsSectionId` is removed from `ui/screens/Settings.kt:160` and imported from `com.past9.phoneaos.agent.SettingsSectionId`.
- `ui/screens/SettingsNav.kt` (new):
  ```kotlin
  object SettingsNav {
      val pending = MutableStateFlow<SettingsSectionId?>(null)
  }
  ```
- `system/LaunchIntent.kt:13-16`: add `"settings_section"` to `KEYS` so `consumed` strips it on rotation/replay.
- `MainActivity.handle` (`:178-245`): before constructing `incoming`, read `i.getStringExtra("settings_section")?.let { SettingsSectionId.fromWire(it) }` and, if valid, set `SettingsNav.pending.value = section`; invalid values are ignored (no notice needed; `open` route validation still applies). `finally` still calls `LaunchIntent.consumed(i)`.
- `SettingsScreen` signature adds optional `focusSection: SettingsSectionId? = null, onFocusHandled: () -> Unit = {}` after `onReload` (defaults preserve every existing call/screenshot test). Add `val listState = rememberLazyListState()` and pass `state = listState` to the `LazyColumn` at `:467`.
- Pure helper in `ui/screens/Settings.kt` (or `SettingsFocus.kt`), taking only enum sections so its test is plain JUnit:
  ```kotlin
  internal fun settingsSectionIndex(entrySections: List<SettingsSectionId>, target: SettingsSectionId): Int? {
      val shown = SettingsSectionId.entries.filter { id -> id in entrySections }
      val pos = shown.indexOf(target)
      return if (pos < 0) null else 1 + 2 * pos // search item + header/card per earlier shown section
  }
  ```
- In `SettingsScreen`:
  ```kotlin
  LaunchedEffect(focusSection) {
      val target = focusSection ?: return@LaunchedEffect
      search = ""
      val index = settingsSectionIndex(entries.map { it.section }, target)
      if (index != null) {
          withFrameNanos { }
          listState.scrollToItem(index)
      }
      onFocusHandled()
  }
  ```
  When the target has no rows in the current mode (e.g. `ROUTING` in `SUBSCRIPTION` mode, `RUNTIME` with no subscription/installed runtime), `index == null`: Settings stays on top, no crash, `onFocusHandled` still clears pending.
- In MainActivity's `composable("settings")` (`:2174`): collect `SettingsNav.pending` with `collectAsStateWithLifecycle`; pass `focusSection = pending`, `onFocusHandled = { SettingsNav.pending.value = null }`. If the app opens Settings after the route was not yet composed, the pending value survives because it is held by `SettingsNav` until consumed.
- `ui/screens/SettingsTitles.kt` (new): `fun settingsSectionTitle(context: Context, id: SettingsSectionId, subKind: SubKind): String` using `AppLocale.wrap(context)` and the same 13 `when` branches/string resources as `Settings.kt:426-442` (`settings_you`, `settings_power`, `routing_title`, `settings_runtime` with `subKind.label`, `settings_voice`, `settings_background`, `inbox_title`, `places_title`, `settings_automation`, `settings_bg_screen`, `settings_browser`, `settings_linked`, `settings_data`). `Settings.kt` may call this helper or keep its composable map; the helper is the tool-result resolver.

### 5.8 Habit tool contract

`habit_add` and `habit_update` return, instead of writing:

```json
{"error":"A weekly habit needs days_of_week, e.g. \"1,3,5\": without one it never rings."}
```

- `habit_add`: after `frequency` is validated and after `HabitSchedule.normalise`, if `row.frequency == "weekly" && HabitSchedule.daysOfWeek(row.daysOfWeek).isEmpty()` → error, nothing inserted.
- `habit_update`: after every field copy and before `normalise`/`update`, if the resulting `row.frequency == "weekly" && HabitSchedule.daysOfWeek(row.daysOfWeek).isEmpty()` → error, row untouched (covers `frequency=weekly` on a daily habit and `days_of_week=""` on a weekly one).
- `HabitSchedule.daysOfWeek(raw: String): Set<Int>` parses comma-separated ints 1..7, ignores blanks/invalid entries, never throws; `HabitPlan.chosenDays` (`habits/HabitPlan.kt:142-143`) delegates to it.

## 6. Data Flow

1. **Turn:** `AgentRuntime.send` → `systemPrompt` → `AppKnowledge.block(MAIN)` + `SettingsGuide.block()` are pure string builds → provider request. No I/O added.
2. **Coverage tests:** `PromptCoverageTest` reads `src/main/java/**/*.kt` as text → `Regex("ToolSpec[(]\"([a-z][a-z0-9_]*)\"")` → set of names; builds `AgentRuntime` on an in-memory DB (`RuntimeTest.kt:77-83`) → `tools().map { it.spec.name }`; calls `systemPrompt("x")`; compares all against `documented`/`elsewhere` and checks the blocks. `SettingsGuideTest` reads `Settings.kt`, extracts `SettingsEntry("key", SettingsSectionId.X` pairs (expanding the dynamic routing key from `ModelRoute.entries`), and compares with `SettingsGuide.sections`.
3. **Config question:** model reads `SettingsGuide.block()` → calls `open_settings("power")` → tool validates `fromWire`, starts `MainActivity` with `open=settings` and `settings_section=POWER` → `MainActivity.handle` sets `SettingsNav.pending` and `incoming` → Root navigates to `"settings"` → `SettingsScreen` `LaunchedEffect` clears search, scrolls to header index, calls `onFocusHandled` clearing pending. `LaunchIntent.consumed` strips both extras.
4. **State question:** model calls `settings_status` → `App.graph(context)` live getters → one JSON string; no mutation, no prompt cache.
5. **Low-risk change:** model calls `work_hours`/`commitment_defaults` → validate → `SettingsStore` setter → immediate result. Planner/commitment readers see the new values on their next run; no cache invalidation needed.
6. **Habit write:** `habit_add` input → frequency check → `normalise` → weekly-days check → insert; `habit_update` → copies → weekly-days check → `normalise` → `update`.
7. **Voice:** `LiveAssistCore.systemPrompt` appends `block(VOICE)` before context; `CallController.systemPrompt` replaces the "ANYTHING" sentence with `block(CALL)`.

## 7. Integrations and Dependencies

- No external library/service. `AppKnowledge` and `SettingsGuide` have no Android imports and no coroutine.
- `AgentRuntime` already imports `com.past9.phoneaos.tools.*`; new tools import `android.content.Context`, `App`, `Tool`, `ToolContext`, `ToolSpec`, schema helpers, `SettingsSectionId`/`SettingsGuide`, `SettingsStore`/`WakeWord`/`Screens`/`Wakes`/`AppLocale`/`TimeText`/`settingsSectionTitle` as needed.
- `LiveAssistCore`, `CallController` import `AppKnowledge`/`Surface`.
- `Settings.kt` imports `SettingsSectionId` from `com.past9.phoneaos.agent`; `MainActivity.kt` imports `SettingsSectionId`, `SettingsNav`; `LaunchIntent.kt` only edits `KEYS`.
- `DeviceTools.PHONE_ONLY` must receive all four new tool names or `LentToolsTest` fails (`LentToolsTest.kt:21-29`).
- Failure modes: missing catalogue/guide entry fails build; stale `elsewhere`/guide key fails build; invalid `open_settings`/`work_hours`/`commitment_defaults` input returns a plain error and changes nothing; Activity launch failure returns an error string; `settings_status` never throws for missing optional state (use checked getters with existing defaults).

## 8. Business Rules

- Every `ToolSpec` name in `src/main/java` is either in a `Capability.tools` or in `elsewhere` (exact or prefix); no third state.
- Every name in `Capability.tools` appears verbatim in `block(MAIN)`; no key is both documented and in `elsewhere`.
- Every `SettingsSectionId.entries` id appears exactly once in `SettingsGuide.sections` in enum order; every `SettingsEntry` key in `Settings.kt` (plus expanded `routing-chat`, `routing-routine`, `routing-watcher`) appears exactly once in the guide under the same section; no stale guide key.
- Every guide `SettingNote.label` appears in `SettingsGuide.block()`; every `SettingNote.effect` appears in `SettingsGuide.details(id)`.
- `SettingsGuide.block()` is in the main prompt only; helpers/routines never see the catalogue or Settings map.
- The prompt never claims the agent changed a UI-only setting; only `work_hours` and `commitment_defaults` are writable config tools. Existing `quiet_hours`, `apps_connect`, `notifications_allow`, `profile_create`, `machine_host_setup` keep their current contracts and are named in the guide/app knowledge where relevant.
- `open_settings` never writes settings; unknown section rejected before launch; hidden section lands on Settings top; `settings_section` extra is consumed.
- `settings_status` is read-only and contains no key, secret, auth token or automation token; it reports live state.
- `work_hours` valid range must parse as two `HH:MM` times with start < end; `commitment_defaults` values are `0..240`; 0 disables that mark; per-event overrides remain authoritative.
- Commitment marks: get ready at `prep_minutes` (default 20), leave at `travel_minutes` (default 25, urgent), start at the beginning, late notice 10 minutes after leave dismissed, `0` turns a mark off (`triggers/Proactive.kt:256-307`, `CommitmentMarks.LATE_MIN`).
- App calendar shows tasks and habits only, at most 30 agenda entries over 14 days, never routines.
- The Vault tools stay out of `AgentRuntime.tools()`; only the sentence describes them.
- `weekly` + empty `days_of_week` is invalid at every door: screen (already), `habit_add`, `habit_update`; legacy dead rows stay un-migrated and keep not firing.
- Prompt tone keeps the existing rule: never tell the user to report an error to a developer (`AgentRuntime.kt:540`).

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| `habit_add` weekly without days | `{"error": ...}`, no row, no reminder sync (`HabitTools.kt:38-47` pattern) |
| `habit_update` weekly without days | `{"error": ...}`, row unchanged, no `HabitReminders.syncAll` |
| A tool shipped with no catalogue entry | `PromptCoverageTest` fails naming the tool and both remedies |
| A catalogue entry whose tool was removed | `PromptCoverageTest` fails stale-name assertion |
| A Settings row/section without guide entry | `SettingsGuideTest` fails naming key/section |
| `open_settings` unknown/missing section | `"Not opened: section must be one of ..."`, no Activity started |
| `open_settings` valid section but Activity start throws | `"Could not open Settings: ..."`, no crash, no state change |
| `open_settings` hidden section | Settings opens at top, `onFocusHandled` clears pending, tool result still includes guide details/condition |
| `settings_section` invalid in an Intent | ignored; `open=settings` may still open Settings; extra stripped by `LaunchIntent.consumed` |
| `settings_status` optional store missing | uses existing defaults (`WakeWord.store(context).state.value`, `Screens.on`, settings getters); never contains secrets |
| `work_hours` blank | reports current range, no write |
| `work_hours` malformed/reversed/same start-end | `"Not changed: use a range like 09:00-18:00 with start before end."`, no write |
| `commitment_defaults` out of `0..240` or non-int | `"Not changed: prep_minutes and travel_minutes must be between 0 and 240."`, no write |
| `AppKnowledge.block` surface with no capability | returns `""`; never throws |
| Prompt build in `ROUTINE`/`HELPER` | blocks skipped; no behavioural change |

## 10. Security

- No secret, permission or credential added or exposed. `settings_status` exposes only booleans, provider/model names, route choices, non-secret prefs, profile/origin names, allowlist rules and wake phrase; never API keys, auth session tokens or `SettingsStore.automationToken`/`rotateAutomationToken`.
- `open_settings` takes a closed enum allowlist (`SettingsSectionId`), never arbitrary routes or component names; `settings_section` is stripped from the launch intent after use, and unknown values are ignored.
- External deep links still use `parseOpen` (`ui/OpenRoute.kt:21-22`); adding `settings_section` does not widen accepted `open` routes.
- Vault sentence says the phone has no Vault tool, so the model cannot promise one.
- Place coordinates stay out of the prompt/catalogue; `place_list` already omits them.
- Coverage tests read source files only; no runtime access.
- No new exported component, Intent filter or broadcast. No permission gate bypass; sensitive settings stay UI-only.

## 11. Performance

- Prompt cost: `AppKnowledge.block(MAIN)` is ~13 concise bullets; `SettingsGuide.block()` is 13 section bullets with row labels. Bound in tests: `AppKnowledgeTest` checks `block(MAIN).length < 4_000`; `SettingsGuideTest` checks `block().length < 6_000`; measure both before/after and keep them concise if a bound needs tightening.
- `PromptCoverageTest` and `SettingsGuideTest` read source text at test time only; no runtime file I/O.
- `settings_status` performs only in-memory/preference reads already used by Settings; no DB query, network or coroutine hop.
- `open_settings` launches one Activity with a single small extra; Settings scroll is one `scrollToItem`, not layout of every row.
- `HabitSchedule.daysOfWeek` allocates one small set per call and replaces an existing private parse in `HabitPlan`.
- `LaunchedEffect(focusSection)` runs only when a section target arrives; no recomposition loop because `onFocusHandled` clears pending.

## 12. Observability

- No new production log line is required for catalogue gaps: missing entries are build failures.
- Test failure messages name the tool/key/section and both remedies (catalogue/guide entry vs allowlist), mirroring `LentToolsTest.kt:22`.
- `MainActivity.handle` already logs unknown `open`; invalid `settings_section` is ignored (or log with tag `Open` only if desired, but do not show a user notice). Tools return human-readable error strings rather than throwing.
- `docs/features.md` is not bundled in the APK; update it as the user-facing reference, not as a runtime help screen.

## 13. Migrations

None. No Room schema change (existing weekly habits with no day stay as they are and keep not firing; the tools stop new ones). No DataStore key change. No prompt migration. `SettingsSectionId` enum package move is source-only, no runtime data stored. No resource keys added, so no translation migration.

## 14. Implementation Steps

### Step 1 — Pure catalogues: `AppKnowledge` and `SettingsGuide`

- **What:** Create `agent/AppKnowledge.kt` with the 14 capabilities of §5.2, the `elsewhere` seed of §5.5 and `covers`/`block`; create `agent/SettingsGuide.kt` with `SettingsSectionId`, `SettingNote`, `SettingsSectionGuide`, `SettingsGuide` and the 13 sections/43 unique keys of §5.3; move the enum out of `ui/screens/Settings.kt` and import it there. Add `AppKnowledgeTest` and `SettingsGuideTest`.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt` (create); `app/src/main/java/com/past9/phoneaos/agent/SettingsGuide.kt` (create); `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt` (modify `:160` remove enum, import agent enum); `app/src/test/java/com/past9/phoneaos/AppKnowledgeTest.kt` (create); `app/src/test/java/com/past9/phoneaos/SettingsGuideTest.kt` (create).
- **How:** Plain JUnit 4, no Robolectric. `AppKnowledgeTest`: ids unique/non-blank; every capability on at least one surface; every tool name matches `^[a-z][a-z0-9_]*$`; `block(MAIN)` contains every documented name and starts each bullet with `- `; `block(VOICE)`/`block(CALL)` non-empty and name `focus_start`, `plan_day`, `inbox_list`, `list_add`; `vault_confirm` in `elsewhere` and not documented; no `elsewhere` key documented; `covers("focus_start")` and `covers("screen_look")` true; `block(MAIN).length < 4_000`. `SettingsGuideTest`: `sections.map { it.id } == SettingsSectionId.entries`; titles/summaries/settings nonblank; source-scan `Settings.kt` for `SettingsEntry("key", SettingsSectionId.X`, replace the literal dynamic routing template match with the three `ModelRoute.entries` keys, assert exact key→section map equality (43 keys); no duplicate key; `block()` contains every `id.wire`, title and `SettingNote.label`, length `< 6_000`; `details(id)` contains every key/label/effect; `fromWire` trims/case-normalizes and rejects unknown/null; `wire` lowercase.
- **Why:** The catalogue and guide are single sources; their shapes and sync rules must be pinned before prompt/tools depend on them.
- **Dependencies/Impacts:** None; additive files plus enum package move. `Settings.kt` tests still compile because the type is imported under the same simple name.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.AppKnowledgeTest" --tests "com.past9.phoneaos.SettingsGuideTest"` green.

### Step 2 — Wire both blocks into the main prompt and fix stale lines; one base for voice/calls

- **What:** Embed `AppKnowledge.block(MAIN)` and `SettingsGuide.block()` in the main branch, delete the stale habit line/dangling helpers header, rewrite the commitment marks sentence; wire `block(VOICE)`/`block(CALL)` into the two voice fronts; add `VoiceKnowledgeTest`.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (modify around `:589`, `:596`, `:604-605`, `:610`); `app/src/main/java/com/past9/phoneaos/assist/LiveAssistCore.kt` (modify `:366`); `app/src/main/java/com/past9/phoneaos/voice/CallController.kt` (modify `:95`); `app/src/test/java/com/past9/phoneaos/VoiceKnowledgeTest.kt` (create).
- **How:** Follow §5.4 exactly. In `AgentRuntime.systemPrompt`, remove the `appendLine("- Habits are ...")` line and dangling `WHAT YOUR HELPERS CAN DO ...` header; insert the `if (main)` block after the `else` closes and before shared bullets with headers `WHAT THE APP CAN DO ...` and `SETTINGS: WHERE EVERYTHING LIVES ...`; replace the meeting "30 minutes" sentence with the real 20/25/start/late-notice/per-event/0-off wording. In `LiveAssistCore.systemPrompt` concatenate `AppKnowledge.block(Surface.VOICE)` before `contextBlock`; in `CallController` replace the "ANYTHING they ask" sentence with `"You can do far more than talk: " + AppKnowledge.block(Surface.CALL)`, keeping the following "So NEVER say you can't" sentence. `VoiceKnowledgeTest` (plain JUnit) asserts both `systemPrompt(...)` calls contain the first line of their block and every capability carrying that surface is named; `CallAgentTest`/`LiveAssistTest` existing wording assertions survive.
- **Why:** This is the user-visible fix: the app as it is today, no stale 30-minute promise, one capability description for three surfaces, and the Settings map in the main prompt.
- **Dependencies/Impacts:** Depends on Step 1. Existing tests `RuntimeTest.kt:210-217`, `ProfilesTest.kt:156-157`, `CallAgentTest.kt:29-34,67-68`, `LiveAssistTest.kt:36-40`, `MediaToolsTest.kt:1018` must stay green; keep their asserted strings untouched.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.VoiceKnowledgeTest" --tests "com.past9.phoneaos.RuntimeTest" --tests "com.past9.phoneaos.CallAgentTest" --tests "com.past9.phoneaos.LiveAssistTest"` green; scratch/Runtime assertion shows prompt contains `focus_start`, `plan_day`, `inbox_list`, `place_add`, `list_add`, `commitment_plan`, `person_date_add`, `plan_apply`, `SETTINGS: WHERE EVERYTHING LIVES`, and does not contain `30 minutes before each meeting`.

### Step 3 — Weekly habit refused at the tool

- **What:** `habit_add`/`habit_update` reject a weekly habit with no day; one ISO parser for tools and plan.
- **Where:** `app/src/main/java/com/past9/phoneaos/habits/HabitSchedule.kt` (add `daysOfWeek`), `app/src/main/java/com/past9/phoneaos/habits/HabitPlan.kt` (delegate `chosenDays`), `app/src/main/java/com/past9/phoneaos/tools/HabitTools.kt` (two checks), `app/src/test/java/com/past9/phoneaos/HabitWeeklyToolTest.kt` (create).
- **How:** Follow §5.8 exactly. Test cases on an in-memory DB as `HabitToolsTest.kt` does: add weekly with no days → error contains `weekly habit needs days_of_week`, `db.habits().all()` empty; add weekly `"1,3"` → row saved; update daily to weekly with no `days_of_week` → error, row still daily; update weekly days to `""` → error, days unchanged; `"3,9,x"` parses to `{3}`.
- **Why:** A habit that never rings is worse than a refused call.
- **Dependencies/Impacts:** `HabitAddTool` (`:50-57`) and `HabitUpdateTool` (`:173-177`) gain one branch each; `HabitPlan` keeps behavior, gains shared parser; screen and `HabitWeeklyValidationTest` unchanged.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.HabitWeeklyToolTest" --tests "com.past9.phoneaos.HabitPlanTest" --tests "com.past9.phoneaos.HabitScheduleTest" --tests "com.past9.phoneaos.HabitToolsTest"` green.

### Step 4 — `open_settings` tool, launch extra and Settings scroll

- **What:** Add `open_settings` with section allowlist, deep-link Intent handling, one-shot pending section, scroll-to-section and localized title helper; register the tool as phone-only.
- **Where:** `app/src/main/java/com/past9/phoneaos/tools/OpenSettingsTool.kt` (create); `app/src/main/java/com/past9/phoneaos/ui/screens/SettingsNav.kt` (create); `app/src/main/java/com/past9/phoneaos/ui/screens/SettingsTitles.kt` (create); `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt` (modify signature/LazyColumn/LaunchedEffect/index helper); `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (modify `handle` and `composable("settings")`); `app/src/main/java/com/past9/phoneaos/system/LaunchIntent.kt` (modify `KEYS`); `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (add `OpenSettingsTool(context)` to many `own` list); `app/src/main/java/com/past9/phoneaos/remote/DeviceTools.kt` (add `open_settings` to `PHONE_ONLY`); tests `app/src/test/java/com/past9/phoneaos/OpenSettingsToolTest.kt`, `SettingsSectionIndexTest.kt`, `SettingsScreenFocusTest.kt` (create).
- **How:** Follow §5.6 (`open_settings`) and §5.7 exactly. `SettingsScreen` new params have defaults so all existing call sites/screenshots compile unchanged. `OpenSettingsToolTest` (Robolectric): missing/unknown section returns `Not opened:` and no Activity starts; valid `power` starts `MainActivity` with extras `open=settings`, `settings_section=POWER` and result contains localized title plus guide details; `LaunchIntent.consumed(intent)` removes both extras. `SettingsSectionIndexTest`: search item + shown sections indexing; hidden `ROUTING` with no rows returns null. `SettingsScreenFocusTest` (Robolectric + Compose like `SettingsInteractionTest`): `focusSection = DATA` calls `onFocusHandled` and displays `settings-section-DATA` (or item scrolls into view); hidden section case still calls `onFocusHandled` without crash. Title assertions in `OpenSettingsToolTest`: all 13 ids return nonblank `settingsSectionTitle(...)`, and the runtime title includes `runtime`. Add `open_settings` to `DeviceTools.PHONE_ONLY` with reason "Opens the phone app's own Settings screen.".
- **Why:** The user can be sent to the exact screen and section without a new route; the launch extra follows the existing consumed-intent contract; the tool cannot mutate or navigate outside the allowlist.
- **Dependencies/Impacts:** Depends on Step 1 (`SettingsSectionId`/guide) and Step 2 (`systemPrompt` main prompt names `open_settings`). `SettingsScreen` call sites default args keep existing tests green; `SettingsInteractionTest` tag `settings-section-BACKGROUND` survives.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.OpenSettingsToolTest" --tests "com.past9.phoneaos.SettingsSectionIndexTest" --tests "com.past9.phoneaos.SettingsScreenFocusTest" --tests "com.past9.phoneaos.LentToolsTest" --tests "com.past9.phoneaos.SettingsInteractionTest"` green; on a device ask "como ligo o wake word?" and confirm Settings opens/scrolls to `BACKGROUND`.

### Step 5 — `settings_status`, `work_hours`, `commitment_defaults`

- **What:** Add the three configuration tools, register them as main/phone-only, and test live read + safe mutations.
- **Where:** `app/src/main/java/com/past9/phoneaos/tools/SettingsStatusTool.kt`, `WorkHoursTool.kt`, `CommitmentDefaultsTool.kt` (create); `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (add to main `own` list); `app/src/main/java/com/past9/phoneaos/remote/DeviceTools.kt` (add to `PHONE_ONLY`); tests `SettingsStatusToolTest.kt`, `WorkHoursToolTest.kt`, `CommitmentDefaultsToolTest.kt` (create).
- **How:** Follow §5.6 exactly. `SettingsStatusToolTest` (Robolectric): seed `App.graph(context).settings` with non-default work hours, prep/travel, retention, browser profiles, routes, macro/intent allowlists; enable wake word via `WakeWord.store(context)`; call tool; parse JSON and assert those fields; assert JSON string does not contain `apiKey` value, `automationToken`, or `"token"`; assert changing work hours/name is reflected on next call. `WorkHoursToolTest`: blank reports default `09:00-18:00`; valid `08:30-17:15` updates and returns; malformed `9-18`, reversed `18:00-09:00`, equal `09:00-09:00`, out-of-range hour `25:00-26:00` all return `Not changed:` and leave stored value unchanged. `CommitmentDefaultsToolTest`: default 20/25; set 0 and 240 accepted; `-1` and `241` rejected with no change; per-event `setEventMinutes` value for an id stays unchanged after setting defaults. Add `DeviceTools.PHONE_ONLY` reasons: `settings_status` "Reads the phone agent's own configuration.", `work_hours` "Sets the phone day planner's work window.", `commitment_defaults` "Sets the phone agent's default prep and travel minutes.".
- **Why:** Gives the agent real state and closes the `work_hours` blind spot without handing it sensitive settings.
- **Dependencies/Impacts:** Depends on Step 1 (`SettingsGuide` names these tools in the `settings` capability) and Step 2 (prompt says only these two can change). Remote/link `LentToolsTest` needs the four `PHONE_ONLY` entries.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.SettingsStatusToolTest" --tests "com.past9.phoneaos.WorkHoursToolTest" --tests "com.past9.phoneaos.CommitmentDefaultsToolTest" --tests "com.past9.phoneaos.LentToolsTest"` green.

### Step 6 — `PromptCoverageTest` gate

- **What:** The end-to-end gate: every tool catalogued/excused, both catalogue blocks really in the prompt, Settings map main-only, bounds enforced.
- **Where:** `app/src/test/java/com/past9/phoneaos/PromptCoverageTest.kt` (create).
- **How:** `@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])`, flat package `com.past9.phoneaos` (same as `LentToolsTest`/`RuntimeTest`). Build runtime as `RuntimeTest.kt:77-83` (`AppDb.inMemory`, `SettingsStore`, `ScriptedProvider` from same file, `CoroutineScope(SupervisorJob() + Dispatchers.IO)`, `FakePhone`). Assertions: (1) source scan has >80 names; (2) every spec name satisfies `AppKnowledge.covers`, message lists undecided names and both remedies; (3) every name in `rt.tools()` satisfies `covers`; (4) `rt.systemPrompt("x")` contains `AppKnowledge.block(Surface.MAIN)` and `SettingsGuide.block()`, every documented tool name, every Settings section `id.wire`/title and every `SettingNote.label`; (5) all four new tool names are in `rt.tools()`; (6) non-prefix `elsewhere` keys and documented names still exist; (7) `AppKnowledge.block(MAIN).length < 4_000` and `SettingsGuide.block().length < 6_000`; (8) `rt.systemPrompt("x", background = true)` / helper-role prompt does not contain `SETTINGS: WHERE EVERYTHING LIVES` and does not contain `WHAT THE APP CAN DO`; (9) main prompt does not contain `30 minutes before each meeting`, and contains `20 by default`, `25 by default`, `late notice` wording.
- **Why:** Without it both catalogues are hand-written text that drifts; with it a new tool or prompt omission cannot ship silently.
- **Dependencies/Impacts:** Depends on Steps 1–5. Leftover names/assertions are fixed by adding the catalogue/guide entry or `elsewhere` reason — the test's purpose, not an open question.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.PromptCoverageTest"` green; scratch-renaming one tool in a temporary edit makes it fail with the tool name in the message (revert before committing).

### Step 7 — Project rules, docs and TODO

- **What:** Record the two duties as project rules and update user-facing docs/TODO.
- **Where:** `AGENTS.md` (§5, §8, §11), `CORE.md` ("Rules that bite"), `docs/features.md` (new/updated settings/self-knowledge notes), `TODO.md` (both pending sections → checked/delivered entry; stale `PromptCoverageTest` pending references corrected). Review `assist/ScreenContext.kt:232-236`; its `PROMPT` only explains `[Assistant sheet]` notes and names `screen_*` tools, so no new sentence is needed for settings—record that review. Do not change code behavior here.
- **How:** Replace the existing self-description bullet in `AGENTS.md` §5 and add the instruct-user bullet with the wording below (keep no line-number anchors); replace/condense the equivalent bullet in `CORE.md` and keep its ≤90-line budget (currently 89 lines, so merge into the existing bullets rather than adding two new lines beyond the budget); add both to `docs/features.md` in the file's existing style; mark `TODO.md` items 30-37 and 45-50 checked and add a short `Já entregue` entry pointing at this plan. Grep `PromptCoverageTest`, `auto-conhecimento`, `Configuração e manual` in those docs to remove "pendente" wording. Proposed rule text:
  - AGENTS.md §5: "**O app tem de se conhecer.** A fonte é `agent/AppKnowledge.kt` (capacidades e allowlist) e `agent/SettingsGuide.kt` (mapa de Settings). Toda tool, capacidade, tela da gaveta, seção ou linha de Settings nova, renomeada ou removida atualiza a fonte, a autodescrição em `AgentRuntime.systemPrompt`/`LiveAssistCore`/`CallController`, `docs/features.md` e, quando a nota da planilha do assistente ou o uso de `screen_*` mudar, `assist/ScreenContext.kt:232` no mesmo commit; `PromptCoverageTest` e `SettingsGuideTest` são os portões." and "**Sabe instruir a configuração sem fingir mudar.** O prompt principal traz o mapa gerado de `SettingsGuide`; `open_settings` abre a seção pedida e `settings_status` lê o estado real. Só tools podem mudar configuração: hoje `work_hours` e `commitment_defaults` mudam padrões de baixo risco; chave, provedor, modelo, assinatura, roteamento, voz, wake word, retenção, perfis de navegador, allowlists de automação, pareamento, permissões e reset são UI-only e nunca podem ser dados como alterados. Nova linha de Settings exige nota no guia e teste; nova seção exige linha no mapa." Also review `assist/ScreenContext.kt:232-236` in this change: its `PROMPT` only explains `[Assistant sheet]` notes and names `screen_*` tools, so no new sentence is needed for settings; record that review in the final checklist.
  - CORE.md "Rules that bite": "**O app se conhece e sabe instruir.** `agent/AppKnowledge.kt` e `agent/SettingsGuide.kt` são a fonte; tool/capacidade/tela/seção/linha nova atualiza também `AgentRuntime.systemPrompt`, `LiveAssistCore`, `CallController`, `docs/features.md` e, quando a nota do assistente ou `screen_*` mudar, `assist/ScreenContext.kt`, no mesmo commit. `PromptCoverageTest` e `SettingsGuideTest` são os portões." + "**Configuração: explicar, abrir, nunca fingir.** `open_settings` abre e rola até a seção; `settings_status` lê o estado; só `work_hours` e `commitment_defaults` mudam padrões (chave/modelo/assinatura/roteamento/voz/wake word/retenção/perfis/allowlists/pareamento/permissões/reset são UI-only). Nunca diga que mudou o que não tem tool."
- **Why:** The user asked for the project rules to register self-knowledge and how to instruct the user; future sessions read `AGENTS.md`/`CORE.md`, not `TODO.md`.
- **Dependencies/Impacts:** Docs only; no code. `docs/features.md` remains the manual comparison reference; old `agent-self-knowledge-2026-12-09.md` can be annotated as superseded by this plan (no code impact).
- **Validation:** `git diff --check`; `python scripts/check-translations.py` reports 0 problems (no resource edits); visually confirm `CORE.md` remains within its 90-line header budget and no rule cites a source line number.

### Step 8 — Whole-suite and manual verification

- **What:** Prove no regression and that the agent now behaves as both TODO verification sections ask.
- **Where:** repository root; `TODO.md` update after results.
- **How:** `./gradlew :app:testDebugUnitTest` and compare failures against the known Windows baseline in `TODO.md` (handoff, machines, swipe, runtime packs) — any new failing class is a regression. `python scripts/check-translations.py`. On a device: ask "o que você sabe fazer?" and compare with `docs/features.md`; give an ambiguous task ("preciso organizar o dia") and check it offers focus, the plan, the inbox, a place or a list unprompted; ask when to leave for a meeting and confirm marks, not 30 minutes; ask `habit_add` weekly with no day and confirm the error; ask "como troco o modelo?", "como ligo o wake word?", "como pareio o computador?", "onde ficam as horas de silêncio?" — each answer names the right section/tool, opens/scrolls to it, and never claims to have changed UI-only settings; confirm `open_settings("data")` scrolls on device and a hidden section (e.g. routing in subscription mode) opens Settings without crash.
- **Why:** The unit suite cannot prove the model uses the new map/instruction; the manual pass is the acceptance evidence.
- **Dependencies/Impacts:** Needs a device with a provider key; manual pass does not change code. Record device answers in the PR/commit note.
- **Validation:** Suite green with no new failures; manual answers quoted in commit/PR note; translations 0 problems.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Prompt grows enough to cost latency/tokens | Medium | Low | Concise bullets; unit bounds on both blocks (`<4_000` + `<6_000` chars); measure before/after |
| `SettingsGuide` drifts from `Settings.kt` wording/rows | Medium | Medium | Source-scan equality test (`SettingsGuideTest`); any new row fails naming the key |
| Guide row copy becomes stale in Portuguese UI | Medium | Low | Prompt English canonical; `open_settings` returns localized title via existing resource resolver; user action works by section ID/scroll |
| `open_settings` triggers background-launch restrictions | Low | Medium | Tool is for interactive chat; failure returns plain error, no crash; test covers failure path; foreground Intent uses `SINGLE_TOP` |
| Existing weekly habits with no day stay dead | Certain | Low | Deliberate: no data migration; tools stop new ones; legacy rows keep not firing |
| `settings_status` leaks secrets or token | Low | High | Exact JSON field list in contract; test asserts absence of key/token/automation token; never include `apiKey`/`automationToken` |
| New tools break `LentToolsTest` / linked-computer contract | Medium | Medium | Add all four to `DeviceTools.PHONE_ONLY` with reasons; run `LentToolsTest` in Steps 4–5 |
| Direct enum package move breaks imports/tests | Low | Low | One enum import update in `Settings.kt`; compile/targeted tests in Step 1; no external references outside Settings |
| `SettingsScreen` scroll test is flaky with lazy recomposition/search | Medium | Low | Reset search in effect, await one frame, pure `settingsSectionIndex` test + Compose test with `waitUntil`/idle; hidden-section null path tested |

Blast radius: `AgentRuntime.systemPrompt` (every main turn), two voice prompts, Settings screen/route/intent extra, `DeviceTools.PHONE_ONLY`, four habit files, docs/rules. No schema, permission, exported component, or translation resource.

## 16. Test Strategy

- **Plain JUnit:** `AppKnowledgeTest` (catalogue shape/rendering/bound), `SettingsGuideTest` (enum/section/row source-scan sync, block/details), `SettingsSectionIndexTest` (pure index incl. hidden section), `VoiceKnowledgeTest` (both voice fronts wired).
- **Robolectric:** `PromptCoverageTest` (source scan + live registry + main-only prompt + stale lines + bounds), `HabitWeeklyToolTest` (tool boundary on in-memory DB), `OpenSettingsToolTest` (allowlist/intent/extras + all 13 localized title branches), `SettingsScreenFocusTest` (Compose scroll/pending clear), `SettingsStatusToolTest` (live JSON/no secrets), `WorkHoursToolTest` / `CommitmentDefaultsToolTest` (validation/no partial writes/per-event override).
- **Existing suites that must stay green:** `RuntimeTest`, `ProfilesTest`, `LentToolsTest`, `SettingsInteractionTest`, `SettingsLinesTest`, `SettingsDestructiveTest`, `ModelRoutingUiTest`, `ScreensTest`, `HabitPlanTest`, `HabitScheduleTest`, `HabitToolsTest`, `HabitWeeklyValidationTest`, `CallAgentTest`/`CallBridgeTest`, `LiveAssistTest`/`LiveFastTest`, `MediaToolsTest`, plus all screenshot tests that instantiate `SettingsScreen`.
- **Manual:** the six device checks in Step 8.
- **Not needed:** new fixtures beyond existing Robolectric/Compose helpers, a screenshot baseline change (no visual redesign), translation cases (no new keys).

## 17. Acceptance Criteria

- [ ] `PromptCoverageTest` fails when a `ToolSpec` is added without a catalogue/allowlist entry and passes on the current tree; `SettingsGuideTest` fails when a Settings section/row is added without a guide entry and passes on the current tree.
- [ ] `systemPrompt("x")` names `focus_start`, `plan_day`, `plan_apply`, `inbox_list`, `place_add`, `geofence_add`, `list_add`, `commitment_plan`, `time_until`, `person_date_add`, `gift_add`, `habit_update`, `habit_archive`, and carries `SETTINGS: WHERE EVERYTHING LIVES` with all 13 sections.
- [ ] Main prompt no longer contains "30 minutes before each meeting"; it states 20/25/start, per-event override, 0 off, and the late notice.
- [ ] Prompt distinguishes the app's calendar (tasks/habits, 30 entries/14 days, no routines) from the device calendar and names the screens, Capture, Explain and Stuck work.
- [ ] `LiveAssistCore.systemPrompt` and `CallController.systemPrompt` contain their capability block; no unchecked "ANYTHING" enumeration remains.
- [ ] `habit_add` and `habit_update` refuse a weekly habit with no day, leave DB untouched, and error says what to pass.
- [ ] `open_settings("power")` starts Settings with `settings_section=POWER`, result names the section and guide; invalid section does not launch; `SettingsScreen` scrolls to `data`/`background` and clears pending; hidden section lands on top without crash; `LaunchIntent.consumed` strips `settings_section`.
- [ ] `settings_status` returns live non-secret configuration and no API key/token; `work_hours`/`commitment_defaults` validate ranges and leave per-event overrides unchanged.
- [ ] Prompt tells the agent to explain and open Settings sections, never claim to change UI-only settings; only `work_hours`/`commitment_defaults` are writable config tools.
- [ ] `AGENTS.md`, `CORE.md`, `docs/features.md` and `TODO.md` record both rules/gates; no line-number anchors in the rules; `CORE.md` budget respected.
- [ ] `./gradlew :app:testDebugUnitTest` shows no failure outside the documented Windows baseline; `python scripts/check-translations.py` reports 0 problems.

## 18. Final Checklist

- [ ] All eight steps executed and each validated with its command.
- [ ] New tests added and green: `AppKnowledgeTest`, `SettingsGuideTest`, `VoiceKnowledgeTest`, `HabitWeeklyToolTest`, `OpenSettingsToolTest`, `SettingsSectionIndexTest`, `SettingsScreenFocusTest`, `SettingsStatusToolTest`, `WorkHoursToolTest`, `CommitmentDefaultsToolTest`, `PromptCoverageTest`.
- [ ] `assist/ScreenContext.kt:232-236` reviewed: its assistant-sheet prompt needs no settings/settings-map sentence; record this in the final checklist/PR note.
- [ ] No new lint/format configuration introduced; project has none (`AGENTS.md` §12).
- [ ] `DeviceTools.PHONE_ONLY` contains all four new tools with reasons; `LentToolsTest` green.
- [ ] No resource/translation change; `python scripts/check-translations.py` green.
- [ ] `AGENTS.md`, `CORE.md`, `docs/features.md`, `TODO.md` updated; rules carry no stale line references.
- [ ] Manual device checks in Step 8 pass and answers are recorded in PR/commit note.
- [ ] Commit touches only: `agent/AppKnowledge.kt`, `agent/SettingsGuide.kt`, `agent/AgentRuntime.kt`, `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `habits/HabitSchedule.kt`, `habits/HabitPlan.kt`, `tools/HabitTools.kt`, `tools/OpenSettingsTool.kt`, `tools/SettingsStatusTool.kt`, `tools/WorkHoursTool.kt`, `tools/CommitmentDefaultsTool.kt`, `ui/screens/Settings.kt`, `ui/screens/SettingsNav.kt`, `ui/screens/SettingsTitles.kt`, `ui/OpenRoute.kt` (only if needed; no route change expected), `MainActivity.kt`, `system/LaunchIntent.kt`, `remote/DeviceTools.kt`, the new test files, `AGENTS.md`, `CORE.md`, `docs/features.md`, `TODO.md` (and `assist/ScreenContext.kt` only if review finds a needed wording change).
