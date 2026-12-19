# Root-cause reports — issues #18, #20, #22, #23

| Issue | Title | Report |
| --- | --- | --- |
| #18 | Broken resolution when launching Touhou 19 in Mali-G615 MC2 | [issue-18-root-cause.md](issue-18-root-cause.md) |
| #20 | Improve the touch control options (integrated D-pad) | [issue-20-root-cause.md](issue-20-root-cause.md) |
| #22 | Add existing support for the native version of Touhou 7.5 | [issue-22-root-cause.md](issue-22-root-cause.md) |
| #23 | Touhou 20: choppy/stuttering audio on the Mali-G615 MC2 | [issue-23-root-cause.md](issue-23-root-cause.md) |

## Verification status (all four issues)

**Ran locally and passing:**

- Host CTest: **19/19** (`ctest --test-dir build-host`), including the new
  `th19_render_config_test`.
- Python contract tests (CI-style explicit paths): **129 tests, all
  passing.** The suite initially had one pre-existing baseline failure
  (`test_readme_download_names_match_the_published_assets` — the README
  never named the published APKs); this PR fixes it by naming all three.
  Includes new `scripts/test_jni_native_contracts.py` (17) and
  `scripts/test_th075_engine_contract.py` (23), both registered in
  **both** `android-release.yml` unittest lists (11 / 9 files);
  `multi-abi.yml` runs no tests by design.
- Engine patch anchors: all four TH07.5, ~43 TH19 and 14 TH20
  `*_patch_replace` calls were executed against the real vendored sources
  with host cmake (all applied cleanly), and a contract test now proves
  every patch call still tokenizes to VAR/MATCH/REPLACEMENT/LABEL — the
  check that catches backslash-ladder escaping in the 7-second verify job
  instead of the release build.
- Kotlin/Java static check: 7 issues, all pre-existing in the
  `rust/th08-upstream` submodule; zero issues in touched files.
- `bash -n` on `scripts/fetch-eagler-upstream.sh`; XML parse of
  `strings.xml`; fetch script ran clean at pinned `73741ed`.
- Host `g++ -fsyntax-only` for the new TH07.5 shim and sample upstream TUs
  (GLES type stubs scaffolding under /tmp only, never committed).
- `TouchBoardTest` additions are written for CI (unit tests cannot run here).

**Not run (environment limits):**

- No local Android/NDK/Gradle build — **nothing in this change set is claimed
  as [COMPILED] for Android.**
- No device/emulator run, no CI run.
- GL/renderer behaviour for #18 and the TH07.5 engine link for #22 are
  verified by code review + extracted-math/contract tests only.
- On-device confirmation still owed: TH19 letterboxing, TH20 density/audio
  (see density logs), TH07.5 gameplay via the vendored engine, and the new
  D-pad feel.
