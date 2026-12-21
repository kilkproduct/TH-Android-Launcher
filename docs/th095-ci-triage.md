# TH09.5 CI triage — agent handoff notes

Durable state for whoever picks up this work next (human or AI). It records
what CI has and has not proven, what every failure so far turned out to be,
how to reproduce the local compile sweeps, and the operational traps in this
repository. Read this before re-diagnosing a red run.

## 1. Current state (as of commit `502a3e4` — dry run GREEN)

| | |
| --- | --- |
| Branch | PR #55 **merged** (`45a4c9c`); PR #56 open with the TH09.5 CI bring-up series (`a3e58ff…502a3e4`) |
| TH09.5 implementation | `4fd35ba` (engine, launcher wiring, Kotlin, tests, docs) |
| Contract-skip fix | `cc50f4c` (fetch-aware tests for the gitignored upstream tree) |
| NDK compile-breaker fixes | `3d73045` (ES3 depth enum, missing `<stdlib.h>`) |
| CI triage tooling + cache hardening | `2cc95ab` (debug workflow, eagler-v2 key, always-fetch, pin checks) |
| Docs handoff | `4c7357b` (`docs/th095-ci-triage.md` + verification-status sync) |
| Workflow retirement | `920a6c6` (multi-abi + submodule-cache-check removed, guarded by tests) |
| wabt pin (see run history) | `scripts/install-pinned-wabt.sh` — apt wabt drift broke the TH20 wasm assertions |
| Dry-run status | **green**: run `50857386694` @ `502a3e4` (verify ✓, CTest ✓, release ✓; arm64-only by dry-run design, artifact `release-dry-run-apks` 45 MB) |
| Test totals | contract **59** tests; full CI python list **193/193** (12 files); kotlin precheck 0 real issues; local suite **122** OK |
| Still unverified | armv7 + universal APKs (skipped in dry runs — only a non-dry release builds them), any gameplay on a device |

Never claim gameplay or "playable" without a device run with real
`th095.dat`/`thbgm.dat`; never claim an Android compile from this workspace
(no local NDK/gradle/java — Android compile truth is CI only).

## 2. CI run history and root causes

Workflow: **TH Android Launcher Release** (`.github/workflows/android-release.yml`).
`gh workflow run` returns **403** for this account (do not retry it), so a dry
run is dispatched by **pushing a tag containing `-dryrun`** (e.g.
`v9.9.9-dryrun`; re-run = delete + re-push the tag) — or by the user from the
Actions UI (defaults `tag=v9.9.9`, `dry_run=true`).

| Run | At | verify | CTest | release | Root cause |
| --- | --- | --- | --- | --- | --- |
| baseline `50607402840` | `65b69ac` | ✓ | ✓ | ✓ (50m22s) | pre-TH09.5 green reference |
| #80 `50607402840`-era | `4fd35ba` | ✗ | — | — | 3 contract tests read the **gitignored** `th095-upstream/` tree in a job that never fetches → `FileNotFoundError`. Fixed in `cc50f4c`: tree-dependent checks `skipTest` when absent; tracked stand-ins assert unconditionally. |
| #81 `50660613719` | `cc50f4c` | ✓ (184) | ✓ | ✗ ninja arm64 | Two NDK breakers found by reproducing locally with a clang sweep: (1) `GL_DEPTH_COMPONENT24` is ES3-only, absent from `GLES2/gl2.h` → `GL_DEPTH_COMPONENT16`; (2) `Global.hpp` used `malloc`/`free` with no `<stdlib.h>` — libstdc++ includes it transitively, the NDK's libc++ does not (19 TUs). Fixed in `3d73045`. |
| #82 `50664614462` | `3d73045` | ✓ (184→185) | ✓ | ✗ ninja arm64 | Same visible symptom (annotation cut at `[42/2386]`), **different suspects**: annotation showed `Failed to restore: "/usr/bin/tar" … exit code 2` on the eagler cache; fetch was skipped on cache hit; `Verify pinned engine SHAs` never checked th095/th075/th08-cpp/eagler pins. Hardened in `2cc95ab` (§4). The actual compiler line for #82 is still unknown — the debug workflow (§3) exists to expose it. |
| debug #1 `50673075763` | `45a4c9c` (main) | — | — | fetch step ✗ (build never ran) | **wabt drift**: the always-run fetch builds `th20.wasm` and runs the pinned `build_wasm.sh`, which patches wabt's `wasm-rt-impl.c` with exact `count == 1` assertions. Ubuntu's apt `wabt` had moved to 1.0.35+, where `memory->data = calloc(byte_length, 1);` no longer exists → assertion failed. Fixed by `scripts/install-pinned-wabt.sh`: both wasm workflows build wabt from pinned commit `46e5549` (tag 1.0.34, the last version matching the assertions) and no longer apt-install `wabt`. Verified locally: script builds `wasm2c --version` = 1.0.34, and both of `build_wasm.sh`'s python patch blocks pass against the installed files. |

| debug #2–#6 `50679134710`…`50799322658` | `a3e58ff`…`0b0ad58` | — | — | build step ✗ each time | Exposed the bring-up sequence one error at a time: CMake's bare `-include` de-duplication (fixed `2652acf`, `SHELL:-include` ×3), NDK clang C++98 lacking `ULLONG_MAX` in `<limits.h>` (`1bd0543`→`1bd0542`), and bionic having no `iconv` (`9d80a53`, ported CP932→UTF-8 converter `th095-port/cp932_utf8.*`); triage hardening landed as `7e6db8c`. Workflow retired in `1f28a97`. |
| dry-run #1 `50823604217` | `559be25` | ✓ | ✓ | ✗ daemon death | Gradle's Kotlin daemon died mid-build (`DaemonConnectionException` after the real process error); the reporter correctly annotated "Gradle failure with no `* What went wrong` block". Added the diagnostic chain (`diagnose_native_failure`, native-first arm64 split) in `d0d0c6a`→`1170de6`. |
| dry-run #2 `50836549459` | `1170de6` | ✓ | ✓ | ✗ ninja arm64 | **bionic `glob()` API guard**: `glob.h` declares `glob`/`globfree` only under `__BIONIC_AVAILABILITY_GUARD(28)`; minSdk 26 → `undeclared identifier` in `linux_compat.cpp`. Fixed `31387dc` (opendir/readdir/fnmatch replacement, same FindHandle contract). First use of the new diagnose path — all four annotation channels fired. |
| dry-run #3 `50841902693` | `2f2b966` | ✓ | ✓ | ✗ Kotlin | **Native ARM64 GREEN for the first time** (2387 objects). `:app:compileReleaseKotlin` had 5 errors: three nullable `String?` receivers in `Th095GameActivity` and `Th095TouchBoard`'s bogus `org.libsdl.app.sdl2.SdlKey` import / enum-vs-Int `Set` mismatch. Fixed `b4d0302`. Also `2f2b966` had dropped a contract assertion that matched its own patch anchor. |
| dry-run #4 `50850363178` | `b4d0302` | ✓ | ✓ | ✗ unit tests | Kotlin + lint green. `testReleaseUnitTest` ran for the **first time ever** (earlier runs died earlier): `LauncherUiLogicTest` expected catalog size 16 but th095 made it 17, and TH12's page index shifted 7→8. Fixed `502a3e4` + a contract tripwire that parses catalog and test together. |
| dry-run #5 `50857386694` | `502a3e4` | ✓ | ✓ | ✓ | **GREEN end to end** (arm64-only by design; ARMv7/universal/publish steps skipped in a dry run; artifact `release-dry-run-apks` = 45,005,806 bytes). |

Key fact: GitHub's failure annotation carries only **the first ~4 KB of the
step output** (Gradle's exception, whose ninja excerpt is itself truncated).
Both #81 and #82 annotations cut at the identical `[42/2386]` line because the
log *heads* are identical — the cut point carries **no** information about
where the build actually died.

## 3. Triage path (the debug workflow is retired)

`.github/workflows/debug-native-build.yml` ("Debug native build
(compiler-error triage)") was a hand-dispatched slice of the release job,
kept only while the TH09.5 build was being brought up. It is **deleted** —
a second workflow to keep in sync was never worth what it added, and the
release workflow's dry run builds the same native code with the same pins.

- Dispatch **"TH Android Launcher Release"** (`android-release.yml`) by
  **pushing a tag containing `-dryrun`** (e.g. `v9.9.9-dryrun`; delete +
  re-push to re-run) or from the Actions UI with the defaults
  (`tag=v9.9.9`, `dry_run=true`). That builds and verifies the ARM64 APK
  and stops — nothing is published. A non-dry run is what builds
  armv7 + universal and (for a real version tag) publishes.
- Read the result with:

  ```sh
  gh run list --workflow android-release.yml --limit 1
  # then, using the failing job's id from:
  gh api repos/kilkproduct/TH-Android-Launcher/actions/runs/<run-id>/jobs \
    --jq '.jobs[] | {id, name, conclusion}'
  gh api repos/kilkproduct/TH-Android-Launcher/check-runs/<job-id>/annotations \
    --paginate
  ```

  `check-runs/{jobId}/annotations` works (the job id doubles as a check-run
  id); `actions/jobs/{id}/logs`, `gh run view --log-failed` and every
  blob/results-receiver download URL are **blocked** from this sandbox
  (only `github.com`, `api.github.com`, `codeload.github.com` and the
  package registries are reachable).

Fallback: ask the user to open the failed step's raw log in the Actions UI
and paste the lines around `FAILED:`.

## 4. Eagler cache hardening (why `2cc95ab` changed the workflows)

The eagler cache stores `th095-upstream`, `th08-upstream`, `th075-upstream`,
`eagler-upstream` etc. (`scripts/fetch-eagler-upstream.sh` pins: TH095
`0dac44c…`, TH08-cpp `55e4aad…`, TH075 `73741ed…`, eagler `5f6f338…`).
Three holes closed in `android-release.yml` (the multi-abi workflow, the
submodule cache check and the debug triage workflow were retired as no
longer used):

1. **Key bumped to `eagler-v2-…`** — discards any entry saved by a failed run
   (a `tar exit 2` restore warning means a partial tree, and warnings do not
   fail the job).
2. **Fetch step always runs** (its `if: cache-hit` guard removed) — the script
   is a fast no-op on a correctly pinned tree and re-fetches a broken one.
3. **`Verify pinned engine SHAs` now asserts TH095/TH075/TH08-cpp/eagler**
   — previously it checked only th06–th12 + SDL, so a truncated `th095-upstream`
   could reach the compiler silently.

If a future run shows `tar … exit code 2` again, suspect the cache before the
source tree — and check whether `th095-upstream`'s `git rev-parse HEAD` still
matches the pin.

## 5. Local compile sweeps (how to rebuild after a sandbox reset)

Purpose: approximate the NDK build without an NDK. All paths below live in
`/tmp` and **do not survive sandbox resets** — rebuild as follows.

1. **Toolchain venv** (`.venv` at repo root):

   ```sh
   python3 -m venv .venv
   .venv/bin/pip install cmake ninja ziglang pyyaml
   # .venv/bin/python -m ziglang c++ --version   → clang 22.x
   ```

2. **Upstream trees** (gitignored): `bash scripts/fetch-eagler-upstream.sh`,
   plus `git submodule update --init` for `sdl2`, `sdl2_image`, `sdl2_ttf`
   under `android/app/src/main/cpp/`.

3. **Host harness** `/tmp/th095host`: a `CMakeLists.txt` that defines fake
   `SDL2::SDL2` / `SDL2_image::SDL2_image` / `SDL2_ttf::SDL2_ttf` interface
   targets (include dirs → the real submodules), then
   `include(<repo>/android/app/src/main/cpp/th095_engine.cmake)`, with
   symlinks to the repo's `cpp/` files the cmake expects. Configure with
   `.venv/bin/cmake -S /tmp/th095host -B /tmp/th095host/build` — the real
   staging code runs and produces **97 cpp** in
   `/tmp/th095host/build/th095_patched`.

4. **Header stubs**:
   - `/tmp/glstub` — Khronos `GLES2/gl2.h` **and** `GLES2/gl2platform.h`
     (gl2.h includes it) + `KHR/khrplatform.h`, from the OpenGL-Registry and
     EGL-Registry codeload tarballs on `codeload.github.com`. The clean ES2
     `gl2.h` must **not** define `GL_DEPTH_COMPONENT24` (that is the point).
   - `/tmp/ndkreal` — real `jni.h` (+ `jni_md.h`) via
     `gh api repos/openjdk/jdk/contents/src/java.base/share/native/include/jni.h`
     and real `android/log.h` via
     `gh api repos/LineageOS/android_system_logging/contents/liblog/include/android/log.h`;
     place `android/log.h` under `/tmp/ndkreal/android/`. Supersedes the old
     hand-written `/tmp/andstub`.

5. **The sweep** (exact target flags; one file at a time):

   ```sh
   S=/tmp/th095host/build/th095_patched
   CPP=<repo>/android/app/src/main/cpp
   Z="<repo>/.venv/bin/python -m ziglang c++"
   FLAGS=(-std=c++98 -fno-strict-aliasing -Wno-write-strings
     -Wno-unknown-pragmas -Wno-unused-parameter -Wno-unused-variable
     -Wno-sign-compare -Wno-return-type -fms-extensions -D__ANDROID__=1
     -DTH08_MODERN_LINUX=1 -D_FILE_OFFSET_BITS=64 -D_TIME_BITS=64
     "-D__forceinline=inline __attribute__((always_inline))")
   INCS=(-I "$S" -I "$S/src" -I "$S/backend" -I "$S/backend/include"
     -I "$S/platform" -I "$CPP/th08-upstream/src" -I "$CPP/sdl2/include"
     -I "$CPP/sdl2_image/include" -I "$CPP/sdl2_ttf"
     -I /tmp/glstub -I /tmp/ndkreal)
   FORCES=(-include "$CPP/th095_android_port.hpp"
     -include "$S/backend/linux_compat.hpp"
     -include "$S/platform/th095-apis.hpp")
   $Z "${FLAGS[@]}" "${INCS[@]}" "${FORCES[@]}" -c "$file" -o /tmp/clangout/out.o
   ```

   Variants that must all stay green: default (x86_64), `-O2 -g`, and
   `-target aarch64-linux-gnu`. GCC (`g++ -std=c++98 -fms-extensions`) is a
   secondary lane — it fails only on `Controller.cpp`'s `__if_exists`
   (GCC-impossible; the NDK is clang).

### Known traps in the sweep

- **Always `-c -o <path>`**: `zig c++ -fsyntax-only` fails with
  `failed to rename 'tmp/….o' … FileNotFound` (zig's object cache wants a
  real object). Do **not** pass `--cache-dir`/`--global-cache-dir` either —
  `zig c++` rejects them as unknown clang options.
- The `-Wno-*` set mirrors `th095_engine.cmake`'s `target_compile_options`;
  adding `-Wall` will flood with upstream warnings that CI does not treat as
  errors (no `-Werror` on th095; `th18` has its own `-Werror`, untouched).
- Sweep results before the current fixes (for reference): 97/97 clang at
  `-O0` and `-O2`, 97/97 aarch64, 97/97 with real JNI/log headers,
  96/97 g++.

## 6. Other operational traps (learned the hard way)

- **Sandbox resets** wipe `/tmp` and `.venv`, and can revert `HEAD` to the
  base commit. Recover with `git fetch origin arena/3fe41947-th-android-launcher`
  then `git reset --mixed origin/arena/3fe41947-th-android-launcher` —
  **never `reset --hard`** (it would destroy uncommitted work).
- **Contract tests must not read gitignored trees unconditionally** — CI's
  verify job never fetches. `scripts/test_th095_engine_contract.py` is the
  pattern: tree-dependent checks `skipTest` when the tree is absent.
- **Workflow list edits**: a multi-line `run:` block with a shell continuation
  (`\`) breaks instantly if the last item loses its backslash — re-grep the
  list after any edit. Both unittest lists live in `android-release.yml`
  (verify + release jobs) and must stay in sync (currently 12 files each).
- **Editing `.github/workflows/*.xml/yml`**: validate with
  `.venv/bin/python -c "import yaml; yaml.safe_load(open(...))"` and run
  `python3 -m unittest scripts.test_workflow_policy` (it pins allowed
  actions/keys) before pushing.
- **`gh` limits**: dispatch = 403 (user must do it); job logs = blocked;
  annotations API = the only machine-readable failure channel. Annotation
  count per step is small (~10); the first ones carry the `FAILED:` line
  and the diagnostics after it.
- Host-sweep environment gaps (missing Android/NDK headers) are **not** CI
  bugs; conversely a green sweep is not an Android compile — CI is.

## 7. Next steps (in order)

1. **Done:** dry-run #5 (`50857386694` @ `502a3e4`) is green end to end —
   verify ✓, CTest ✓, release ✓, artifact `release-dry-run-apks` (arm64).
2. **Done:** the crash-diagnostics / thcrap-languages / localization
   branch reached green via dry runs #6–#9. #6 (`50876419339`) died in
   `compileReleaseKotlin` — a mangled string literal (`99f84fa`); #7
   (`50880805548`) in `DiagnosticsTest` — two test bugs (`f0b4e65`);
   #8 (`50885973641`) in lint — `SuspiciousIndentation` (`5f1c896`);
   #9 (`50890423950` @ `5f1c896`) green: JVM unit tests (incl.
   `AppLanguageTest` over 30 locales and the new `DiagnosticsTest`),
   lint, signed arm64 APK build + verify + upload. armv7/universal
   still skipped on dry runs (see 4).
   #10 (`50897109737` @ `bfb0ad2`) green after the device-export
   follow-up (`a26f87d` diagnostics pipeline, `bfb0ad2` native stage
   trail): the first on-device TH09.5 death reported only stage
   'validation' with no native crash file, so stages now persist to
   `modern-stage.txt` (Kotlin checkpoints + ten patched WinMain steps)
   and the watchdog snapshot rides in the marker. The next device
   death pinpoints the exact WinMain step; the underlying TH09.5
   startup death is still open until then.
3. Device gameplay verification with the user's own `th095.dat`/`thbgm.dat`
   — rendering, timing, audio, camera loop, lifecycle — before any
   support-table change or "playable" claim. This is the only remaining
   gate for the TH09.5 mandate's "playable" language.
4. A **non-dry** release run builds armv7 + universal (still unproven —
   every dry run skips them) and is the path to a real published version.
5. If a fresh source ZIP is requested, regenerate `th095-android-port.zip`
   + `SHA256SUMS-th095.txt` (the existing ones predate `cc50f4c`+).

## 8. Where things live

| Path | Role |
| --- | --- |
| `android/app/src/main/cpp/th095_engine.cmake` | staging + anchor patches + th095 target (registration: `cpp/CMakeLists.txt` line 28) |
| `android/app/src/main/cpp/th095_android_port.hpp` | force-included port header (`TH095_LAYOUT_RELAXED`) |
| `android/app/src/main/cpp/th095_android_main.cpp` / `th095_stub.cpp` | SDL_main+JNI implementation / no-fetch stub |
| `android/app/src/main/cpp/th095-port/d3d8_compat_gles.cpp` | GLES2 renderer (ES2 depth enum!) |
| `scripts/test_th095_engine_contract.py` | 54 contract tests (both CI unittest lists) |
| `scripts/fetch-eagler-upstream.sh` | pinned sparse fetches (TH095/TH08/TH075/eagler/…) |
| `.github/workflows/debug-native-build.yml` | retired (§3); the release dry run is the triage path |
| `docs/th095-port.md` | port design, required files, controls, honest verification status |
| `reports/th095-engineering-report.md` | 10-item engineering report |
| `THIRD_PARTY_LICENSES/` | MIT texts for th095/th08 upstream + deps.json |
