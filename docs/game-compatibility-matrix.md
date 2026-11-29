# Game compatibility and readiness matrix

| Game | Data/import | Engine in app | Android build evidence | Device launch/gameplay | Music/SFX | Current launcher claim |
|---|---|---|---|---|---|---|
| TH06 | SAF private copy and PBG3 archive/version preflight present; no real-user-data acceptance. | No gameplay engine. | Validator infrastructure only; current Android edits unbuilt. | Not available / not verified. | Source notes only; not tested. | Data import/validation infrastructure; gameplay unavailable. |
| TH07 | Title-specific SAF copy and PBG4/import checks present; no real-user-data acceptance. | Pinned C++/SDL3 engine and Activity integration. | Earlier CI ARM64 build + static APK checks at commit `1c317e0e77c9dc9712cb99095238005117400c3f`; current changes unbuilt. | No device launch, game progression or lifecycle test. | Source has miniaudio; no Android playback test. | Engine integrated; launch gated on required data; runtime not verified. |
| TH08 | No current importer/integration. | Not integrated. | Not included. | Not verified. | Not verified. | Blocked until pre-Phase-3 gates A–E pass. |
| TH09–TH20 | No current app importers. | No engines integrated in this app. | No app build evidence. | Not verified. | Not verified. | Discovery/research only; no playable claim. |

This matrix separates “code exists,” “package builds,” and “game plays.” Refer to [`engine-catalogue.md`](engine-catalogue.md), [`audio-and-music.md`](audio-and-music.md), and [`testing/th06.md`](testing/th06.md) for evidence boundaries and outstanding gates. A title may not be labeled playable without legally sourced user-data import, real Android launch/gameplay, and its required audio/input/lifecycle acceptance.
