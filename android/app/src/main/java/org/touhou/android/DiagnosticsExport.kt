package org.touhou.android

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/**
 * Exporting the diagnostic report the engines write.
 *
 * The engine side (`tha_data::report` in the Rust workspace) produces the document: a
 * versioned JSON file describing the device, the selected game, the archives, the parser
 * results, the errors and the engine log — and nothing of the player's game content. This
 * object is the launcher's half: find the most recent report, refuse anything that is not
 * that schema or is over the size cap, and write it out where the player asked.
 *
 * Three rules are enforced here rather than in the screen:
 *
 *  * **Developer Mode first.** [export] re-reads the switch through [DeveloperMode] on
 *    every call; a caller that skipped the check in the UI still gets refused.
 *  * **Size.** The generator caps at 2 MiB ([MAX_BYTES]); this checks the file again
 *    before a byte reaches the destination, so a corrupted or hand-edited file cannot be
 *    exported oversized.
 *  * **Valid JSON, with the schema and version present.** A file that is not a report is
 *    reported as such instead of being handed to the user as "diagnostics".
 */
internal object DiagnosticsExport {

    /** The exported file's ceiling, matching `tha_data::report::MAX_REPORT_BYTES`. */
    const val MAX_BYTES: Int = 2_097_152

    /** The `schema` value the generator writes. */
    const val SCHEMA: String = "tha-diagnostics"

    /** The schema version this build understands. */
    const val SCHEMA_VERSION: Int = 1

    /** Where the engine leaves its report, relative to the app's files directory. */
    const val REPORT_PATH: String = "saves/%s/diagnostics/report.json"

    /** The name offered to the file picker. */
    fun suggestedName(engine: RustEngine, timestamp: String): String =
        "tha-diagnostics-${engine.id}-$timestamp.json"

    /**
     * What the report contains, in the player's words, shown before the picker opens.
     *
     * Kept beside the export so the disclosure cannot drift from what is exported.
     */
    val DISCLOSURE: List<String> = listOf(
        "App and engine versions, and Android version, ABI and device model.",
        "The selected title, the archive format detected, and the imported files' names and sizes.",
        "Archive entry names, sizes and offsets — never their contents.",
        "Parser results (archive container, transform, LZSS, PNG, WAV, music) and every error the engine logged.",
        "No game assets, music, fonts, executables, accounts, serial numbers or advertising IDs.",
        "Nothing is uploaded: the file exists only after you choose where to save it.",
    )

    /** The outcome of one export attempt. */
    sealed interface Outcome {
        /** The report was written to the destination. */
        data class Written(val bytes: Int, val engine: RustEngine) : Outcome

        /** Developer Mode is off — refused before anything else happened. */
        data class Refused(val reason: String) : Outcome

        /** No engine has written a report yet. */
        data object NoReport : Outcome

        /** A report exists but cannot be exported; the reason says why, in the user's terms. */
        data class Failed(val reason: String) : Outcome
    }

    /** Where one engine keeps its report. */
    fun reportFile(context: Context, engine: RustEngine): File =
        File(context.filesDir, REPORT_PATH.format(engine.id))

    /**
     * The newest report across the engines, or null when none exists.
     *
     * Newest rather than "the one you pressed" on purpose: the report describes a launch,
     * and the launch that went wrong is the newest one.
     */
    fun newest(context: Context): Pair<RustEngine, File>? =
        RustEngine.entries
            .mapNotNull { engine -> reportFile(context, engine).takeIf { it.isFile }?.let { engine to it } }
            .maxByOrNull { (_, file) -> file.lastModified() }

    /**
     * Export the newest report into [sink].
     *
     * The destination is opened by the caller (a `CreateDocument` result), so this object
     * never chooses where the file goes, and never writes one without being asked.
     */
    fun export(context: Context, sink: OutputStream): Outcome {
        // The gate, re-read at request time. Do not move this below the file lookup: a
        // refusal must not open, stat or read anything.
        if (!DeveloperMode.isEnabled(context)) {
            return Outcome.Refused("Developer Mode is off, so diagnostic reports cannot be exported.")
        }
        val (engine, file) = newest(context) ?: return Outcome.NoReport
        val bytes = runCatching { file.readBytes() }.getOrElse { error ->
            return Outcome.Failed("The report could not be read: ${error.message ?: error.javaClass.simpleName}")
        }
        if (bytes.size > MAX_BYTES) {
            return Outcome.Failed(
                "The report is ${bytes.size} bytes, above the $MAX_BYTES-byte limit, so it was not exported."
            )
        }
        val problem = validate(bytes)
        if (problem != null) {
            return Outcome.Failed(problem)
        }
        return runCatching {
            sink.use { it.write(bytes) }
            Outcome.Written(bytes.size, engine)
        }.getOrElse { error ->
            Outcome.Failed("The report could not be written: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    /**
     * Null when the bytes are a report this build understands, otherwise why not.
     *
     * Deliberately strict: exporting a random JSON file as "diagnostics" would waste the
     * player's time and the reader's.
     */
    fun validate(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return "The report is empty."
        if (bytes.size > MAX_BYTES) return "The report is above the $MAX_BYTES-byte limit."
        val document = runCatching { JSONObject(Strings.utf8(bytes)) }.getOrElse {
            return "The report is not valid JSON."
        }
        val schema = document.optString("schema", "")
        if (schema != SCHEMA) {
            return "The report is not a $SCHEMA document (schema was \"$schema\")."
        }
        val version = document.optInt("schema_version", -1)
        if (version != SCHEMA_VERSION) {
            return "The report uses schema version $version; this build reads version $SCHEMA_VERSION."
        }
        if (!document.has("sections")) return "The report has no sections."
        return null
    }

    /** Local UTF-8 decoding, so this object needs no Android type to be unit-tested. */
    private object Strings {
        fun utf8(bytes: ByteArray): String = bytes.toString(Charsets.UTF_8)
    }
}
