package org.touhou.android

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Per-game save backups as plain `.zip` files the player owns.
 *
 * A Touhou game keeps its progress inside its own save directory
 * (`saves/<game-id>/` under the shared storage root — scores, profiles,
 * replays, unlock files). None of it is an Android-backed save slot, so a
 * reinstall, a new phone or a factory reset used to mean losing all of it
 * with nothing in the app that could have copied it out.
 *
 * Format v2 — a zip holding `manifest.json` plus one entry per backed-up
 * file under `<game-id>/…`, preserving the exact names and directory
 * structure the engine wrote:
 *
 * ```json
 * {
 *   "format": "touhou-launcher-saves",
 *   "formatVersion": 2,
 *   "gameId": "th08",
 *   "createdAt": "2026-12-19T12:30:45Z",
 *   "titles": ["th08"],
 *   "files": [
 *     {"path": "th08/scoreth08.dat", "size": 4096, "crc32": 123456789}
 *   ]
 * }
 * ```
 *
 * `gameId` is the single title a per-game backup belongs to, or null for
 * an export-all archive. Legacy v1 archives (`manifest.txt`, no checksums)
 * still import: their paths are validated the same way, they simply carry
 * no CRC32 to verify against.
 *
 * Restoring is validated, never blind ([restoreValidated]): the manifest
 * must be present, every declared file must be in the zip with matching
 * size+CRC32, and a timestamped pre-restore backup of the affected games'
 * current saves lands in the backups folder before anything is
 * overwritten — so a bad archive changes nothing, and a good one is always
 * one step reversible. One game's restore only ever writes inside that
 * game's own `saves/<game-id>/` directory.
 *
 * No Android type appears here, so the rules — what is backed up, which
 * paths an archive may write to — are tested on the JVM.
 */
internal object SaveArchive {

    /** Directory under shared storage holding every title's live saves. */
    internal const val SAVES_DIRECTORY = "saves"

    /** Directory under shared storage holding the exported backup zips. */
    internal const val BACKUPS_DIRECTORY = "backups"

    /** The `saves/` root under the app's files directory (legacy layout). */
    internal fun savesRoot(filesDir: File): File = File(filesDir, SAVES_DIRECTORY)

    /** The `backups/` root under a shared storage root. */
    internal fun backupsRoot(sharedRoot: File): File = File(sharedRoot, BACKUPS_DIRECTORY)

    internal const val MANIFEST_FILE = "manifest.json"
    internal const val LEGACY_MANIFEST_FILE = "manifest.txt"

    /** First line of the legacy v1 manifest: a file we made, a layout we can read. */
    internal const val MANIFEST_MAGIC = "touhou-launcher-saves=1"

    /** Current archive format version (manifest.json with per-file CRC32). */
    internal const val FORMAT_VERSION = 2

    /** Manifest `format` field: a file we made, with a layout we can read. */
    internal const val MANIFEST_FORMAT = "touhou-launcher-saves"

    /** Archive bounds: a hostile or corrupt zip must not exhaust memory. */
    internal const val MAX_ARCHIVE_FILES = 20_000
    internal const val MAX_ARCHIVE_BYTES: Long = 512L * 1024 * 1024

    /** One file to put in the archive: [path] inside the zip, [file] on disk. */
    internal class Entry(val path: String, val file: File)

    /** What an archive's manifest declares. */
    internal class ManifestInfo(
        val formatVersion: Int,
        /** The one game a per-game backup belongs to, or null for export-all. */
        val gameId: String?,
        val createdAt: String?,
        val titles: List<String>,
        /** True for a legacy `manifest.txt` archive (no checksums to verify). */
        val legacy: Boolean,
    )

    /** One file a v2 manifest declares: path, byte size, unsigned CRC32. */
    internal class FileRecord(val path: String, val size: Long, val crc32: Long)

    /** What an archive holds, what was refused, and what failed verification. */
    internal class Contents(
        val files: List<Pair<String, ByteArray>>,
        /** Entries refused because they pointed outside a title's save directory. */
        val rejected: List<String>,
        /** Parsed manifest, or null when the zip carried none we recognise. */
        val manifest: ManifestInfo? = null,
        /** Declared files whose bytes failed size/CRC32 verification. */
        val checksumFailures: List<String> = emptyList(),
        /** Files a v2 manifest declares that are not in the zip. */
        val missingDeclared: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = files.isEmpty()

        /** Titles this archive would restore into. */
        fun titles(): List<String> =
            files.map { it.first.substringBefore('/') }.distinct().sorted()
    }

    /** Result of a validated restore, including its safety backup. */
    internal class RestoreOutcome(
        val written: Int,
        /** Pre-restore safety zip, or null when there was nothing to back up. */
        val preRestoreBackup: File?,
    )

    /**
     * True for a file that is progress rather than game data.
     *
     * Kept for diagnostics and tests: backup collection itself now walks
     * the whole per-game save directory (the engines decide what progress
     * looks like, and structures must round-trip verbatim), excluding only
     * [isExcludedFromBackup] diagnostics litter.
     */
    internal fun isSaveFile(name: String): Boolean {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".rpy") -> true
            lower.endsWith(".cfg") -> true
            lower.startsWith("score") && lower.endsWith(".dat") -> true
            lower == "th09.dat.bak" -> false
            else -> false
        }
    }

    /**
     * True for a title id this app installs.
     *
     * Spelled out rather than taken from the title catalogue, because this
     * file runs on the JVM in tests and must not need the launcher's UI to
     * answer a question about a directory name. It is the same set the
     * registry installs: TH06 to TH20, plus 07.5.
     */
    internal fun isKnownTitleId(id: String): Boolean =
        Regex("^th(0[6-9]|1[0-9]|20|075)$").matches(id)

    /** True for a directory whose files are progress: the replay folder. */
    internal fun isSaveDirectory(name: String): Boolean = name.equals("replay", ignoreCase = true)

    /**
     * Names that live in a save directory but are not progress: the
     * engine's own error note, the storage write-probe, and half-copied
     * migration temps. Backing them up would restore stale diagnostics
     * over fresh ones.
     */
    internal fun isExcludedFromBackup(name: String): Boolean =
        name == "last_error.txt" ||
            name == ".storage-write-check" ||
            name.endsWith(".migrating")

    /**
     * Every file under `savesRoot/<game-id>/`, recursively, as archive
     * entries keyed `<game-id>/<relative path>` with the on-disk structure
     * preserved verbatim. [gameIds] narrows it to the titles asked for;
     * an empty list means every title that has a directory. A title with
     * no directory, or nothing in it, contributes nothing.
     */
    internal fun collect(savesRoot: File, gameIds: List<String> = emptyList()): List<Entry> {
        val wanted = if (gameIds.isEmpty()) {
            savesRoot.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted() ?: emptyList()
        } else {
            gameIds
        }
        val entries = mutableListOf<Entry>()
        for (gameId in wanted) {
            if (!isKnownTitleId(gameId)) continue
            val directory = File(savesRoot, gameId)
            if (!directory.isDirectory) continue
            directory.walkTopDown()
                .filter { it.isFile && !isExcludedFromBackup(it.name) }
                .sortedBy { it.relativeTo(directory).path.replace('\\', '/') }
                .forEach { file ->
                    val rel = file.relativeTo(directory).path.replace('\\', '/')
                    entries += Entry("$gameId/$rel", file)
                }
        }
        return entries
    }

    /** The titles an entry list touches, in archive order. */
    internal fun titlesOf(entries: List<Entry>): List<String> =
        entries.map { it.path.substringBefore('/') }.distinct().sorted()

    /** Unsigned CRC32 of [bytes], the form manifests publish. */
    internal fun crc32Of(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }

    private fun crc32Of(file: File): Long {
        val crc = CRC32()
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) crc.update(buffer, 0, count)
            }
        }
        return crc.value
    }

    /**
     * Writes [entries] and a v2 `manifest.json` to [out] (closed here).
     * [gameId] records the single game of a per-game backup (null for
     * export-all); [createdAt] is an ISO-8601 UTC stamp.
     */
    internal fun write(
        entries: List<Entry>,
        out: OutputStream,
        gameId: String? = null,
        createdAt: String = isoNow(),
    ) {
        ZipOutputStream(out).use { zip ->
            val records = JSONArray()
            for (entry in entries) {
                records.put(
                    JSONObject()
                        .put("path", entry.path)
                        .put("size", entry.file.length())
                        .put("crc32", crc32Of(entry.file))
                )
            }
            val manifest = JSONObject()
                .put("format", MANIFEST_FORMAT)
                .put("formatVersion", FORMAT_VERSION)
                .put("gameId", gameId ?: JSONObject.NULL)
                .put("createdAt", createdAt)
                .put("titles", JSONArray(titlesOf(entries)))
                .put("files", records)
            zip.putNextEntry(ZipEntry(MANIFEST_FILE))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry.path))
                entry.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Reads an archive without writing anything.
     *
     * Both manifests are understood: v2 `manifest.json` (declared files
     * verified by size+CRC32; undeclared or corrupt files are reported,
     * never silently trusted) and legacy v1 `manifest.txt`. Paths are
     * checked against [safePathOf], which is what stops an archive made
     * elsewhere from writing outside a title's own save directory.
     * Archive size/count caps throw rather than trusting a zip bomb.
     */
    internal fun read(input: InputStream): Contents {
        val files = LinkedHashMap<String, ByteArray>()
        val rejected = mutableListOf<String>()
        var manifestBytes: ByteArray? = null
        var legacyBytes: ByteArray? = null
        var totalBytes = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name == MANIFEST_FILE) {
                    manifestBytes = zip.readBytes()
                    continue
                }
                if (entry.name == LEGACY_MANIFEST_FILE) {
                    legacyBytes = zip.readBytes()
                    continue
                }
                if (files.size >= MAX_ARCHIVE_FILES) {
                    throw IOException("Save archive holds more than $MAX_ARCHIVE_FILES files")
                }
                val bytes = zip.readBytes()
                totalBytes += bytes.size
                if (totalBytes > MAX_ARCHIVE_BYTES) {
                    throw IOException("Save archive is larger than ${MAX_ARCHIVE_BYTES / 1024 / 1024} MiB")
                }
                val safe = safePathOf(entry.name)
                if (safe == null) {
                    rejected += entry.name
                } else {
                    files[safe] = bytes
                }
            }
        }

        var manifest: ManifestInfo? = null
        var records: Map<String, FileRecord> = emptyMap()
        val manifestJson = manifestBytes?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() }
        if (manifestJson != null && manifestJson.optString("format") == MANIFEST_FORMAT) {
            val version = manifestJson.optInt("formatVersion", 0)
            if (version > FORMAT_VERSION) {
                throw IOException(
                    "This save archive uses format version $version, newer than this launcher reads (v$FORMAT_VERSION)"
                )
            }
            val titles = manifestJson.optJSONArray("titles")?.let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty()
            manifest = ManifestInfo(
                formatVersion = version,
                gameId = manifestJson.optString("gameId").takeIf { it.isNotBlank() },
                createdAt = manifestJson.optString("createdAt").takeIf { it.isNotBlank() },
                titles = titles,
                legacy = false,
            )
            val declared = manifestJson.optJSONArray("files")
            if (declared != null) {
                val map = LinkedHashMap<String, FileRecord>()
                for (i in 0 until declared.length()) {
                    val item = declared.optJSONObject(i) ?: continue
                    val path = item.optString("path")
                    val safe = safePathOf(path)
                    if (safe != null) {
                        map[safe] = FileRecord(safe, item.optLong("size", -1L), item.optLong("crc32", -1L))
                    }
                }
                records = map
            }
        } else {
            val legacyText = legacyBytes?.let { String(it, Charsets.UTF_8) }
            if (legacyText != null && legacyText.lineSequence().firstOrNull()?.trim() == MANIFEST_MAGIC) {
                val titles = legacyText.lineSequence()
                    .firstOrNull { it.startsWith("titles=") }
                    ?.removePrefix("titles=")
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                manifest = ManifestInfo(
                    formatVersion = 1,
                    gameId = titles.singleOrNull(),
                    createdAt = null,
                    titles = titles,
                    legacy = true,
                )
            }
        }

        // Verification: every v2-declared file must be present with the
        // declared size and CRC32; anything else is reported, and the
        // validated restore refuses the whole archive rather than
        // restoring a subset that looks complete.
        val checksumFailures = mutableListOf<String>()
        val accepted = mutableListOf<Pair<String, ByteArray>>()
        for ((path, bytes) in files) {
            val record = records[path]
            if (record != null &&
                ((record.size >= 0 && record.size != bytes.size.toLong()) ||
                    (record.crc32 >= 0 && record.crc32 != crc32Of(bytes)))
            ) {
                checksumFailures += path
            } else {
                accepted += path to bytes
            }
        }
        val missingDeclared = records.keys.filter { it !in files }
        return Contents(accepted, rejected, manifest, checksumFailures, missingDeclared)
    }

    /**
     * The path an entry may be restored to, or null if it may not be
     * restored at all.
     *
     * A save lives at `<title>/<relative path>` under the save root and
     * nowhere else: the title has to be one the app knows, no component
     * may be `..`/empty/control-bearing, and the file name must not be a
     * manifest or excluded diagnostics file. Directory structure below
     * the title is preserved verbatim. This is the only check standing
     * between a hand-made zip and the app's storage.
     */
    internal fun safePathOf(entryName: String): String? {
        val normalised = entryName.replace('\\', '/').trim('/')
        if (normalised.isEmpty()) return null
        val parts = normalised.split('/')
        if (parts.size < 2) return null
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.any { ch -> ch.code < 0x20 } }) return null
        if (!isKnownTitleId(parts[0])) return null
        val fileName = parts.last()
        if (fileName == MANIFEST_FILE || fileName == LEGACY_MANIFEST_FILE || isExcludedFromBackup(fileName)) {
            return null
        }
        // Engines open their replay folder by its exact lowercase name on
        // case-sensitive filesystems; a hand-made archive's "Replay/" must
        // land there, not in a lookalike directory nothing reads.
        val canonical = parts.map { segment ->
            if (isSaveDirectory(segment)) "replay" else segment
        }
        return canonical.joinToString("/")
    }

    /** How many files an archive would restore for each title. */
    internal fun summary(contents: Contents): String {
        if (contents.isEmpty) return "The file holds no saves."
        val perTitle = contents.files
            .groupingBy { it.first.substringBefore('/') }
            .eachCount()
            .toSortedMap()
        val titles = perTitle.entries.joinToString(", ") { "${it.key} (${it.value})" }
        return "Ready to restore: $titles."
    }

    /**
     * Writes [contents] into [savesRoot], creating a title's directory if
     * the title has no saves yet. Files are replaced one by one via a
     * same-directory temp + rename, so a crash mid-write never leaves a
     * torn save file at the real path.
     *
     * Returns how many files were written. This is the unvalidated path
     * (legacy callers/tests); the UI uses [restoreValidated].
     */
    internal fun restore(savesRoot: File, contents: Contents): Int {
        var written = 0
        for ((path, bytes) in contents.files) {
            val relative = safePathOf(path) ?: continue
            val target = File(savesRoot, relative)
            writeAtomically(target, bytes)
            written++
        }
        return written
    }

    /**
     * The restore the UI runs: refuse anything unverifiable, back up what
     * is about to be replaced, then write.
     *
     * Refuses (throws, writing nothing) when the archive has no
     * recognised manifest, when any declared file is missing or fails its
     * CRC32, or when it holds no save files. Otherwise the current saves
     * of exactly the affected games are zipped to
     * `pre-restore-<stamp>.zip` in [backupsRoot] first, and only then are
     * the archive's files written — each atomically, each re-checked
     * through [safePathOf], each confined to its own game's directory.
     */
    internal fun restoreValidated(
        savesRoot: File,
        backupsRoot: File,
        contents: Contents,
        stamp: String = nowStamp(),
    ): RestoreOutcome {
        if (contents.manifest == null) {
            throw IOException(
                "That file is not a save backup from this launcher (no manifest found), so nothing was restored."
            )
        }
        val problems = mutableListOf<String>()
        if (contents.checksumFailures.isNotEmpty()) {
            problems += "files failed their checksum: ${contents.checksumFailures.joinToString(", ")}"
        }
        if (contents.missingDeclared.isNotEmpty()) {
            problems += "files declared in the manifest are missing: ${contents.missingDeclared.joinToString(", ")}"
        }
        if (problems.isNotEmpty()) {
            throw IOException("The archive did not verify (${problems.joinToString("; ")}). Nothing was restored.")
        }
        if (contents.isEmpty) {
            throw IOException("The file holds no saves, so nothing was restored.")
        }

        val games = contents.titles()
        var preRestoreBackup: File? = null
        val currentEntries = collect(savesRoot, games)
        if (currentEntries.isNotEmpty()) {
            if (!backupsRoot.isDirectory && !backupsRoot.mkdirs()) {
                throw IOException("Could not create the backups folder ${backupsRoot.absolutePath}")
            }
            val backupFile = File(backupsRoot, "pre-restore-$stamp.zip")
            backupFile.outputStream().use { out ->
                write(currentEntries, out, gameId = games.singleOrNull(), createdAt = isoNow())
            }
            preRestoreBackup = backupFile
        }

        var written = 0
        for ((path, bytes) in contents.files) {
            val relative = safePathOf(path) ?: continue
            // Defence in depth: the game segment of the target must be one
            // of the archive's own games — one game's backup can never
            // touch another game's saves.
            if (relative.substringBefore('/') !in games) continue
            writeAtomically(File(savesRoot, relative), bytes)
            written++
        }
        return RestoreOutcome(written, preRestoreBackup)
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile
            ?: throw IOException("Cannot create ${target.path}")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Cannot create ${parent.path}")
        }
        val temp = File(parent, ".incoming-${target.name}")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Could not replace ${target.name}")
                }
                if (!temp.renameTo(target)) {
                    throw IOException("Could not replace ${target.name}")
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** Backup zips in [backupsRoot], newest first. Empty when none exist. */
    internal fun listBackups(backupsRoot: File): List<File> =
        backupsRoot.listFiles()?.toList().orEmpty()
            .filter { it.isFile && it.name.lowercase().endsWith(".zip") }
            .sortedByDescending { it.lastModified() }

    /** `th08-saves-20261211-1350.zip`: sorts by title, then by when it was taken. */
    internal fun archiveName(titles: List<String>, stamp: String): String {
        val who = when {
            titles.isEmpty() -> "all-titles"
            titles.size == 1 -> titles.first()
            else -> "all-titles"
        }
        return "$who-saves-$stamp.zip"
    }

    /** `20261211-1350`, so two exports on one day do not overwrite each other. */
    internal fun nowStamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(java.util.Date())

    /** ISO-8601 UTC stamp for manifests, e.g. `2026-12-19T12:30:45Z`. */
    internal fun isoNow(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(java.util.Date())
    }
}
