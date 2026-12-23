#!/usr/bin/env python3
"""TH09.5 (Shoot the Bullet) engine bundling contracts.

Bug class this guards: a launchable game tile whose native engine was never
compiled, or a port that silently drifts back to desktop-OpenGL idioms the
Android backend cannot link. TH09.5 ships as an exact source reconstruction
(N0zoM1z0/th095 @0dac44c) on top of the N0zoM1z0/th08 compatibility backend
@55e4aad, staged and patched by th095_engine.cmake into a GLES2 build.

What this pins, reading the real files:

1. The fetch pipeline pins both upstream repositories at fixed SHAs, and the
   gitignore keeps them out of the tree (a cache hit that skips the fetch must
   not silently rebuild the stub).
2. th095_engine.cmake's patches keep their exact anchors: the C_ASSERT layout
   oracle, the `? 1 : -1]` transform, the uintptr_t rebase, the fontconfig and
   execinfo guards, the TH095_DATA_DIR path shim, the FromAngleMagnitude C
   fallback, and the audio-device lifecycle accessor.
3. The GLES port in th095-port/d3d8_compat_gles.cpp contains no legacy-GL
   calls the NDK cannot provide and serves the present path through
   Th095DrawScreenQuad.
4. Kotlin <-> C++ JNI contract: every `external fun` on Th095Native has its
   `Java_org_touhou_android_Th095Native_*` counterpart in the engine TU (and
   the stub answers engineBundled so a no-engine build reports instead of
   crashing).
5. The launch path uses the storage slug games/th095 (not title.lowercase()
   games/th09.5), validation and the registry both require th095.dat +
   thbgm.dat, and the import plan refuses folders without either by name.
6. Input semantics: the backend maps DIK_Z to TH_BUTTON_PHOTO (the camera
   charge/release button), and the touch board sends SDL keys, translating the
   analog stick to the DPAD the Controller reads.
7. No game data is present in the repository; license notices for both MIT
   upstreams exist in THIRD_PARTY_LICENSES.

These are source-contract checks, not a device test; the CI Android build
(both ABIs) and a real TH09.5 launch on hardware remain the verification.
Run with: python3 -m unittest -v scripts/test_th095_engine_contract.py
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "android" / "app" / "src" / "main"
CPP = MAIN / "cpp"
JAVA = MAIN / "java" / "org" / "touhou" / "android"
RES = MAIN / "res"
FETCH = ROOT / "scripts" / "fetch-eagler-upstream.sh"
GITIGNORE = ROOT / ".gitignore"
CMAKE = CPP / "th095_engine.cmake"
PORT_H = CPP / "th095_android_port.hpp"
ANDROID_MAIN = CPP / "th095_android_main.cpp"
STUB = CPP / "th095_stub.cpp"
GLES_PORT = CPP / "th095-port" / "d3d8_compat_gles.cpp"
ACTIVITY = JAVA / "Th095GameActivity.kt"
NATIVE_KT = JAVA / "Th095Native.kt"
VALIDATION = JAVA / "Th095InstallValidation.kt"
TOUCH_BOARD = JAVA / "Th095TouchBoard.kt"
MAIN_ACTIVITY = JAVA / "MainActivity.kt"
MANIFEST = MAIN / "AndroidManifest.xml"
LICENSES = ROOT / "THIRD_PARTY_LICENSES"

TH095_SHA = "0dac44c22294bc30015d9f330937afe1d2d9806b"
TH08_SHA = "55e4aad7cb7d5707f40df86df97530ab5b3830a0"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


class FetchPipelineTest(unittest.TestCase):
    """Pins: fetch-eagler-upstream.sh vendors both upstreams at fixed SHAs."""

    def test_th095_and_th08_are_pinned(self) -> None:
        text = read(FETCH)
        self.assertIn(f'PINNED_TH095_SHA="{TH095_SHA}"', text)
        self.assertIn('TH095_URL="https://github.com/N0zoM1z0/th095.git"', text)
        self.assertIn(f'PINNED_TH08_SHA="{TH08_SHA}"', text)
        self.assertIn('TH08_URL="https://github.com/N0zoM1z0/th08.git"', text)

    def test_both_repositories_are_fetched_sparse(self) -> None:
        text = read(FETCH)
        self.assertIn('fetch_sparse_repo "th095-upstream" "${TH095_URL}" "${PINNED_TH095_SHA}"', text)
        self.assertIn('fetch_sparse_repo "th08-upstream" "${TH08_URL}" "${PINNED_TH08_SHA}"', text)

    def test_the_release_workflow_caches_the_upstreams(self) -> None:
        # A cache hit that skips the fetch must still have the trees: without
        # the cache paths the hit restores nothing and the build would fall
        # back to the stub (the TH07.5 bug class). The multi-abi workflow is
        # retired; the release workflow is the only build path.
        for name in ("android-release.yml",):
            text = read(ROOT / ".github" / "workflows" / name)
            for path in ("android/app/src/main/cpp/th095-upstream",
                         "android/app/src/main/cpp/th08-upstream"):
                self.assertIn(path, text,
                              f"{name}: without the cache path a cache hit skips "
                              "the fetch and libth095.so becomes the stub")

    def test_upstreams_are_gitignored(self) -> None:
        text = read(GITIGNORE)
        self.assertIn("android/app/src/main/cpp/th095-upstream/", text)
        self.assertIn("android/app/src/main/cpp/th08-upstream/", text)

    def test_upstream_license_is_mit(self) -> None:
        # th095-upstream/ is gitignored and fetched by a later CI step, so the
        # verify job's checkout does not have it (same constraint the TH07.5
        # contract works under). When the tree is present the real LICENSE is
        # read; when it is not, the tracked notice file — a copy of this text —
        # is what CatalogAndLicenseTest asserts unconditionally.
        tree_license = CPP / "th095-upstream" / "LICENSE"
        if not tree_license.is_file():
            self.skipTest("th095-upstream not fetched in this job; the tracked "
                          "notice file is asserted in CatalogAndLicenseTest")
        license_text = read(tree_license)
        self.assertIn("MIT License", license_text)
        self.assertIn("Copyright (c) 2026 N0zoM1z0", license_text)


class EngineCMakeTest(unittest.TestCase):
    """The staging/patch file keeps its anchors verbatim."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.text = read(CMAKE)

    def test_shared_sdl_targets_are_required(self) -> None:
        self.assertIn('message(FATAL_ERROR "SDL2_image::SDL2_image target must be defined before including th095_engine.cmake")', self.text)
        self.assertIn('message(FATAL_ERROR "SDL2_ttf::SDL2_ttf target must be defined before including th095_engine.cmake")', self.text)

    def test_force_include_puts_port_header_first(self) -> None:
        port = self.text.index("th095_android_port.hpp")
        compat = self.text.index("linux_compat.hpp")
        apis = self.text.index("th095-apis.hpp")
        self.assertLess(port, compat)
        self.assertLess(compat, apis)

    def test_c_assert_oracle_patch(self) -> None:
        # Quoted, not bracket: a bracket argument cannot end in ']'.
        self.assertIn('        "#define C_ASSERT(e) typedef char __C_ASSERT__[(e) ? 1 : -1]"', self.text)
        self.assertIn("[[#if defined(__ANDROID__) || !defined(__i386__)", self.text)
        self.assertIn("#define C_ASSERT(e) typedef char __C_ASSERT__[1]", self.text)

    def test_layout_oracle_transform(self) -> None:
        # Regex REPLACE: the oracle is sometimes written across lines
        # ("? 1\n : -1];") and those sites must relax too — the single-line
        # string(REPLACE) missed four in FrontEndController.hpp, whose array
        # sizes stayed -1 once pointers were 8 bytes (caught by the host sweep).
        self.assertIn('string(REGEX REPLACE "\\\\? 1[ \\t\\r\\n]*:[ \\t\\r\\n]*-1\\\\];"', self.text)
        self.assertIn("? 1 : -1 || TH095_LAYOUT_RELAXED ? 1 : -1];", self.text)
        self.assertIn("TH095_LAYOUT_RELAXED", read(PORT_H))

    def test_uintptr_rebase_for_enemy_subroutines(self) -> None:
        self.assertIn("loadedSubroutineLocations", self.text)

    def test_fontconfig_guard(self) -> None:
        self.assertIn("TH08_FONT", self.text)
        self.assertIn("__ANDROID__", self.text)

    def test_execinfo_guard(self) -> None:
        self.assertIn("execinfo", self.text)

    def test_data_dir_shim(self) -> None:
        self.assertIn('const char *dataDir = getenv("TH095_DATA_DIR");', self.text)

    def test_from_angle_magnitude_fallback(self) -> None:
        self.assertIn("void Float3::FromAngleMagnitude(f32 angle, f32 magnitude)", self.text)
        self.assertIn('"AnmManager.cpp FromAngleMagnitude"', self.text)
        # The C fallback needs libm's cos/sin; AnmManager.cpp includes no math.h.
        self.assertIn("math.h", self.text)

    def test_force_includes_survive_cmake_dedup(self) -> None:
        # CMake collapses repeated identical compile-option items: three bare
        # "-include" tokens became one, and the two orphaned header paths were
        # parsed as input files (CI debug run #3). SHELL:-include items are
        # distinct strings and pass through verbatim.
        self.assertEqual(3, self.text.count('"SHELL:-include '),
                         "all three force-includes must use SHELL:-include")
        self.assertNotIn(
            "        -include\n", self.text,
            "a bare -include item will be de-duplicated against its siblings",
        )

    def test_upload_patch_drops_ullong_max(self) -> None:
        # NDK clang19/C++98: bionic <limits.h> does not expose ULLONG_MAX
        # (CI debug run #4). The staged file must be rewritten to the
        # portable all-ones form of the local Wide typedef.
        self.assertIn(
            "numerator <= ((Wide)-1-denominator/2)/max", self.text,
            "upload.cpp ULLONG_MAX patch replacement missing",
        )
        self.assertIn(
            '${TH095_STAGE_DIR}/platform/upload.cpp', self.text,
            "upload.cpp patch target missing",
        )

    def test_iconv_replaced_by_cp932_converter(self) -> None:
        # bionic ships no iconv at all (CI debug run #5: "use of undeclared
        # identifier 'iconv_open'"). The staged backend must swap the
        # include and the whole iconv body for the port's converter, and
        # the converter itself must be staged and compiled.
        self.assertIn(
            '#include "cp932_utf8.hpp"', self.text,
            "iconv include swap missing",
        )
        self.assertIn("return Cp932ToUtf8(text, length);", self.text,
                      "iconv body swap missing")
        self.assertIn("th095-port/cp932_utf8.cpp", self.text,
                      "converter not staged from th095-port")
        self.assertIn("${TH095_STAGE_DIR}/backend/cp932_utf8.cpp", self.text,
                      "converter not part of the th095 target")
        for name in ("cp932_utf8.hpp", "cp932_utf8.cpp", "cp932_table.inc"):
            self.assertTrue(
                (Path(__file__).resolve().parent.parent
                 / "android/app/src/main/cpp/th095-port" / name).is_file(),
                f"th095-port/{name} missing from the repo",
            )

    def test_glob_replaced_for_api26(self) -> None:
        # bionic declares glob()/globfree() only for API 28
        # (__BIONIC_AVAILABILITY_GUARD(28)); the app targets API 26, so the
        # FindFirstFileA walk must go through opendir/readdir/fnmatch
        # (dry run 50836549459: "use of undeclared identifier 'glob'").
        self.assertIn("#include <fnmatch.h>", self.text,
                      "fnmatch include swap missing")
        self.assertIn("CollectFindMatches", self.text,
                      "FindFirstFileA glob replacement missing")
        # The old call survives only as the patch anchor (th095_patch_replace
        # FATALs at configure if it is absent); that the staged file ends up
        # with no glob() at all is enforced by the CI compile itself.

    def test_catalog_size_assertion_tracks_the_catalog(self) -> None:
        # The Android unit tests only run in the release job, so when th095
        # became the 17th TitleCatalog entry the LauncherUiLogicTest size
        # assertion stayed at 16 and survived until a dry run finally reached
        # testReleaseUnitTest (run 50850363178). Pin the two together so the
        # drift is visible from the local suite. TH18's removal brought the
        # catalog back to 16 (see docs/maintenance/TH18_REMOVAL.md).
        catalog = read(JAVA / "LauncherTheme.kt")
        entries = len(re.findall(r'^\s+id = "th', catalog, flags=re.M))
        self.assertGreaterEqual(entries, 16, "the th095 entry must stay catalogued")
        # TH09.5 is hidden from the selection screen for now (its engine
        # freezes on device): the entry stays catalogued but hiddenIds
        # filters it out of TitleCatalog.all, so the unit test asserts the
        # visible count, not the raw entry count.
        hidden = re.search(r"private val hiddenIds = setOf\(([^)]*)\)", catalog)
        hidden_count = hidden.group(1).count('"th') if hidden else 0
        logic_test = read(ROOT / "android/app/src/test/java/org/touhou/android"
                                "/LauncherUiLogicTest.kt")
        m = re.search(r"assertEquals\((\d+), TitleCatalog\.all\.size\)", logic_test)
        self.assertIsNotNone(m, "LauncherUiLogicTest must assert the catalog size")
        self.assertEqual(entries - hidden_count, int(m.group(1)),
                         "TitleCatalog grew/shrank without the unit test following")

    def test_global_hpp_gets_stdlib(self) -> None:
        # Global.hpp calls malloc/free with no include; libstdc++ hides that,
        # the NDK's libc++ does not (undeclared malloc across 19 TUs).
        self.assertIn('"Global.hpp stdlib include"', self.text)
        self.assertIn('#pragma once\\n\\n#include <stdlib.h>', self.text)
        self.assertIn('extern "C" Uint32 th095_android_audio_device(void) { return g_audioDevice; }', self.text)

    def test_gles_port_is_staged(self) -> None:
        self.assertIn('configure_file("${CMAKE_CURRENT_SOURCE_DIR}/th095-port/d3d8_compat_gles.cpp"', self.text)
        self.assertIn("file(REMOVE", self.text)

    def test_no_x86_only_flags(self) -> None:
        self.assertNotIn("-fasm-blocks", self.text)
        self.assertNotIn("-m32", self.text)

    def test_cxx98_for_game_translation_units(self) -> None:
        self.assertIn("CXX_STANDARD 98", self.text)

    def test_wraps_for_windows_path_and_file_apis(self) -> None:
        self.assertIn("-Wl,--wrap=GetModuleFileNameA", self.text)
        self.assertIn("-Wl,--wrap=CreateFileA", self.text)

    def test_links_sdl_image_and_ttf(self) -> None:
        self.assertIn("SDL2_image::SDL2_image", self.text)
        self.assertIn("SDL2_ttf::SDL2_ttf", self.text)

    def test_stub_branch_when_upstreams_absent(self) -> None:
        self.assertIn('add_library(th095 SHARED "${CMAKE_CURRENT_SOURCE_DIR}/th095_stub.cpp")', self.text)

    def test_engine_is_included_by_the_android_build(self) -> None:
        # Without this line the target never exists and no APK ships
        # libth095.so (the TH07.5 "engine never compiled" bug class).
        text = read(CPP / "CMakeLists.txt")
        self.assertIn("include(${CMAKE_CURRENT_SOURCE_DIR}/th095_engine.cmake)", text)
        self.assertLess(
            text.index("th06_engine.cmake"),
            text.index("th095_engine.cmake"),
            "SDL2 targets come from th06_engine.cmake and must be defined first",
        )

    def test_backend_include_of_th08_modern_tree(self) -> None:
        # linux_runtime.cpp includes "modern/windows_runtime.hpp" from the
        # pinned TH08 backend tree, not from the stage.
        self.assertIn('"${CMAKE_CURRENT_SOURCE_DIR}/th08-upstream/src"', self.text)

    def test_fms_extensions_for_controller(self) -> None:
        # Controller.cpp uses __if_exists/__assume; NDK clang needs the flag
        # (upstream's game lane passes -fms-extensions too).
        self.assertIn("-fms-extensions", self.text)
        self.assertNotIn("-fasm-blocks", self.text)

    def test_android_main_is_the_sdl_entry(self) -> None:
        self.assertIn("th095_android_main.cpp", self.text)


class GlesPortTest(unittest.TestCase):
    """The staged d3d8 backend must be GLES2, not desktop GL."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.text = read(GLES_PORT)

    def test_uses_gles2_headers(self) -> None:
        self.assertIn("#include <GLES2/gl2.h>", self.text)
        self.assertNotIn("#include <GL/gl.h>", self.text)

    def test_present_path_serves_draw_screen_quad(self) -> None:
        self.assertIn("Th095DrawScreenQuad", self.text)

    def test_no_legacy_gl_calls(self) -> None:
        forbidden = [
            "glBegin(", "glEnd(", "glPushAttrib", "glPopAttrib",
            "glTexEnvi", "glLightfv", "glClearDepth(",
            "glReadBuffer(", "glLineWidth(", "glDrawBuffer(",
        ]
        for call in forbidden:
            self.assertNotIn(call, self.text, f"legacy GL call {call} in GLES port")
        self.assertNotIn("GL_LIGHTING", self.text)
        self.assertNotIn("GL_FOG ", self.text)
        # GL_CLAMP survives only as GL_CLAMP_TO_EDGE.
        self.assertIsNone(re.search(r"\bGL_CLAMP\b(?!_TO_EDGE)", self.text))
        # ES3-only enums do not exist in the NDK's GLES2/gl2.h (CI run #81).
        self.assertNotIn("GL_DEPTH_COMPONENT24", self.text)
        self.assertIn("GL_DEPTH_COMPONENT16", self.text)

    def test_alpha_test_becomes_shader_discard(self) -> None:
        self.assertIn("discard", self.text)


class JniWiringTest(unittest.TestCase):
    """Kotlin external funs and the C++ exports are the same names."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.kotlin = read(NATIVE_KT)
        cls.engine = read(ANDROID_MAIN)
        cls.stub = read(STUB)
        cls.externals = re.findall(r"external fun (\w+)\(", cls.kotlin)

    def test_every_external_has_an_engine_symbol(self) -> None:
        self.assertGreaterEqual(len(self.externals), 6)
        for name in self.externals:
            self.assertIn(f"Java_org_touhou_android_Th095Native_{name}", self.engine, name)

    def test_stub_answers_engine_bundled(self) -> None:
        self.assertIn("Java_org_touhou_android_Th095Native_engineBundled", self.stub)
        self.assertIn("JNI_OnLoad", self.stub)
        # The stub is the no-engine build: it must answer false, not crash.
        self.assertRegex(self.stub, r"engineBundled\(JNIEnv \*, jobject\)\s*\{\s*return JNI_FALSE;")

    WINMAIN_PATTERN = r"int WINAPI WinMain\(HINSTANCE \w+, HINSTANCE \w+, LPTSTR \w+, int \w+\)"

    def test_android_main_winmain_signature(self) -> None:
        # Tracked file: always asserted. The engine TU must agree, which the
        # next test checks against the fetched upstream tree.
        self.assertRegex(self.engine, self.WINMAIN_PATTERN)

    def test_upstream_winmain_signature(self) -> None:
        upstream = CPP / "th095-upstream" / "src" / "Main.cpp"
        if not upstream.is_file():
            self.skipTest("th095-upstream not fetched in this job")
        self.assertRegex(read(upstream), self.WINMAIN_PATTERN)

    def test_sdl_main_preflights_required_files(self) -> None:
        for name in ("th095.dat", "thbgm.dat"):
            self.assertIn(name, self.engine)
        self.assertIn("TH095_DATA_DIR", self.engine)
        self.assertIn("TH08_FONT", self.engine)
        self.assertIn("chdir", self.engine)

    def test_activity_installs_the_font_before_the_engine_starts(self) -> None:
        # Regression guard (launch-crash investigation): every other title's
        # activity installs its font in onCreate; TH09.5's did not, so the
        # backend found no TH08_FONT target and drew no text. The activity
        # must install into games/th095 before SDL starts the engine.
        activity = read(ACTIVITY)
        self.assertIn('FontStore.installInto("th095"', activity)
        self.assertIn("BundledFont.TH095_NAME", activity)

    def test_native_crash_reporter_is_armed(self) -> None:
        # The staged backend's signal handler writes modern-crash.txt, but
        # nothing called InstallCrashReporter in the Android build, so a
        # fatal signal in the engine left no trace. SDL_main must arm it,
        # and the launch stage must be readable from Kotlin for diagnostics.
        self.assertIn("InstallCrashReporter", self.engine)
        self.assertIn("lastLaunchStage", self.engine)
        self.assertIn("lastLaunchStage", read(ACTIVITY))
        self.assertIn("lastLaunchStage", read(CPP / "th095_stub.cpp"))

    def test_launch_stage_trail_survives_process_death(self) -> None:
        # A signal death cannot run Kotlin: the launch stage must already
        # be on disk. The host mirrors stages into modern-stage.txt
        # (deduped, flushed once the data dir lands), WinMain's startup
        # steps are patched to report theirs, and prepare() marks its
        # checkpoints before SDL starts. The watchdog reads the trail
        # (CrashDiagnostics) instead of the marker's frozen stage.
        self.assertIn("modern-stage.txt", self.engine)
        self.assertIn("th095_android_set_launch_stage", self.engine)
        self.assertIn("th095_android_set_launch_stage", read(PORT_H))
        self.assertIn(
            "Java_org_touhou_android_Th095Native_setLaunchStage", self.engine
        )
        self.assertIn(
            "Java_org_touhou_android_Th095Native_setLaunchStage", read(STUB)
        )
        self.assertIn("setLaunchStage", read(NATIVE_KT))
        cmake = read(CMAKE)
        for stage in (
            "config-loaded",
            "d3d-interface-ready",
            "sound-init-begin",
            "sound-ready",
            "rendering-ready",
            "anm-manager-begin",
            "anm-manager-ready",
            "register-chain-begin",
            "frame-loop-begin",
            "first-render",
            "single-instance-checked",
            "config-load-begin",
            "d3d-interface-begin",
            "rendering-init-begin",
        ):
            self.assertIn(stage, cmake)
        activity = read(ACTIVITY)
        self.assertIn("crash-reporter-armed", self.engine)
        for stage in (
            "prepare-entered",
            "engine-loaded",
            "storage-ready",
            "session-begun",
            "activity-created",
            "activity-resumed",
        ):
            self.assertIn(stage, activity)

    def test_audio_suspend_is_wired(self) -> None:
        self.assertIn("th095_android_audio_device", self.engine)
        self.assertIn("setAudioSuspended", read(ACTIVITY))

    def test_startupinfo_memset_does_not_overrun_on_lp64(self) -> None:
        # Upstream zero-fills STARTUPINFOA from lpReserved for
        # sizeof(cb)-less bytes; on LP64 the padding after cb makes that
        # write overrun the struct into the stack canary (SIGABRT at the
        # single-instance-checked stage), and the shortcut half of the
        # body is dead here (compat GetStartupInfoA zeroes lpTitle). The
        # staged patch replaces the WHOLE body with the exact else-branch
        # semantics: create the mutex, set dummyMidiTimerEnabled, return.
        cmake = read(CMAKE)
        self.assertIn("ci-body-entered", cmake)
        self.assertIn("ci-mutex-created", cmake)
        self.assertIn("ci-body-done", cmake)
        self.assertIn("ci-returned-minus1", cmake)
        self.assertIn("dummyMidiTimerEnabled = true;", cmake)

    def test_android_crash_reporter_writes_unwind_frames(self) -> None:
        # The staged reporter unwinds on Android and names frames with
        # dladdr, so a crash log carries the aborting call chain -- the
        # signal line plus stage word alone could not say which call died.
        cmake = read(CMAKE)
        self.assertIn("_Unwind_Backtrace", cmake)
        self.assertIn("WriteUnwindFrames", cmake)
        self.assertIn("dladdr", cmake)
        # Frame-pointer fallback + self-describing trailer: the v1 reporter
        # gated everything on __ANDROID__ and wrote nothing on device, so
        # a crash arrived with a bare signal line. v2 runs on aarch64,
        # stamps a "reporter=..." line, and always ends with bt-end.
        self.assertIn("fpwalk", cmake)
        self.assertIn("bt-end frames=%d mode=%s", cmake)
        self.assertIn("reporter=unwind+fpwalk v2", cmake)
        self.assertIn("regs[29]", cmake)
        # Every Android ABI takes the unwind reporter: bionic's armv7a
        # headers declare no backtrace(), so the old aarch64-only dispatch
        # failed the real release (run 51326645557) on its #else branch --
        # dry runs stage arm64 only and never compiled it.
        self.assertIn("#if defined(__ANDROID__)\n        WriteUnwindFrames(file, signalContext);", cmake)
        self.assertIn("__builtin_frame_address(0)", cmake)

    def test_hang_guards_and_loading_stages(self) -> None:
        # A hang leaves no crash file, so the freeze paths are guarded in
        # code: PumpSdlEvents must not report empty messages (that starved
        # Render at the first presented frame), the sound cleanup spin is
        # bounded, and the loading/title path carries stage markers the
        # diagnostics export reads back live.
        cmake = read(CMAKE)
        self.assertIn("guard++ < 64", cmake)
        self.assertIn("translated != 0", cmake)
        self.assertIn("cleanupWait++ < 500", cmake)
        self.assertIn("added-after-checkfps", cmake)
        self.assertIn("added-checkfps-skipped", cmake)
        self.assertIn("startup-thread-started", cmake)
        self.assertIn("startup-text-preload", cmake)
        self.assertIn("startup-thread-idle", cmake)
        self.assertIn("startup-thread-failed", cmake)
        self.assertIn("update-scene-state", cmake)
        self.assertIn("added-callback-enter", cmake)
        self.assertIn("added-before-loaddat", cmake)
        self.assertIn("added-after-loaddat", cmake)
        self.assertIn("added-before-loadsurface", cmake)
        self.assertIn("added-after-loadsurface", cmake)
        self.assertIn("archive-load-begin", cmake)
        self.assertIn("archive-version-read", cmake)
        self.assertIn("archive-load-done", cmake)
        self.assertIn("archive-parse-begin", cmake)
        self.assertIn("archive-parse-header-ok", cmake)
        self.assertIn("archive-parse-table-read", cmake)
        self.assertIn("archive-parse-done", cmake)
        self.assertIn("encodedFileTableCompressedSize > locals.size", cmake)
        self.assertIn("!= locals.size", cmake)
        self.assertIn("Seek(locals.fileTableOffset, g_PbgFileSeekModes[0])", cmake)
        self.assertIn("SetFilePointer(m_hFile, offset, NULL, seekFrom) != (DWORD)-1", cmake)
        self.assertIn("outCursor >= outEnd", cmake)
        self.assertIn("outEnd = out + outSize", cmake)

    def test_activity_load_order_matches_cmake_links(self) -> None:
        self.assertIn('arrayOf("SDL2", "SDL2_image", "SDL2_ttf", "th095")', read(ACTIVITY))


class LaunchPathTest(unittest.TestCase):
    """Slug, validation and registry agree on what a TH09.5 install is."""

    def test_launch_config_slug(self) -> None:
        text = read(VALIDATION)
        self.assertIn('const val DATA_RELATIVE_DIR = "games/th095"', text)
        self.assertIn('const val SLUG = "th095"', text)

    def test_validation_requires_both_archives(self) -> None:
        text = read(VALIDATION)
        self.assertIn('"th095.dat"', text)
        self.assertIn('"thbgm.dat"', text)

    def test_main_activity_uses_config_and_reports_with_slug(self) -> None:
        text = read(MAIN_ACTIVITY)
        self.assertIn('if (gameId == "th095")', text)
        self.assertIn("Th095LaunchConfig.DATA_RELATIVE_DIR", text)
        self.assertIn("slug = Th095LaunchConfig.SLUG", text)
        self.assertIn("Th095GameActivity::class.java", text)

    def test_registry_requires_both_archives(self) -> None:
        text = read(JAVA / "GameRegistry.kt")
        self.assertIn('"th095" ->', text)
        block = text.split('"th095" ->', 1)[1]
        self.assertIn('"th095.dat" in names && "thbgm.dat" in names', block)

    def test_import_plan_names_required_files(self) -> None:
        text = read(JAVA / "FolderImport.kt")
        self.assertIn('"th095" -> th095Plan(names)', text)
        self.assertIn('TH095_REQUIRED = listOf("th095.dat", "thbgm.dat")', text)

    def test_importer_accepts_th095(self) -> None:
        text = read(JAVA / "FolderGameImporter.kt")
        self.assertIn('gameId == "th095"', text)

    def test_manifest_registers_the_activity(self) -> None:
        self.assertIn('android:name=".Th095GameActivity"', read(MANIFEST))


class InputContractTest(unittest.TestCase):
    """Touch controls reach the buttons the photography game reads."""

    def test_backend_maps_dik_z_to_photo(self) -> None:
        # Input semantics live in the pinned upstream tree, which the verify
        # job does not fetch; asserted whenever it is present (locally, and in
        # any job that runs the fetch first).
        controller = CPP / "th095-upstream" / "src" / "Controller.cpp"
        if not controller.is_file():
            self.skipTest("th095-upstream not fetched in this job")
        self.assertIn("KEYBOARD_KEY_PRESSED(TH_BUTTON_PHOTO, DIK_Z)", read(controller))

    def test_touch_board_sends_sdl_keys(self) -> None:
        text = read(TOUCH_BOARD)
        self.assertIn("SDLActivity.onNativeKeyDown", text)
        self.assertIn("SDLActivity.onNativeKeyUp", text)
        self.assertIn("SdlKey.KEYCODE_DPAD_UP", text)
        self.assertIn("KEYCODE_DPAD_LEFT", text)

    def test_stick_translates_to_dpad(self) -> None:
        text = read(TOUCH_BOARD)
        self.assertIn("if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS) return", text)
        self.assertIn("stickDirections", text)

    def test_labels_say_photo_and_aim(self) -> None:
        text = read(TOUCH_BOARD)
        self.assertIn('"SHOOT" -> "Photo"', text)
        self.assertIn('"FOCUS" -> "Aim"', text)
        view = read(JAVA / "TouchBoardView.kt")
        # Measure (cluster + corner fit) plus two draw sites.
        self.assertEqual(view.count("labelFor(control.label)"), 4)

    def test_board_reads_the_shared_settings(self) -> None:
        activity = read(ACTIVITY)
        for call in (
            "TouchPreferences.buttonSize(prefs)",
            "TouchPreferences.buttonOpacity(prefs)",
            "TouchPreferences.joystickDeadZone(prefs)",
            "TouchPreferences.controlMethod(prefs)",
            "TouchPreferences.arrowPadSide(prefs)",
        ):
            self.assertIn(call, activity, call)


class CatalogAndLicenseTest(unittest.TestCase):
    """The launcher knows the title, and both MIT upstreams are recorded."""

    def test_title_catalog_entry(self) -> None:
        text = read(JAVA / "LauncherTheme.kt")
        self.assertIn('id = "th095"', text)
        self.assertIn('code = "TH09.5"', text)
        self.assertIn('subtitle = "Shoot the Bullet"', text)
        self.assertIn("R.drawable.th095_poster", text)

    def test_poster_exists(self) -> None:
        # Format follows whatever art was contributed (png/jpg/webp are all
        # valid aapt2 drawables and BitmapFactory sniffs content, not the
        # extension) - require exactly one file under the shared base name.
        matches = sorted((RES / "drawable-nodpi").glob("th095_poster.*"))
        self.assertEqual(1, len(matches),
                         f"expected exactly one th095_poster drawable, got {matches}")
        self.assertGreater(matches[0].stat().st_size, 0)

    def test_credits_name_both_upstreams(self) -> None:
        text = read(JAVA / "CreditsCatalog.kt")
        self.assertIn("N0zoM1z0/th095", text)
        self.assertIn("N0zoM1z0/th08", text)

    def test_third_party_license_notices(self) -> None:
        readme = read(LICENSES / "README.md")
        self.assertIn("N0zoM1z0/th095", readme)
        self.assertIn("TH09.5", readme)
        self.assertTrue((LICENSES / "th095-upstream-MIT.txt").is_file())
        self.assertTrue((LICENSES / "th08-upstream-MIT.txt").is_file())
        notice = read(LICENSES / "th095-upstream-MIT.txt")
        self.assertIn("MIT License", notice)
        self.assertIn("Copyright (c) 2026 N0zoM1z0", notice)
        deps = read(LICENSES / "dependencies.json")
        self.assertIn("N0zoM1z0/th095", deps)
        self.assertIn(TH095_SHA, deps)

    def test_bundled_font_map_covers_th095(self) -> None:
        text = read(JAVA / "BundledFont.kt")
        self.assertIn('"th095" to TH095_NAME', text)


class NoGameDataTest(unittest.TestCase):
    """No Touhou game data may live in the repository."""

    FORBIDDEN_NAMES = {"th095.dat", "thbgm.dat", "scoreth095.dat", "th095.cfg"}
    SKIP_DIRS = {".git", "th095-upstream", "th08-upstream", "th075-upstream",
                 "node_modules", "build", ".gradle", ".cxx"}

    def test_no_game_archives_in_tree(self) -> None:
        found = []
        for path in ROOT.rglob("*"):
            if not path.is_file():
                continue
            if any(part in self.SKIP_DIRS for part in path.parts):
                continue
            if path.name.lower() in self.FORBIDDEN_NAMES or path.suffix.lower() == ".rpy":
                found.append(str(path.relative_to(ROOT)))
        self.assertEqual([], found, f"game data present: {found}")


if __name__ == "__main__":
    unittest.main()
