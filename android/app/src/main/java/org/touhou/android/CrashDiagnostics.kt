package org.touhou.android

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.SystemClock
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
    private val recordingGuard = AtomicBoolean(false)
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
        lastOperation = operation.take(160)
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
        val device = DeviceSnapshot(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            architecture = Build.SUPPORTED_ABIS.firstOrNull(),
            availableMemoryMb = memory?.availMb,
            totalMemoryMb = memory?.totalMb,
            processUptimeMs = uptimeMs(),
        )
        val incidents = store?.loadAll().orEmpty()
        return DiagnosticsJson.exportDocument(
            incidents = incidents,
            appName = context?.getString(R.string.app_name) ?: "TH Android Launcher",
            appVersion = versionName,
            versionCode = versionCode,
            buildType = buildType(),
            device = device,
            generatedAtMs = System.currentTimeMillis(),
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
                lastOperation = lastOperation,
                launchStage = stage,
                gameLanguage = selectedGameLanguage(),
                appVersion = snapshot.appVersionName,
                versionCode = snapshot.versionCode,
                buildType = buildType(),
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
        runCatching { store?.record(incident) }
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
                crashFile.readLines(Charsets.UTF_8).take(120)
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
