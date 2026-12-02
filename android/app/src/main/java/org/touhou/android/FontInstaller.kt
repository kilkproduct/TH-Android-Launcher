package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * Installs the MS Gothic font a title needs into that title's game directory.
 *
 * The import copies whatever font is sitting in the chosen folder, but Windows
 * keeps `msgothic.ttc` in `C:\Windows\Fonts`, so most people never have it there.
 * This lets them point at the file once, from wherever it is (a copied fonts
 * folder, a download, a USB stick), instead of re-importing a game folder that is
 * already complete.
 *
 * The bytes are checked before they land: a wrong file stored as `msgothic.ttc`
 * is worse than a missing one, because the engine then reports a font error that
 * points at a file that looks correct.
 */
internal class FontInstaller(private val resolver: ContentResolver) {

    sealed class Outcome {
        /** Written into [gameIds]; [notice] says what was done, for the UI. */
        data class Installed(val gameIds: List<String>, val notice: String) : Outcome()

        /** Nothing was written. [reason] is shown as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Copies [fontUri] into every title in [gameIds] that has game data installed.
     *
     * Only titles with game data are touched: dropping a font into an empty
     * directory would leave the launcher claiming a font is installed for a game
     * that is not there. The caller decides which titles that means, because only
     * it knows what is on disk.
     */
    fun install(fontUri: Uri, displayName: String?, gameIds: List<String>, gamesRoot: File): Outcome {
        if (gameIds.isEmpty()) {
            return Outcome.Rejected(
                "No game data is installed yet. Import a game folder first, then install the font."
            )
        }
        // Read a few bytes first: the header decides whether this is a font at all.
        val header = try {
            resolver.openInputStream(fontUri)?.use { stream -> ByteArray(4).also { stream.read(it) } }
        } catch (failure: Exception) {
            null
        } ?: return Outcome.Rejected("That file could not be read. Pick it again from the font picker.")

        val stored = FontInstallRules.storedName(displayName.orEmpty(), header ?: ByteArray(0))
            ?: return Outcome.Rejected(
                "That is not a font file. Pick ${FontInstallRules.FILE_NAME} — on Windows it is in " +
                    "C:\\Windows\\Fonts — or another .ttf/.ttc font."
            )

        val written = mutableListOf<String>()
        for (gameId in gameIds) {
            val target = File(File(gamesRoot, "games"), gameId)
            if (!target.isDirectory) continue
            val destination = File(target, stored)
            val incoming = File(target, ".incoming-$stored")
            try {
                val input = resolver.openInputStream(fontUri)
                    ?: return Outcome.Rejected("That file could not be opened. Pick it again.")
                input.use { source -> incoming.outputStream().use { output -> source.copyTo(output) } }
                if (destination.exists() && !destination.delete()) {
                    incoming.delete()
                    throw IOException("Cannot replace ${destination.name} in $gameId")
                }
                if (!incoming.renameTo(destination)) {
                    incoming.delete()
                    throw IOException("Cannot write ${destination.name} into $gameId")
                }
                written += gameId
            } catch (failure: Exception) {
                incoming.delete()
                return Outcome.Rejected(
                    "Could not install the font for $gameId. " +
                        (failure.message ?: failure.javaClass.simpleName)
                )
            }
        }

        if (written.isEmpty()) {
            return Outcome.Rejected(
                "No game data is installed yet. Import a game folder first, then install the font."
            )
        }
        val where = written.joinToString(" and ") { titleNameFor(it) }
        return Outcome.Installed(written, "Font installed for $where.")
    }

    /** The label the launcher uses, so the notice matches the cards. */
    private fun titleNameFor(gameId: String): String = when (gameId) {
        "th06" -> "TH06"
        "th07" -> "TH07"
        else -> gameId.uppercase()
    }
}
