package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Imports user-owned TH07 1.00b data into private storage; this does not install an engine. */
internal class Th07Importer(resolver: ContentResolver, filesDir: File) {
    private val importer = TransactionalGameImporter(resolver, filesDir, "th07", ::validateInstall)
    data class Result(val filesCopied: Int, val bytesCopied: Long)

    fun importTree(tree: Uri): Result {
        val result = importer.importTree(tree)
        return Result(result.filesCopied, result.bytesCopied)
    }

    private fun validateInstall(root: File) {
        val children = root.listFiles()?.filter { it.isFile }.orEmpty()
        fun requiredFile(name: String): File {
            val selected = Th07ImportRules.matchingName(children.map { it.name }, name)
                ?: throw IOException("TH07 $name was not found uniquely at the selected folder root")
            val file = children.single { it.name == selected }
            if (file.name != name) {
                val canonical = File(root, name)
                if (canonical.exists() || !file.renameTo(canonical)) throw IOException("Cannot normalize required TH07 filename $name")
                return canonical
            }
            return file
        }
        val archive = requiredFile("th07.dat")
        if (!Th07Native.hasSupportedGameVersion(archive.absolutePath)) {
            throw IOException("th07.dat is malformed or is not a supported Touhou 7 1.00b PBG4 archive")
        }
        val bgm = requiredFile("thbgm.dat")
        if (!hasSupportedBgmHeader(bgm)) throw IOException("thbgm.dat has an invalid or unsupported TH07 WAV archive header")
        val font = requiredFile("msgothic.ttc")
        if (!isFontCollection(font)) throw IOException("msgothic.ttc is not a supported TrueType/OpenType font file")
    }

    private fun hasSupportedBgmHeader(file: File): Boolean {
        if (file.length() < 16L) return false
        return try {
            RandomAccessFile(file, "r").use { input ->
                val header = ByteArray(12)
                input.readFully(header)
                Th07ImportRules.hasBgmHeader(header)
            }
        } catch (_: Exception) { false }
    }

    private fun isFontCollection(file: File): Boolean {
        if (file.length() < 12L) return false
        return try {
            RandomAccessFile(file, "r").use { input ->
                val signature = ByteArray(4)
                input.readFully(signature)
                Th07ImportRules.hasFontMagic(signature)
            }
        } catch (_: Exception) { false }
    }
}
