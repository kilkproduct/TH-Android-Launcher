# Touhou Android Native Collection

This repository keeps one Android app/package (`org.touhou.android`) with independent title targets. Phase 1 retains its TH06 SAF importer and PBG3 preflight; TH06 gameplay remains unimplemented. Phase 2 now links the pinned native TH07 `reallyportable` engine through SDL3 and exposes it from the shared launcher after a validated user-data import. Android build, device launch, title-screen, gameplay, touch, audio and lifecycle verification are still pending; do not infer playability from native tests or source integration.

- [Phase 1 architecture](docs/architecture/phase-1-architecture.md)
- [Phase 2 native integration boundary and verification gates](docs/architecture/phase-2-th07.md)
- [TH06 source and import notes](docs/games/th06/port-notes.md) · [TH06 import guide](docs/import/th06.md)
- [TH07 source, Android adaptation and status](docs/games/th07/port-notes.md) · [TH07 import guide](docs/import/th07.md)
- [Testing status and device checklist](docs/testing/th06.md)
- [Release/signing workflow](docs/release.md)
- [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) and [dependency inventory](licenses/dependencies.json)

No original Touhou game data, font, saves, replays, translations or derived game assets are bundled, downloaded or committed. Users import their own TH07 1.00b installation into private per-title storage; TH07 saves/replays use a separate app-private directory. The engine source is pinned at `some100/th07` `reallyportable` commit `7f16bd47c81abb3d10865022dcb722cd3e2cfb08`; see the port notes for exact dependencies and local Android patches.
