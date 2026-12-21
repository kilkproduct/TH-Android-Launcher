#!/usr/bin/env python3
"""Static checks on `.github/workflows/*.yml`.

These guard properties that no other test can reach: they are about how the
workflows are wired, not about what the app does. Each assertion below exists
because the workflow broke in that exact way before.

Nothing here imports PyYAML or runs GitHub Actions, so it executes anywhere
python3 does (the release job runs it before the toolchain is set up).
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"

RELEASE = WORKFLOWS / "android-release.yml"

STATS = WORKFLOWS / "update-download-stats.yml"

# A full commit SHA, which is what an immutable action pin looks like.
PINNED = re.compile(r"uses:\s*[\w.-]+/[\w.-]+@([0-9a-f]{40})\b")


def text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def uses_lines(body: str) -> list[str]:
    return [line.strip() for line in body.splitlines() if line.strip().startswith("uses:")]


class ActionPinningTest(unittest.TestCase):
    """Every third-party action has to be pinned to a commit.

    A floating tag such as `actions/cache@v4` can start running different code
    between two runs of the same commit, which defeats reproducible release
    builds and hands a supply-chain foothold to whoever can move the tag.
    """

    def test_every_action_is_pinned_to_a_commit_sha(self) -> None:
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for line in uses_lines(text(path)):
                with self.subTest(workflow=path.name, line=line):
                    self.assertRegex(
                        line,
                        PINNED,
                        f"{path.name} uses an action without a 40-hex commit pin: {line}",
                    )

    def test_no_action_pin_is_a_branch_or_tag(self) -> None:
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for line in uses_lines(text(path)):
                if "@" not in line:
                    continue
                ref = line.split("@", 1)[1].split()[0]
                with self.subTest(workflow=path.name, ref=ref):
                    self.assertNotIn(
                        ref,
                        {"v1", "v2", "v3", "v4", "v5", "main", "master"},
                        f"{path.name} pins an action to the moving ref {ref}",
                    )


class DownloadStatsWorkflowTest(unittest.TestCase):
    """The stats commit has to work for every event the workflow subscribes to.

    `release` events run against the tag ref, so `actions/checkout` leaves a
    detached HEAD there. `git push origin HEAD` fails on a detached HEAD, which
    means the release-triggered run could never publish the counts it fetched.
    """

    def setUp(self) -> None:
        self.body = text(STATS)

    def test_subscribes_to_release_events(self) -> None:
        self.assertIn("release:", self.body)
        self.assertIn("types: [published, edited, deleted]", self.body)

    def test_checks_out_the_default_branch(self) -> None:
        # Without this the checkout follows the tag on a release event.
        self.assertIn("ref: ${{ github.event.repository.default_branch }}", self.body)

    def test_push_names_the_destination_branch(self) -> None:
        self.assertIn('git push origin "HEAD:${DEFAULT_BRANCH}"', self.body)
        self.assertNotRegex(
            self.body,
            r"git push origin HEAD\s*$",
            "a bare `git push origin HEAD` cannot work on a detached HEAD",
        )

    def test_runs_the_stats_unit_tests_before_writing(self) -> None:
        tests = self.body.index("scripts/test_update_download_stats.py")
        writer = self.body.index("scripts/update-download-stats.py")
        self.assertLess(tests, writer, "the unit tests must run before the update")


class SubmoduleCacheTest(unittest.TestCase):
    """The submodule cache has to follow the pinned commits.

    Pins live in the tree's gitlinks, so a key built from `.gitmodules` stays
    put across a submodule bump: the stale tree comes back from cache, the init
    step is skipped, and "Verify pinned engine SHAs" fails with no explanation.
    """

    def setUp(self) -> None:
        self.body = text(RELEASE)

    def test_key_is_derived_from_the_pinned_gitlinks(self) -> None:
        self.assertIn("git ls-tree -r HEAD", self.body)
        self.assertIn("steps.submodule-pins.outputs.key", self.body)

    def test_cache_path_covers_both_submodule_roots(self) -> None:
        # A cache hit skips the init step, so everything that step would have
        # fetched has to be inside the cached paths.
        self.assertIn("android/app/src/main/cpp\n", self.body)
        self.assertIn("android/app/src/main/rust\n", self.body)

    def test_no_partial_restore_of_submodule_trees(self) -> None:
        # A restored working tree belongs to the pins in its key, so a partial
        # restore of *these* trees must stay off; the apt/Gradle/Rust caches may
        # still use restore-keys.
        start = self.body.index("- name: Cache pinned submodule trees")
        step = self.body[start:self.body.index("      - name:", start)]
        self.assertEqual(step.count("restore-keys"), 0)

    def test_cache_carries_the_submodule_gitdirs(self) -> None:
        # A submodule's `.git` is a gitfile pointing into `.git/modules`. Cache
        # the trees without that directory and the first cache hit restores a
        # tree no git command can read: "Verify pinned engine SHAs" then dies
        # with "fatal: gitfile does not point to a valid repository", while
        # every miss before it looked fine.
        start = self.body.index("- name: Cache pinned submodule trees")
        step = self.body[start:self.body.index("      - name:", start)]
        self.assertIn(".git/modules", step)


class ReleaseNotesTest(unittest.TestCase):
    """One step owns `release-notes.md`.

    Two steps used to: the first wrote the default header when a dispatch left
    every changelog field blank, the second then ran on any dispatch and
    replaced it with a file containing a single newline.
    """

    def setUp(self) -> None:
        self.body = text(RELEASE)

    def test_exactly_one_step_writes_the_notes_file(self) -> None:
        self.assertEqual(
            self.body.count('open("release-notes.md"'),
            1,
            "release notes must be written in exactly one place",
        )
        self.assertEqual(self.body.count("printf '## What's New?"), 0,
                         "the default header must come from the same step as the notes")

    def test_notes_step_falls_back_to_a_header(self) -> None:
        step = self.body[self.body.index("- name: Write release notes"):]
        step = step[: step.index("# ── 14. Publish ──")]
        self.assertIn('lines = ["## What\'s New?"]', step)
        self.assertIn("if not lines:", step)


class ReleaseGuardTest(unittest.TestCase):
    def test_the_default_dispatch_is_a_safe_dry_run(self) -> None:
        """Kept defaults must build v9.9.9 and publish nothing.

        The tag input used to have no default (a prefilled tag named a
        release that already existed and failed the guard before any
        work). It now defaults to the placeholder dry-run version
        v9.9.9, which is only safe because dry_run defaults to true:
        the kept-default dispatch builds and verifies one APK and stops.
        A real manual release has to change the tag AND uncheck dry_run;
        the normal release path (pushing a v* tag) never reads either
        input.
        """
        body = text(RELEASE)
        tag_block = body[body.index("      tag:"):body.index("      changelog_line_1:")]
        tag_code = "\n".join(
            line for line in tag_block.splitlines() if not line.lstrip().startswith("#")
        )
        self.assertIn("required: true", tag_code)
        self.assertIn("default: 'v9.9.9'", tag_code,
                      "the dispatch default must be the placeholder dry-run tag")
        dry_block = body[body.index("      dry_run:"):body.index("permissions:")]
        dry_code = "\n".join(
            line for line in dry_block.splitlines() if not line.lstrip().startswith("#")
        )
        self.assertIn("default: true", dry_code,
                      "dry_run must default to true so the kept-default "
                      "dispatch (tag v9.9.9) publishes nothing")

    def test_release_runs_are_serialised_per_tag(self) -> None:
        body = text(RELEASE)
        self.assertIn("concurrency:", body)
        self.assertIn("cancel-in-progress: false", body)


class GradleFailureReportingTest(unittest.TestCase):
    """Every Gradle step has to report through the shared reporter.

    The reporter used to be copy-pasted into four steps and grepped for
    `error:` and `What went wrong` without keeping the lines *under* that
    heading, so a failure before any task ran came back as "BUILD FAILED in 20s"
    and no reason. One script, tested against real log shapes by
    `scripts/test_report_gradle_failure.py`, and one call per step.
    """

    GRADLE_STEPS = (RELEASE,)

    def test_every_gradle_step_uses_the_shared_reporter(self) -> None:
        for path in self.GRADLE_STEPS:
            body = text(path)
            steps = body.split("\n      - name:")
            gradle_steps = [step for step in steps if "gradle --no-daemon" in step]
            self.assertTrue(gradle_steps, f"{path.name} has no Gradle step to check")
            for step in gradle_steps:
                name = step.splitlines()[0].strip()
                with self.subTest(workflow=path.name, step=name):
                    self.assertIn(
                        "scripts/report-gradle-failure.sh",
                        step,
                        f"{path.name}: {name} does not source the shared reporter",
                    )
                    self.assertIn(
                        "report_gradle_failure",
                        step,
                        f"{path.name}: {name} never calls the shared reporter",
                    )
                    self.assertIn(
                        "run_gradle",
                        step,
                        f"{path.name}: {name} invokes Gradle directly instead of through"
                        " the wrapper that retries a startup failure",
                    )

    def test_the_arm64_step_builds_natively_before_the_kotlin_tasks(self) -> None:
        """One invocation used to run native + Kotlin + lint + tests together.

        Four parallel clang processes overlapped the Gradle/Kotlin/test
        workers and the single-use daemon died mid-ninja ("Could not
        receive a message from the daemon"), which hid the real FAILED:
        line. The native build now runs first in its own invocation (the
        shape the debug workflow proved stable for 23 minutes); the second
        invocation finds CMake up to date and only does Kotlin/lint/tests.
        """
        body = text(RELEASE)
        self.assertIn('log_native="$RUNNER_TEMP/gradle-arm64-native.log"', body)
        native = body.index('run_gradle "$log_native" gradle')
        kotlin = body.index("testReleaseUnitTest")
        self.assertLess(native, kotlin,
                        "the native build must be its own earlier invocation")
        self.assertIn('":app:buildCMakeRelWithDebInfo[arm64-v8a]"', body)

    def test_no_inline_copy_of_the_reporter_survives(self) -> None:
        for path in self.GRADLE_STEPS:
            body = text(path)
            with self.subTest(workflow=path.name):
                self.assertNotIn(
                    "report_failure() {",
                    body,
                    f"{path.name} still carries its own copy of the reporter",
                )

    def test_the_reporter_is_executed_as_a_trap_or_after_a_failure(self) -> None:
        # A trap is what makes an early failure (configuration, before any task)
        # reported at all; the release workflow's three APK build steps each
        # install one.
        release = text(RELEASE)
        self.assertEqual(
            3, len(re.findall(r"trap '[^\n]*report_gradle_failure", release)),
            "each of the three APK steps must install the reporter trap",
        )
        self.assertEqual(
            3, release.count('diagnose_native_failure "$rc"'),
            "each APK step must chain the native-failure diagnostics",
        )


class PinnedWabtTest(unittest.TestCase):
    """The TH20 wasm pipeline asserts on wabt's exact runtime content.

    Ubuntu's floating `wabt` package drifted to 1.0.35+, whose
    wasm-rt-impl.c no longer contains the lines the pinned
    build_wasm.sh patches (exact `count == 1` assertions), so the fetch
    step died. The wasm-building workflow must install wabt from the
    pinned commit via scripts/install-pinned-wabt.sh instead of apt.
    """

    def test_wabt_is_installed_from_the_pinned_script(self) -> None:
        for path in (RELEASE,):
            body = text(path)
            with self.subTest(workflow=path.name):
                self.assertIn("bash scripts/install-pinned-wabt.sh", body)
                self.assertNotIn(
                    "libclang-rt-18-dev-wasm32 wabt ninja-build", body,
                    f"{path.name}: apt-installed wabt drifts and breaks the "
                    "TH20 wasm assertions",
                )

    def test_the_script_pins_a_commit_and_fetches_by_it(self) -> None:
        body = text(WORKFLOWS.parent.parent / "scripts" / "install-pinned-wabt.sh")
        pin = re.search(r'WABT_COMMIT:-([0-9a-f]{40})\}', body)
        self.assertIsNotNone(pin, "the wabt pin must be a full commit sha")
        self.assertIn('fetch -q --depth 1 origin "$WABT_COMMIT"', body)
        self.assertIn("third_party/picosha2", body,
                      "src/sha256.cc needs picosha2.h; the other submodules "
                      "are tests-only or option-gated")


class PinnedWabtTest(unittest.TestCase):
    """The TH20 wasm pipeline asserts on wabt's exact runtime content.

    Ubuntu's floating `wabt` package drifted to 1.0.35+, whose
    wasm-rt-impl.c no longer contains the lines the pinned
    build_wasm.sh patches (exact `count == 1` assertions), so the fetch
    step died. The wasm-building workflow must install wabt from the
    pinned commit via scripts/install-pinned-wabt.sh instead of apt.
    """

    def test_wabt_is_installed_from_the_pinned_script(self) -> None:
        for path in (RELEASE,):
            body = text(path)
            with self.subTest(workflow=path.name):
                self.assertIn("bash scripts/install-pinned-wabt.sh", body)
                self.assertNotIn(
                    "libclang-rt-18-dev-wasm32 wabt ninja-build", body,
                    f"{path.name}: apt-installed wabt drifts and breaks the "
                    "TH20 wasm assertions",
                )

    def test_the_script_pins_a_commit_and_fetches_by_it(self) -> None:
        body = text(WORKFLOWS.parent.parent / "scripts" / "install-pinned-wabt.sh")
        pin = re.search(r'WABT_COMMIT:-([0-9a-f]{40})\}', body)
        self.assertIsNotNone(pin, "the wabt pin must be a full commit sha")
        self.assertIn('fetch -q --depth 1 origin "$WABT_COMMIT"', body)
        self.assertIn("third_party/picosha2", body,
                      "src/sha256.cc needs picosha2.h; the other submodules "
                      "are tests-only or option-gated")


class TriggerTest(unittest.TestCase):
    def test_retired_workflows_stay_gone(self) -> None:
        """multi-abi duplicated the release build; the submodule cache check
        existed only while the cache key was reworked; the debug triage
        workflow was a hand-dispatched slice of the release job and its
        triage value never repaid the second workflow to maintain. The
        release workflow owns verification and every APK variant."""
        for name in ("multi-abi.yml", "submodule-cache-check.yml",
                     "debug-native-build.yml"):
            self.assertFalse(
                (WORKFLOWS / name).exists(),
                f"{name} is retired; android-release.yml is the only build path",
            )

    def test_the_release_dry_run_is_the_verified_installable_build(self) -> None:
        """The release workflow is the only path that builds APKs now.

        `ci.yml` used to build a debug APK for testers and run the suites on pull
        requests. It is gone: one workflow owns verification *and* the artifact, so
        "the tests passed" and "this is the file you installed" cannot drift apart.
        A dry run must therefore do everything the deleted workflow did, and must be
        runnable by hand from any branch.
        """
        body = text(RELEASE)
        self.assertIn("workflow_dispatch:", body)
        self.assertIn("dry_run:", body)
        self.assertIn("release-dry-run-apks", body)
        # Verification, not just assembly.
        self.assertIn("test_update_download_stats.py", body)
        self.assertIn("test_release_asset_names.py", body)
        self.assertIn("kotlin_compilation_check.py", body)
        self.assertIn("ctest", body)
        self.assertIn("testDebugUnitTest", body)
        # And the build waits for it.
        self.assertIn("needs: [verify, native]", body)

    def test_no_separate_ci_workflow_is_left_behind(self) -> None:
        self.assertFalse((WORKFLOWS / "ci.yml").exists(),
                         "ci.yml is gone; the release workflow owns building and testing")


if __name__ == "__main__":
    unittest.main()
