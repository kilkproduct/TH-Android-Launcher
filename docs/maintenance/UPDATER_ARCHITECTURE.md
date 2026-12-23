# Updater architecture

How the in-app updater works after the 2026-12-19 maintenance pass.
Scope: discovery, version comparison, download, and install handoff in
`android/app/src/main/java/org/touhou/android/AppUpdater.kt`, wired into
the UI by `UpdateCoordinator`.

## Discovery

- Endpoint: `GET /repos/kilkproduct/TH-Android-Launcher/releases/tags?per_page=40`
  on `api.github.com`, via `SecureGithubHttp` (pinned TLS, typed failures).
- Filtering: drafts and prereleases are excluded by `GitHubReleaseParser`;
  only stable releases with a parseable version are eligible.
- Per eligible newer release, the parser fetches the release detail and
  selects an installable asset for the device ABI. A verified newer release
  is a `Found`; completing the scan with nothing newer eligible is
  `UpToDate`; any failure to *determine* the latest state (network, HTTP,
  malformed JSON, unusable metadata for the newest eligible candidate) is
  `Failed` with a typed `UpdateFailureKind` (`OFFLINE`, `RATE_LIMITED`,
  `SERVER_ERROR`, `CLIENT_ERROR`, `INVALID_RESPONSE`).
- An empty or partially unusable response is **never** reported as
  up-to-date: `UpToDate` requires a completed, parseable discovery that
  found no newer eligible release.

## Version comparison

`SemVer` is numeric and component-aware:

- Optional leading `v`; missing trailing components count as 0, so
  `1.3` == `1.3.0` and `1.3.1` > `1.3`.
- Prereleases sort below their release (`1.3.0-rc1` < `1.3.0`); numeric
  prerelease identifiers compare numerically, not lexicographically.
- Malformed or missing versions never compare equal to a real release and
  never throw — they make the release ineligible.
- `SemVer.toVersionCode()` is `major * 1_000_000 + minor * 1_000 + patch`,
  matching the CI workflow's stable encoding (minor/patch < 100).

## Cache and freshness

`UpdateCheckPolicy` holds `lastCheckTime` and the cached release:

- Automatic checks run at most once per 24 h.
- Only a *successful* discovery (`Found`/`UpToDate`) stamps the cache —
  `applyDiscovery` is the single place that does this. `Failed` leaves the
  stamp and the cached release untouched, so the next launch retries.
- A manual ("check now") request bypasses the 24 h gate; if a check is
  already in flight, the manual intent is latched (`manualRequested`) and
  honoured when the in-flight check completes, instead of being dropped.

## Retries and rate limiting

Metadata fetches go through `fetchWithRetry`:

- At most 3 attempts for transient failures (offline, 5xx, 429).
- Backoff 1 s → 2 s between attempts; a `Retry-After` header (delta-seconds
  or HTTP-date) overrides the delay, capped at 30 s.
- Permanent failures (other 4xx, invalid response bodies) are not retried.
- HTTP status mapping in `SecureGithubHttp`: I/O error → `OFFLINE` with an
  "offline" hint; 429 → `RATE_LIMITED`; 403 with rate-limit/quota signals or
  `Retry-After` → `RATE_LIMITED`; 5xx → `SERVER_ERROR`; other 4xx →
  `CLIENT_ERROR`.

There is no background polling: checks happen on app start (cache-gated)
and on explicit user action.

## User-visible states

`UpdateUiState` distinguishes: not-checked, checking, update-available,
up-to-date, failed (with a kind-specific message), and the download/install
states. The Settings updates card surfaces the failure message for the
`Failed` state via the `settings_update_*` strings. A failed check is never
displayed as "up to date".

## Download and integrity

`ApkDownloader` streams the selected asset to a temp file and verifies:

- expected size (when known),
- SHA-256 against `update-manifest.json`, falling back to `SHA256SUMS.txt`,
- package identity of the downloaded APK.

If verification data is unavailable the download does not fabricate a check:
the manifest/SHA256SUMS sources are the integrity evidence. A stream that
dies mid-download or an open that fails (e.g. no space) removes the partial
file; no install is attempted from an incomplete download.

## Install handoff

Only a fully verified APK reaches the Android package installer. The
updater never bypasses install security prompts and never reports install
success before Android confirms it. The device ABI asset is selected
explicitly; if it is missing from the release, discovery fails
(`Failed`) rather than silently substituting a different architecture.

## Diagnostics

With developer mode on, a failed check records a local
`DiagnosticIncident` (`UPDATE_CHECK_FAILURE` category) with the failure
kind and a short message. Diagnostics stay on-device under the existing
retention limits; nothing is uploaded, and no tokens or personal data are
included.
