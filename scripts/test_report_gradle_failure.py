#!/usr/bin/env python3
"""The Gradle failure reporter, exercised against logs shaped like real ones.

`a bare "BUILD FAILED in 20s" with no cause` is what the workflows used to
produce, and it cost a debugging round: the message Gradle prints under
`* What went wrong:` was never captured, so the annotation carried only the
heading. These tests run the reporter over synthetic logs and assert that the
sentence a person needs actually comes back out.

Run with: python3 -m unittest -v scripts/test_report_gradle_failure.py
"""

from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "report-gradle-failure.sh"

# Shaped like Gradle 8.x output for a failure before any task ran.
CONFIGURATION_FAILURE = """\
Starting a Gradle Daemon
Configure project :app
FAILURE: Build failed with an exception.

* What went wrong:
Timeout waiting to lock file hash cache (/home/runner/.gradle/caches/8.13/fileHashes/fileHashes.lock). It is currently in use by another Gradle instance.
Owner PID: 1234
Our PID: 5678

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.

* Exception is:
org.gradle.api.UncheckedIOException: Could not connect to daemon
Caused by: java.lang.IllegalStateException: Timeout waiting to lock file hash cache
    at org.gradle.internal.service.DefaultServiceRegistry.get(DefaultServiceRegistry.java:1)
    at org.gradle.launcher.daemon.server.exec.LogToClient.doBuild(LogToClient.java:63)

Deprecated Gradle features were used in this build, making it incompatible with Gradle 9.0.

BUILD FAILED in 20s
"""

TEST_FAILURE = """\
> Task :app:testReleaseUnitTest FAILED
TranslationLanguagesTest > th08 is offered only for english FAILED
    org.opentest4j.AssertionFailedError at TranslationLanguagesTest.kt:42
FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:testReleaseUnitTest'.
> There were failing tests. See the report at: file:///build/reports/tests/index.html

* Try:
> Run with --stacktrace option to get the stack trace.

* Exception is:
org.gradle.api.tasks.TaskExecutionException: Execution failed for task ':app:testReleaseUnitTest'.
    at org.gradle.api.internal.tasks.execution.ExecuteActionsTaskExecuter.execute(ExecuteActionsTaskExecuter.java:1)

BUILD FAILED in 4m 1s
"""

COMPILE_FAILURE = """\
> Task :app:compileReleaseKotlin FAILED
e: file:///w/android/app/src/main/java/org/touhou/android/Foo.kt:12:5 unresolved reference: bar
note: something contains the text e: inside it

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:compileReleaseKotlin'.

BUILD FAILED in 1m 12s
"""

PERCENT_FAILURE = """\
FAILURE: Build failed with an exception.

* What went wrong:
A problem was found with the configuration of task ':app:x' (100% of the time).

BUILD FAILED in 3s
"""


class GradleStartupRetryTest(unittest.TestCase):
    """A build that died before running a task is retried once; a real one is not.

    The reported failure was a twenty-one second `BUILD FAILED` with zero tasks
    executed — a startup or configuration problem, not the code. The retry is
    narrow on purpose: once a task has run, the build has an opinion about the
    sources, and repeating it twenty minutes later only wastes the runner.
    """

    def run_gradle_with(self, body: str, tmp: Path) -> tuple[int, str, int]:
        script = tmp / "fake-gradle.sh"
        script.write_text("#!/usr/bin/env bash\n" + body, encoding="utf-8")
        script.chmod(0o755)
        log = tmp / "gradle.log"
        attempts = tmp / "attempts"
        completed = subprocess.run(
            [
                "bash",
                "-c",
                'set -euo pipefail; source "$1"; run_gradle "$2" "$3" "$4"',
                "_",
                str(SCRIPT),
                str(log),
                str(script),
                str(attempts),
            ],
            capture_output=True,
            text=True,
            cwd=tmp,
        )
        count = len(attempts.read_text().splitlines()) if attempts.exists() else 0
        return completed.returncode, completed.stdout, count

    def test_a_failure_before_any_task_is_retried_once(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            # First attempt fails at startup, second succeeds.
            body = (
                'echo "attempt" >> "$1"\n'
                "count=$(wc -l < \"$1\")\n"
                'if [[ "$count" == "1" ]]; then\n'
                '  echo "FAILURE: Build failed with an exception."\n'
                '  echo "* What went wrong:"\n'
                '  echo "Timeout waiting to lock file hash cache (x.lock)."\n'
                '  echo "BUILD FAILED in 20s"\n'
                "  exit 1\n"
                "fi\n"
                'echo "BUILD SUCCESSFUL in 4m 1s"\n'
            )
            code, out, attempts = self.run_gradle_with(body, tmp_path)
        self.assertEqual(0, code, "the retry succeeded, so the step must pass")
        self.assertEqual(2, attempts)
        self.assertIn("::warning", out)
        self.assertIn("Timeout waiting to lock", out)

    def test_a_failure_after_a_task_ran_is_not_retried(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            body = (
                'echo "attempt" >> "$1"\n'
                'echo "> Task :app:compileReleaseKotlin FAILED"\n'
                'echo "FAILURE: Build failed with an exception."\n'
                'echo "* What went wrong:"\n'
                'echo "Execution failed for task \':app:compileReleaseKotlin\'."\n'
                'echo "BUILD FAILED in 1m 12s"\n'
                "exit 1\n"
            )
            code, out, attempts = self.run_gradle_with(body, tmp_path)
        self.assertNotEqual(0, code)
        self.assertEqual(1, attempts, "a real build error must not be retried")
        self.assertNotIn("::warning", out)

    def test_two_startup_failures_stop_after_the_second(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            body = (
                'echo "attempt" >> "$1"\n'
                'echo "FAILURE: Build failed with an exception."\n'
                'echo "* What went wrong:"\n'
                'echo "Failed to find target with hash string \'android-36\'."\n'
                'echo "BUILD FAILED in 18s"\n'
                "exit 1\n"
            )
            code, out, attempts = self.run_gradle_with(body, tmp_path)
        self.assertNotEqual(0, code)
        self.assertEqual(2, attempts, "and no more: a repeat means the environment is broken")


class GradleFailureReporterTest(unittest.TestCase):

    def run_reporter(self, log_text: str, prefix: str = "Release Gradle step") -> tuple[int, str]:
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "gradle.log"
            log.write_text(log_text, encoding="utf-8")
            completed = subprocess.run(
                [
                    "bash",
                    "-c",
                    'set -euo pipefail; source "$1"; report_gradle_failure "$2" "$3" 1',
                    "_",
                    str(SCRIPT),
                    prefix,
                    str(log),
                ],
                capture_output=True,
                text=True,
            )
        return completed.returncode, completed.stdout

    def test_configuration_failure_keeps_the_message_gradle_prints(self) -> None:
        # The failure that started this: no task ran, and the only sentence that
        # names the problem is under "* What went wrong:".
        code, out = self.run_reporter(CONFIGURATION_FAILURE)
        self.assertEqual(0, code, "the reporter must never fail the step it reports on")
        lines = out.strip().splitlines()
        self.assertEqual(3, len(lines), f"expected three annotations, got:\n{out}")
        self.assertIn("Timeout waiting to lock file hash cache", lines[0])
        self.assertIn("Owner PID: 1234", lines[0], "the block after the heading is part of the cause")
        self.assertNotIn("at org.gradle", lines[0], "stack frames do not belong in the cause")

    def test_a_caused_by_line_is_kept_even_without_a_what_went_wrong_block(self) -> None:
        code, out = self.run_reporter(
            "FAILURE: Build failed with an exception.\n"
            "Caused by: java.net.UnknownHostException: plugins.gradle.org\n"
            "BUILD FAILED in 9s\n"
        )
        self.assertEqual(0, code)
        self.assertIn("UnknownHostException", out.splitlines()[0])

    def test_failing_tests_are_named_with_their_assertion(self) -> None:
        code, out = self.run_reporter(TEST_FAILURE)
        self.assertEqual(0, code)
        lines = out.strip().splitlines()
        self.assertIn("TranslationLanguagesTest > th08 is offered only for english FAILED", lines[1])
        self.assertIn("AssertionFailedError", lines[1])
        self.assertIn("There were failing tests", lines[0])

    def test_compiler_errors_survive_the_note_noise(self) -> None:
        code, out = self.run_reporter(COMPILE_FAILURE)
        self.assertEqual(0, code)
        diagnostics = out.strip().splitlines()[1]
        self.assertIn("unresolved reference: bar", diagnostics)
        self.assertNotIn("note:", diagnostics)

    def test_the_tail_is_readable_instead_of_a_wall_of_stack_frames(self) -> None:
        code, out = self.run_reporter(CONFIGURATION_FAILURE)
        self.assertEqual(0, code)
        tail = out.strip().splitlines()[2]
        self.assertIn("BUILD FAILED in 20s", tail)
        self.assertNotIn("at org.gradle", tail)

    def test_a_percent_sign_cannot_break_the_annotation(self) -> None:
        # GitHub rejects an annotation whose body carries a raw `%`.
        code, out = self.run_reporter(PERCENT_FAILURE)
        self.assertEqual(0, code)
        self.assertIn("100%25 of the time", out.splitlines()[0])

    def test_no_newline_ever_reaches_the_annotation(self) -> None:
        for log_text in (CONFIGURATION_FAILURE, TEST_FAILURE, COMPILE_FAILURE):
            code, out = self.run_reporter(log_text)
            self.assertEqual(0, code)
            self.assertEqual(4, len(out.splitlines()) + 1, f"annotations must be one line each:\n{out}")

    def test_a_successful_step_reports_nothing(self) -> None:
        # The reporter is installed as an EXIT trap, so it runs on success too. A
        # green build that annotates three errors is worse than no reporter.
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "gradle.log"
            log.write_text("BUILD SUCCESSFUL in 4m 1s\n", encoding="utf-8")
            completed = subprocess.run(
                [
                    "bash",
                    "-c",
                    'set -euo pipefail; source "$1"; report_gradle_failure "ARM64 Gradle step" "$2" 0',
                    "_",
                    str(SCRIPT),
                    str(log),
                ],
                capture_output=True,
                text=True,
            )
        self.assertEqual(0, completed.returncode)
        self.assertEqual("", completed.stdout.strip())

    def test_a_missing_log_still_reports_the_exit_code(self) -> None:
        completed = subprocess.run(
            [
                "bash",
                "-c",
                'set -euo pipefail; source "$1"; report_gradle_failure "ARMv7 Gradle step" "/nonexistent" 7',
                "_",
                str(SCRIPT),
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(0, completed.returncode)
        self.assertEqual(1, len(completed.stdout.strip().splitlines()))
        self.assertIn("exit 7", completed.stdout)
        self.assertIn("no log was captured", completed.stdout)


if __name__ == "__main__":
    unittest.main()


class DiagnoseNativeFailureTest(unittest.TestCase):
    """The native-failure diagnostics: evidence the Gradle exception hides.

    A Gradle daemon that dies mid-ninja reports only "Could not receive a
    message from the daemon" and the *head* of ninja's output, so the real
    FAILED: line is unreachable from the log. diagnose_native_failure adds
    three annotation channels: memory state (OOM shape), the JVM-side
    exception detail, and a direct incremental ninja re-run.
    """

    def run_diagnose(self, rc: int, log_text: str | None) -> tuple[int, str]:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            workspace = tmp_path / "ws"
            workspace.mkdir()
            args = f"diagnose_native_failure {rc}"
            if log_text is not None:
                log = tmp_path / "gradle.log"
                log.write_text(log_text, encoding="utf-8")
                args += f' "{log}"'
            completed = subprocess.run(
                ["bash", "-c", f'source "{SCRIPT}"\n{args}'],
                capture_output=True, text=True, cwd=workspace, timeout=60,
            )
            return completed.returncode, completed.stdout + completed.stderr

    def test_success_is_silent(self) -> None:
        code, out = self.run_diagnose(0, None)
        self.assertEqual(0, code)
        self.assertEqual("", out, "a passing step must add no annotations")

    def test_a_daemon_death_reports_memory_exception_and_no_build_dir(self) -> None:
        log = (
            "* What went wrong:\n"
            "Could not receive a message from the daemon.\n"
            "* Exception is:\n"
            "org.gradle.launcher.daemon.client.DaemonConnectionException\n"
        )
        code, out = self.run_diagnose(1, log)
        self.assertEqual(0, code, "diagnostics must never fail the step")
        self.assertIn("Native failure: memory state", out)
        self.assertIn("Native failure: exception detail", out)
        self.assertIn("DaemonConnectionException", out)
        # This test workspace has no .cxx tree, so the ninja channel says so
        # instead of claiming a clean re-run.
        self.assertIn("no C++ build directory", out)

    def test_a_missing_log_still_reports_memory_and_build_dir(self) -> None:
        code, out = self.run_diagnose(1, None)
        self.assertEqual(0, code)
        self.assertIn("Native failure: memory state", out)
        self.assertIn("no C++ build directory", out)
