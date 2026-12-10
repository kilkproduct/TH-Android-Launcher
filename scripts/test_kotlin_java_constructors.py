#!/usr/bin/env python3
"""Check that Java call sites match Kotlin primary-constructor arity.

The app is Kotlin with a few Java activities left over, and Java cannot use
Kotlin default arguments. When a Kotlin constructor grows a parameter (or a
sibling gets updated and one is missed), the Kotlin build still succeeds and
the failure only appears in `:app:compileReleaseJavaWithJavac` - which is how
`new Th11TouchBoard(this, handedness(), buttonSize, buttonOpacity, deadZone)`
kept failing against a two-parameter constructor for three days of releases.

This is a text-level check on purpose: it runs anywhere python3 does, before a
toolchain is set up.

Run with: python3 -m unittest -v scripts/test_kotlin_java_constructors.py
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCES = ROOT / "android" / "app" / "src" / "main" / "java" / "org" / "touhou" / "android"


def split_top_level_commas(text: str) -> list[str]:
    parts, depth, current = [], 0, ""
    for char in text:
        if char in "([{<":
            depth += 1
        elif char in ")]}>":
            depth -= 1
        if char == "," and depth == 0:
            parts.append(current)
            current = ""
        else:
            current += char
    parts.append(current)
    return [part for part in parts if part.strip()]


def strip_comments(text: str) -> str:
    """Blank comment bodies without moving any line, so reported lines are real."""

    def blank(match: re.Match[str]) -> str:
        return re.sub(r"[^\n]", " ", match.group(0))

    text = re.sub(r"/\*(?:.|\n)*?\*/", blank, text)
    return re.sub(r"//[^\n]*", blank, text)


def kotlin_constructor_arities() -> dict[str, int]:
    """Primary-constructor arity for every Kotlin class that declares one."""
    arities: dict[str, int] = {}
    for path in SOURCES.glob("*.kt"):
        text = strip_comments(path.read_text(encoding="utf-8"))
        for match in re.finditer(
            r"\b(?:internal\s+|private\s+|public\s+|abstract\s+|open\s+|sealed\s+)*"
            r"(?:class|interface)\s+(\w+)"
            r"(?:\s*@\w+(?:\([^)]*\))?)?"          # annotations such as @JvmOverloads
            r"\s*(?:\(|\s+constructor\s*\()",     # primary constructor
            text,
        ):
            name = match.group(1)
            start = match.end()
            depth, index = 1, start
            while index < len(text) and depth:
                if text[index] == "(":
                    depth += 1
                elif text[index] == ")":
                    depth -= 1
                index += 1
            arities[name] = len(split_top_level_commas(text[start:index - 1]))
    return arities


def java_constructor_calls() -> list[tuple[str, int, str, int]]:
    """(file, line, class, argument count) for every `new X(...)` in Java."""
    calls = []
    for path in SOURCES.glob("*.java"):
        text = strip_comments(path.read_text(encoding="utf-8"))
        for match in re.finditer(r"\bnew\s+(\w+)\s*\(", text):
            name = match.group(1)
            depth, index = 1, match.end()
            while index < len(text) and depth:
                if text[index] == "(":
                    depth += 1
                elif text[index] == ")":
                    depth -= 1
                index += 1
            args = text[match.end():index - 1]
            line = text[: match.start()].count("\n") + 1
            calls.append((path.name, line, name, len(split_top_level_commas(args))))
    return calls


class JavaConstructorArityTest(unittest.TestCase):
    def test_every_java_call_matches_the_kotlin_constructor(self) -> None:
        arities = kotlin_constructor_arities()
        mismatches = []
        for filename, line, name, count in java_constructor_calls():
            expected = arities.get(name)
            if expected is None or expected == count:
                continue
            mismatches.append(
                f"{filename}:{line} calls {name}({count} args) but {name}.kt declares "
                f"{expected} constructor parameter(s)"
            )
        self.assertEqual(
            [],
            mismatches,
            "Java cannot use Kotlin default arguments, so every Java call site has to "
            "pass the full constructor:\n" + "\n".join(mismatches),
        )

    def test_the_parser_finds_the_call_sites(self) -> None:
        # Guard against the regex silently matching nothing and the test above
        # passing for the wrong reason.
        calls = java_constructor_calls()
        self.assertGreater(len(calls), 5, "expected several `new` expressions in the Java sources")
        boards = [c for c in calls if c[2].endswith("TouchBoard")]
        self.assertGreaterEqual(len(boards), 10, "expected the per-title touch-board call sites")


if __name__ == "__main__":
    unittest.main()
