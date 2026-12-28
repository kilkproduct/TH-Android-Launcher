package org.touhou.android

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * This launcher's own language repository: the manifest that says which
 * translation packages exist, and the checks that make their bytes trusted.
 *
 * Packages are built by `scripts/build_language_packages.py` from Touhou
 * Patch Center's published thcrap patches and committed to the
 * `language-data` branch of THIS repository under `languages/` (see
 * docs/localization.md). The app therefore never downloads patch files
 * from a third-party server, a release asset, or a CI artifact at
 * install time:
 *
 * 1. Fetch `manifest.json` from the repository's `language-data` branch
 *    (the on-device cache is the last resort).
 * 2. When a signing public key is pinned below, verify the manifest's
 *    RSA signature (`manifest.json.sig`); once any signature has verified,
 *    unsigned manifests are refused from then on.
 * 3. Download the one package the manifest names for (language, game) and
 *    verify its SHA-256 against the manifest before anything is installed.
 *
 * A manifest that fails validation is rejected whole (fail closed): it is
 * the trust root for every byte that follows, so a half-valid one is worse
 * than none — the cached copy or an honest error takes its place.
 */
internal object LanguageRepository {

    /** Manifest schema this build understands. Newer schemas are refused. */
    const val SUPPORTED_SCHEMA = 1

    /** Branch of this repository that carries the published packages. */
    const val DATA_BRANCH = "language-data"

    /**
     * The one distribution home: `languages/` on the [DATA_BRANCH] branch,
     * served as raw files by GitHub. Packages and `manifest.json` live
     * there and nowhere else (no release assets, no CI artifacts).
     */
    const val REPOSITORY_BASE =
        "https://raw.githubusercontent.com/kilkproduct/TH-Android-Launcher/$DATA_BRANCH/languages"

    /** Manifest locations in trust order (currently exactly one). */
    val BASES: List<String> = listOf(REPOSITORY_BASE)

    /**
     * RSA-2048 public key (SubjectPublicKeyInfo, base64) pinning manifest
     * signatures, or empty while signing is not provisioned.
     *
     * Provisioning (one-time, repository owner; docs/localization.md): add
     * the private key as the `LANGUAGE_MANIFEST_SIGNING_KEY_PEM` CI secret
     * and paste the matching public key here. While this is empty the app
     * accepts manifests over HTTPS from this repository's data branch
     * only — the documented bootstrap window. As soon as a valid
     * signature is seen, [LanguageManifestFetcher] persists that fact
     * and refuses unsigned manifests afterwards, so a later compromise
     * of the data branch alone (without the signing key) cannot
     * downgrade the client.
     */
    const val MANIFEST_PUBLIC_KEY_SPKI_BASE64 = ""

    /** The published manifest is a few hundred KiB; cap it like other metadata. */
    const val MAX_MANIFEST_BYTES = 4L * 1024L * 1024L

    /** One downloadable package: a per-(language, game) zip plus its integrity. */
    data class PackageEntry(
        /** Asset file name, e.g. `lang_en-th06.zip` (no directories). */
        val file: String,
        /** Expected SHA-256 of the zip bytes, lowercase hex. */
        val sha256: String,
        /** Exact zip length in bytes as published. */
        val sizeBytes: Long,
        /** Upstream patch ids merged into the zip, dependencies first. */
        val patches: List<String>,
        /** Entries packaged (verbatim + diff + unsupported). */
        val files: Int,
        /** Entries the launcher can load verbatim (incl. TH06 archives). */
        val verbatim: Int,
        /**
         * Packaged dialogue `.jdiff` diffs (msg/end families) that the
         * engines apply to the base message files at load time. Absent
         * (0) in manifests published before diff packaging.
         */
        val diff: Int,
        /** Packaged entries skipped at install (thcrap scripts, other diffs). */
        val unsupported: Int,
        /**
         * Dialogue diffs excluded from the zip. Only manifests published
         * before diff packaging carry a non-zero value; current ones omit
         * the key entirely.
         */
        val jdiffExcluded: Int,
    )

    /** One language in the manifest and the games it ships packages for. */
    data class LanguageEntry(
        /** Catalogue code, e.g. `lang_en`. */
        val code: String,
        /** Short ISO code, e.g. `en`. */
        val shortCode: String,
        /** Display name from the manifest, e.g. `English`. */
        val name: String,
        /** Upstream patch id this language is built from. */
        val patch: String,
        /** Game id -> package. Games without an entry ship nothing loadable. */
        val games: Map<String, PackageEntry>,
    )

    /** The published language-repository manifest. */
    data class Manifest(
        val schema: Int,
        val generatedAt: String,
        /** Upstream attribution (`Touhou Patch Center (thpatch)`). */
        val sourceName: String,
        val languages: List<LanguageEntry>,
    ) {
        fun language(code: String): LanguageEntry? = languages.firstOrNull { it.code == code }

        fun packageFor(code: String, gameId: String): PackageEntry? =
            language(code)?.games?.get(gameId.lowercase())

        fun codes(): List<String> = languages.map { it.code }
    }

    private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")
    private val PACKAGE_FILE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.zip$")

    /**
     * Parses and validates a published manifest, or returns null when it
     * is not a manifest this build can trust: wrong/unsupported schema,
     * malformed JSON, or any package entry without a well-formed SHA-256,
     * file name, size and counts.
     */
    fun parse(text: String): Manifest? {
        val json = try {
            JSONObject(text)
        } catch (malformed: JSONException) {
            return null
        }
        val schema = json.optInt("schema", -1)
        if (schema != SUPPORTED_SCHEMA) return null
        val languagesJson = json.optJSONArray("languages") ?: return null
        if (languagesJson.length() == 0) return null
        val languages = mutableListOf<LanguageEntry>()
        val seenCodes = mutableSetOf<String>()
        for (i in 0 until languagesJson.length()) {
            val entry = languagesJson.optJSONObject(i) ?: return null
            val code = entry.optString("code").trim()
            if (code.isEmpty() || !seenCodes.add(code)) return null
            val gamesJson = entry.optJSONObject("games") ?: return null
            val games = mutableMapOf<String, PackageEntry>()
            for (gameId in gamesJson.keys()) {
                games[gameId] = parsePackage(gamesJson.optJSONObject(gameId)) ?: return null
            }
            languages += LanguageEntry(
                code = code,
                shortCode = entry.optString("shortCode").ifBlank { code.removePrefix("lang_") },
                name = entry.optString("name").ifBlank { code },
                patch = entry.optString("patch").ifBlank { code },
                games = games,
            )
        }
        val sourceName = json.optJSONObject("source")?.optString("name")
            ?.takeIf { it.isNotBlank() } ?: "Touhou Patch Center (thpatch)"
        return Manifest(
            schema = schema,
            generatedAt = json.optString("generatedAt"),
            sourceName = sourceName,
            languages = languages,
        )
    }

    private fun parsePackage(json: JSONObject?): PackageEntry? {
        if (json == null) return null
        val file = json.optString("file")
        if (!PACKAGE_FILE_PATTERN.matches(file)) return null
        val sha256 = json.optString("sha256").lowercase()
        if (!SHA256_PATTERN.matches(sha256)) return null
        val sizeBytes = json.optLong("sizeBytes", -1L)
        if (sizeBytes <= 0L) return null
        val files = json.optInt("files", -1)
        val verbatim = json.optInt("verbatim", -1)
        val diff = json.optInt("diff", 0)
        val unsupported = json.optInt("unsupported", -1)
        val jdiffExcluded = json.optInt("jdiffExcluded", 0)
        if (files < 0 || verbatim < 0 || diff < 0 || unsupported < 0 || jdiffExcluded < 0) return null
        if (verbatim + diff + unsupported != files) return null
        val patches = mutableListOf<String>()
        json.optJSONArray("patches")?.let { array ->
            for (i in 0 until array.length()) {
                array.optString(i).takeIf { it.isNotBlank() }?.let(patches::add)
            }
        }
        return PackageEntry(
            file = file,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            patches = patches,
            files = files,
            verbatim = verbatim,
            diff = diff,
            unsupported = unsupported,
            jdiffExcluded = jdiffExcluded,
        )
    }

    /** Lowercase hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** Lowercase hex SHA-256 of [file], streamed so packages need not fit in memory. */
    fun sha256HexOfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Whether two hex digests match, compared without a length shortcut. */
    fun hashesEqual(first: String, second: String): Boolean =
        MessageDigest.isEqual(
            first.lowercase().toByteArray(Charsets.UTF_8),
            second.lowercase().toByteArray(Charsets.UTF_8),
        )

    /** Whether [data] is the downloaded package the manifest promised. */
    fun verifySha256(data: ByteArray, expectedSha256: String): Boolean =
        hashesEqual(sha256Hex(data), expectedSha256)

    /**
     * Verifies an RSA-2048/SHA-256 signature over [manifestBytes] against
     * the pinned [publicKeySpkiBase64] key. An empty pin never verifies:
     * signature enforcement only engages once a real key is provisioned.
     */
    fun verifyManifestSignature(
        manifestBytes: ByteArray,
        signatureBytes: ByteArray,
        publicKeySpkiBase64: String,
    ): Boolean {
        if (publicKeySpkiBase64.isBlank()) return false
        return runCatching {
            val keyBytes = Base64.getMimeDecoder().decode(publicKeySpkiBase64)
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(keyBytes))
            Signature.getInstance("SHA256withRSA").apply {
                initVerify(publicKey)
                update(manifestBytes)
            }.verify(signatureBytes)
        }.getOrDefault(false)
    }
}

/**
 * Fetches the language manifest from this repository's data branch, verifies
 * it (including the pinned signature when provisioned), caches the last
 * good copy, and degrades honestly: fresh manifest, cached manifest
 * (marked stale by the caller), or a failure — never an empty list
 * dressed up as "no languages".
 *
 * Blocking I/O; callers run it on a background thread.
 */
internal class LanguageManifestFetcher(
    private val cacheDir: File,
    private val open: (String) -> TranslationInstaller.Fetched =
        { url -> BoundedDownloads.openHttpsUrl(url) },
    private val publicKeySpkiBase64: String =
        LanguageRepository.MANIFEST_PUBLIC_KEY_SPKI_BASE64,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {

    /** What a [fetch] produced. [Failed] carries diagnostics for the error log. */
    sealed interface Result {
        /** Downloaded, verified and cached just now; packages live at [baseUrl]. */
        data class Fresh(val manifest: LanguageRepository.Manifest, val baseUrl: String) : Result

        /** The last good cached manifest; [fetchedAtMs] says how old it is. */
        data class Cached(
            val manifest: LanguageRepository.Manifest,
            val baseUrl: String,
            val fetchedAtMs: Long,
        ) : Result

        /** Nothing reachable and nothing cached: discovery honestly failed. */
        data class Failed(val detail: String) : Result
    }

    private data class CacheMeta(
        val baseUrl: String,
        val fetchedAtMs: Long,
        /** A valid signature was verified at some point: refuse unsigned now. */
        val signatureVerified: Boolean,
    )

    /**
     * Try each manifest location in order; on total failure fall back to
     * the cached manifest. A location whose bytes fail parse or signature
     * verification is skipped (the next location, then the cache) rather
     * than trusted.
     */
    fun fetch(): Result {
        val priorMeta = readMeta()
        var firstFailure: String? = null
        for (base in LanguageRepository.BASES) {
            try {
                val bytes = downloadBytes("$base/manifest.json", LanguageRepository.MAX_MANIFEST_BYTES)
                var signatureVerified = false
                if (publicKeySpkiBase64.isNotBlank()) {
                    val signature = runCatching {
                        downloadBytes("$base/manifest.json.sig", MAX_SIGNATURE_BYTES)
                    }.getOrNull()
                    if (signature != null) {
                        if (!LanguageRepository.verifyManifestSignature(
                                bytes, signature, publicKeySpkiBase64,
                            )
                        ) {
                            firstFailure = firstFailure ?: "manifest signature invalid at $base"
                            continue
                        }
                        signatureVerified = true
                    } else if (priorMeta?.signatureVerified == true) {
                        firstFailure = firstFailure ?: "signed manifest required but missing at $base"
                        continue
                    }
                }
                val manifest = LanguageRepository.parse(bytes.toString(Charsets.UTF_8))
                    ?: run {
                        firstFailure = firstFailure ?: "manifest at $base failed validation"
                        continue
                    }
                val meta = CacheMeta(
                    baseUrl = base,
                    fetchedAtMs = nowMs(),
                    signatureVerified = (priorMeta?.signatureVerified == true) || signatureVerified,
                )
                writeCache(bytes, meta)
                return Result.Fresh(manifest, base)
            } catch (failure: Exception) {
                val message = failure.message ?: failure.javaClass.simpleName
                // A 404 on manifest.json means the repository has no
                // published catalogue (yet) — an honest, very different
                // failure from a flaky connection, and the user-facing
                // wording must not blame the user's internet for it.
                firstFailure = firstFailure ?: if (message.startsWith("HTTP 404")) {
                    "HTTP 404: the language repository has not published its catalogue yet"
                } else {
                    message
                }
            }
        }
        val cached = readCache()
        return cached ?: Result.Failed(firstFailure ?: "language repository unreachable")
    }

    private fun downloadBytes(url: String, maxBytes: Long): ByteArray {
        val fetched = open(url)
        return fetched.stream.use { input ->
            BoundedDownloads.readBounded(input, maxBytes, fetched.contentLength)
        }
    }

    private fun readCache(): Result.Cached? {
        val manifestFile = File(cacheDir, CACHE_MANIFEST_NAME)
        if (!manifestFile.isFile) return null
        val text = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val manifest = LanguageRepository.parse(text) ?: return null
        val meta = readMeta()
        return Result.Cached(
            manifest = manifest,
            baseUrl = meta?.baseUrl ?: LanguageRepository.REPOSITORY_BASE,
            fetchedAtMs = meta?.fetchedAtMs ?: 0L,
        )
    }

    private fun readMeta(): CacheMeta? {
        val metaFile = File(cacheDir, CACHE_META_NAME)
        if (!metaFile.isFile) return null
        val lines = runCatching { metaFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val values = lines.lineSequence().mapNotNull { line ->
            val split = line.indexOf('=')
            if (split <= 0) null else line.substring(0, split) to line.substring(split + 1)
        }.toMap()
        // A cached base from an older distribution home (release assets)
        // is remapped: package URLs must follow the one current base.
        val storedBase = values["baseUrl"]
        return CacheMeta(
            baseUrl = if (storedBase != null && storedBase in LanguageRepository.BASES) {
                storedBase
            } else {
                LanguageRepository.REPOSITORY_BASE
            },
            fetchedAtMs = values["fetchedAtMs"]?.toLongOrNull() ?: 0L,
            signatureVerified = values["signatureVerified"] == "true",
        )
    }

    private fun writeCache(manifestBytes: ByteArray, meta: CacheMeta) {
        if (!cacheDir.isDirectory && !cacheDir.mkdirs()) return
        val metaText = buildString {
            append("baseUrl=").append(meta.baseUrl).append('\n')
            append("fetchedAtMs=").append(meta.fetchedAtMs).append('\n')
            append("signatureVerified=").append(meta.signatureVerified).append('\n')
        }
        writeAtomically(File(cacheDir, CACHE_MANIFEST_NAME), manifestBytes)
        writeAtomically(File(cacheDir, CACHE_META_NAME), metaText.toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, ".incoming-${target.name}")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                if (target.exists() && !target.delete()) return
                if (!temp.renameTo(target)) return
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    companion object {
        const val CACHE_MANIFEST_NAME = "manifest.json"
        const val CACHE_META_NAME = "manifest-meta.txt"

        /** A 2048-bit RSA signature is 256 bytes; this cap is generous headroom. */
        const val MAX_SIGNATURE_BYTES = 64L * 1024L
    }
}

/**
 * Shared bounded-download plumbing for the language repository: capped
 * reads that refuse truncated bodies, retry classification, and an HTTPS
 * opener that only follows redirects to this repository's raw-content
 * host.
 */
internal object BoundedDownloads {

    /** Hosts a language-repository download may ever touch. */
    val TRUSTED_HOSTS: Set<String> = setOf("raw.githubusercontent.com")

    private const val MAX_REDIRECTS = 5

    /**
     * Reads [input] in 8 KiB chunks, reporting progress with the server's
     * declared [expectedLength] as the total when known (-1 when absent).
     *
     * A body shorter than its declared length is a truncated download, not
     * a complete file: HTTP stacks report a clean EOF for a connection
     * dropped mid-body, so without this check an interrupted transfer was
     * accepted as if complete. An empty body is likewise refused for
     * assets when [requireNonEmpty] is set.
     */
    fun readBounded(
        input: InputStream,
        maxBytes: Long,
        expectedLength: Long = -1L,
        requireNonEmpty: Boolean = false,
        onProgress: ((transferred: Long, total: Long) -> Unit)? = null,
    ): ByteArray {
        val buffer = ByteArray(8192)
        val output = java.io.ByteArrayOutputStream()
        var transferred = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            transferred += count
            if (transferred > maxBytes) {
                throw IOException("Download is larger than the $maxBytes byte limit")
            }
            output.write(buffer, 0, count)
            onProgress?.invoke(transferred, expectedLength)
        }
        if (expectedLength >= 0 && transferred != expectedLength) {
            throw IOException(
                "Download truncated: expected $expectedLength bytes but received $transferred"
            )
        }
        if (requireNonEmpty && transferred == 0L) {
            throw IOException("Server returned an empty file")
        }
        return output.toByteArray()
    }

    /**
     * Whether a failed download is worth retrying: transport errors,
     * truncations and 5xx/429 answers are; a definitive 4xx (missing file)
     * is not — retrying a 404 only delays the honest error.
     */
    fun isRetryable(failure: IOException): Boolean {
        val message = failure.message ?: return true
        if (!message.startsWith("HTTP ")) return true
        val code = message.removePrefix("HTTP ").takeWhile { it.isDigit() }.toIntOrNull() ?: return true
        return code == 429 || code in 500..599
    }

    /**
     * Opens [url] for reading over HTTPS. Redirects are followed manually
     * (at most [MAX_REDIRECTS]) and every hop — including the first — must
     * be HTTPS on a trusted host, so a crafted redirect can never bounce the
     * download to an arbitrary server.
     */
    fun openHttpsUrl(url: String): TranslationInstaller.Fetched {
        var current = url
        var redirects = 0
        while (true) {
            val parsed = try {
                URL(current)
            } catch (malformed: Exception) {
                throw IOException("Invalid download URL: $current", malformed)
            }
            if (!parsed.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS download URL: $current")
            }
            if (parsed.host.lowercase() !in TRUSTED_HOSTS) {
                throw IOException("Refusing download from untrusted host: ${parsed.host}")
            }
            val connection = (parsed.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "TH-Android-Launcher")
            }
            val code = try {
                connection.responseCode
            } catch (failure: IOException) {
                connection.disconnect()
                throw failure
            }
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                redirects++
                if (redirects > MAX_REDIRECTS) {
                    throw IOException("Too many redirects downloading $url")
                }
                if (location.isNullOrBlank()) {
                    throw IOException("HTTP $code for $current without a Location")
                }
                current = URL(parsed, location).toString()
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw IOException("HTTP $code for $current")
            }
            val delegate = try {
                connection.inputStream
            } catch (failure: IOException) {
                connection.disconnect()
                throw failure
            }
            val stream = object : InputStream() {
                override fun read(): Int = delegate.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
                override fun close() {
                    try {
                        delegate.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            }
            return TranslationInstaller.Fetched(stream, connection.contentLengthLong)
        }
    }

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
}
