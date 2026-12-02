package org.touhou.android

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object Th07ImportRules {
    /**
     * The game archive. This alone is what "the game" is, so it is the first
     * thing the user picks.
     */
    val gameFile = "th07.dat"

    /** Background music archive. Optional: the engine runs silently without it. */
    val musicFile = "thbgm.dat"

    /**
     * The track table that goes with [musicFile], and the counterpart of TH06's
     * `.pos` files: it holds each track's title and offsets inside the archive.
     *
     * The engine opens `bgm/thbgm.fmt` during startup, and used to refuse to start
     * when it could not — `Supervisor::AddedCallback` returned ZUN_ERROR on it.
     * That is patched now: with no table the engine runs silently and says so in the
     * report. Keeping the table in `requiredFiles` would still refuse every install
     * that has no music at all, which is most of them, so it stays optional; the
     * import treats the two as a pair, and installs the archive only alongside its
     * table, because on its own the archive cannot be played.
     */
    val musicTableFile = "thbgm.fmt"

    /** True when a name is the music table, wherever the folder keeps it. */
    fun isMusicTableFile(name: String): Boolean = name.equals(musicTableFile, ignoreCase = true)

    /**
     * Font the engine opens for its menu text.
     *
     * The engine has no fallback name, so it looks for exactly this. It is still
     * not a requirement of the *folder*: the app ships its own font and writes it
     * under this name before the engine starts, so a folder without one imports
     * and plays. Only a copy the player supplies — real MS Gothic — is preferred
     * over the bundled face.
     */
    val fontFile = "msgothic.ttc"

    /**
     * What the engine needs from the folder it is imported from, each present and
     * non-empty.
     *
     * Music is deliberately absent: the picker asks for it separately and the
     * engine runs silently without it, so it must never block Play. The font is
     * deliberately absent too, for the same reason — the app can always supply
     * one, so demanding it from the player would refuse a folder that works.
     */
    val requiredFiles: List<String> = listOf(gameFile)

    fun matchingName(names: List<String>, expected: String): String? {
        val matches = names.filter { it.equals(expected, ignoreCase = true) }
        return matches.singleOrNull()
    }

    /**
     * Returns the required file names resolved to their actual on-disk casing,
     * or null when any required file is missing, ambiguous, or zero bytes.
     * A zero-byte file passes a presence check but always fails at engine
     * launch, so it must not be treated as an installed title.
     */
    fun satisfiedRequiredFiles(names: Collection<String>, sizeOf: (String) -> Long?): List<String>? {
        val list = names.toList()
        val resolved = requiredFiles.map { required -> matchingName(list, required) ?: return null }
        val sizes = resolved.map { actual -> sizeOf(actual) ?: return null }
        if (sizes.any { it <= 0L }) return null
        return resolved
    }

    fun launchDataPresent(names: Collection<String>, sizeOf: (String) -> Long?): Boolean =
        satisfiedRequiredFiles(names, sizeOf) != null

    fun hasBgmHeader(header: ByteArray): Boolean {
        if (header.size < 12) return false
        val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        return fields.int == 0x5641575a && fields.int == 1 && fields.int == 0x700
    }

    /** True when a file name is the BGM archive. */
    fun isMusicFile(name: String): Boolean = name.equals(musicFile, ignoreCase = true)

    /** True when a file name is either half of the music: archive or table. */
    fun isMusicAsset(name: String): Boolean = isMusicFile(name) || isMusicTableFile(name)

    /** True when a file name is the font the engine loads. */
    fun isFontFile(name: String): Boolean = name.equals(fontFile, ignoreCase = true)

    fun hasFontMagic(signature: ByteArray): Boolean {
        if (signature.size < 4) return false
        val tag = signature.copyOfRange(0, 4).toString(Charsets.US_ASCII)
        return tag == "ttcf" || tag == "OTTO" || tag == "true" ||
            signature[0] == 0.toByte() && signature[1] == 1.toByte() &&
            signature[2] == 0.toByte() && signature[3] == 0.toByte()
    }
}
