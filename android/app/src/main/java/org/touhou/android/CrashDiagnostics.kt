package org.touhou.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import java.util.TimeZone
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * Android-facing diagnostics: installs the uncaught-exception capture,
 * tracks the last operation/stage, runs the launch watchdog and ingests
 * native crash files.
 *
 * Everything here is gated on Developer Mode. [install] is a no-op unless
 * the user explicitly unlocked developer mode in Settings (seven taps on
 * the version text); the pre-existing minimal CrashHandler in MainActivity
 * keeps working either way, and when diagnostics is off the only change is
 * that this object stays disabled and writes nothing.
 *
 * Failure discipline: every entry point swallows its own failures. A broken
 * diagnostic write must never become a second crash, and the uncaught
 * handler always chains to the previous handler with the original
 * throwable untouched.
 */
internal object CrashDiagnostics {

    @Volatile
    private var enabled = false

    @Volatile
    private var lastOperation: String? = null

    @Volatile
    private var lastStage: String? = null

    @Volatile
    private var appContext: Context? = null

    private var store: DiagnosticStore? = null
    private var filesRoot: File? = null
    private val processStartedUptimeMs: Long = SystemClock.uptimeMillis()
    private const val APP_LOG_MAX_BYTES: Long = 512L * 1024L
    private const val APP_LOG_TAIL_LINES = 1500
    private val recordingGuard = AtomicBoolean(false)
    private val appLogLock = Any()
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "crash-diagnostics").apply { isDaemon = true }
    }

    /** Handler scopes can install so a coroutine failure becomes an incident
     * instead of vanishing. Active only while diagnostics is enabled. */
    val coroutineExceptionHandler = CoroutineExceptionHandler { _, error ->
        if (enabled) {
            runCatching { recordThrowable(error, lastStage) }
        }
    }

    fun isEnabled(): Boolean = enabled

    /**
     * Turns collection on, but only when Developer Mode is unlocked. Safe to
     * call repeatedly (activity recreation, unlock tap): later calls no-op.
     */
    fun install(context: Context) {
        if (enabled) return
        val prefs = context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)
        if (!TouchPreferences.isDeveloperMode(prefs)) return
        enabled = true
        appContext = context.applicationContext
        filesRoot = context.filesDir
        store = DiagnosticStore(File(context.filesDir, "diagnostics"))
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (recordingGuard.compareAndSet(false, true)) {
                try {
                    recordThrowableNow(error)
                } catch (failure: Throwable) {
                    // Never let reporting replace the crash being reported.
                } finally {
                    recordingGuard.set(false)
                }
            }
            previous?.uncaughtException(thread, error)
        }
        logEvent("diagnostics installed buildSha=" + (buildSha() ?: "<none>"))
        // Process-restart finalization: a marker that survived means the
        // previous process ended mid-launch or mid-game.
        writer.submit {
            runCatching {
                val ingested = ingestNativeCrashFiles()
                finalizePendingLaunch(ingested)
            }
        }
    }

    fun markOperation(operation: String) {
        val value = operation.take(160)
        if (value != lastOperation) {
            lastOperation = value
            logEvent("op: $value")
        }
    }

    fun markStage(stage: String) {
        val value = stage.take(80)
        lastStage = value
        // Persisted, not just remembered: if the process dies on a signal the
        // volatile copy dies with it, and the watchdog would otherwise report
        // the launch-time stage ("validation") for every native death.
        runCatching { store?.updatePendingStage(value) }
    }

    /**
     * Records that a game launch is starting. The pending marker is written
     * synchronously (one tiny file) because it is the watchdog record: if
     * either process dies, the next start finalizes it as an incident.
     */
    fun beginGameLaunch(gameId: String, gameTitle: String, engineId: String, stage: String) {
        if (!enabled) return
        lastStage = stage
        logEvent("launch begin game=$gameId title=$gameTitle stage=$stage")
        runCatching {
            // The snapshot rides along in the marker: if the process dies, the
            // watchdog incident is finalized by the NEXT process, and lending
            // it that process's uptime/memory would describe the relaunch,
            // not the dying launch.
            val snapshot = deviceSnapshot()
            store?.writePending(
                PendingLaunch(
                    gameId = gameId,
                    gameTitle = gameTitle,
                    engineId = engineId,
                    stage = stage,
                    startedAtMs = System.currentTimeMillis(),
                    processUptimeMs = uptimeMs(),
                    availableMemoryMb = snapshot.memory?.availMb,
                    totalMemoryMb = snapshot.memory?.totalMb,
                )
            )
        }
    }

    /** The game activity finished normally (or the launcher simply resumed
     * with nothing launched): the watchdog marker no longer means anything. */
    fun endGameLaunchClean() {
        if (!enabled) return
        runCatching { store?.clearPending() }
    }

    /**
     * Called when the launcher comes back to the foreground after a game:
     * ingests any native crash file the game process left, then clears the
     * watchdog marker. A clean exit leaves no crash file and records nothing.
     */
    fun onLauncherResumed() {
        if (!enabled) return
        writer.submit {
            runCatching {
                val pending = store?.readPending()
                ingestNativeCrashFiles()
                store?.clearPending()
                deleteNativeStage(pending?.gameId)
            }
        }
    }

    /** A launch refusal reached the user-visible report path. */
    fun recordLaunchFailure(title: String, reason: String, slug: String?) {
        if (!enabled) return
        writer.submit {
            runCatching {
                val (category, confidence) = IncidentClassifier.fromLaunchFailure(reason)
                val snapshot = deviceSnapshot()
                val gameId = slug?.takeIf { it.isNotBlank() }
                recordNow(
                    DiagnosticIncident(
                        id = DiagnosticIncident.newId(),
                        timestampMs = System.currentTimeMillis(),
                        category = category,
                        confidence = confidence,
                        summary = reason.take(300),
                        message = reason,
                        lastOperation = lastOperation,
                        launchStage = lastStage,
                        gameId = gameId,
                        gameTitle = title,
                        engineId = engineIdFor(gameId),
                        gameLanguage = selectedGameLanguage(),
                        thcrapEnabled = selectedGameLanguage()?.let { it != "lang_en" },
                        appVersion = snapshot.appVersionName,
                        versionCode = snapshot.versionCode,
                        buildType = buildType(),
                        buildSha = buildSha(),
                        androidVersion = Build.VERSION.RELEASE,
                        apiLevel = Build.VERSION.SDK_INT,
                        manufacturer = Build.MANUFACTURER,
                        model = Build.MODEL,
                        architecture = Build.SUPPORTED_ABIS.firstOrNull(),
                        processUptimeMs = uptimeMs(),
                        availableMemoryMb = snapshot.memory?.availMb,
                        totalMemoryMb = snapshot.memory?.totalMb,
                        logs = reasonLogLines(reason),
                    )
                )
            }
        }
    }

    /** One bounded storage report (resolved roots, write checks, per-game
     *  migration outcome) from GameStorage's background migration. */
    fun recordStorageReport(lines: List<String>) {
        if (!enabled || lines.isEmpty()) return
        writer.submit {
            runCatching {
                val snapshot = deviceSnapshot()
                recordNow(
                    DiagnosticIncident(
                        id = DiagnosticIncident.newId(),
                        timestampMs = System.currentTimeMillis(),
                        category = IncidentCategory.STORAGE_FAILURE,
                        confidence = "high",
                        summary = lines.first().take(300),
                        message = lines.joinToString("\n").take(4000),
                        lastOperation = lastOperation,
                        launchStage = lastStage,
                        appVersion = snapshot.appVersionName,
                        versionCode = snapshot.versionCode,
                        buildType = buildType(),
                        buildSha = buildSha(),
                        androidVersion = Build.VERSION.RELEASE,
                        apiLevel = Build.VERSION.SDK_INT,
                        manufacturer = Build.MANUFACTURER,
                        model = Build.MODEL,
                        architecture = Build.SUPPORTED_ABIS.firstOrNull(),
                        processUptimeMs = uptimeMs(),
                        availableMemoryMb = snapshot.memory?.availMb,
                        totalMemoryMb = snapshot.memory?.totalMb,
                        logs = lines.take(50),
                    )
                )
            }
        }
    }

    fun loadIncidents(): List<DiagnosticIncident> =
        store?.loadAll().orEmpty()

    fun clearHistory() {
        if (!enabled) return
        runCatching { store?.clear() }
    }

    /** The full export document (schemaVersion 1), ready to write as UTF-8. */
    fun buildExportJson(): String {
        val context = appContext
        val snapshot = deviceSnapshot()
        val versionName = snapshot.appVersionName
        val versionCode = snapshot.versionCode
        val memory = snapshot.memory
        val device = richDeviceSnapshot(memory)
        val incidents = store?.loadAll().orEmpty()
        logEvent("export requested incidents=${incidents.size}")
        return DiagnosticsJson.exportDocument(
            incidents = incidents,
            appName = context?.getString(R.string.app_name) ?: "TH Android Launcher",
            appVersion = versionName,
            versionCode = versionCode,
            buildType = buildType(),
            buildSha = buildSha(),
            device = device,
            generatedAtMs = System.currentTimeMillis(),
            recentLogs = recentLogLines(),
            liveLaunch = liveLaunchStates(),
        )
    }

    /** Suggested export file name, e.g. thlauncher_diagnostics_2026-12-22_024300.json. */
    fun exportFileName(): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(
            java.util.Date(System.currentTimeMillis())
        )
        return "thlauncher_diagnostics_$stamp.json"
    }

    // ── capture paths ──────────────────────────────────────────────────

    private fun recordThrowable(error: Throwable, stage: String?) {
        runCatching { recordThrowableNow(error, stage) }
    }

    private fun recordThrowableNow(error: Throwable, stage: String? = lastStage) {
        if (!enabled) return
        val (category, confidence) = IncidentClassifier.fromThrowable(error, stage)
        val snapshot = deviceSnapshot()
        val memory = snapshot.memory
        val scrubRoots = listOfNotNull(filesRoot?.absolutePath)
        val traceText = error.stackTraceToString()
        val causeChain = mutableListOf<String>()
        var cursor: Throwable? = error.cause
        while (cursor != null) {
            causeChain += "${cursor.javaClass.name}: ${cursor.message ?: ""}"
            cursor = cursor.cause
        }
        recordNow(
            DiagnosticIncident(
                id = DiagnosticIncident.newId(),
                timestampMs = System.currentTimeMillis(),
                category = category,
                confidence = confidence,
                summary = "${error.javaClass.simpleName}: ${error.message ?: "no message"}".take(300),
                exceptionType = error.javaClass.name,
                message = error.message,
                stackTrace = DiagnosticScrubber.scrubLines(traceText.lines(), scrubRoots),
                causeChain = DiagnosticScrubber.scrubLines(causeChain, scrubRoots),
                threadName = Thread.currentThread().name,
                threadDump = DiagnosticScrubber.scrubLines(dumpAllThreads(), scrubRoots),
                lastOperation = lastOperation,
                launchStage = stage,
                gameLanguage = selectedGameLanguage(),
                appVersion = snapshot.appVersionName,
                versionCode = snapshot.versionCode,
                buildType = buildType(),
                buildSha = buildSha(),
                androidVersion = Build.VERSION.RELEASE,
                apiLevel = Build.VERSION.SDK_INT,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                architecture = Build.SUPPORTED_ABIS.firstOrNull(),
                processUptimeMs = uptimeMs(),
                availableMemoryMb = memory?.availMb,
                totalMemoryMb = memory?.totalMb,
            )
        )
    }

    private fun recordNow(incident: DiagnosticIncident) {
        val stored = runCatching { store?.record(incident) }.getOrDefault(false)
        logEvent("incident ${incident.category} stage=${incident.launchStage} game=${incident.gameId} stored=$stored :: ${incident.summary.take(160)}")
    }

    /** Appends one timestamped line to the persistent diagnostic log
     * (`<files>/diagnostics/app.log`, tail-capped). Survives process death,
     * unlike an in-memory buffer, so an export made after a relaunch still
     * shows what the dying session saw. Best-effort: never throws. */
    fun logEvent(text: String) {
        if (!enabled) return
        val line = DiagnosticsJson.iso8601(System.currentTimeMillis()) + " " + text.take(400) + "\n"
        synchronized(appLogLock) {
            runCatching {
                val file = appLogFile() ?: return@synchronized
                file.parentFile?.mkdirs()
                if (file.length() > APP_LOG_MAX_BYTES) {
                    val tail = file.readLines(Charsets.UTF_8).takeLast(APP_LOG_TAIL_LINES)
                    file.writeText(tail.joinToString("\n") + "\n", Charsets.UTF_8)
                }
                file.appendText(line, Charsets.UTF_8)
            }
        }
    }

    private fun appLogFile(): File? = filesRoot?.let { File(File(it, "diagnostics"), "app.log") }

    /** Newest tail of the persistent app log, scrubbed, for the export. */
    private fun recentLogLines(): List<String> {
        val file = appLogFile() ?: return emptyList()
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        if (lines.isEmpty()) return emptyList()
        val roots = listOfNotNull(filesRoot?.absolutePath)
        return DiagnosticScrubber.scrubLines(lines.takeLast(2000), roots)
    }

    private fun buildSha(): String? =
        try { BuildConfig.BUILD_SHA.takeIf { it.isNotBlank() } } catch (failure: Throwable) { null }

    /** Snapshot of every thread's stack, for APP_EXCEPTION incidents: the
     * throwing thread's trace alone rarely explains a hang or a race. */
    private fun dumpAllThreads(): List<String> {
        val lines = mutableListOf<String>()
        runCatching {
            for ((thread, trace) in Thread.getAllStackTraces()) {
                lines += "== thread '${thread.name}' state=${thread.state} =="
                lines += trace.map { "    at $it" }
                if (lines.size > 600) break
            }
        }
        return lines
    }

    /**
     * Turns a surviving pending marker into a GAME_PROCESS_TERMINATED
     * incident — unless the same game's native crash was just ingested
     * ([ingestedGameIds]), in which case the native incident already says
     * everything a second record would. The stage prefers the native stage
     * trail over the marker, and the device snapshot prefers the marker's
     * launch-time capture over this process's: this runs after a relaunch,
     * whose own uptime is meaningless for the dead launch.
     */
    private fun finalizePendingLaunch(ingestedGameIds: Set<String> = emptySet()) {
        val active = store ?: return
        val pending = active.readPending() ?: return
        val nativeStage = pending.gameId?.let { takeNativeStage(it) }
        if (pending.gameId != null && pending.gameId in ingestedGameIds) {
            active.clearPending()
            lastStage = null
            return
        }
        val snapshot = deviceSnapshot()
        val memory = snapshot.memory
        recordNow(
            DiagnosticIncident(
                id = DiagnosticIncident.newId(),
                timestampMs = System.currentTimeMillis(),
                category = IncidentCategory.GAME_PROCESS_TERMINATED,
                confidence = "medium",
                summary = "Launch of ${pending.gameTitle ?: pending.gameId ?: "a game"} " +
                    "ended without a clean-exit record.",
                lastOperation = lastOperation,
                launchStage = nativeStage ?: pending.stage,
                gameId = pending.gameId,
                gameTitle = pending.gameTitle,
                engineId = pending.engineId,
                gameLanguage = selectedGameLanguage(),
                thcrapEnabled = selectedGameLanguage()?.let { it != "lang_en" },
                appVersion = snapshot.appVersionName,
                versionCode = snapshot.versionCode,
                buildType = buildType(),
                buildSha = buildSha(),
                androidVersion = Build.VERSION.RELEASE,
                apiLevel = Build.VERSION.SDK_INT,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                architecture = Build.SUPPORTED_ABIS.firstOrNull(),
                processUptimeMs = pending.processUptimeMs ?: uptimeMs(),
                availableMemoryMb = pending.availableMemoryMb ?: memory?.availMb,
                totalMemoryMb = pending.totalMemoryMb ?: memory?.totalMb,
                // Both stage sources recorded verbatim: which one supplied
                // launchStage (and whether the native trail existed at all)
                // is itself diagnostic when a death window is ambiguous.
                logs = listOf(
                    "marker-stage=${pending.stage}",
                    "native-stage=${nativeStage ?: "<absent>"}",
                    "launch-age-ms=" +
                        (System.currentTimeMillis() - pending.startedAtMs).coerceAtLeast(0L),
                ),
            )
        )
        active.clearPending()
        lastStage = null
    }

    /**
     * Reads `modern-crash.txt` files the staged native backend's signal
     * handler writes (see th095_android_main.cpp: InstallCrashReporter).
     * The handler opens the RELATIVE name, so the file lands in the
     * process cwd at crash time — the game directory once SDL_main has
     * chdir'd there. A death before that chdir (or before SDL_main at all)
     * leaves it in the files root or the games root instead, so those are
     * searched too and attributed to the pending launch. A file found is
     * ingested once and removed. Returns the attributed game ids so the
     * watchdog does not double-report the same death.
     */
    private fun ingestNativeCrashFiles(): Set<String> {
        val root = filesRoot ?: return emptySet()
        val gamesDir = File(root, "games")
        val pending = store?.readPending()
        val candidates = mutableListOf<Pair<File, String?>>()
        gamesDir.listFiles().orEmpty().forEach { dir ->
            if (dir.isDirectory) candidates += File(dir, "modern-crash.txt") to dir.name
        }
        candidates += File(gamesDir, "modern-crash.txt") to null
        candidates += File(root, "modern-crash.txt") to null
        val ingested = mutableSetOf<String>()
        for ((crashFile, dirGameId) in candidates) {
            if (!crashFile.isFile || crashFile.length() == 0L) continue
            val attributedId = dirGameId ?: pending?.gameId
            val lines = runCatching {
                crashFile.readLines(Charsets.UTF_8).take(400)
            }.getOrDefault(emptyList())
            if (lines.isEmpty()) continue
            val (category, confidence) = IncidentClassifier.fromNativeCrash(lines)
            val signalLine = lines.firstOrNull { it.startsWith("signal=") }
            val snapshot = deviceSnapshot()
            val memory = snapshot.memory
            val isPendingGame = pending?.gameId != null && attributedId == pending.gameId
            val nativeStage = attributedId?.let { takeNativeStage(it) }
            recordNow(
                DiagnosticIncident(
                    id = DiagnosticIncident.newId(),
                    timestampMs = crashFile.lastModified().takeIf { it > 0 }
                        ?: System.currentTimeMillis(),
                    category = category,
                    confidence = confidence,
                    summary = signalLine ?: "Native crash in ${attributedId ?: "a game"}",
                    nativeSignal = signalLine,
                    nativeBacktrace = DiagnosticScrubber.scrubLines(
                        lines, listOfNotNull(root.absolutePath)
                    ),
                    lastOperation = lastOperation,
                    launchStage = nativeStage
                        ?: if (isPendingGame) pending.stage else lastStage,
                    gameId = attributedId,
                    gameTitle = pending?.takeIf { isPendingGame }?.gameTitle,
                    engineId = engineIdFor(attributedId),
                    gameLanguage = selectedGameLanguage(),
                    appVersion = snapshot.appVersionName,
                    versionCode = snapshot.versionCode,
                    buildType = buildType(),
                    buildSha = buildSha(),
                    androidVersion = Build.VERSION.RELEASE,
                    apiLevel = Build.VERSION.SDK_INT,
                    manufacturer = Build.MANUFACTURER,
                    model = Build.MODEL,
                    architecture = Build.SUPPORTED_ABIS.firstOrNull(),
                    processUptimeMs = uptimeMs(),
                    availableMemoryMb = memory?.availMb,
                    totalMemoryMb = memory?.totalMb,
                )
            )
            logEvent("native crash ingested file=${crashFile.name} game=$attributedId lines=${lines.size} stage=${nativeStage ?: "<none>"}")
            runCatching { crashFile.delete() }
            attributedId?.let { ingested += it }
        }
        return ingested
    }

    // ── native stage trail ─────────────────────────────────────────────
    //
    // The TH09.5 host (th095_android_main.cpp) mirrors every launch stage
    // into `modern-stage.txt` in the game directory as startup advances.
    // A signal death cannot run Kotlin code to report how far it got, so
    // the watchdog reads the trail from disk instead of trusting the
    // marker's launch-time stage. Read-and-delete: consumed exactly once.

    private fun takeNativeStage(gameId: String): String? {
        val root = filesRoot ?: return null
        val file = File(File(File(root, "games"), gameId), "modern-stage.txt")
        if (!file.isFile) return null
        val stage = runCatching { file.readText(Charsets.UTF_8) }
            .getOrDefault("").trim().take(80).takeIf { it.isNotEmpty() }
        runCatching { file.delete() }
        return stage
    }

    /** Live launch state for the export: every game's native stage trail
     * still on disk, plus the pending watchdog marker. Read WITHOUT
     * deleting -- a hung game is still running on it; ingestion stays the
     * consumer that owns the files. */
    private fun liveLaunchStates(): List<LiveLaunch> {
        val root = filesRoot ?: return emptyList()
        val gamesDir = File(root, "games")
        val pending = runCatching { store?.readPending() }.getOrNull()
        val stages = mutableMapOf<String, String>()
        gamesDir.listFiles().orEmpty().filter { it.isDirectory }.forEach { dir ->
            val stageFile = File(dir, "modern-stage.txt")
            if (stageFile.isFile) {
                val stage = runCatching { stageFile.readText(Charsets.UTF_8) }
                    .getOrDefault("").trim().take(80).takeIf { it.isNotEmpty() }
                if (stage != null) stages[dir.name] = stage
            }
        }
        val ids = (stages.keys + listOfNotNull(pending?.gameId)).distinct()
        return ids.map { id ->
            LiveLaunch(
                gameId = id,
                stage = stages[id],
                pendingStage = pending?.takeIf { it.gameId == id }?.stage,
                markerAgeMs = pending?.takeIf { it.gameId == id }
                    ?.let { (System.currentTimeMillis() - it.startedAtMs).coerceAtLeast(0L) },
            )
        }
    }

    private fun deleteNativeStage(gameId: String?) {
        val root = filesRoot ?: return
        val id = gameId ?: return
        runCatching { File(File(File(root, "games"), id), "modern-stage.txt").delete() }
    }

    // ── snapshots ──────────────────────────────────────────────────────

    private data class AppSnapshot(
        val appVersionName: String?,
        val versionCode: Long?,
        val memory: MemorySnapshot?,
    )

    private data class MemorySnapshot(val availMb: Long, val totalMb: Long)

    private fun deviceSnapshot(): AppSnapshot {
        val context = appContext
        var versionName: String? = null
        var versionCode: Long? = null
        var memory: MemorySnapshot? = null
        if (context != null) {
            try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        context.packageName,
                        android.content.pm.PackageManager.PackageInfoFlags.of(0L),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(context.packageName, 0)
                }
                versionName = info.versionName
                versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
            } catch (failure: Exception) {
                // Version stays null: the export omits it rather than guessing.
            }
            memory = try {
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val info = ActivityManager.MemoryInfo()
                manager?.getMemoryInfo(info)
                info?.let { MemorySnapshot(it.availMem / 1024L / 1024L, it.totalMem / 1024L / 1024L) }
            } catch (failure: Exception) {
                null
            }
        }
        return AppSnapshot(versionName, versionCode, memory)
    }

    /**
     * The export-time device snapshot: every fact that helps reproduce or
     * triage a fault on an unknown handset, each captured best-effort so
     * one unavailable API never costs the rest. Identity fields mirror
     * Build.*; the rest describe the display, memory class, storage,
     * battery and install provenance of this exact build.
     */
    private fun richDeviceSnapshot(memory: MemorySnapshot?): DeviceSnapshot {
        val context = appContext
        var widthPx: Int? = null
        var heightPx: Int? = null
        var densityDpi: Int? = null
        var refreshHz: Float? = null
        var lowRam: Boolean? = null
        var memClassMb: Int? = null
        var largeMemClassMb: Int? = null
        var freeStorageMb: Long? = null
        var batteryPercent: Int? = null
        var batteryCharging: Boolean? = null
        var targetSdk: Int? = null
        var minSdk: Int? = null
        var firstInstallMs: Long? = null
        var lastUpdateMs: Long? = null
        var installer: String? = null
        var debuggable: Boolean? = null
        if (context != null) {
            runCatching {
                val metrics = context.resources.displayMetrics
                widthPx = metrics.widthPixels
                heightPx = metrics.heightPixels
                densityDpi = metrics.densityDpi
            }
            runCatching {
                val displayManager =
                    context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                refreshHz = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?.refreshRate?.takeIf { it > 0f }
            }
            runCatching {
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (manager != null) {
                    lowRam = manager.isLowRamDevice
                    memClassMb = manager.memoryClass
                    largeMemClassMb = manager.largeMemoryClass
                }
            }
            runCatching {
                val root = filesRoot ?: context.filesDir
                freeStorageMb = StatFs(root.absolutePath).availableBytes / 1024L / 1024L
            }
            runCatching {
                val sticky = context.registerReceiver(
                    null,
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                )
                if (sticky != null) {
                    val level = sticky.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                    val scale = sticky.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) batteryPercent = level * 100 / scale
                    val status = sticky.getIntExtra(
                        android.os.BatteryManager.EXTRA_STATUS,
                        android.os.BatteryManager.BATTERY_STATUS_UNKNOWN,
                    )
                    batteryCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == android.os.BatteryManager.BATTERY_STATUS_FULL
                }
            }
            runCatching {
                val appInfo = context.applicationInfo
                debuggable =
                    (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                targetSdk = appInfo.targetSdkVersion
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) minSdk = appInfo.minSdkVersion
            }
            runCatching {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        context.packageName,
                        android.content.pm.PackageManager.PackageInfoFlags.of(0L),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(context.packageName, 0)
                }
                firstInstallMs = info.firstInstallTime.takeIf { it > 0 }
                lastUpdateMs = info.lastUpdateTime.takeIf { it > 0 }
                installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    @Suppress("DEPRECATION")
                    context.packageManager.getInstallSourceInfo(context.packageName)
                        .installingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getInstallerPackageName(context.packageName)
                }
            }
        }
        return DeviceSnapshot(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            architecture = Build.SUPPORTED_ABIS.firstOrNull(),
            availableMemoryMb = memory?.availMb,
            totalMemoryMb = memory?.totalMb,
            processUptimeMs = uptimeMs(),
            board = Build.BOARD,
            brand = Build.BRAND,
            deviceCodename = Build.DEVICE,
            product = Build.PRODUCT,
            hardware = Build.HARDWARE,
            buildFingerprint = Build.FINGERPRINT,
            buildId = Build.ID,
            supportedAbis = Build.SUPPORTED_ABIS.joinToString(","),
            displayWidthPx = widthPx,
            displayHeightPx = heightPx,
            densityDpi = densityDpi,
            refreshRateHz = refreshHz,
            lowRamDevice = lowRam,
            memoryClassMb = memClassMb,
            largeMemoryClassMb = largeMemClassMb,
            availableProcessors = runCatching { Runtime.getRuntime().availableProcessors() }
                .getOrNull(),
            processIs64Bit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                runCatching { android.os.Process.is64Bit() }.getOrNull()
            } else {
                null
            },
            freeStorageMb = freeStorageMb,
            batteryLevelPercent = batteryPercent,
            batteryCharging = batteryCharging,
            locale = runCatching { java.util.Locale.getDefault().toLanguageTag() }.getOrNull(),
            timezone = runCatching { TimeZone.getDefault().id }.getOrNull(),
            targetSdk = targetSdk,
            minSdk = minSdk,
            firstInstallTimeMs = firstInstallMs,
            lastUpdateTimeMs = lastUpdateMs,
            installerPackage = installer,
            debuggable = debuggable,
        )
    }

    private fun buildType(): String? {
        val context = appContext ?: return null
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (debuggable) "debug" else "release"
    }

    private fun uptimeMs(): Long =
        (SystemClock.uptimeMillis() - processStartedUptimeMs).coerceAtLeast(0L)

    private fun selectedGameLanguage(): String? {
        val context = appContext ?: return null
        return try {
            val prefs = context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)
            TouchPreferences.translationLanguage(prefs).takeIf { it.isNotBlank() }
        } catch (failure: Exception) {
            null
        }
    }

    private fun reasonLogLines(reason: String): List<String> =
        reason.lines().take(DiagnosticsJson.MAX_LOG_LINES)

    internal fun engineIdFor(gameId: String?): String? = when (gameId?.lowercase(Locale.ROOT)) {
        null -> null
        "th06" -> "th06-sdl2"
        "th075" -> "th075-sdl2"
        "th08" -> "th08-rust"
        "th095" -> "th095-sdl2"
        else -> "$gameId-native"
    }
}
