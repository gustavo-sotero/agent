# Plan: Take the original repo's updates without losing ours, and a tool for the next time

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-29
- **Scope:** Bring the 53 commits the original project gained since the fork point into this fork, keep everything this fork built (22 branch commits, 585 uncommitted entries, plus every convention file), and leave a repeatable `tools/upstream-sync.sh` that makes the next sync a ten-minute job instead of a forensic exercise.
- **Goal:** `main` contains upstream's work at `d74798c` and ours, the suite is as green as the documented baseline, the translation gate passes, nothing we wrote is gone, and `tools/upstream-sync.sh status` answers "what did the original do since we forked, what would it cost us, and did it touch anything we own?" in one command.
- **Architecture:** Git-level, no product architecture change. Three moving parts: (1) one snapshot commit that turns the invisible 585-file working tree into a commit that can be merged; (2) one `integrate/upstream-2026-11-29` branch where the merge and its six additive conflicts are resolved with "keep both sides"; (3) one bash tool in `tools/` (the repo's existing script convention) with four subcommands — `status`, `snapshot`, `merge`, `verify` — plus a recorded test-failure baseline and a `docs/upstream.md` sync log.
- **Tech Stack:** git 2.55 (merge-tree `--write-tree`), bash (`#!/usr/bin/env bash`, `set -euo pipefail`), Gradle 9.3.1 through `gradle/wrapper/gradle-wrapper.jar` (no `gradlew.bat` on this machine), Kotlin 2.2.10 build, Python 3 translation gate.
- **Spec:** this document; the fork evidence is `d74798c` (upstream tip) and `72ab230` (fork point).

## Decisions to veto

Each line is one `default — vetoable` row of §3, in row order. Flipping one is a sentence, not a rewrite.

1. **Row 2 — the 585 uncommitted entries become one snapshot commit** on `wip/local-2026-11-29`, not a stash and not an area-split series. Flip: split it into ~10 commits with the repo's area-prefix style (`UI:`, `Data:`, `Res:`) before merging.
2. **Row 4 — the helper is a bash script in `tools/`** plus `tools/upstream-sync-baseline.txt` and `docs/upstream.md`, with no CI workflow. Flip: add `.github/workflows/upstream-drift.yml` running `status` on a weekly schedule (upstream now ships `.github/`, so the directory exists after the merge).
3. **Row 5 — a merge, never a rebase**, on `integrate/upstream-2026-11-29`; `main` stays the integration branch and no force-push ever happens. Flip: cherry-pick only upstream's fixes (`fix/disk-full-failover` and friends) and skip upstream's features (PayPal, voice notes, file receive).
4. **Row 6 — the merge adopts upstream's `versionCode 185` / `versionName 0.15.82`**; this fork bumps only when it releases. Flip: bump to 186 / 0.15.83 in the same merge commit.
5. **Row 7 — the owned-path guard warns, it never blocks** (`AGENTS.md`, `CORE.md`, `opencode.json`, `skills-lock.json`, `.agents/`, `docs/plans/`, `docs/specs/`, `TODO.md`, `scripts/translation-allowlist.txt`). Flip: make it exit non-zero when upstream touches one of them.
6. **Row 9 — `verify` fails only on test classes that are not in the recorded baseline** (the 18 environmental failures on this Windows machine). Flip: any failure is fatal, and the 18 known ones must be fixed first.
7. **Row 10 — snapshot refs live under `refs/wip/<timestamp>` and are pushed to `origin`.** Flip: keep them local only (they survive `gc` either way, but not a lost disk).
8. **Row 12 — upstream's `tools/hooks/pre-commit` and `.gitleaks.toml` are kept as files but not installed** (`core.hooksPath` is left alone). Flip: `git config core.hooksPath tools/hooks`.

## Review Focus

The seven ways this sync goes wrong; each has a check in §16.

1. **The 585 files are still not in any commit when the merge starts** — the merge runs on top of a state that exists only on this disk, and a bad conflict resolution loses days of work. Check: `snapshot` ref exists and `git status --porcelain` is empty before `merge` is allowed to run (test `mergeIsRefusedOnDirtyTree`).
2. **A conflict is "resolved" by taking one side** — the six hunks are all additive; taking ours drops `receive_file`, `paypal`, `askWithOrigin`; taking theirs drops `rememberLoaded`, `propose`, the habit/place/inbox tools and `stopSpeaking`. Check: every conflict file compiles and `grep` for marker lines is empty (test `noConflictMarkersRemain`).
3. **The merge compiles but the tool registry silently loses a tool** — a tool that exists but is never registered is invisible at runtime, not at build time. Check: `AgentLoop`'s tool list contains all of ours plus `receive_file`, `phone_logs`, and `verify`'s registry count assertion (§16).
4. **The translation gate fails after the merge** — 221 of the changed files are `values-*/`; upstream ships a new `strings_note_player.xml` in all 54 locales, ours adds ~766 keys per locale in `strings_more.xml`. A line-based auto-merge that keeps both key sets is correct, but a key present in `values/` and missing in one locale is a gate failure. Check: `python scripts/check-translations.py --quiet` exits 0.
5. **Room schema drift** — our worktree is at `version = 9` with migrations 5→9, upstream is still at `version = 3` with one added DAO query. After the merge the database must still be 9 with all four migrations wired, and `app/schemas/com.past9.phoneaos.data.AppDb/9.json` must exist and stay committed. Check: §16 `roomVersionIsNine`, `schema9JsonExists`.
6. **The tool's `verify` cries wolf** — the suite already has 18 environmental failures; a tool that fails on those is ignored within a week. Check: the baseline file reproduces exactly those 18 and `verify --from-log` on a clean run exits 0 (test `verifyIgnoresBaselineFailures`).
7. **A future sync is run on a dirty tree again** — the exact state that made this one expensive. Check: `merge` exits non-zero with an actionable message and creates no branch (test `mergeIsRefusedOnDirtyTree`).

## Global Constraints

Every step inherits these; none may be traded away for a shorter diff.

- `targetSdk = 28` stays; the merge must not "fix" `ExpiredTargetSdkVersion` (upstream did not touch it, but the merge touches `app/build.gradle.kts`).
- Never rebase a branch that has been pushed; never `--force`, never `--force-with-lease`; never rewrite `main`.
- Our convention files are fork-owned and must survive byte-identical unless a step here says otherwise: `AGENTS.md`, `CORE.md`, `opencode.json`, `skills-lock.json`, `.agents/`, `docs/plans/`, `docs/specs/`, `TODO.md`.
- Tool output and status lines are English like the rest of `tools/`; conversation with the user stays Portuguese. User-visible app strings are not touched by this plan.
- No blocking work in a composable body or `remember {}` (`docs/screen-performance.md`): the `MainActivity` resolution keeps `rememberLoaded`, never upstream's `remember`.
- Scripts follow `tools/*.sh` convention: `#!/usr/bin/env bash`, header comment with usage and exit codes, `set -euo pipefail`, `ROOT="$(cd "$(dirname "$0")/.." && pwd)"` (`tools/build-runtime-pack.sh:1-10`, `tools/check-apk-signature.sh:1-12`).
- Nothing in the tool may execute code from upstream: no `core.hooksPath`, no `npm`/`gradle` invocation of merged scripts, no `eval`.
- The merge commit message follows the repo's area-prefix subject style: `Upstream: merge Past-da-king/agent main at d74798c`.
- "Done" = the suite has no failure outside `tools/upstream-sync-baseline.txt`, `python scripts/check-translations.py --quiet` exits 0, and `tools/upstream-sync.sh status` predicts no conflicts against the same upstream tip it just merged.

## 1. Context

This repository is a fork of `https://github.com/Past-da-king/agent` (`README.md:236`). The fork point is `72ab230` (2026-11-20, "Merge pull request #91 from Past-da-king/feat/debug-seam"). `origin` is `https://github.com/gustavo-sotero/agent` and its only branch is `main` at that same commit — **the 22 branch commits and the entire uncommitted working tree exist on one disk only**.

Upstream gained 53 commits and sits at `d74798c` (2026-11-27): file receive (`remote/ReceiveFileTool.kt`, `ReceiveFileStore.kt`), disk-full failover (`remote/DiskFull.kt`), answer-order recovery (`remote/AnswerOrderStatus.kt`, `docs/answer-order-recovery.md`), phone logs (`tools/PhoneLogsTool.kt`), PayPal (`paypal/PayPalApi.kt`, `paypal/PayPalTools.kt`, `ui/screens/PayPalConnect.kt`, `docs/paypal-hackathon.md`), the voice note player (`voice/NotePlayback.kt`, `voice/MediaHold.kt`, `ui/screens/NoteWaveform.kt`, `res/values*/strings_note_player.xml` in all 54 locales, `docs/voice-note-player.md`), plus `.gitleaks.toml`, `.github/workflows/secret-scan.yml` and `tools/hooks/pre-commit`.

This fork's 22 commits add smart insistent reminders (`docs/plans/history/smart-insistent-reminders-2026-11-23.md`), shell navigation feedback, the no-blocking-composition work (`docs/plans/history/no-blocking-composition-2026-11-24.md`) and the day features. On top of them the working tree holds 585 entries that were never committed: 438 modified, 139 untracked, 1 deleted, 7 staged renames into `docs/plans/history/`. Of those, 221 are `res/`, 149 `app/src/test/`, 72 `ui/`, and 16 `docs/` — including the untracked `docs/features.md`, `docs/specs/`, `docs/plans/general-habits-creation-sheets-2026-11-27.md` and `docs/plans/ui-ux-audit-remediation-2026-11-25.md`.

The uncommitted work is not cosmetic: `data/Db.kt` is at `version = 9` (line 504) with `MIGRATION_5_6` (526) … `MIGRATION_8_9` (569) wired at 579, while the committed blob is still at version 5; `values-af/strings_more.xml` goes from 756 to 1522 lines. `app/schemas/com.past9.phoneaos.data.AppDb/` now holds 1–9.json: Room wrote `9.json` on 2026-11-29 (35,506 bytes) and the file is still untracked, so publishing it belongs to the snapshot, not to the merge.

A dry run (`git merge-tree --write-tree`, non-destructive, also run against a `git stash create` snapshot of the working tree) shows the merge is small and additive: from the committed HEAD only two files conflict (`MainActivity.kt`, `remote/DeviceTools.kt`); from the real working tree six files and eleven hunks (`MainActivity.kt` 1, `agent/AgentLoop.kt` 1, `remote/DeviceTools.kt` 3, `ui/screens/Chat.kt` 2, `ui/screens/Connections.kt` 3, `voice/LiveSession.kt` 1). 119 files changed on both sides, 217 new files ours, 104 theirs, **zero path collisions**. Upstream touched none of our convention files. `versionCode`/`versionName` are unchanged by us (179 / 0.15.76) and 185 / 0.15.82 upstream, so the merge takes theirs without a conflict.

There is no script, hook or workflow anywhere in the repo for this: `tools/` holds `build-runtime-pack.sh`, `check-apk-signature.sh`, `check-call-bridge-hooks.mjs`, `check-whatsapp-call-scripts.mjs`, `gen_wear_faces.py`, `post-agent-prompt.py`, `gen-agent-prompt.mjs`, and nothing mentions upstream except `README.md`'s clone line.

## 2. Goal and Non-Goals

**Goal.** `main` at a merge commit that contains upstream `d74798c` and all of this fork's work; the working tree empty of `git status` noise; the branch and the snapshot published to `origin`; a tested `tools/upstream-sync.sh` that reports drift, protects the dirty-tree case, and verifies the gates against a recorded baseline; `docs/upstream.md` recording the sync; `CORE.md` and `AGENTS.md` carrying the playbook.

**Non-goals.**

- No rebase of `feat/smart-insistent-reminders`, no history rewrite, no force-push.
- No adoption *beyond* the merge: upstream's PayPal screen, voice note player and file-receive tools arrive as merged files, wired exactly as upstream wired them; this plan does not redesign them, test them, or translate their copy (upstream already ships all 54 locales).
- No fixing the 18 environmental test failures, and no attempt to make the Windows suite fully green.
- No CI workflow, no `.gitattributes`, no automatic git hook — all three are listed as vetoable rows or as post-merge follow-ups (§8).
- No change to product code, UI copy, or permissions beyond what the merge itself brings.

## 3. Decisions

`Source` is one of `user-confirmed`, `evidence <path:line>`, `judgment` (internal shape only), `default — vetoable`.

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | Keep `main` as the integration branch; `feat/smart-insistent-reminders` merges into it before the upstream merge, so the upstream merge happens on top of a complete, published branch | evidence `git ls-remote origin` (only `refs/heads/main`), `AGENTS.md:141` | merging upstream straight into the feature branch | The feature branch is unpublished; making it the only carrier of both histories would mix "our feature" and "their release" in one review. |
| 2 | The 585 uncommitted entries become one snapshot commit on `wip/local-2026-11-29`, merged into the feature branch | `default — vetoable` | area-split commits; `git stash`; leaving them uncommitted | A single commit is verifiable in one step and cannot lose a file; splitting 585 files into 10 non-compiling commits is riskier than the reviewability it buys. `stash` is not mergeable and is easy to drop. |
| 3 | The merge resolves every conflict by keeping both sides | evidence: the eleven hunks are additive (dry run output, §1) | taking ours; taking theirs | Both sides add distinct behaviour; either single-sided choice silently deletes a feature or a tool. |
| 4 | The helper is `tools/upstream-sync.sh` (bash) + `tools/upstream-sync-baseline.txt` + `docs/upstream.md` | evidence `tools/build-runtime-pack.sh:1-10`, `tools/check-apk-signature.sh:1-12`; `default — vetoable` (row 2) | Python in `scripts/`; a `.mjs` in `tools/`; an agent skill; a CI job | The shell is the only place already used for workflow scripts that drive `git`; Python here buys nothing, and a skill would carry instructions without the automation. |
| 5 | Merge, never rebase; integration on `integrate/upstream-2026-11-29` | `default — vetoable` (row 3) | rebase onto upstream; cherry-pick the fixes only | A rebase replays 22 commits and resolves the same hunks up to 22 times; cherry-picking throws away upstream's features, which is not what was asked. |
| 6 | Adopt upstream's `versionCode 185` / `versionName 0.15.82` at merge | evidence `app/build.gradle.kts:19-20` (ours 179/0.15.76, unchanged since the fork point), upstream `d74798c` (185/0.15.82) | bump to 186/0.15.83 in the merge | Taking the higher upstream code keeps install-over-install working; a bump of our own belongs to a release, not to a merge. |
| 7 | Owned-path guard on `AGENTS.md`, `CORE.md`, `opencode.json`, `skills-lock.json`, `.agents/`, `docs/plans/`, `docs/specs/`, `TODO.md`, `scripts/translation-allowlist.txt` | `default — vetoable` (row 5) | guard everything we changed; guard nothing | These are the files that encode our preferences; they are the ones whose silent loss would be invisible in a green build. |
| 8 | `snapshot` uses `git stash create` + `git update-ref refs/wip/<timestamp>` and never moves a branch | evidence: this exact technique already dry-ran this merge without touching a file | a temporary commit on the current branch; `git stash push` | `stash create` writes objects and moves no ref, so it is safe on a tree someone is still editing. |
| 9 | `verify` compares the failing test classes against a recorded baseline of 18 environmental failures and fails only on new ones | evidence: full-suite baseline on this machine (HandoffTest 3, MachinesTest 4, NeedSwipeTest 3, RuntimePacksTest 1, ScreenSessionTest 7, 3755 tests run) | fail on any failure; skip tests entirely | The 18 are environmental and would make the tool permanently red; a recorded baseline turns "is this mine?" into a diff. |
| 10 | Snapshot refs are published to `origin` in Step 1; `snapshot` itself only prints the push command | `default — vetoable` (row 7) | local-only refs; the script pushing on its own | The failure this plan exists for is a single disk holding everything unpublished, but a safety net that pushes without being asked is a surprise, not a net (§10). |
| 11 | The integration branch is deleted after it lands on `main`; `feat/smart-insistent-reminders` and `wip/local-2026-11-29` are kept and pushed | judgment | keep every branch; delete everything | The merge branch has no further use; the feature branch is the record of what we built. |
| 12 | Upstream's `tools/hooks/pre-commit` and `.gitleaks.toml` are merged as files but not installed | `default — vetoable` (row 8) | `core.hooksPath tools/hooks` | Running upstream code on every commit of this fork is a security decision, not a merge side effect (§10). |
| 13 | Room stays at `version = 9` with migrations 5→9; the merge adds no migration | evidence `data/Db.kt:504,526,569,579`; upstream changes only one DAO query and keeps `version = 3` | bump to 10 to "mark" the merge | Upstream's single query adds no table or column; a version bump with no schema change would ship a pointless migration. |
| 14 | `app/schemas/com.past9.phoneaos.data.AppDb/9.json` is committed with the snapshot | evidence: the file exists (35,506 bytes, written 2026-11-29) and `git status` lists it as untracked | hand-write the JSON; skip the file | Room wrote the real DDL; hand-writing it would fabricate what Room emits. |
| 15 | Gates run on this machine through the wrapper jar and `python`, not `./gradlew`/`python3` | evidence: no `gradlew.bat`; `python3` is an App Execution Alias stub, `python` is 3.14.6 | require WSL or Git Bash-only tooling | The tool must work where the work happens; `python3` fails here and `./gradlew` needs a POSIX shell. |
| 16 | `AGENTS.md` §11's version line is updated to 185 / 0.15.82 in the same change | evidence `AGENTS.md:152` ("currently 179 / 0.15.76") | leave it stale | That line is the fork's own trap list; leaving it wrong teaches the next agent the wrong number. |

## 4. Architecture

Two layers, deliberately separated: a **one-time integration** (branches and commits) and a **reusable tool** (a script that reads git, never writes history unless asked).

```mermaid
graph LR
  A[main 72ab230] --> B[feat/smart-insistent-reminders 50c2186]
  W[wip/local-2026-11-29<br/>585 files, snapshot commit] --> B
  B --> I[integrate/upstream-2026-11-29]
  U[upstream main d74798c<br/>53 commits] --> I
  I --> M[merge commit<br/>6 files, keep both sides]
  M --> A2[main = integrated]
  A2 --> O[origin: main, feat, refs/wip]
```

The tool is a read-only reporter plus two guards:

```
tools/upstream-sync.sh
  status    fetch upstream, print base/ahead/behind, overlap, dry-run conflicts, owned-path hits, dirty-tree warning
  snapshot  write refs/wip/<timestamp> from the current tree+index, move nothing
  merge     refuse if dirty; create integrate/upstream-<date> from HEAD; git merge --no-ff <upstream tip>; list conflicts
  verify    run the gates; diff failing classes against tools/upstream-sync-baseline.txt
```

Design rationale: `status` must be safe to run at any moment in any state (it is the command a person runs first, often with work in progress), so it never writes a ref and never checks out. `merge` is the only command that changes history, and it is the only one with a precondition. `verify` is separated because it is slow and because the baseline belongs to the machine, not to the repository's history.

## 5. Contracts

### 5.1 CLI

```
Usage: tools/upstream-sync.sh [status|snapshot|merge|verify] [options]

Options:
  --url <url>     upstream repository; default $UPSTREAM_URL or
                  https://github.com/Past-da-king/agent
  --ref <ref>     upstream branch to track; default main
  --no-fetch      do not fetch; use the last fetched upstream tip
  --from-log <f>  verify only: parse an existing Gradle test log instead of running the suite
  --quiet         verify only: print the summary and nothing else on success
  -h, --help

Exit codes:
   0  up to date / nothing to do / all gates green
  10  upstream is ahead, merge predicted clean
  11  upstream is ahead, merge predicted to conflict
  20  verify found test failures outside the baseline
   1  usage error, dirty tree where cleanliness is required, or a failed gate
```

### 5.2 `status` output (stable, one fact per line, greppable)

```
upstream:      https://github.com/Past-da-king/agent (main)
upstream tip:  d74798c 2026-11-27 Merge pull request #101 ...
merge base:    72ab230 2026-11-20 Merge pull request #91 ...
behind: 53   ahead: 22
files: upstream 250   ours 490   both 119
conflicts: 6 files, 11 hunks
  app/src/main/java/com/past9/phoneaos/MainActivity.kt (1)
  ...
owned paths touched by upstream: none
working tree: 585 entries uncommitted — run `tools/upstream-sync.sh snapshot` or commit before merging
```

`--quiet` keeps only the `behind:`/`conflicts:` lines.

### 5.3 Baseline file

`tools/upstream-sync-baseline.txt` — one `Class.method` per line, `#` comments allowed, empty lines ignored, sorted. It is generated once from a real suite log inside the implementation step, never typed by hand:

```bash
# from a full :app:testDebugUnitTest log taken on 2026-11-29
grep -E '^com\.past9\.phoneaos\.[A-Za-z0-9_.]+ > .* FAILED$' build/test.log \
  | sed 's/ > /./; s/ FAILED$//' | sort -u > tools/upstream-sync-baseline.txt
```

It must come out with no class other than five, as measured on 2026-11-28: `HandoffTest` (3), `MachinesTest` (4), `NeedSwipeTest` (3), `RuntimePacksTest` (1), `ScreenSessionTest` (7). The counts move as tests are edited, so the file stores `Class.method` and the step compares classes; a sixth class in that log is either a new regression or a stale memory, and Step 3 stops to find out which. The uncommitted work adds 149 test files, so the first run after the snapshot is expected to differ from that measurement — anything new there is ours, not the merge's.

### 5.4 Files created or changed

| Path | Change |
|---|---|
| `tools/upstream-sync.sh` | new |
| `tools/upstream-sync-baseline.txt` | new |
| `tools/test-upstream-sync.sh` | new |
| `docs/upstream.md` | new |
| `CORE.md` | add a playbook subsection |
| `AGENTS.md` | §6 command, §11 version line, §11 trap |
| `docs/plans/upstream-sync-2026-11-29.md` | this plan (moves to `docs/plans/history/` when finished) |

## 6. Data Flow

1. `snapshot` reads `git stash create` (which writes a tree + commit object from the current index and working tree) and points `refs/wip/<utc timestamp>` at it. Nothing else moves; `git status` is unchanged.
2. `status` fetches `main` from the upstream URL into `FETCH_HEAD` (no remote needs to exist), computes `git merge-base HEAD FETCH_HEAD`, then runs `git merge-tree --write-tree --name-only HEAD FETCH_HEAD` and counts conflicted paths from its output. Nothing is written to the repository.
3. `merge` requires a clean tree, creates the integration branch, and hands the actual merge to `git merge --no-ff`, which writes `MERGE_HEAD` and conflict markers. The tool stops there: resolution is a human/agent decision, printed as a rule (`keep both sides`), not automated.
4. `verify` runs the suite (or parses `--from-log`), extracts `Class > method FAILED` lines, and sets the difference against the baseline file. It then runs the translation gate and the two structural assertions (Room version, tool registry count).

## 7. Integrations and Dependencies

- **git 2.55** — `merge-tree --write-tree` needs ≥ 2.38; the script checks the flag and, when absent, prints `conflicts: unknown (git too old)` and exits 0 instead of lying.
- **Gradle** — no `gradlew.bat` on this machine; the wrapper is invoked as `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain <task>` from the repo root (§15 evidence). The script uses `./gradlew` when it is executable and falls back to the jar otherwise.
- **Python** — `python` (3.14.6) exists, `python3` does not. The script probes `python3`, then `python`, then `py -3`, exactly like `TranslationsCheckTest` already does.
- **Upstream** — a public repository fetched over https; no credential, no token, no remote required. Failure mode: network down → `status` prints `upstream unreachable` and exits 1 without touching refs.
- **Build, dependencies, permissions** — upstream's build change since the fork point is two lines, `versionCode`/`versionName` only (`git diff --stat 72ab230..d74798c -- app/build.gradle.kts` → `2 insertions(+), 2 deletions(-)`); `gradle/libs.versions.toml`, `settings.gradle.kts` and `app/src/main/AndroidManifest.xml` are untouched. No new module, no new dependency, no new permission arrives with this merge, so no dependency resolution or permission-justification work is created by it.

## 8. Business Rules

- `merge` never runs on a tree with uncommitted changes; `status` and `snapshot` always may.
- `merge` never deletes a branch, never rebases, never pushes.
- A conflict is never resolved by the tool; it prints the six-file rule and stops.
- Snapshot refs are never deleted by the script; pruning them is a manual, explicit act.
- The baseline file may only grow through a reviewed commit, never at runtime.
- `verify` treats "0 tests run" as a failure of the tool, not a pass.
- Owned-path warnings are printed once per run, listing every hit.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| upstream unreachable | `status`/`merge` print `upstream unreachable: <reason>` and exit 1; no ref moves |
| `upstream` ref missing and `--no-fetch` given | exit 1 with the instruction to run without `--no-fetch` |
| dirty tree on `merge` | exit 1, print the entry count and both remedies (`snapshot` or commit); no branch created |
| integration branch already exists | exit 1 with the existing branch name; never reuse silently |
| `merge` conflicts | exit 0 (the merge started as asked) and print `conflicts: N files` + the resolution rule; the repo is left mid-merge on purpose |
| git too old for `merge-tree` | `conflicts: unknown`; exit 0 with a warning |
| suite log has no `FAILED` lines and no summary | `verify` exits 1 with `could not read test results` |
| translation gate missing python | exit 1 naming the three probes tried |
| `snapshot` with nothing to snapshot (clean tree) | exit 0, `nothing to snapshot` |

## 10. Security

- The tool never executes merged content: no hook installation, no `npm`, no `eval`, no sourcing of upstream files. `tools/hooks/pre-commit` from upstream stays an inert file.
- No secret is read or written; the upstream URL is public and hardcoded with an override.
- Snapshot refs may contain in-progress secrets *if the user ever had them in a file*; they are pushed only to the fork's own private/public `origin` the user already governs. The plan mentions this in `docs/upstream.md` rather than pushing silently: `snapshot` prints the ref and the push command instead of pushing it (row 10 covers the push being allowed; execution stays explicit).
- Resolving conflicts by "keep both sides" must not reintroduce a deleted guard: after resolution, `grep -rn "<<<<<<<\|>>>>>>>" app/ tools/` must be empty and the diff of `AGENTS.md`/`CORE.md` must be empty.

## 11. Performance

- One fetch and one `merge-tree` per `status`: sub-second on this tree (490 changed files). No full-history walk beyond `rev-list --count`.
- `verify` is the only slow command (full suite ≈ 12 min on this machine); `--from-log` exists so a run can be re-analysed without repeating it.

## 12. Observability

- Every command prints a first line naming what it did (`upstream-sync: status (upstream main d74798c)`), so a pasted log is self-describing.
- `docs/upstream.md` holds a sync log table: date, base, upstream tip, conflicts, resolution, gate result, merge commit. It is the human record the script cannot infer.

## 13. Migrations

- **Database:** no schema change. Room stays at `version = 9` (`data/Db.kt:504`) with `MIGRATION_5_6`…`MIGRATION_8_9` wired at 579. Upstream's `data/Db.kt` change is one DAO query (`DELETE FROM chat_items WHERE id = :id`), which adds no table, column or index.
- **Schema history:** `app/schemas/com.past9.phoneaos.data.AppDb/9.json` already exists (written by a build on 2026-11-29, still untracked) and is committed in the snapshot step; the merge must not overwrite it, so the history keeps no hole (1–9 present).
- **Rollback:** the merge is a commit; `git reset --hard feat/smart-insistent-reminders` returns to our branch, and `refs/wip/…` returns to the pre-merge working tree. Nothing is deleted, so no migration rollback is needed.

## 14. Implementation Steps

### Step 1 — Publish what already exists

- **What:** Put the current working tree and the unpublished branch somewhere other than this disk.
- **Where:** git refs; no file changes.
- **How:** `tools/upstream-sync.sh snapshot` (after Step 2 lands) or, before the script exists, the same two commands by hand: `SHA=$(git stash create)`, `git update-ref refs/wip/$(date -u +%Y%m%dT%H%M%SZ) "$SHA"`. Then commit the snapshot on a new branch `wip/local-2026-11-29` off `feat/smart-insistent-reminders` (`git switch -c wip/local-2026-11-29`, `git add -A`, commit `WIP: local state as of 2026-11-29 (585 files)`), and push `wip/local-2026-11-29`, `feat/smart-insistent-reminders`, `main` and `refs/wip/*` to `origin`.
- **Why:** Every later step assumes the work is recoverable from a commit; today it is not.
- **Dependencies/Impacts:** none; first step.
- **Validation:** `git status --porcelain` empty; `git log --oneline -2` shows the snapshot; `git ls-remote origin` lists `main`, `feat/smart-insistent-reminders`, `wip/local-2026-11-29`; `git for-each-ref refs/wip` lists at least one ref.

### Step 2 — `tools/upstream-sync.sh`: `status` and `snapshot`

- **What:** The read-only half of the tool.
- **Where:** `tools/upstream-sync.sh` (create).
- **How:** Bash with the repo's script shape (`tools/build-runtime-pack.sh:1-10`): shebang, header block with usage and the exit-code table from §5.1, `set -euo pipefail`, `ROOT=…`, `usage()`/`die()` helpers, `parse_args`, then `cmd_status` and `cmd_snapshot`. `status`: fetch `$URL` `$REF` with `--no-tags` into `FETCH_HEAD` unless `--no-fetch`, compute base/tip/subject with `git merge-base` + `git log -1 --format=%h%x20%ad%x20%s --date=short`, counts with `git rev-list --count`, file counts with `git diff --name-only | wc -l`, overlap with `comm` over two sorted lists, conflicts with `git merge-tree --write-tree --name-only` (guard: `git merge-tree -h 2>&1 | grep -q -- --write-tree`), owned-path hits by grepping the upstream diff against the §3-row-7 list, dirty count from `git status --porcelain`. `snapshot`: `git stash create`, `git update-ref "refs/wip/$(date -u +%Y%m%dT%H%M%SZ)"`, print ref + `git show --stat` + the push command. Exit `10`/`11` from `status` per §5.1.
- **Why:** This is the command that makes the next sync cheap, and it is safe in any tree state.
- **Dependencies/Impacts:** none; no other file changes.
- **Validation:** run in this repo — `status` prints `behind: 53`, lists the six conflicted files, `owned paths touched by upstream: none`, and the 585-entry warning; `snapshot` prints a ref and leaves `git status --porcelain` byte-identical (compare counts before/after).

### Step 3 — `tools/upstream-sync.sh`: `merge` and `verify`, baseline, self-test

- **What:** The two commands that change state or judge it, plus the recorded baseline and a test double.
- **Where:** `tools/upstream-sync.sh` (modify), `tools/upstream-sync-baseline.txt` (create), `tools/test-upstream-sync.sh` (create).
- **How:** `merge`: refuse when `git status --porcelain` is non-empty (exit 1, both remedies), refuse when `integrate/upstream-<date>` exists, `git switch -c`, `git merge --no-ff --no-commit FETCH_HEAD` … then `git commit` only when `git diff --name-only --diff-filter=U` is empty, else print the conflicted files, the count of hunks, and the rule `keep both sides` and leave the merge open. `verify`: probe `./gradlew` then `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain`, run `:app:testDebugUnitTest` (or read `--from-log`), extract `^com\.past9\.phoneaos\.[A-Za-z0-9_.]+ > .* FAILED$` into `Class.method`, `sort -u` and `comm -13` against the baseline; then probe `python3`/`python`/`py -3` and run `scripts/check-translations.py --quiet`; then assert `version = 9` in `data/Db.kt` and that `MIGRATION_8_9` appears in `addMigrations`. Baseline file: the 18 environmental tests, one per line. `tools/test-upstream-sync.sh`: creates two temp repos (`git init`, one commit each, `file://` URL), and asserts the seven cases of §16 with `assert_eq`.
- **Why:** Without a baseline the tool is permanently red on this machine; without the dirty-tree guard it repeats today's failure.
- **Dependencies/Impacts:** Step 2's helpers; used by Steps 4 and 5.
- **Validation:** `bash tools/test-upstream-sync.sh` prints `ok N` and exits 0; `tools/upstream-sync.sh verify --from-log <log>` on a suite log with only the 18 known failures exits 0, and exits 20 when a line for an unlisted class is pasted in.

### Step 4 — Integrate upstream on top of everything

- **What:** The real merge, with the six conflicts resolved by keeping both sides.
- **Where:** `app/src/main/java/com/past9/phoneaos/{MainActivity.kt,agent/AgentLoop.kt,remote/DeviceTools.kt,ui/screens/Chat.kt,ui/screens/Connections.kt,voice/LiveSession.kt}`.
- **How:** `git switch feat/smart-insistent-reminders && git merge wip/local-2026-11-29` (fast-forward or a clean merge commit — the snapshot branch was cut from it), then `tools/upstream-sync.sh merge`, then per file: `MainActivity.kt` keep `val phoneFiles = com.past9.phoneaos.ui.rememberLoaded(resumed) { phoneFilesAllowed() } ?: false`, keep upstream's `paypal = paypalLabel` argument, and keep `bottomPadding = listPad` (only fall back to `barPad + 24.dp` if `listPad` no longer exists after the merge); `AgentLoop.kt` keep both `propose(...)` and `askWithOrigin(...)`; `DeviceTools.kt` keep our `habit_`/`place_`/`geofence_`/`inbox_` names, groups and tool instances **and** upstream's `receive_file`, `phone_logs -> "logs"`, `ReceiveFileTool(context)`; `Chat.kt` and `Connections.kt` keep both parameter additions; `LiveSession.kt` keep both `stopSpeaking()` and upstream's media-hold block. Then `git add` the resolved files and commit with the subject from §Global Constraints.
- **Why:** A single-sided resolution would silently delete a tool, a screen parameter or a guard; the dry run proves both sides are additive.
- **Dependencies/Impacts:** Steps 1 and 2; produces the merge commit that Step 5 verifies.
- **Validation:** `git diff --name-only --diff-filter=U` empty; `grep -rn "<<<<<<<\|>>>>>>>\|=======" app/` empty; `git show --stat HEAD` contains upstream's new files (`remote/ReceiveFileTool.kt`, `paypal/PayPalTools.kt`, `voice/NotePlayback.kt`, `.gitleaks.toml`); `git diff 72ab230..HEAD -- AGENTS.md CORE.md docs/plans | wc -l` equals the same diff before the merge (our convention files untouched by it).

### Step 5 — Verify the merged tree

- **What:** Prove the merge is green in the only sense this repo has.
- **Where:** no source files; `app/schemas/com.past9.phoneaos.data.AppDb/9.json` is already on disk and only needs to be committed.
- **How:** `tools/upstream-sync.sh verify` (suite + translations + Room assertions); the build regenerates `9.json` if the schema changed — commit whatever it writes, so the file matches the code; then a debug build (`assembleDebug`) to prove the merge compiles past the unit tests' reach.
- **Why:** Auto-merge can compile in `main`'s files and still fail where 490 of our files and 250 of theirs meet; the build is the only proof.
- **Dependencies/Impacts:** Step 4.
- **Validation:** `verify` exits 0; the failing classes are a subset of the baseline; translations exit 0; `app/schemas/com.past9.phoneaos.data.AppDb/9.json` exists; `assembleDebug` succeeds.

### Step 6 — Document the workflow

- **What:** Make the tool discoverable the way this repo makes things discoverable.
- **Where:** `docs/upstream.md` (create), `CORE.md` (add `### Upstream update` under `## Playbooks` at line 51), `AGENTS.md` (§6 command block at line 59, §11 trap at line 141, and the `versionCode`/`versionName` line).
- **How:** `docs/upstream.md`: what the fork is, the fork point, the four commands with one example each, the sync log table (first row: 2026-11-29, `72ab230` → `d74798c`, 6 files/11 hunks, keep-both, result), the owned-path list and why, the baseline's meaning, and the three rules (merge only, never rebase, never force-push). `CORE.md`: a five-line playbook. `AGENTS.md`: one command line in §6 and one trap line (`the tree is chronically dirty — run tools/upstream-sync.sh status before touching upstream`), and correct the version pair to 185 / 0.15.82.
- **Why:** The repo's own rule is that a procedure lives where agents read it (`CORE.md:51`), and a tool nobody finds is not a tool.
- **Dependencies/Impacts:** Steps 2–5 (the numbers in the log row).
- **Validation:** `docs/upstream.md` exists and its commands match `--help`; `CORE.md` renders the new section under Playbooks; `AGENTS.md` no longer says 179 / 0.15.76.

### Step 7 — Land and publish

- **What:** `main` becomes the integrated line and `origin` catches up.
- **Where:** git refs.
- **How:** `git switch main && git merge --no-ff integrate/upstream-2026-11-29` with the subject `Upstream: integrate Past-da-king/agent main at d74798c`, push `main`, `feat/smart-insistent-reminders`, `wip/local-2026-11-29` and `refs/wip/*`, then delete `integrate/upstream-2026-11-29` locally.
- **Why:** The whole point is that no part of this history stays on one disk.
- **Dependencies/Impacts:** Step 5 green, Step 6 written.
- **Validation:** `git ls-remote origin` lists all three branches; `tools/upstream-sync.sh status` against `d74798c` prints `behind: 0`; `git branch` no longer lists the integration branch.

### Step 8 — Move the plan to history and open the follow-ups

- **What:** Close the loop the way the repo does (`AGENTS.md:46`, plans move to `docs/plans/history/` as a rename).
- **Where:** `docs/plans/history/upstream-sync-2026-11-29.md` (rename).
- **How:** `git mv docs/plans/upstream-sync-2026-11-29.md docs/plans/history/`, add a `## Outcome` line to the plan (what actually happened, including any conflict that needed more than "keep both sides"), commit `Docs: close the upstream-sync plan`. File the follow-ups in `TODO.md` rather than doing them here: `.gitattributes` with `* text=auto eol=lf` (and a one-time `git add --renormalize .`), a weekly `upstream-drift` workflow, and the pre-commit hook decision.
- **Why:** A plan that stays in `docs/plans/` implies work in flight; the follow-ups are real but separate.
- **Dependencies/Impacts:** Step 7.
- **Validation:** `docs/plans/upstream-sync-2026-11-29.md` no longer exists; `TODO.md` lists the three follow-ups; the suite is untouched by this step.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Snapshot commit captures a half-finished migration and the merge builds on it | Medium | High | Step 5's `assembleDebug` + `verify`; if the snapshot does not build, fix it *before* the merge (it is our code, not the merge's) |
| A conflict resolved by taking one side | Low (only six files) | High (a tool or feature vanishes silently) | Review Focus 2, the registry assertion in §16, and the diff of `AGENTS.md`/`CORE.md` |
| Translation gate red after merge because one locale misses a key | Medium | Medium | Step 5 runs it before landing; repairing one locale's key is a small, local fix |
| Adopting `versionCode 185` collides with a future fork release | Low | Low | Recorded in `docs/upstream.md` and `AGENTS.md` §11 |
| Upstream's `.github/workflows/secret-scan.yml` runs on push and fails the fork's first CI | Medium | Low | It scans only; a failure is visible, not blocking. Decide afterwards whether to keep the workflow |
| `git merge-tree` behaves differently on an older git | Low | Low | The guard prints `conflicts: unknown` instead of a wrong answer |
| The suite takes 12 minutes and the tool gets bypassed | Medium | Medium | `--from-log` makes a re-analysis free; `docs/upstream.md` shows the two-step usage |
| Upstream's new screens (PayPal, voice note, file receive) are never exercised at runtime | Medium | Low | The merge compiles them and the gate checks their 54 locales; opening each entry point on a device belongs to the release check, since the repo has a single instrumented test and no emulator assumption |

Blast radius: the merge touches the app's compile surface broadly (490 files ours, 250 theirs), but no behaviour is invented by this plan; the only new behaviour in the product is upstream's, arriving wired as upstream wrote it.

## 16. Test Strategy

**Unit level (the only automated level this repo has for tooling):** `tools/test-upstream-sync.sh`, `git init`-based, `file://` remotes, no network, temp dirs from `$TMPDIR`/`$TEMP`, cleanup on exit. Cases:

| Test | Asserts |
|---|---|
| `statusIsCleanWhenUpToDate` | exit 0, `behind: 0`, no conflict lines |
| `statusReportsCleanMerge` | exit 10, `behind: 1` |
| `statusReportsConflicts` | exit 11 and the conflicting path listed, with hunk count |
| `statusWarnsOnOwnedPath` | exit 0 and `owned paths touched by upstream: AGENTS.md` |
| `snapshotLeavesTreeUntouched` | ref under `refs/wip/`, `git status --porcelain` identical before/after, `git show <ref>:<file>` readable |
| `mergeIsRefusedOnDirtyTree` | exit 1, no branch created, message names `snapshot` |
| `verifyIgnoresBaselineFailures` | `--from-log` with only baseline failures → exit 0 |
| `verifyFailsOnNewClass` | log plus one unlisted class → exit 20 and the class named |

**Android/JVM level (existing suite, no new tests required by this plan):** the merge is validated by `:app:testDebugUnitTest` against the 18-failure baseline, plus two structural assertions inside `verify`:

- `roomVersionIsNine` — `data/Db.kt` contains `version = 9,` and `MIGRATION_8_9` inside `addMigrations`.
- `toolRegistryIsComplete` — `remote/DeviceTools.kt` contains `receive_file`, `phone_logs`, `habit_`, `place_`, `inbox_`; `AgentLoop` contains both `propose` and `askWithOrigin`.

**Gate level:** `python scripts/check-translations.py --quiet` exit 0; `grep` for conflict markers empty; `assembleDebug` succeeds.

## 17. Acceptance Criteria

- [ ] `git status --porcelain` is empty and `origin` has `main`, `feat/smart-insistent-reminders` and `wip/local-2026-11-29`.
- [ ] `main` contains `d74798c` (`git merge-base --is-ancestor d74798c main` exits 0).
- [ ] The six conflict files compile, with no marker lines anywhere in `app/` or `tools/`.
- [ ] `remote/DeviceTools.kt` registers our four tool groups and upstream's `receive_file`/`phone_logs`; `AgentLoop` has both `propose` and `askWithOrigin`.
- [ ] `tools/upstream-sync.sh` runs `status`, `snapshot`, `merge`, `verify` per §5.1, and `bash tools/test-upstream-sync.sh` passes.
- [ ] `tools/upstream-sync.sh status` on the merged tree with the same upstream tip predicts `behind: 0`.
- [ ] `:app:testDebugUnitTest` has no failure outside `tools/upstream-sync-baseline.txt`; `assembleDebug` succeeds.
- [ ] `python scripts/check-translations.py --quiet` exits 0.
- [ ] `data/Db.kt` is still `version = 9` with 5→9 wired, and `app/schemas/com.past9.phoneaos.data.AppDb/9.json` is committed.
- [ ] `versionCode 185` / `versionName 0.15.82` in `app/build.gradle.kts`, and `AGENTS.md` §11 matches.
- [ ] The merge brings no new dependency, module or Android permission: `git diff 72ab230..HEAD -- gradle/libs.versions.toml settings.gradle.kts app/src/main/AndroidManifest.xml` is empty.
- [ ] `AGENTS.md`, `CORE.md`, `opencode.json`, `skills-lock.json`, `.agents/`, `docs/plans/` carry our content, unchanged by the merge (diff empty).
- [ ] `docs/upstream.md` exists with the first sync-log row; `CORE.md` has the playbook; the plan is under `docs/plans/history/` with an outcome line.

## 18. Final Checklist

- [ ] All steps executed and validated
- [ ] `bash tools/test-upstream-sync.sh` green; `verify` green against the baseline
- [ ] No conflict markers, no force-push, no rebase, no history rewrite
- [ ] Our convention files byte-identical to before the merge
- [ ] Docs updated (`docs/upstream.md`, `CORE.md`, `AGENTS.md`, plan outcome)
- [ ] Nothing from the 585-entry working tree lost: every path present in `wip/local-2026-11-29`

## Outcome

Done on 2026-11-29. The 593-entry working tree became `a1702f6` on `wip/local-2026-11-29` (fast-forwarded into `feat/smart-insistent-reminders`), and `refs/wip/20261129T201122Z` holds the tree without a branch; all four were pushed to `origin`. Upstream `d74798c` merged as `166087f` on `integrate/upstream-20261129`: exactly the six files and eleven hunks the dry run predicted, every one resolved by keeping both sides. Three things the merge needed beyond the hunks, all found by running the gates instead of reading the diff:

1. `MeshDevice.line` — the fork had dropped the field to keep its rows localized, but upstream's `RemoteSession.meshDevices()` sets it for the answering device (answer-order sentence plus the node's availability warning). It came back as `val line: String? = null`, filled only for the answering device, so the banner works and every other row still draws from `deviceKind`/`deviceLine`.
2. The seven `answer_order_*` strings upstream shipped in `values-es` only; the other 53 locales got `strings_answer_order.xml`, and the gate went from 54 folders failing to `0 problem(s)`.
3. `RemoteSession`'s first read leaked an `RpcException` when the link closed mid-read, which surfaced as `ProductRowTest` failing in a later test. `connectSync`/`readRunState`/`pushDictations` are now `runCatching`, like the resend beside them.

`assembleDebug` passed and `tools/upstream-sync.sh verify` exited 0 on the merged tree: 17 failing tests, all inside the 18-line baseline, translations clean, Room still `version = 9` with 5→9 wired, tool registry carrying `receive_file`, `phone_logs` and the four fork groups. `versionCode 185` / `versionName 0.15.82` came from upstream. `tools/upstream-sync.sh status` afterwards reports `behind: 0`.

Rulings made while executing, each a deviation from the plan's letter: `snapshot` builds its ref from a temporary index (`git write-tree` + `commit-tree`) because `git stash create` silently drops untracked files, of which there were 146; `status` predicts conflicts against a throwaway snapshot of the working tree when the tree is dirty, which is what made the six-file prediction match the real merge; the self-test's owned-path case asserts exit 10, per the exit-code table, not the 0 the test table said; and the Connection row keeps the fork's localized `deviceLine` over upstream's English `MeshDevice.line`.
