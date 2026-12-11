package org.touhou.android

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Saves, replays and scores as one file the player owns.
 *
 * A Touhou game keeps its progress inside its own install directory -- `scoreth08.dat`
 * for the high scores, `th08.cfg` for the profile, the `.rpy` files in `replay` for the replays that
 * were saved, and one of those sets per title. None of it is in an Android-backed save
 * slot, so a reinstall, a new phone or a factory reset used to mean losing all of it
 * with nothing in the app that could have copied it out.
 *
 * The archive is a plain zip with a `manifest.txt` at the root, so it can also be
 * opened and edited on a PC:
 *
 * ```
 * touhou-launcher-saves=1
 * titles=th06,th08
 * files=14
 * ```
 *
 * followed by one entry per file under `thXX/`, mirroring the install directory
 * (`th08/scoreth08.dat`, `th08/replay/th8_01.rpy`). The same layout as the game's own
 * directory is deliberate: a save file is only meaningful to the title that wrote it,
 * and the title is part of the path.
 *
 * No Android type appears here, so the rules -- what counts as a save, which paths an
 * archive may write to -- are tested on the JVM rather than on a phone.
 */
internal object SaveArchive {

    /**
     * Directory under the app's files directory that holds every title's saves.
     *
     * The games write through `<files>/saves/thXX` (see each title's `SAVE_RELATIVE_DIR`),
     * while `<files>/games/thXX` is the imported install and holds no progress at all.
     * Keeping the two apart here is what stops export and restore from looking in the
     * wrong one -- which they did: an export collected `games/`, found nothing, and
     * reported that there was nothing to export.
     */
    internal const val SAVES_DIRECTORY = "saves"

    /** The root [collect] and [restore] expect, for an app files directory. */
    internal fun savesRoot(filesDir: File): File = File(filesDir, SAVES_DIRECTORY)

    /** First line of the manifest: a file we made, with a layout we can read. */
    internal const val MANIFEST_MAGIC = "touhou-launcher-saves=1"

    internal const val MANIFEST_FILE = "manifest.txt"

    /** One file to put in the archive: [path] inside the zip, [file] on disk. */
    internal class Entry(val path: String, val file: File)

    /** What an archive holds, and what was skipped while reading it. */
    internal class Contents(
        val files: List<Pair<String, ByteArray>>,
        /** Entries refused because they pointed outside a title's directory. */
        val rejected: List<String>,
    ) {
        val isEmpty: Boolean get() = files.isEmpty()
    }

    /**
     * True for a file that is progress rather than game data.
     *
     * Scores, the profile and replays. Deliberately not `th*.dat`: that is the game
     * archive, which is hundreds of megabytes, cannot be redistributed, and would make
     * the archive useless for the one thing it is for.
     */
    internal fun isSaveFile(name: String): Boolean {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".rpy") -> true
            lower.endsWith(".cfg") -> true
            lower.startsWith("score") && lower.endsWith(".dat") -> true
            // TH09 and TH10 keep their progress beside the game as these two.
            lower == "th09.dat.bak" -> false
            else -> false
        }
    }

    /**
     * True for a title id this app installs.
     *
     * Spelled out rather than taken from the title catalogue, because this file runs on
     * the JVM in tests and must not need the launcher's UI to answer a question about a
     * directory name. It is the same set the registry installs: TH06 to TH20, plus 07.5.
     */
    internal fun isKnownTitleId(id: String): Boolean =
        Regex("^th(0[6-9]|1[0-9]|20|075)$").matches(id)

    /** True for a directory whose files are progress: the replay folder. */
    internal fun isSaveDirectory(name: String): Boolean = name.equals("replay", ignoreCase = true)

    /**
     * Every save file under [savesRoot] (the directory holding `thXX/`), as archive
     * entries keyed `thXX/...`. [savesRoot] is `SaveArchive.savesRoot(filesDir)`, never
     * the game-data directory: a title's progress is only ever written under `saves/`.
     *
     * [gameIds] narrows it to the titles asked for; an empty list means all of them.
     * A title with no directory, or nothing in it, contributes nothing.
     */
    internal fun collect(savesRoot: File, gameIds: List<String> = emptyList()): List<Entry> {
        val wanted = if (gameIds.isEmpty()) {
            savesRoot.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted() ?: emptyList()
        } else {
            gameIds
        }
        val entries = mutableListOf<Entry>()
        for (gameId in wanted) {
            val directory = File(savesRoot, gameId)
            if (!directory.isDirectory) continue
            directory.listFiles()?.sortedBy { it.name }?.forEach { child ->
                when {
                    child.isFile && isSaveFile(child.name) ->
                        entries += Entry("$gameId/${child.name}", child)
                    child.isDirectory && isSaveDirectory(child.name) -> {
                        child.listFiles()?.sortedBy { it.name }?.forEach { replay ->
                            if (replay.isFile && isSaveFile(replay.name)) {
                                entries += Entry("$gameId/${child.name}/${replay.name}", replay)
                            }
                        }
                    }
                }
            }
        }
        return entries
    }

    /** The titles an entry list touches, in archive order. */
    internal fun titlesOf(entries: List<Entry>): List<String> =
        entries.map { it.path.substringBefore('/') }.distinct().sorted()

    /** Writes [entries] and a manifest to [out]. [out] is closed. */
    internal fun write(entries: List<Entry>, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            val manifest = buildString {
                appendLine(MANIFEST_MAGIC)
                appendLine("titles=" + titlesOf(entries).joinToString(","))
                appendLine("files=${entries.size}")
            }
            zip.putNextEntry(ZipEntry(MANIFEST_FILE))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry.path))
                entry.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Reads an archive.
     *
     * Nothing is written here: the bytes come back first, so a player can be shown what
     * a file holds before it replaces anything. Paths are checked against
     * [safePathOf], which is what stops an archive made elsewhere from writing
     * `../../shared_prefs/...`.
     */
    internal fun read(input: InputStream): Contents {
        val files = mutableListOf<Pair<String, ByteArray>>()
        val rejected = mutableListOf<String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name == MANIFEST_FILE) continue
                val bytes = zip.readBytes()
                val safe = safePathOf(entry.name)
                if (safe == null) {
                    rejected += entry.name
                } else {
                    files += safe to bytes
                }
            }
        }
        return Contents(files, rejected)
    }

    /**
     * The path an entry may be restored to, or null if it may not be restored at all.
     *
     * A save lives at `<title>/<name>` or `<title>/replay/<name>` under the save root
     * ([savesRoot]) and nowhere else: the title has to be one the app knows, the name has to be a save
     * file, and no component may be `..` or empty. This is the only check standing
     * between a hand-made zip and the app's private storage.
     */
    internal fun safePathOf(entryName: String): String? {
        val normalised = entryName.replace('\\', '/').trim('/')
        val parts = normalised.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        val fileName = parts.last()
        if (!isSaveFile(fileName)) return null
        return when (parts.size) {
            2 -> {
                val title = parts[0]
                if (!isKnownTitleId(title)) return null
                "$title/$fileName"
            }
            3 -> {
                val title = parts[0]
                if (!isKnownTitleId(title)) return null
                if (!isSaveDirectory(parts[1])) return null
                "$title/${parts[1].lowercase()}/$fileName"
            }
            else -> null
        }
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
     * Writes [contents] into [savesRoot], creating a title's directory if the title has
     * no saves yet, so the engine finds the progress where it reads it.
     *
     * Returns how many files were written. Files are replaced one by one; a failure
     * halfway leaves the earlier files in place, which is the safe direction -- the
     * archive is the copy that still exists.
     */
    internal fun restore(savesRoot: File, contents: Contents): Int {
        var written = 0
        for ((path, bytes) in contents.files) {
            val relative = safePathOf(path) ?: continue
            val target = File(savesRoot, relative)
            val parent = target.parentFile ?: continue
            if (!parent.isDirectory && !parent.mkdirs()) {
                throw IOException("Cannot create ${parent.path}")
            }
            target.writeBytes(bytes)
            written++
        }
        return written
    }

    /** `th08-saves-20261211-1350.zip`: sorts by title, then by when it was taken. */
    internal fun archiveName(titles: List<String>, stamp: String): String {
        val who = when {
            titles.isEmpty() -> "all-titles"
            titles.size == 1 -> titles.first()
            else -> "all-titles"
        }
        return "$who-saves-$stamp.zip"
    }
}
