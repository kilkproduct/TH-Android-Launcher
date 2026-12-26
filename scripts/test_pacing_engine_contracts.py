#!/usr/bin/env python3
"""Frame-pacing contracts for the TH19 / TH20 / TH075 Android hosts.

Bug class this guards (v1.4.1 stability work): the per-engine SDL host loops
used to step the engine *before* pacing, discard the computed frame debt, and
spin between ticks. TH19's host discarded its debt variable outright; TH075's
host ran a second debt accumulator on top of the engine cadence and stepped
even when no tick was due, so the SDL thread busy-polled events and pumped
audio at up to ~1000 Hz between 60 Hz ticks. TH20's host already paced
correctly (clamped debt, skip-and-sleep when ahead) and is pinned here as the
contrast case that must not regress.

What this pins, reading the real files:

1. TH19 (`th19_android_main.cpp`): pacing runs *before* `th19_android_step()`,
   the elapsed clamp matches TH20's (`0.0 .. 50.0` ms), and the old dead code
   (static zero-initialised `previous_ms`, debt computed into a discarded
   `std::min(...)`) is gone. The backgrounded branch still resets the debt so
   a foreground return does not replay background time.
2. TH075 host (`th075_android_main.cpp`): the double-pacing accumulator is
   gone; the loop sleeps in `SDL_WaitEventTimeout` until a 60 Hz step is due
   (waking immediately for touch/lifecycle events instead of polling), and
   the backgrounded `SDL_Delay(50)` + audio-suspend behaviour is retained.
3. TH075 shim (`th075_engine_shim.cpp`): a physical SDL gamepad is merged
   into the same held bits the touch board produces (directions,
   South/East/West/North actions, Start pause), via the first attached
   controller, with detach-safe handling. The upstream `FrameCadence`
   accumulator still bounds ticks per step.
4. TH20 (`th20_android_main.cpp`): pace-then-step ordering and
   skip-when-ahead remain, but the step is a fixed 1/60 s
   (`kMaxCatchUpSteps` bounds catch-up; deeper backlog is dropped). A
   variable-dt experiment glitched on device — TH20 mixes audio inside
   the wasm frame, so variable dt means variable audio pushes — and its
   cmake audio patch raises the SDL device buffer 1024 -> 4096 samples.

These are source-contract checks, not device measurements; frame-time and
audio-underrun behaviour still need on-device verification. Run with:
python3 -m unittest -v scripts/test_pacing_engine_contracts.py
"""

from __future__ import annotations

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CPP = ROOT / "android/app/src/main/cpp"

TH19_MAIN = CPP / "th19_android_main.cpp"
TH20_MAIN = CPP / "th20_android_main.cpp"
TH075_MAIN = CPP / "th075_android_main.cpp"
TH075_SHIM = CPP / "th075_engine_shim.cpp"


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


class Th19PacingContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = _read(TH19_MAIN)
        cls.main_body = cls.text[cls.text.index("int main("):]

    def test_pacing_runs_before_the_step(self):
        pace_at = self.main_body.index("debt_ms += std::clamp")
        step_at = self.main_body.index("th19_android_step();")
        self.assertLess(pace_at, step_at)

    def test_elapsed_is_clamped_like_th20(self):
        self.assertIn("std::clamp(now_ms - previous_ms, 0.0, 50.0)", self.text)

    def test_ahead_of_schedule_skips_the_step_and_sleeps(self):
        self.assertIn("if (debt_ms < kFrameMs * 0.5)", self.text)
        skip_at = self.text.index("if (debt_ms < kFrameMs * 0.5)")
        delay_at = self.text.index("SDL_Delay(1)", skip_at)
        step_at = self.text.index("th19_android_step();", skip_at)
        self.assertLess(delay_at, step_at)

    def test_dead_debt_code_is_gone(self):
        # The old loop stepped first, then computed debt into a discarded
        # std::min(...) with `previous_ms` statically zero-initialised (the
        # first iteration's debt was meaningless garbage clamped away).
        self.assertNotIn("static double previous_ms = 0.0", self.text)
        self.assertNotIn("std::min(debt_ms - kTargetFrameMs", self.text)

    def test_backgrounded_branch_resets_the_debt(self):
        bg_at = self.main_body.index("g_app_backgrounded.load")
        reset_at = self.main_body.index("debt_ms = 0.0", bg_at)
        delay_at = self.main_body.index("SDL_Delay(25)", bg_at)
        self.assertLess(delay_at, reset_at)


class Th075HostPacingContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = _read(TH075_MAIN)

    def test_wait_event_timeout_is_the_sleep(self):
        self.assertIn("SDL_WaitEventTimeout", self.text)

    def test_no_second_debt_accumulator(self):
        # The old frame_pace() kept its own debt on top of the engine
        # cadence and still stepped when the accumulator said "not due",
        # producing 0-tick steps and a busy poll loop.
        self.assertNotIn("g_frame_debt_ms", self.text)
        self.assertNotIn("kTargetFrameMs * 0.5", self.text)
        self.assertNotIn("void frame_pace()", self.text)

    def test_step_still_follows_pacing_and_events(self):
        wait_at = self.text.index("SDL_WaitEventTimeout")
        step_at = self.text.index("th075_engine_step()", wait_at)
        self.assertLess(wait_at, step_at)

    def test_backgrounded_sleep_and_audio_suspend_retained(self):
        self.assertIn("SDL_Delay(50)", self.text)
        self.assertIn("th075_engine_set_audio_suspended", self.text)

    def test_owed_slots_are_caught_up_not_discarded(self):
        # Resync only after a long stall (4 intervals of debt). The old
        # one-interval threshold dropped game time whenever a frame ran
        # long, while upstream's FrameCadence retained the same debt and
        # emitted up to 4 ticks in one step: slow-mo plus judder.
        self.assertIn("after_ms - 4.0 * kStepIntervalMs", self.text)
        self.assertNotIn("after_ms - kStepIntervalMs", self.text)

    def test_swap_does_not_block_on_vsync(self):
        # Upstream Renderer.cpp requests vsync-blocking swaps; the cmake
        # patch rewrites it to 0 so commit() returns immediately and the
        # host schedule + cadence are the only pacers.
        text = _read(CPP / "th075_engine.cmake")
        self.assertIn("SDL_GL_SetSwapInterval(1);", text)
        self.assertIn("SDL_GL_SetSwapInterval(0);", text)


class Th075ShimGamepadContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = _read(TH075_SHIM)

    def test_first_attached_gamepad_is_opened(self):
        self.assertIn("SDL_GameControllerOpen", self.text)
        self.assertIn("SDL_GameControllerGetAttached", self.text)
        # Enumeration probes indices with SDL_GameControllerOpen instead of
        # SDL_NumGameControllers: the vendored Android SDL2 headers do not
        # declare the latter (dry-run 51654408139 failed to compile with it),
        # while Open on an unoccupied index simply returns null.
        self.assertIn("SDL_GameControllerOpen(i)", self.text)
        # merge_gamepad's signature uses bare `u8` at file scope, where only
        # the explicit using-declaration brings th075::u8 into scope (the
        # same dry-run failed with "unknown type name 'u8'" without it).
        self.assertIn("using th075::u8;", self.text)

    def test_pad_merges_into_the_board_held_bits(self):
        # Directions + the four fighting actions + Start-as-Escape, merged
        # into the same `held` byte the touch board fills.
        for token in (
            "SDL_CONTROLLER_BUTTON_DPAD_LEFT",
            "SDL_CONTROLLER_BUTTON_DPAD_RIGHT",
            "SDL_CONTROLLER_BUTTON_DPAD_UP",
            "SDL_CONTROLLER_BUTTON_DPAD_DOWN",
            "SDL_CONTROLLER_BUTTON_A",
            "SDL_CONTROLLER_BUTTON_B",
            "SDL_CONTROLLER_BUTTON_X",
            "SDL_CONTROLLER_BUTTON_Y",
            "SDL_CONTROLLER_BUTTON_START",
            "SDL_GameControllerGetAxis",
        ):
            self.assertIn(token, self.text)

    def test_mapping_is_documented_next_to_the_shim(self):
        self.assertIn("Physical gamepad", self.text)

    def test_upstream_cadence_still_bounds_ticks(self):
        self.assertIn("cadence.advance", self.text)


class Th20PacingRegressionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = _read(TH20_MAIN)

    def test_pace_then_step_ordering_retained(self):
        pace_at = self.text.index("debt_ms += std::clamp(now - previous_ms, 0.0, 250.0)")
        # The module frame call is the first wasm frame after the pacing block.
        step_at = self.text.index("w2c_th20", pace_at)
        self.assertLess(pace_at, step_at)

    def test_skip_when_ahead_retained(self):
        self.assertIn("if (debt_ms < frame_ms * 0.5)", self.text)

    def test_frame_gets_fixed_step(self):
        # Device evidence (2026-12-19) reversed the earlier variable-dt
        # experiment: TH20 mixes audio inside the wasm frame and pushes it
        # to a queued SDL device, so a variable dt means variable sample
        # counts per push (glitchy audio) and irregular presentation
        # (screen stutter). The frame now always receives exactly 1/60 s.
        self.assertIn("w2c_th20_th20n_frame(&module, 1.0 / 60.0)", self.text)
        self.assertNotIn("step_s", self.text)

    def test_catch_up_is_bounded_and_backlog_dropped(self):
        # Whole fixed steps, at most kMaxCatchUpSteps per iteration, and
        # any deeper backlog is discarded instead of spiralling: sustained
        # overload degrades to slow-motion with steady audio.
        self.assertIn("constexpr int kMaxCatchUpSteps = 3;", self.text)
        self.assertIn("steps < kMaxCatchUpSteps", self.text)
        self.assertIn("if (debt_ms >= frame_ms) debt_ms = 0.0;", self.text)


class Th20AudioBufferContractTest(unittest.TestCase):
    def test_android_audio_buffer_cushion_is_patched(self):
        # Upstream opens the queued SDL device with 1024 samples (~23 ms);
        # on Android the game thread both renders and pushes audio, so one
        # long frame starved the device (audible glitching). The cmake
        # patch raises it to 4096 (~93 ms) — anchor and replacement pinned.
        cmake = _read(CPP / "th20_engine.cmake")
        self.assertIn("want.channels = Uint8(channels); want.samples = 1024;", cmake)
        self.assertIn("want.channels = Uint8(channels); want.samples = 4096;", cmake)


if __name__ == "__main__":
    unittest.main()
