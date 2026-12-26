#!/usr/bin/env python3
"""TH07.5 engine bundling contracts (Issue #22).

Bug class: a launchable game tile whose native engine was never compiled.
v1.3.0 shipped TH07.5 behind th075_engine.cmake's `EXISTS src/th075.cpp`
gate against Goan114/th075 - a repository that returns 404 - so every build
fell through to th075_stub.cpp. The reporter imported real game data (the
launch validation passed), pressed Play, and got "the engine is not bundled"
plus a report that looked in games/th07.5 while import writes games/th075.

What this pins, reading the real files:

1. The fetch pipeline vendors saekaze/th075-switch (the port commit 19be378
   names) at a pinned SHA, gitignores it, and both workflows cache it - a
   cache hit that skips the fetch must not silently rebuild the stub.
2. th075_engine.cmake gates on the saekaze layout, stages the launcher's
   shim, excludes upstream's main.cpp (a second SDL_main would fail the
   link), applies the Android locate_data/fullscreen patches, and links the
   shared SDL2 + FreeType targets.
3. Every th075_engine_* symbol th075_android_main.cpp drives is implemented
   by th075_engine_shim.cpp and vice versa (link-time contract).
4. The launch report uses the storage slug (games/th075), not the title
   lowercased (games/th07.5), on both failure paths.
5. Render density follows the Issue #23 rule: 2x only for an explicit
   Performance choice; an unknown GPU mode defaults to 1x.

These are source-contract checks, not a device test; the CI Android build
and a real TH07.5 launch on hardware remain the verification.
Run with: python3 -m unittest -v scripts/test_th075_engine_contract.py
"""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "android" / "app" / "src" / "main"
CPP = MAIN / "cpp"
JAVA = MAIN / "java" / "org" / "touhou" / "android"
FETCH = ROOT / "scripts" / "fetch-eagler-upstream.sh"
GITIGNORE = ROOT / ".gitignore"
CMAKE = CPP / "th075_engine.cmake"
ANDROID_MAIN = CPP / "th075_android_main.cpp"
SHIM = CPP / "th075_engine_shim.cpp"
STUB = CPP / "th075_stub.cpp"
ACTIVITY = JAVA / "Th075GameActivity.kt"
MAIN_ACTIVITY = JAVA / "MainActivity.kt"
LAUNCH_CONFIG = JAVA / "Th075InstallValidation.kt"
CREDITS = JAVA / "CreditsCatalog.kt"


# --- A small CMake argument tokenizer -------------------------------------
# Enough of cmake-language to prove a *_patch_replace call still says what it
# looks like it says: quoted arguments with \\ \" \n \t escapes, bracket
# arguments [[...]] / [=[...]=] taken literally, unquoted tokens, and
# parentheses that only count outside quotes and brackets. The bug this
# guards (Issue #22 CI follow-up): a double backslash before a quote ends
# the quoted argument early and shifts VAR/MATCH/REPLACEMENT/LABEL, so the
# "anchor" cmake searches for is not the string the file appears to contain.

_BRACKET_OPEN = re.compile(r"\[(=*)\[")


def _cmake_call_body(text: str, pos: int) -> tuple:
    """Text between the '(' before *pos* and its matching ')', plus the end."""
    depth = 1
    i = pos
    n = len(text)
    while i < n:
        c = text[i]
        if c == '"':
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        m = _BRACKET_OPEN.match(text, i)
        if m:
            close = "]" + m.group(1) + "]"
            i = text.index(close, i) + len(close)
            continue
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return text[pos:i], i + 1
        i += 1
    raise ValueError("unterminated cmake call")


def _cmake_split_args(body: str) -> list:
    """Split a call body into its cmake arguments, honouring escapes."""
    args = []
    i = 0
    n = len(body)
    while i < n:
        c = body[i]
        if c.isspace():
            i += 1
            continue
        if c == '"':
            i += 1
            out = []
            closed = False
            while i < n:
                if body[i] == "\\" and i + 1 < n:
                    nxt = body[i + 1]
                    out.append(
                        {"n": "\n", "t": "\t", "\\": "\\", '"': '"'}.get(
                            nxt, "\\" + nxt
                        )
                    )
                    i += 2
                elif body[i] == '"':
                    i += 1
                    closed = True
                    break
                else:
                    out.append(body[i])
                    i += 1
            if not closed:
                raise ValueError("unterminated quoted argument")
            args.append("".join(out))
            continue
        m = _BRACKET_OPEN.match(body, i)
        if m:
            close = "]" + m.group(1) + "]"
            j = body.index(close, i)
            args.append(body[i + len(m.group(0)):j])
            i = j + len(close)
            continue
        j = i
        while j < n and not body[j].isspace():
            j += 1
        args.append(body[i:j])
        i = j
    return args


class Th075FetchPipelineTest(unittest.TestCase):
    """The engine has to actually arrive, pinned, on every CI machine."""

    def test_fetch_script_pins_saekaze_th075(self):
        text = FETCH.read_text()
        self.assertIn('TH075_URL="https://github.com/saekaze/th075-switch.git"',
                      text)
        self.assertRegex(text, r'PINNED_TH075_SHA="[0-9a-f]{40}"')
        self.assertIn(
            'fetch_repo "th075-upstream" "${TH075_URL}" "${PINNED_TH075_SHA}" '
            '"src/main.cpp"', text,
            "sentinel must be a file only the real engine tree has")

    def test_th075_upstream_is_gitignored(self):
        self.assertIn("android/app/src/main/cpp/th075-upstream/",
                      GITIGNORE.read_text(),
                      "fetched trees follow the eagler-upstream convention: "
                      "script-owned, never committed")

    def test_the_release_workflow_caches_th075_upstream(self):
        # multi-abi.yml and the debug workflow are retired; the release
        # workflow is the only build path and must cache the same paths.
        for name in ("android-release.yml",):
            text = (ROOT / ".github" / "workflows" / name).read_text()
            self.assertIn("android/app/src/main/cpp/th075-upstream", text,
                          f"{name}: without the cache path a cache hit skips "
                          "the fetch script and the build silently produces "
                          "the stub")


class Th075CMakeContractTest(unittest.TestCase):
    """th075_engine.cmake must build the real engine, not fall through."""

    def test_gate_matches_the_vendored_layout(self):
        text = CMAKE.read_text()
        self.assertIn('EXISTS "${TH075_UPSTREAM_DIR}/src/Application.cpp"',
                      text)
        self.assertIn('EXISTS "${TH075_UPSTREAM_DIR}/game/BattleLoading.hpp"',
                      text)
        self.assertNotIn('src/th075.cpp', text,
                         "the Goan114 layout gate could never be satisfied "
                         "by saekaze/th075-switch")
        self.assertIn("saekaze/th075-switch", text)
        self.assertNotIn("Goan114/th075 engine source", text,
                         "the header must describe the engine that exists")

    def test_real_branch_excludes_upstreams_main(self):
        text = CMAKE.read_text()
        self.assertIn('file(REMOVE "${TH075_STAGE_DIR}/src/main.cpp")', text,
                      "upstream main() becomes SDL_main after SDL2's macro "
                      "and would collide with th075_android_main.cpp")

    def test_shim_and_android_main_are_staged(self):
        text = CMAKE.read_text()
        self.assertIn('th075_engine_shim.cpp" DESTINATION', text)
        self.assertIn('th075_android_main.cpp" DESTINATION', text)

    def test_android_patches_are_present(self):
        text = CMAKE.read_text()
        # locate_data must learn the launcher's data/save roots...
        self.assertIn('TH075_DATA_DIR', text)
        self.assertIn('TH075_SAVE_DIR', text)
        # ...and the renderer's window must go fullscreen on Android.
        self.assertIn("#if defined(__SWITCH__) || defined(__ANDROID__)", text)

    def test_every_patch_call_parses_to_exactly_four_arguments(self):
        # A backslash ladder in a quoted anchor silently shifts
        # th075_patch_replace's arguments: CI's Android configure died with
        # "patch anchor not found (#include \\)" because MATCH/LABEL were not
        # what the file looked like they said. Whatever argument form a call
        # uses (bracket [[...]] or quoted), it must still tokenize to
        # VAR MATCH REPLACEMENT LABEL -- this is the check that would have
        # caught that failure in the 7-second verify job instead of the
        # 4-minute release build.
        for name in ("th075_engine.cmake", "th19_engine.cmake", "th20_engine.cmake"):
            path = CPP / name
            text = path.read_text()
            for m in re.finditer(r"th\d+_patch_replace\(", text):
                line = text.count("\n", 0, m.start()) + 1
                body, _ = _cmake_call_body(text, m.end())
                args = _cmake_split_args(body)
                with self.subTest(engine=name, line=line):
                    self.assertEqual(
                        len(args), 4,
                        f"{name}:{line} must pass exactly VAR MATCH REPLACEMENT "
                        f"LABEL; got {len(args)} arguments -- an argument "
                        f"shifted by escaping means the anchor is not the "
                        f"string the file appears to contain",
                    )
                    var, match, replacement, label = args
                    self.assertRegex(var, r"^TH[A-Z0-9_]+$")
                    self.assertTrue(match.strip(), "empty anchor matches everything")
                    self.assertNotEqual(
                        match, replacement,
                        f"{name}:{line} replacement equals the anchor",
                    )
                    self.assertNotIn(
                        "\\", label,
                        f"{name}:{line} label contains a backslash: the "
                        f"quoted arguments did not parse as written",
                    )
                    self.assertNotIn('"', label)

    def test_th075_patch_anchors_are_bracket_arguments(self):
        # The literal form: [[...]] needs no escaping at all, so a quote or
        # newline in the C++ cannot shift the call's arguments. All five
        # TH07.5 anchors are written this way and must stay that way (the
        # fifth is the non-blocking-swap patch in Renderer.cpp).
        text = CMAKE.read_text()
        calls = re.findall(r"th075_patch_replace\(.*?\n    \)", text, re.S)
        self.assertEqual(len(calls), 5, "the five Android patches")
        for call in calls:
            args = _cmake_split_args(call[len("th075_patch_replace("):-1])
            self.assertEqual(len(args), 4)
            self.assertTrue(args[1].startswith(("#", " ", "SDL_GL_SetSwapInterval")),
                            f"anchor should be bracketed literal text, got {args[1]!r}")
        # and the ladder this replaced is gone for good
        self.assertNotIn('\\\\\\"', text.replace("[=[", "").replace("]]", ""),
                         "a double backslash before a quote is the ladder "
                         "that broke the CI configure")

    def test_links_the_shared_sdl_and_freetype_targets(self):
        text = CMAKE.read_text()
        self.assertIn("SDL2::SDL2", text)
        self.assertIn("Freetype::Freetype", text,
                      "FontDevice.cpp includes <ft2build.h>; every "
                      "font-using engine links the shared target")
        self.assertIn('if(NOT TARGET Freetype::Freetype)', text)

    def test_determinism_flags_match_upstream(self):
        # Replay/RNG bit-exactness contract from upstream's CMakeLists.
        text = CMAKE.read_text()
        for flag in ("-ffp-contract=off", "-fno-strict-aliasing",
                     "-fsigned-char", "-fno-exceptions", "-fno-rtti",
                     "TH_NATIVE_PLATFORM=1", "TH075_DEVELOPMENT_HARNESS=0"):
            self.assertIn(flag, text, flag)

    def test_cp932_table_is_generated(self):
        text = CMAKE.read_text()
        self.assertIn("gen_cp932.py", text)
        self.assertIn("cp932_table.inc", text)


class Th075HostInterfaceParityTest(unittest.TestCase):
    """android_main drives a C API; the shim must implement exactly it."""

    @classmethod
    def setUpClass(cls):
        # Strip comments so the documented prototype block and file header
        # do not count as references the shim has to define twice.
        def code(path):
            text = path.read_text()
            text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
            return re.sub(r"//.*?$", "", text, flags=re.M)
        cls.main_src = code(ANDROID_MAIN)
        cls.shim_src = SHIM.read_text()
        cls.referenced = set(
            re.findall(r"\bth075_engine_[a-z_]+\b", cls.main_src))
        cls.defined = set(
            re.findall(r"^(?:void|bool|int|const char\*)\s+"
                       r"(th075_engine_[a-z_]+)\s*\(",
                       cls.shim_src, flags=re.M))

    def test_every_referenced_symbol_is_implemented(self):
        missing = sorted(self.referenced - self.defined)
        self.assertEqual(missing, [],
                         "th075_android_main.cpp would fail to link: "
                         f"{missing}")

    def test_shim_has_no_dead_entry_points(self):
        extra = sorted(self.defined - self.referenced)
        self.assertEqual(extra, [],
                         f"shim exports nothing that drives them: {extra}")

    def test_android_main_no_longer_creates_the_window(self):
        # Renderer::initialize owns SDL video (as upstream main() relies on);
        # a second SDL_CreateWindow would fight the engine's fullscreen one.
        self.assertNotIn("SDL_CreateWindow", self.main_src)
        self.assertNotIn("SDL_GL_CreateContext", self.main_src)
        self.assertNotIn("TH075_RENDER_DENSITY", self.main_src,
                         "no reader exists - the density travels through "
                         "th075_engine_init")

    def test_stub_still_answers_when_sources_are_absent(self):
        stub = STUB.read_text()
        self.assertIn("engineBundled", stub)
        self.assertIn("return JNI_FALSE", stub)
        self.assertIn("saekaze/th075-switch", stub,
                      "the stub's guidance must name a repository that "
                      "exists (the Goan114 message was 19be378's subject)")


class Th075LaunchReportSlugTest(unittest.TestCase):
    """Report paths must match where import actually writes (Issue #22)."""

    def test_launch_config_exposes_one_slug(self):
        text = LAUNCH_CONFIG.read_text()
        self.assertIn('const val SLUG = "th075"', text)
        self.assertIn('const val DATA_RELATIVE_DIR = "games/$SLUG"', text)
        self.assertIn('const val SAVE_RELATIVE_DIR = "saves/$SLUG"', text)

    def test_publish_launch_report_takes_an_explicit_slug(self):
        text = MAIN_ACTIVITY.read_text()
        self.assertIn("slug: String? = null", text)
        self.assertIn("val dirSlug = slug ?: title.lowercase()", text)
        # The only title-derived directory build left is the fallback inside
        # publishLaunchReport; no other games/<title> or saves/<title> path
        # builders exist anywhere in MainActivity.
        code = "\n".join(line for line in text.splitlines()
                         if not line.strip().startswith("//"))
        self.assertEqual(code.count("title.lowercase()"), 1)
        self.assertNotRegex(code, r'"(games|saves)/\$\{title')

    def test_both_th075_failure_paths_pass_the_slug(self):
        main_text = MAIN_ACTIVITY.read_text()
        self.assertIn("slug = Th075LaunchConfig.SLUG", main_text,
                      "the in-activity validation rejection")
        self.assertIn("EXTRA_LAUNCH_FAILURE_SLUG", main_text,
                      "the activity-to-launcher failure intent")
        activity_text = ACTIVITY.read_text()
        self.assertEqual(
            activity_text.count(
                ".putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_SLUG, "
                "Th075LaunchConfig.SLUG)"),
            2, "reportLaunchFailure and the onDestroy crash path both carry "
               "the slug")


class Th075RenderDensityContractTest(unittest.TestCase):
    """Issue #23's rule applied to TH07.5 as well."""

    def test_density_requires_an_explicit_performance_choice(self):
        text = ACTIVITY.read_text()
        self.assertIn("prefs.contains(TouchPreferences.GPU_MODE)", text,
                      "the default GPU mode is Performance; reading it "
                      "alone forced 2x on untouched installs")
        self.assertIn("else 1", text)

    def test_unknown_gpu_mode_defaults_to_1x(self):
        text = ANDROID_MAIN.read_text()
        match = re.search(
            r"int render_density_for_gpu_mode\(int mode\) \{(.*?)\n\}",
            text, re.S)
        self.assertIsNotNone(match)
        body = match.group(1)
        self.assertIn("default: return 1;", body,
                      "an unrecognized mode must never pick the expensive "
                      "path on a Mali device")

    def test_density_reaches_the_engine_through_one_path(self):
        # TH07.5 has no nativeSetRenderDensity: the Java side only sends the
        # GPU mode, and SDL_main turns it into the scale passed to
        # th075_engine_init (GraphicsDevice accepts 1 or 2 only).
        text = ANDROID_MAIN.read_text()
        self.assertIn("g_gpu_mode.store(static_cast<int>(mode)", text)
        self.assertIn("render_density_for_gpu_mode(", text)
        self.assertIn("th075_engine_init(argc_local, argv_local, render_density)",
                      text)


class Th075Sdl2DialectTest(unittest.TestCase):
    """th075 links SDL2::SDL2, so its entry point must speak SDL2.

    CI run #77 died in the C++ compile after configure passed: the android
    main had been written with SDL3 names (SDL_GetTicksNS,
    SDL_EVENT_WILL_ENTER_BACKGROUND), which SDL2's headers do not define.
    Th19 is this repo's SDL3 engine and th20 the SDL2 one; TH07.5 follows
    saekaze's upstream CMakeLists (links SDL2, #include <SDL.h>).
    """

    def test_android_main_uses_only_sdl2_names(self):
        text = ANDROID_MAIN.read_text()
        # Comments may mention the SDL3 spelling when explaining the mapping;
        # the code must not use it.
        code = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        code = re.sub(r"//[^\n]*", "", code)
        self.assertNotIn("SDL_GetTicksNS", code,
                         "SDL_GetTicksNS is SDL3; SDL2 provides SDL_GetTicks64")
        self.assertNotIn("SDL_EVENT_", code,
                         "SDL_EVENT_* is SDL3; SDL2 lifecycle events are SDL_APP_*")
        self.assertIn("SDL_GetTicks64(", code)
        self.assertIn("SDL_APP_WILLENTERBACKGROUND", code)

    def test_engine_links_the_sdl2_target(self):
        text = CMAKE.read_text()
        self.assertIn("SDL2::SDL2", text)
        self.assertNotIn("SDL3::SDL3", text,
                         "TH07.5 is an SDL2 port; SDL3 would break the include "
                         "and event-name contracts above")


class Th075CreditsTest(unittest.TestCase):
    def test_credits_name_the_vendored_engine(self):
        text = CREDITS.read_text()
        self.assertIn("saekaze/th075-switch", text)
        self.assertIn("CC0-1.0", text)
        self.assertNotIn("Goan114/th075", text,
                         "the removed entry named a repository that 404s")


if __name__ == "__main__":
    unittest.main()
