# Native Android application architecture

## Host versus engines

The launcher is a native Kotlin `ComponentActivity` using Jetpack Compose and Material 3—no WebView, HTML, React Native, or Flutter. It owns launcher/library/settings state, the Android Storage Access Framework folder picker, background import coordination, status/error messages, and persistence of launcher preferences. Game simulation, frame timing, rendering, native input and game audio stay in each title's own engine/activity boundary; launcher Compose never runs a game loop.

The current launcher displays Home, Library, and Settings destinations, TH06/TH07/TH08 poster cards, per-title detail pages with import progress/status, and persisted dark-theme and left-handed control preferences. Each title's native engine is isolated in its own Activity/native-library boundary:

- **TH06:** `GensokyoClub/th06` (`portable`, GPL-3.0, pinned) via SDL2/GLES2 (`libth06main.so`, `Th06GameActivity`).
- **TH07:** `some100/th07` (`reallyportable`, CC0-1.0, pinned) via SDL3/GLES3/miniaudio (`libmain.so`, `Th07GameActivity`).
- **TH08:** `kauri-off/th08-rs` (`v0.2.1`, GPL-3.0-or-later, pinned) via Rust `wgpu`/`winit`/`cpal` (`libth08.so`, `Th08GameActivity` running in isolated `android:process=":th08"`).

TH06 and TH07 have been launched on a physical device (audio verification remains open); TH08 builds and passes static APK/native/JVM checks in CI and awaits physical-device verification with user-imported retail data.

## Storage and readiness

SAF-selected folders (`OpenDocumentTree`, identical across TH06, TH07, and TH08) are copied into per-game private storage (`filesDir/games/<gameId>`) and validated before atomic installation; mutable config, scores, replays, and logs stay isolated in `filesDir/saves/<gameId>`. Native C++17 validators in `libth06_validation.so` verify TH06 PBG3, TH07 PBG4, and TH08 PBGZ/T8PK/ZWAV archives. The Kotlin `GameRegistry` gates Play strictly on required files on disk. Retail game data is never bundled.

## Activity/lifecycle boundary

The on-screen board, its analog movement channel, left/right handedness, and pause menu are shared identically across TH06, TH07, and TH08 (described in `docs/on-screen-controls.md`). For TH08, `Th08GameActivity` hosts `Th08TouchBoard` (subclassing `TouchBoardView`) in a fullscreen transparent non-focusable `PopupWindow` wired to `libth08.so` via `Th08BoardNative`. All `th08-rs` reference UI overlays (`TouchOverlay`, `TransportOverlay`, `PortMenu`) and Android helper scripts (`BackBridge`, `GestureExclusion`, `GameImport_call`, `launch.cfg`) are removed from the Android build so only the pre-existing TH06/TH07 launcher UI, font discovery (`games/th08/msgothic.ttc`), and shared `TouchBoard` controls exist.

Each engine Activity owns its own native surface, event loop, and Android `AudioManager` focus lifecycle; `Th08GameActivity` additionally runs in its own `:th08` process so `winit`/`android_main` teardown (`libc::_exit(0)`) leaves the launcher and TH06/TH07 processes untouched. On return to `MainActivity`, any `saves/th08/last_error.txt` written by TH08 is consumed and turned into a copyable `LaunchReport` alongside `saves/th08/th08.log`.

## UI design system and acceptance

The launcher uses a modern minimalist direction: neutral surfaces, charcoal typography, one restrained indigo accent, Roboto/system sans-serif hierarchy, subtle outline borders, and an 8dp spacing rhythm. Components use a consistent 4dp corner radius; cards are flat and outlined rather than shadowed, navigation uses simple outline icons, and interactions avoid decorative animation. Light and dark palettes are both supported. Keep these tokens consistent rather than adding per-screen radii or gradients.

The Compose implementation is not a passed UI gate. Before claiming Gate A, compile and lint it and validate narrow/wide layouts, light/dark contrast, TalkBack order/labels, keyboard/gamepad navigation, disabled-state explanations, import progress/cancel/failure behavior, and accurate launch readiness. Keep Kotlin responsible for Android UI and import/lifecycle coordination; keep game execution isolated in the relevant engine host. A successful compilation alone does not establish UI acceptance.
