#!/usr/bin/env bash
# Merge the original project (Past-da-king/agent) into this fork without losing either side.
#
#   tools/upstream-sync.sh status              what upstream did since the fork point, what a merge would cost
#   tools/upstream-sync.sh snapshot            write refs/wip/<timestamp> from the current tree, move nothing
#   tools/upstream-sync.sh merge               refuse a dirty tree; create integrate/upstream-<date>; start the merge
#   tools/upstream-sync.sh verify              run the gates; fail only on test failures outside the baseline
#
# Options:
#   --url <url>     upstream repository; default $UPSTREAM_URL or https://github.com/Past-da-king/agent
#   --ref <ref>     upstream branch to track; default main
#   --no-fetch      do not fetch; use the last fetched upstream tip (FETCH_HEAD)
#   --from-log <f>  verify only: read an existing Gradle test log instead of running the suite
#   --quiet         status: keep only the behind/conflicts lines. verify: print the summary only
#   -h, --help
#
# Exit codes:
#    0  up to date / nothing to do / all gates green
#   10  upstream is ahead, merge predicted clean
#   11  upstream is ahead, merge predicted to conflict
#   20  verify found test failures outside the baseline
#    1  usage error, dirty tree where cleanliness is required, or a failed gate
#
# The merge itself is never automated: `merge` starts it and stops, printing the resolution rule.
# Nothing here installs a hook, evaluates merged content, or pushes anything.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

URL="${UPSTREAM_URL:-https://github.com/Past-da-king/agent}"
REF="main"
CMD="status"
NO_FETCH=0
QUIET=0
FROM_LOG=""
BASELINE="$ROOT/tools/upstream-sync-baseline.txt"
# Files that encode this fork's own conventions. Upstream must not touch them; the guard warns only.
OWNED_PATHS="AGENTS.md CORE.md opencode.json skills-lock.json .agents/ docs/plans/ docs/specs/ TODO.md scripts/translation-allowlist.txt"

TMP=""
# On 2026-11-30 a green verify exited 1: the JVM still held two files open, rm -rf failed in the
# trap, and the cleanup became the exit status. The verdict is the last word, never the cleanup.
cleanup() { [ -z "$TMP" ] || rm -rf "$TMP" 2>/dev/null || true; }
trap cleanup EXIT INT TERM

usage() { awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; }

say() { printf '%s\n' "$*"; }
warn() { printf 'upstream-sync: %s\n' "$*" >&2; }
die() { warn "$*"; exit 1; }
short() { git rev-parse --short "$1"; }

parse_args() {
  while [ $# -gt 0 ]; do
    case "$1" in
      status|snapshot|merge|verify) CMD="$1" ;;
      --url)      [ $# -ge 2 ] || die "--url needs a value"; shift; URL="$1" ;;
      --ref)      [ $# -ge 2 ] || die "--ref needs a value"; shift; REF="$1" ;;
      --no-fetch) NO_FETCH=1 ;;
      --from-log) [ $# -ge 2 ] || die "--from-log needs a path"; shift; FROM_LOG="$1" ;;
      --quiet)    QUIET=1 ;;
      -h|--help)  usage; exit 0 ;;
      *)          die "unknown argument: $1 (try --help)" ;;
    esac
    shift
  done
}

fetch_upstream() {
  if [ "$NO_FETCH" -eq 1 ]; then
    git rev-parse --verify -q FETCH_HEAD >/dev/null \
      || die "no fetched upstream (last fetch missing) — run again without --no-fetch"
  else
    local err
    if ! err=$(git fetch --no-tags "$URL" "$REF" 2>&1 >/dev/null); then
      warn "upstream unreachable: $(printf '%s' "$err" | tr '\n' ';')"
      exit 1
    fi
  fi
  TIP=$(git rev-parse --verify FETCH_HEAD) || die "cannot resolve FETCH_HEAD"
}

merge_tree_supported() {
  local help
  help=$(git merge-tree -h 2>&1 || true)
  case "$help" in
    *--write-tree*) return 0 ;;
  esac
  return 1
}

# Prints "<hunk count>" for the conflicted blob of path $1 in merged tree $2.
hunk_count() {
  git cat-file -p "$2:$1" 2>/dev/null | grep -c '^<<<<<<<' || true
}

# Prints the conflicted paths of a merge-tree run, one per line, into $1.
conflicted_paths() {
  awk 'NR==1 { next }
       $0 == "" { exit }
       /^Auto-merging / || /^CONFLICT/ { next }
       { print }' "$1"
}

# A throwaway commit of the current tree (index + working tree, untracked included) to predict
# what a merge will see once the tree is snapshotted. Moves no ref.
snapshot_commit() {
  local idx="$TMP/index" tree
  GIT_INDEX_FILE="$idx" git read-tree HEAD
  GIT_INDEX_FILE="$idx" git add -A 2>/dev/null
  tree=$(GIT_INDEX_FILE="$idx" git write-tree)
  git commit-tree "$tree" -p HEAD -m "upstream-sync probe"
}

cmd_status() {
  fetch_upstream
  local base behind ahead theirs ours both dirty mt rc ctree left
  base=$(git merge-base HEAD "$TIP") || die "no common history with upstream $TIP"
  behind=$(git rev-list --count HEAD.."$TIP")
  ahead=$(git rev-list --count "$TIP"..HEAD)
  theirs=$(git diff --name-only "$base" "$TIP" | wc -l | tr -d ' ')
  dirty=$(git status --porcelain | wc -l | tr -d ' ')
  # Predict against what a merge will actually see: the snapshot of a dirty tree, not HEAD.
  left=HEAD
  if [ "$dirty" -gt 0 ]; then
    left=$(snapshot_commit) || die "cannot snapshot the working tree to predict the merge"
  fi
  ours=$(git diff --name-only "$base" "$left" | wc -l | tr -d ' ')
  both=$(comm -12 \
    <(git diff --name-only "$base" "$TIP" | sort -u) \
    <(git diff --name-only "$base" "$left" | sort -u) | wc -l | tr -d ' ')

  [ "$QUIET" -eq 1 ] || say "upstream-sync: status (upstream $REF $(short "$TIP"))"
  [ "$QUIET" -eq 1 ] || say "upstream:      $URL ($REF)"
  [ "$QUIET" -eq 1 ] || say "upstream tip:  $(git log -1 --format='%h %ad %s' --date=short "$TIP")"
  [ "$QUIET" -eq 1 ] || say "merge base:    $(git log -1 --format='%h %ad %s' --date=short "$base")"
  say "behind: $behind   ahead: $ahead"
  [ "$QUIET" -eq 1 ] || say "files: upstream $theirs   ours $ours   both $both"

  local conflicts=0 hunks=0
  if merge_tree_supported; then
    mt="$TMP/merge-tree.txt"
    rc=0
    git merge-tree --write-tree --name-only "$left" "$TIP" >"$mt" 2>/dev/null || rc=$?
    if [ "$rc" -gt 1 ]; then
      warn "conflicts: unknown (git merge-tree failed with $rc)"
    else
      ctree=$(head -n1 "$mt")
      local p h
      while IFS= read -r p; do
        [ -n "$p" ] || continue
        h=$(hunk_count "$p" "$ctree")
        conflicts=$((conflicts + 1))
        hunks=$((hunks + h))
        if [ "$QUIET" -eq 1 ]; then
          say "conflict: $p ($h)"
        else
          say "  $p ($h)"
        fi
      done < <(conflicted_paths "$mt")
      if [ "$QUIET" -eq 1 ]; then
        [ "$conflicts" -gt 0 ] || say "conflicts: none"
      else
        if [ "$conflicts" -gt 0 ]; then
          say "conflicts: $conflicts files, $hunks hunks"
        else
          say "conflicts: none"
        fi
      fi
    fi
  else
    say "conflicts: unknown (git too old for merge-tree --write-tree)"
  fi

  if [ "$QUIET" -eq 0 ]; then
    local hits="" p o
    while IFS= read -r p; do
      [ -n "$p" ] || continue
      for o in $OWNED_PATHS; do
        case "$p" in
          "$o"|"$o"*) hits="$hits $p"; break ;;
        esac
      done
    done < <(git diff --name-only "$base" "$TIP")
    if [ -z "$hits" ]; then
      say "owned paths touched by upstream: none"
    else
      say "owned paths touched by upstream: $(printf '%s\n' $hits | LC_ALL=C sort -u | tr '\n' ' ' | sed 's/ $//')"
    fi
    if [ "$dirty" -gt 0 ]; then
      say "working tree: $dirty entries uncommitted — run \`tools/upstream-sync.sh snapshot\` or commit before merging"
    else
      say "working tree: clean"
    fi
  fi

  if [ "$behind" -eq 0 ]; then
    exit 0
  fi
  if [ "$conflicts" -gt 0 ]; then
    exit 11
  fi
  exit 10
}

cmd_snapshot() {
  if [ -z "$(git status --porcelain)" ]; then
    say "upstream-sync: snapshot"
    say "nothing to snapshot"
    exit 0
  fi
  say "upstream-sync: snapshot"
  # Build the snapshot in a throwaway index: untracked files are included, and the real index,
  # the working tree, HEAD and every branch stay exactly as they were.
  local idx="$TMP/index" tree commit ref
  GIT_INDEX_FILE="$idx" git read-tree HEAD
  GIT_INDEX_FILE="$idx" git add -A 2>/dev/null
  tree=$(GIT_INDEX_FILE="$idx" git write-tree)
  commit=$(git commit-tree "$tree" -p HEAD -m "WIP: local state as of $(date -u +%Y-%m-%dT%H:%M:%SZ)")
  ref="refs/wip/$(date -u +%Y%m%dT%H%M%SZ)"
  git update-ref "$ref" "$commit"
  say "snapshot: $ref -> $(short "$commit")"
  say "files: $(git ls-tree -r --name-only "$commit" | wc -l | tr -d ' ')   entries: $(git status --porcelain | wc -l | tr -d ' ')"
  say "push:   git push origin $ref:$ref"
}

cmd_merge() {
  fetch_upstream
  local dirty branch
  dirty=$(git status --porcelain | wc -l | tr -d ' ')
  if [ "$dirty" -ne 0 ]; then
    die "working tree has $dirty uncommitted entries — commit them or run \`tools/upstream-sync.sh snapshot\` first; nothing was created"
  fi
  if [ "$(git rev-list --count HEAD.."$TIP")" -eq 0 ]; then
    say "upstream-sync: merge (upstream $REF $(short "$TIP"))"
    say "upstream already merged into $(git rev-parse --abbrev-ref HEAD)"
    exit 0
  fi
  branch="integrate/upstream-$(date -u +%Y%m%d)"
  if git show-ref --verify --quiet "refs/heads/$branch"; then
    die "branch $branch already exists — merge or delete it, then retry; nothing was created"
  fi
  say "upstream-sync: merge (upstream $REF $(short "$TIP"))"
  git switch -c "$branch" >/dev/null
  say "branch: $branch"
  local rc=0 out
  out=$(git merge --no-ff --no-commit "$TIP" 2>&1) || rc=$?
  local p n files=0
  while IFS= read -r p; do
    [ -n "$p" ] || continue
    files=$((files + 1))
    n=$(grep -c '^<<<<<<<' "$p" || true)
    say "  $p ($n)"
  done < <(git diff --name-only --diff-filter=U)
  if [ "$files" -gt 0 ]; then
    say "conflicts: $files files"
    say "resolve: keep both sides — every hunk in this merge is additive; then git add <files> && git commit"
    exit 0
  fi
  if [ "$rc" -ne 0 ]; then
    printf '%s\n' "$out" >&2
    die "merge failed without conflicts (see above); the branch is left checked out"
  fi
  git commit -m "Upstream: merge Past-da-king/agent $REF at $(short "$TIP")" >/dev/null
  say "merged: Upstream: merge Past-da-king/agent $REF at $(short "$TIP")"
  say "conflicts: none"
  exit 0
}

# Runs the unit suite into $1 and echoes the launcher it used.
run_suite() {
  local log="$1"
  if [ -x "$ROOT/gradlew" ]; then
    say "suite: ./gradlew :app:testDebugUnitTest" >&2
    "$ROOT/gradlew" :app:testDebugUnitTest --console=plain >"$log" 2>&1
  elif [ -f "$ROOT/gradle/wrapper/gradle-wrapper.jar" ]; then
    say "suite: java -cp gradle/wrapper/gradle-wrapper.jar GradleWrapperMain :app:testDebugUnitTest" >&2
    java -cp "$ROOT/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain \
      :app:testDebugUnitTest --console=plain >"$log" 2>&1
  else
    die "no Gradle launcher: neither ./gradlew nor gradle/wrapper/gradle-wrapper.jar exists"
  fi
}

python_cmd() {
  local c
  for c in python3 python; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c 'import sys' >/dev/null 2>&1; then
      printf '%s' "$c"; return 0
    fi
  done
  if command -v py >/dev/null 2>&1 && py -3 -c 'import sys' >/dev/null 2>&1; then
    printf '%s' "py -3"; return 0
  fi
  return 1
}

cmd_verify() {
  local log failures new total py md
  log="$TMP/test.log"
  [ "$QUIET" -eq 1 ] || say "upstream-sync: verify"

  if [ -n "$FROM_LOG" ]; then
    [ -f "$FROM_LOG" ] || die "no such log: $FROM_LOG"
    # PowerShell 5.1 writes Tee-Object and `*>` output as UTF-16LE, so a log taken on
    # Windows arrives with NUL bytes and CRLF: grep sees nothing and the failure lines
    # never end in FAILED. Dropping NULs and CRs reads both that log and a POSIX one.
    LC_ALL=C tr -d '\000\r' <"$FROM_LOG" >"$log"
    if ! grep -q 'FAILED' "$log" && ! grep -q 'BUILD SUCCESSFUL' "$log"; then
      die "could not read test results from $FROM_LOG (no FAILED line, no BUILD SUCCESSFUL)"
    fi
  else
    run_suite "$log" || true
    local xml=app/build/test-results/testDebugUnitTest
    total=0
    if [ -d "$xml" ]; then
      total=$(grep -ho 'tests="[0-9]*"' "$xml"/*.xml 2>/dev/null | sed 's/[^0-9]//g' | awk '{s+=$1} END {print s+0}')
    fi
    [ "${total:-0}" -gt 0 ] || die "could not read test results (0 tests run; see $log)"
  fi

  # Gradle prints the class as it was loaded: "HandoffTest > … FAILED" here,
  # sometimes fully qualified. Both forms are accepted and stored as Class.method.
  # LC_ALL=C on both sides: `comm` needs the same byte order it was handed, and
  # the baseline file is written by hand on a machine whose sort is not POSIX.
  failures=$(grep -E '^[A-Za-z0-9_.]+ > .+ FAILED$' "$log" \
    | sed 's/ > /./; s/ FAILED$//' | LC_ALL=C sort -u || true)
  [ -f "$BASELINE" ] || die "baseline missing: tools/upstream-sync-baseline.txt"
  grep -v '^#' "$BASELINE" | sed 's/[[:space:]]*$//' | grep -v '^$' | LC_ALL=C sort -u >"$TMP/base.txt"
  printf '%s\n' "$failures" | grep -v '^$' | LC_ALL=C sort -u >"$TMP/failed.txt" || true
  new=$(LC_ALL=C comm -13 "$TMP/base.txt" "$TMP/failed.txt" || true)

  local failed_count
  failed_count=$(wc -l <"$TMP/failed.txt" | tr -d ' ')
  [ "$QUIET" -eq 1 ] || say "tests: $failed_count failing, $(wc -l <"$TMP/base.txt" | tr -d ' ') in baseline"
  if [ -n "$new" ]; then
    say "new failures (not in the baseline):"
    printf '%s\n' "$new" | sed 's/^/  /'
    exit 20
  fi

  local pycmd
  pycmd=$(python_cmd) || die "no python: tried python3, python, py -3"
  if ! $pycmd scripts/check-translations.py --quiet; then
    die "translation gate failed"
  fi
  [ "$QUIET" -eq 1 ] || say "translations: ok"

  md=app/src/main/java/com/past9/phoneaos
  grep -q 'version = 12,' "$md/data/Db.kt" || die "roomVersionIsTwelve: data/Db.kt is not at version 12"
  grep -q 'addMigrations(.*MIGRATION_11_12' "$md/data/Db.kt" || die "roomVersionIsTwelve: MIGRATION_11_12 is not wired into addMigrations"
  [ "$QUIET" -eq 1 ] || say "room: version = 12 with migrations 5..12 wired"

  local t
  for t in receive_file phone_logs habit_ place_ inbox_; do
    grep -q "\"$t" "$md/remote/DeviceTools.kt" || die "toolRegistryIsComplete: $t is not in remote/DeviceTools.kt"
  done
  grep -q 'fun propose' "$md/agent/AgentLoop.kt" || die "toolRegistryIsComplete: propose is not in agent/AgentLoop.kt"
  grep -q 'fun askWithOrigin' "$md/agent/AgentLoop.kt" || die "toolRegistryIsComplete: askWithOrigin is not in agent/AgentLoop.kt"
  [ "$QUIET" -eq 1 ] || say "registry: receive_file, phone_logs, habit_, place_, inbox_, propose, askWithOrigin"

  say "verify: ok"
  exit 0
}

parse_args "$@"
TMP=$(mktemp -d) || die "cannot create a temporary directory"

case "$CMD" in
  status)   cmd_status ;;
  snapshot) cmd_snapshot ;;
  merge)    cmd_merge ;;
  verify)   cmd_verify ;;
esac
