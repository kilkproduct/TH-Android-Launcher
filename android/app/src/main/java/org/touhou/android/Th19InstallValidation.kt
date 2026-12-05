package org.touhou.android

import java.io.File

/**
 * Validation of an imported or staged TH19 directory (`filesDir/games/th19`).
 */
internal object Th19InstallValidation {
    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(
        directory: File,
        contentValidator: (File) -> Boolean = ::isValidContentFile,
        fontValidator: (File) -> Boolean = ::isValidFontFile
    ): Outcome {
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH19 game data is installed yet. Pick the folder containing th19.dat to import."
            )
        }
        val content = Th19ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH19 game archive (th19.dat). Pick the folder containing your Touhou 19 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 19 archive. Check that you selected " +
                    "th19.dat (THA1) from Touhou 19: Unfinished Dream of All Living Ghost."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th19ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th19Native.isAvailable()) {
            return Th19Native.isValidContentArchive(file.absolutePath)
        }
        return Th11InstallValidation.hasValidTha1HeaderJvm(file)
    }

    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th19Native.isAvailable()) {
            return Th19Native.isValidBgmArchive(file.absolutePath)
        }
        return Th11InstallValidation.hasValidBgmHeaderJvm(file)
    }

    fun isValidFontFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        return try {
            file.inputStream().use { input ->
                input.read(header) == 4 && FontInstallRules.looksLikeFont(header)
            }
        } catch (_: Exception) {
            false
        }
    }
}
