package org.touhou.android

import java.io.IOException

/** Pure policy helpers kept separate so Android unit tests can exercise import rules. */
internal object Th06ImportRules {
    private val documentedNameSets = listOf(
        listOf("紅魔郷CM.dat", "紅魔郷ED.DAT", "紅魔郷IN.dat", "紅魔郷MD.dat", "紅魔郷ST.dat", "紅魔郷TL.dat"),
        listOf("KOUMAKYO_CM.dat", "KOUMAKYO_ED.dat", "KOUMAKYO_IN.dat", "KOUMAKYO_MD.dat", "KOUMAKYO_ST.dat", "KOUMAKYO_TL.dat")
    )

    fun safeName(name: String): String {
        if (name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\') || name.contains(':') || name.any { it.code < 0x20 }) {
            throw IOException("Unsafe filename in selected folder")
        }
        return name
    }

    fun requiredArchiveSet(names: Collection<String>): List<String>? = documentedNameSets.firstOrNull { expected ->
        expected.all { wanted -> names.any { it == wanted } }
    }

    fun matchingArchiveName(names: Collection<String>, expected: String): String? =
        names.firstOrNull { it == expected }
}
