# Engine selection policy

No newly discovered engine is selected for integration by this policy. The current TH07 engine remains pinned; the TH06 Android implementation is only an importer/validator, not gameplay.

## Hard requirements

A candidate cannot be accepted unless all of these have evidence:

1. **Game scope:** source includes the actual game progression and intended title/version, not only an archive parser, test stage, matching Windows executable, or title-screen demo.
2. **Rights:** source, provenance, dependencies, and required redistribution obligations have been reviewed. No game assets/data can be bundled without rights. Unlicensed/unclear candidate code is not copied.
3. **Android viability:** reproducible build for a supported ABI using pinned source/toolchain; no unresolved 32-bit pointer or host-API assumptions; app lifecycle/surface/input ownership is documented.
4. **User data:** robust title-specific import/validation into private app storage, with bounded parsing and safe atomic replacement.
5. **Runtime acceptance:** tested launch and meaningful gameplay with legally obtained user data, including input, pause/resume, persistence and audio as applicable.
6. **Distribution:** all included native dependencies build for every claimed ABI in one unsplit APK; signed-release workflow, signing certificate and directly downloadable GitHub Release are verified before publication claims.

## Ranking and dispositions

Apply the `engine-discovery.md` evidence labels before ranking. Prefer complete, maintainable, licensed source with Android device evidence over large decompilation percentages. Reject a port that bundles retail game files or forces a legacy ABI policy conflict. Hold projects with incomplete source, unreviewed licenses, README-only completeness assertions, or no reproducible Android build. Use source reconstruction projects as format/behavior research unless they demonstrate a separately maintained portable game product.

Every selection memo must identify immutable commit, actual inspected source, license/provenance review, supported ABI set, build/test results, device scenario and unresolved risks. A gate failing one requirement blocks adoption; it cannot be overridden by a score or by another title's working engine.
