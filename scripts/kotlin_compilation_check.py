#!/usr/bin/env python3
"""
Kotlin Compilation Pre-Check Script

Scans the TH-Android-Launcher codebase for common Kotlin compilation issues
that would cause `:app:compileReleaseKotlin` to fail in CI.

Run with: python3 scripts/kotlin_compilation_check.py

Exit code: 0 if no real issues found, 1 if issues detected.

NOTE: This script performs static analysis only. Some issues may be
false positives. Some compilation errors (type mismatches, unresolved
references) cannot be detected without running the Kotlin compiler.
Always verify flagged items manually.
"""

import os
import re
import sys

ROOT = "android/app/src/main"
TEST_ROOT = "android/app/src/test"

# --- Configuration ---

# Known sealed types and enums where `when` expressions don't need `else`.
# Matching is done on the last segment of the subject expression
# (case-insensitive), e.g. subject `control.edge` → last segment `edge` →
# matches `Edge` in this set.
SEALED_TYPE_NAMES = {
    # Sealed classes/interfaces
    "incoming",
    "outcome",
    "verificationresult",
    "result",
    "updateuistate",
    "fontinstaller.outcome",
    "foldergameimporter.outcome",
    # Enums (all cases known at compile time)
    "scanmessage",
    "screen",
    "offer",
    "edge",
    "sdlkey",
    # Fully-qualified names
    "fontsetupstate.scanmessage",
    "th09netplayprotocol.incoming",
}

# Functions known to be removed/renamed in current dependencies
REMOVED_APIS = {
    "Icons.Default.Check": "Icons.Rounded.Check (Default.Check doesn't exist in this Compose version)",
    "SwitchDefaults.colors": "Remove colors param — checkedColor/uncheckedColor no longer exist",
}

# Parameters that TouhouApp callers must pass to SettingsScreen (via TouhouApp).
# Note: onInstallTranslation is NOT here — it's set internally by TouhouApp
# (mapped from onTranslate), not passed by callers.
SETTINGS_SCREEN_REQUIRED_PARAMS = {
    "availableLanguages",
    "isTranslationDiscoveryInProgress",
    "onDiscoverLanguages",
    "isTranslating",
    "translationProgress",
    "translationProgressMessage",
}

# Files manually verified as brace/paren-balanced (imbalances come from
# braces/parens inside string literals, which are valid Kotlin).
MANUALLY_VERIFIED_BALANCED = {
    "android/app/src/main/java/org/touhou/android/Th09NetplayClient.kt",
    "android/app/src/main/java/org/touhou/android/ThcrapPatch.kt",
    "android/app/src/test/java/org/touhou/android/LaunchReportTest.kt",
}

# `when` subjects that are known to be sealed types or enums but whose
# subject text doesn't directly match a sealed type name (e.g. `setup.message`
# where `message` is of type `FontSetupState.ScanMessage`).
WHEN_SUBJECT_TYPE_OVERRIDES = {
    "setup.message": "FontSetupState.ScanMessage",
    "control.edge": "Edge",
}


# --- Helpers ---

def read_file(path: str) -> str:
    with open(path, encoding="utf-8") as f:
        return f.read()


def read_file_lines(path: str) -> list[str]:
    with open(path, encoding="utf-8") as f:
        return f.readlines()


def get_code_part(line: str) -> str:
    """Return line content with inline comments removed."""
    if "//" in line:
        return line[: line.index("//")]
    return line


def find_matching_paren(content: str, start: int) -> int:
    """Find the matching closing paren for an opening paren just before position start.

    Only counts ( ) for depth — { } are lambda bodies and don't affect
    function call argument list termination.
    """
    depth = 1
    pos = start
    while pos < len(content) and depth > 0:
        ch = content[pos]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
        pos += 1
    return pos - 1  # position of the matching )


def is_sealed_type(subject_text: str) -> bool:
    """Check if a `when` subject expression refers to a known sealed type or enum."""
    subject_lower = subject_text.lower().strip()
    # Check overrides first (e.g., "setup.message" → ScanMessage enum)
    if subject_lower in WHEN_SUBJECT_TYPE_OVERRIDES:
        override = WHEN_SUBJECT_TYPE_OVERRIDES[subject_lower].lower()
        if override in SEALED_TYPE_NAMES:
            return True
    # Check exact match
    if subject_lower in SEALED_TYPE_NAMES:
        return True
    # Check last segment (e.g., "control.edge" → "edge")
    last_segment = subject_lower.split(".")[-1]
    if last_segment in SEALED_TYPE_NAMES:
        return True
    # Check if any sealed type name is contained in the subject
    for sealed in SEALED_TYPE_NAMES:
        if sealed in subject_lower:
            return True
    return False


def count_branches_with_else(when_block: str) -> bool:
    """Check if a when block contains an else branch."""
    return bool(re.search(r"\belse\s*->", when_block))


def count_string_literal_branches(when_block: str) -> bool:
    """Check if when branches are primarily string literals (e.g., "th06" -> ...)."""
    string_branches = len(re.findall(r'"[^"]*"\s*->', when_block))
    is_branches = len(re.findall(r"\bis\s+\w+\s*->", when_block))
    return string_branches > 0 and is_branches == 0


# --- Checks ---

def check_brace_balance(files: list[str]) -> list[str]:
    """Check { } balance using raw counts (string template braces are rare in Kotlin)."""
    issues = []
    for fpath in files:
        if fpath in MANUALLY_VERIFIED_BALANCED:
            continue
        with open(fpath, encoding="utf-8") as f:
            content = f.read()
        opens = content.count("{")
        closes = content.count("}")
        if opens != closes:
            issues.append(
                f"  {fpath}: BRACE IMBALANCE - opens={opens} closes={closes} diff={opens - closes:+d}"
            )
    return issues


def check_paren_balance(files: list[str]) -> list[str]:
    """Check ( ) balance using raw counts."""
    issues = []
    for fpath in files:
        if fpath in MANUALLY_VERIFIED_BALANCED:
            continue
        with open(fpath, encoding="utf-8") as f:
            content = f.read()
        opens = content.count("(")
        closes = content.count(")")
        if opens != closes:
            issues.append(
                f"  {fpath}: PAREN IMBALANCE - opens={opens} closes={closes} diff={opens - closes:+d}"
            )
    return issues


def check_bracket_balance(files: list[str]) -> list[str]:
    """Check [ ] balance using raw counts."""
    issues = []
    for fpath in files:
        if fpath in MANUALLY_VERIFIED_BALANCED:
            continue
        with open(fpath, encoding="utf-8") as f:
            content = f.read()
        opens = content.count("[")
        closes = content.count("]")
        if opens != closes:
            issues.append(
                f"  {fpath}: BRACKET IMBALANCE - opens={opens} closes={closes} diff={opens - closes:+d}"
            )
    return issues


def check_when_missing_else(files: list[str]) -> list[str]:
    """Check for `when` expressions (returning a value) missing `else` branch."""
    issues = []
    for fpath in files:
        lines = read_file_lines(fpath)
        depth = 0
        when_stack = []  # (line_num, line_text, has_else_on_line, when_depth, is_expr, block_start_line)

        for i, line in enumerate(lines, 1):
            code_part = get_code_part(line)
            opens = line.count("{")
            closes = line.count("}")

            m = re.search(r"\bwhen\s*\(", code_part)
            if m:
                has_else_on_line = bool(re.search(r"\belse\b", code_part))
                is_expr = bool(
                    re.search(r"(=|return|val|var)\s+when\s*\(", code_part)
                )
                when_stack.append(
                    (i, line.strip(), has_else_on_line, depth + opens, is_expr, i - 1)
                )

            depth += opens - closes

            if when_stack:
                w_line, w_text, w_has_else, w_depth, w_is_expr, w_block_start = (
                    when_stack[-1]
                )
                if depth < w_depth:
                    if w_is_expr and not w_has_else:
                        # Read the full when block to check for else anywhere inside
                        when_block = "\n".join(lines[w_block_start:i])
                        has_else_in_block = count_branches_with_else(when_block)
                        if not has_else_in_block:
                            # Check if subject type might be sealed/enum
                            subject_match = re.search(
                                r"when\s*\(\s*(?:val\s+)?([\w.]+)", w_text
                            )
                            is_sealed = False
                            if subject_match:
                                subject = subject_match.group(1)
                                is_sealed = is_sealed_type(subject)

                            if not is_sealed:
                                # Heuristic: all branches are string literals → likely String when
                                all_strings = count_string_literal_branches(when_block)
                                if all_strings:
                                    issues.append(
                                        f"  {fpath}:{w_line} - WHEN on String without else: {w_text[:100]}"
                                    )
                                else:
                                    issues.append(
                                        f"  {fpath}:{w_line} - WHEN expression without else: {w_text[:100]}"
                                    )
                    when_stack.pop()

    return issues


def check_removed_apis(files: list[str]) -> list[str]:
    """Check for references to removed/renamed APIs."""
    issues = []
    for fpath in files:
        with open(fpath, encoding="utf-8") as f:
            content = f.read()
        for old_api, suggestion in REMOVED_APIS.items():
            pattern = re.escape(old_api.split("(")[0])
            if re.search(pattern, content):
                issues.append(
                    f"  {fpath}: Possible removed API '{old_api}' — {suggestion}"
                )
    return issues


def check_settings_screen_params(files: list[str]) -> list[str]:
    """Check that TouhouApp() calls pass all required SettingsScreen parameters.

    For the function definition (LauncherScreens.kt), verifies the params are
    declared. For the call site (MainActivity.kt), verifies they are passed.
    Checks if each required param name appears as a named parameter anywhere
    in the file.
    """
    issues = []
    for fpath in files:
        with open(fpath, encoding="utf-8") as f:
            content = f.read()

        # Check if TouhouApp is defined or called in this file
        if not re.search(r"TouhouApp\s*\(", content):
            continue

        # For each required param, check if it appears as a named parameter
        # anywhere in the file (either in the definition or the call)
        for param in SETTINGS_SCREEN_REQUIRED_PARAMS:
            if not re.search(rf"\b{re.escape(param)}\s*=", content):
                issues.append(
                    f"  {fpath}: TouhouApp missing SettingsScreen parameter '{param}' "
                    f"(declared or passed)"
                )

    return issues


def check_jvm_signature_clash(files: list[str]) -> list[str]:
    """Report declarations that share a JVM signature.

    Kotlin properties generate accessors, so `var developerMode` compiles to
    `getDeveloperMode()`/`setDeveloperMode(Z)V`. A hand-written
    `fun setDeveloperMode(enabled: Boolean)` in the same class therefore collides with the
    generated setter and fails `:app:compileReleaseKotlin` with "Platform declaration
    clash" -- which this script let through on a release build. The same holds for a `val`
    and a matching getter.

    Two declarations only clash when they are **members of the same class**, so a
    `getInstance()` in a companion object and a `var instance` on the class are fine. The
    enclosing declaration and the indentation both have to match; a local `val` inside a
    function body is therefore left alone.
    """
    scope_pattern = re.compile(
        r"^\s*"
        r"(?:(?:private|internal|public|protected|open|abstract|sealed|data|enum|annotation|value|inner|"
        r"companion)\s+)*"
        r"(?:class|object|interface)\s+([A-Za-z_][A-Za-z0-9_]*)",
        re.MULTILINE,
    )
    declaration = re.compile(
        r"^(\s*)((?:(?:private|internal|public|protected|override|lateinit|const|"
        r"open|abstract|final|synchronized|inline|suspend|operator|infix|external)\s+)*)"
        r"(var|val|fun)\s+([A-Za-z_][A-Za-z0-9_]*)",
        re.MULTILINE,
    )

    def parameter_count(content: str, name_end: int) -> int:
        """How many parameters a function declaration takes (0 for a property)."""
        opening = content.find("(", name_end)
        if opening < 0 or content[name_end:opening].strip():
            return 0
        depth = 0
        for index in range(opening, len(content)):
            character = content[index]
            if character == "(":
                depth += 1
            elif character == ")":
                depth -= 1
                if depth == 0:
                    body = content[opening + 1:index].strip()
                    return 0 if not body else body.count(",") + 1
            elif character == "\n" and depth == 0:
                break
        return 0

    issues = []
    for fpath in files:
        with open(fpath, encoding="utf-8") as f:
            content = f.read()

        scopes = [(match.start(), match.group(1)) for match in scope_pattern.finditer(content)]

        def enclosing(position: int) -> str:
            name = "<file>"
            for start, candidate in scopes:
                if start > position:
                    break
                name = candidate
            return name

        # name, kind, position, indent, is_private
        properties: list[tuple[str, str, int, int, bool]] = []
        # name, position, indent, parameter count
        functions: list[tuple[str, int, int, int]] = []
        for match in declaration.finditer(content):
            indent = len(match.group(1))
            modifiers = match.group(2)
            kind, name = match.group(3), match.group(4)
            if kind == "fun":
                functions.append((name, match.start(), indent, parameter_count(content, match.end())))
            else:
                # `var x = y` followed by `private set` has a private accessor, which Kotlin
                # compiles to field access rather than a method — so it cannot clash with a
                # hand-written `fun setX(...)`.
                tail = content[match.end():match.end() + 200]
                head = tail.split("\n\n")[0]
                private_accessor = "private set" in head
                # A delegated property (`by mutableStateOf(...)`) always gets accessor
                # methods, even when the property itself is private -- which is exactly how
                # the release build failed.
                delegated = " by " in tail.split("\n")[0]
                private_accessor = private_accessor and not delegated
                properties.append(
                    (
                        name,
                        kind,
                        match.start(),
                        indent,
                        ("private" in modifiers.split() or private_accessor) and not delegated,
                    )
                )

        for name, position, indent, parameters in functions:
            prefix = None
            if name.startswith("set") and len(name) > 3:
                prefix = name[3:]
            elif name.startswith("get") and len(name) > 3:
                prefix = name[3:]
            elif name.startswith("is") and len(name) > 2:
                prefix = name[2:]
            if prefix is None:
                continue
            # Only a parameterless getter and a one-parameter setter share a JVM signature
            # with an accessor; `isMusicFile(name: String)` never clashes with `getMusicFile()`.
            if name.startswith("set"):
                if parameters != 1:
                    continue
            elif parameters != 0:
                continue
            for property_name, kind, property_position, property_indent, property_private in properties:
                if property_name.lower() != prefix.lower():
                    continue
                if property_indent != indent:
                    continue
                # A private property inlined to field access generates no accessor at all,
                # which is why the existing `private var scale` + `fun setScale(Float)`
                # pairs compile.
                if property_private:
                    continue
                if enclosing(property_position) != enclosing(position):
                    continue
                if name.startswith("set") and kind != "var":
                    continue
                line = content[:position].count("\n") + 1
                issues.append(
                    f"  {fpath}:{line}: 'fun {name}()' clashes with the accessor generated "
                    f"for '{kind} {property_name}' (JVM signature clash); rename one of them"
                )
                break

    return issues


def check_unused_imports(files: list[str]) -> list[str]:
    """Check for imports that are never used in the file (info-level, not errors)."""
    info = []
    for fpath in files:
        with open(fpath, encoding="utf-8") as f:
            content = f.read()
            lines = content.split("\n")

        imports = []
        for i, line in enumerate(lines):
            m = re.match(r"\s*import\s+(.+)", line)
            if m:
                import_path = m.group(1).strip()
                if " as " in import_path:
                    class_name = import_path.split(" as ")[-1].strip()
                else:
                    class_name = import_path.split(".")[-1]
                if class_name == "*":
                    continue
                imports.append((i + 1, import_path, class_name))

        for line_num, import_path, class_name in imports:
            content_without_import = content.replace(lines[line_num - 1], "")
            if not re.search(rf"\b{re.escape(class_name)}\b", content_without_import):
                info.append(
                    f"  {fpath}:{line_num} - [INFO] Possible unused import: {import_path}"
                )
    return info


def main():
    # Collect all Kotlin files
    kt_files = []
    for root, _, files in os.walk(ROOT):
        for f in files:
            if f.endswith(".kt"):
                kt_files.append(os.path.join(root, f))
    for root, _, files in os.walk(TEST_ROOT):
        for f in files:
            if f.endswith(".kt"):
                kt_files.append(os.path.join(root, f))

    kt_files.sort()

    print("=" * 70)
    print("Kotlin Compilation Pre-Check")
    print(f"Scanning {len(kt_files)} Kotlin files...")
    print("=" * 70)

    all_issues = []

    print("\n[1/6] Checking brace/paren/bracket balance...")
    all_issues.extend(check_brace_balance(kt_files))
    all_issues.extend(check_paren_balance(kt_files))
    all_issues.extend(check_bracket_balance(kt_files))

    print("[2/6] Checking `when` expressions for missing `else`...")
    all_issues.extend(check_when_missing_else(kt_files))

    print("[3/6] Checking for removed/renamed APIs...")
    all_issues.extend(check_removed_apis(kt_files))

    print("[4/6] Checking TouhouApp() → SettingsScreen parameter completeness...")
    all_issues.extend(check_settings_screen_params(kt_files))

    print("[5/6] Checking for JVM signature clashes (property accessors)...")
    all_issues.extend(check_jvm_signature_clash(kt_files))

    print("[6/6] Checking for unused imports...")
    import_info = check_unused_imports(kt_files)

    # --- Report ---
    print("\n" + "=" * 70)
    if not all_issues and not import_info:
        print("RESULT: No issues found. Codebase appears structurally sound.")
        print("=" * 70)
        return 0

    # Separate real issues from informational items
    real_issues = [i for i in all_issues if "[INFO]" not in i]
    info_items = [i for i in all_issues if "[INFO]" in i] + import_info

    if real_issues:
        print(f"RESULT: {len(real_issues)} REAL ISSUE(S) DETECTED:")
        for issue in real_issues:
            print(issue)
        print()

    if info_items:
        print(f"INFO: {len(info_items)} informational item(s):")
        for item in info_items:
            print(item)
        print()

    if real_issues:
        print("=" * 70)
        print("\nNOTE: This script performs static analysis only. Some items may be")
        print("false positives. Some compilation errors cannot be detected")
        print("without running the Kotlin compiler. Review each flagged item.")
        return 1
    else:
        print("=" * 70)
        print("\nNo real issues detected — only informational items (unused imports, etc.).")
        print("=" * 70)
        return 0


if __name__ == "__main__":
    sys.exit(main())
