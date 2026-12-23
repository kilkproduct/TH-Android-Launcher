package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        releaseNotes = "Bug fixes and engine fixes.",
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
              "releaseNotes": "Added native engine fixes & fixed movement bugs."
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
        assertTrue(result.releaseNotes.contains("native engine"))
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

    @Test
    fun downloaderCleansUpWhenStreamDiesMidDownload() {
        val dest = File(tempFolder.root, "updates/interrupted.apk")
        val dyingStream = object : InputStream() {
            private var emitted = 0
            override fun read(): Int = throw IOException("Connection reset")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (emitted >= 8192) throw IOException("Connection reset by peer")
                val chunk = minOf(len, 4096, 8192 - emitted)
                for (i in 0 until chunk) b[off + i] = 0x41
                emitted += chunk
                return chunk
            }
        }
        var threw = false
        try {
            ApkDownloader.download(
                url = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/app.apk",
                destinationFile = dest,
                expectedSizeBytes = 1_000_000L,
                cancelled = AtomicBoolean(false),
                opener = { DownloadStream(dyingStream, 1_000_000L) },
            ) { _, _ -> }
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("an interrupted download must fail, not complete", threw)
        assertFalse("no partial APK at the destination", dest.exists())
        assertFalse("no .part file left behind", File(dest.parentFile, "${dest.name}.part").exists())
    }

    @Test
    fun downloaderLeavesNoFileWhenOpenFailsForSpace() {
        val dest = File(tempFolder.root, "updates/nospace.apk")
        var threw = false
        try {
            ApkDownloader.download(
                url = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.0/app.apk",
                destinationFile = dest,
                expectedSizeBytes = 24_000_000L,
                cancelled = AtomicBoolean(false),
                opener = { throw IOException("No space left on device") },
            ) { _, _ -> }
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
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

    // --- 6. Published asset names (GitHub rewrites spaces in filenames to dots) ---

    @Test
    fun normalizingAssetNamesFoldsSpaceAndDotSpellings() {
        assertEquals(
            AppUpdateConfig.normalizeAssetName(AppUpdateConfig.ARM64_APK_NAME),
            AppUpdateConfig.normalizeAssetName("THAL ARM64-v8a.apk"),
        )
        assertEquals(
            AppUpdateConfig.normalizeAssetName(AppUpdateConfig.UNIVERSAL_APK_NAME),
            AppUpdateConfig.normalizeAssetName("THAL Universal.apk"),
        )
        assertNotEquals(
            AppUpdateConfig.normalizeAssetName(AppUpdateConfig.ARM64_APK_NAME),
            AppUpdateConfig.normalizeAssetName(AppUpdateConfig.ARM7_APK_NAME),
        )
    }

    @Test
    fun parserFindsUpdateWhoseAssetsUseTheSanitizedNameGitHubPublishes() {
        // The regression this replaces: the release was published as
        // "THAL.ARM64-v8a.apk" (GitHub rewrote the space), the app looked for
        // "THAL ARM64-v8a.apk", so no release newer than the installed one was
        // ever offered and Settings reported "Up to date".
        val sha = "a1".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0"
        val releasesJson = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "body": "Native engine.",
                "html_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/tag/v1.3.0",
                "assets": [
                  { "name": "THAL.ARM64-v8a.apk", "browser_download_url": "$base/THAL.ARM64-v8a.apk", "size": 72401151 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 251 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { "$sha  THAL.ARM64-v8a.apk\n" },
        )
        assertNotNull(result)
        assertEquals(SemVer(1, 3, 0), result!!.version)
        assertEquals("THAL.ARM64-v8a.apk", result.apkName)
        assertEquals(sha, result.sha256)
        assertEquals(72401151L, result.sizeBytes)
    }

    @Test
    fun parserMatchesChecksumEntryThatKeepsThePreSanitisationSpelling() {
        val sha = "b2".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0"
        val releasesJson = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "THAL.ARM64-v8a.apk", "browser_download_url": "$base/THAL.ARM64-v8a.apk", "size": 72401151 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 251 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { "$sha  THAL ARM64-v8a.apk\n" },
        )
        assertNotNull(result)
        assertEquals(sha, result!!.sha256)
    }

    @Test
    fun parserPrefersTheArm64VariantOverUniversalWhateverOrderTheApiLists() {
        val arm64Sha = "c3".repeat(32)
        val universalSha = "d4".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0"
        val releasesJson = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "THAL.Universal.apk", "browser_download_url": "$base/THAL.Universal.apk", "size": 114878358 },
                  { "name": "THAL.ARM64-v8a.apk", "browser_download_url": "$base/THAL.ARM64-v8a.apk", "size": 72401151 },
                  { "name": "THAL.ARMv7.apk", "browser_download_url": "$base/THAL.ARMv7.apk", "size": 57072063 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 251 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = {
                "$arm64Sha  THAL.ARM64-v8a.apk\n" +
                    "$universalSha  THAL.Universal.apk\n"
            },
        )
        assertNotNull(result)
        assertEquals("THAL.ARM64-v8a.apk", result!!.apkName)
        assertEquals(arm64Sha, result.sha256)
        assertEquals(72401151L, result.sizeBytes)
    }

    @Test
    fun parserAcceptsTheArmeabiVariantForAThirtyTwoBitDevice() {
        val arm7Sha = "e5".repeat(32)
        val universalSha = "f6".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0"
        val releasesJson = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "THAL.Universal.apk", "browser_download_url": "$base/THAL.Universal.apk", "size": 114878358 },
                  { "name": "THAL.ARMv7.apk", "browser_download_url": "$base/THAL.ARMv7.apk", "size": 57072063 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 251 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "armeabi-v7a",
            fetcher = {
                "$arm7Sha  THAL.ARMv7.apk\n" +
                    "$universalSha  THAL.Universal.apk\n"
            },
        )
        assertNotNull(result)
        assertEquals("THAL.ARMv7.apk", result!!.apkName)
        assertEquals(arm7Sha, result.sha256)
    }

    @Test
    fun parserAcceptsTheArm64AssetNameOneEarlierReleaseShipped() {
        val sha = "a7".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.1.1"
        val releasesJson = """
            [
              {
                "tag_name": "v1.1.1",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "THAL.ARM64.apk", "browser_download_url": "$base/THAL.ARM64.apk", "size": 72384757 },
                  { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 180 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 1, 0),
            installedVersionCode = 10100L,
            installedAbi = "arm64-v8a",
            fetcher = { "$sha  THAL.ARM64.apk\n" },
        )
        assertNotNull(result)
        assertEquals(SemVer(1, 1, 1), result!!.version)
        assertEquals("THAL.ARM64.apk", result.apkName)
    }

    @Test
    fun parserMatchesManifestThatCarriesThePublishedName() {
        val sha = "b8".repeat(32)
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.3.0"
        val manifestJson = """
            {
              "schemaVersion": 1,
              "versionName": "1.3.0",
              "versionCode": 10300,
              "apks": {
                "arm64-v8a": {
                  "name": "THAL.ARM64-v8a.apk",
                  "url": "$base/THAL.ARM64-v8a.apk",
                  "sha256": "$sha",
                  "sizeBytes": 72401151
                }
              },
              "releaseNotes": "Native engine."
            }
        """.trimIndent()
        val releasesJson = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  { "name": "THAL.ARM64-v8a.apk", "browser_download_url": "$base/THAL.ARM64-v8a.apk", "size": 72401151 },
                  { "name": "update-manifest.json", "browser_download_url": "$base/update-manifest.json", "size": 566 }
                ]
              }
            ]
        """.trimIndent()

        val result = GitHubReleaseParser.findLatestStableUpdate(
            releasesArrayJson = releasesJson,
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { manifestJson },
        )
        assertNotNull(result)
        assertEquals(sha, result!!.sha256)
        assertEquals(10300L, result.versionCode)
    }

    @Test
    fun formatBytesHumanFormatsRangesCleanly() {
        assertEquals("512 B", formatBytesHuman(512L))
        assertEquals("10 KB", formatBytesHuman(10 * 1024L))
        assertEquals("24.5 MB", formatBytesHuman((24.5 * 1024 * 1024).toLong()))
        assertEquals("Unknown size", formatBytesHuman(-1L))
    }

    // --- 6. Discovery result kinds: a failed fetch is not "up to date" ---

    private fun singleReleaseJson(tag: String, withManifest: Boolean, withSums: Boolean): String {
        val base = "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/$tag"
        val manifest = if (withManifest) {
            """, { "name": "update-manifest.json", "browser_download_url": "$base/update-manifest.json", "size": 566 }"""
        } else ""
        val sums = if (withSums) {
            """, { "name": "SHA256SUMS.txt", "browser_download_url": "$base/SHA256SUMS.txt", "size": 251 }"""
        } else ""
        return """
            [
              {
                "tag_name": "$tag",
                "draft": false,
                "prerelease": false,
                "body": "notes",
                "html_url": "https://github.com/kilkproduct/TH-Android-Launcher/releases/tag/$tag",
                "assets": [
                  { "name": "THAL.ARM64-v8a.apk", "browser_download_url": "$base/THAL.ARM64-v8a.apk", "size": 72401151 }$manifest$sums
                ]
              }
            ]
        """.trimIndent()
    }

    @Test
    fun discoverReportsFailureWhenMetadataFetchFailsForEligibleRelease() {
        // Regression: the newest eligible release's manifest and checksum fetches
        // both fail (server error). The old pipeline swallowed this and reported
        // "up to date". Discovery must say Failed(SERVER_ERROR) instead.
        val result = GitHubReleaseParser.discoverLatestStableUpdate(
            releasesArrayJson = singleReleaseJson("v1.3.0", withManifest = true, withSums = true),
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { throw UpdateHttpException(UpdateFailureKind.SERVER_ERROR, httpCode = 500, message = "HTTP 500") },
        )
        assertTrue(result is DiscoveryResult.Failed)
        assertEquals(UpdateFailureKind.SERVER_ERROR, (result as DiscoveryResult.Failed).kind)
        assertEquals(500, result.httpCode)
    }

    @Test
    fun discoverReportsInvalidResponseForMalformedJson() {
        val result = GitHubReleaseParser.discoverLatestStableUpdate(
            releasesArrayJson = "this is not json",
            installedVersion = SemVer(1, 0, 0),
            installedVersionCode = 10000L,
            installedAbi = "arm64-v8a",
            fetcher = { "" },
        )
        assertTrue(result is DiscoveryResult.Failed)
        assertEquals(UpdateFailureKind.INVALID_RESPONSE, (result as DiscoveryResult.Failed).kind)
    }

    @Test
    fun discoverReportsUpToDateOnlyWhenEveryNewerCandidateIsGenuinelyAbsent() {
        val result = GitHubReleaseParser.discoverLatestStableUpdate(
            releasesArrayJson = singleReleaseJson("v1.2.0", withManifest = false, withSums = false),
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { "" },
        )
        assertTrue(result is DiscoveryResult.UpToDate)
    }

    @Test
    fun discoverStillFindsReleaseViaChecksumsWhenManifestFetchFails() {
        val sha = "f6".repeat(32)
        val result = GitHubReleaseParser.discoverLatestStableUpdate(
            releasesArrayJson = singleReleaseJson("v1.3.0", withManifest = true, withSums = true),
            installedVersion = SemVer(1, 2, 0),
            installedVersionCode = 10200L,
            installedAbi = "arm64-v8a",
            fetcher = { url ->
                if (url.endsWith("update-manifest.json")) {
                    throw UpdateHttpException(UpdateFailureKind.OFFLINE, message = "offline")
                }
                "$sha  THAL.ARM64-v8a.apk\n"
            },
        )
        assertTrue(result is DiscoveryResult.Found)
        assertEquals(sha, (result as DiscoveryResult.Found).release.sha256)
    }

    @Test
    fun failedDiscoveryLeavesCacheStampAndCachedReleaseUntouched() {
        var now = 1_700_000_000_000L
        val store = InMemoryStore()
        val policy = UpdateCheckPolicy(store, UpdateClock { now })
        val release = sampleRelease(SemVer(1, 3, 0))
        policy.applyDiscovery(DiscoveryResult.Found(release))

        // A later failed check (a day on) must neither stamp the cache window
        // nor evict the previously cached release.
        now += AppUpdateConfig.CACHE_WINDOW_MS + 60_000L
        val stampBefore = store.getLong(UpdateCheckPolicy.KEY_LAST_CHECK_MS, 0L)
        policy.applyDiscovery(DiscoveryResult.Failed(UpdateFailureKind.RATE_LIMITED, httpCode = 429))
        assertEquals(stampBefore, store.getLong(UpdateCheckPolicy.KEY_LAST_CHECK_MS, 0L))
        assertEquals(release, policy.cachedRelease())

        // A successful no-update check does stamp and clear, which is correct.
        policy.applyDiscovery(DiscoveryResult.UpToDate)
        assertNull(policy.cachedRelease())
        assertTrue(policy.shouldSkipNetworkCheck(force = false))
    }

    // --- 7. Bounded retry with backoff for transient failures ---

    @Test
    fun fetchWithRetryRetriesTransientFailuresWithBackoff() {
        var attempts = 0
        val sleeps = mutableListOf<Long>()
        val body = fetchWithRetry({
            attempts++
            if (attempts < 3) {
                throw UpdateHttpException(UpdateFailureKind.SERVER_ERROR, httpCode = 503, message = "HTTP 503")
            }
            "{}"
        }, sleeper = { sleeps += it })
        assertEquals("{}", body)
        assertEquals(3, attempts)
        assertEquals(listOf(1_000L, 2_000L), sleeps)
    }

    @Test
    fun fetchWithRetryHonoursRetryAfterAndNeverRetriesPermanentErrors() {
        val sleeps = mutableListOf<Long>()
        var attempts = 0
        val body = fetchWithRetry({
            attempts++
            if (attempts == 1) {
                throw UpdateHttpException(
                    UpdateFailureKind.RATE_LIMITED, httpCode = 429, retryAfterMs = 5_000L, message = "HTTP 429",
                )
            }
            "ok"
        }, sleeper = { sleeps += it })
        assertEquals("ok", body)
        assertEquals(listOf(5_000L), sleeps)

        var clientAttempts = 0
        try {
            fetchWithRetry({
                clientAttempts++
                throw UpdateHttpException(UpdateFailureKind.CLIENT_ERROR, httpCode = 404, message = "HTTP 404")
            }, sleeper = { sleeps += it })
            org.junit.Assert.fail("expected UpdateHttpException")
        } catch (e: UpdateHttpException) {
            assertEquals(UpdateFailureKind.CLIENT_ERROR, e.kind)
        }
        assertEquals(1, clientAttempts)
    }

    @Test
    fun fetchWithRetryGivesUpAfterBoundedAttempts() {
        var attempts = 0
        try {
            fetchWithRetry({
                attempts++
                throw UpdateHttpException(UpdateFailureKind.OFFLINE, message = "offline")
            }, sleeper = {})
            org.junit.Assert.fail("expected UpdateHttpException")
        } catch (e: UpdateHttpException) {
            assertEquals(UpdateFailureKind.OFFLINE, e.kind)
        }
        assertEquals(3, attempts)
    }

    // --- 8. Version comparison edges ---

    @Test
    fun versionComparisonIsNumericNotLexicographic() {
        assertTrue(SemVer(1, 10, 0) > SemVer(1, 9, 0))
        assertEquals(SemVer(1, 4, 0), SemVer.parseStable("v1.4.0"))
        assertEquals(SemVer(1, 4, 0), SemVer.parseStable("1.4.0"))
        assertNull(SemVer.parseInstalled(null))
        assertNull(SemVer.parseInstalled("  "))
        assertNull(SemVer.parseInstalled("nightly"))
    }
}
