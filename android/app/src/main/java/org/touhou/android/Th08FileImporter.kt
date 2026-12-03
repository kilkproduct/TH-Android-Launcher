package org.touhou.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/**
 * Imports individually selected TH08 files through Android Storage Access
 * Framework (`OpenMultipleDocuments`) into private app storage
 * (`filesDir/games/th08/`).
 *
 * Validates every staged archive (`th08.dat` PBGZ / `th08.pak` T8PK,
 * `thbgm.dat` ZWAV 0x800 / `thbgm.pak` T8PK, `msgothic.ttc` sfnt font) before
 * replacing any file in place, and supports additive imports (e.g. selecting
 * `thbgm.dat` later to add music to an already-installed TH08).
 */
internal class Th08FileImporter(private val resolver: ContentResolver) {

    sealed class Outcome {
        data class Installed(
            val names: List<String>,
            val musicIncluded: Boolean,
            val ignoredNames: List<String> = emptyList()
        ) : Outcome()

        data class Rejected(val reason: String) : Outcome()
    }

    fun importFiles(uris: List<Uri>, filesDir: File): Outcome {
        if (uris.isEmpty()) {
            return Outcome.Rejected(
                "No files were selected. Pick th08.dat (or th08.pak), and optionally thbgm.dat (or thbgm.pak) for music."
            )
        }

        val target = File(File(filesDir, "games"), "th08")
        val alreadyHasContent = Th08ImportRules.hasContent(target)
        val displayNames = uris.map { queryDisplayName(it) }

        val plan = when (val planned = Th08ImportRules.planIndividualFiles(displayNames, alreadyHasContent)) {
            is Th08ImportRules.IndividualPlan.Rejected -> return Outcome.Rejected(planned.reason)
            is Th08ImportRules.IndividualPlan.Ready -> planned
        }

        if (!target.isDirectory && !target.mkdirs()) {
            throw IOException("Cannot create the private TH08 game directory")
        }

        val staged = mutableListOf<Triple<Th08ImportRules.PickedFile, File, File>>() // plan, temp, dest
        try {
            for (picked in plan.files) {
                val uri = uris[picked.index]
                val destination = File(target, picked.targetName)
                val temp = File(target, ".incoming-${picked.targetName}")
                staged += Triple(picked, temp, destination)
                val input = resolver.openInputStream(uri)
                    ?: return discardAndReject(staged, "${picked.sourceName} could not be opened.")
                input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
                if (temp.length() == 0L) {
                    return discardAndReject(staged, "${picked.sourceName} is empty. Select a valid copy.")
                }
            }

            // Validate every staged file before committing any of them.
            for ((picked, temp, _) in staged) {
                when (picked.role) {
                    Th08ImportRules.ROLE_CONTENT -> {
                        if (!Th08InstallValidation.isValidContentFile(temp)) {
                            return discardAndReject(
                                staged,
                                "${picked.sourceName} is not a valid Touhou 8 (v1.00d) archive. " +
                                    "Select th08.dat (PBGZ) or th08.pak from Touhou 8: Imperishable Night."
                            )
                        }
                    }
                    Th08ImportRules.ROLE_MUSIC -> {
                        if (!Th08InstallValidation.isValidBgmFile(temp)) {
                            return discardAndReject(
                                staged,
                                "${picked.sourceName} is not a valid Touhou 8 music archive " +
                                    "(expected TH08 thbgm.dat ZWAV 0x800 or thbgm.pak)."
                            )
                        }
                    }
                    Th08ImportRules.ROLE_FONT -> {
                        if (!Th08InstallValidation.isValidFontFile(temp)) {
                            return discardAndReject(
                                staged,
                                "${picked.sourceName} is not a valid TrueType/OpenType font file."
                            )
                        }
                    }
                }
            }

            // Atomically commit all validated files into place.
            for ((_, temp, destination) in staged) {
                if (destination.exists() && !destination.delete()) {
                    discard(staged)
                    throw IOException("Cannot replace ${destination.name}")
                }
                if (!temp.renameTo(destination)) {
                    discard(staged)
                    throw IOException("Cannot install ${destination.name}")
                }
            }
        } catch (failure: Exception) {
            discard(staged)
            throw failure
        }

        val writtenNames = staged.map { it.third.name }.sorted()
        return Outcome.Installed(
            names = writtenNames,
            musicIncluded = Th08ImportRules.hasMusic(target),
            ignoredNames = plan.ignoredNames
        )
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to URI last path segment below.
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
    }

    private fun discard(staged: List<Triple<Th08ImportRules.PickedFile, File, File>>) {
        for ((_, temp, _) in staged) {
            runCatching { temp.delete() }
        }
    }

    private fun discardAndReject(
        staged: List<Triple<Th08ImportRules.PickedFile, File, File>>,
        reason: String
    ): Outcome.Rejected {
        discard(staged)
        return Outcome.Rejected(reason)
    }
}
