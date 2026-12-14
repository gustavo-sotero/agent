# Handoff — chat reliability, retry, actions, quiet background

- **SPEC:** `docs/plans/chat-reliability-and-actions-2026-12-04.md`
- **BASE:** `39ad9ea` — `Docs: log the 0.15.83 upstream sync` (branch `main`, before implementation)
- **HEAD:** `39ad9ea` — implementation is uncommitted in the working tree
- **Session:** same session that implemented the plan. The audit below must be treated as weaker than the cold pass this file exists for.

## CHECKS

Run in `C:\Users\gusta\Desktop\portfolio-projects\agent`.

| Command | Last result |
|---|---|
| `java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug --console=plain` | BUILD SUCCESSFUL in 32s |
| `python scripts/check-translations.py` | 54 locale folders, 0 problems |
| Targeted tests (watchdog, loop, provider cancellation, schema 9/10, resend, stalled notice, chat actions, human line, triage notice, model routing, runtime, translations, composio guard) | BUILD SUCCESSFUL; all listed tests green |
| `java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --console=plain` | 3978 tests, 19 failed, 10 skipped — see GAPS |

Focused rerun that disproved a product regression:

```bash
java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --console=plain \
  --tests com.past9.phoneaos.ReplyNotificationTest \
  --tests com.past9.phoneaos.ResendTest \
  --tests com.past9.phoneaos.TurnStalledNoticeTest \
  --tests com.past9.phoneaos.ChatActionsTest
```

BUILD SUCCESSFUL in 14s.

## TOUCHED

Production:

- `app/src/main/java/com/past9/phoneaos/agent/TurnWatchdog.kt` (new)
- `app/src/main/java/com/past9/phoneaos/agent/HumanLine.kt` (new)
- `app/src/main/java/com/past9/phoneaos/agent/AgentLoop.kt`
- `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`
- `app/src/main/java/com/past9/phoneaos/agent/Providers.kt`
- `app/src/main/java/com/past9/phoneaos/data/Db.kt`
- `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt`
- `app/src/main/java/com/past9/phoneaos/inbox/InboxTriage.kt`
- `app/src/main/java/com/past9/phoneaos/triggers/Watchers.kt`
- `app/src/main/java/com/past9/phoneaos/ui/ChatWindow.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
- `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- `app/src/main/res/values/strings_more.xml` and all 54 `app/src/main/res/values-*/strings_more.xml`
- `app/schemas/com.past9.phoneaos.data.AppDb/10.json` (new, generated)
- `TODO.md` (removed completed #32, #33, #35, #36, #38; added delivered bullet)

Tests:

- New: `TurnWatchdogTest`, `AgentLoopWatchdogTest`, `ProviderCancellationTest`, `ResendTest`, `TurnStalledNoticeTest`, `Schema10MigrationTest`, `HumanLineTest`, `TriageNoticeTest`
- Changed: `ChatActionsTest`, `Schema9MigrationTest`, `ModelRoutingTest`, `RuntimeTest`

## GAPS

1. Full suite is not green. 19 failures:
   - Known Windows/environment baseline: `HandoffTest` (3), `MachinesTest` (4), `NeedSwipeTest` (3), `RuntimePacksTest` (1), `ScreenSessionTest` (7).
   - `ReplyNotificationTest.aTurnThatChoseToSayNothingNotifiesNobody` failed once in the full run (extra notification, likely a stale/mid-flight `WorkService` notification or `ForegroundGuard` static leaked across Robolectric classes). It passes alone and in the focused batch above. Treat as order/timing flake, not yet hardened.
2. No device pass over the acceptance flows in §17; only the JVM suite and `assembleDebug`.
3. The implementation was reviewed in the same session. The independent audit is still required; re-derive every requirement from SPEC and code, do not trust this handoff as evidence.
4. `resend` refuses paired/remote chats and active turns/helpers/questions; this is intentional per D9/§7 but should be checked in the UI.
5. Subscription turns only get the 45-minute ceiling, not stall/repetition detection (D18). Partial subscription state is not reset by Regenerate.

## KNOWN DEFAULTS IMPLEMENTED (vetoable plan decisions)

- Regenerate only on the latest agent answer.
- Delete uses a 10-second Undo notice, not a confirmation dialog.
- Watchdog: 4 min no progress, 45 min ceiling, 6 identical tool calls.
- Retry continues the failed turn; Regenerate drops the exchange's model rows and re-asks.
- User actions open from a three-dot button; long-press stays with text selection.
- Watcher fire notifies with the script's `message`; triage sends one notification for the batch from the first item with a non-blank `why`.
