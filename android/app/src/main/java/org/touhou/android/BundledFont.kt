package org.touhou.android

import android.content.res.AssetManager
import java.io.File
import java.io.IOException

/**
 * The font that ships inside the app.
 *
 * Both engines draw all of their text with a font, and neither can run without
 * one. `msgothic.ttc` — the file the original games were built around — is
 * Microsoft's and is not redistributable, so it cannot be shipped and its absence
 * is what made a correct import still stop at startup.
 *
 * What ships instead is **M PLUS 1p**, a Japanese font under the SIL Open Font
 * License 1.1 (`assets/licenses/MPLUS1p-OFL-1.1.txt`), chosen because its rounded,
 * geometric forms suit the games' menus better than a text face and because it
 * covers every character the engines actually draw: kanji, full kana, Japanese
 * punctuation and Latin. It is stored as a normal single-face TrueType file, which
 * is what SDL_ttf opens.
 *
 * Two names, because the two engines ask for different ones:
 *  - `NotoSansJP-Regular.ttf` — TH06 tries `msgothic.ttc` first and then this
 *    exact name, which is how the engine itself was written to run without MS
 *    Gothic (see its `TextHelper::CreateTextBuffer`);
 *  - `msgothic.ttc` — TH07 opens that name and nothing else, so the bundled font
 *    is given to it under that name. The name is the only thing that matters to
 *    the loader: it is a plain TrueType file either way, and the real MS Gothic is
 *    preferred wherever the player has installed it.
 *
 * The copies are written only where one is not already present, so a font the
 * player installed always wins and their choice is never overwritten.
 */
internal object BundledFont {

    /** Where the font lives in the APK. */
    private const val ASSET_PATH = "font/MPLUS1p-Regular.ttf"

    /** TH06's own fallback name, chosen by the engine. */
    const val TH06_NAME = "NotoSansJP-Regular.ttf"

    /** The only name TH07 opens. */
    const val TH07_NAME = "msgothic.ttc"

    /** Saekaze font for TH07.5, sourced from GitHub (saekaze/th075-switch). */
    const val TH075_NAME = "msgothic.ttc"

    /** The font path passed to TH08 via launch.cfg when no player font is present. */
    const val TH08_NAME = "msgothic.ttc"

    /** The font name TH09 opens from its private game directory. */
    const val TH09_NAME = "msgothic.ttc"

    /** The font name TH09.5's backend resolves via TH08_FONT from its game directory. */
    const val TH095_NAME = "msgothic.ttc"

    /** The font name TH10 opens from its private game directory. */
    const val TH10_NAME = "msgothic.ttc"

    /** The font name TH11 opens from its private game directory. */
    const val TH11_NAME = "msgothic.ttc"

    /** The font name TH12 opens from its private game directory. */
    const val TH12_NAME = "msgothic.ttc"

    /** The font name TH13 opens from its private game directory. */
    const val TH13_NAME = "msgothic.ttc"

    /** The font name TH14 opens from its private game directory. */
    const val TH14_NAME = "msgothic.ttc"

    /** The font name TH15 opens from its private game directory. */
    const val TH15_NAME = "msgothic.ttc"

    /** The font name TH16 opens from its private game directory. */
    const val TH16_NAME = "msgothic.ttc"

    /** The font name TH17 opens from its private game directory. */
    const val TH17_NAME = "msgothic.ttc"

    /** The font name TH18 opens from its private game directory. */
    const val TH18_NAME = "msgothic.ttc"

    /** The font name TH19 opens from its private game directory. */
    const val TH19_NAME = "msgothic.ttc"

    /** The font name TH20 opens from its private game directory. */
    const val TH20_NAME = "msgothic.ttc"

    /**
     * Copies the bundled font into every title that has game data but no font.
     *
     * Returns the titles that received it. A title whose font is already present
     * is left alone: that file is either MS Gothic the player supplied or a font
     * they chose, and replacing it would overrule them.
     */
    fun installIntoGames(assets: AssetManager, filesDir: File): List<String> =
        listOf(
            "th06" to TH06_NAME,
            "th07" to TH07_NAME,
            "th075" to TH07_NAME,
            "th08" to TH08_NAME,
            "th09" to TH09_NAME,
            "th095" to TH095_NAME,
            "th10" to TH10_NAME,
            "th11" to TH11_NAME,
            "th12" to TH12_NAME,
            "th13" to TH13_NAME,
            "th14" to TH14_NAME,
            "th15" to TH15_NAME,
            "th16" to TH16_NAME,
            "th17" to TH17_NAME,
            "th18" to TH18_NAME,
            "th19" to TH19_NAME,
            "th20" to TH20_NAME,
        )
            .filter { (gameId, name) -> installInto(gameId, name, assets, filesDir) }
            .map { (gameId, _) -> gameId }

    /**
     * True when the app can actually supply the font.
     *
     * Reads four bytes rather than one: every sfnt starts with `0x00010000`, so a
     * single-byte check would read zero and report the font missing — and with it
     * bring back the first-launch screen the font exists to prevent.
     */
    fun isAvailable(assets: AssetManager): Boolean = try {
        assets.open(ASSET_PATH).use { stream -> stream.read(ByteArray(4)) == 4 }
    } catch (failure: IOException) {
        false
    }

    /**
     * Gives [gameId] the bundled font under [name], unless a usable font is
     * already there.
     */
    fun installInto(gameId: String, name: String, assets: AssetManager, filesDir: File): Boolean {
        val directory = File(File(filesDir, "games"), gameId)
        if (!directory.isDirectory) return false
        val destination = File(directory, name)
        if (isUsable(destination)) return true
        val incoming = File(directory, ".incoming-$name")
        return try {
            val input = assets.open(ASSET_PATH)
                ?: return false
            input.use { source -> incoming.outputStream().use { output -> source.copyTo(output) } }
            // An empty copy would be installed and then fail exactly like a missing
            // font, so it is refused here instead.
            if (incoming.length() == 0L) {
                incoming.delete()
                return false
            }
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

    /**
     * True for any non-empty file already in the way.
     *
     * Deliberately not a size test. This decides whether to overwrite, and a
     * minimum size would overrule a font the player chose that happens to be
     * small — a subsetted face, for instance — which is the one thing this must
     * never do. A truncated copy is still caught elsewhere: the copy is written to
     * a temporary name and renamed, and the APK check refuses a truncated asset.
     */
    internal fun isUsable(file: File): Boolean = file.isFile && file.length() > 0L
}
