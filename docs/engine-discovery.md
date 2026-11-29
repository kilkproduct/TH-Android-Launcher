# Reusable engine discovery and evaluation process

**Last reviewed:** 2026-11-28 (UTC). This process separates source existence, legal reuse, port feasibility, and demonstrated gameplay. It is not an approval to integrate any candidate.

## Discovery workflow

1. **Bound the title and target.** Record game number, title, platform, region/version, and whether the project targets executable reconstruction, clean-room implementation, compatibility layer, or a data parser. Don't treat similarly named projects as interchangeable.
2. **Search public repositories.** Search repository metadata and code indexes using title/number, `source reconstruction`, `decomp`, `port`, `SDL`, `Android`, and known archive formats. Record query, date, owner/repository, default branch, immutable commit SHA, and source URLs. Search results discover candidates only.
3. **Inspect source, not only README.** At the pinned commit inspect file tree, entry point, gameplay loop/stages, input, rendering, audio, save/config/replay handling, asset access/import boundary, build files, tests/CI, and Android-specific code. Record exact inspected paths and whether claims were independently tested. A source tree that targets byte-matching Windows executable code is not automatically a portable game engine.
4. **Establish provenance and license.** Inspect repository license file and GitHub metadata, third-party manifests/notices, embedded assets, submodules, and contributor/provenance claims. A missing/ambiguous license means do not copy. A repository license does not license original game data, extracted assets, translations, or third-party dependencies. Record unresolved legal review explicitly.
5. **Assess portability and maintenance.** Identify platform APIs, pointer-width assumptions, compiler/toolchain pins, native dependencies, Android ABI support, lifecycle/thread assumptions, asset path assumptions, and host/device tests. Verify build only in a reproducible environment; list ABI only after every included native dependency builds and is tested for it.
6. **Inspect audio separately.** Follow BGM and SFX from game events through decoder/backend/device output. Identify formats, loop points, MIDI dependency/stub status, mute/focus/route behavior, and data needed. Source inspection is not playback evidence. Test only with legally obtained user-owned data and record device, track/effect, scenario, output route, and result.
7. **Score conservatively.** Assign independent statuses: `discovery lead`, `source-inspected`, `license-reviewed`, `host-tests`, `Android-build`, `device-launch`, `gameplay`, `audio`, `accepted`. Never promote a candidate based on README completeness, a parser test, or APK compilation.
8. **Keep a decision log.** For selection/rejection, state why, evidence, unresolved risks, date, pin, and what new evidence would change the decision. Re-run discovery for unrepresented games; absence from this catalogue is not proof no project exists.

## Candidate record template

```text
Game / target version:
Repository / owner:
Commit SHA / inspected date:
Project type / source paths inspected:
Gameplay components present / missing:
Android and ABI evidence:
Audio formats/backend and evidence:
Tests/build/device evidence:
License/provenance and third-party dependencies:
Data/import constraints:
Decision (lead / hold / reject / accepted):
Risks and next verification:
```

## Status vocabulary

- **Source-inspected:** source files at an immutable commit were opened; not a claim of successful build or complete game.
- **License lead:** a declared license/metadata was observed; full compatibility and provenance are not cleared.
- **Build evidence:** a named toolchain/build/target completed; not device runtime or gameplay evidence.
- **Runtime evidence:** a named device/emulator actually launched and exercised the specified path.
- **Accepted engine:** legal review, reproducible supported-ABI build, valid-data import, game progression and required audio/lifecycle acceptance are recorded for this collection.
