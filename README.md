# Touhou Native Android Collection (TH06–TH20)

This repository begins with a source-first architecture audit and a staged engineering plan. It does **not** yet implement or advertise a playable multi-game collection.

- [Architecture audit, repository findings, compatibility and translation matrices, licensing, import/build design, test strategy, roadmap and risks](docs/architecture-audit.md)

The audited sources support an incremental plan: TH08 is the strongest first playable Android engine candidate; TH06 candidates differ significantly in completeness, ARM64 readiness and licensing. Game data must be supplied by users and must never be bundled or redistributed.
