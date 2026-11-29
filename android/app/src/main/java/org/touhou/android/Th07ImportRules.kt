package org.touhou.android

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object Th07ImportRules {
    fun matchingName(names: List<String>, expected: String): String? {
        val matches = names.filter { it.equals(expected, ignoreCase = true) }
        return matches.singleOrNull()
    }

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
