# Updater testing

Date: 2026-12-19 (maintenance pass)

All updater tests are deterministic unit tests with mock/fake fixtures —
no live GitHub calls. They live in
`android/app/src/test/java/org/touhou/android/AppUpdateTest.kt` and run
under the normal `testReleaseUnitTest` task in CI.

## Regression coverage for the root cause

The missed-update bug was: a failed/empty discovery was indistinguishable
from "genuinely up to date", and it stamped the 24 h cache. These tests pin
the fix:

- `discoveryFailsWhenEligibleReleaseMetadataFetchFails` — a newer eligible
  release whose metadata fetch fails yields `DiscoveryResult.Failed`
  (not `UpToDate`), so the user is told the check failed.
- `genuineUpToDateOnlyWhenDiscoveryCompletesWithNothingNewer` — an
  honestly completed scan with no newer eligible release is the only path
  to `UpToDate`.
- `failedDiscoveryLeavesCacheStampAndCachedReleaseUntouched` — a `Failed`
  discovery changes neither `lastCheckTime` nor the cached release, so the
  next launch retries instead of waiting 24 h.
- `malformedReleasesJsonIsInvalidResponseNotUpToDate` — unparseable
  releases JSON is `Failed(INVALID_RESPONSE)`.

## Parser and version comparison

- `SemVer` edges: optional `v` prefix, differing component counts
  (`1.3` vs `1.3.0` vs `1.3.1`), prerelease ordering (numeric identifiers
  compare numerically; prerelease < release), malformed/missing versions
  are ineligible and never compare equal to a real version.
- Release filtering: drafts and prereleases excluded; asset selection by
  device ABI with space/dot name normalisation; checksum resolution falls
  back from `update-manifest.json` to `SHA256SUMS.txt` when the manifest
  fetch fails (`checksumFallbackWhenManifestFetchFails`-style fixtures).
- No lexicographic version comparison anywhere: `2.0.0` > `1.99.99`,
  `1.10.0` > `1.9.0`.

## Retries and rate limiting

- Transient failures retry with bounded backoff (1 s → 2 s, 3 attempts max).
- `Retry-After` (delta-seconds and HTTP-date) overrides the delay, capped
  at 30 s.
- Permanent failures (client errors, invalid bodies) are not retried.
- HTTP mapping: I/O → offline, 429 → rate-limited, quota-403 → rate-limited,
  5xx → server error.
- After retries are exhausted the result is `Failed` with the typed kind —
  never `UpToDate`.

## Downloader

- A stream dying mid-download removes the partial file and attempts no
  install (`downloaderCleansUpWhenStreamDiesMidDownload`).
- An open failing for space leaves no file behind
  (`downloaderLeavesNoFileWhenOpenFailsForSpace`).
- Size/SHA-256/package-identity verification gates the install handoff;
  integrity is never claimed when no checksum source is available.

## Running

- CI / final dry-run: `testReleaseUnitTest` (Android unit tests;
  `AppLanguageTest` also guards strings parity across all 31 locales —
  the updater pass added 5 `settings_update_*` keys everywhere).
- Executing the Android unit tests requires a JDK + Android SDK; when the
  maintainer sandbox lacks them, the tests are proven by the CI dry-run
  instead (see `verification-before-completion`). The Python contract
  suites in `scripts/test_*.py` and `scripts/kotlin_compilation_check.py`
  run anywhere and must pass before requesting the dry-run.
