package org.touhou.android

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object Th07ImportRules {
    /** Files the engine needs at launch; each must be present and non-empty. */
    val requiredFiles: List<String> = listOf("th07.dat", "thbgm.dat", "msgothic.ttc")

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

    fun hasFontMagic(signature: ByteArray): Boolean {
        if (signature.size < 4) return false
        val tag = signature.copyOfRange(0, 4).toString(Charsets.US_ASCII)
        return tag == "ttcf" || tag == "OTTO" || tag == "true" ||
            signature[0] == 0.toByte() && signature[1] == 1.toByte() &&
            signature[2] == 0.toByte() && signature[3] == 0.toByte()
    }
}
