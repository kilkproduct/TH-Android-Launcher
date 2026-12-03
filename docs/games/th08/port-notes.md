# Touhou 8: Imperishable Night (TH08) — Android Port Notes

## Engine Selection & Pinning

- **Upstream engine:** [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs) (v0.2.1, GPL-3.0-or-later)
- **Pinned submodule:** `android/app/src/main/rust/th08-upstream` @ `7eb235211e71de8d48906908195bfd66ca75068d`
- **Graphics / Audio / Input stack:** Rust (`1.98.0`), `wgpu` 30 (Vulkan / GLES3 on Android), `winit` 0.30 (`NativeActivity`), `th08-audio` (AAudio via `cpal`), plus our app's shared `TouchBoard` / `TouchBoardView` overlay (`Th08TouchBoard`).

## Launcher & Control Parity with TH06 and TH07

TH08 intentionally matches TH06 and TH07 identically in both launcher UX and in-game controls — nothing is altered to mirror `th08-rs`'s standalone reference UI:

1. **Launcher UI & Import:** Uses the exact same poster card, `TitlePage` layout/buttons/copy, and folder-only `OpenDocumentTree` import path (`FolderGameImporter` + `Th08ImportRules`) as TH06 and TH07.
2. **In-game Controls:** `Th08GameActivity` hosts `Th08TouchBoard` (subclassing `TouchBoardView`, identical to `Th06TouchBoard` and `Th07TouchBoard`, with buttons labeled `Shoot`, `Focus`, `Bomb`, and `Auto`) inside a fullscreen transparent non-focusable `PopupWindow` over `NativeActivity` so touches always reach `TouchBoardView` while hardware keyboards, gamepads, and Back remain routed to `NativeActivity`.
3. **All `th08-rs` Reference UI & Scripts Removed:** `TouchOverlay`, `TransportOverlay`, `PortMenu`, `BackBridge`, `GestureExclusion`, `GameImport_call`, and `launch.cfg` (`launch_once`) are removed from the Android build (`libth08.so`) and Kotlin layer so only the pre-existing TH06/TH07 launcher UI, font discovery (`games/th08/msgothic.ttc`), and shared `TouchBoard` controls exist. Returning from background mid-stage pulses native `PAUSE` so TH08's own original in-game pause menu opens cleanly.
4. **Input & Analog Movement Bridge:** `Th08BoardNative` (`Java_org_touhou_android_Th08BoardNative_{setKey,setStick,clearInput}`) feeds `TouchBoard` buttons (`Shoot`, `Bomb`, `Focus`, `Auto`, `II`, stick arrows) into `th08-rs`'s `InputMux::poll()` and continuous 360° analog stick vectors into `th08-core::player::move_player` (live play only; disabled during replays so replays remain bit-exact).

## Build-Time Integration (`scripts/build-th08-android.py`)

`android/app/src/main/rust/th08-upstream` remains untouched and pristine. During Gradle's `buildTh08Native` task, `scripts/build-th08-android.py` stages a build copy under `android/app/build/th08-rust-src` and applies anchor-verified patches for:

1. Private storage isolation (`filesDir/games/th08` for data and `msgothic.ttc`, `filesDir/saves/th08` for saves/config/logs; no external storage, no APK-bundled data fallback, and no `launch.cfg` handoff script).
2. Removal of `th08-rs` Android helper scripts (`src/platform/back.rs`, `src/platform/gestures.rs`, and `Java_org_th08_port_GameImport_call`) and all `th08-rs` UI overlays (`TouchOverlay`, `TransportOverlay`, `PortMenu`).
3. Shared `TouchBoard` JNI exports (`org.touhou.android.Th08BoardNative.{setKey,setStick,clearInput}`), atomic key/stick/pulse bridge in `th08-core::input`, live analog stick movement in `th08-core::player`, `InputMux` merge in `src/platform.rs`, and native in-game pause on Android background resume in `src/app.rs`.
4. Explicit 16 KiB ELF `PT_LOAD` alignment (`-Wl,-z,max-page-size=16384`) for `arm64-v8a` (`aarch64-linux-android`).

## Process Isolation & Verification

- **Process:** `Th08GameActivity` runs in `android:process=":th08"` so `winit`/`android_main` starts cleanly on every launch and `libc::_exit(0)` on quit returns smoothly to `MainActivity`.
- **Host C++ tests:** `pbgz_validator_test` verifies PBGZ/T8PK/ZWAV validation, malformed header rejection, and path-traversal/bounds checks.
- **Rust unit tests:** CI runs `cargo test --locked -p th08-formats` and `cargo test --locked -p th08-core board_tests`.
- **JVM unit tests:** `Th08ImportRulesTest`, `Th08InstallValidationTest`, `Th08LaunchConfigTest`, `LaunchReportTest`, `FolderImportTest`, `FontStoreTest`.
- **APK verification (`scripts/check-apk.sh`):** Verifies `lib/arm64-v8a/libth08.so`, 16 KiB `PT_LOAD` alignment, `android_main`, all `Th08Native` and `Th08BoardNative` JNI exports, and zero bundled Touhou data.
