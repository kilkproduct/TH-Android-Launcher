#!/usr/bin/env python3
"""Tests for scripts/publish_release.py against a fake `gh`.

The point of the script is behaviour under a flaky releases API, which cannot be
provoked on demand against the real one, so `gh` is replaced by a stub that
returns whatever each test needs: a 504, "already exists", or success.
"""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "publish_release.py"

# A `gh` that consumes one planned response per invocation from $FAKE_DIR/script
# and appends the invocation to $FAKE_DIR/calls.
FAKE_GH = textwrap.dedent(
    '''
    import json, os, sys
    from pathlib import Path

    state = Path(os.environ["FAKE_DIR"])
    argv = sys.argv[1:]
    (state / "calls").open("a", encoding="utf-8").write(" ".join(argv) + "\\n")

    command = "view" if argv[:2] == ["release", "view"] else (
        "upload" if argv[:2] == ["release", "upload"] else "create"
    )
    plan_path = state / "script"
    plan = json.loads(plan_path.read_text(encoding="utf-8"))
    for index, entry in enumerate(plan):
        if entry["cmd"] == command:
            plan.pop(index)
            plan_path.write_text(json.dumps(plan), encoding="utf-8")
            sys.stdout.write(entry.get("stdout", ""))
            sys.stderr.write(entry.get("stderr", ""))
            sys.exit(entry.get("exit", 0))
    sys.stderr.write(f"fake gh: no planned response for {command}\\n")
    sys.exit(99)
    '''
).lstrip()


class PublishReleaseTest(unittest.TestCase):
    def setUp(self) -> None:
        self.root = Path(tempfile.mkdtemp())
        self.state = self.root / "state"
        self.state.mkdir()
        self.gh = self.root / "gh"
        self.gh.write_text(f"#!{sys.executable}\n{FAKE_GH}", encoding="utf-8")
        self.gh.chmod(0o755)

        self.dist = self.root / "dist"
        self.dist.mkdir()
        self.assets = []
        for name, content in (
            ("THAL.ARM64-v8a.apk", b"arm64-bytes"),
            ("THAL.ARMv7.apk", b"v7"),
            ("THAL.Universal.apk", b"universal"),
            ("SHA256SUMS.txt", b"sums\n"),
        ):
            path = self.dist / name
            path.write_bytes(content)
            self.assets.append(path)
        self.notes = self.root / "release-notes.md"
        self.notes.write_text("## What's New?\n", encoding="utf-8")

    def plan(self, *entries: dict) -> None:
        (self.state / "script").write_text(json.dumps(list(entries)), encoding="utf-8")

    def calls(self) -> str:
        path = self.state / "calls"
        return path.read_text(encoding="utf-8") if path.exists() else ""

    def run_script(self, extra: list[str] | None = None) -> subprocess.CompletedProcess[str]:
        argv = [
            sys.executable,
            str(SCRIPT),
            "--repo", "owner/repo",
            "--tag", "v1.3.0",
            "--title", "v1.3.0",
            "--notes-file", str(self.notes),
            "--gh", str(self.gh),
            "--attempts", "3",
            "--retry-delay", "0",
        ]
        for asset in self.assets:
            argv += ["--asset", str(asset)]
        return subprocess.run(
            argv + (extra or []),
            capture_output=True,
            text=True,
            env={"PATH": "/usr/bin:/bin", "FAKE_DIR": str(self.state)},
        )

    def live(self) -> str:
        payload = {
            "assets": [{"name": p.name, "size": p.stat().st_size} for p in self.assets]
        }
        return json.dumps(payload)

    def test_publishes_on_the_first_attempt(self) -> None:
        self.plan({"cmd": "create", "exit": 0})
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Published v1.3.0", result.stdout)
        self.assertIn("release create v1.3.0", self.calls())

    def test_retries_a_transient_504_and_then_publishes(self) -> None:
        # The failure that killed the real release job.
        self.plan(
            {
                "cmd": "create",
                "exit": 1,
                "stderr": "error checking for existing release: HTTP 504 "
                "(https://api.github.com/repos/owner/repo/releases/tags/v1.3.0)\n",
            },
            {"cmd": "create", "exit": 0},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("failed transiently", result.stdout)
        self.assertEqual(self.calls().count("release create"), 2)

    def test_gives_up_after_the_attempt_budget(self) -> None:
        self.plan(*[{"cmd": "create", "exit": 1, "stderr": "HTTP 502 Bad Gateway"} for _ in range(3)])
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn("HTTP 502", result.stderr)
        self.assertEqual(self.calls().count("release create"), 3)

    def test_an_already_published_release_with_the_same_files_is_success(self) -> None:
        # A retry after a lost response: the release exists and holds our build.
        self.plan(
            {
                "cmd": "create",
                "exit": 1,
                "stderr": 'HTTP 422: Validation Failed (https://api.github.com/repos/owner/repo/releases) '
                '{"errors":[{"resource":"Release","code":"already_exists","field":"tag_name"}]}',
            },
            {"cmd": "view", "exit": 0, "stdout": self.live()},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("nothing to publish", result.stdout)
        self.assertNotIn("release upload", self.calls())

    def test_a_partial_release_is_completed(self) -> None:
        live = json.loads(self.live())
        live["assets"] = [a for a in live["assets"] if a["name"] != "THAL.ARMv7.apk"]
        self.plan(
            {"cmd": "create", "exit": 1, "stderr": "release already exists"},
            {"cmd": "view", "exit": 0, "stdout": json.dumps(live)},
            {"cmd": "upload", "exit": 0},
            {"cmd": "view", "exit": 0, "stdout": self.live()},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("THAL.ARMv7.apk", self.calls())
        self.assertIn("Completed the partial release", result.stdout)

    def test_a_different_build_under_the_same_tag_is_refused(self) -> None:
        live = json.loads(self.live())
        for asset in live["assets"]:
            if asset["name"] == "THAL.ARM64-v8a.apk":
                asset["size"] = 999_999
        self.plan(
            {"cmd": "create", "exit": 1, "stderr": "release already exists"},
            {"cmd": "view", "exit": 0, "stdout": json.dumps(live)},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn("different build", result.stderr)
        self.assertNotIn("release upload", self.calls())

    def test_an_upload_cut_short_by_a_bare_eof_is_retried(self) -> None:
        # Seen against the real API: a dropped upload connection surfaces as
        # "Post https://uploads.github.com/...: EOF", with no "unexpected" and
        # no HTTP status, so a status-only classifier leaves it unretried.
        live = json.loads(self.live())
        live["assets"] = [a for a in live["assets"] if a["name"] != "THAL.ARMv7.apk"]
        self.plan(
            {"cmd": "create", "exit": 1, "stderr": "a release with the same tag name already exists: v1.3.0"},
            {"cmd": "view", "exit": 0, "stdout": json.dumps(live)},
            {
                "cmd": "upload",
                "exit": 1,
                "stderr": 'Post "https://uploads.github.com/repos/owner/repo/releases/1/assets?name=THAL.ARMv7.apk": EOF',
            },
            {"cmd": "upload", "exit": 0},
            {"cmd": "view", "exit": 0, "stdout": self.live()},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls().count("release upload"), 2)
        self.assertIn("Completed the partial release", result.stdout)

    def test_a_permanent_error_is_not_retried(self) -> None:
        self.plan({"cmd": "create", "exit": 1, "stderr": "HTTP 401: Bad credentials"})
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn("Bad credentials", result.stderr)
        self.assertEqual(self.calls().count("release create"), 1)

    def test_a_transient_failure_while_reading_the_live_assets_is_retried(self) -> None:
        self.plan(
            {"cmd": "create", "exit": 1, "stderr": "release already exists"},
            {"cmd": "view", "exit": 1, "stderr": "HTTP 504 Gateway Timeout"},
            {"cmd": "view", "exit": 0, "stdout": self.live()},
        )
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls().count("release view"), 2)


if __name__ == "__main__":
    unittest.main()
