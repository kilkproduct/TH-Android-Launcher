package org.touhou.android

import java.io.File

/**
 * Everything worth knowing about a failed launch, as text the player can copy.
 *
 * The launcher can already say *that* a game stopped; diagnosing why needed the
 * engine's own log, which lives in private storage no phone user will ever open.
 * This turns the same facts into one block that can be pasted into a bug report.
 *
 * Two rules shape it:
 *
 *  - **Nothing is read twice.** The crash note and the intent extras are consumed
 *    as they are read, so a report built later could not reconstruct them. The
 *    text is composed at the moment of failure and kept.
 *  - **The report outlives the screen.** It is also written to [FILE_NAME], so a
 *    failure survives the app being closed — which is the case that matters,
 *    because the crash is what closed it.
 *
 * Kept free of Android types so the wording and the log trimming can be tested on
 * the JVM, and so a missing file is a normal case rather than an exception.
 */
internal object LaunchReport {

    /** Where the last report is kept, under the app's private directory. */
    const val FILE_NAME = "launch-report.txt"

    /**
     * A log is the engine's, not ours: it can be arbitrarily long and is usually
     * the tail that matters. The newest lines are kept and the rest summarised,
     * so the clipboard gets something pasteable rather than a megabyte.
     */
    private const val MAX_LOG_CHARS = 40_000
    private const val MAX_LOG_LINES = 300

    /** Names a title's log is written under, most likely first. */
    val LOG_NAMES = listOf("log.txt")

    /**
     * The report for a launch that stopped.
     *
     * [crashNote] is the raw record left by the native signal handler, when there
     * is one: it carries the signal and fault address, which is the single most
     * useful line for an engine crash. [logs] are read for their tails; a missing
     * or unreadable one is reported as such rather than omitted, because "no log"
     * and "empty log" are different diagnoses.
     */
    fun compose(
        title: String,
        reason: String,
        crashNote: String?,
        appVersion: String,
        platform: String,
        dataDirectory: File?,
        saveDirectory: File?,
        logs: List<File>
    ): String = buildString {
        appendLine("$title could not start")
        appendLine("=".repeat("$title could not start".length))
        appendLine()
        if (appVersion.isNotBlank()) appendLine("App:      $appVersion")
        if (platform.isNotBlank()) appendLine("Device:   $platform")
        appendLine()

        appendLine("Reason")
        appendLine("------")
        appendLine(reason.trim().ifEmpty { "(none recorded)" })
        appendLine()

        // Only when there is one: an empty section would suggest a crash was
        // detected and then say nothing about it.
        if (!crashNote.isNullOrBlank()) {
            appendLine("Crash record")
            appendLine("------------")
            appendLine(crashNote.trim())
            appendLine()
        }

        appendLine("Files")
        appendLine("-----")
        appendLine("Game data: ${describeDirectory(dataDirectory)}")
        appendLine("Saves:     ${describeDirectory(saveDirectory)}")
        appendLine()

        if (logs.isEmpty()) {
            appendLine("Engine log")
            appendLine("----------")
            appendLine("(no log file found; the engine stopped before writing one)")
        }
        for (log in logs) {
            appendLine("Engine log: ${log.name}")
            appendLine("-".repeat("Engine log: ${log.name}".length))
            appendLine(tailOf(log))
        }
    }

    /**
     * The last [MAX_LOG_LINES] of [file], or an explanation of why there is none.
     *
     * Read whole and then trimmed: a log is small in practice, and seeking to the
     * end risks starting mid-way through a multi-byte character, which is the one
     * way this text could arrive at the clipboard corrupted.
     */
    fun tailOf(file: File): String {
        val text = try {
            if (!file.isFile) return "(missing: ${file.absolutePath})"
            file.readText()
        } catch (failure: Exception) {
            return "(could not be read: ${failure.javaClass.simpleName})"
        }
        if (text.isBlank()) return "(empty)"

        val lines = text.lines()
        val kept = if (lines.size > MAX_LOG_LINES) lines.takeLast(MAX_LOG_LINES) else lines
        val droppedLines = lines.size - kept.size
        // Characters are capped separately: a handful of very long lines can pass
        // the line count and still be too big to paste.
        var body = kept.joinToString("\n")
        var droppedChars = 0
        if (body.length > MAX_LOG_CHARS) {
            droppedChars = body.length - MAX_LOG_CHARS
            body = body.takeLast(MAX_LOG_CHARS)
        }
        return buildString {
            if (droppedLines > 0 || droppedChars > 0) {
                append("(trimmed: ")
                if (droppedLines > 0) append("$droppedLines earlier line(s)")
                if (droppedLines > 0 && droppedChars > 0) append(", ")
                if (droppedChars > 0) append("$droppedChars earlier character(s)")
                appendLine(")")
            }
            append(body)
        }
    }

    /**
     * Where a title keeps its files, and whether the directory is even there.
     *
     * The distinction matters: a title with no data directory was never imported,
     * which is a different fault from a game that had everything and still died.
     */
    private fun describeDirectory(directory: File?): String {
        if (directory == null) return "(unknown)"
        if (!directory.isDirectory) return "${directory.absolutePath} (missing)"
        val files = directory.listFiles().orEmpty()
        val count = files.count { it.isFile }
        val bytes = files.filter { it.isFile }.sumOf { it.length() }
        return "${directory.absolutePath} ($count files, ${bytes / 1024} KiB)"
    }

    /**
     * The logs worth attaching for a title, in the order they help most.
     *
     * Only files that exist are returned, so an absent log is stated once by
     * [compose] rather than listed as a series of misses.
     */
    fun logsFor(saveDirectory: File?, extra: File?): List<File> {
        val found = ArrayList<File>()
        if (extra != null && extra.isFile) found.add(extra)
        val directory = saveDirectory ?: return found
        for (name in LOG_NAMES) {
            val candidate = File(directory, name)
            if (candidate.isFile && found.none { it.absolutePath == candidate.absolutePath }) {
                found.add(candidate)
            }
        }
        // Anything else the engine left: a title that renamed its log still gets
        // its contents into the report instead of an empty section.
        directory.listFiles()
            ?.filter { it.isFile && (it.extension.equals("log", true) || it.extension.equals("txt", true)) }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                if (found.none { it.absolutePath == file.absolutePath }) found.add(file)
            }
        return found
    }

    /**
     * Writes [report] where [last] will find it. Best effort: never throws.
     *
     * Written to a temporary name and renamed, so a report read while another is
     * being written cannot see half of either.
     */
    fun store(filesDir: File, report: String) {
        runCatching {
            val target = File(filesDir, FILE_NAME)
            val incoming = File(filesDir, ".incoming-$FILE_NAME")
            incoming.writeText(report)
            val replaced = target.exists() && target.delete()
            if (replaced || !target.exists()) incoming.renameTo(target) else incoming.delete()
        }
    }

    /** The report from the last failure, or null when there has not been one. */
    fun last(filesDir: File): String? {
        val file = File(filesDir, FILE_NAME)
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        return text.ifBlank { null }
    }

    /**
     * The one-line version of a stored report, for the message on screen.
     *
     * The full text is what gets copied; the screen only has to say that something
     * stopped and what, so it takes the report's own reason line rather than
     * inventing a second account of it.
     */
    fun summary(report: String): String {
        val lines = report.lines()
        val reasonAt = lines.indexOfFirst { it.trim() == "Reason" }
        // The reason sits under a heading and a rule, so it is the first line below
        // the heading that is neither blank nor a rule.
        val reason = if (reasonAt >= 0) {
            lines.drop(reasonAt + 1)
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !isRuleOrHeading(it) }
        } else {
            null
        }
        // Not the headings themselves: a truncated report starts with "TH06 could
        // not start" and then a section rule, and showing "Reason" as the title
        // would tell the player nothing.
        val title = lines
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !isRuleOrHeading(it) }
            .orEmpty()
        return when {
            // A report always has a Reason section, because this app writes them.
            // Anything else is a file that was edited or truncated, and showing its
            // own first line beats a sentence that says nothing about it.
            reason.isNullOrEmpty() && title.isEmpty() ->
                "Something stopped. Tap Copy error log to get the details."
            reason.isNullOrEmpty() -> title
            title.isEmpty() -> reason
            else -> "$title. $reason"
        }
    }

    /**
     * True for a line that is structure rather than content.
     *
     * A report's section headings and their rules carry no information on their
     * own, so taking one as the reason would show the player the word "Reason"
     * instead of what went wrong.
     */
    private fun isRuleOrHeading(line: String): Boolean =
        line == "Reason" || line.all { character -> character == '-' || character == '=' }

    /**
     * Which title a report is about, as an id ("th06"), or null when it does not say.
     *
     * A report's first line is always "<title> could not start", and the title there is
     * the display name the game activity passed in. Read back rather than stored beside
     * the file: the report is the thing that survives a crash, so it has to carry its own
     * subject instead of relying on a separate file that could be missing or stale.
     *
     * Matched against the titles this build knows, because a report can also be about an
     * engine that is no longer installed.
     */
    fun gameOf(report: String): String? {
        val heading = report.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        // The heading is "<NAME> could not start", so the title is followed by a space.
        // Requiring it keeps a hypothetical "TH060" from matching TH06.
        for (game in listOf("th06", "th07", "th075", "th08", "th09", "th095", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th18", "th19", "th20")) {
            if (heading.startsWith(game, ignoreCase = true) &&
                heading.getOrNull(game.length) == ' '
            ) {
                return game
            }
        }
        return null
    }

    /**
     * Whether the launcher should offer to copy a report right now.
     *
     * Only when the report on hand is the one for the message on screen. A report is
     * built in the background, so it can arrive a moment after a *later* message has
     * replaced the failure — copying then would hand over a log for a crash the
     * player is no longer looking at, which is worse than no button.
     *
     * Checked by content rather than by a flag, because a flag cannot express "the
     * same failure": the message is the only thing that says which one is meant.
     */
    fun shouldOffer(message: String, report: String?): Boolean {
        if (message.isBlank() || report.isNullOrBlank()) return false
        // The message is a sentence built from the report's own reason, so a
        // substring test in either direction identifies the same failure.
        val shown = message.trim()
        return report.contains(shown) || shown.contains(summary(report))
    }
}
