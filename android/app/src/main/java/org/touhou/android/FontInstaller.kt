package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * Where the app keeps the one font its engines draw with.
 *
 * TH06 and TH07 both open a font by the name `msgothic.ttc` from their own game
 * directory, and Windows keeps that file in `C:\Windows\Fonts` rather than beside
 * the game. So the font is not part of a game install and the folder import
 * usually cannot supply it.
 *
 * The app therefore keeps its own copy at `files/font/msgothic.ttc`, installable
 * before any game is imported — which matters, because the first screen of the
 * app checks for the font before the player has chosen a folder. A title that has
 * game data is then given the file, so the engine finds it where it looks.
 *
 * Keeping the canonical copy separate from the per-title copies is deliberate:
 * re-importing a game folder replaces that title's directory, and a font installed
 * beforehand would otherwise be lost with no way to know it had been there.
 */
internal object FontStore {
    /** The name both engines open, and the only name the store uses. */
    const val FILE_NAME = FontInstallRules.FILE_NAME

    private fun directory(filesDir: File): File = File(filesDir, "font")

    /** The app's copy of the font. */
    fun canonical(filesDir: File): File = File(directory(filesDir), FILE_NAME)

    /** True when the app holds a usable copy: present and not empty. */
    fun isInstalled(filesDir: File): Boolean {
        val font = canonical(filesDir)
        return font.isFile && font.length() > 0L
    }

    /**
     * Gives the app's copy to [gameId], when that title has a game directory.
     *
     * Written under both names the engines open, because they disagree: TH07 opens
     * only `msgothic.ttc`, while TH06 tries that and then its fallback name, so a
     * font stored only as `msgothic.ttc` would never be drawn by TH06 unless the
     * real MS Gothic happened to be there too.
     *
     * Returns true when the title now has the font. A title without game data has
     * nowhere to put it; the copy is not created early, because an empty game
     * directory would then look like an installed game.
     */
    fun installInto(gameId: String, filesDir: File): Boolean {
        // One list, shared with the check that decides whether a title already has
        // a font, so the two cannot drift apart.
        val results = FontInstallRules.namesFor(gameId)
            .map { name -> copyCanonicalInto(gameId, name, filesDir) }
        return results.isNotEmpty() && results.all { it }
    }

    /**
     * Gives the app's copy to [gameId] under a chosen [name].
     *
     * Used when the player installs a font of their own: the engine opens a
     * specific name, and for TH06 that name is the fallback one, so the file has to
     * land under it rather than only under the canonical spelling.
     */
    fun copyCanonicalInto(gameId: String, name: String, filesDir: File): Boolean {
        val source = canonical(filesDir)
        if (!source.isFile || source.length() == 0L) return false
        val target = File(File(filesDir, "games"), gameId)
        if (!target.isDirectory) return false
        val destination = File(target, name)
        // Already the same bytes: nothing to do. This runs on resume for every
        // installed title, so a 1.7 MB rewrite each time would be felt.
        if (destination.isFile && destination.length() == source.length()) return true
        val incoming = File(target, ".incoming-$name")
        return try {
            source.inputStream().use { input -> incoming.outputStream().use { output -> input.copyTo(output) } }
            if (destination.exists() && !destination.delete()) {
                incoming.delete()
                return false
            }
            if (!incoming.renameTo(destination)) {
                incoming.delete()
                return false
            }
            true
        } catch (failure: IOException) {
            incoming.delete()
            false
        }
    }

    /** Gives the app's copy to every title that has game data. */
    fun installIntoAll(filesDir: File): List<String> =
        listOf("th06", "th07", "th075", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th18", "th19", "th20").filter { installInto(it, filesDir) }
}

/**
 * Brings a font the player picked into the app, and into any installed game.
 *
 * The bytes are checked before they land: a wrong file stored as `msgothic.ttc`
 * is worse than a missing one, because the engine then reports a font error that
 * points at a file that looks correct.
 */
internal class FontInstaller(private val resolver: ContentResolver) {

    sealed class Outcome {
        /**
         * [gameIds] are the titles that also received the file, which may be none
         * when no game is installed yet — the app-level copy is still what makes
         * Play work later, so that is not a failure.
         */
        data class Installed(val gameIds: List<String>, val notice: String) : Outcome()

        /** Nothing was written. [reason] is shown as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Copies [fontUri] into the app's font store, then into [gameIds].
     *
     * The store is written first and on its own, so the font is still installed
     * when the player imports a game afterwards; each title gets a copy so the
     * engine finds the file in the directory it opens from.
     */
    fun install(fontUri: Uri, displayName: String?, gameIds: List<String>, filesDir: File): Outcome {
        // Read a few bytes first: the header decides whether this is a font at all.
        val header = try {
            resolver.openInputStream(fontUri)?.use { stream -> ByteArray(4).also { stream.read(it) } }
        } catch (failure: Exception) {
            null
        } ?: return Outcome.Rejected("That file could not be read. Pick it again from the font picker.")

        val stored = FontInstallRules.storedName(displayName.orEmpty(), header)
            ?: return Outcome.Rejected(
                "That is not a font file. Pick ${FontInstallRules.FILE_NAME} — on Windows it is in " +
                    "C:\\Windows\\Fonts — or another .ttf/.ttc font."
            )

        val folder = FontStore.canonical(filesDir).parentFile
            ?: return Outcome.Rejected("The app's font directory is unavailable.")
        if (!folder.isDirectory && !folder.mkdirs()) {
            return Outcome.Rejected("The app's font directory could not be created.")
        }
        val destination = File(folder, stored)
        val incoming = File(folder, ".incoming-$stored")
        try {
            val input = resolver.openInputStream(fontUri)
                ?: return Outcome.Rejected("That file could not be opened. Pick it again.")
            input.use { source -> incoming.outputStream().use { output -> source.copyTo(output) } }
            // A file that opens as a font can still be truncated; an empty copy
            // would be installed and then fail exactly like a missing one.
            if (incoming.length() == 0L) {
                incoming.delete()
                return Outcome.Rejected("That file is empty. Pick the font again.")
            }
            if (destination.exists() && !destination.delete()) {
                incoming.delete()
                throw IOException("Cannot replace ${destination.name}")
            }
            if (!incoming.renameTo(destination)) {
                incoming.delete()
                throw IOException("Cannot write ${destination.name}")
            }
        } catch (failure: Exception) {
            incoming.delete()
            return Outcome.Rejected(
                "Could not install the font. " + (failure.message ?: failure.javaClass.simpleName)
            )
        }

        // installInto already writes every name the title opens, so there is
        // nothing to add afterwards — a second copy would only rewrite the file.
        val written = gameIds.filter { gameId -> FontStore.installInto(gameId, filesDir) }
        return Outcome.Installed(written, noticeFor(written))
    }

    /** Wording that says what the font will be used for, and by what. */
    private fun noticeFor(gameIds: List<String>): String {
        if (gameIds.isEmpty()) {
            return "${FontStore.FILE_NAME} installed. It will be given to each game when you import it."
        }
        val where = gameIds.joinToString(" and ") { titleNameFor(it) }
        return "${FontStore.FILE_NAME} installed for $where."
    }

    /** The label the launcher uses, so the notice matches the cards. */
    private fun titleNameFor(gameId: String): String = when (gameId) {
        "th06" -> "TH06"
        "th07" -> "TH07"
        "th08" -> "TH08"
        "th09" -> "TH09"
        "th10" -> "TH10"
        else -> gameId.uppercase()
    }
}
