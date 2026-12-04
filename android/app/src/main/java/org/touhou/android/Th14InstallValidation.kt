package org.touhou.android

import java.io.File

/**
 * Validation of an imported or staged TH14 directory (`filesDir/games/th14`).
 *
 * Uses the native C++17 THA1/ZWAV validator (`libth06_validation.so`) on Android,
 * with the shared pure-JVM THA1/ZWAV header fallback for host unit tests.
 */
internal object Th14InstallValidation {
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
                "No TH14 game data is installed yet. Pick the folder containing th14.dat to import."
            )
        }
        val content = Th14ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH14 game archive (th14.dat). Pick the folder containing your Touhou 14 game files."
            )
        if (!contentValidator(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 14 (v1.00b) archive. Check that you selected " +
                    "th14.dat (THA1) from Touhou 14: Double Dealing Character."
            )
        }

        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th14ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fontValidator(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        if (Th14Native.isAvailable()) {
            return Th14Native.isValidContentArchive(file.absolutePath)
        }
        return Th11InstallValidation.hasValidTha1HeaderJvm(file)
    }

    fun isValidBgmFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 16L) return false
        if (Th14Native.isAvailable()) {
            return Th14Native.isValidBgmArchive(file.absolutePath)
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
