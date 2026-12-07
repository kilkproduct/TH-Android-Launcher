package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class AppUpdateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryStore : UpdateStore {
        private val longs = HashMap<String, Long>()
        private val strings = HashMap<String, String>()
        override fun getLong(key: String, defaultValue: Long): Long = longs[key] ?: defaultValue
        override fun putLong(key: String, value: Long) { longs[key] = value }
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
    }

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sampleRelease(
        version: SemVer = SemVer(1, 2, 0),
        versionCode: Long = version.toVersionCode(),
        sha256: String = "a".repeat(64),
        sizeBytes: Long = 24_000_000L,
    ): UpdateRelease = UpdateRelease(
        version = version,
        versionCode = versionCode,
        apkName = "TH.Android.Launcher.apk",
        apkUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v$version/TH.Android.Launcher.apk",
        sha256 = sha256,
        sizeBytes = sizeBytes,
        releaseNotes = "Bug fixes and TH18 engine.",
        htmlUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/tag/v$version",
    )

    // --- 1. SemVer & Downgrade Protection ---

    @Test
    fun semVerParsesStrictStableVersionsAndRejectsPrereleases() {
        assertEquals(SemVer(1, 2, 3), SemVer.parseStable("1.2.3"))
        assertEquals(SemVer(1, 2, 3), SemVer.parseStable("v1.2.3"))
        assertEquals(SemVer(0, 10, 0), SemVer.parseStable("v0.10.0"))

        assertNull(SemVer.parseStable("v1.2.3-rc.1"))
        assertNull(SemVer.parseStable("1.2.3-beta"))
        assertNull(SemVer.parseStable("1.2.3+build.4"))
        assertNull(SemVer.parseStable("01.2.3"))
        assertNull(SemVer.parseStable("1.2"))
        assertNull(SemVer.parseStable("latest"))
        assertNull(SemVer.parseStable(""))
    }

    @Test
    fun semVerInstalledParserAcceptsLegacyDebugSuffix() {
        assertEquals(SemVer(0, 2, 0), SemVer.parseInstalled("0.2.0-phase3-debug"))
        assertEquals(SemVer(1, 0, 0), SemVer.parseInstalled("1.0.0"))
    }

    @Test
    fun semVerOrderingAndMonotonicVersionCode() {
        val v100 = SemVer(1, 0, 0)
        val v101 = SemVer(1, 0, 1)
        val v110 = SemVer(1, 1, 0)
        val v200 = SemVer(2, 0, 0)
        assertTrue(v100 < v101)
        assertTrue(v101 < v110)
        assertTrue(v110 < v200)
        assertTrue(v100.toVersionCode() < v101.toVersionCode())
        assertTrue(v101.toVersionCode() < v110.toVersionCode())
        assertTrue(v110.toVersionCode() < v200.toVersionCode())
    }

    @Test
    fun downgradeAndEqualVersionsAreRejected() {
        val installed = SemVer(1, 2, 0)
        val installedVc = 10200L

        assertFalse(sampleRelease(SemVer(1, 1, 9), 10109L).isNewerThan(installed, installedVc))
        assertFalse(sampleRelease(SemVer(1, 2, 0), 10200L).isNewerThan(installed, installedVc))
        // Higher SemVer but lower/equal versionCode is still rejected to prevent Android install downgrade error.
        assertFalse(sampleRelease(SemVer(1, 3, 0), 10200L).isNewerThan(installed, installedVc))
        assertTrue(sampleRelease(SemVer(1, 2, 1), 10201L).isNewerThan(installed, installedVc))
    }

    // --- 2. 24-Hour Check Caching & 24-Hour "Later" Postponement ---

    @Test
    fun cacheWindowSkipsNetworkFor24HoursThenExpires() {
        var now = 1_700_000_000_000L
        val store = InMemoryStore()
        val policy = UpdateCheckPolicy(store, UpdateClock { now })

        assertFalse(policy.shouldSkipNetworkCheck(force = false))
        val release = sampleRelease(SemVer(1, 2, 0))
        policy.recordCheckResult(release)

        // Immediately after check -> skip network (cached)
        assertTrue(policy.shouldSkipNetworkCheck(force = false))
        assertFalse(policy.shouldSkipNetworkCheck(force = true))
        assertEquals(release, policy.cachedRelease())

        // 23h59m later -> still cached
        now += AppUpdateConfig.CACHE_WINDOW_MS - 60_000L
        assertTrue(policy.shouldSkipNetworkCheck(force = false))

        // At 24h -> cache expired
        now += 60_000L
        assertFalse(policy.shouldSkipNetworkCheck(force = false))
    }

    @Test
    fun postponeSuppressesSameVersionFor24HoursButAllowsEvenNewerRelease() {
        var now = 1_700_000_000_000L
        val store = InMemoryStore()
        val policy = UpdateCheckPolicy(store, UpdateClock { now })
        val v120 = sampleRelease(SemVer(1, 2, 0))
        val v130 = sampleRelease(SemVer(1, 3, 0))

        assertFalse(policy.isPostponed(v120))
        policy.postpone(v120)

        assertTrue(policy.isPostponed(v120))
        assertFalse(policy.isPostponed(v130))

        // 23h59m later -> still postponed
        now += AppUpdateConfig.POSTPONE_WINDOW_MS - 60_000L
        assertTrue(policy.isPostponed(v120))

        // 24h later -> postponement expired
        now += 60_000L
        assertFalse(policy.isPostponed(v120))
    }

    // --- 3. GitHub Releases & Manifest Parsing ---

    @Test
    fun parserIgnoresDraftsPrereleasesNonSemVerAndSelectsHighestStableViaManifest() {
        val sha = "b".repeat(64)
        val manifestUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0/update-manifest.json"
        val apkUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0/TH.Android.Launcher.apk"
        val releasesJson = """
            [
              {
                "tag_name": "v2.0.0-rc.1",
                "draft": false,
                "prerelease": true,
                "assets": [
                  { "name": "TH.Android.Launcher.apk", "browser_download_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v2.0.0-rc.1/TH.Android.Launcher.apk", "size": 25000000 }
                ]
              },
              {
                "tag_name": "v1.9.0",
                "draft": true,
                "prerelease": false,
                "assets": [
                  { "name": "TH.Android.Launcher.apk", "browser_download_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.9.0/TH.Android.Launcher.apk", "size": 25000000 }
                ]
              },
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "body": "Release 1.3.0 notes",
                "html_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/tag/v1.3.0",
                "assets": [
                  { "name": "THAL ARM64-v8a.apk", "browser_download_url": "$apkUrl", "size": 31457280 },
                  { "name": "update-manifest.json", "browser_download_url": "$manifestUrl", "size": 512 }
                ]
              },
              {
                "tag_name": "v1.2.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "TH.Android.Launcher.apk", "browser_download_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.2.0/TH.Android.Launcher.apk", "size": 30000000 }
                ]
              }
            ]
        """.trimIndent()

        val manifestJson = """
            {
              "schemaVersion": 1,
              "versionName": "1.3.0",
              "versionCode": 10300,
              "apks": {
                "arm64-v8a": {
                  "name": "THAL ARM64-v8a.apk",
                  "url": "$apkUrl",
                  "sha256": "$sha",
                  "sizeBytes": 31457280
                }
              },
              "releaseNotes": "Added TH18 native engine & fixed movement bugs."
            }
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 0, 0),
            installedVersionCode = 10000L,
            installedAbi = "arm64-v8a",
            fetcher = { url ->
                assertEquals(manifestUrl, url)
                manifestJson
            },
        )
        assertNotNull(result)
        assertEquals(SemVer(1, 3, 0), result!!.version)
        assertEquals(10300L, result.versionCode)
        assertEquals(sha, result.sha256)
        assertEquals(31457280L, result.sizeBytes)
        assertTrue(result.releaseNotes.contains("TH18"))
    }

    @Test
    fun parserFallsBackToSha256SumsAndRejectsReleasesWithoutChecksums() {
        val sha = "c".repeat(64)
        val sumsUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/SHA256SUMS.txt"
        val apkUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/TH.Android.Launcher.apk"
        val releasesJson = """
            [
              {
                "tag_name": "v1.2.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "TH.Android.Launcher.apk", "browser_download_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.2.0/TH.Android.Launcher.apk", "size": 10000000 }
                ]
              },
              {
                "tag_name": "v1.1.0",
                "draft": false,
                "prerelease": false,
                "body": "Fallback checksum release",
                "assets": [
                  { "name": "THAL ARM64-v8a.apk", "browser_download_url": "$apkUrl", "size": 12000000 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$sumsUrl", "size": 120 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 0, 0),
            installedVersionCode = 10000L,
            installedAbi = "arm64-v8a",
            fetcher = { "$sha  THAL ARM64-v8a.apk\n" },
        )
        assertNotNull(result)
        // v1.2.0 had no manifest and no SHA256SUMS.txt -> safely skipped in favor of verified v1.1.0
        assertEquals(SemVer(1, 1, 0), result!!.version)
        assertEquals(sha, result.sha256)
    }

    @Test
    fun parserStillAcceptsLegacyUniversalApkAssetNameForBackwardCompatibility() {
        val sha = "e".repeat(64)
        val sumsUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.0.5/SHA256SUMS.txt"
        val apkUrl = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.0.5/Touhou-Native-Android-Universal.apk"
        val releasesJson = """
            [
              {
                "tag_name": "v1.0.5",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "Touhou-Native-Android-Universal.apk", "browser_download_url": "$apkUrl", "size": 12000000 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$sumsUrl", "size": 120 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 0, 0),
            installedVersionCode = 10000L,
            installedAbi = "universal",
            fetcher = { "$sha  Touhou-Native-Android-Universal.apk\n" },
        )
        assertNotNull(result)
        assertEquals(SemVer(1, 0, 5), result!!.version)
        assertEquals("Touhou-Native-Android-Universal.apk", result.apkName)
        assertEquals(sha, result.sha256)
    }

    @Test
    fun trustedHttpsUrlRejectsHttpAndUntrustedHosts() {
        assertTrue(isTrustedHttpsUrl("https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/TH.Android.Launcher.apk"))
        assertTrue(isTrustedHttpsUrl("https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/TH%20Android%20Launcher.apk"))
        assertTrue(isTrustedHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertFalse(isTrustedHttpsUrl("http://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.0.0/app.apk"))
        assertFalse(isTrustedHttpsUrl("https://evil.example.com/app.apk"))
        assertFalse(isTrustedHttpsUrl("file:///sdcard/app.apk"))
    }

    @Test
    fun sha256SumsParserPreservesSpacesInThAndroidLauncherApkName() {
        val sha = "d".repeat(64)
        val parsed = GitHubReleaseParser.parseSha256Sums(
            "$sha  TH Android Launcher.apk\n$sha  TH.Android.Launcher.apk\n",
        )
        assertEquals(sha, parsed["TH Android Launcher.apk"])
        assertEquals(sha, parsed["TH.Android.Launcher.apk"])
    }

    // --- 4. Download Progress, Cancellation & Cleanup ---

    @Test
    fun downloaderReportsProgressAndWritesCompleteFile() {
        val payload = ByteArray(200_000) { (it % 251).toByte() }
        val dest = File(tempFolder.root, "updates/test.apk")
        val progressSteps = ArrayList<Pair<Long, Long>>()
        val cancelled = AtomicBoolean(false)

        val out = ApkDownloader.download(
            url = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/app.apk",
            destinationFile = dest,
            expectedSizeBytes = payload.size.toLong(),
            cancelled = cancelled,
            opener = { DownloadStream(ByteArrayInputStream(payload), payload.size.toLong()) },
        ) { done, total ->
            progressSteps += done to total
        }

        assertTrue(out.isFile)
        assertEquals(payload.size.toLong(), out.length())
        assertTrue(progressSteps.isNotEmpty())
        assertEquals(payload.size.toLong(), progressSteps.last().first)
        assertFalse(File(dest.parentFile, "${dest.name}.part").exists())
    }

    @Test
    fun downloaderContinuesAcrossZeroByteReadsWithoutTruncating() {
        val payload = ByteArray(16_384) { (it % 199).toByte() }
        val dest = File(tempFolder.root, "updates/zero-read.apk")
        val chunkedZeroStream = object : InputStream() {
            private var offset = 0
            private var emittedZero = false

            override fun read(): Int =
                if (offset < payload.size) payload[offset++].toInt() and 0xFF else -1

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (offset >= payload.size) return -1
                if (offset > 0 && !emittedZero) {
                    emittedZero = true
                    return 0
                }
                val chunk = minOf(len, 4096, payload.size - offset)
                System.arraycopy(payload, offset, b, off, chunk)
                offset += chunk
                return chunk
            }
        }

        val out = ApkDownloader.download(
            url = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/TH.Android.Launcher.apk",
            destinationFile = dest,
            expectedSizeBytes = payload.size.toLong(),
            cancelled = AtomicBoolean(false),
            opener = { DownloadStream(chunkedZeroStream, payload.size.toLong()) },
        ) { _, _ -> }

        assertEquals(payload.size.toLong(), out.length())
        assertEquals(
            ApkIntegrityVerifier.computeFileSha256(out),
            ApkIntegrityVerifier.computeFileSha256(
                File(tempFolder.root, "expected.bin").apply { writeBytes(payload) },
            ),
        )
    }

    @Test
    fun downloaderCancelsCleanlyAndDeletesPartialFiles() {
        val dest = File(tempFolder.root, "updates/cancelled.apk")
        val cancelled = AtomicBoolean(false)
        val slowStream = object : InputStream() {
            var count = 0
            override fun read(): Int {
                count++
                if (count > 1000) cancelled.set(true)
                return 0x41
            }
        }

        var threwCancel = false
        try {
            ApkDownloader.download(
                url = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/app.apk",
                destinationFile = dest,
                expectedSizeBytes = 1_000_000L,
                cancelled = cancelled,
                opener = { DownloadStream(slowStream, 1_000_000L) },
            ) { _, _ -> }
        } catch (_: ApkDownloader.CancelledException) {
            threwCancel = true
        }

        assertTrue(threwCancel)
        assertFalse(dest.exists())
        assertFalse(File(dest.parentFile, "${dest.name}.part").exists())
    }

    @Test(expected = IOException::class)
    fun downloaderRejectsUntrustedUrlBeforeOpeningStream() {
        val dest = File(tempFolder.root, "updates/bad.apk")
        ApkDownloader.download(
            url = "http://evil.example.com/fake.apk",
            destinationFile = dest,
            expectedSizeBytes = 100L,
            cancelled = AtomicBoolean(false),
            opener = { throw AssertionError("Should never open untrusted URL") },
        ) { _, _ -> }
    }

    // --- 5. SHA-256, Package Identity & Signing Certificate Verification ---

    @Test
    fun integrityVerifierPassesOnMatchingHashPackageVersionAndCert() {
        val bytes = "fake-signed-universal-apk-payload".toByteArray()
        val apk = File(tempFolder.root, "valid.apk").apply { writeBytes(bytes) }
        val expectedSha = sha256Of(bytes)
        val cert = "1".repeat(64)

        val inspector = object : ApkPackageInspector {
            override fun inspectInstalled() = ApkIdentity("org.touhou.android", 10000L, setOf(cert))
            override fun inspectArchive(apkFile: File) = ApkIdentity("org.touhou.android", 10100L, setOf(cert))
        }

        val result = ApkIntegrityVerifier.verifyDownloadedApk(apk, expectedSha, inspector)
        assertEquals(VerificationResult.Valid, result)
    }

    @Test
    fun integrityVerifierRejectsCorruptedChecksum() {
        val apk = File(tempFolder.root, "corrupt.apk").apply { writeBytes("tampered".toByteArray()) }
        val wrongSha = "f".repeat(64)
        val cert = "1".repeat(64)
        val inspector = object : ApkPackageInspector {
            override fun inspectInstalled() = ApkIdentity("org.touhou.android", 10000L, setOf(cert))
            override fun inspectArchive(apkFile: File) = ApkIdentity("org.touhou.android", 10100L, setOf(cert))
        }

        val result = ApkIntegrityVerifier.verifyDownloadedApk(apk, wrongSha, inspector)
        assertTrue(result is VerificationResult.Rejected)
        assertTrue((result as VerificationResult.Rejected).reason.contains("checksum", ignoreCase = true))
    }

    @Test
    fun integrityVerifierRejectsMismatchedPackageId() {
        val bytes = "wrong-package".toByteArray()
        val apk = File(tempFolder.root, "wrongpkg.apk").apply { writeBytes(bytes) }
        val cert = "1".repeat(64)
        val inspector = object : ApkPackageInspector {
            override fun inspectInstalled() = ApkIdentity("org.touhou.android", 10000L, setOf(cert))
            override fun inspectArchive(apkFile: File) = ApkIdentity("com.attacker.spoof", 10100L, setOf(cert))
        }

        val result = ApkIntegrityVerifier.verifyDownloadedApk(apk, sha256Of(bytes), inspector)
        assertTrue(result is VerificationResult.Rejected)
        assertTrue((result as VerificationResult.Rejected).reason.contains("package ID", ignoreCase = true))
    }

    @Test
    fun integrityVerifierRejectsMismatchedSigningCertificate() {
        val bytes = "wrong-signer".toByteArray()
        val apk = File(tempFolder.root, "wrongcert.apk").apply { writeBytes(bytes) }
        val inspector = object : ApkPackageInspector {
            override fun inspectInstalled() = ApkIdentity("org.touhou.android", 10000L, setOf("1".repeat(64)))
            override fun inspectArchive(apkFile: File) = ApkIdentity("org.touhou.android", 10100L, setOf("2".repeat(64)))
        }

        val result = ApkIntegrityVerifier.verifyDownloadedApk(apk, sha256Of(bytes), inspector)
        assertTrue(result is VerificationResult.Rejected)
        assertTrue((result as VerificationResult.Rejected).reason.contains("signing certificate", ignoreCase = true))
    }

    @Test
    fun integrityVerifierRejectsVersionCodeDowngrade() {
        val bytes = "downgrade-apk".toByteArray()
        val apk = File(tempFolder.root, "downgrade.apk").apply { writeBytes(bytes) }
        val cert = "1".repeat(64)
        val inspector = object : ApkPackageInspector {
            override fun inspectInstalled() = ApkIdentity("org.touhou.android", 10200L, setOf(cert))
            override fun inspectArchive(apkFile: File) = ApkIdentity("org.touhou.android", 10100L, setOf(cert))
        }

        val result = ApkIntegrityVerifier.verifyDownloadedApk(apk, sha256Of(bytes), inspector)
        assertTrue(result is VerificationResult.Rejected)
        assertTrue((result as VerificationResult.Rejected).reason.contains("versionCode", ignoreCase = true))
    }

    @Test
    fun formatBytesHumanFormatsRangesCleanly() {
        assertEquals("512 B", formatBytesHuman(512L))
        assertEquals("10 KB", formatBytesHuman(10 * 1024L))
        assertEquals("24.5 MB", formatBytesHuman((24.5 * 1024 * 1024).toLong()))
        assertEquals("Unknown size", formatBytesHuman(-1L))
    }
}
