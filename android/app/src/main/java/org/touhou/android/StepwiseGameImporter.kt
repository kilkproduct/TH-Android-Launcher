package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Copies user-owned game files in, one selection at a time.
 *
 * Players used to have to select a folder containing everything, which made
 * import picky about what counted as a valid folder. Now the launcher asks for
 * the archives that identify the game and then for the music separately, because
 * the music archive usually sits beside the executable rather than among the
 * archives and is large enough to deserve its own step.
 *
 * Each file is written to a temporary name and renamed into place, so a
 * cancelled or failing step cannot leave a half-written archive behind that a
 * later launch would read as a corrupt install.
 *
 * This class only does I/O; *which* steps exist and what counts as launchable is
 * [ImportSteps], which is pure and unit-tested on the JVM.
 */
internal class StepwiseGameImporter(
    private val resolver: ContentResolver,
    private val filesDir: File
) {

    sealed class Outcome {
        /**
         * Files were installed; [names] are their on-disk names. [remaining] is
         * null when the title can now start, and otherwise says what is still
         * missing. A partial install is kept — deleting what the player already
         * found would mean re-selecting it on the next step.
         */
        data class Installed(
            val bytes: Long,
            val names: List<String>,
            val remaining: String? = null
        ) : Outcome()

        /** Nothing was kept. [reason] is shown to the player as-is. */
        data class Rejected(val reason: String) : Outcome()
    }

    /**
     * Copies the selected documents in. Any subset is accepted: asking for all of
     * TH06's archives in one selection is exactly the friction this replaces. A
     * file whose slot is already filled is refused by name rather than
     * overwriting, so a swap cannot silently mix two installs.
     */
    fun import(gameId: String, documentUris: List<Uri>): Outcome {
        if (documentUris.isEmpty()) return Outcome.Rejected("No file was selected.")
        require(gameId == "th06" || gameId == "th07") { "Unsupported title $gameId" }
        val target = gameDirectory(gameId)
        if (!target.exists() && !target.mkdirs()) throw IOException("Cannot create the private game directory")

        val kept = ArrayList<File>()
        var bytes = 0L
        try {
            val occupied = installedNames(gameId).toMutableSet()
            for (uri in documentUris) {
                val name = Th06ImportRules.safeName(displayName(uri))
                val slot = ImportSteps.slotFor(gameId, name)
                    ?: return reject(kept, wrongFileMessage(gameId, name))
                val clash = occupied.firstOrNull { existing -> existing != name && ImportSteps.slotFor(gameId, existing) == slot }
                if (clash != null) {
                    return reject(
                        kept,
                        "$name cannot be added because $clash already fills that slot. " +
                            "Keeping both would make the install ambiguous."
                    )
                }
                val incoming = File(target, ".incoming-$name")
                bytes += copyTo(uri, incoming)
                val destination = File(target, name)
                if (destination.exists() && !destination.delete()) throw IOException("Cannot replace $name")
                if (!incoming.renameTo(destination)) throw IOException("Cannot install $name")
                kept.add(destination)
                occupied.add(name)
            }
        } catch (failure: Exception) {
            kept.forEach { it.delete() }
            throw failure
        }

        val remaining = ImportSteps.launchProblem(gameId, installedNames(gameId))
        return Outcome.Installed(bytes, kept.map { it.name }, remaining)
    }

    fun stepsFor(gameId: String): List<ImportSteps.Step> = ImportSteps.pending(gameId, installedNames(gameId))

    fun installedNames(gameId: String): List<String> =
        gameDirectory(gameId)
            .listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.map { it.name }
            .orEmpty()

    private fun gameDirectory(gameId: String) = File(File(filesDir, "games"), gameId)

    /**
     * Refuses the whole selection and removes anything this selection already
     * copied. All-or-nothing keeps a partially applied selection from looking
     * like a completed step; the message says so, because files that were in the
     * picker and are now gone would otherwise be a surprise.
     */
    private fun reject(staged: List<File>, reason: String): Outcome {
        staged.forEach { it.delete() }
        return Outcome.Rejected("$reason Nothing from this selection was kept.")
    }

    private fun wrongFileMessage(gameId: String, name: String): String = when (gameId) {
        "th06" -> "\"$name\" is not something Embodiment of Scarlet Devil uses. Select the CM, ED, IN, MD, " +
            "ST or TL archive, or thbgm.dat."
        else -> "\"$name\" is not something Perfect Cherry Blossom uses. Select th07.dat, " +
            "${Th07ImportRules.fontFile}, or ${Th07ImportRules.musicFile}. " +
            "Music is optional and can be added later."
    }

    private fun displayName(uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
            ?: throw IOException("The selected file has no name. Try a different file.")
    }

    private fun copyTo(uri: Uri, output: File): Long {
        val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open the selected file")
        var total = 0L
        input.use { stream ->
            FileOutputStream(output).use { destination ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Import cancelled")
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    destination.write(buffer, 0, read)
                }
                destination.fd.sync()
            }
        }
        return total
    }
}
