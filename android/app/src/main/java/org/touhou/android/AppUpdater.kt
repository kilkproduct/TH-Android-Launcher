package org.touhou.android

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared in-app APK updater backed by GitHub Releases.
 *
 * Security & lifecycle invariants:
 * - Runs asynchronously off the UI thread; never blocks startup or runs in game processes.
 * - Accepts only stable SemVer (MAJOR.MINOR.PATCH) releases; drafts, prereleases,
 *   downgrades, and equal versions are always rejected.
 * - Enforces HTTPS-only downloads restricted to trusted GitHub release hosts.
 * - Verifies downloaded APK SHA-256 (constant-time), applicationId, versionCode (> installed),
 *   and signing certificate SHA-256 against the currently installed package before invoking
 *   Android's package installer.
 * - Caches checks for 24 hours and postpones "Later" reminders for 24 hours.
 */
object AppUpdateConfig {
    const val GITHUB_OWNER = "kilkproduct"
    const val GITHUB_REPO = "TH-Android-Launcher"
    const val RELEASES_API_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=10"
    const val MANIFEST_ASSET_NAME = "update-manifest.json"
    const val CHECKSUMS_ASSET_NAME = "SHA256SUMS.txt"
    /**
     * Names the three APK variants are published under.
     *
     * GitHub rewrites spaces in an uploaded asset's filename to dots, so the APK
     * the release job stages as `THAL ARM64-v8a.apk` is served from
     * `THAL.ARM64-v8a.apk` and appears under that name in the Releases API. The
     * constants are the published spellings; [apkNamesForAbi] also accepts the
     * pre-sanitisation spellings and the names older releases used, because a
     * cached release record or an older release may carry any of them.
     */
    const val ARM64_APK_NAME = "THAL.ARM64-v8a.apk"
    const val ARM7_APK_NAME = "THAL.ARMv7.apk"
    const val UNIVERSAL_APK_NAME = "THAL.Universal.apk"

    /**
     * APK asset names released before the three variants were split. They are one
     * loosely named APK, so any of them can stand in for any ABI.
     */
    private val LEGACY_APK_NAMES = listOf(
        "TH Android Launcher.apk",
        "TH.Android.Launcher.apk",
        "TH-Android-Launcher.apk",
        "Touhou-Native-Android-Universal.apk",
    )

    /**
     * Folds the spelling differences an asset name can arrive with.
     *
     * The API and the checksum file disagree about spaces and dots for the same
     * file (`THAL ARM64-v8a.apk` versus `THAL.ARM64-v8a.apk`), so comparisons
     * normalise both sides instead of assuming one spelling.
     */
    fun normalizeAssetName(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[\\s.]+"), ".")

    /**
     * Asset names that can satisfy an update for [installedAbi], most specific
     * first. The device's own variant always outranks the universal build, which
     * outranks the names releases shipped before the variants were split.
     */
    fun apkNamesForAbi(installedAbi: String): List<String> = when {
        installedAbi.startsWith("arm64") -> listOf(
            ARM64_APK_NAME,
            "THAL ARM64-v8a.apk",
            "THAL.ARM64.apk",
            UNIVERSAL_APK_NAME,
            "THAL Universal.apk",
        ) + LEGACY_APK_NAMES
        installedAbi.startsWith("armeabi") -> listOf(
            ARM7_APK_NAME,
            "THAL ARMv7.apk",
            UNIVERSAL_APK_NAME,
            "THAL Universal.apk",
        ) + LEGACY_APK_NAMES
        else -> listOf(
            UNIVERSAL_APK_NAME,
            "THAL Universal.apk",
        ) + LEGACY_APK_NAMES
    }

    /** Maps the device's primary supported ABI to the APK variant name for updates. */
    fun apkNameForInstalledAbi(): String {
        val supportedAbis = Build.SUPPORTED_ABIS
        val primaryAbi = if (supportedAbis.isNotEmpty()) supportedAbis[0] else Build.CPU_ABI
        return when {
            primaryAbi.startsWith("arm64") -> ARM64_APK_NAME
            primaryAbi.startsWith("armeabi") -> ARM7_APK_NAME
            else -> UNIVERSAL_APK_NAME
        }
    }
    const val CACHE_WINDOW_MS = 24L * 60L * 60L * 1000L
    const val POSTPONE_WINDOW_MS = 24L * 60L * 60L * 1000L
    const val MAX_APK_BYTES = 512L * 1024L * 1024L // 512 MiB hard cap
    const val MAX_METADATA_BYTES = 512 * 1024 // 512 KiB cap for JSON/checksum fetches
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 20_000
    const val MAX_REDIRECTS = 5
    const val FILE_PROVIDER_AUTHORITY_SUFFIX = ".fileprovider"

    val TRUSTED_DOWNLOAD_HOSTS: Set<String> = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )
}

/** Strict stable Semantic Version (`MAJOR.MINOR.PATCH`). Rejects prereleases and build suffixes. */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"

    /**
     * Monotonic Android `versionCode` encoding for SemVer versions where minor/patch < 100.
     * Example: 1.0.0 -> 10000, 1.2.3 -> 10203, 2.0.0 -> 20000.
     */
    fun toVersionCode(): Long = major.toLong() * 10_000L + minor.toLong() * 100L + patch.toLong()

    companion object {
        private val STRICT_STABLE = Regex("^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")
        private val LOOSE_PREFIX = Regex("^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:[-+].*)?$")

        /**
         * Parses a strictly stable release version tag (e.g. "v1.2.3" or "1.2.3").
         * Returns null for prereleases ("1.2.3-rc.1"), build metadata, or malformed strings.
         */
        fun parseStable(raw: String?): SemVer? {
            if (raw.isNullOrBlank()) return null
            val match = STRICT_STABLE.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            return SemVer(major, minor, patch)
        }

        /**
         * Parses the locally installed versionName, tolerating legacy debug suffixes such as
         * "0.2.0-phase3-debug" so older installs can still upgrade cleanly to stable 1.0.0+.
         */
        fun parseInstalled(raw: String?): SemVer? {
            if (raw.isNullOrBlank()) return null
            val match = LOOSE_PREFIX.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            return SemVer(major, minor, patch)
        }
    }
}

/** Verified candidate update release metadata. */
data class UpdateRelease(
    val version: SemVer,
    val versionCode: Long?,
    val apkName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val releaseNotes: String,
    val htmlUrl: String = "",
) {
    fun isNewerThan(installedVersion: SemVer, installedVersionCode: Long): Boolean {
        if (version <= installedVersion) return false
        if (versionCode != null && versionCode <= installedVersionCode) return false
        return true
    }

    fun toJson(): JSONObject = JSONObject()
        .put("versionName", version.toString())
        .put("versionCode", versionCode ?: JSONObject.NULL)
        .put("apkName", apkName)
        .put("apkUrl", apkUrl)
        .put("sha256", sha256)
        .put("sizeBytes", sizeBytes)
        .put("releaseNotes", releaseNotes)
        .put("htmlUrl", htmlUrl)

    companion object {
        fun fromJson(obj: JSONObject?): UpdateRelease? {
            if (obj == null) return null
            val ver = SemVer.parseStable(obj.optString("versionName", "")) ?: return null
            val apkName = obj.optString("apkName", "").trim()
            val apkUrl = obj.optString("apkUrl", "").trim()
            val sha256 = obj.optString("sha256", "").trim().lowercase(Locale.US)
            val sizeBytes = obj.optLong("sizeBytes", -1L)
            if (apkName.isEmpty() || !isTrustedHttpsUrl(apkUrl) || !isValidSha256Hex(sha256)) {
                return null
            }
            if (sizeBytes <= 0L || sizeBytes > AppUpdateConfig.MAX_APK_BYTES) return null
            val vc = if (obj.isNull("versionCode")) null else obj.optLong("versionCode", -1L).takeIf { it > 0L }
            return UpdateRelease(
                version = ver,
                versionCode = vc,
                apkName = apkName,
                apkUrl = apkUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes,
                releaseNotes = obj.optString("releaseNotes", "").trim(),
                htmlUrl = obj.optString("htmlUrl", "").trim(),
            )
        }
    }
}

/** UI-facing state machine for the update prompt and Settings panel. */
sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val checkedManually: Boolean) : UpdateUiState()
    data class Available(val release: UpdateRelease) : UpdateUiState()
    data class Downloading(
        val release: UpdateRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateUiState()
    data class Verifying(val release: UpdateRelease) : UpdateUiState()
    data class PermissionRequired(val release: UpdateRelease, val verifiedApkPath: String) : UpdateUiState()
    data class ReadyToInstall(val release: UpdateRelease, val verifiedApkPath: String) : UpdateUiState()
    data class Failed(val message: String, val release: UpdateRelease? = null) : UpdateUiState()
}

/** Injectable clock for deterministic cache & postponement unit tests. */
fun interface UpdateClock {
    fun nowMs(): Long
}

/** Key-value store abstraction backing 24-hour cache & "Later" postponement. */
interface UpdateStore {
    fun getLong(key: String, defaultValue: Long): Long
    fun putLong(key: String, value: Long)
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
}

class SharedPrefsUpdateStore(private val prefs: SharedPreferences) : UpdateStore {
    override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)
    override fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String?) {
        prefs.edit().putString(key, value).apply()
    }
}

/**
 * Enforces the 24-hour check cache and 24-hour "Later" postponement rules.
 */
class UpdateCheckPolicy(
    private val store: UpdateStore,
    private val clock: UpdateClock = UpdateClock { System.currentTimeMillis() },
    private val cacheWindowMs: Long = AppUpdateConfig.CACHE_WINDOW_MS,
    private val postponeWindowMs: Long = AppUpdateConfig.POSTPONE_WINDOW_MS,
) {
    fun shouldSkipNetworkCheck(force: Boolean): Boolean {
        if (force) return false
        val lastCheck = store.getLong(KEY_LAST_CHECK_MS, 0L)
        if (lastCheck <= 0L) return false
        val elapsed = clock.nowMs() - lastCheck
        return elapsed in 0 until cacheWindowMs
    }

    fun isPostponed(release: UpdateRelease): Boolean {
        val until = store.getLong(KEY_POSTPONED_UNTIL_MS, 0L)
        val postponedVer = store.getString(KEY_POSTPONED_VERSION)
        if (until <= clock.nowMs()) return false
        // If an even newer version was released after the user tapped Later, allow prompting.
        val parsedPostponed = SemVer.parseStable(postponedVer) ?: return true
        return release.version <= parsedPostponed
    }

    fun postpone(release: UpdateRelease) {
        store.putLong(KEY_POSTPONED_UNTIL_MS, clock.nowMs() + postponeWindowMs)
        store.putString(KEY_POSTPONED_VERSION, release.version.toString())
    }

    fun recordCheckResult(release: UpdateRelease?) {
        store.putLong(KEY_LAST_CHECK_MS, clock.nowMs())
        store.putString(KEY_CACHED_RELEASE_JSON, release?.toJson()?.toString())
    }

    /**
     * Records a check that completed successfully -- a release found, or a
     * genuine "nothing newer". Failed checks never reach this: stamping the
     * cache window on failure (and evicting a cached release with null) is
     * what used to hide later releases for a full day after one flaky check.
     */
    fun recordSuccessfulCheck(release: UpdateRelease?) = recordCheckResult(release)

    /** Applies a discovery outcome to the cache. [DiscoveryResult.Failed] touches nothing. */
    fun applyDiscovery(result: DiscoveryResult) {
        when (result) {
            is DiscoveryResult.Found -> recordSuccessfulCheck(result.release)
            DiscoveryResult.UpToDate -> recordSuccessfulCheck(null)
            is DiscoveryResult.Failed -> Unit
        }
    }

    fun cachedRelease(): UpdateRelease? {
        val raw = store.getString(KEY_CACHED_RELEASE_JSON) ?: return null
        return runCatching { UpdateRelease.fromJson(JSONObject(raw)) }.getOrNull()
    }

    companion object {
        const val KEY_LAST_CHECK_MS = "update_last_check_ms"
        const val KEY_CACHED_RELEASE_JSON = "update_cached_release_json"
        const val KEY_POSTPONED_UNTIL_MS = "update_postponed_until_ms"
        const val KEY_POSTPONED_VERSION = "update_postponed_version"
    }
}

/** Validates that a URL uses HTTPS and points only to trusted GitHub release hosts. */
fun isTrustedHttpsUrl(rawUrl: String): Boolean {
    if (rawUrl.isBlank()) return false
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    if (!"https".equals(uri.scheme, ignoreCase = true)) return false
    val host = uri.host?.lowercase(Locale.US) ?: return false
    return host in AppUpdateConfig.TRUSTED_DOWNLOAD_HOSTS
}

fun isValidSha256Hex(raw: String): Boolean {
    if (raw.length != 64) return false
    for (ch in raw) {
        val ok = (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
        if (!ok) return false
    }
    return true
}

/** Why an update check could not complete. Kept distinct so the UI never
 *  has to present a network failure as "you are up to date". */
enum class UpdateFailureKind {
    /** No route to the server: offline, DNS, refused, timed out mid-request. */
    OFFLINE,
    /** GitHub asked us to slow down (HTTP 429, or 403 with an exhausted quota). */
    RATE_LIMITED,
    /** GitHub answered with a 5xx. */
    SERVER_ERROR,
    /** GitHub answered with any other non-success status (404, other 4xx). */
    CLIENT_ERROR,
    /** The response arrived but was not usable (bad JSON, unusable metadata). */
    INVALID_RESPONSE,
    UNKNOWN,
}

/** An update-check failure with its kind attached. Still an [IOException], so
 *  existing `catch (IOException)` paths (the APK downloader) keep working. */
class UpdateHttpException(
    val kind: UpdateFailureKind,
    val httpCode: Int = -1,
    val retryAfterMs: Long = -1L,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Outcome of scanning the releases list: found, genuinely none newer, or a
 *  named failure. The third case is the one the old pipeline collapsed into
 *  "up to date" whenever a metadata fetch hiccuped. */
sealed class DiscoveryResult {
    data class Found(val release: UpdateRelease) : DiscoveryResult()
    data object UpToDate : DiscoveryResult()
    data class Failed(val kind: UpdateFailureKind, val httpCode: Int = -1) : DiscoveryResult()
}

/**
 * Runs [fetch] with bounded retries for transient failures only: at most
 * [MAX_ATTEMPTS] tries, exponential backoff (1s, 2s), honouring a server's
 * Retry-After (capped). Permanent errors (4xx client failures, invalid
 * responses) are never retried.
 */
internal fun fetchWithRetry(
    fetch: () -> String,
    sleeper: (Long) -> Unit = { Thread.sleep(it) },
): String {
    var attempt = 0
    while (true) {
        try {
            return fetch()
        } catch (e: UpdateHttpException) {
            attempt++
            val retryable = e.kind == UpdateFailureKind.OFFLINE ||
                e.kind == UpdateFailureKind.RATE_LIMITED ||
                e.kind == UpdateFailureKind.SERVER_ERROR
            if (!retryable || attempt >= MAX_ATTEMPTS) throw e
            val backoffMs = if (e.retryAfterMs > 0L) {
                minOf(e.retryAfterMs, MAX_RETRY_AFTER_MS)
            } else {
                BASE_BACKOFF_MS shl (attempt - 1)
            }
            try {
                sleeper(backoffMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
        }
    }
}

private const val MAX_ATTEMPTS = 3
private const val BASE_BACKOFF_MS = 1_000L
private const val MAX_RETRY_AFTER_MS = 30_000L

/** Abstraction for fetching small UTF-8 metadata documents over HTTPS. */
fun interface TextHttpFetcher {
    fun fetchText(url: String): String
}

/**
 * Parses GitHub Releases API responses and release manifests to find the newest valid
 * stable release strictly greater than the installed version.
 */
object GitHubReleaseParser {

    /**
     * Parses `SHA256SUMS.txt` lines (`<64-hex>  <filename>`) into a filename -> sha256 map.
     */
    fun parseSha256Sums(content: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) continue
            val hash = parts[0].lowercase(Locale.US)
            val fileName = parts[1].removePrefix("*").substringAfterLast('/')
            if (isValidSha256Hex(hash) && fileName.isNotEmpty()) {
                out[fileName] = hash
            }
        }
        return out
    }

    /**
     * Parses `update-manifest.json` produced by the release workflow.
     *
     * @param installedAbi the ABI of the currently installed app ("arm64-v8a", "armeabi-v7a", etc.).
     *   Used to select the matching variant from the multi-variant manifest.
     */
    fun parseManifestJson(
        manifestJson: String,
        installedAbi: String,
        fallbackReleaseNotes: String = "",
        fallbackHtmlUrl: String = "",
    ): UpdateRelease? {
        val obj = runCatching { JSONObject(manifestJson) }.getOrNull() ?: return null
        val version = SemVer.parseStable(obj.optString("versionName", "")) ?: return null
        val vc = if (obj.isNull("versionCode")) null else obj.optLong("versionCode", -1L).takeIf { it > 0L }

        // Select the ABI key matching the installed app.
        val abiKey = when {
            installedAbi.startsWith("arm64") -> "arm64-v8a"
            installedAbi.startsWith("armeabi") -> "armeabi-v7a"
            else -> "universal"
        }

        val variantObj = obj.optJSONObject("apks")?.optJSONObject(abiKey) ?: return null
        val apkName = variantObj.optString("name", "").trim()
        val apkUrl = variantObj.optString("url", "").trim()
        val sha256 = variantObj.optString("sha256", "").trim().lowercase(Locale.US)
        val sizeBytes = variantObj.optLong("sizeBytes", -1L)
        if (!apkName.endsWith(".apk", ignoreCase = true)) return null
        if (!isTrustedHttpsUrl(apkUrl) || !isValidSha256Hex(sha256)) return null
        if (sizeBytes <= 0L || sizeBytes > AppUpdateConfig.MAX_APK_BYTES) return null
        val notes = obj.optString("releaseNotes", "").trim().ifEmpty { fallbackReleaseNotes.trim() }
        val htmlUrl = obj.optString("htmlUrl", "").trim().ifEmpty { fallbackHtmlUrl.trim() }
        return UpdateRelease(
            version = version,
            versionCode = vc,
            apkName = apkName,
            apkUrl = apkUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            releaseNotes = notes,
            htmlUrl = htmlUrl,
        )
    }

    /**
     * Selects the newest stable release from a GitHub Releases API JSON array.
     *
     * Rules enforced:
     * - Ignores drafts (`draft == true`) and prereleases (`prerelease == true`).
     * - Ignores tags that are not strict stable SemVer (`MAJOR.MINOR.PATCH`).
     * - Prefers `update-manifest.json` (which is uploaded ONLY after the APK is live),
     *   and falls back to `SHA256SUMS.txt` plus the release's APK asset when present.
     * - Matches asset names across the space/dot spellings GitHub stores filenames
     *   under, and prefers the device's own ABI variant over the universal build.
     * - Rejects releases without a valid 64-hex SHA-256 checksum or trusted HTTPS APK URL.
     * - Reports the highest stable release strictly newer than
     *   `(installedVersion, installedVersionCode)` as [DiscoveryResult.Found],
     *   [DiscoveryResult.UpToDate] when every newer candidate is genuinely absent,
     *   and [DiscoveryResult.Failed] when an otherwise-eligible release could not
     *   be verified (a metadata fetch failed, or its metadata was unusable). A
     *   found release always wins over recorded failures from other releases.
     */
    fun discoverLatestStableUpdate(
        releasesArrayJson: String,
        installedVersion: SemVer,
        installedVersionCode: Long,
        installedAbi: String,
        fetcher: TextHttpFetcher,
    ): DiscoveryResult {
        val array = runCatching { JSONArray(releasesArrayJson) }.getOrNull()
            ?: return DiscoveryResult.Failed(UpdateFailureKind.INVALID_RESPONSE)
        var best: UpdateRelease? = null
        var firstFailure: DiscoveryResult.Failed? = null

        fun noteFailure(kind: UpdateFailureKind, httpCode: Int = -1) {
            if (firstFailure == null) firstFailure = DiscoveryResult.Failed(kind, httpCode)
        }

        for (i in 0 until array.length()) {
            val rel = array.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            if (rel.optBoolean("prerelease", false)) continue

            val tagVersion = SemVer.parseStable(rel.optString("tag_name", "")) ?: continue
            if (tagVersion <= installedVersion) continue
            if (best != null && tagVersion <= best.version) continue

            val assets = rel.optJSONArray("assets") ?: continue
            val releaseNotes = rel.optString("body", "").trim()
            val htmlUrl = rel.optString("html_url", "").trim()

            var manifestUrl: String? = null
            var checksumsUrl: String? = null
            val apkAssets = ArrayList<ApkAsset>()

            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                val name = asset.optString("name", "").trim()
                val url = asset.optString("browser_download_url", "").trim()
                val size = asset.optLong("size", -1L)
                if (!isTrustedHttpsUrl(url)) continue
                when (name) {
                    AppUpdateConfig.MANIFEST_ASSET_NAME -> manifestUrl = url
                    AppUpdateConfig.CHECKSUMS_ASSET_NAME -> checksumsUrl = url
                    else -> if (name.endsWith(".apk", ignoreCase = true)) {
                        apkAssets += ApkAsset(name, url, size)
                    }
                }
            }

            // Require an APK asset this device can install, so partial or unfinished
            // releases are never offered. Matching folds the space/dot spelling
            // difference GitHub introduces when it stores an uploaded filename.
            val apk = selectApkAsset(apkAssets, installedAbi) ?: continue
            val apkName = apk.name
            val apkUrl = apk.url
            val apkSize = apk.size
            if (apkSize <= 0L || apkSize > AppUpdateConfig.MAX_APK_BYTES) continue

            var candidate: UpdateRelease? = null
            var metadataUnusable = false
            if (manifestUrl != null) {
                val manifestBody = try {
                    fetcher.fetchText(manifestUrl)
                } catch (e: UpdateHttpException) {
                    noteFailure(e.kind, e.httpCode)
                    null
                } catch (_: IOException) {
                    noteFailure(UpdateFailureKind.UNKNOWN)
                    null
                }
                if (manifestBody != null) {
                    val parsed = parseManifestJson(manifestBody, installedAbi, releaseNotes, htmlUrl)
                    // Cross-check manifest version and APK name against the release tag and
                    // the live asset, so stale or mismatched metadata cannot be offered.
                    if (parsed != null &&
                        parsed.version == tagVersion &&
                        AppUpdateConfig.normalizeAssetName(parsed.apkName) ==
                        AppUpdateConfig.normalizeAssetName(apkName)
                    ) {
                        candidate = parsed
                    } else {
                        metadataUnusable = true
                    }
                }
            }

            if (candidate == null && checksumsUrl != null) {
                val sumsBody = try {
                    fetcher.fetchText(checksumsUrl)
                } catch (e: UpdateHttpException) {
                    noteFailure(e.kind, e.httpCode)
                    null
                } catch (_: IOException) {
                    noteFailure(UpdateFailureKind.UNKNOWN)
                    null
                }
                val expectedSha = sumsBody?.let { lookupChecksum(parseSha256Sums(it), apkName) }
                if (expectedSha != null) {
                    candidate = UpdateRelease(
                        version = tagVersion,
                        versionCode = tagVersion.toVersionCode(),
                        apkName = apkName,
                        apkUrl = apkUrl,
                        sha256 = expectedSha,
                        sizeBytes = apkSize,
                        releaseNotes = releaseNotes,
                        htmlUrl = htmlUrl,
                    )
                } else if (sumsBody != null) {
                    metadataUnusable = true
                }
            }

            if (candidate == null && firstFailure == null &&
                metadataUnusable && (manifestUrl != null || checksumsUrl != null)
            ) {
                // The release is newer and installable, and it carries metadata,
                // but the metadata does not verify. That is a broken response,
                // not evidence the user is up to date.
                noteFailure(UpdateFailureKind.INVALID_RESPONSE)
            }

            if (candidate != null && candidate.isNewerThan(installedVersion, installedVersionCode)) {
                if (best == null || candidate.version > best.version) {
                    best = candidate
                }
            }
        }
        val found = best
        return when {
            found != null -> DiscoveryResult.Found(found)
            firstFailure != null -> firstFailure!!
            else -> DiscoveryResult.UpToDate
        }
    }

    /** Backwards-compatible view of [discoverLatestStableUpdate]: the release, or null. */
    fun findLatestStableUpdate(
        releasesArrayJson: String,
        installedVersion: SemVer,
        installedVersionCode: Long,
        installedAbi: String,
        fetcher: TextHttpFetcher,
    ): UpdateRelease? =
        (discoverLatestStableUpdate(releasesArrayJson, installedVersion, installedVersionCode, installedAbi, fetcher)
            as? DiscoveryResult.Found)?.release

    /** One `.apk` asset of a release, as the API describes it. */
    private class ApkAsset(val name: String, val url: String, val size: Long)

    /**
     * Index of the asset to offer a device whose primary ABI is [installedAbi], or
     * null when the release has no installable APK.
     *
     * Matching goes name by name in preference order rather than by whichever
     * asset the API happens to list first, so an ARM64 device is never handed the
     * universal build while its own variant is available.
     */
    private fun preferredApkIndex(assetNames: List<String>, installedAbi: String): Int? {
        val wanted = AppUpdateConfig.apkNamesForAbi(installedAbi).map(AppUpdateConfig::normalizeAssetName)
        for (target in wanted) {
            val index = assetNames.indexOfFirst {
                AppUpdateConfig.normalizeAssetName(it) == target
            }
            if (index >= 0) return index
        }
        return null
    }

    private fun selectApkAsset(assets: List<ApkAsset>, installedAbi: String): ApkAsset? =
        preferredApkIndex(assets.map { it.name }, installedAbi)?.let { assets[it] }

    /**
     * The checksum recorded for [apkName], accepting the space/dot spellings the
     * same file can be published under.
     */
    private fun lookupChecksum(sums: Map<String, String>, apkName: String): String? =
        sums[apkName] ?: sums.entries
            .firstOrNull {
                AppUpdateConfig.normalizeAssetName(it.key) == AppUpdateConfig.normalizeAssetName(apkName)
            }
            ?.value
}

/** Package metadata extracted from an APK archive or installed package. */
data class ApkIdentity(
    val packageName: String,
    val versionCode: Long,
    val signingCertSha256s: Set<String>,
)

/** Abstraction over Android PackageManager so verification logic is 100% unit-testable. */
interface ApkPackageInspector {
    fun inspectInstalled(): ApkIdentity?
    fun inspectArchive(apkFile: File): ApkIdentity?
}

/** Android PackageManager implementation of [ApkPackageInspector]. */
class AndroidApkPackageInspector(private val context: Context) : ApkPackageInspector {
    override fun inspectInstalled(): ApkIdentity? {
        val pm = context.packageManager
        val info = getPackageInfoCompat(pm, context.packageName) ?: return null
        return toIdentity(info)
    }

    override fun inspectArchive(apkFile: File): ApkIdentity? {
        val pm = context.packageManager
        val info = getArchiveInfoCompat(pm, apkFile.absolutePath) ?: return null
        return toIdentity(info)
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoCompat(pm: PackageManager, pkg: String): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getArchiveInfoCompat(pm: PackageManager, apkPath: String): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkPath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun toIdentity(info: PackageInfo): ApkIdentity? {
        val pkgName = info.packageName ?: return null
        val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        val certs = LinkedHashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            val sigs = when {
                signingInfo == null -> emptyArray()
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners ?: emptyArray()
                else -> signingInfo.signingCertificateHistory
                    ?: signingInfo.apkContentsSigners
                    ?: emptyArray()
            }
            for (sig in sigs) {
                certs += sha256Hex(sig.toByteArray())
            }
        } else {
            info.signatures?.forEach { sig ->
                certs += sha256Hex(sig.toByteArray())
            }
        }
        return ApkIdentity(pkgName, vc, certs)
    }
}

sealed class VerificationResult {
    data object Valid : VerificationResult()
    data class Rejected(val reason: String) : VerificationResult()
}

/**
 * Verifies a downloaded APK's cryptographic hash, package identity, version monotonicity,
 * and signing certificate match before passing it to Android's package installer.
 */
object ApkIntegrityVerifier {

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    fun constantTimeHexEquals(a: String, b: String): Boolean {
        val normA = a.trim().lowercase(Locale.US)
        val normB = b.trim().lowercase(Locale.US)
        if (!isValidSha256Hex(normA) || !isValidSha256Hex(normB)) return false
        return MessageDigest.isEqual(
            normA.toByteArray(Charsets.US_ASCII),
            normB.toByteArray(Charsets.US_ASCII),
        )
    }

    fun verifyDownloadedApk(
        apkFile: File,
        expectedSha256: String,
        inspector: ApkPackageInspector,
    ): VerificationResult {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return VerificationResult.Rejected("Downloaded APK file is missing or empty.")
        }
        if (apkFile.length() > AppUpdateConfig.MAX_APK_BYTES) {
            return VerificationResult.Rejected("Downloaded APK exceeds the maximum allowed size.")
        }
        if (!isValidSha256Hex(expectedSha256)) {
            return VerificationResult.Rejected("Release checksum metadata is invalid.")
        }

        val actualSha256 = runCatching { computeFileSha256(apkFile) }.getOrElse {
            return VerificationResult.Rejected("Could not compute APK checksum.")
        }
        if (!constantTimeHexEquals(actualSha256, expectedSha256)) {
            return VerificationResult.Rejected("Downloaded APK checksum mismatch.")
        }

        val installed = inspector.inspectInstalled()
            ?: return VerificationResult.Rejected("Could not read installed app signature.")
        if (installed.signingCertSha256s.isEmpty()) {
            return VerificationResult.Rejected("Installed app has no readable signing certificates.")
        }

        val archive = inspector.inspectArchive(apkFile)
            ?: return VerificationResult.Rejected("Downloaded file is not a valid Android package.")
        if (archive.packageName != installed.packageName) {
            return VerificationResult.Rejected(
                "APK package ID mismatch (expected ${installed.packageName}, got ${archive.packageName}).",
            )
        }
        if (archive.versionCode <= installed.versionCode) {
            return VerificationResult.Rejected(
                "APK versionCode (${archive.versionCode}) is not newer than installed (${installed.versionCode}).",
            )
        }
        if (archive.signingCertSha256s.isEmpty()) {
            return VerificationResult.Rejected("Downloaded APK has no readable signing certificates.")
        }
        val sharesSigner = archive.signingCertSha256s.any { it in installed.signingCertSha256s }
        if (!sharesSigner) {
            return VerificationResult.Rejected(
                "Downloaded APK signing certificate does not match the installed app.",
            )
        }
        return VerificationResult.Valid
    }
}

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(Locale.US, it) }

/** Abstraction over opening a streaming HTTPS download so downloads are unit-testable. */
data class DownloadStream(
    val inputStream: InputStream,
    val contentLength: Long,
)

fun interface StreamOpener {
    fun open(url: String): DownloadStream
}

/**
 * Downloads the universal APK cleanly into a `.part` temp file, emitting progress updates,
 * supporting cancellation, enforcing size limits, and atomically moving into place on success.
 */
object ApkDownloader {

    class CancelledException : IOException("Download cancelled")

    fun download(
        url: String,
        destinationFile: File,
        expectedSizeBytes: Long,
        cancelled: AtomicBoolean,
        opener: StreamOpener,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File {
        if (!isTrustedHttpsUrl(url)) {
            throw IOException("Refusing download from untrusted or non-HTTPS URL.")
        }
        val parent = destinationFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val partFile = File(destinationFile.parentFile, "${destinationFile.name}.part")
        if (partFile.exists()) partFile.delete()
        if (destinationFile.exists()) destinationFile.delete()

        var succeeded = false
        try {
            val stream = opener.open(url)
            val total = when {
                stream.contentLength > 0L -> stream.contentLength
                expectedSizeBytes > 0L -> expectedSizeBytes
                else -> -1L
            }
            if (total > AppUpdateConfig.MAX_APK_BYTES) {
                stream.inputStream.close()
                throw IOException("APK size exceeds safety limit.")
            }

            var downloaded = 0L
            var lastReported = -1L
            stream.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelled.get()) throw CancelledException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        downloaded += n
                        if (downloaded > AppUpdateConfig.MAX_APK_BYTES) {
                            throw IOException("Download exceeded safety size cap.")
                        }
                        output.write(buffer, 0, n)
                        if (downloaded - lastReported >= 64 * 1024 || (total > 0 && downloaded >= total)) {
                            lastReported = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                    output.fd.sync()
                }
            }
            if (cancelled.get()) throw CancelledException()
            if (downloaded <= 0L) throw IOException("Downloaded file was empty.")
            onProgress(downloaded, if (total > 0) total else downloaded)

            if (!partFile.renameTo(destinationFile)) {
                partFile.copyTo(destinationFile, overwrite = true)
                partFile.delete()
            }
            succeeded = true
            return destinationFile
        } finally {
            if (!succeeded) {
                partFile.delete()
                destinationFile.delete()
            }
        }
    }
}

/** Secure HTTPS transport following only trusted HTTPS redirects. */
object SecureGithubHttp {

    private fun openTrustedConnection(rawUrl: String, accept: String): HttpURLConnection {
        var currentUrl = rawUrl
        var redirects = 0
        while (true) {
            if (!isTrustedHttpsUrl(currentUrl)) {
                throw IOException("Blocked untrusted or non-HTTPS URL: $currentUrl")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = AppUpdateConfig.CONNECT_TIMEOUT_MS
                readTimeout = AppUpdateConfig.READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "TH-Android-Launcher-Updater")
            }
            val code = try {
                conn.responseCode
            } catch (e: IOException) {
                conn.disconnect()
                throw UpdateHttpException(
                    UpdateFailureKind.OFFLINE,
                    message = "Could not reach the update server: ${e.message}",
                    cause = e,
                )
            }
            if (code in 301..308 && code != 304) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || redirects >= AppUpdateConfig.MAX_REDIRECTS) {
                    throw UpdateHttpException(
                        UpdateFailureKind.SERVER_ERROR,
                        httpCode = code,
                        message = "Too many or invalid redirects ($code)",
                    )
                }
                currentUrl = try {
                    URI(currentUrl).resolve(location).toString()
                } catch (e: IllegalArgumentException) {
                    throw UpdateHttpException(
                        UpdateFailureKind.SERVER_ERROR,
                        httpCode = code,
                        message = "Malformed redirect URL from update server",
                        cause = e,
                    )
                }
                redirects++
                continue
            }
            if (code != HttpURLConnection.HTTP_OK) {
                val retryAfterMs = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
                val quotaExhausted = conn.getHeaderField("X-RateLimit-Remaining") == "0"
                conn.disconnect()
                val kind = when {
                    code == 429 -> UpdateFailureKind.RATE_LIMITED
                    code == 403 && (quotaExhausted || retryAfterMs > 0L) ->
                        UpdateFailureKind.RATE_LIMITED
                    code in 500..599 -> UpdateFailureKind.SERVER_ERROR
                    else -> UpdateFailureKind.CLIENT_ERROR
                }
                throw UpdateHttpException(
                    kind,
                    httpCode = code,
                    retryAfterMs = retryAfterMs,
                    message = "HTTP $code from update server",
                )
            }
            return conn
        }
    }

    /** Parses a Retry-After header (delta-seconds or HTTP-date) into milliseconds; -1 when absent/unparsable. */
    private fun parseRetryAfterMs(header: String?): Long {
        val value = header?.trim().orEmpty()
        if (value.isEmpty()) return -1L
        value.toLongOrNull()?.let { return it.coerceAtLeast(0L) * 1000L }
        return runCatching {
            val when_ = java.time.ZonedDateTime.parse(
                value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
            )
            val delta = java.time.Instant.now().until(when_, java.time.temporal.ChronoUnit.MILLIS)
            if (delta > 0L) delta else 0L
        }.getOrDefault(-1L)
    }

    val textFetcher = TextHttpFetcher { url ->
        val conn = openTrustedConnection(url, "application/vnd.github+json, application/json, text/plain")
        try {
            val buf = ByteArray(8 * 1024)
            val out = java.io.ByteArrayOutputStream()
            try {
                conn.inputStream.use { input ->
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        if (total > AppUpdateConfig.MAX_METADATA_BYTES) {
                            throw UpdateHttpException(
                                UpdateFailureKind.INVALID_RESPONSE,
                                message = "Update metadata response too large",
                            )
                        }
                        out.write(buf, 0, n)
                    }
                }
            } catch (e: UpdateHttpException) {
                throw e
            } catch (e: IOException) {
                throw UpdateHttpException(
                    UpdateFailureKind.OFFLINE,
                    message = "Reading the update response failed: ${e.message}",
                    cause = e,
                )
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    val streamOpener = StreamOpener { url ->
        val conn = openTrustedConnection(url, "application/octet-stream")
        val contentLength = conn.contentLengthLong
        val delegate = try {
            conn.inputStream
        } catch (e: IOException) {
            conn.disconnect()
            throw UpdateHttpException(
                UpdateFailureKind.OFFLINE,
                message = "Could not start the download: ${e.message}",
                cause = e,
            )
        }
        val wrapped = object : InputStream() {
            override fun read(): Int = delegate.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
            override fun close() {
                try {
                    delegate.close()
                } finally {
                    conn.disconnect()
                }
            }
        }
        DownloadStream(wrapped, contentLength)
    }
}

/**
 * Constructs safe intents for Android's package installer handoff and unknown-sources settings.
 */
object UpdateInstallHandoff {

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun buildInstallIntent(apkUri: Uri): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildUnknownSourcesIntent(packageName: String): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:$packageName"),
        )

    fun canRequestPackageInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun contentUriForApk(context: Context, apkFile: File): Uri =
        FileProvider.getUriForFile(
            context,
            context.packageName + AppUpdateConfig.FILE_PROVIDER_AUTHORITY_SUFFIX,
            apkFile,
        )
}

/** Formats byte counts into compact human-readable labels (e.g., "42.6 MB"). */
fun formatBytesHuman(bytes: Long): String {
    if (bytes < 0L) return "Unknown size"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

/**
 * Coordinates background update checks, APK downloads, verification, and installer handoff
 * for [MainActivity] without ever blocking the UI thread or interfering with gameplay.
 */
class AppUpdateCoordinator(
    private val context: Context,
    private val installedVersionName: String,
    private val installedVersionCode: Long,
    private val policy: UpdateCheckPolicy,
    private val onStateChanged: (UpdateUiState) -> Unit,
    private val inspector: ApkPackageInspector = AndroidApkPackageInspector(context),
    private val textFetcher: TextHttpFetcher = SecureGithubHttp.textFetcher,
    private val streamOpener: StreamOpener = SecureGithubHttp.streamOpener,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "th-android-launcher-updater").apply { isDaemon = true }
    },
) {
    private val cancelled = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)
    // A manual check tapped while another check is in flight: the in-flight
    // check then reports like a manual one instead of swallowing the tap.
    private val manualRequested = AtomicBoolean(false)

    private fun updatesDir(): File = File(context.cacheDir, "updates").apply { mkdirs() }

    /**
     * Checks for updates asynchronously.
     * - When `manual == false` (startup): respects 24h cache & 24h "Later" postponement,
     *   and silently swallows network failures so startup is never disrupted.
     * - When `manual == true` (user tapped "Check for updates"): bypasses cache & postpone,
     *   and surfaces clear status ("Up to date" or failure message).
     */
    fun checkForUpdates(manual: Boolean) {
        if (!busy.compareAndSet(false, true)) {
            if (manual) {
                manualRequested.set(true)
                onStateChanged(UpdateUiState.Checking)
            }
            return
        }
        val installed = SemVer.parseInstalled(installedVersionName)
        if (installed == null) {
            busy.set(false)
            if (manual) {
                onStateChanged(UpdateUiState.Failed("Unable to parse installed version ($installedVersionName)."))
            }
            return
        }

        if (manual) {
            onStateChanged(UpdateUiState.Checking)
        }

        try {
            executor.execute {
                var effectiveManual = manual
                try {
                    effectiveManual = manual || manualRequested.getAndSet(false)
                    if (!effectiveManual && policy.shouldSkipNetworkCheck(force = false)) {
                        val cached = policy.cachedRelease()
                        if (cached != null &&
                            cached.isNewerThan(installed, installedVersionCode) &&
                            !policy.isPostponed(cached)
                        ) {
                            onStateChanged(UpdateUiState.Available(cached))
                        }
                        return@execute
                    }

                    val json = fetchWithRetry(fetch = { textFetcher.fetchText(AppUpdateConfig.RELEASES_API_URL) })
                    // SUPPORTED_ABIS is available on API 21+; minSdk is 26, so it is always present.
                    val installedAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v7a"
                    when (val result = GitHubReleaseParser.discoverLatestStableUpdate(
                        releasesArrayJson = json,
                        installedVersion = installed,
                        installedVersionCode = installedVersionCode,
                        installedAbi = installedAbi,
                        fetcher = textFetcher,
                    )) {
                        is DiscoveryResult.Found -> {
                            policy.applyDiscovery(result)
                            recordUpdateDiagnostic(
                                "update-found",
                                "v${result.release.version} (${result.release.apkName}) newer than $installedVersionName",
                            )
                            if (effectiveManual || !policy.isPostponed(result.release)) {
                                onStateChanged(UpdateUiState.Available(result.release))
                            }
                        }
                        DiscoveryResult.UpToDate -> {
                            policy.applyDiscovery(result)
                            if (effectiveManual) {
                                onStateChanged(UpdateUiState.UpToDate(checkedManually = true))
                            }
                        }
                        is DiscoveryResult.Failed -> {
                            // Not "up to date": nothing was stamped or evicted, so
                            // the next check retries for real.
                            recordUpdateDiagnostic(
                                "update-check-failed",
                                "${result.kind.name} http=${result.httpCode}",
                            )
                            if (effectiveManual) {
                                onStateChanged(UpdateUiState.Failed(messageFor(result.kind)))
                            }
                        }
                    }
                } catch (e: UpdateHttpException) {
                    recordUpdateDiagnostic(
                        "update-check-failed",
                        "${e.kind.name} http=${e.httpCode}: ${e.message}",
                    )
                    if (effectiveManual) {
                        onStateChanged(UpdateUiState.Failed(messageFor(e.kind)))
                    }
                } catch (e: Exception) {
                    recordUpdateDiagnostic("update-check-failed", "UNKNOWN: ${e.message}")
                    // Silent failure on automatic background check; informative on manual check.
                    if (effectiveManual) {
                        onStateChanged(
                            UpdateUiState.Failed(context.getString(R.string.settings_update_check_failed)),
                        )
                    }
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            busy.set(false)
        }
    }

    private fun messageFor(kind: UpdateFailureKind): String = context.getString(
        when (kind) {
            UpdateFailureKind.OFFLINE -> R.string.settings_update_offline
            UpdateFailureKind.RATE_LIMITED -> R.string.settings_update_rate_limited
            UpdateFailureKind.SERVER_ERROR -> R.string.settings_update_server_error
            UpdateFailureKind.INVALID_RESPONSE -> R.string.settings_update_invalid_response
            UpdateFailureKind.CLIENT_ERROR, UpdateFailureKind.UNKNOWN ->
                R.string.settings_update_check_failed
        },
    )

    /**
     * Developer-Mode diagnostics for the updater (Task E): failures and found
     * updates, local store only, same retention as every other incident.
     * Never throws; a diagnostics failure must not mask the update result.
     */
    private fun recordUpdateDiagnostic(stage: String, detail: String) {
        runCatching {
            val prefs = context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)
            if (!TouchPreferences.isDeveloperMode(prefs)) return
            DiagnosticStore(File(context.filesDir, "diagnostics")).record(
                DiagnosticIncident(
                    id = DiagnosticIncident.newId(),
                    timestampMs = System.currentTimeMillis(),
                    category = IncidentCategory.UPDATE_CHECK_FAILURE,
                    confidence = "high",
                    summary = stage,
                    message = detail.take(300),
                    launchStage = stage,
                    appVersion = installedVersionName,
                    versionCode = installedVersionCode,
                ),
            )
        }
    }

    /** Postpones reminders for 24 hours and dismisses the prompt. */
    fun postpone(release: UpdateRelease) {
        policy.postpone(release)
        onStateChanged(UpdateUiState.Idle)
    }

    /** Downloads, verifies SHA-256 + package ID + versionCode + signing cert, then hands off. */
    fun startDownload(release: UpdateRelease) {
        if (!busy.compareAndSet(false, true)) return
        cancelled.set(false)
        onStateChanged(UpdateUiState.Downloading(release, 0L, release.sizeBytes))

        try {
            executor.execute {
                val targetApk = File(updatesDir(), "th-android-launcher-${release.version}.apk")
                try {
                    // Clean any stale previous update APKs to keep cache lean.
                    updatesDir().listFiles()?.forEach { existing ->
                        if (existing != targetApk) existing.delete()
                    }

                    ApkDownloader.download(
                        url = release.apkUrl,
                        destinationFile = targetApk,
                        expectedSizeBytes = release.sizeBytes,
                        cancelled = cancelled,
                        opener = streamOpener,
                    ) { downloaded, total ->
                        onStateChanged(UpdateUiState.Downloading(release, downloaded, total))
                    }

                    onStateChanged(UpdateUiState.Verifying(release))
                    when (val verification = ApkIntegrityVerifier.verifyDownloadedApk(targetApk, release.sha256, inspector)) {
                        VerificationResult.Valid -> {
                            if (UpdateInstallHandoff.canRequestPackageInstalls(context)) {
                                onStateChanged(UpdateUiState.ReadyToInstall(release, targetApk.absolutePath))
                            } else {
                                onStateChanged(UpdateUiState.PermissionRequired(release, targetApk.absolutePath))
                            }
                        }
                        is VerificationResult.Rejected -> {
                            targetApk.delete()
                            onStateChanged(
                                UpdateUiState.Failed(
                                    "Security check failed: ${verification.reason}",
                                    release = release,
                                ),
                            )
                        }
                    }
                } catch (_: ApkDownloader.CancelledException) {
                    targetApk.delete()
                    onStateChanged(UpdateUiState.Idle)
                } catch (e: Exception) {
                    targetApk.delete()
                    onStateChanged(
                        UpdateUiState.Failed(
                            "Update download failed: ${e.message ?: "network error"}.",
                            release = release,
                        ),
                    )
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            busy.set(false)
        }
    }

    fun cancelDownload() {
        cancelled.set(true)
    }

    fun shutdown() {
        cancelled.set(true)
        executor.shutdownNow()
    }
}
