#!/usr/bin/env bash
#
# Turn a failed Gradle run into check-run annotations that say *why*.
#
# Sourced by the workflow steps that call Gradle. It exists because the raw job
# log is not always reachable from tooling (the log download is a signed URL on
# a host that sandboxed agents cannot reach), which leaves the annotations as
# the only machine-readable evidence of a failure. Every copy of this logic used
# to grep for `error:`, `e: `, `FAILED` and `What went wrong` and then keep the
# last 25 log lines — but the sentence that explains a Gradle failure is printed
# *under* `* What went wrong:` and appears nowhere else, and the last 25 lines of
# a `--stacktrace` run are all `at org.gradle...` frames. So a twenty-second
# "BUILD FAILED in 20s" with zero tasks executed came back with no cause at all,
# and the annotation had to be read as "something went wrong somewhere".
#
# Three annotations come out of one call:
#   1. what went wrong — the block Gradle prints under that heading, plus the
#      first `Caused by:` lines, which is where the actual message lives;
#     2. diagnostics — failing tests, assertion text, compiler errors;
#   3. log tail — the last lines with stack frames removed, so it is not noise.
#
# Usage, from a step that already runs `set -euo pipefail`:
#
#     source ../scripts/report-gradle-failure.sh
#     log="$(mktemp)"
#     trap 'report_gradle_failure "ARM64 Gradle step" "$log" "$?"' EXIT
#     run_gradle "$log" gradle --no-daemon assembleRelease
#
# The exit status is passed in rather than read inside the function: a trap on
# EXIT gives the function `$?` of the command that just failed, which is what
# the title reports.

_gradle_annotate() {
    # One line per annotation: GitHub renders the message after `::` verbatim, so
    # a newline would truncate it. `%` has to be escaped as `%25` or the
    # annotation is rejected. Lines are clipped so one pathological line (an
    # inlined source blob) cannot push the useful part past the size limit.
    sed -e 's/\r//g' -e 's/%/%25/g' \
        | sed '/^[[:space:]]*$/d' \
        | cut -c1-320 | paste -sd'|' - | cut -c1-3900
}

# The sentence that explains a Gradle failure, or an empty string.
#
# awk rather than grep: with `pipefail` in the caller, a grep that matches
# nothing fails the pipeline and, under `set -e`, would abort the reporter
# itself — leaving the failure unreported.
_gradle_cause() {
    awk '
        /^\* What went wrong:/ { capture = 1; next }
        capture && /^\* (Try:|Exception is:)/ { capture = 0 }
        capture && NF { print }
        /^Caused by: / && caused < 3 { caused++; print }
    ' "${1:-/dev/null}" | _gradle_annotate || true
}

# Run Gradle, retrying once if it died before executing a single task.
#
# A configuration- or startup-time failure (a stale lock in a restored cache, a
# dependency that could not be fetched) has nothing to do with the code being
# released and usually does not repeat; the observed failure was exactly this
# shape — zero tasks, twenty-one seconds, no reason in the annotation. A failure
# that got as far as running a task is a real one and is never retried, so a
# compile error or a failing test cannot be papered over by the retry. The first
# attempt's reason is kept as a warning either way.
run_gradle() {
    local log="${1:?usage: run_gradle <log> <command...>}"
    shift
    local attempt=1 rc=0
    while :; do
        rc=0
        ( "$@" ) 2>&1 | tee "$log" || rc=$?
        # Every caller sets `pipefail`, so `rc` above is already the build's own
        # status. This keeps the decision correct for a caller that forgets.
        if [[ "$rc" == "0" ]] && grep -qE '^BUILD FAILED|^FAILURE: Build failed' "$log" 2>/dev/null; then
            rc=1
        fi
        if [[ "$rc" == "0" ]]; then
            return 0
        fi
        if grep -qE '^> Task ' "$log" 2>/dev/null; then
            # A task ran, so this is the build failing, not the environment.
            return "$rc"
        fi
        if (( attempt >= 2 )); then
            return "$rc"
        fi
        echo "::warning title=Gradle failed before running any task (exit ${rc})::$( _gradle_cause "$log" ) — retrying once."
        echo "Gradle executed no task; retrying once." >&2
        attempt=$(( attempt + 1 ))
    done
}

report_gradle_failure() {
    local prefix="${1:-Gradle step}"
    local log="${2:-}"
    local rc="${3:-1}"
    local cause diagnostics tail_lines

    # The step installs this as an EXIT trap, so it also runs after a *successful*
    # build. Silence is the right report for exit 0.
    if [[ "$rc" == "0" ]]; then
        return 0
    fi

    if [[ -z "$log" || ! -f "$log" ]]; then
        echo "::error title=${prefix} failed (exit ${rc})::no log was captured by the step"
        return 0
    fi

    cause="$(_gradle_cause "$log")"

    diagnostics="$(
        {
            # Failing test identifiers, then the assertion detail, then build-level
            # errors. A C++ "note: ..." line contains "e: ", so the error pattern
            # is anchored to the start of a line.
            grep -E '^[A-Za-z_][A-Za-z0-9_.$]* > .* FAILED' "$log" | head -n 12 || true
            grep -E '^\s+(java\.|kotlin\.|org\.junit|org\.opentest4j|junit\.)' "$log" | head -n 8 || true
            grep -E '^error:|^e: |> Task .*FAILED|^FAILURE:|Execution failed for task|Lint found' \
                "$log" | head -n 8 || true
        } | _gradle_annotate || true
    )"

    tail_lines="$(
        {
            # Stack frames crowd out everything else in the last lines of a
            # `--stacktrace` run, and they never say anything new.
            grep -vE '^\s+at |^\.\.\. [0-9]+ more|^Caused by: ' "$log" || true
        } | tail -n 20 | _gradle_annotate || true
    )"

    echo "::error title=${prefix} failed (exit ${rc}): what went wrong::${cause:-Gradle printed no cause block}"
    echo "::error title=${prefix} failed (exit ${rc}): diagnostics::${diagnostics:-no matching error line}"
    echo "::error title=${prefix} failed (exit ${rc}): log tail::${tail_lines:-empty log}"
}
