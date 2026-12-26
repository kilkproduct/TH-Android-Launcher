#!/usr/bin/env python3
"""JNI declaration/export contracts and the Issue #18 / #23 source fixes.

Bug class: a Java/Kotlin `native` / `external fun` declaration with no JNI
export in the .so. The call then throws UnsatisfiedLinkError at runtime, and
a `catch (UnsatisfiedLinkError ignored)` around it makes the failure silent.
v1.3.0 shipped exactly that: Th19GameActivity declared and called
nativeSetRenderResolution, no export ever existed (git history proves it),
and the single swallowing catch hid it - the advertised 960x720 Mali fix
never ran on any device (Issue #18).

What this pins, reading the real files:

1. Every native declared by the game activities/objects resolves to a JNI
   export somewhere in the tree (cpp sources plus scripts/build-th08-android.py,
   which splices the th08 Rust bridge in at build time).
2. The Th19/Th20 activities never swallow an UnsatisfiedLinkError and always
   log a failed native call; Th19 no longer declares the phantom
   nativeSetRenderResolution, and nativeSetGpuMode is really implemented.
3. th19_engine.cmake: the staged letterbox commit no longer moves the GL
   viewport behind the Renderer's viewport cache (the actual zoom bug), forces
   the color mask before its clear, stages GraphicsDevice.cpp with the
   GPU-mode render size, and sizes both capture textures from the same pair.
4. Th20GameActivity: render density 2x only when the user explicitly chose
   Performance (Issue #23 - default installs stuttered on Mali-G615 and the
   starved game thread produced choppy audio), and the applied value is
   visible in logcat.

These are source-contract checks. They are not a device test; the CI Android
build and a GPU-mode run on hardware remain the real verification.
Run with: python3 -m unittest -v scripts/test_jni_native_contracts.py
"""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "android" / "app" / "src" / "main"
JAVA_DIR = MAIN / "java" / "org" / "touhou" / "android"
CPP_DIR = MAIN / "cpp"
TH19_CMAKE = CPP_DIR / "th19_engine.cmake"
TH20_CMAKE = CPP_DIR / "th20_engine.cmake"
TH19_NATIVE = CPP_DIR / "th19_android_main.cpp"
TH20_NATIVE = CPP_DIR / "th20_android_main.cpp"
TH19_JAVA = JAVA_DIR / "Th19GameActivity.java"
TH20_JAVA = JAVA_DIR / "Th20GameActivity.java"
TH08_BUILD_SCRIPT = ROOT / "scripts" / "build-th08-android.py"

# Java: `private static native ... name(...)` (most activities) and the
# instance form `private native ... name(...)` (Th09GameActivity.nativeSetPaths).
JAVA_NATIVE = re.compile(
    r"^\s*private\s+(?:static\s+)?native\s+[\w\[\].]+\s+(\w+)\s*\(", re.M)
# Kotlin: `external fun name(...)` - modifiers and annotations vary
# (`private external`, `@JvmStatic private external`, `internal external`).
KOTLIN_NATIVE = re.compile(r"\bexternal\s+fun\s+(\w+)\s*\(")
# The JNI export symbol; class and method are the last two underscore groups.
EXPORT = re.compile(r"Java_org_touhou_android_(\w+)_(\w+)")


def declared_natives():
    """(class, method) -> declaring file, for every native the launcher declares.

    The class name is the file stem: every activity/object keeps one class per
    file (enforced by the parity result itself - a mismatch shows up as a
    missing export below).
    """
    decls = {}
    for path in sorted(JAVA_DIR.glob("*.java")):
        text = path.read_text()
        for match in JAVA_NATIVE.finditer(text):
            decls[(path.stem, match.group(1))] = str(path.relative_to(ROOT))
    for path in sorted(JAVA_DIR.glob("*.kt")):
        text = path.read_text()
        for match in KOTLIN_NATIVE.finditer(text):
            decls[(path.stem, match.group(1))] = str(path.relative_to(ROOT))
    return decls


def exported_natives():
    """(class, method) -> first file providing the JNI export symbol."""
    exports = {}
    for path in sorted(CPP_DIR.rglob("*")):
        if path.suffix not in {".c", ".cc", ".cpp", ".h", ".hpp"}:
            continue
        if not path.is_file():
            continue
        text = path.read_text(errors="ignore")
        for match in EXPORT.finditer(text):
            exports.setdefault((match.group(1), match.group(2)),
                               str(path.relative_to(ROOT)))
    if TH08_BUILD_SCRIPT.is_file():
        text = TH08_BUILD_SCRIPT.read_text(errors="ignore")
        for match in EXPORT.finditer(text):
            exports.setdefault((match.group(1), match.group(2)),
                               str(TH08_BUILD_SCRIPT.relative_to(ROOT)))
    return exports


class JniDeclarationExportParityTest(unittest.TestCase):
    """The general contract behind Issue #18: declared must equal exported."""

    @classmethod
    def setUpClass(cls):
        cls.decls = declared_natives()
        cls.exports = exported_natives()

    def test_every_declared_native_has_an_export(self):
        missing = sorted(set(self.decls) - set(self.exports))
        detail = "; ".join(
            f"{cls}.{meth} declared in {self.decls[(cls, meth)]}"
            for cls, meth in missing)
        self.assertEqual(
            missing, [],
            "declared natives with no JNI export (UnsatisfiedLinkError at "
            f"runtime, swallowed by catch): {detail}")

    def test_th19_th20_have_no_dead_exports(self):
        # An export with no declaration is dead code - the mirror image of the
        # #18 bug (v1.3.0 would have hit this if the native had been added in
        # C++ but never declared in Java).
        orphans = sorted(
            key for key in self.exports
            if key[0] in {"Th19GameActivity", "Th20GameActivity"}
            and key not in self.decls)
        self.assertEqual(orphans, [], "Th19/Th20 exports with no declaration")

    def test_th19_declares_exactly_the_natives_it_calls(self):
        th19 = sorted(name for (cls, name), _ in self.decls.items()
                      if cls == "Th19GameActivity")
        self.assertEqual(th19, [
            "nativeIsInGameplay", "nativeIsInPauseMenu", "nativeSetAudioFocus",
            "nativeSetGpuMode", "nativeSetPaths", "nativeSetTouchVector",
        ])


class Th19NoSilentLinkFailureTest(unittest.TestCase):
    """The swallowing catch is what turned the #18 defect into a no-op."""

    def test_no_ignored_unsatisfied_link_error(self):
        for name in ("Th19GameActivity.java", "Th20GameActivity.java"):
            text = (JAVA_DIR / name).read_text()
            self.assertNotIn(
                "UnsatisfiedLinkError ignored", text,
                f"{name} swallows native linkage failures silently")
            self.assertNotIn("catch (UnsatisfiedLinkError ignored)", text)

    def test_failed_native_calls_are_logged(self):
        for name in ("Th19GameActivity.java", "Th20GameActivity.java"):
            text = (JAVA_DIR / name).read_text()
            self.assertIn("import android.util.Log;", text, name)
            self.assertIn("Log.e(TAG,", text, name)


class Th19RenderResolutionContractTest(unittest.TestCase):
    """Issue #18: the GPU-mode render size must actually reach the engine."""

    def test_phantom_native_is_fully_removed(self):
        java = TH19_JAVA.read_text()
        self.assertNotIn(
            "nativeSetRenderResolution", java,
            "Th19 must not declare/call a native that has no export")
        exports = exported_natives()
        self.assertNotIn(("Th19GameActivity", "nativeSetRenderResolution"),
                         exports,
                         "no dead export either - remove it with the decl")

    def test_gpu_mode_native_is_declared_called_and_implemented(self):
        java = TH19_JAVA.read_text()
        self.assertIn(
            "private static native void nativeSetGpuMode(int mode);", java)
        self.assertIn("nativeSetGpuMode(gpuMode);", java)
        cpp = TH19_NATIVE.read_text()
        self.assertIn(
            "Java_org_touhou_android_Th19GameActivity_nativeSetGpuMode", cpp)
        self.assertIn("preset_for_mode", cpp)
        self.assertIn('setenv("TH19_RENDER_W"', cpp)
        self.assertIn('setenv("TH19_RENDER_H"', cpp)

    def test_gpu_mode_maps_to_the_documented_presets(self):
        header = (CPP_DIR / "th19_render_config.hpp").read_text()
        self.assertIn("case 1: width = 960;  height = 720;", header)
        self.assertIn("case 2: width = 640;  height = 480;", header)
        self.assertIn("default: width = 1280; height = 960;", header)

    def test_letterbox_commit_does_not_move_the_viewport(self):
        # The bug: commit() called glViewport(0,0,dw,dh) without updating the
        # Renderer's file-static viewport cache, so from the next frame on
        # issue() saw a matching cache and skipped glViewport - the game's
        # 1280x960 design-space viewport then rendered into a window-sized
        # viewport of the FBO: zoomed/cropped output (the #18 screenshot).
        # glClear/glBlitFramebuffer ignore the viewport, so the call was
        # useless as well as harmful. It must be gone; the letterbox clear
        # must force the color mask (last-draw mask would blank the bars).
        cmake = TH19_CMAKE.read_text()
        self.assertNotIn("glViewport(0,0,dw,dh)", cmake)
        self.assertIn(
            "glColorMask(true,true,true,true);drawState.pipeline.colorMask=15;",
            cmake)

    def test_graphics_device_is_staged_with_the_render_size(self):
        cmake = TH19_CMAKE.read_text()
        self.assertIn(
            'file(COPY "${TH19_UPSTREAM_DIR}/web/cpp/sdl/GraphicsDevice.cpp"',
            cmake, "GraphicsDevice must go through the patch pipeline")
        match = re.search(r"add_library\(th19 SHARED(.*?)\n\)", cmake, re.S)
        self.assertIsNotNone(match, "add_library(th19 ...) not found")
        block = match.group(1)
        self.assertIn('"${TH19_STAGE_SDL_DIR}/GraphicsDevice.cpp"', block)
        self.assertNotIn('"${TH19_UPSTREAM_DIR}/web/cpp/sdl/GraphicsDevice.cpp"',
                         block, "add_library must not compile the raw upstream "
                                "file - its patches would never apply")
        # Snapshot at initialize(), scale the design-space viewport, and the
        # capture rect follows the same pair.
        self.assertIn("th19_render::dims(g_render_w, g_render_h)", cmake)
        self.assertIn("const i32 rect[]{0,0,g_render_w,g_render_h}", cmake)
        self.assertIn("const float sx = float(g_render_w) / 1280.0f", cmake)

    def test_capture_textures_follow_the_render_size(self):
        # Both lazily-created capture textures must match the SCREEN
        # framebuffer size or capture_screen's same-size copy drops pixels.
        cmake = TH19_CMAKE.read_text()
        self.assertIn(
            "g_title_wave_capture = gfx.create_raw(capW, capH, pixels.data());",
            cmake)
        self.assertIn(
            "g_world_capture = gfx.create_raw(capW, capH, pixels.data());",
            cmake)

    def test_staged_sources_can_include_the_header(self):
        cmake = TH19_CMAKE.read_text()
        self.assertIn(
            'target_include_directories(th19 PRIVATE\n'
            '    "${TH19_STAGE_INCLUDE_DIR}"\n'
            '    "${TH19_COMMON_INCLUDE_DIR}"\n'
            '    "${CMAKE_CURRENT_SOURCE_DIR}"',
            cmake, "cpp/ root must be on the include path for "
                   "th19_render_config.hpp")

    def test_render_size_env_has_a_single_writer(self):
        writers = []
        for path in sorted(CPP_DIR.glob("th19*.cpp")):
            if path.name.endswith("_test.cpp"):
                continue  # host tests set the vars to exercise parsing
            if 'setenv("TH19_RENDER_W"' in path.read_text():
                writers.append(path.name)
        self.assertEqual(writers, ["th19_android_main.cpp"],
                         "TH19_RENDER_W must be written exactly once, before "
                         "SDL starts, or readers could see mixed pairs")


class Th20RenderDensityContractTest(unittest.TestCase):
    """Issue #23: 2x density must be opt-in, logged, and never a tunable."""

    def test_density_requires_an_explicit_performance_choice(self):
        java = TH20_JAVA.read_text()
        # The old line `int density = (gpuMode() == 0) ? 2 : 1;` defaulted to
        # 2x because the default GPU mode is Performance - every install that
        # never touched the setting rendered at 2x and stuttered on Mali-G615.
        self.assertNotIn("(gpuMode() == 0) ? 2 : 1", java)
        self.assertIn("prefs.contains(TouchPreferences.GPU_MODE)", java,
                      "2x only when the pref exists (an explicit choice - "
                      "MainActivity writes it only from onGpuModeChanged)")
        self.assertIn("explicitPerformance", java)

    def test_applied_density_is_visible_in_logcat(self):
        java = TH20_JAVA.read_text()
        self.assertIn('Log.i(TAG, "render density=', java)
        cpp = TH20_NATIVE.read_text()
        self.assertIn('TH20_LOGI("render density', cpp)
        self.assertIn("density=%d", cpp,
                      "startup line must correlate the applied density")

    def test_native_density_stays_clamped(self):
        cpp = TH20_NATIVE.read_text()
        self.assertIn("std::max(1, std::min(2, static_cast<int>(density_value)))",
                      cpp, "clamp to 1..2 regardless of what Java sends")

    def test_underrun_diagnostic_changes_no_tunables(self):
        # The optional diagnostic only counts empty-queue polls after data has
        # flowed (Issue #23 evidence for a device log capture).
        cmake = TH20_CMAKE.read_text()
        self.assertIn("SdlImports.cpp underrun diagnostic", cmake)
        self.assertIn("possible underrun", cmake)

    def test_audio_buffer_cushion_is_the_measured_value(self):
        # Supersedes the earlier no-tunables pin: the Issue #23 diagnostic
        # plus on-device reports (choppy/glitchy TH20 audio after the
        # variable-dt experiment) measured the starvation directly, and
        # the host gained a fixed-step accumulator. The one sanctioned
        # audio tunable is the queued-device buffer: 1024 -> 4096 samples.
        cmake = TH20_CMAKE.read_text()
        self.assertIn(
            '"want.freq = freq; want.channels = Uint8(channels); '
            'want.samples = 1024;"', cmake)
        self.assertIn(
            '"want.freq = freq; want.channels = Uint8(channels); '
            'want.samples = 4096;"', cmake)
        self.assertIn("SdlImports.cpp Android audio buffer cushion", cmake)


if __name__ == "__main__":
    unittest.main()
