package org.touhou.android

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/**
 * The launcher's half of the game inspection document.
 *
 * Developer Mode's Play button asks the selected title's engine to describe its import —
 * archives, resources, animation metadata, audio, the requirements an engine has to meet —
 * and this object is what the launcher does with the result: find the document, decide
 * whether it is one this build understands, and write it out where the player asked.
 *
 * The document itself is produced by `tha_data::inspection` in the Rust workspace, which
 * is also where the Developer Mode gate lives. Three further rules are enforced here
 * rather than in the screen that calls it:
 *
 *  * **The switch, twice.** [isEnabled] is asked before Play starts an inspection and
 *    [export] asks [DeveloperMode] again when a destination has been chosen, so a stale
 *    dialog or a recreated activity cannot export a report while the mode is off.
 *  * **One title.** A document is read from the *selected* engine's save directory; there
 *    is no "newest report" fallback here, because a report about a different game is
 *    worse than a clear "this title has not been inspected yet".
 *  * **Validation before writing.** The bytes are checked for the schema, the version,
 *    UTF-8 JSON and the size cap before any of them reach the destination.
 */
internal object GameInspection {

    /**
     * The document's ceiling: 10 MiB, matching `tha_data::inspection::MAX_DOCUMENT_BYTES`.
     *
     * A full title's entry listing, sheet metadata and track tables fit inside it; a
     * document that would not still fits because the generator shortens it, and this check
     * is what refuses a hand-edited or corrupted file that does not.
     */
    const val MAX_BYTES: Int = 10_485_760

    /** The `schema` value the generator writes. */
    const val SCHEMA: String = "tha-game-inspection"

    /**
     * The schema version this build writes, and the newest it reads.
     *
     * Must equal `tha_data::inspection::SCHEMA_VERSION`. It was left at 1 when the generator
     * moved to 2, and the effect was silent and total: every document the engine wrote was
     * refused by [validate], and [Reports] leaves out a document it cannot validate, so the
     * Reports screen showed no inspection documents at all while six files sat on disk. A
     * test in `scripts/test_inspection_report.py` now compares this constant with the Rust
     * one.
     */
    const val SCHEMA_VERSION: Int = 2

    /**
     * The oldest schema version this build still reads.
     *
     * Version 1 is a document of the same schema with no `completeness` block; every other
     * field [summarise] reads is there, and the missing one already has a default. Refusing
     * those files would leave a player holding documents they cannot export until they
     * press Play on each title again, which is the state this build is trying to leave
     * behind. Reading them is safe because [validate] still checks the schema, the shape and
     * the cap, and the dialog says the percentage is unknown rather than zero.
     */
    const val OLDEST_SCHEMA_VERSION: Int = 1

    /** True for a version this build can read. */
    fun reads(version: Int): Boolean = version in OLDEST_SCHEMA_VERSION..SCHEMA_VERSION

    /** Where the engine leaves the document, relative to the app's files directory. */
    const val REPORT_PATH: String = "saves/%s/inspection/report.json"

    /** Where an engine that failed leaves its reason. */
    const val ERROR_PATH: String = "saves/%s/inspection_error.txt"

    /**
     * How much older than the request a document may look and still belong to it.
     *
     * File timestamps are not the clock: some filesystems store whole seconds, and the
     * engine's process can be a moment behind the launcher's. Two seconds is far longer
     * than any of that and far shorter than a previous run, and this tolerance is what
     * stops a document that *was* just written from being reported as missing.
     */
    const val FRESHNESS_TOLERANCE_MILLIS: Long = 2_000L

    /** True when [file] was written at or after [startedAt], within the tolerance above. */
    fun isFresh(file: File, startedAt: Long): Boolean =
        file.isFile && (startedAt <= 0L || file.lastModified() + FRESHNESS_TOLERANCE_MILLIS >= startedAt)

    /** The path, as the player sees it in the app's own terms, for an error message. */
    fun describePath(engine: RustEngine): String = REPORT_PATH.format(engine.id)

    /** The file this title's document lives in. */
    fun reportFile(context: Context, engine: RustEngine): File =
        File(context.filesDir, REPORT_PATH.format(engine.id))

    /** True when the mode that justifies an inspection is on. */
    fun isEnabled(context: Context): Boolean = DeveloperMode.isEnabled(context)

    /**
     * True when Play on [engine] should inspect rather than play.
     *
     * Both halves matter: the mode has to be on, and the build has to carry the engine's
     * library, or there is no process to ask. When this is false the caller plays the
     * title exactly as it did before the feature existed.
     */
    fun available(context: Context, engine: RustEngine): Boolean =
        isEnabled(context) && engine.isBundled(context)

    /**
     * The intent that runs an inspection for [engine], or null when it may not.
     *
     * Null here is what stops the silent fallback: a caller that gets null must say so,
     * not start the game instead.
     */
    fun intentFor(context: Context, engine: RustEngine): Intent? {
        if (!available(context, engine)) return null
        return RustEngineActivity.intentForInspection(context, engine)
    }

    /** The name offered to the file picker. */
    fun suggestedName(engine: RustEngine, timestamp: String): String =
        "tha-inspection-${engine.id}-$timestamp.json"

    /**
     * What the document contains, in the player's words, shown before the picker opens.
     *
     * Kept beside the export so the disclosure cannot drift from what is written.
     */
    val DISCLOSURE: List<String> = listOf(
        "The selected title, its detected version, and the imported files' names and sizes.",
        "Archive formats, entry names, sizes and offsets — never their contents.",
        "Resource counts and metadata: sheet sizes, sprite and script counts, page dimensions.",
        "Audio metadata: track names, loop points, sample rates — no audio.",
        "What an engine would still have to implement, and what could not be decoded.",
        "No game assets, music, fonts, executables, text, accounts or advertising IDs.",
        "Nothing is uploaded: the file exists only after you choose where to save it.",
    )

    /** The counts a dialog can show without printing the document. */
    data class Summary(
        val gameId: String,
        val verdict: String,
        val archives: Int,
        val entries: Int,
        val sheets: Int,
        val textures: Int,
        val sounds: Int,
        val characters: Int,
        val stages: Int,
        val errors: Int,
        val warnings: Int,
        val truncated: Boolean,
        /** How much of the import the document says it actually read. */
        val entriesDecoded: Int = 0,
        /** `entries_discovered` — what the decoded count is out of. */
        val entriesDiscovered: Int = 0,
        val percentDecoded: String = "0.0",
        val complete: Boolean = false,
        val whyNotComplete: String? = null,
    )

    /** What a finished inspection left behind. */
    sealed class Outcome {
        /** A document this build understands. */
        data class Ready(
            val engine: RustEngine,
            val text: String,
            val bytes: Int,
            val summary: Summary,
        ) : Outcome()

        /** The engine ran, refused or died, and nothing usable was written. */
        data class Failed(val engine: RustEngine, val reason: String) : Outcome()

        /** Nothing has been written for this title yet. */
        object Absent : Outcome()
    }

    /**
     * Reads [engine]'s document, after checking that the mode is still on.
     *
     * `launchedAtMillis` is when the inspection was started; a document older than that is
     * from a previous run and is not reported as this one's result.
     */
    fun read(context: Context, engine: RustEngine, launchedAtMillis: Long = 0L): Outcome {
        if (!isEnabled(context)) {
            return Outcome.Failed(
                engine,
                "Developer Mode is off, so no inspection document may be read.",
            )
        }
        val file = reportFile(context, engine)
        val failure = runCatching {
            File(context.filesDir, ERROR_PATH.format(engine.id)).readText().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
        val imported = File(context.filesDir, "games/" + engine.gameId).isDirectory
        if (!file.isFile) {
            if (failure != null) {
                return Outcome.Failed(engine, failure)
            }
            if (!imported) {
                return Outcome.Failed(
                    engine,
                    engine.title + " has not been imported, so there is nothing to inspect.",
                )
            }
            return Outcome.Failed(
                engine,
                engine.title + "'s engine did not write an inspection document (" +
                    describePath(engine) + " is missing). Starting the title again may help; " +
                    "its log is in saves/" + engine.id + "/.",
            )
        }
        if (!isFresh(file, launchedAtMillis)) {
            return Outcome.Failed(
                engine,
                "The document at " + describePath(engine) + " is older than this request, so " +
                    "it is not what this run produced. " + engine.title + "'s engine may have " +
                    "stopped before it could inspect the import.",
            )
        }
        val bytes = runCatching { file.readBytes() }.getOrElse { error ->
            return Outcome.Failed(engine, "The document could not be read: ${error.message}")
        }
        val refusal = validate(bytes)
        if (refusal != null) {
            return Outcome.Failed(engine, refusal)
        }
        val text = String(bytes, Charsets.UTF_8)
        val summary = summarise(text)
            ?: return Outcome.Failed(
                engine,
                "The document is not the schema this build understands.",
            )
        if (summary.gameId != engine.gameId) {
            return Outcome.Failed(
                engine,
                "The document describes " + summary.gameId + ", not " + engine.gameId + ".",
            )
        }
        return Outcome.Ready(engine, text, bytes.size, summary)
    }

    /**
     * Why these bytes may not be exported, or null when they may.
     *
     * The checks mirror the generator's promises: a JSON object, the accepted schema, the
     * accepted version, under the cap. A document that fails one of them is reported to
     * the player instead of being handed over as "an inspection".
     */
    fun validate(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return "The document is empty."
        if (bytes.size > MAX_BYTES) {
            return "The document is ${bytes.size} bytes, over the $MAX_BYTES-byte limit; it is " +
                "not exported."
        }
        val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            ?: return "The document is not valid UTF-8."
        val document = runCatching { JSONObject(text) }.getOrNull()
            ?: return "The document is not valid JSON."
        val schema = document.optString("schema", "")
        if (schema != SCHEMA) {
            return "The document's schema is \"" + schema + "\", not \"" + SCHEMA + "\"."
        }
        val version = document.optInt("schema_version", -1)
        if (!reads(version)) {
            // Said with what to do about it: a document from an older build is replaced by
            // the next inspection, and a refusal that only states two numbers reads like a
            // broken app rather than an old file.
            return "The document is schema version $version; this build reads versions " +
                "$OLDEST_SCHEMA_VERSION to $SCHEMA_VERSION and writes $SCHEMA_VERSION. " +
                "Starting this title again with Developer Mode on writes a current one."
        }
        if (!document.has("game") || !document.has("inspection_summary")) {
            return "The document is missing the game or inspection_summary section."
        }
        return null
    }

    /** The counts a dialog shows, or null when the document is not one of ours. */
    fun summarise(text: String): Summary? {
        val document = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (document.optString("schema", "") != SCHEMA) return null
        val game = document.optJSONObject("game") ?: return null
        val summary = document.optJSONObject("inspection_summary") ?: JSONObject()
        // Schema 2 counts what was read, from the same per-entry decisions the listings
        // carry. Older documents have no such block, so the defaults above stand and the
        // dialog simply does not claim a percentage it does not have.
        val completeness = document.optJSONObject("completeness")
        return Summary(
            gameId = game.optString("id", "?"),
            verdict = summary.optString("verdict", "unknown"),
            archives = summary.optInt("archives", 0),
            entries = summary.optInt("archive_entries", 0),
            sheets = summary.optInt("parsed_sheets", 0),
            textures = summary.optInt("parsed_textures", 0),
            sounds = summary.optInt("parsed_sounds", 0),
            characters = document.optJSONArray("characters")?.length() ?: 0,
            stages = document.optJSONArray("stages")?.length() ?: 0,
            errors = summary.optInt("errors", 0),
            warnings = summary.optInt("warnings", 0),
            truncated = document.optBoolean("truncated", false),
            entriesDecoded = completeness?.optInt("entries_decoded", 0) ?: 0,
            entriesDiscovered = completeness?.optInt("entries_discovered", 0) ?: 0,
            percentDecoded = completeness?.optString("percent_of_entries_decoded", "0.0") ?: "0.0",
            complete = completeness?.optBoolean("complete", false) ?: false,
            whyNotComplete = completeness?.optString("why_not_complete")
                ?.takeIf { it.isNotEmpty() && it != "null" },
        )
    }

    /** The lines a dialog shows for [summary]. */
    fun describe(summary: Summary): List<String> {
        val lines = mutableListOf<String>()
        lines += "Import: " + summary.verdict.replace('-', ' ')
        val archives = if (summary.archives == 1) " archive" else " archives"
        lines += summary.archives.toString() + archives + ", " + summary.entries + " entries"
        lines += summary.sheets.toString() + " sheets parsed, " + summary.textures + " textures, " +
            summary.sounds + " sounds"
        if (summary.characters > 0 || summary.stages > 0) {
            lines += summary.characters.toString() + " character resources, " +
                summary.stages + " stage resources"
        }
        // What was read, said before what came out of it: "0 sheets parsed" reads like a
        // missing feature until the line above it says nothing was decoded.
        if (summary.entriesDiscovered > 0) {
            val read = summary.percentDecoded + "% of " + summary.entriesDiscovered +
                if (summary.entriesDiscovered == 1) " entry" else " entries"
            lines += if (summary.complete) {
                "Read everything: " + read + "."
            } else {
                "Read " + read + " (" + summary.entriesDecoded + " decoded). " +
                    "This is not a complete inspection."
            }
        }
        val errors = if (summary.errors == 1) " error" else " errors"
        lines += summary.errors.toString() + errors + ", " + summary.warnings + " warnings"
        if (summary.truncated) {
            lines += "The document was shortened to fit its size limit; it says which lists were cut."
        }
        return lines
    }

    /** What an export produced, mirroring [DiagnosticsExport.Outcome]. */
    sealed class ExportOutcome {
        data class Written(val engine: RustEngine, val bytes: Int) : ExportOutcome()
        data class Refused(val reason: String) : ExportOutcome()
        data class Failed(val reason: String) : ExportOutcome()
        object NoReport : ExportOutcome()
    }

    /**
     * Writes [engine]'s document to [stream], re-reading the switch first.
     *
     * The bytes are taken from the file the engine wrote rather than from a string held in
     * a dialog, so what is exported is exactly what was validated. The function refuses
     * while the switch is off, and refuses a document about another title.
     */
    fun export(context: Context, engine: RustEngine, stream: OutputStream): ExportOutcome {
        if (!isEnabled(context)) {
            return ExportOutcome.Refused(
                "Developer Mode is off, so no inspection document may be exported."
            )
        }
        val file = reportFile(context, engine)
        if (!file.isFile) return ExportOutcome.NoReport
        val bytes = runCatching { file.readBytes() }.getOrElse { error ->
            return ExportOutcome.Failed("The document could not be read: ${error.message}")
        }
        validate(bytes)?.let { refusal -> return ExportOutcome.Refused(refusal) }
        val summary = summarise(String(bytes, Charsets.UTF_8))
            ?: return ExportOutcome.Refused(
                "The document is not the schema this build understands."
            )
        if (summary.gameId != engine.gameId) {
            // A report about a different title would be worse than no report: it would look
            // like a description of the game the player selected.
            return ExportOutcome.Refused(
                "The document describes " + summary.gameId + ", not " + engine.gameId + "."
            )
        }
        return runCatching {
            stream.use { it.write(bytes) }
            ExportOutcome.Written(engine, bytes.size)
        }.getOrElse { error ->
            ExportOutcome.Failed(error.message ?: error.javaClass.simpleName)
        }
    }
}
