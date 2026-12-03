# Touhou Android Native Collection

A single native Android app (`org.touhou.android`) with a Kotlin launcher and isolated native game engines. TH08 has **not** been integrated. TH07's pinned C++/SDL3 engine and TH06's pinned C++/SDL2 engine are both integrated and both build for `arm64-v8a`. TH06 runs the Scarlet Devil decompilation's portable fork (`GensokyoClub/th06`, GPL-3.0), so its gameplay comes from the imported archives; a simulation previously presented as a TH06 engine was removed because it drew invented shapes. Both titles have been launched and played on a physical device. CI independently proves the ARM64 APK build, the JVM tests, lint and the APK's data-exclusion rules, but no automated check covers gameplay, and music/SFX playback has not been separately confirmed.

## Current work and evidence

- [Architecture audit](docs/architecture-audit.md)
- [Reusable engine discovery process](docs/engine-discovery.md)
- [TH06–TH20 engine catalogue](docs/engine-catalogue.md)
- [Engine selection policy](docs/engine-selection-policy.md)
- [Engine integration guide](docs/engine-integration-guide.md)
- [Native Android architecture](docs/android-native-architecture.md)
- [Audio and music findings](docs/audio-and-music.md)
- [Translations](docs/translations.md)
- [Game compatibility matrix](docs/game-compatibility-matrix.md)
- [TH06 port notes](docs/games/th06/port-notes.md) · [TH06 import guide](docs/import/th06.md)
- [TH07 port notes](docs/games/th07/port-notes.md) · [TH07 import guide](docs/import/th07.md)
- [Android ARM64 build instructions](docs/build-android.md)
- [Testing and device-acceptance status](docs/testing/th06.md)
- [Signed release workflow](docs/release.md)
- [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) and [dependency inventory](licenses/dependencies.json)

The launcher, SAF importers and native engine integrations are separate responsibilities. No original game data, saves, replays or derived game assets are bundled or downloaded. The app does ship one **redistributable** font (M PLUS 1p, SIL OFL 1.1) so the games can draw their text without the player supplying one; the proprietary font the originals used, `msgothic.ttc`, is not bundled and can only be installed from a copy the player already owns. Users provide their own game files. Optional English translations are fetched from [Touhou Patch Center](https://www.thpatch.net/) by an **Install English translation** button on a title's page; the app downloads the patch's game-data archives and replaces the copies the engine loads, so no third-party code runs inside the app. Patch content is CC BY-SA 4.0 and credited in the app; no patch content is bundled in the APK. The currently configured release APK includes only `arm64-v8a`, because this is the only ABI with prior CI evidence for the integrated TH07 native stack. See the catalogue and testing records before treating any game as playable.

**Copyright Concerns**

If you believe any content in this repository infringes your copyright or violates licensing requirements, please contact:

**Email:** kilkproduct@protonmail.com

See [TAKEDOWN_REQUESTS.md](./TAKEDOWN_REQUESTS.md) for details on submitting a request.
