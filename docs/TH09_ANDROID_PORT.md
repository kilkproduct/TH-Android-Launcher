# Touhou 9 (Phantasmagoria of Flower View) — Native Android Port

## Overview

`TH-Android-Launcher` integrates *Touhou 9: Phantasmagoria of Flower View* (v1.50a) as a genuinely native Android engine (`libth09.so`) adapted from [`Ritosa2333/th09`](https://github.com/Ritosa2333/th09) (pinned at `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`, MIT License).

No WebView, browser runtime, JavaScript interpreter, or x86 emulation is used.

## Architecture

- **Process Isolation:** `Th09GameActivity` extends `org.libsdl.app.SDLActivity` inside `android:process=":th09"`, completely isolating TH09's `SDL_main`, GLES3 context, audio stream, and globals from TH06 (`libth06main.so`), TH07 (`libmain.so`), and TH08 (`:th08`).
- **Shared Native Runtime:** `android/app/src/main/cpp/th09_engine.cmake` links `libth09.so` directly against the pinned `SDL3::SDL3` and `SDL3_ttf::SDL3_ttf` libraries already built for TH07 (`sdl3_build.cmake`), with 16 KiB ELF page alignment (`-Wl,-z,max-page-size=16384`).
- **Rendering:** Upstream `portable/sdl/Renderer.cpp` runs natively on **OpenGL ES 3.0**. At configure time, `th09_engine.cmake` guards Emscripten-only symbols and updates `Renderer::commit()` to clear the full drawable surface and blit the `640x480` framebuffer into a centered, aspect-preserving 4:3 viewport.
- **Audio:** `android/app/src/main/cpp/th09_android_audio.cpp` mixes all 54 sound voices (39 WAV samples from `th09.dat`) and looping background music through `miniaudio` into a native `SDL_AudioStream` (`44.1 kHz`, stereo float32).
  - BGM streams lossless 16-bit PCM directly from user-imported `thbgm.dat` via a custom `ma_data_source` (`ZwavStreamSource`) honoring `thbgm.fmt`'s exact `(offset, intro, total)` loop points.
  - Optional pre-extracted `<dataDir>/music/<stem>.ogg` files are supported as a secondary fallback.
  - If `thbgm.dat` is absent, BGM degrades gracefully to silence while all SFX continue normally.
  - Android audio focus (`AudioFocusRequest`) and background/foreground SDL lifecycle events cleanly suspend and resume playback.
- **Fonts & Shift-JIS Text:** `android/app/src/main/cpp/th09_android_font.cpp` computes the 128 KiB RGB555 4-bit-coverage blend table mathematically in memory, loads `<dataDir>/cp932.bin` (deterministically generated on-device by `Th09Cp932Table.kt` from Android's ICU `MS932` charset), and opens `<dataDir>/msgothic.ttc` (user-supplied MS Gothic or the launcher's bundled SIL OFL 1.1 `MPLUS1p-Regular.ttf`).
- **Controls:**
  - On-screen `Th09TouchBoard` (subclassing shared `TouchBoardView`) provides unrestricted 360° continuous floating-stick analog movement (`GameSession::motion_input`), tap-to-toggle Focus, Shoot, Auto-fire, Bomb/Charge, Pause, and discrete pause-menu scrolling.
  - Hardware USB/Bluetooth keyboards and 1P/2P gamepads work natively through SDL3 events.
- **Saves & Crash Reporting:** `score.dat`, `th09.cfg`, and `replay/*.rpy` persist under app-private `<filesDir>/saves/th09/`. Startup or runtime errors write `<filesDir>/saves/th09/last_error.txt`, which `MainActivity` surfaces in **Settings → Error logs**.

## Verification Status

- **Verified in CI:** Native C++17 compilation of `libth09.so` (`arm64-v8a`), 16 KiB ELF alignment, `SDL_main` + all TH09 JNI symbol exports, zero bundled game assets (`scripts/check-apk.sh`), native C++ `th09_archive_validator` CTest suite, and JVM unit tests (`Th09ImportRulesTest`, `Th09InstallValidationTest`, `Th09LaunchConfigTest`, `Th09Cp932TableTest`, `Th09NetplayProtocolTest`).
- **Pending physical-device verification:** End-to-end runtime gameplay, audio loop verification, rendering, and live multiplayer with user-owned retail `th09.dat` / `thbgm.dat` (original Touhou assets are not available in this environment).
