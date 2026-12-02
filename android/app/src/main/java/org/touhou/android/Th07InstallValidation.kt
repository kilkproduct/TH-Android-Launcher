package org.touhou.android

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Pre-install checks for a TH07 data folder.
 *
 * These checks deliberately mirror what the pinned engine requires to *start*,
 * not a full re-implementation of its archive parser. An earlier version walked
 * every PBG4 entry and validated each compressed payload, which rejected
 * legitimate installs (and cost several seconds over a ~200 MB archive). The
 * engine's own loader is the authority on entry-level integrity; it reports its
 * own failure if a payload is bad.
 */
internal object Th07InstallValidation {

    sealed class Outcome {
        /** All required files are present and structurally plausible. */
        object Ready : Outcome()

        /** Validation failed; [reason] is shown to the user and names the fix. */
        data class Rejected(val reason: String) : Outcome()
    }

    private const val PBG4_MAGIC = "PBG4"

    fun inspect(root: File): Outcome {
        val files = root.listFiles()?.filter { it.isFile }.orEmpty()
        if (files.isEmpty()) {
            return Outcome.Rejected("The selected folder is empty. Choose the folder that contains your TH07 1.00b files.")
        }
        val names = files.map { it.name }
        val resolved = HashMap<String, File>()
        // Same list the readiness gate uses, so install and launch agree.
        for (required in Th07ImportRules.requiredFiles) {
            val match = Th07ImportRules.matchingName(names, required)
                ?: return Outcome.Rejected(
                    "TH07 1.00b needs $required in the folder you select. " +
                        "Choose the game's own folder, not a subfolder such as thbgm or a save-data folder."
                )
            val file = files.first { it.name == match }
            if (file.length() <= 0L) {
                return Outcome.Rejected("$match is empty (0 bytes). Copy your TH07 1.00b files again and retry.")
            }
            resolved[required] = file
        }

        if (!hasPbg4Header(resolved.getValue("th07.dat"))) {
            return Outcome.Rejected(
                "th07.dat is not a TH07 1.00b data archive. Check that you selected the original game folder " +
                    "and not a demo, translation patch, or another Touhou game's folder."
            )
        }
        // thbgm.dat is imported as its own optional step, so a malformed or
        // absent music archive must not reject the install; the engine runs
        // silently without it.
        //
        // The font is checked only when the folder actually has one. Its absence
        // is not a reason to reject: the app ships a font and writes it where the
        // engine looks, so a folder without MS Gothic still imports and plays. A
        // file that *is* there but is not a font is still refused, because the
        // engine would open it and fail to render rather than fall back.
        val fontName = Th07ImportRules.matchingName(names, Th07ImportRules.fontFile)
        if (fontName != null && !hasFontMagic(files.first { it.name == fontName })) {
            return Outcome.Rejected(
                "${Th07ImportRules.fontFile} is not a valid font file. Delete it from the folder, or replace it with the real one; do not rename another font to that name."
            )
        }
        return Outcome.Ready
    }

    /** Converts an outcome into the exception the transactional importer expects. */
    fun requireReady(root: File) {
        when (val outcome = inspect(root)) {
            is Outcome.Ready -> Unit
            is Outcome.Rejected -> throw IOException(outcome.reason)
        }
    }

    private fun readHeader(file: File, count: Int): ByteArray? =
        try {
            RandomAccessFile(file, "r").use { input ->
                val header = ByteArray(count)
                input.readFully(header)
                header
            }
        } catch (_: IOException) {
            null
        }

    /**
     * Reads only the fixed 16-byte PBG4 header. Entry-level decoding is left to
     * the engine, which streams the table itself.
     */
    private fun hasPbg4Header(file: File): Boolean {
        val header = readHeader(file, 16) ?: return false
        if (String(header, 0, 4, Charsets.US_ASCII) != PBG4_MAGIC) return false
        val entryCount = le32(header, 4)
        val tableOffset = le32(header, 8)
        val fileLength = file.length()
        return entryCount in 1..100_000L && tableOffset in 16L until fileLength
    }


    private fun hasFontMagic(file: File): Boolean {
        val signature = readHeader(file, 4) ?: return false
        return Th07ImportRules.hasFontMagic(signature)
    }

    private fun le32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
}
