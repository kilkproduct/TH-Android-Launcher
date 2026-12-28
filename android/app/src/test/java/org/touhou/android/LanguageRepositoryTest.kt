package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

/**
 * The manifest is the trust root for every translation byte the launcher
 * installs, so its validation and the fetcher's fallback order are pinned
 * here against stubbed downloads (no network, no real GitHub).
 */
class LanguageRepositoryTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun pkgJson(
        file: String = "lang_en-th06.zip",
        sha: String = "a".repeat(64),
        size: Long = 1234,
        files: Int = 3,
        verbatim: Int = 2,
        diff: Int = 0,
        unsupported: Int = 1,
        jdiff: Int = 0,
    ): String = """
        {"file":"$file","sha256":"$sha","sizeBytes":$size,
         "patches":["nmlgc/base_tsa","lang_en"],
         "files":$files,"verbatim":$verbatim,"diff":$diff,"unsupported":$unsupported,"jdiffExcluded":$jdiff}
    """.trimIndent()

    private fun manifestJson(
        games: String = "\"th06\": ${pkgJson()}",
        code: String = "lang_en",
        schema: Any = 1,
    ): String = """
        {"schema":$schema,"generatedAt":"2026-12-19T00:00:00Z",
         "source":{"name":"Touhou Patch Center (thpatch)"},
         "languages":[{"code":"$code","shortCode":"en","name":"English","patch":"$code","games":{$games}}]}
    """.trimIndent()

    // -- parsing -------------------------------------------------------------

    @Test
    fun `a well formed manifest parses and answers package lookups`() {
        val manifest = LanguageRepository.parse(manifestJson())!!

        assertEquals(1, manifest.schema)
        assertEquals(listOf("lang_en"), manifest.codes())
        val pkg = manifest.packageFor("lang_en", "th06")!!
        assertEquals("lang_en-th06.zip", pkg.file)
        assertEquals("a".repeat(64), pkg.sha256)
        assertEquals(1234L, pkg.sizeBytes)
        assertEquals(listOf("nmlgc/base_tsa", "lang_en"), pkg.patches)
        assertNull(manifest.packageFor("lang_en", "th07"))
        assertNull(manifest.packageFor("lang_pt", "th06"))
        assertEquals("Touhou Patch Center (thpatch)", manifest.sourceName)
    }

    @Test
    fun `dialogue diff counts parse and must reconcile with files`() {
        // Current shape: files = verbatim + diff + unsupported.
        val withDiff = LanguageRepository.parse(
            manifestJson(games = "\"th06\": ${pkgJson(files = 5, verbatim = 2, diff = 2, unsupported = 1)}")
        )!!
        val pkg = withDiff.packageFor("lang_en", "th06")!!
        assertEquals(2, pkg.diff)
        assertEquals(5, pkg.files)
        // A count that does not reconcile poisons the manifest.
        assertNull(
            LanguageRepository.parse(
                manifestJson(games = "\"th06\": ${pkgJson(files = 5, verbatim = 2, diff = 1, unsupported = 1)}")
            )
        )
        // Pre-diff manifests (no "diff" key, jdiffExcluded carried instead)
        // still parse: diff defaults to 0 and the old split reconciles.
        val legacyGames = "\"th06\": {\"file\":\"lang_en-th06.zip\",\"sha256\":\"" +
            "a".repeat(64) +
            "\",\"sizeBytes\":1234,\"patches\":[],\"files\":3,\"verbatim\":2," +
            "\"unsupported\":1,\"jdiffExcluded\":4}"
        val legacy = LanguageRepository.parse(manifestJson(games = legacyGames))!!
        assertEquals(0, legacy.packageFor("lang_en", "th06")!!.diff)
        assertEquals(4, legacy.packageFor("lang_en", "th06")!!.jdiffExcluded)
    }

    @Test
    fun `an uppercase sha256 is normalized not rejected`() {
        val manifest = LanguageRepository.parse(manifestJson(games = "\"th06\": ${pkgJson(sha = "A".repeat(64))}"))!!
        assertEquals("a".repeat(64), manifest.packageFor("lang_en", "th06")!!.sha256)
    }

    @Test
    fun `unsupported or missing schemas are refused`() {
        assertNull(LanguageRepository.parse(manifestJson(schema = 2)))
        assertNull(LanguageRepository.parse("""{"languages":[]}"""))
        assertNull(LanguageRepository.parse("""{"schema":1,"languages":[]}"""))
        assertNull(LanguageRepository.parse("not json at all"))
        assertNull(LanguageRepository.parse("""{"schema":1}"""))
    }

    @Test
    fun `malformed package entries poison the whole manifest`() {
        // Fail closed: one bad entry means the manifest cannot be trusted
        // as the root for the entries that look fine.
        val badPackages = listOf(
            pkgJson(sha = "a".repeat(63)),                 // short digest
            pkgJson(sha = "g".repeat(64)),                 // non-hex digest
            pkgJson(sha = ""),                             // missing digest
            pkgJson(file = "../evil.zip"),                 // traversal
            pkgJson(file = "sub/dir.zip"),                 // nested path
            pkgJson(file = "noext"),                       // not a zip name
            pkgJson(size = 0),                             // zero size
            pkgJson(size = -5),
            pkgJson(files = 3, verbatim = 1, unsupported = 1), // counts disagree
            pkgJson(files = -1, verbatim = 0, unsupported = 0),
        )
        for (bad in badPackages) {
            assertNull(
                "must reject: $bad",
                LanguageRepository.parse(manifestJson(games = "\"th06\": $bad")),
            )
        }
    }

    @Test
    fun `duplicate language codes are refused`() {
        val one = """{"code":"lang_en","shortCode":"en","name":"English","patch":"lang_en","games":{}}"""
        val text = """{"schema":1,"languages":[$one,$one]}"""
        assertNull(LanguageRepository.parse(text))
    }

    // -- SHA-256 -------------------------------------------------------------

    @Test
    fun `sha256 matches the known vector for abc`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            LanguageRepository.sha256Hex("abc".toByteArray()),
        )
        assertTrue(LanguageRepository.verifySha256("abc".toByteArray(), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertFalse(LanguageRepository.verifySha256("abd".toByteArray(), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertTrue(LanguageRepository.hashesEqual("AB".repeat(32), "ab".repeat(32)))
        assertFalse(LanguageRepository.hashesEqual("ab".repeat(32), "ba".repeat(32)))
    }

    // -- signatures ----------------------------------------------------------

    private fun rsaKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun sign(key: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withRSA").apply {
            initSign(key)
            update(data)
        }.sign()

    private fun pinOf(public: PublicKey): String = Base64.getEncoder().encodeToString(public.encoded)

    @Test
    fun `manifest signatures verify against the pinned key only`() {
        val pair = rsaKeyPair()
        val other = rsaKeyPair()
        val manifest = manifestJson().toByteArray()
        val signature = sign(pair.private, manifest)
        val pin = pinOf(pair.public)

        assertTrue(LanguageRepository.verifyManifestSignature(manifest, signature, pin))
        // Tampered manifest, wrong key and empty pin never verify.
        assertFalse(LanguageRepository.verifyManifestSignature(manifest + byteArrayOf(0), signature, pin))
        assertFalse(LanguageRepository.verifyManifestSignature(manifest, signature, pinOf(other.public)))
        assertFalse(LanguageRepository.verifyManifestSignature(manifest, signature, ""))
    }

    // -- fetcher -------------------------------------------------------------

    private class FakeRemote(private val handler: (String) -> ByteArray) {
        val requested = mutableListOf<String>()
        fun open(url: String): TranslationInstaller.Fetched {
            requested += url
            val bytes = handler(url)
            return TranslationInstaller.Fetched(bytes.inputStream(), bytes.size.toLong())
        }
    }

    private fun http404(url: String): Nothing = throw IOException("HTTP 404 for $url")

    @Test
    fun `fetch reads the repository data branch and caches the manifest for offline use`() {
        val cacheDir = temporary.newFolder("repo-cache")
        val manifestBytes = manifestJson().toByteArray()
        val remote = FakeRemote { url ->
            when {
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json" -> manifestBytes
                else -> http404(url)
            }
        }

        val fresh = LanguageManifestFetcher(cacheDir, remote::open).fetch()

        assertTrue(fresh is LanguageManifestFetcher.Result.Fresh)
        fresh as LanguageManifestFetcher.Result.Fresh
        assertEquals(LanguageRepository.REPOSITORY_BASE, fresh.baseUrl)
        assertEquals(listOf("lang_en"), fresh.manifest.codes())
        assertTrue(File(cacheDir, "manifest.json").isFile)

        // Offline now: the cached copy answers, marked by its recorded base.
        val offline = FakeRemote { url -> throw IOException("offline: $url") }
        val cached = LanguageManifestFetcher(cacheDir, offline::open).fetch()
        assertTrue(cached is LanguageManifestFetcher.Result.Cached)
        cached as LanguageManifestFetcher.Result.Cached
        assertEquals(LanguageRepository.REPOSITORY_BASE, cached.baseUrl)
        assertEquals(listOf("lang_en"), cached.manifest.codes())
    }

    @Test
    fun `fetch fails honestly when nothing is reachable and nothing is cached`() {
        val cacheDir = temporary.newFolder("repo-cache-empty")
        val remote = FakeRemote { url -> throw IOException("offline: $url") }

        val result = LanguageManifestFetcher(cacheDir, remote::open).fetch()

        assertTrue(result is LanguageManifestFetcher.Result.Failed)
        assertTrue((result as LanguageManifestFetcher.Result.Failed).detail.isNotBlank())
        // The one distribution home was tried before giving up.
        assertTrue(remote.requested.any { it.startsWith(LanguageRepository.REPOSITORY_BASE) })
    }

    @Test
    fun `a 404 manifest means the repository is not published yet`() {
        // Before the first real publish the language-data branch does not
        // exist, so manifest.json answers 404. That must be reported as
        // "not published yet", never as the user's connection failing.
        val cacheDir = temporary.newFolder("repo-cache-unpublished")
        val remote = FakeRemote { url -> http404(url) }

        val result = LanguageManifestFetcher(cacheDir, remote::open).fetch()

        assertTrue(result is LanguageManifestFetcher.Result.Failed)
        assertTrue(
            (result as LanguageManifestFetcher.Result.Failed).detail.contains("not published")
        )
    }

    @Test
    fun `an invalid manifest at the repository is refused honestly`() {
        val cacheDir = temporary.newFolder("repo-cache-invalid")
        val remote = FakeRemote { url ->
            when {
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json" ->
                    "this is not a manifest".toByteArray()
                else -> http404(url)
            }
        }

        val result = LanguageManifestFetcher(cacheDir, remote::open).fetch()

        assertTrue(result is LanguageManifestFetcher.Result.Failed)
        assertFalse(File(cacheDir, "manifest.json").exists())
    }

    @Test
    fun `once a signature verified unsigned manifests are refused`() {
        val cacheDir = temporary.newFolder("repo-cache-signed")
        val pair = rsaKeyPair()
        val manifestBytes = manifestJson().toByteArray()
        val signature = sign(pair.private, manifestBytes)
        val pin = pinOf(pair.public)

        val signedRemote = FakeRemote { url ->
            when {
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json" -> manifestBytes
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json.sig" -> signature
                else -> http404(url)
            }
        }
        val first = LanguageManifestFetcher(cacheDir, signedRemote::open, publicKeySpkiBase64 = pin).fetch()
        assertTrue(first is LanguageManifestFetcher.Result.Fresh)

        // The data branch is compromised afterwards: manifest served unsigned.
        // The fetcher must NOT accept it fresh — only the cached copy counts.
        val unsignedRemote = FakeRemote { url ->
            when {
                url.endsWith("manifest.json") -> manifestBytes
                else -> http404(url) // .sig missing everywhere
            }
        }
        val second = LanguageManifestFetcher(cacheDir, unsignedRemote::open, publicKeySpkiBase64 = pin).fetch()
        assertTrue(
            "unsigned manifest must be refused after a signature verified, got $second",
            second is LanguageManifestFetcher.Result.Cached,
        )
    }

    @Test
    fun `an invalid signature is rejected even with nothing cached`() {
        val cacheDir = temporary.newFolder("repo-cache-badsig")
        val pair = rsaKeyPair()
        val other = rsaKeyPair()
        val manifestBytes = manifestJson().toByteArray()
        val forged = sign(other.private, manifestBytes) // signed by the wrong key
        val remote = FakeRemote { url ->
            when {
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json" -> manifestBytes
                url == "${LanguageRepository.REPOSITORY_BASE}/manifest.json.sig" -> forged
                else -> http404(url)
            }
        }

        val result = LanguageManifestFetcher(
            cacheDir, remote::open, publicKeySpkiBase64 = pinOf(pair.public),
        ).fetch()

        assertTrue(result is LanguageManifestFetcher.Result.Failed)
        assertFalse(File(cacheDir, "manifest.json").exists())
    }
}
