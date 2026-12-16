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
MULTI_ABI = WORKFLOWS / "multi-abi.yml"

# A full commit SHA, which is what an immutable action pin looks like.
PINNED = re.compile(r"uses:\s*[\w.-]+/[\w.-]+@([0-9a-f]{40})\b")


def text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def uses_lines(body: str) -> list[str]:
    return [line.strip() for line in body.splitlines() if line.strip().startswith("uses:")]


def step_body(body: str, name: str) -> str:
    """One step's YAML block, from `- name: <name>` to the next step.

    Assertions about *which* steps run are assertions about a step's own keys, so
    they have to be read from that step rather than from the whole file: `DRY_RUN`
    appears in eight places and "Armv7" in five, and a `assertIn` over the file
    passes whichever of them happens to still be there.
    """
    marker = f"- name: {name}"
    start = body.index(marker)
    rest = body[start + len(marker):]
    following = re.search(r"\n      - ", rest)
    return rest[: following.start()] if following else rest


def step_gate(step: str) -> str:
    """A step's `if:` expression, or "" when it is unconditional."""
    match = re.search(r"\n        if: (.+)", step)
    return match.group(1).strip() if match else ""


# The two directories that hold a mixture of this repository's own sources and
# submodule trees. Only the trees may be cached.
_PARENT_ROOTS = ("android/app/src/main/cpp", "android/app/src/main/rust")

# The submodule working trees the init steps fetch, in the order the steps list them.
_SUBMODULE_ROOTS = (
    "android/app/src/main/cpp/sdl2",
    "android/app/src/main/cpp/sdl2_image",
    "android/app/src/main/cpp/sdl2_ttf",
    "android/app/src/main/cpp/th06-upstream",
    "android/app/src/main/cpp/th07-upstream",
    "android/app/src/main/cpp/th09-upstream",
    "android/app/src/main/cpp/th10-upstream",
    "android/app/src/main/cpp/th11-upstream",
    "android/app/src/main/cpp/th12-upstream",
    "android/app/src/main/rust/th08-upstream",
)


def _fetched_submodules(step: str) -> set[str]:
    """The paths `git submodule update --init …` lists in an init step."""
    fetched: set[str] = set()
    collecting = False
    for line in step.splitlines():
        stripped = line.strip()
        if stripped.startswith("git submodule update --init"):
            collecting = True
            continue
        if not collecting:
            continue
        if stripped.endswith("\\"):
            entry = stripped[:-1].strip()
            if entry:
                fetched.add(entry)
        else:
            if stripped:
                fetched.add(stripped)
            collecting = False
    return fetched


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

    def test_cache_paths_are_the_submodule_trees_and_nothing_else(self) -> None:
        # A cache hit skips the init step, so every tree that step fetches has to
        # be inside the cached paths. But only those: the parent directories
        # `android/app/src/main/cpp` and `.../rust` also hold this repository's
        # own sources, and caching a parent meant a restore from an earlier run
        # put an older `tha-engines` over a later commit. The engine tests then
        # failed on files nobody had edited (`is_playable` missing,
        # `write_startup_report` missing) while passing locally.
        cache = step_body(self.body, "Cache pinned submodule trees and their gitdirs")
        for parent in _PARENT_ROOTS:
            self.assertNotIn(
                f"            {parent}\n",
                cache,
                f"{parent} holds first-party sources and must not be cached",
            )
        for path in _SUBMODULE_ROOTS:
            self.assertIn(
                f"            {path}\n",
                cache,
                f"{path} is fetched by the init step but not cached",
            )

    def test_every_submodule_the_init_step_fetches_is_cached(self) -> None:
        # The two lists have to stay in step: a root added to the init step and
        # forgotten here comes back missing on every cache hit.
        fetched = _fetched_submodules(step_body(self.body, "Initialize pinned native engine sources"))
        self.assertTrue(fetched, "the init step's submodule list could not be read")
        cache = step_body(self.body, "Cache pinned submodule trees and their gitdirs")
        for path in sorted(fetched):
            self.assertIn(f"            {path}\n", cache, f"{path} is fetched but not cached")

    def test_the_job_proves_a_restore_did_not_rewrite_the_checkout(self) -> None:
        # The failure above was silent for a whole release: the tests failed and
        # nothing said the tree was not the commit being tested. This step makes
        # that the first thing the job reports.
        guard = step_body(self.body, "Prove the cache did not rewrite the checkout")
        self.assertIn("git status --porcelain", guard)
        self.assertIn("--ignore-submodules=all", guard)
        self.assertIn("$GITHUB_SHA", guard)
        self.assertIn("exit 1", guard)
        self.assertLess(
            self.body.index("- name: Cache pinned submodule trees"),
            self.body.index("- name: Prove the cache did not rewrite the checkout"),
            "the check has to run after the cache is restored",
        )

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


class MultiAbiSubmoduleCacheTest(unittest.TestCase):
    """multi-abi caches the same trees, so it needs the same two rules."""

    def setUp(self) -> None:
        self.body = text(MULTI_ABI)
        start = self.body.index("- name: Cache pinned submodule trees")
        self.step = self.body[start:self.body.index("      - name:", start)]

    def test_caches_the_submodule_trees_and_their_gitdirs(self) -> None:
        for parent in _PARENT_ROOTS:
            self.assertNotIn(f"            {parent}\n", self.step, f"{parent} is first-party")
        for path in _SUBMODULE_ROOTS:
            self.assertIn(f"            {path}\n", self.step, f"{path} is not cached")
        self.assertIn(".git/modules", self.step)

    def test_every_submodule_the_init_step_fetches_is_cached(self) -> None:
        fetched = _fetched_submodules(step_body(self.body, "Initialize pinned native engine sources"))
        self.assertTrue(fetched, "the init step's submodule list could not be read")
        for path in sorted(fetched):
            self.assertIn(f"            {path}\n", self.step, f"{path} is fetched but not cached")

    def test_the_job_proves_a_restore_did_not_rewrite_the_checkout(self) -> None:
        guard = step_body(self.body, "Prove the cache did not rewrite the checkout")
        self.assertIn("git status --porcelain", guard)
        self.assertIn("exit 1", guard)

    def test_key_is_derived_from_the_pinned_gitlinks(self) -> None:
        self.assertIn("git ls-tree -r HEAD", self.body)
        self.assertIn("steps.submodule-pins.outputs.key", self.step)

    def test_no_partial_restore_of_submodule_trees(self) -> None:
        self.assertEqual(self.step.count("restore-keys"), 0)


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
    def test_dispatch_does_not_prefill_an_existing_tag(self) -> None:
        body = text(RELEASE)
        tag_block = body[body.index("      tag:"):body.index("      changelog_line_1:")]
        code = "\n".join(
            line for line in tag_block.splitlines() if not line.lstrip().startswith("#")
        )
        self.assertIn("required: true", code)
        self.assertNotIn("default:", code,
                         "a prefilled tag names an existing release and always fails the guard")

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

    GRADLE_STEPS = (RELEASE, MULTI_ABI)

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
        # reported at all; multi-abi calls it explicitly in its `if !` branch.
        release = text(RELEASE)
        self.assertEqual(3, release.count("trap 'report_gradle_failure"))
        self.assertIn("report_gradle_failure \"ARMv7 Gradle build\"", text(MULTI_ABI))


class TriggerTest(unittest.TestCase):
    def test_multi_abi_is_manual_only(self) -> None:
        body = text(MULTI_ABI)
        self.assertIn("workflow_dispatch:", body)
        self.assertNotIn("push:", body,
                         "the spot-check workflow must not run on every push")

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
        # The localisation contract runs here too: the Kotlin copy of it lives inside
        # the Gradle step, so a language-list mismatch used to surface ten minutes
        # into a run, as a unit-test failure with nothing to do with the branch.
        self.assertIn("test_app_languages.py", body)
        # And the build waits for it.
        self.assertIn("needs: [verify, native]", body)

    def test_no_separate_ci_workflow_is_left_behind(self) -> None:
        self.assertFalse((WORKFLOWS / "ci.yml").exists(),
                         "ci.yml is gone; the release workflow owns building and testing")


class DryRunBuildTest(unittest.TestCase):
    """A dry run builds the one APK a tester installs, and nothing else.

    It used to build all three ABIs, which is three full Gradle invocations and
    roughly three times the wait before a branch's build could be downloaded. The
    arm64-v8a APK is the one every tester installs, so a dry run is arm64 only and
    a real release still publishes all three.

    These assertions are step-scoped on purpose: a whole-file `assertIn` cannot tell
    "the ARMv7 step is skipped" from "the string ARM7 appears somewhere".
    """

    def setUp(self) -> None:
        self.body = text(RELEASE)

    def test_only_the_release_path_builds_the_other_two_abis(self) -> None:
        for name in (
            "Build signed ARMv7 APK",
            "Build signed Universal APK (arm64-v8a + armeabi-v7a)",
        ):
            with self.subTest(step=name):
                self.assertIn(
                    "env.DRY_RUN != 'true'",
                    step_gate(step_body(self.body, name)),
                    f"'{name}' still runs on a dry run; a dry run must build only "
                    "the arm64 APK",
                )

    def test_the_arm64_build_is_not_gated(self) -> None:
        step = step_body(self.body, "Run unit tests, lint, and build signed ARM64 APK")
        self.assertEqual(
            "", step_gate(step),
            "the ARM64 build is the dry run's product, so it must stay unconditional",
        )
        self.assertIn("-PthalAbi=arm64-v8a", step)

    def test_verification_checks_exactly_the_apks_that_were_built(self) -> None:
        step = step_body(self.body, "Verify APKs, signatures, ABI contents, and 16 KiB alignment")
        self.assertIn("env.DRY_RUN", step, "verification ignores whether this is a dry run")
        # The dry-run branch is the first ABIS=( ... ) assignment; the release branch
        # follows it. Only the arm64 entry may be in the former.
        branches = re.findall(r"ABIS=\((.*?)\)", step, re.S)
        self.assertEqual(2, len(branches), f"expected a dry-run and a release ABIS list, got {branches}")
        dry, release = branches
        self.assertIn("ARM64_ASSET_NAME", dry)
        self.assertNotIn("ARM7_ASSET_NAME", dry)
        self.assertNotIn("UNIVERSAL_ASSET_NAME", dry)
        for variable in ("ARM64_ASSET_NAME", "ARM7_ASSET_NAME", "UNIVERSAL_ASSET_NAME"):
            self.assertIn(variable, release, f"the release verification dropped {variable}")
        # And the checksum file follows the same list, so it cannot name an APK the
        # run did not build.
        self.assertIn('sha256sum "${names[@]}"', step)

    def test_the_dry_run_uploads_only_what_it_built(self) -> None:
        step = step_body(self.body, "Upload the verified APKs (dry run only)")
        self.assertIn("env.DRY_RUN == 'true'", step_gate(step))
        self.assertIn("ARM64_ASSET_NAME", step)
        self.assertNotIn("ARM7_ASSET_NAME", step,
                         "the dry-run artifact must not name the ARMv7 APK")
        self.assertNotIn("UNIVERSAL_ASSET_NAME", step,
                         "the dry-run artifact must not name the Universal APK")

    def test_the_dry_run_summary_names_no_apk_it_does_not_build(self) -> None:
        step = step_body(self.body, "Summarise the dry run")
        self.assertNotIn("Universal APK", step,
                         "the summary tells testers to install an APK a dry run no longer builds")
        self.assertNotIn("ARMv7", step)
        self.assertIn("ARM64", step)


if __name__ == "__main__":
    unittest.main()
