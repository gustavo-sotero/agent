# Upstream sync

This repository is a fork of [Past-da-king/agent](https://github.com/Past-da-king/agent). The fork point is
`72ab230` (2026-11-20). `origin` is this fork (`gustavo-sotero/agent`); the original is fetched directly from its
public URL, so no git remote has to exist for it.

Bringing the original's work in is a merge, never a rebase: the fork's own branches carry commits that were already
published, and rewriting them would break every clone. Nothing here force-pushes, and upstream's own hooks are kept
as files but never installed — running the original's code on every commit of this fork is a decision, not a merge
side effect.

## The four commands

```bash
tools/upstream-sync.sh status              # what upstream did since the fork point, what a merge would cost
tools/upstream-sync.sh snapshot            # write refs/wip/<timestamp> from the current tree, move nothing
tools/upstream-sync.sh merge               # refuse a dirty tree; create integrate/upstream-<date>; start the merge
tools/upstream-sync.sh verify              # run the gates; fail only on failures outside the baseline
```

`status` is safe at any moment, in any tree state: it fetches the upstream branch into `FETCH_HEAD` (no remote, no
ref) and predicts the merge with `git merge-tree --write-tree`. On a dirty tree it predicts against a throwaway
snapshot of the working tree, because that is what `merge` will actually see after `snapshot` + commit.

Exit codes: `0` up to date, `10` upstream ahead and the merge predicted clean, `11` upstream ahead and predicted to
conflict, `20` verify found failures outside the baseline, `1` a usage error or a failed gate.

Options: `--url <url>` (default `$UPSTREAM_URL` or the original's https URL), `--ref <branch>` (default `main`),
`--no-fetch`, `--from-log <file>` (verify: read an existing Gradle log instead of running the suite), `--quiet`.

### A typical sync

```bash
tools/upstream-sync.sh status              # behind/ahead, files both sides touched, conflicts, owned-path hits
tools/upstream-sync.sh snapshot            # nothing in the working tree is in a commit yet; make it recoverable
git push origin refs/wip/<timestamp>:refs/wip/<timestamp>
git add -A && git commit -m "WIP: local state as of <date>"   # or keep working on a wip/ branch
tools/upstream-sync.sh merge               # refuses a dirty tree; stops at the conflicts with the rule below
# resolve: keep both sides
git add <files> && git commit -m "Upstream: merge Past-da-king/agent main at <tip>"
tools/upstream-sync.sh verify              # suite vs baseline + translations + Room + tool registry
```

`merge` never resolves a conflict and never deletes a branch. It prints the conflicted files, their hunk counts, and
the rule; the resolution is a person's decision.

## The conflict rule

Every conflict this fork has hit with upstream was **additive**: upstream added a tool, a parameter or a screen item,
and the fork added a different one in the same place. Taking either side alone deletes a feature silently — it still
compiles. So: **keep both sides**, in the semantic sense when two lines express the same decision (for example the
fork's newer predicate with upstream's extra argument). After resolving, `grep -rn "<<<<<<<\|>>>>>>>" app/ tools/`
must be empty, and `tools/upstream-sync.sh verify` must list both sides in the tool registry.

## Owned paths

These encode this fork's own conventions and must survive a merge untouched:

`AGENTS.md`, `CORE.md`, `opencode.json`, `skills-lock.json`, `.agents/`, `docs/plans/`, `docs/specs/`, `TODO.md`,
`scripts/translation-allowlist.txt`.

`status` lists any of them that upstream changed. The guard warns and never blocks: upstream touching `AGENTS.md` is
not automatically wrong, it is a line that needs reading.

## The baseline

`tools/upstream-sync-baseline.txt` lists the test methods that already fail on this machine for environmental
reasons (no emulator, no network, no runtime pack). `verify` diffs the failing tests against it and fails only on
classes outside it — a permanently red tool gets ignored within a week. The file grows only through a reviewed
commit, never at runtime.

## Running the gates on Windows

The suite needs JDK 17: this machine's default `JAVA_HOME` points at a JRE 8, and there is no `gradlew.bat`, so
`verify` runs the wrapper by class:

```bash
export JAVA_HOME="/c/Program Files/Microsoft/jdk-17.0.21.102-hotspot"
tools/upstream-sync.sh verify
```

`python3` is an App Execution Alias stub here; the script probes `python3`, then `python`, then `py -3`, the same way
`TranslationsCheckTest` does.

## Sync log

| Date | Base | Upstream tip | Conflicts | Resolution | Gates | Merge commit |
|---|---|---|---|---|---|---|
| 2026-11-29 | `72ab230` | `d74798c` (53 commits) | 6 files, 11 hunks | keep both sides | `testDebugUnitTest` at baseline, translations ok, `assembleDebug` ok | see `git log` |
