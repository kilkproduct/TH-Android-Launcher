package org.touhou.android

/**
 * What counts as a usable MS Gothic font, and where it goes.
 *
 * TH06 and TH07 both draw their text with `msgothic.ttc`, and both open it by
 * that exact file name from the game's own directory. Windows keeps the font in
 * `C:\Windows\Fonts`, so it is not part of a game install and people do not have
 * it next to the archives — but they usually do have it on the machine they
 * copied the game from, and Android can open any file they can reach.
 *
 * Kept free of Android types so the acceptance rules can be tested on the JVM:
 * sending a ZIP or a renamed text file to the engine only produces an unreadable
 * "font could not be loaded" at launch, so the type is checked before the copy.
 */
internal object FontInstallRules {

    /** The file name both engines open. Fixed, because they ask for it by name. */
    const val FILE_NAME = "msgothic.ttc"

    /**
     * True when these bytes begin like a font a font library will open.
     *
     * A `.ttc` is a collection whose header is `ttcf` followed by a version. The
     * engine also accepts a plain sfnt (`0x00010000`, `OTTO`, `true`, `typ1`), and
     * SDL_ttf/FreeType accept all of them, so a single-font file is not rejected
     * just because it is not a collection.
     */
    fun looksLikeFont(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val tag = String(header, 0, 4, Charsets.ISO_8859_1)
        return when (tag) {
            "ttcf" -> true
            "OTTO" -> true
            "true", "typ1" -> true
            // 0x00010000 and its 2.0 variant, as raw bytes.
            else -> header[0] == 0.toByte() && header[1] == 1.toByte() &&
                header[2] == 0.toByte() && header[3] == 0.toByte()
        }
    }

    /**
     * Every name a title can draw its text with, most authoritative first.
     *
     * The engines disagree about the name they fall back to, so "does this title
     * have a font" cannot be answered by looking for one name: TH06 opens
     * `msgothic.ttc` and then its own fallback, which is where the bundled font is
     * given to it. Checking only [FILE_NAME] reports TH06 as fontless while it is
     * happily drawing text, which would keep offering an install that is not needed.
     */
    fun namesFor(gameId: String): List<String> = when (gameId) {
        "th06" -> listOf(FILE_NAME, "NotoSansJP-Regular.ttf")
        else -> listOf(FILE_NAME)
    }

    /**
     * The name to store a chosen file under, or null when it is not a font.
     *
     * The name is always [FILE_NAME]: the engine opens that exact name, so a file
     * picked as `msgothic (1).ttc` or `MSGOTHIC.TTC` must be stored under the
     * canonical spelling or it will not be found.
     */
    fun storedName(chosenName: String, header: ByteArray): String? {
        if (chosenName.isBlank()) return null
        // A collection must be a collection; a single-face file is accepted too,
        // but the extension is not evidence either way, so only the header is
        // trusted.
        return if (looksLikeFont(header)) FILE_NAME else null
    }
}
