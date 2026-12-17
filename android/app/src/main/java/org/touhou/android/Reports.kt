package org.touhou.android

import android.content.Context
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Every report a Developer Mode launch leaves behind, one entry per title and kind.
 *
 * A launch of TH07.5, TH19 or TH20 writes two documents: a **diagnostic report**, which
 * describes what the launch did, and an **inspection document**, which describes what the
 * import contains. Six files can therefore exist at once, and "the newest report" — what
 * the settings screen used to offer — made five of them unreachable: after inspecting
 * TH19, TH20's documents could no longer be exported at all.
 *
 * This object is the list. It reads what is on disk, checks it with the same validators the
 * export paths use, and hands the screen one row per document; the export itself still goes
 * through [GameInspection.export] and [DiagnosticsExport.export], so the Developer Mode gate
 * and the schema checks are not duplicated here.
 *
 * Nothing is uploaded and nothing leaves private storage until the player picks a
 * destination, and `available` returns nothing at all while the switch is off.
 */
internal object Reports {

    /** Which of a launch's two documents a row is. */
    enum class Kind(val label: String, val slug: String) {
        Diagnostics("diagnostic report", "diagnostics"),
        Inspection("inspection document", "inspection"),
    }

    /** One document that exists right now and this build can read. */
    data class Document(
        val engine: RustEngine,
        val kind: Kind,
        val file: File,
        val bytes: Int,
        val modifiedAtMillis: Long,
        /** One or two lines about the contents, in the same words the dialogs use. */
        val detail: List<String>,
    ) {
        /** Stable identity for the UI, so a re-composition cannot mix two rows up. */
        val key: String get() = engine.id + "/" + kind.slug

        /** When it was written, to the minute: two launches of one title differ here. */
        fun stamp(): String =
            SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date(modifiedAtMillis))

        /**
         * The name offered to the file picker, e.g. `tha-inspection-tha20-20261217-1631.json`.
         *
         * The title and the minute are in the name because the person reading these files
         * has three titles and several runs to keep apart.
         */
        fun suggestedName(): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(modifiedAtMillis))
            return "tha-" + kind.slug + "-" + engine.id + "-" + stamp + ".json"
        }
    }

    /**
     * A document that exists on disk but this build cannot read, with the reason.
     *
     * These used to be dropped silently, and that is exactly how a schema mismatch hid
     * itself: the generator wrote version 2, this build validated for version 1, every row
     * disappeared from the screen and the files sat on disk unreachable. A list that
     * cannot say "there are two documents here and neither can be read, because…" is a
     * list that cannot be trusted when it says "nothing yet".
     */
    data class Unreadable(
        val engine: RustEngine,
        val kind: Kind,
        val file: File,
        val reason: String,
    ) {
        /** Where the file is, in the launcher's own terms: `saves/tha20/inspection/report.json`. */
        fun path(): String =
            if (kind == Kind.Inspection) {
                GameInspection.REPORT_PATH.format(engine.id)
            } else {
                DiagnosticsExport.REPORT_PATH.format(engine.id)
            }

        fun describe(): String =
            engine.title + "'s " + kind.label + " at " + path() + " cannot be read: " + reason
    }

    /** What an export produced, in the screen's terms. */
    sealed class Outcome {
        data class Written(val document: Document, val bytes: Int) : Outcome()
        data class Refused(val reason: String) : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    /**
     * Every document on disk, newest first, one row per title and kind.
     *
     * A file that fails its own validator is left out rather than listed: an entry that
     * cannot be exported is not an entry, and a row whose button always refuses is worse
     * than no row. `?` in the ordering keeps the list stable when two files share a minute.
     */
    fun available(context: Context): List<Document> {
        if (!DeveloperMode.isEnabled(context)) return emptyList()
        val rows = ArrayList<Document>()
        for (engine in RustEngine.entries) {
            inspection(context, engine)?.let { rows.add(it) }
            diagnostics(context, engine)?.let { rows.add(it) }
        }
        return rows.sortedWith(
            compareByDescending<Document> { it.modifiedAtMillis }.thenBy { it.key }
        )
    }

    /**
     * Every document on disk this build cannot read, with the reason.
     *
     * Nothing here is exportable — [Reports.export] would refuse it — but the screen can
     * say the file exists and why it is not offered, which is the difference between a
     * broken build and an empty one.
     */
    fun unreadable(context: Context): List<Unreadable> {
        if (!DeveloperMode.isEnabled(context)) return emptyList()
        val rows = ArrayList<Unreadable>()
        for (engine in RustEngine.entries) {
            inspectionProblem(context, engine)?.let { rows.add(it) }
            diagnosticsProblem(context, engine)?.let { rows.add(it) }
        }
        return rows
    }

    /** Why [engine]'s inspection document cannot be read, or null when it can be or is absent. */
    private fun inspectionProblem(context: Context, engine: RustEngine): Unreadable? {
        val file = GameInspection.reportFile(context, engine)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: return Unreadable(engine, Kind.Inspection, file, "the file could not be read")
        GameInspection.validate(bytes)?.let { return Unreadable(engine, Kind.Inspection, file, it) }
        val summary = GameInspection.summarise(String(bytes, Charsets.UTF_8))
            ?: return Unreadable(engine, Kind.Inspection, file, "no summary could be built from it")
        if (summary.gameId != engine.gameId) {
            return Unreadable(
                engine,
                Kind.Inspection,
                file,
                "it describes " + summary.gameId + ", not " + engine.gameId,
            )
        }
        return null
    }

    /** Why [engine]'s diagnostic report cannot be read, or null when it can be or is absent. */
    private fun diagnosticsProblem(context: Context, engine: RustEngine): Unreadable? {
        val file = DiagnosticsExport.reportFile(context, engine)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: return Unreadable(engine, Kind.Diagnostics, file, "the file could not be read")
        if (bytes.isEmpty()) return Unreadable(engine, Kind.Diagnostics, file, "it is empty")
        if (bytes.size > DiagnosticsExport.MAX_BYTES) {
            return Unreadable(engine, Kind.Diagnostics, file, "it is over the size limit")
        }
        DiagnosticsExport.validate(bytes)?.let { return Unreadable(engine, Kind.Diagnostics, file, it) }
        return null
    }

    /** The inspection document for [engine], or null when there is none this build reads. */
    private fun inspection(context: Context, engine: RustEngine): Document? {
        if (inspectionProblem(context, engine) != null) return null
        val file = GameInspection.reportFile(context, engine)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val text = String(bytes, Charsets.UTF_8)
        val summary = GameInspection.summarise(text) ?: return null
        // A document that describes another title is not this title's report, however it
        // came to be in this directory.
        if (summary.gameId != engine.gameId) return null
        return Document(
            engine = engine,
            kind = Kind.Inspection,
            file = file,
            bytes = bytes.size,
            modifiedAtMillis = file.lastModified(),
            detail = GameInspection.describe(summary),
        )
    }

    /** The diagnostic report for [engine], or null when there is none this build reads. */
    private fun diagnostics(context: Context, engine: RustEngine): Document? {
        if (diagnosticsProblem(context, engine) != null) return null
        val file = DiagnosticsExport.reportFile(context, engine)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return Document(
            engine = engine,
            kind = Kind.Diagnostics,
            file = file,
            bytes = bytes.size,
            modifiedAtMillis = file.lastModified(),
            detail = DiagnosticsExport.summarise(String(bytes, Charsets.UTF_8)),
        )
    }

    /**
     * Writes [document] to [sink], re-reading the switch first.
     *
     * The bytes come from the file rather than from this list, so what is exported is
     * exactly what was validated a moment ago, and a file replaced in between is refused by
     * the same validator instead of being written out as something it is not.
     */
    fun export(context: Context, document: Document, sink: OutputStream): Outcome {
        if (!DeveloperMode.isEnabled(context)) {
            return Outcome.Refused("Developer Mode is off, so no report may be exported.")
        }
        return if (document.kind == Kind.Inspection) {
            exportInspection(context, document, sink)
        } else {
            exportDiagnostics(context, document, sink)
        }
    }

    private fun exportInspection(context: Context, document: Document, sink: OutputStream): Outcome =
        when (val outcome = GameInspection.export(context, document.engine, sink)) {
            is GameInspection.ExportOutcome.Written -> Outcome.Written(document, outcome.bytes)
            is GameInspection.ExportOutcome.Refused -> Outcome.Refused(outcome.reason)
            is GameInspection.ExportOutcome.Failed -> Outcome.Failed(outcome.reason)
            GameInspection.ExportOutcome.NoReport -> Outcome.Failed(
                document.engine.title + "'s inspection document is no longer there."
            )
        }

    private fun exportDiagnostics(context: Context, document: Document, sink: OutputStream): Outcome =
        when (val outcome = DiagnosticsExport.export(context, document.engine, sink)) {
            is DiagnosticsExport.Outcome.Written -> Outcome.Written(document, outcome.bytes)
            is DiagnosticsExport.Outcome.Refused -> Outcome.Refused(outcome.reason)
            is DiagnosticsExport.Outcome.Failed -> Outcome.Failed(outcome.reason)
            DiagnosticsExport.Outcome.NoReport -> Outcome.Failed(
                document.engine.title + "'s diagnostic report is no longer there."
            )
        }
}
