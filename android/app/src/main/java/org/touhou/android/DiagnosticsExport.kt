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
 *  * **Size.** The generator caps at 10 MiB ([MAX_BYTES]); this checks the file again
 *    before a byte reaches the destination, so a corrupted or hand-edited file cannot be
 *    exported oversized.
 *  * **Valid JSON, with the schema and version present.** A file that is not a report is
 *    reported as such instead of being handed to the user as "diagnostics".
 */
internal object DiagnosticsExport {

    /** The exported file's ceiling, matching `tha_data::report::MAX_REPORT_BYTES`. */
    const val MAX_BYTES: Int = 10_485_760

    /** The `schema` value the generator writes. */
    const val SCHEMA: String = "tha-diagnostics"

    /** The schema version this build understands. */
    const val SCHEMA_VERSION: Int = 1

    /** Where the engine leaves its report, relative to the app's files directory. */
    const val REPORT_PATH: String = "saves/%s/diagnostics/report.json"

    /**
     * The name offered to the file picker.
     *
     * `engine` is null when the document is the launcher's own fallback, which is exactly
     * the case where there is no engine report to name it after.
     */
    fun suggestedName(engine: RustEngine?, timestamp: String): String =
        "tha-diagnostics-" + (engine?.id ?: "launcher") + "-$timestamp.json"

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

    /** What the settings screen shows before the player exports anything. */
    data class Preview(
        /** Where the text came from: an engine's own report, or this launcher. */
        val source: String,
        /** The engine it describes, when one is known. */
        val engine: RustEngine?,
        /** A few lines of the document, so "there is something to export" is visible. */
        val lines: List<String>,
        /** Size of the document that would be exported, in bytes. */
        val bytes: Int,
        /** True when the document had to be built by the launcher (no engine report). */
        val synthesized: Boolean,
    )

    /**
     * A short summary of the report that would be exported, for the settings screen.
     *
     * Deliberately reads the same document [export] would write — including the fallback
     * below — so the preview cannot promise something the export then refuses.
     */
    fun preview(context: Context): Preview {
        val engine = newest(context)?.first
        val document = runCatching { documentToExport(context) }.getOrElse { null }
            ?: return Preview(
                source = "none",
                engine = engine,
                lines = listOf(
                    "No report yet.",
                    "Turn on Developer Mode, start a title once, then come back.",
                ),
                bytes = 0,
                synthesized = false,
            )
        return Preview(
            source = document.first,
            engine = document.second.first,
            lines = summarise(document.second.second),
            bytes = document.second.second.toByteArray(Charsets.UTF_8).size,
            synthesized = document.first == SOURCE_LAUNCHER,
        )
    }

    /** Where a document came from. */
    private const val SOURCE_ENGINE = "engine"

    /** The marker the launcher-written fallback carries. */
    private const val SOURCE_LAUNCHER = "launcher"

    /**
     * The bytes [export] would write: the newest engine report, or a launcher-built one.
     *
     * A title that dies before its engine can write anything — a missing archive, a failed
     * library load — still has to leave the player something exportable, or the feature is
     * useless exactly when it is needed. The fallback says `source: "launcher"`, marks
     * every parser `unverified` and carries the engine's `last_error.txt` and log tail, so
     * it is a smaller and more honest document rather than a worse one.
     */
    private fun documentToExport(context: Context): Pair<String, Pair<RustEngine, String>>? {
        val newest = newest(context)
        if (newest != null) {
            val text = runCatching { newest.second.readText(Charsets.UTF_8) }.getOrNull()
            if (text != null && validate(text.toByteArray(Charsets.UTF_8)) == null) {
                return SOURCE_ENGINE to (newest.first to text)
            }
        }
        val engine = newestEngineDirectory(context) ?: newest?.first ?: return null
        val document = fallbackDocument(context, engine)
        return SOURCE_LAUNCHER to (engine to document)
    }

    /**
     * The engine whose files changed most recently, for the fallback's `engine` section.
     *
     * Looks at every file an engine leaves behind, not just the report: a launch that
     * failed wrote `last_error.txt` and `engine.log` and nothing else.
     */
    private fun newestEngineDirectory(context: Context): RustEngine? =
        RustEngine.entries
            .mapNotNull { engine ->
                val directory = File(context.filesDir, "saves/" + engine.id)
                val newest = directory.listFiles()?.filter { it.isFile }?.maxOfOrNull { it.lastModified() }
                if (newest == null || newest == 0L) null else engine to newest
            }
            .maxByOrNull { (_, stamp) -> stamp }
            ?.first

    /** A schema-valid report built from what the launcher can see without the engine. */
    internal fun fallbackDocument(context: Context, engine: RustEngine, now: Long = System.currentTimeMillis()): String {
        val saveDirectory = File(context.filesDir, "saves/" + engine.id)
        val dataDirectory = File(context.filesDir, "games/" + engine.gameId)
        val lastError = readCapped(File(saveDirectory, "last_error.txt"), 4_000)
        val logTail = tail(readCapped(File(saveDirectory, "engine.log"), 8_000), 40)
        val files = dataDirectory.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

        val document = JSONObject()
        document.put("schema", SCHEMA)
        document.put("schema_version", SCHEMA_VERSION)
        document.put("generated_at_unix", now / 1000)
        document.put("report_size_limit_bytes", MAX_BYTES)
        document.put("truncated", false)
        document.put("truncation_reason", JSONObject.NULL)
        document.put("detail_level", "launcher-fallback")
        document.put("source", SOURCE_LAUNCHER)

        val sections = JSONObject()
        val environment = JSONObject()
        environment.put("platform", "android")
        environment.put("engine_id", engine.id)
        environment.put("app_version", appVersion(context))
        environment.put("android_release", android.os.Build.VERSION.RELEASE ?: JSONObject.NULL)
        environment.put("android_sdk", android.os.Build.VERSION.SDK_INT)
        environment.put("device_model", android.os.Build.MODEL ?: JSONObject.NULL)
        environment.put(
            "abis",
            org.json.JSONArray((android.os.Build.SUPPORTED_ABIS ?: emptyArray()).toList()),
        )
        environment.put("unverified", org.json.JSONArray(listOf("game data was not scanned")))
        sections.put("environment", environment)

        val game = JSONObject()
        game.put("id", engine.gameId)
        game.put("title", engine.title)
        game.put("import_root", "<files>/games/" + engine.gameId)
        game.put("import_present", dataDirectory.isDirectory)
        game.put("validation", "unverified")
        game.put("music_validation", "unverified")
        val fileList = org.json.JSONArray()
        for (file in files.take(200)) {
            fileList.put(
                JSONObject()
                    .put("name", file.name)
                    .put("size", file.length())
                    .put("problem", JSONObject.NULL),
            )
        }
        game.put("files", fileList)
        game.put(
            "note",
            "Listed by the launcher. The engine did not write a report, so no archive was parsed.",
        )
        sections.put("game", game)

        sections.put("archives", org.json.JSONArray())
        val parsers = org.json.JSONArray()
        for (name in listOf("archive-container", "entry-transform+lzss", "png", "wav", "thbgm", "font")) {
            parsers.put(
                JSONObject()
                    .put("name", name)
                    .put("status", "unverified")
                    .put("checked", 0)
                    .put("failed", 0)
                    .put(
                        "detail",
                        "not run: the engine did not start, so nothing was parsed",
                    ),
            )
        }
        sections.put("parsers", parsers)

        val errors = JSONObject()
        val items = org.json.JSONArray()
        if (lastError != null && lastError.isNotBlank()) {
            items.put(
                JSONObject()
                    .put("code", "THA-ENGINE-001")
                    .put("source", "last_error.txt")
                    .put("message", lastError.trim()),
            )
        } else {
            items.put(
                JSONObject()
                    .put("code", "THA-ENGINE-002")
                    .put("source", "launcher")
                    .put("message", "The engine left no error text for the last launch."),
            )
        }
        errors.put("count", items.length())
        errors.put("items", items)
        errors.put("status", "failed")
        sections.put("errors", errors)

        val engineSection = JSONObject()
        engineSection.put("id", engine.id)
        engineSection.put("version", "unknown to the launcher")
        engineSection.put("log_present", if (logTail.isEmpty()) "no" else "yes")
        engineSection.put("log_tail", org.json.JSONArray(logTail))
        sections.put("engine", engineSection)

        document.put("sections", sections)

        val privacy = JSONObject()
        for (claim in listOf(
            "contains_game_assets",
            "contains_audio",
            "contains_fonts",
            "contains_device_identifiers",
            "contains_absolute_paths",
            "contains_credentials",
        )) {
            privacy.put(claim, false)
        }
        privacy.put("notes", org.json.JSONArray(listOf("file names and sizes only; no content")))
        document.put("privacy", privacy)
        return document.toString(2) + "\n"
    }

    private fun appVersion(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun readCapped(file: File, limit: Int): String? {
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            String(bytes, 0, minOf(bytes.size, limit), Charsets.UTF_8)
        }.getOrNull()
    }

    /** The last `lines` lines of a text, so a log's tail is what gets exported. */
    private fun tail(text: String?, lines: Int): List<String> {
        if (text == null) return emptyList()
        val all = text.split("\n").filter { it.isNotBlank() }
        return all.takeLast(lines)
    }

    /** A handful of human-readable lines from a document, for the preview. */
    internal fun summarise(text: String): List<String> {
        val document = runCatching { JSONObject(text) }.getOrNull()
            ?: return listOf("The report could not be read as JSON.")
        val sections = document.optJSONObject("sections") ?: JSONObject()
        val lines = mutableListOf<String>()
        lines += "schema " + document.optString("schema", "?") +
            " v" + document.optInt("schema_version", -1) +
            (if (document.optString("source", "engine") == SOURCE_LAUNCHER) " (built by the launcher)" else "")
        val game = sections.optJSONObject("game") ?: JSONObject()
        lines += "game: " + game.optString("id", "?") +
            " — validation " + game.optString("validation", "?") +
            ", music " + game.optString("music_validation", "?")
        val archives = sections.optJSONArray("archives")
        if (archives != null && archives.length() > 0) {
            val first = archives.optJSONObject(0)
            lines += "archive: " + first.optString("file", "?") +
                " (" + first.optString("format", "not recognised") + "), " +
                first.optInt("entries_total", 0) + " entries"
        } else {
            lines += "archive: none parsed"
        }
        val parsers = sections.optJSONArray("parsers")
        if (parsers != null) {
            val described = (0 until parsers.length()).mapNotNull { index ->
                parsers.optJSONObject(index)?.let {
                    it.optString("name", "?") + "=" + it.optString("status", "?")
                }
            }
            if (described.isNotEmpty()) lines += "parsers: " + described.joinToString(", ")
        }
        val errors = sections.optJSONObject("errors")
        val count = errors?.optInt("count", 0) ?: 0
        lines += "errors: $count"
        val items = errors?.optJSONArray("items")
        if (items != null) {
            for (index in 0 until minOf(items.length(), 3)) {
                val item = items.optJSONObject(index) ?: continue
                val message = item.optString("message", "").lineSequence().firstOrNull().orEmpty()
                lines += "  " + item.optString("code", "?") + ": " + message.take(140)
            }
        }
        if (document.optBoolean("truncated", false)) {
            lines += "truncated: " + document.optString("truncation_reason", "yes")
        }
        return lines
    }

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
     * Export one title's report into [sink].
     *
     * With three engines, "the newest report" is not what a developer wants: a report from
     * TH20 becomes unreachable as soon as TH19 has been launched. This takes the title, and
     * applies the same gate and the same validation as [export].
     */
    fun export(context: Context, engine: RustEngine, sink: OutputStream): Outcome {
        if (!DeveloperMode.isEnabled(context)) {
            return Outcome.Refused("Developer Mode is off, so diagnostic reports cannot be exported.")
        }
        val file = reportFile(context, engine)
        if (!file.isFile) return Outcome.NoReport
        val text = readCapped(file, MAX_BYTES)
            ?: return Outcome.Failed("The report could not be read.")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) {
            return Outcome.Failed(
                "The report is ${bytes.size} bytes, above the $MAX_BYTES-byte limit, so it was not exported."
            )
        }
        validate(bytes)?.let { problem -> return Outcome.Failed(problem) }
        return write(sink, bytes, engine)
    }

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
        // The engine's own report or the launcher's fallback: after this point they are the
        // same thing — bytes that must be under the cap and must validate.
        val described = documentToExport(context) ?: return Outcome.NoReport
        val (engine, text) = described.second
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) {
            return Outcome.Failed(
                "The report is ${bytes.size} bytes, above the $MAX_BYTES-byte limit, so it was not exported."
            )
        }
        val problem = validate(bytes)
        if (problem != null) {
            return Outcome.Failed(problem)
        }
        return write(sink, bytes, engine)
    }

    /** Write the bytes and report what happened, in the player's terms. */
    private fun write(sink: OutputStream, bytes: ByteArray, engine: RustEngine): Outcome =
        runCatching {
            sink.use { it.write(bytes) }
            Outcome.Written(bytes.size, engine)
        }.getOrElse { error ->
            Outcome.Failed("The report could not be written: ${error.message ?: error.javaClass.simpleName}")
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
