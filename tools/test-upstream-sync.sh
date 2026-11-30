#!/usr/bin/env bash
# Tests for tools/upstream-sync.sh. No network: two temporary repos per case, local paths only.
#
#   bash tools/test-upstream-sync.sh
#
# Prints "ok <n>" and exits 0 when every case passes, "not ok <n>" lines and exits 1 otherwise.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SCRIPT="$ROOT/tools/upstream-sync.sh"
BASELINE="$ROOT/tools/upstream-sync-baseline.txt"
TMP=$(mktemp -d) || exit 1
trap 'rm -rf "$TMP"' EXIT INT TERM

PASS=0
FAIL=0

ok()   { PASS=$((PASS + 1)); printf 'ok %d - %s\n' "$PASS" "$1"; }
bad()  { FAIL=$((FAIL + 1)); printf 'not ok %d - %s\n' "$FAIL" "$1"; [ $# -lt 2 ] || printf '  %s\n' "$2"; }

assert_eq() { # expected actual message
  if [ "$1" = "$2" ]; then ok "$3"; else bad "$3" "expected [$1], got [$2]"; fi
}
assert_contains() { # haystack needle message
  case "$1" in
    *"$2"*) ok "$3" ;;
    *) bad "$3" "expected to find [$2] in: $(printf '%s' "$1" | tr '\n' '|')" ;;
  esac
}

new_repo() { # name -> sets REPO
  REPO="$TMP/$1"
  git init -q -b main "$REPO"
  git -C "$REPO" config user.email test@example.com
  git -C "$REPO" config user.name test
  git -C "$REPO" config commit.gpgsign false
}

# The pieces `verify` asserts about, cheap enough to carry in every fixture.
seed_sources() { # repo
  local d="$1" md
  md="$d/app/src/main/java/com/past9/phoneaos"
  mkdir -p "$md/data" "$md/remote" "$md/agent" "$d/scripts" "$d/tools"
  printf 'version = 9,\n.addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)\n' >"$md/data/Db.kt"
  printf 'val a = listOf("receive_file", "phone_logs", "habit_add", "place_add", "inbox_list")\n' >"$md/remote/DeviceTools.kt"
  printf 'suspend fun propose(x: Int) = x\nsuspend fun askWithOrigin(x: Int) = x\n' >"$md/agent/AgentLoop.kt"
  printf 'import sys\nsys.exit(0)\n' >"$d/scripts/check-translations.py"
  cp "$SCRIPT" "$d/tools/upstream-sync.sh"
  cp "$BASELINE" "$d/tools/upstream-sync-baseline.txt"
}

# upstream + a clone of it, both fixture-shaped and committed.
fixture() { # name
  new_repo "$1-up"
  UP="$REPO"
  seed_sources "$UP"
  printf 'base\n' >"$UP/README.md"
  git -C "$UP" add -A
  git -C "$UP" commit -qm base
  git clone -q "$UP" "$TMP/$1-work" 2>/dev/null
  WORK="$TMP/$1-work"
  git -C "$WORK" config user.email test@example.com
  git -C "$WORK" config user.name test
  git -C "$WORK" config commit.gpgsign false
}

run() { # dir, args... -> OUT, RC
  local d="$1"
  shift
  OUT=$(cd "$d" && bash "$d/tools/upstream-sync.sh" "$@" 2>&1)
  RC=$?
}

# --- statusIsCleanWhenUpToDate
fixture clean
run "$WORK" status --url "$UP"
assert_eq 0 "$RC" "statusIsCleanWhenUpToDate: exits 0"
assert_contains "$OUT" "behind: 0" "statusIsCleanWhenUpToDate: reports nothing to merge"
assert_contains "$OUT" "conflicts: none" "statusIsCleanWhenUpToDate: reports no conflicts"

# --- statusReportsCleanMerge
fixture cleanmerge
printf 'new\n' >"$UP/NOTES.md"
git -C "$UP" add -A
git -C "$UP" commit -qm "upstream adds a file"
run "$WORK" status --url "$UP"
assert_eq 10 "$RC" "statusReportsCleanMerge: exits 10"
assert_contains "$OUT" "behind: 1" "statusReportsCleanMerge: reports one commit behind"

# --- statusReportsConflicts
fixture conflicted
printf 'ours\n' >"$WORK/README.md"
git -C "$WORK" commit -qam "ours"
printf 'theirs\n' >"$UP/README.md"
git -C "$UP" commit -qam "theirs"
run "$WORK" status --url "$UP"
assert_eq 11 "$RC" "statusReportsConflicts: exits 11"
assert_contains "$OUT" "README.md (1)" "statusReportsConflicts: lists the file and its hunk count"

# --- statusWarnsOnOwnedPath
fixture owned
printf 'keep mine\n' >"$UP/AGENTS.md"
git -C "$UP" add -A
git -C "$UP" commit -qm "upstream edits our conventions"
run "$WORK" status --url "$UP"
assert_eq 10 "$RC" "statusWarnsOnOwnedPath: exits 10 (ahead, clean merge)"
assert_contains "$OUT" "owned paths touched by upstream: AGENTS.md" "statusWarnsOnOwnedPath: names the owned path"

# --- snapshotLeavesTreeUntouched
fixture snap
printf 'changed\n' >>"$WORK/README.md"
printf 'untracked\n' >"$WORK/scratch.txt"
before=$(git -C "$WORK" status --porcelain | sort)
run "$WORK" snapshot
after=$(git -C "$WORK" status --porcelain | sort)
assert_eq 0 "$RC" "snapshotLeavesTreeUntouched: exits 0"
assert_eq "$before" "$after" "snapshotLeavesTreeUntouched: git status is identical before and after"
ref=$(git -C "$WORK" for-each-ref --format='%(refname)' refs/wip/ | head -n1)
assert_contains "$ref" "refs/wip/" "snapshotLeavesTreeUntouched: writes a ref under refs/wip/"
assert_eq "untracked" "$(git -C "$WORK" show "$ref:scratch.txt" 2>/dev/null)" "snapshotLeavesTreeUntouched: the snapshot includes untracked files"
assert_eq "changed" "$(git -C "$WORK" show "$ref:README.md" 2>/dev/null | tail -n1)" "snapshotLeavesTreeUntouched: the snapshot includes tracked changes"

# --- mergeIsRefusedOnDirtyTree
fixture dirtymerge
printf 'dirty\n' >>"$WORK/README.md"
run "$WORK" merge --url "$UP"
assert_eq 1 "$RC" "mergeIsRefusedOnDirtyTree: exits 1"
assert_contains "$OUT" "snapshot" "mergeIsRefusedOnDirtyTree: names the snapshot remedy"
assert_eq "" "$(git -C "$WORK" branch --list 'integrate/*')" "mergeIsRefusedOnDirtyTree: creates no branch"

# --- verifyIgnoresBaselineFailures / verifyFailsOnNewClass
fixture verify
log="$TMP/suite.log"
: >"$log"
grep -v '^#' "$BASELINE" | grep -v '^$' | while IFS= read -r line; do
  printf '%s > %s FAILED\n' "${line%.*}" "${line##*.}" >>"$log"
done
printf 'BUILD FAILED in 9m\n' >>"$log"
run "$WORK" verify --from-log "$log"
assert_eq 0 "$RC" "verifyIgnoresBaselineFailures: exits 0 on baseline-only failures"
assert_contains "$OUT" "verify: ok" "verifyIgnoresBaselineFailures: reports ok"

printf 'com.past9.phoneaos.NewThingTest > boom FAILED\n' >>"$log"
run "$WORK" verify --from-log "$log"
assert_eq 20 "$RC" "verifyFailsOnNewClass: exits 20"
assert_contains "$OUT" "NewThingTest" "verifyFailsOnNewClass: names the new failing class"

# --- verifyReadsPowerShellLog
# PowerShell 5.1 writes `Tee-Object` and `*>` output as UTF-16LE with a BOM and CRLF.
utf16le() { # ASCII lines on stdin -> UTF-16LE, CRLF
  local line i
  while IFS= read -r line; do
    for ((i = 0; i < ${#line}; i++)); do printf '%s\0' "${line:i:1}"; done
    printf '\r\0\n\0'
  done
}
fixture utf16
log="$TMP/suite-utf16.log"
printf '\377\376' >"$log"
{
  grep -v '^#' "$BASELINE" | grep -v '^$' | while IFS= read -r line; do
    printf '%s > %s FAILED\n' "${line%.*}" "${line##*.}"
  done
  printf 'BUILD FAILED in 9m\n'
} | utf16le >>"$log"
run "$WORK" verify --from-log "$log"
assert_eq 0 "$RC" "verifyReadsPowerShellLog: exits 0 on a baseline-only UTF-16 log"
assert_contains "$OUT" "verify: ok" "verifyReadsPowerShellLog: reports ok"

# --- summary
if [ "$FAIL" -eq 0 ]; then
  printf 'ok %d\n' "$PASS"
  exit 0
fi
printf 'not ok: %d passed, %d failed\n' "$PASS" "$FAIL"
exit 1
