# Touhou Android Native Collection

A single native Android app (`org.touhou.android`) with a Kotlin launcher and isolated native game engines. This is a pre-Phase-3 milestone: TH08 has **not** been integrated. TH06 currently supports **import and PBG3 validation only** and has no gameplay engine, so it offers no Play action. A simulation previously presented as a TH06 engine was removed: it drew invented shapes and never rendered or played the imported archives. The upstream TH06 decompilation cannot be integrated under the current `arm64-v8a`-only packaging because it requires `sizeof(void*) == 4` (its own Android target builds `armeabi-v7a` only). TH07's pinned C++/SDL3 engine is integrated and has prior CI evidence for an ARM64 APK build/static checks, but no game-data device launch, gameplay, or music/SFX playback has been verified.

## Current work and evidence

- [Architecture audit](docs/architecture-audit.md)
- [Reusable engine discovery process](docs/engine-discovery.md)
- [TH06–TH20 engine catalogue](docs/engine-catalogue.md)
- [Engine selection policy](docs/engine-selection-policy.md)
- [Engine integration guide](docs/engine-integration-guide.md)
- [Native Android architecture](docs/android-native-architecture.md)
- [Audio and music findings](docs/audio-and-music.md)
- [Game compatibility matrix](docs/game-compatibility-matrix.md)
- [TH06 port notes](docs/games/th06/port-notes.md) · [TH06 import guide](docs/import/th06.md)
- [TH07 port notes](docs/games/th07/port-notes.md) · [TH07 import guide](docs/import/th07.md)
- [Android ARM64 build instructions](docs/build-android.md)
- [Testing and device-acceptance status](docs/testing/th06.md)
- [Signed release workflow](docs/release.md)
- [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) and [dependency inventory](licenses/dependencies.json)

The launcher, SAF importers and native engine integrations are separate responsibilities. No original game data, fonts, saves, replays, translations or derived game assets are bundled or downloaded. Users provide their own game files. The currently configured release APK includes only `arm64-v8a`, because this is the only ABI with prior CI evidence for the integrated TH07 native stack. See the catalogue and testing records before treating any game as playable.
