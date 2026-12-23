# Updater audit

Date: 2026-12-19 (maintenance pass)

## Pipeline traced end to end

The update check was traced through the whole path in
`android/app/src/main/java/org/touhou/android/AppUpdater.kt`:

1. **Trigger** — `UpdateCoordinator` auto-check on app start (24 h cache)
   plus a manual "check for updates" action in Settings.
2. **Discovery** — GET `api.github.com/repos/kilkproduct/TH-Android-Launcher/releases/tags?per_page=40`,
   parsed by `GitHubReleaseParser` into `GithubReleaseAsset` candidates.
3. **Version compare** — `SemVer` parses `vX.Y.Z` (optional `v`, components
   with differing counts, prerelease flags) and converts to the workflow's
   `major*1000000 + minor*1000 + patch` versionCode encoding.
4. **Asset select** — release assets matched against `AppUpdateConfig`
   (`THAL.ARM64-v8a.apk`, `THAL.ARMv7.apk`, `THAL.Universal.apk`,
   `update-manifest.json`, `SHA256SUMS.txt`), with architecture fallback
   rules.
5. **Download** — `ApkDownloader` streams the APK to a temp file with size,
   SHA-256 (manifest or `SHA256SUMS.txt`), and package-identity checks
   before the Android package installer handoff.
6. **State refresh** — `UpdateCheckPolicy` cache stamp + cached release,
   surfaced as `UpdateUiState`.

## Root cause of missed update detection

Two code paths made "the check failed or found nothing usable" look exactly
like "you are up to date", so a newer release could be silently missed:

1. **Ambiguous discovery result.** `GitHubReleaseParser.findLatestStableUpdate`
   returned `null` both when no newer eligible release existed *and* when a
   newer eligible release existed but its metadata/APK asset could not be
   verified (e.g. the per-release metadata fetch failed, or the release had
   no installable asset for this device). The caller could not distinguish
   "genuinely current" from "could not determine".
2. **Failed checks stamped the cache.** The coordinator called
   `recordCheckResult(latest)` even when discovery had failed, which stamped
   the 24 h `lastCheckTime` and evicted any cached release. A transient
   failure (offline, rate-limited, malformed metadata) therefore suppressed
   re-checks for a day, and a manual check mapped the `null` result to
   `UpToDate(true)` — telling the user they were current after a check that
   never actually verified anything.

### Evidence

- `gh release list` shows latest stable **v1.3.0**; its assets (from
  `gh api .../releases/tags/v1.3.0`) are `SHA256SUMS.txt`,
  `THAL.ARM64-v8a.apk`, `THAL.ARMv7.apk`, `THAL.Universal.apk`, and
  `update-manifest.json` — matching `AppUpdateConfig` expectations after
  the existing space/dot normalisation.
- The workflow's stable versionCode encoding matches `SemVer.toVersionCode()`
  (minor/patch < 100 enforced on both sides), and the Gradle fallbacks
  (`1.1.0` / `10100`) apply only to local builds without env/property, so
  CI-installed builds carry the real version.
- With those two givens, the only remaining explanation for a missed update
  is the discovery-failure/cache-stamp behaviour above: the check itself ran
  and reported "up to date" without ever confirming the newest release.

## Fix

The underlying behaviour was changed, not the appearance:

- **Three-way discovery.** `GitHubReleaseParser.discoverLatestStableUpdate`
  now returns a `DiscoveryResult`: `Found` (a verified newer release),
  `UpToDate` (discovery completed and nothing newer is eligible), or
  `Failed` (typed `UpdateFailureKind`: offline, rate-limited, server error,
  client error, invalid response). The old `findLatestStableUpdate` name is
  kept as a wrapper returning the release or `null`. A failure is recorded
  only for eligible newer installable candidates whose metadata failed or
  was unusable; a successfully verified newer release always wins.
  Malformed releases JSON is an invalid-response failure, never "up to date".
- **Failures do not touch the cache.** `UpdateCheckPolicy.applyDiscovery`
  stamps the 24 h cache and evicts/keeps the cached release only on
  `Found`/`UpToDate`. A `Failed` result leaves both the stamp and any cached
  release untouched, so the next launch or manual tap retries immediately.
- **Manual checks are honest.** A manual check that fails now ends in
  `UpdateUiState.Failed` with a user-facing message
  (`settings_update_offline`, `settings_update_rate_limited`,
  `settings_update_server_error`, `settings_update_invalid_response`,
  `settings_update_check_failed`, translated in all 31 locales) instead of
  `UpToDate`. A manual tap during an in-flight check is latched
  (`manualRequested`) rather than swallowed.
- **Bounded retries with backoff.** Transient metadata fetches use
  `fetchWithRetry`: at most 3 attempts, 1 s → 2 s backoff, honouring
  `Retry-After` (delta-seconds and HTTP-date, capped at 30 s). Permanent
  errors (4xx other than 429/quota-403, invalid bodies) are not retried.
  HTTP failures are now typed in `SecureGithubHttp`: I/O errors → offline,
  429 and quota-403 → rate-limited, 5xx → server error.
- **Diagnostics (local only).** Failed checks record a
  `DiagnosticIncident` of the new `UPDATE_CHECK_FAILURE` category when
  developer mode is on — the same local-only retention as other incidents;
  no tokens, PII, or telemetry leave the device.
- **Downloader cleanup.** Regression tests cover a stream dying mid-download
  and an open failing for space: the partial/temp file is always removed and
  no install is attempted from an incomplete file.

Version comparison itself was already numeric and component-aware
(`SemVer`); new tests pin the edges: optional `v`, differing component
counts, prerelease ordering, and malformed/missing versions never comparing
equal to a real release and never throwing.

## What was *not* changed

- The existing networking stack (`SecureGithubHttp`, `HttpURLConnection`) —
  no new dependencies.
- The install handoff: the downloaded APK is verified (size, SHA-256 from
  manifest or `SHA256SUMS.txt`, package identity) before the system
  installer is invoked, and success is only reported once Android confirms
  it. Architecture is never silently substituted: if the device's APK asset
  is missing, discovery fails rather than installing a different ABI.
- Check cadence: still one automatic check per 24 h plus manual checks; no
  polling was added.
