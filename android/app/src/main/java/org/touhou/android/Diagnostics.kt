package org.touhou.android

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * The crash-diagnostics core: incident records, classification, bounded on-disk
 * storage and the versioned JSON export document.
 *
 * This file is deliberately free of Android types so the rules can be unit
 * tested on the JVM (see DiagnosticsTest): which category an incident lands in,
 * how the 10 MB store trims itself, and that every export is valid JSON with
 * the promised schema. The Android glue (handlers, lifecycle hooks, the
 * Storage Access Framework picker) lives in CrashDiagnostics.kt.
 *
 * Collection is opt-in through Developer Mode only: nothing here runs unless
 * CrashDiagnostics.install found developer mode unlocked. The store caps
 * itself at [DiagnosticStore.MAX_TOTAL_BYTES] and trims lowest-priority,
 * oldest incidents first, so diagnostics can never grow without bound.
 */

/** What kind of failure an incident was. Honest categories, never forced. */
internal enum class IncidentCategory {
    APP_EXCEPTION,
    NATIVE_CRASH,
    ENGINE_INITIALIZATION_FAILURE,
    GAME_LAUNCH_FAILURE,
    GAME_PROCESS_TERMINATED,
    GRAPHICS_INITIALIZATION_FAILURE,
    JNI_FAILURE,
    RESOURCE_LOADING_FAILURE,
    UPDATE_CHECK_FAILURE,
    STORAGE_FAILURE,
    UNKNOWN_FAILURE,
}

/**
 * One recorded incident. Optional fields stay null when the information was
 * not available at capture time; they are omitted (or null) in JSON rather
 * than filled with invented values.
 */
internal data class DiagnosticIncident(
    val id: String,
    val timestampMs: Long,
    val category: IncidentCategory,
    /** "high", "medium" or "low": how sure the classifier is. */
    val confidence: String,
    val summary: String,
    val exceptionType: String? = null,
    val message: String? = null,
    val stackTrace: List<String> = emptyList(),
    val causeChain: List<String> = emptyList(),
    val threadName: String? = null,
    /** Every thread's stack at capture ("== thread 'x' ==" headers + frames). */
    val threadDump: List<String> = emptyList(),
    val nativeSignal: String? = null,
    val nativeBacktrace: List<String> = emptyList(),
    val lastOperation: String? = null,
    val launchStage: String? = null,
    val gameId: String? = null,
    val gameTitle: String? = null,
    val engineId: String? = null,
    val gameLanguage: String? = null,
    val thcrapEnabled: Boolean? = null,
    val appVersion: String? = null,
    val versionCode: Long? = null,
    val buildType: String? = null,
    /** Short git SHA of the build that captured this incident (BuildConfig.BUILD_SHA). */
    val buildSha: String? = null,
    val androidVersion: String? = null,
    val apiLevel: Int? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val architecture: String? = null,
    val processUptimeMs: Long? = null,
    val availableMemoryMb: Long? = null,
    val totalMemoryMb: Long? = null,
    val logs: List<String> = emptyList(),
) {
    /** Retention priority: lower is kept longer when the store must trim. */
    val retentionRank: Int
        get() = when (category) {
            IncidentCategory.NATIVE_CRASH, IncidentCategory.APP_EXCEPTION -> 0
            IncidentCategory.ENGINE_INITIALIZATION_FAILURE,
            IncidentCategory.GAME_LAUNCH_FAILURE -> 1
            IncidentCategory.GRAPHICS_INITIALIZATION_FAILURE,
            IncidentCategory.JNI_FAILURE,
            IncidentCategory.RESOURCE_LOADING_FAILURE,
            IncidentCategory.STORAGE_FAILURE -> 2
            IncidentCategory.GAME_PROCESS_TERMINATED -> 3
            else -> 4
        }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}

/** Device/application facts captured with an incident or an export. */
internal data class DeviceSnapshot(
    val manufacturer: String?,
    val model: String?,
    val androidVersion: String?,
    val apiLevel: Int?,
    val architecture: String?,
    val availableMemoryMb: Long?,
    val totalMemoryMb: Long?,
    val processUptimeMs: Long?,
    // Richer build/display/memory facts, captured best-effort at export time.
    // All defaulted null so older call sites and stored JSON stay valid.
    val board: String? = null,
    val brand: String? = null,
    val deviceCodename: String? = null,
    val product: String? = null,
    val hardware: String? = null,
    val buildFingerprint: String? = null,
    val buildId: String? = null,
    val supportedAbis: String? = null,
    val displayWidthPx: Int? = null,
    val displayHeightPx: Int? = null,
    val densityDpi: Int? = null,
    val refreshRateHz: Float? = null,
    val lowRamDevice: Boolean? = null,
    val memoryClassMb: Int? = null,
    val largeMemoryClassMb: Int? = null,
    val availableProcessors: Int? = null,
    val processIs64Bit: Boolean? = null,
    val freeStorageMb: Long? = null,
    val batteryLevelPercent: Int? = null,
    val batteryCharging: Boolean? = null,
    val locale: String? = null,
    val timezone: String? = null,
    val targetSdk: Int? = null,
    val minSdk: Int? = null,
    val firstInstallTimeMs: Long? = null,
    val lastUpdateTimeMs: Long? = null,
    val installerPackage: String? = null,
    val debuggable: Boolean? = null,
)

/** A game launch that is (or was) in flight at export time: the native
 * stage trail read live from disk plus the watchdog marker. A HANG leaves
 * no incident -- this section is how an export still says where the
 * engine stopped. */
internal data class LiveLaunch(
    val gameId: String?,
    val stage: String?,
    val pendingStage: String?,
    val markerAgeMs: Long?,
)

/** A launch marker left behind while a game runs. Its survival past a clean
 * exit is how process death is detected on the next start. The snapshot
 * fields capture the launch-time device state: an incident finalized after
 * process death is written by the NEXT process, whose own uptime/memory
 * would describe the relaunch, not the dying launch. */
internal data class PendingLaunch(
    val gameId: String?,
    val gameTitle: String?,
    val engineId: String?,
    val stage: String?,
    val startedAtMs: Long,
    val processUptimeMs: Long? = null,
    val availableMemoryMb: Long? = null,
    val totalMemoryMb: Long? = null,
)

/**
 * Rules that assign an incident to a category. Each rule returns a
 * confidence so the UI/export can tell a certain JNI link failure from a
 * guess. Anything unrecognized stays UNKNOWN_FAILURE rather than being
 * dressed up as a precise diagnosis.
 */
internal object IncidentClassifier {

    fun fromThrowable(error: Throwable, stage: String?): Pair<IncidentCategory, String> {
        var cursor: Throwable? = error
        while (cursor != null) {
            if (cursor is UnsatisfiedLinkError || cursor is NoSuchMethodError || cursor is NoSuchFieldError) {
                return IncidentCategory.JNI_FAILURE to "high"
            }
            cursor = cursor.cause
        }
        val stageText = stage.orEmpty().lowercase(Locale.ROOT)
        val trace = error.stackTraceToString().lowercase(Locale.ROOT)
        return when {
            "graphics" in stageText || "opengl" in trace || "egl" in trace ||
                "sdl_gl" in trace ->
                IncidentCategory.GRAPHICS_INITIALIZATION_FAILURE to "medium"
            "jni" in stageText || "native" in stageText ->
                IncidentCategory.JNI_FAILURE to "medium"
            else -> IncidentCategory.APP_EXCEPTION to "high"
        }
    }

    /** A human-readable launch refusal from a game activity or validation. */
    fun fromLaunchFailure(reason: String): Pair<IncidentCategory, String> {
        val text = reason.lowercase(Locale.ROOT)
        return when {
            "native libraries could not be loaded" in text || "unsatisfiedlinkerror" in text ||
                "jni" in text ->
                IncidentCategory.JNI_FAILURE to "high"
            "carries no" in text && "engine" in text ->
                IncidentCategory.ENGINE_INITIALIZATION_FAILURE to "high"
            "engine could not start" in text ->
                IncidentCategory.ENGINE_INITIALIZATION_FAILURE to "medium"
            "could not open it" in text || "could not be opened" in text ||
                "storage could not be prepared" in text ->
                IncidentCategory.RESOURCE_LOADING_FAILURE to "high"
            "graphics" in text ->
                IncidentCategory.GRAPHICS_INITIALIZATION_FAILURE to "medium"
            "needs" in text && "import" in text ->
                IncidentCategory.RESOURCE_LOADING_FAILURE to "medium"
            else -> IncidentCategory.GAME_LAUNCH_FAILURE to "medium"
        }
    }

    /** The backend signal-handler file (`modern-crash.txt`): first line names the signal. */
    fun fromNativeCrash(lines: List<String>): Pair<IncidentCategory, String> =
        if (lines.any { it.startsWith("signal=") }) {
            IncidentCategory.NATIVE_CRASH to "high"
        } else {
            IncidentCategory.UNKNOWN_FAILURE to "medium"
        }
}

/**
 * Replaces absolute paths that identify the install (the app's filesDir)
 * with a stable token, so an exported report never carries the device
 * owner's directory layout or username.
 */
internal object DiagnosticScrubber {
    fun scrub(text: String, roots: List<String>): String {
        var result = text
        for (root in roots) {
            if (root.isNotBlank()) result = result.replace(root, "<app-files>")
        }
        return result
    }

    fun scrubLines(lines: List<String>, roots: List<String>): List<String> =
        lines.map { scrub(it, roots) }
}

/**
 * The versioned JSON writing rules. Written by hand (not org.json) so the
 * output is byte-stable: same field order, same escaping, truncation marks
 * loss instead of silently cutting text. Reading back uses org.json, which
 * the stored-incident files already rely on.
 */
internal object DiagnosticsJson {

    const val SCHEMA_VERSION = 2
    const val MAX_STACK_LINES = 200
    const val MAX_BACKTRACE_LINES = 200
    const val MAX_LOG_LINES = 400
    const val MAX_THREAD_DUMP_LINES = 300
    const val MAX_LINE_CHARS = 1000
    /** Hard ceiling for one written export file: 10 MB of UTF-8 JSON. */
    const val MAX_EXPORT_BYTES: Long = 10L * 1024L * 1024L

    /**
     * Per-export line budgets. The export document shrinks these (newest
     * incident first, oldest dropped) until the whole file fits
     * [MAX_EXPORT_BYTES], so a pathological store can never produce an
     * over-cap export; loss is reported in the report object, not hidden.
     */
    internal data class LineCaps(
        val stackLines: Int,
        val backtraceLines: Int,
        val logLines: Int,
        val threadDumpLines: Int,
        val causeLines: Int,
        val lineChars: Int,
    ) {
        fun scaled(factor: Double): LineCaps = LineCaps(
            stackLines = (stackLines * factor).toInt().coerceAtLeast(0),
            backtraceLines = (backtraceLines * factor).toInt().coerceAtLeast(0),
            logLines = (logLines * factor).toInt().coerceAtLeast(0),
            threadDumpLines = (threadDumpLines * factor).toInt().coerceAtLeast(0),
            causeLines = (causeLines * factor).toInt().coerceAtLeast(0),
            lineChars = (lineChars * factor).toInt().coerceAtLeast(200),
        )

        companion object {
            val FULL = LineCaps(
                MAX_STACK_LINES, MAX_BACKTRACE_LINES, MAX_LOG_LINES,
                MAX_THREAD_DUMP_LINES, MAX_LOG_LINES, MAX_LINE_CHARS,
            )
            val MINIMAL = LineCaps(10, 10, 0, 0, 10, 200)
        }
    }

    fun iso8601(timestampMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(timestampMs))

    fun escape(value: String): String {
        val out = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        out.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        return out.toString()
    }

    fun quoted(value: String?): String =
        if (value == null) "null" else "\"" + escape(value) + "\""

    private fun boolOrNull(value: Boolean?): String = value?.toString() ?: "null"

    private fun truncatedLines(lines: List<String>, maxLines: Int, lineChars: Int): List<String> {
        val capped = lines.take(maxLines).map { line ->
            if (line.length > lineChars) line.take(lineChars) + "…[line truncated]" else line
        }
        return if (lines.size > maxLines) {
            capped + "…[truncated: ${lines.size - maxLines} more line(s) omitted]"
        } else {
            capped
        }
    }

    private fun stringArray(lines: List<String>, maxLines: Int, lineChars: Int): String =
        truncatedLines(lines, maxLines, lineChars).joinToString(prefix = "[", postfix = "]") { quoted(it) }

    private fun utf8Size(text: String): Long = text.toByteArray(Charsets.UTF_8).size.toLong()

    /** One incident as a JSON object. Stable field order; nulls stay null. */
    fun incidentObject(incident: DiagnosticIncident, caps: LineCaps = LineCaps.FULL): String {
        val fields = mutableListOf<String>()
        fun add(name: String, raw: String) {
            fields += "\"$name\":$raw"
        }
        add("id", quoted(incident.id))
        add("timestamp", quoted(iso8601(incident.timestampMs)))
        add("timestampMs", incident.timestampMs.toString())
        add("category", quoted(incident.category.name))
        add("confidence", quoted(incident.confidence))
        add("summary", quoted(incident.summary))
        val failure = mutableListOf<String>()
        failure += "\"exceptionType\":${quoted(incident.exceptionType)}"
        failure += "\"message\":${quoted(incident.message)}"
        failure += "\"stackTrace\":${stringArray(incident.stackTrace, caps.stackLines, caps.lineChars)}"
        failure += "\"causeChain\":${stringArray(incident.causeChain, caps.causeLines, caps.lineChars)}"
        failure += "\"threadName\":${quoted(incident.threadName)}"
        failure += "\"threadDump\":${stringArray(incident.threadDump, caps.threadDumpLines, caps.lineChars)}"
        failure += "\"nativeSignal\":${quoted(incident.nativeSignal)}"
        failure += "\"nativeBacktrace\":${stringArray(incident.nativeBacktrace, caps.backtraceLines, caps.lineChars)}"
        failure += "\"lastOperation\":${quoted(incident.lastOperation)}"
        failure += "\"launchStage\":${quoted(incident.launchStage)}"
        add("failure", failure.joinToString(prefix = "{", postfix = "}"))
        val game = mutableListOf<String>()
        game += "\"id\":${quoted(incident.gameId)}"
        game += "\"title\":${quoted(incident.gameTitle)}"
        game += "\"engine\":${quoted(incident.engineId)}"
        game += "\"gameLanguage\":${quoted(incident.gameLanguage)}"
        game += "\"thcrapEnabled\":${incident.thcrapEnabled?.toString() ?: "null"}"
        add("game", game.joinToString(prefix = "{", postfix = "}"))
        val app = mutableListOf<String>()
        app += "\"version\":${quoted(incident.appVersion)}"
        app += "\"versionCode\":${incident.versionCode?.toString() ?: "null"}"
        app += "\"buildType\":${quoted(incident.buildType)}"
        app += "\"buildSha\":${quoted(incident.buildSha)}"
        add("application", app.joinToString(prefix = "{", postfix = "}"))
        val device = mutableListOf<String>()
        device += "\"manufacturer\":${quoted(incident.manufacturer)}"
        device += "\"model\":${quoted(incident.model)}"
        device += "\"androidVersion\":${quoted(incident.androidVersion)}"
        device += "\"apiLevel\":${incident.apiLevel?.toString() ?: "null"}"
        device += "\"architecture\":${quoted(incident.architecture)}"
        device += "\"processUptimeMs\":${incident.processUptimeMs?.toString() ?: "null"}"
        device += "\"availableMemoryMb\":${incident.availableMemoryMb?.toString() ?: "null"}"
        device += "\"totalMemoryMb\":${incident.totalMemoryMb?.toString() ?: "null"}"
        add("device", device.joinToString(prefix = "{", postfix = "}"))
        add("logs", stringArray(incident.logs, caps.logLines, caps.lineChars))
        return fields.joinToString(prefix = "{", postfix = "}")
    }

    private fun deviceObject(device: DeviceSnapshot?): String {
        val dev = mutableListOf<String>()
        dev += "\"manufacturer\":${quoted(device?.manufacturer)}"
        dev += "\"model\":${quoted(device?.model)}"
        dev += "\"androidVersion\":${quoted(device?.androidVersion)}"
        dev += "\"apiLevel\":${device?.apiLevel?.toString() ?: "null"}"
        dev += "\"architecture\":${quoted(device?.architecture)}"
        dev += "\"processUptimeMs\":${device?.processUptimeMs?.toString() ?: "null"}"
        dev += "\"availableMemoryMb\":${device?.availableMemoryMb?.toString() ?: "null"}"
        dev += "\"totalMemoryMb\":${device?.totalMemoryMb?.toString() ?: "null"}"
        dev += "\"board\":${quoted(device?.board)}"
        dev += "\"brand\":${quoted(device?.brand)}"
        dev += "\"deviceCodename\":${quoted(device?.deviceCodename)}"
        dev += "\"product\":${quoted(device?.product)}"
        dev += "\"hardware\":${quoted(device?.hardware)}"
        dev += "\"buildFingerprint\":${quoted(device?.buildFingerprint)}"
        dev += "\"buildId\":${quoted(device?.buildId)}"
        dev += "\"supportedAbis\":${quoted(device?.supportedAbis)}"
        dev += "\"displayWidthPx\":${device?.displayWidthPx?.toString() ?: "null"}"
        dev += "\"displayHeightPx\":${device?.displayHeightPx?.toString() ?: "null"}"
        dev += "\"densityDpi\":${device?.densityDpi?.toString() ?: "null"}"
        dev += "\"refreshRateHz\":${device?.refreshRateHz?.toString() ?: "null"}"
        dev += "\"lowRamDevice\":${boolOrNull(device?.lowRamDevice)}"
        dev += "\"memoryClassMb\":${device?.memoryClassMb?.toString() ?: "null"}"
        dev += "\"largeMemoryClassMb\":${device?.largeMemoryClassMb?.toString() ?: "null"}"
        dev += "\"availableProcessors\":${device?.availableProcessors?.toString() ?: "null"}"
        dev += "\"processIs64Bit\":${boolOrNull(device?.processIs64Bit)}"
        dev += "\"freeStorageMb\":${device?.freeStorageMb?.toString() ?: "null"}"
        dev += "\"batteryLevelPercent\":${device?.batteryLevelPercent?.toString() ?: "null"}"
        dev += "\"batteryCharging\":${boolOrNull(device?.batteryCharging)}"
        dev += "\"locale\":${quoted(device?.locale)}"
        dev += "\"timezone\":${quoted(device?.timezone)}"
        dev += "\"targetSdk\":${device?.targetSdk?.toString() ?: "null"}"
        dev += "\"minSdk\":${device?.minSdk?.toString() ?: "null"}"
        dev += "\"firstInstallTimeMs\":${device?.firstInstallTimeMs?.toString() ?: "null"}"
        dev += "\"lastUpdateTimeMs\":${device?.lastUpdateTimeMs?.toString() ?: "null"}"
        dev += "\"installerPackage\":${quoted(device?.installerPackage)}"
        dev += "\"debuggable\":${boolOrNull(device?.debuggable)}"
        return dev.joinToString(prefix = "{", postfix = "}")
    }

    /**
     * The whole export document (schemaVersion 2), guaranteed to serialize
     * to at most [maxBytes] UTF-8 bytes. Incidents are newest-first; when
     * the budget runs out, older incidents are omitted (counted in the
     * report), the newest incident's line caps shrink, and the recent-log
     * tail gives way last. [recentLogs] are the app's own diagnostic log
     * lines, newest last.
     */
    fun exportDocument(
        incidents: List<DiagnosticIncident>,
        appName: String,
        appVersion: String?,
        versionCode: Long?,
        buildType: String?,
        device: DeviceSnapshot?,
        generatedAtMs: Long,
        buildSha: String? = null,
        recentLogs: List<String> = emptyList(),
        liveLaunch: List<LiveLaunch> = emptyList(),
        maxBytes: Long = MAX_EXPORT_BYTES,
    ): String {
        val sorted = incidents.sortedByDescending { it.timestampMs }

        fun assemble(
            included: List<DiagnosticIncident>,
            caps: LineCaps,
            logs: List<String>,
            omitted: Int,
            truncated: Boolean,
        ): String {
            val report = mutableListOf<String>()
            report += "\"reportId\":${quoted(DiagnosticIncident.newId())}"
            report += "\"createdAt\":${quoted(iso8601(generatedAtMs))}"
            report += "\"incidentCount\":${included.size}"
            report += "\"incidentsStored\":${sorted.size}"
            report += "\"incidentsOmitted\":$omitted"
            report += "\"exportTruncated\":$truncated"
            report += "\"maxExportBytes\":$maxBytes"
            val fields = mutableListOf<String>()
            fields += "\"schemaVersion\":$SCHEMA_VERSION"
            fields += "\"report\":${report.joinToString(prefix = "{", postfix = "}")}"
            val app = mutableListOf<String>()
            app += "\"name\":${quoted(appName)}"
            app += "\"version\":${quoted(appVersion)}"
            app += "\"versionCode\":${versionCode?.toString() ?: "null"}"
            app += "\"buildType\":${quoted(buildType)}"
            app += "\"buildSha\":${quoted(buildSha)}"
            fields += "\"application\":${app.joinToString(prefix = "{", postfix = "}")}"
            fields += "\"device\":${deviceObject(device)}"
            val body = included.joinToString(separator = ",") { incidentObject(it, caps) }
            fields += "\"incidents\":[$body]"
            val logBody = logs.joinToString(separator = ",") { quoted(it) }
            fields += "\"recentLogs\":[$logBody]"
            val liveBody = liveLaunch.joinToString(separator = ",") { entry ->
                "{\"gameId\":${quoted(entry.gameId)}," +
                    "\"stage\":${quoted(entry.stage)}," +
                    "\"pendingStage\":${quoted(entry.pendingStage)}," +
                    "\"markerAgeMs\":${entry.markerAgeMs?.toString() ?: "null"}}"
            }
            fields += "\"liveLaunch\":[$liveBody]"
            return fields.joinToString(prefix = "{", postfix = "}")
        }

        val skeletonBytes = utf8Size(assemble(emptyList(), LineCaps.FULL, emptyList(), sorted.size, sorted.isNotEmpty()))
        val logReserve = if (recentLogs.isEmpty()) 0L else minOf(600_000L, maxBytes / 8)
        var budget = (maxBytes - skeletonBytes - logReserve - 4096L).coerceAtLeast(0L)

        val included = mutableListOf<DiagnosticIncident>()
        var caps = LineCaps.FULL
        var truncated = false
        var used = 0L
        for (incident in sorted) {
            val cost = utf8Size(incidentObject(incident, caps)) + 1L
            if (used + cost <= budget) {
                included += incident
                used += cost
            } else {
                truncated = true
                break
            }
        }
        if (included.isEmpty() && sorted.isNotEmpty()) {
            // The newest incident alone busts the budget: shrink line caps
            // until it fits, so the most important record is never dropped
            // whole. MINIMAL is the floor; if even that cannot fit, the
            // final guard below drops it rather than breaking the cap.
            val newest = sorted.first()
            var factor = 0.5
            var placed = false
            while (factor >= 0.03 && !placed) {
                val shrunk = LineCaps.FULL.scaled(factor)
                if (utf8Size(incidentObject(newest, shrunk)) + 1L <= budget) {
                    included += newest
                    caps = shrunk
                    placed = true
                }
                factor /= 2.0
            }
            if (!placed) {
                included += newest
                caps = LineCaps.MINIMAL
            }
            truncated = true
        }
        var omitted = sorted.size - included.size

        // Recent-log tail fills whatever budget remains, newest lines first.
        val pickedLogs = mutableListOf<String>()
        var logBudget = (maxBytes - utf8Size(assemble(included, caps, emptyList(), omitted, truncated)) - 1024L)
            .coerceAtLeast(0L)
        var droppedLogs = 0
        for (line in recentLogs.asReversed()) {
            val capped = if (line.length > 500) line.take(500) + "…[line truncated]" else line
            val cost = utf8Size(capped) + 3L
            if (cost <= logBudget) {
                pickedLogs += capped
                logBudget -= cost
            } else {
                droppedLogs++
                break
            }
        }
        pickedLogs.reverse()
        if (droppedLogs > 0) truncated = true

        var document = assemble(included, caps, pickedLogs, omitted, truncated)
        // Absolute guard: the estimates above should already fit, but the
        // 10 MB promise to the user is not left to arithmetic. Shed the
        // oldest log line, then the oldest incident, until it fits.
        var guard = 0
        while (utf8Size(document) > maxBytes && guard < 64) {
            guard++
            when {
                pickedLogs.isNotEmpty() -> pickedLogs.removeAt(0)
                included.isNotEmpty() -> {
                    included.removeAt(included.size - 1)
                    omitted = sorted.size - included.size
                }
                else -> break
            }
            document = assemble(included, caps, pickedLogs, omitted, true)
        }
        return document
    }
}

/**
 * Bounded on-disk incident store: one JSON file per incident under
 * `<root>/incidents/`, written atomically (temp file + rename), plus one
 * pending-launch marker. Total size never exceeds the cap: when a write
 * would pass it, the lowest-retention-rank, oldest incidents are removed
 * first. A single oversized incident is truncated in JSON form and, as a
 * last resort, refused rather than stored over the limit.
 */
internal class DiagnosticStore(
    private val root: File,
    private val maxBytes: Long = MAX_TOTAL_BYTES,
) {
    private val dir: File = File(root, "incidents")
    private val pendingFile: File = File(root, "pending-launch.json")

    /** Persists [incident]. Returns false when even the trimmed store cannot hold it. */
    @Synchronized
    fun record(incident: DiagnosticIncident): Boolean {
        val bytes = DiagnosticsJson.incidentObject(incident).toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > maxBytes) return false
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val target = File(dir, incident.id + ".json")
            val incoming = File(dir, "." + incident.id + ".incoming")
            incoming.writeBytes(bytes)
            if (!incoming.renameTo(target)) {
                incoming.delete()
                target.writeBytes(bytes)
            }
            enforceLimitsLocked()
            return true
        } catch (failure: IOException) {
            return false
        }
    }

    @Synchronized
    fun loadAll(): List<DiagnosticIncident> {
        val files = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") && !it.name.startsWith(".") }
        return files.mapNotNull { file ->
            try {
                parseIncident(JSONObject(file.readText(Charsets.UTF_8)))
            } catch (failure: Exception) {
                null
            }
        }.sortedByDescending { it.timestampMs }
    }

    @Synchronized
    fun clear() {
        dir.listFiles().orEmpty().forEach { it.delete() }
    }

    @Synchronized
    fun totalBytes(): Long =
        dir.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    /** Removes lowest-rank, oldest incidents until the store fits the cap. */
    @Synchronized
    fun enforceLimits() = enforceLimitsLocked()

    private fun enforceLimitsLocked() {
        var total = totalBytes()
        if (total <= maxBytes) return
        val stored = loadAll()
        // Worst first: highest rank number (kept least), then oldest.
        val victims = stored.sortedWith(
            compareByDescending<DiagnosticIncident> { it.retentionRank }
                .thenBy { it.timestampMs }
        )
        for (victim in victims) {
            if (total <= maxBytes) break
            val file = File(dir, victim.id + ".json")
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    // ── pending-launch marker ──────────────────────────────────────────

    @Synchronized
    fun writePending(pending: PendingLaunch) {
        try {
            if (!root.isDirectory) root.mkdirs()
            val text = "{" +
                "\"gameId\":${DiagnosticsJson.quoted(pending.gameId)}," +
                "\"gameTitle\":${DiagnosticsJson.quoted(pending.gameTitle)}," +
                "\"engineId\":${DiagnosticsJson.quoted(pending.engineId)}," +
                "\"stage\":${DiagnosticsJson.quoted(pending.stage)}," +
                "\"startedAtMs\":${pending.startedAtMs}," +
                "\"processUptimeMs\":${pending.processUptimeMs ?: "null"}," +
                "\"availableMemoryMb\":${pending.availableMemoryMb ?: "null"}," +
                "\"totalMemoryMb\":${pending.totalMemoryMb ?: "null"}" +
                "}"
            val incoming = File(root, ".pending-launch.incoming")
            incoming.writeText(text, Charsets.UTF_8)
            if (!incoming.renameTo(pendingFile)) {
                incoming.delete()
                pendingFile.writeText(text, Charsets.UTF_8)
            }
        } catch (failure: Exception) {
            // Losing the marker only loses watchdog coverage for this launch.
        }
    }

    @Synchronized
    fun readPending(): PendingLaunch? {
        if (!pendingFile.isFile) return null
        return try {
            val json = JSONObject(pendingFile.readText(Charsets.UTF_8))
            PendingLaunch(
                gameId = json.optStringOrNull("gameId"),
                gameTitle = json.optStringOrNull("gameTitle"),
                engineId = json.optStringOrNull("engineId"),
                stage = json.optStringOrNull("stage"),
                startedAtMs = json.optLong("startedAtMs", 0L),
                processUptimeMs = json.optLongOrNull("processUptimeMs"),
                availableMemoryMb = json.optLongOrNull("availableMemoryMb"),
                totalMemoryMb = json.optLongOrNull("totalMemoryMb"),
            )
        } catch (failure: Exception) {
            null
        }
    }

    @Synchronized
    fun clearPending() {
        pendingFile.delete()
    }

    /** Advances the marker's stage in place, keeping every other field. No-op
     * when no launch is pending (the marker is the watchdog record; writing a
     * stage without one would resurrect a finished launch). */
    @Synchronized
    fun updatePendingStage(stage: String) {
        val pending = readPending() ?: return
        writePending(pending.copy(stage = stage.take(80)))
    }

    companion object {
        /** Hard ceiling for all diagnostic storage: 10 MB, never exceeded. */
        const val MAX_TOTAL_BYTES: Long = 10L * 1024L * 1024L
    }
}

private fun JSONObject.optStringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotEmpty() } else null

private fun JSONObject.optLongOrNull(name: String): Long? =
    if (has(name) && !isNull(name)) optLong(name) else null

private fun JSONObject.optIntOrNull(name: String): Int? =
    if (has(name) && !isNull(name)) optInt(name) else null

private fun JSONObject.stringList(name: String): List<String> {
    val array: JSONArray = optJSONArray(name) ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        array.optString(index).takeIf { it.isNotEmpty() }
    }
}

internal fun parseIncident(json: JSONObject): DiagnosticIncident {
    val failure = json.optJSONObject("failure") ?: JSONObject()
    val game = json.optJSONObject("game") ?: JSONObject()
    val app = json.optJSONObject("application") ?: JSONObject()
    val device = json.optJSONObject("device") ?: JSONObject()
    val category = try {
        IncidentCategory.valueOf(json.optString("category", IncidentCategory.UNKNOWN_FAILURE.name))
    } catch (failure2: IllegalArgumentException) {
        IncidentCategory.UNKNOWN_FAILURE
    }
    return DiagnosticIncident(
        id = json.optString("id").ifBlank { DiagnosticIncident.newId() },
        timestampMs = json.optLong("timestampMs", 0L),
        category = category,
        confidence = json.optString("confidence", "low"),
        summary = json.optString("summary"),
        exceptionType = failure.optStringOrNull("exceptionType"),
        message = failure.optStringOrNull("message"),
        stackTrace = failure.stringList("stackTrace"),
        causeChain = failure.stringList("causeChain"),
        threadName = failure.optStringOrNull("threadName"),
        threadDump = failure.stringList("threadDump"),
        nativeSignal = failure.optStringOrNull("nativeSignal"),
        nativeBacktrace = failure.stringList("nativeBacktrace"),
        lastOperation = failure.optStringOrNull("lastOperation"),
        launchStage = failure.optStringOrNull("launchStage"),
        gameId = game.optStringOrNull("id"),
        gameTitle = game.optStringOrNull("title"),
        engineId = game.optStringOrNull("engine"),
        gameLanguage = game.optStringOrNull("gameLanguage"),
        thcrapEnabled = if (game.has("thcrapEnabled") && !game.isNull("thcrapEnabled")) {
            game.optBoolean("thcrapEnabled")
        } else {
            null
        },
        appVersion = app.optStringOrNull("version"),
        versionCode = app.optLongOrNull("versionCode"),
        buildType = app.optStringOrNull("buildType"),
        buildSha = app.optStringOrNull("buildSha"),
        androidVersion = device.optStringOrNull("androidVersion"),
        apiLevel = device.optIntOrNull("apiLevel"),
        manufacturer = device.optStringOrNull("manufacturer"),
        model = device.optStringOrNull("model"),
        architecture = device.optStringOrNull("architecture"),
        processUptimeMs = device.optLongOrNull("processUptimeMs"),
        availableMemoryMb = device.optLongOrNull("availableMemoryMb"),
        totalMemoryMb = device.optLongOrNull("totalMemoryMb"),
        logs = json.stringList("logs"),
    )
}
