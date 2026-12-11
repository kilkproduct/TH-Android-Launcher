#!/usr/bin/env python3
"""The version a CI build installs as.

A pull-request APK is installed *over* whatever is already on the tester's phone, and
Android will not install a build whose versionCode is below the one already there. The
CI build used to keep the default (1.1.0, code 10100) while the newest release was
v1.2.0 (code 10200), so the install failed -- which a phone reports as something
unhelpful, "package appears to be invalid" among them.

So a CI build takes the newest release tag, adds one to versionCode, and says "-ci" in
its name: it installs over the release, it never pretends to be a release, and the next
release still sorts above it.

Usage:  python3 scripts/ci-build-version.py v1.2.0 [--github-output FILE]
        git ls-remote --tags --refs origin 'v*' | sed 's#.*refs/tags/##' \
            | python3 scripts/ci-build-version.py --tags-stdin [--github-output FILE]

prints (or appends to GITHUB_OUTPUT):
    name=1.2.1-ci
    code=10201
"""

from __future__ import annotations

import argparse
import re
import sys

SEMVER = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$")

# What the build falls back to when there is no readable tag: the version the Gradle
# file defaults to, so the two agree.
FALLBACK = (1, 1, 0)


def parse_tag(tag: str | None) -> tuple[int, int, int]:
    """(major, minor, patch) of a release tag, or the fallback when it is not SemVer."""
    match = SEMVER.match((tag or "").strip())
    if match is None:
        return FALLBACK
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def version_code(major: int, minor: int, patch: int) -> int:
    """The same arithmetic `android/app/build.gradle` uses for a release tag."""
    return major * 10000 + minor * 100 + patch


def build_version(latest_tag: str | None) -> tuple[str, int]:
    """(versionName, versionCode) for a CI build that installs over [latest_tag]."""
    major, minor, patch = parse_tag(latest_tag)
    return f"{major}.{minor}.{patch + 1}-ci", version_code(major, minor, patch) + 1


def newest_tag(tags: list[str]) -> str | None:
    """The highest SemVer among [tags], ignoring everything that is not one."""
    best: tuple[int, int, int] | None = None
    best_tag: str | None = None
    for tag in tags:
        cleaned = tag.strip()
        if SEMVER.match(cleaned) is None:
            continue
        parsed = parse_tag(cleaned)
        if best is None or parsed > best:
            best, best_tag = parsed, cleaned
    return best_tag


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", nargs="?", default=None, help="newest release tag, e.g. v1.2.0")
    parser.add_argument(
        "--tags-stdin",
        action="store_true",
        help="read every tag from stdin and use the highest (git ls-remote is not sorted)",
    )
    parser.add_argument(
        "--github-output",
        default=None,
        help="file to append name=/code= to (usually $GITHUB_OUTPUT)",
    )
    args = parser.parse_args(argv)

    tag = args.tag
    if args.tags_stdin:
        tag = newest_tag(sys.stdin.read().splitlines())
    name, code = build_version(tag)
    lines = [f"name={name}", f"code={code}"]
    text = "\n".join(lines) + "\n"
    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as handle:
            handle.write(text)
    sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
