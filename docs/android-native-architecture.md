# Native Android application architecture

## Host versus engines

The launcher is a native Kotlin `ComponentActivity` using Jetpack Compose and Material 3—no WebView, HTML, React Native, or Flutter. It owns launcher/library/settings state, the Android Storage Access Framework folder picker, background import coordination, status/error messages, and persistence of launcher preferences. Game simulation, frame timing, rendering, native input and game audio stay in each title's own engine/activity boundary; launcher Compose never runs a game loop.

The current launcher displays Home, Library, and Settings destinations, TH06/TH07 details and import progress/status, and a persisted dark-theme setting. TH07's native SDL host is opened only when its data is imported. Import completion is not a gameplay acceptance claim. TH06 supports import and PBG3 validation only; it has no gameplay engine, and the launcher therefore shows no Play action for it. A repository-authored simulation was removed after it was found to render invented shapes and never display or play the imported archives. The upstream TH06 decompilation requires `sizeof(void*) == 4` and has no 64-bit/arm64 support, so it cannot be integrated under the current `arm64-v8a`-only packaging without a 64-bit port. TH08 is not integrated and remains blocked pending all pre-Phase-3 gates.

## Storage and readiness

SAF-selected files are copied into per-game private storage (`filesDir/games/<gameId>`) using a staging directory and atomic install swap. The Kotlin `GameRegistry` checks required archive names before enabling TH07 launch; TH06 can truthfully report imported data while gameplay remains unavailable. Game state is not inferred from a picker selection or a merely nonempty directory. Retail game data is not bundled.

## Activity/lifecycle boundary

SDL's native surface and event lifecycle remain with TH07's engine Activity. The launcher must never invoke a native loop on its own UI thread. Audio focus is sent to the native adapter when foreground/background changes. Pause, focus loss, surface recreation, destroy, and return-to-launcher must be verified on device; source wiring is not runtime proof.

## UI design system and acceptance

The launcher uses a modern minimalist direction: neutral surfaces, charcoal typography, one restrained indigo accent, Roboto/system sans-serif hierarchy, subtle outline borders, and an 8dp spacing rhythm. Components use a consistent 4dp corner radius; cards are flat and outlined rather than shadowed, navigation uses simple outline icons, and interactions avoid decorative animation. Light and dark palettes are both supported. Keep these tokens consistent rather than adding per-screen radii or gradients.

The Compose implementation is not a passed UI gate. Before claiming Gate A, compile and lint it and validate narrow/wide layouts, light/dark contrast, TalkBack order/labels, keyboard/gamepad navigation, disabled-state explanations, import progress/cancel/failure behavior, and accurate launch readiness. Keep Kotlin responsible for Android UI and import/lifecycle coordination; keep game execution isolated in the relevant engine host. A successful compilation alone does not establish UI acceptance.
