#!/usr/bin/env python3
"""Validate .github/workflows/upstream-drift.yml and exercise its shell logic with stubs.

No network and no real gh calls: a temporary tools/upstream-sync.sh, a fake gh on PATH and the
workflow's own run block execute in a temp directory for exit codes 0, 10, 11, 20 and 1.

    python tools/test-upstream-drift.py
"""
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "upstream-drift.yml"


def find_bash():
    for candidate in (
        os.environ.get("BASH"),
        r"C:\Program Files\Git\bin\bash.exe",
        r"C:\Program Files\Git\usr\bin\bash.exe",
        shutil.which("bash"),
    ):
        if candidate and Path(candidate).exists():
            return candidate
    raise unittest.SkipTest("bash not found")


def workflow_document():
    try:
        import yaml
    except ImportError as exc:  # pragma: no cover - environment dependent
        raise unittest.SkipTest(f"PyYAML not installed: {exc}")
    with WORKFLOW.open(encoding="utf-8") as fh:
        return yaml.safe_load(fh)


def run_script(doc):
    steps = doc["jobs"]["drift"]["steps"]
    step = next(s for s in steps if s.get("name") == "Check upstream drift")
    return step["run"]


def write_executable(path, text):
    path.write_text(text, encoding="utf-8", newline="\n")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


GH_STUB = """#!/usr/bin/env bash
printf '%s\\n' "$*" | tr '\\n' ' ' >> "$GH_LOG"
echo >> "$GH_LOG"
case "$1" in
  issue)
    case "$2" in
      list)
        if [ -n "${GH_EXISTING:-}" ]; then printf '%s\\n' "$GH_EXISTING"; fi
        ;;
      edit)
        [ -z "${GH_EDIT_FAIL:-}" ] || { echo "edit failed" >&2; exit 1; }
        ;;
      create)
        [ -z "${GH_CREATE_FAIL:-}" ] || { echo "create failed" >&2; exit 1; }
        printf 'https://example.test/issues/1\\n'
        ;;
      *) echo "unexpected gh $*" >&2; exit 2 ;;
    esac
    ;;
  label)
    [ "$2" = create ] || { echo "unexpected gh $*" >&2; exit 2; }
    ;;
  *) echo "unexpected gh $*" >&2; exit 2 ;;
esac
"""

SYNC_STUB = """#!/usr/bin/env bash
[ "$1" = status ] && [ "$2" = --quiet ] || { echo "bad args: $*" >&2; exit 1; }
printf 'behind: 2   ahead: 0\\nconflicts: none\\n'
exit "${STUB_RC:-0}"
"""


class UpstreamDriftWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.doc = workflow_document()
        self.bash = find_bash()
        self.script = run_script(self.doc)

    def test_yaml_contract(self):
        # PyYAML 1.1 parses the bare `on:` key as boolean True.
        triggers = self.doc.get("on", self.doc.get(True))
        self.assertIsNotNone(triggers)
        schedule = triggers["schedule"]
        self.assertEqual(len(schedule), 1)
        minute, hour, dom, month, dow = schedule[0]["cron"].split()
        self.assertEqual((minute, hour, dom, month), ("17", "6", "*", "*"))
        self.assertTrue(dow.isdigit() and 1 <= int(dow) <= 7)
        self.assertIn("workflow_dispatch", triggers)
        self.assertEqual(self.doc["permissions"], {"contents": "read", "issues": "write"})
        checkout = self.doc["jobs"]["drift"]["steps"][0]["uses"]
        self.assertTrue(checkout.startswith("actions/checkout@"))
        self.assertEqual(self.doc["jobs"]["drift"]["steps"][0]["with"]["fetch-depth"], 0)
        self.assertIn("tools/upstream-sync.sh status --quiet", self.script)
        self.assertIn('title="Upstream drift detected"', self.script)
        self.assertIn("--label upstream-drift", self.script)
        self.assertNotIn("echo $GH_TOKEN", self.script)
        self.assertNotIn("gh pr ", self.script)

    def execute(self, rc, existing="", create_fail=False, edit_fail=False):
        with tempfile.TemporaryDirectory() as tmp:
            temp = Path(tmp)
            (temp / "tools").mkdir()
            write_executable(temp / "tools" / "upstream-sync.sh", SYNC_STUB)
            bin_dir = temp / "bin"
            bin_dir.mkdir()
            write_executable(bin_dir / "gh", GH_STUB)
            log = temp / "gh.log"
            body = (
                self.script.replace("${{ github.sha }}", "deadbeef")
                .replace("${{ github.server_url }}", "https://github.com")
                .replace("${{ github.repository }}", "gustavo-sotero/agent")
                .replace("${{ github.run_id }}", "1")
            )
            self.assertNotIn("${{", body)
            env = dict(os.environ)
            env.update(
                PATH=f"{bin_dir}{os.pathsep}{env.get('PATH', '')}",
                GH_TOKEN="test-token",
                GH_LOG=str(log),
                STUB_RC=str(rc),
                GH_EXISTING=existing,
            )
            if create_fail:
                env["GH_CREATE_FAIL"] = "1"
            if edit_fail:
                env["GH_EDIT_FAIL"] = "1"
            result = subprocess.run(
                [self.bash, "-c", body], cwd=temp, env=env, text=True, capture_output=True
            )
            calls = log.read_text(encoding="utf-8").splitlines() if log.exists() else []
            return result, calls

    def test_clean_exit_is_quiet(self):
        result, calls = self.execute(0)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, [])
        self.assertIn("Upstream is up to date.", result.stdout)

    def test_drift_creates_issue_once(self):
        for rc in (10, 11):
            with self.subTest(rc=rc):
                result, calls = self.execute(rc)
                self.assertEqual(result.returncode, 0, result.stderr)
                creates = [c for c in calls if c.startswith("issue create ")]
                self.assertEqual(len(creates), 1, calls)
                self.assertIn("--title Upstream drift detected", creates[0])
                self.assertIn("--label upstream-drift", creates[0])
                self.assertIn("behind: 2   ahead: 0", creates[0])
                self.assertIn("The scheduled upstream check found changes behind", creates[0])
                self.assertIn("exit code", creates[0].lower())
                self.assertIn("merging upstream is manual", creates[0].lower())
                self.assertFalse(any(c.startswith("issue edit ") for c in calls))

    def test_existing_issue_is_updated_not_recreated(self):
        result, calls = self.execute(10, existing="12")
        self.assertEqual(result.returncode, 0, result.stderr)
        edits = [c for c in calls if c.startswith("issue edit 12 ")]
        self.assertEqual(len(edits), 1, calls)
        self.assertFalse(any(c.startswith("issue create ") for c in calls))
        self.assertIn("--body", edits[0])
        self.assertIn("Updated issue #12", result.stdout)

    def test_unexpected_exit_fails_without_touching_issues(self):
        for rc in (20, 1):
            with self.subTest(rc=rc):
                result, calls = self.execute(rc)
                self.assertEqual(result.returncode, rc)
                self.assertEqual(calls, [])
                self.assertIn("failed unexpectedly", result.stderr)
                self.assertNotIn("Upstream drift detected", result.stdout)

    def test_issue_api_failure_fails_the_job(self):
        for kwargs in ({"create_fail": True}, {"existing": "12", "edit_fail": True}):
            with self.subTest(**kwargs):
                result, _ = self.execute(10, **kwargs)
                self.assertNotEqual(result.returncode, 0)


if __name__ == "__main__":
    unittest.main()
