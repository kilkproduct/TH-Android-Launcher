# Touhou Android Native — Phase 1 foundation

This repository is implementing a shared Android host and **TH06 as the first actual engine target**. At present, only the Android shell, user-owned data importer and PBG3 import preflight exist. The TH06 game engine has **not** been integrated; Play is deliberately disabled and this is **not a playable game**.

- [Prior source-first architecture audit and roadmap](docs/architecture-audit.md)
- [Phase 1 architecture and current blockers](docs/architecture/phase-1-architecture.md)
- [TH06 source/port notes](docs/games/th06/port-notes.md)
- [TH06 user-data import behavior](docs/import/th06.md)
- [Test plan, exact current results, and unexecuted ARM64 device checklist](docs/testing/th06.md)
- [ADR-0001: ARM64 port boundary](docs/architecture/adr-0001-th06-arm64-port-boundary.md)
- [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) and [machine-readable dependency/license inventory](licenses/dependencies.json)

No original game data is included, downloaded, or committed. Android SAF copies only a user-selected directory into app-private storage, with staged validation and rollback. The Android foundation targets `arm64-v8a`; the pinned TH06 SDL2 candidate currently forces 32-bit pointers and is not yet safe to integrate into ARM64. See the port notes and ADR; no compatibility or playability claim is made.
