package org.touhou.android

import java.io.File

/**
 * Validation of an imported or staged TH15 directory (`filesDir/games/th15`).
 */
internal object Th15InstallValidation {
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
                "No TH15 game data is installed yet. Pick the folder containing th15.dat to import."
            )
        }
        val content = Th15ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH15 game archive (th15.dat). Pick the folder containing your Touhou 15 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 15 (v1.00b) archive. Check that you selected " +
                    "th15.dat (THA1) from Touhou 15: Legacy of Lunatic Kingdom."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th15ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th15Native.isAvailable()) {
            return Th15Native.isValidContentArchive(file.absolutePath)
        }
        return Th11InstallValidation.hasValidTha1HeaderJvm(file)
    }

    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th15Native.isAvailable()) {
            return Th15Native.isValidBgmArchive(file.absolutePath)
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
