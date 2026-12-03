package org.touhou.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Kotlin/Compose owns launcher and Android coordination; the native engine
 * owns game execution.
 *
 * Visual direction: a dark, poster-led streaming-library layout. Title cards
 * are large artwork tiles with the artwork carrying the title; per-title
 * controls (import, play, state) only appear after the user opens a title.
 */
class MainActivity : ComponentActivity() {
    private var pendingGame: String? = null

    /** Observable so the title page can show progress while a copy runs. */
    private var importingGame by mutableStateOf<String?>(null)
    /** Set while a folder pick is outstanding. */
    private lateinit var folderPicker: ActivityResultLauncher<Uri?>
    /** Individual multi-file SAF picker for TH08 (`th08.dat`, `thbgm.dat`, `.pak`). */
    private lateinit var th08FilesPicker: ActivityResultLauncher<Array<String>>
    /**
     * Where a picked font is headed: a title id, or null for the app-wide install
     * the first-launch screen performs before any game exists.
     */
    private var pendingFontGame: String? = null
    /** True while the pick is the first-launch screen's, which installs app-wide. */
    private var pendingFontIsSetup = false
    private lateinit var fontPicker: ActivityResultLauncher<Array<String>>
    /** Folder picker for "look in a folder" on the font screen. */
    private lateinit var fontFolderPicker: ActivityResultLauncher<Uri?>
    private lateinit var fontPermissionRequest: ActivityResultLauncher<Array<String>>

    /** Whether the app-level font is in place; the first-launch screen depends on it. */
    private var appFontInstalled by mutableStateOf(false)
    /** The first-launch screen is shown until it is finished or dismissed. */
    private var fontSetupVisible by mutableStateOf(false)
    /** Latest storage search, or null before one has run. */
    private var fontScan by mutableStateOf<DeviceFontScan.Result?>(null)
    /** True while a storage search is running. */
    private var scanningForFont by mutableStateOf(false)
    /** Set when the player chose to continue without the font. */
    private var fontSetupDismissed by mutableStateOf(false)
    /** Why the last install attempt on the first-launch screen failed. */
    private var fontSetupError by mutableStateOf<String?>(null)
    /** Whether this build actually contains the bundled font. */
    private var bundledFontAvailable by mutableStateOf(false)
    /**
     * Set when the launcher has a message the player must not miss — a game that
     * would not start, or a crash. The library is shown instead of an open title
     * page while it is set, because a reason buried behind a page is a reason not
     * seen.
     */
    private var showMessageOverTitle by mutableStateOf(false)

    private var th06Installed by mutableStateOf(false)
    private var th07Installed by mutableStateOf(false)
    private var th08Installed by mutableStateOf(false)
    /** Whether the font each engine draws its text with is in place. */
    private var th06FontInstalled by mutableStateOf(false)
    private var th07FontInstalled by mutableStateOf(false)
    private var th08FontInstalled by mutableStateOf(false)
    /** Whether optional TH08 BGM archive (thbgm.dat / thbgm.pak) is installed. */
    private var th08MusicInstalled by mutableStateOf(false)
    /** Set while a translation is being downloaded and written. */
    private var translatingGame by mutableStateOf<String?>(null)
    private var announcement by mutableStateOf(STARTER_ANNOUNCEMENT)
    private var darkTheme by mutableStateOf(true)
    /** Which side the in-game buttons go on. Read by Th06GameActivity. */
    private var leftHanded by mutableStateOf(false)
    /**
     * Set once a launch failed, so the message can be copied.
     *
     * Kept separately from [announcement] because the crash note and the intent
     * extras are consumed as they are read: rebuilding the report later would find
     * nothing to rebuild it from. Null while the current message is not a failure.
     */
    private var launchReport by mutableStateOf<String?>(null)

    /**
     * Which title the current message is about, or null for a message about the app.
     *
     * A failure belongs to one game. Showing it on the library and on every title page
     * meant a player who opened the other game was told about a crash in a game they were
     * not running, and offered a log for it. Constrained: the message appears on the
     * library card of the title it happened to, and on that title's page, and nowhere else.
     */
    private var messageGame by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashHandler()
        pendingGame = savedInstanceState?.getString(STATE_PENDING_GAME)
        importingGame = activeImport
        // One folder, one pick. A real install already has the archives, music
        // and font together, so asking for them one at a time was friction with
        // no benefit. The picker grants read access to the tree for this session
        // only; nothing is retained after the copy.
        folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree == null) {
                pendingGame = null
                importingGame = null
                return@registerForActivityResult
            }
            importFolder(tree)
        }
        // Individual multi-file SAF selection for TH08 (th08.dat/th08.pak + optional thbgm.dat/thbgm.pak).
        th08FilesPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) {
                pendingGame = null
                importingGame = null
                return@registerForActivityResult
            }
            importTh08Files(uris)
        }
        // The font is one file which both engines open by name, so it is picked
        // with the same file picker rather than by importing a game folder again.
        // No MIME filter: Android reports .ttc as often nothing at all as it does
        // font/*, and a filter would hide the very file being asked for.
        fontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val game = pendingFontGame
            val isSetup = pendingFontIsSetup
            pendingFontGame = null
            pendingFontIsSetup = false
            if (uri == null) return@registerForActivityResult
            if (isSetup) installFontForSetup(uri) else if (game != null) installFont(uri, game)
        }
        // The route that works on every Android version: the grant covers
        // everything below the chosen folder, which shared storage does not on
        // Android 13 and later.
        fontFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree == null) return@registerForActivityResult
            scanFolderForFont(tree)
        }
        fontPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // Whatever was answered, run the search again: a refusal changes what
            // the search can see, and the screen must say which answer it got.
            startFontScan()
        }
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        darkTheme = preferences.getBoolean(DARK_THEME, true)
        leftHanded = TouchPreferences.isLeftHanded(preferences.getString(TouchPreferences.HANDEDNESS, null))
        fontSetupDismissed = preferences.getBoolean(FONT_SETUP_DISMISSED, false)
        bundledFontAvailable = BundledFont.isAvailable(assets)
        listener = WeakReference(this)
        refreshGameStates()
        backfillFonts()
        // No first-launch gate any more. The app ships a font, so a game always has
        // one to draw with, and MS Gothic -- which cannot be redistributed -- is a
        // preference rather than a requirement. The screen is still reachable from
        // a title's page for a player who wants the original face.
        //
        // It is only forced when there is genuinely nothing to draw with: a build
        // without the bundled font. That cannot happen in a release, but a first
        // screen that silently assumed it did would be the wrong way to find out.
        if (needsFontSetup() && !fontSetupDismissed) {
            beginFontSetup()
        }
        setContent {
            TouhouTheme(darkTheme = darkTheme) {
                TouhouApp(
                    th06Installed = th06Installed,
                    th07Installed = th07Installed,
                    th08Installed = th08Installed,
                    th06FontInstalled = th06FontInstalled,
                    th07FontInstalled = th07FontInstalled,
                    th08FontInstalled = th08FontInstalled,
                    th08MusicInstalled = th08MusicInstalled,
                    importingGame = importingGame,
                    translatingGame = translatingGame,
                    announcement = announcement,
                    darkTheme = darkTheme,
                    onDarkThemeChanged = { enabled ->
                        darkTheme = enabled
                        preferences.edit().putBoolean(DARK_THEME, enabled).apply()
                    },
                    leftHanded = leftHanded,
                    onLeftHandedChanged = { left ->
                        leftHanded = left
                        preferences.edit()
                            .putString(TouchPreferences.HANDEDNESS, TouchPreferences.valueFor(left))
                            .apply()
                    },
                    onImport = ::requestImport,
                    onImportFiles = ::requestTh08Files,
                    onPlay = ::launchGame,
                    onTranslate = ::installTranslation,
                    onInstallFont = ::requestFont,
                    showMessageOverTitle = showMessageOverTitle,
                    messageGame = messageGame,
                    onMessageSeen = { showMessageOverTitle = false },
                    currentReport = launchReport,
                    onCopyLog = { copyLaunchReport() },
                    fontSetup = fontSetupState,
                    onSetupPermission = ::requestFontStoragePermission,
                    onSetupScan = ::startFontScan,
                    onSetupPickFolder = ::requestFontFolderScan,
                    onSetupPickFile = ::requestFontForSetup,
                    onSetupInstallFound = ::installFoundFont,
                    onSetupSkip = ::dismissFontSetup
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showLaunchFailure(intent)
    }

    /**
     * Shows a note left by a native crash, then clears it.
     *
     * Runs before the installed-state refresh so a crash on the way into a game
     * still leaves the card describing what is on disk, not what the failed
     * launch tried to do.
     */
    private fun reportCrashNote() {
        val root = File(filesDir, TH06_SAVE_DIRECTORY)
        // Read before consume(), which deletes the marker along with the note.
        val sessionNeverEnded = LaunchCrashNote.sessionWasStarting(root)
        val note = LaunchCrashNote.consume(root)
        if (note == null) {
            // No signal record, but a session that never finished: the process died
            // some other way, such as a managed exception or a kill. The report was
            // already composed when that happened, so it is shown as it stands
            // rather than rebuilt from files that may no longer say anything.
            if (!sessionNeverEnded || launchReport != null) return
            val stored = LaunchReport.last(filesDir) ?: return
            announcement = LaunchReport.summary(stored)
            launchReport = stored
            messageGame = LaunchReport.gameOf(stored)
            showMessageOverTitle = true
            return
        }
        announcement = LaunchCrashNote.describe(note)
        messageGame = "th06"
        showMessageOverTitle = true
        // The note is already deleted by consume(), so the report is the only copy
        // left: built now, and kept on disk so it outlives the app that crashed.
        publishLaunchReport(title = "TH06", reason = announcement, crashNote = note)
    }

    /**
     * Builds the copyable report for a failed launch, and remembers it.
     *
     * Called at the moment of failure rather than when the button is pressed,
     * because everything it reads is one-shot: the crash note is deleted as it is
     * read, and the log is written by an engine that is no longer running.
     */
    private fun publishLaunchReport(title: String, reason: String, crashNote: String?, extraLog: File? = null) {
        // Captured here: the worker may run after the activity is gone, and reading
        // these from it then would be reaching into a dead instance.
        val storage = filesDir
        val saveRoot = File(storage, "saves/${title.lowercase()}")
        val dataRoot = File(storage, "games/${title.lowercase()}")
        val version = appVersion()
        val platform = platformSummary()
        worker.submit {
            // Composed here rather than on the main thread because it reads the
            // engine's log, which can be large; the message on screen does not wait
            // for it.
            val report = LaunchReport.compose(
                title = title,
                reason = reason,
                crashNote = crashNote,
                appVersion = version,
                platform = platform,
                dataDirectory = dataRoot,
                saveDirectory = saveRoot,
                logs = LaunchReport.logsFor(saveRoot, extraLog)
            )
            runCatching { LaunchReport.store(storage, report) }
            publish { launchReport = report }
        }
    }

    /**
     * Records a crash that no other path sees, so the next start can report it.
     *
     * The native handler covers signals inside the engine. A managed exception —
     * a JNI bridge that throws, a library that fails to load — kills the process
     * without `onDestroy` and without a signal this app handles, and before this
     * existed it left nothing behind at all: exactly the "it just closes" report.
     *
     * Deliberately narrow: the report keeps the exception's own text and the stack
     * frames, and then the previous handler runs. Nothing here changes whether the
     * app crashes, only whether anyone can find out why.
     */
    private fun installCrashHandler() {
        val existing = Thread.getDefaultUncaughtExceptionHandler()
        if (existing is CrashHandler) return
        val filesRoot = filesDir
        val version = appVersion()
        val platform = platformSummary()
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(existing, filesRoot, version, platform))
    }

    private class CrashHandler(
        private val previous: Thread.UncaughtExceptionHandler?,
        private val filesDir: File,
        private val appVersion: String,
        private val platform: String
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            // Never let reporting replace the crash: a second failure here would
            // hide the original and the report would explain the wrong thing.
            runCatching {
                val trace = error.stackTraceToString()
                LaunchReport.store(
                    filesDir,
                    LaunchReport.compose(
                        title = "The app",
                        reason = "Uncaught ${error.javaClass.name}: ${error.message ?: "no message"}",
                        crashNote = trace,
                        appVersion = appVersion,
                        platform = platform,
                        dataDirectory = File(filesDir, "games"),
                        saveDirectory = File(filesDir, "saves"),
                        logs = LaunchReport.logsFor(File(filesDir, "saves/th06"), null) +
                            LaunchReport.logsFor(File(filesDir, "saves/th07"), null) +
                            LaunchReport.logsFor(File(filesDir, Th08LaunchConfig.SAVE_RELATIVE_DIR), null)
                    )
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Puts the last failure report on the clipboard.
     *
     * The report itself was composed when the launch failed; this only copies it.
     * On Android 13 and later the system shows its own confirmation, and before
     * that this app has nothing to show one with, so the caller's button label is
     * the feedback on every version rather than only some.
     */
    private fun copyLaunchReport() {
        val report = launchReport ?: return
        val clipboard = getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            announcement = "Could not reach the clipboard on this device."
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Launch error", report))
    }

    /** What the report says about the device, on one line. */
    private fun platformSummary(): String =
        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android " +
            "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}, " +
            "${android.os.Build.SUPPORTED_ABIS.joinToString(",")})"

    /** Version name and code, so a report says which build it came from. */
    private fun appVersion(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        val name = info.versionName ?: "?"
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else 0L
        "v$name ($code)"
    } catch (failure: Exception) {
        "unknown"
    }

    /**
     * A game activity can close because the engine refused to start. It hands the
     * reason back here so the user sees why instead of the app simply vanishing.
     */
    private fun showLaunchFailure(intent: Intent?) {
        val title = intent?.getStringExtra(EXTRA_LAUNCH_FAILURE_TITLE) ?: return
        // The reason may already end in a full stop; joining it without one would
        // read as a typo on the only screen that explains the failure.
        val reason = intent.getStringExtra(EXTRA_LAUNCH_FAILURE_REASON).orEmpty().trim()
        val log = intent.getStringExtra(EXTRA_LAUNCH_FAILURE_LOG)
        // The reason has to be the first thing read after a game that stopped.
        showMessageOverTitle = true
        // Only attribute it when the message can actually be placed. An id no card
        // matches would be shown nowhere: the library line is skipped for anything
        // attributed, so an unknown title falls back to the library, where it is still
        // read.
        messageGame = title.lowercase().let { id ->
            if (id == "th06" || id == "th07" || id == "th08") id else null
        }
        // No longer names the log path: it is in private storage, where a phone
        // user cannot reach it. The copy button puts its contents on the clipboard
        // instead, which is the only form of that path anyone can act on.
        announcement = "$title could not start. $reason"
        publishLaunchReport(title = title, reason = reason, crashNote = null, extraLog = log?.let { File(it) })
        // Consume it, so a rotation does not replay a failure that is over.
        intent.removeExtra(EXTRA_LAUNCH_FAILURE_TITLE)
    }

    override fun onResume() {
        super.onResume()
        listener = WeakReference(this)
        if (activeImport == null) importingGame = null
        showLaunchFailure(intent)
        // A crash is reported before the activity's onDestroy can run, so it
        // arrives as a note on disk rather than as an intent extra. This is the
        // only path by which "Play closed the app" reaches the screen.
        reportCrashNote()
        reportTh08Error()
        refreshGameStates()
        backfillFonts()
    }

    /** Reports a startup or runtime failure written by the isolated `:th08` process. */
    private fun reportTh08Error() {
        val saveDir = File(filesDir, Th08LaunchConfig.SAVE_RELATIVE_DIR)
        val errorText = Th08LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th08LaunchConfig.headline(errorText)
        announcement = "TH08 could not start. $reason"
        messageGame = "th08"
        showMessageOverTitle = true
        publishLaunchReport(
            title = "TH08",
            reason = reason,
            crashNote = errorText,
            extraLog = File(saveDir, Th08LaunchConfig.LOG_NAME)
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PENDING_GAME, pendingGame)
        super.onSaveInstanceState(outState)
    }

    private fun launchGame(gameId: String) {
        // A previous failure's report is cleared here, not when the button is
        // pressed: if this launch fails it builds its own, and if it succeeds the
        // button must not offer to copy the last one.
        launchReport = null
        runCatching { File(filesDir, LaunchReport.FILE_NAME).delete() }
        if (gameId == "th08") {
            val dataDir = File(filesDir, Th08LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th08InstallValidation.inspect(dataDir)
            if (validation is Th08InstallValidation.Outcome.Rejected) {
                announcement = "TH08 could not start. ${validation.reason}"
                messageGame = "th08"
                showMessageOverTitle = true
                return
            }
            val saveDir = File(filesDir, Th08LaunchConfig.SAVE_RELATIVE_DIR)
            Th08LaunchConfig.clearLastError(saveDir)
            val intent = Intent(this, Th08GameActivity::class.java)
                .putExtra(Th08GameActivity.EXTRA_LEFT_HANDED, leftHanded)
            startActivity(intent)
            return
        }
        val target = if (gameId == "th06") Th06GameActivity::class.java else Th07GameActivity::class.java
        startActivity(Intent(this, target))
    }

    /**
     * Everything the first-launch font screen needs, as one value.
     *
     * Built here rather than in the composable so the decision rules stay in
     * [FontSetupState], where they are tested, and the UI only renders what it is
     * given.
     */
    /** The latest search, reduced to the facts the screen's wording depends on. */
    private val scanMessage: FontSetupState.ScanMessage
        get() {
            val result = fontScan
            return FontSetupState.message(
                searchFinished = result != null,
                found = result is DeviceFontScan.Result.Found,
                searchedSharedStorage = (result as? DeviceFontScan.Result.NotFound)?.searchedSharedStorage ?: false
            )
        }

    private val fontSetupState: FontSetupUi
        get() = FontSetupUi(
            visible = fontSetupVisible,
            message = scanMessage,
            installLabel = FontSetupState.installLabel(scanMessage),
            foundUri = (fontScan as? DeviceFontScan.Result.Found)?.uri,
            showPermission = FontSetupState.shouldRequestPermission(
                DeviceFontScan.storagePermission(),
                DeviceFontScan.hasStorageAccess(this)
            ),
            scanning = scanningForFont,
            error = fontSetupError
        )

    /**
     * The first screen: look for the font before asking for anything.
     *
     * Run once at startup when the app has no font. The search is attempted
     * without asking for permission first, because the media database is readable
     * without it; only when that finds nothing and the permission would widen the
     * search does the screen offer to ask.
     */
    private fun beginFontSetup() {
        if (!appFontInstalled) {
            fontSetupVisible = true
            startFontScan()
        }
    }

    /** Runs the storage search off the main thread, then reports what it found. */
    private fun startFontScan() {
        if (scanningForFont) return
        scanningForFont = true
        worker.submit {
            val result = runCatching { DeviceFontScan.find(applicationContext) }
                .getOrElse { DeviceFontScan.Result.NotFound(searchedSharedStorage = false) }
            publish {
                fontScan = result
                scanningForFont = false
            }
        }
    }

    /**
     * Asks for the permission that widens the search, when one exists.
     *
     * On Android 13 and later no permission grants a shared-storage file search, so
     * the screen does not claim otherwise; it goes straight to choosing a folder,
     * which needs no permission at all.
     */
    private fun requestFontStoragePermission() {
        val permission = DeviceFontScan.storagePermission()
        if (permission == null) {
            requestFontFolderScan()
            return
        }
        fontPermissionRequest.launch(arrayOf(permission))
    }

    /** Asks for a folder to search for the font; works without any permission. */
    private fun requestFontFolderScan() {
        fontFolderPicker.launch(null)
    }

    private fun scanFolderForFont(tree: Uri) {
        scanningForFont = true
        worker.submit {
            val found = runCatching { DeviceFontScan.findInTree(applicationContext, tree) }.getOrNull()
            publish {
                fontScan = if (found != null) {
                    DeviceFontScan.Result.Found(found, "the folder you chose")
                } else {
                    // A chosen folder that holds no font is a complete answer for
                    // that folder, and the screen says so without blaming storage.
                    DeviceFontScan.Result.NotFound(searchedSharedStorage = true)
                }
                scanningForFont = false
            }
        }
    }

    /** The first-launch screen's own file pick: installs app-wide, before any game. */
    private fun requestFontForSetup() {
        pendingFontIsSetup = true
        pendingFontGame = null
        fontPicker.launch(arrayOf("*/*"))
    }

    private fun installFoundFont(uri: Uri) {
        installFontForSetup(uri)
    }

    /**
     * Installs a picked font for the app and for every title that has game data.
     *
     * The player is only taken off the screen when the install actually worked: a
     * failure has to leave the screen up, with the reason in front of them.
     */
    private fun installFontForSetup(uri: Uri) {
        scanningForFont = true
        worker.submit {
            val displayName = runCatching {
                contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
            // The titles that already have game data get the file straight away;
            // the app-level copy covers every import that comes later.
            val targets = listOf("th06", "th07", "th08").filter { GameRegistry(this).isImported(it) }
            val outcome = FontInstaller(contentResolver).install(uri, displayName, targets, filesDir)
            publish {
                scanningForFont = false
                when (outcome) {
                    is FontInstaller.Outcome.Installed -> {
                        fontScan = null
                        fontSetupError = null
                        finishFontSetup(outcome.notice)
                    }
                    is FontInstaller.Outcome.Rejected -> {
                        // Kept on the screen rather than in the launcher's message
                        // line, which the screen covers: a reason the player
                        // cannot see is why they cannot try again.
                        fontSetupError = outcome.reason
                        fontSetupVisible = true
                        fontScan = DeviceFontScan.Result.NotFound(searchedSharedStorage = false)
                    }
                }
                refreshGameStates()
            }
        }
    }

    /** Closes the screen and says what happened, in the launcher's own message area. */
    private fun finishFontSetup(notice: String) {
        fontSetupVisible = false
        appFontInstalled = FontStore.isInstalled(filesDir)
        announcement = notice
    }

    /**
     * The player chose to continue without supplying MS Gothic of their own.
     *
     * Remembered so the screen is not shown again on every start. Nothing is
     * broken by this choice: every game still draws its text with the font the app
     * ships, and MS Gothic stays available from a title's page if they change
     * their mind.
     */
    private fun dismissFontSetup() {
        fontSetupVisible = false
        fontSetupDismissed = true
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit()
            .putBoolean(FONT_SETUP_DISMISSED, true)
            .apply()
        announcement = "Using the font that comes with the app. A game still needs no font of " +
            "your own; you can add ${FontStore.FILE_NAME} from a title's page at any time."
    }

    /**
     * Asks for the font file, for one title.
     *
     * TH06 and TH07 both open `msgothic.ttc` by name from their own game
     * directory, and Windows keeps it in `C:\Windows\Fonts` rather than beside
     * the game — so the folder import usually cannot supply it. This copies the
     * chosen file in, so a title whose data is already imported does not have to
     * be imported again to get a font.
     */
    private fun requestFont(gameId: String) {
        if (importingGame != null) return
        pendingFontGame = gameId
        announcement = "Select ${FontInstallRules.FILE_NAME} (in C:\\Windows\\Fonts on Windows)."
        fontPicker.launch(arrayOf("*/*"))
    }

    /**
     * A font the player picked from a title's page.
     *
     * Kept separate from the first-launch install only in what it says: both write
     * the app's copy, so a font installed for one title is also there for a title
     * imported later.
     */
    private fun installFont(uri: Uri, gameId: String) {
        importingGame = gameId
        announcement = "Installing the font for ${titleName(gameId)}…"
        importJob = worker.submit {
            try {
                // Only a title that already has game data: a font in an empty
                // directory would leave the launcher claiming more than is there.
                // The app-level copy is written either way, so the pick is not
                // wasted when the game is imported afterwards.
                val targets = listOf(gameId).filter { GameRegistry(this).isImported(it) }
                val displayName = runCatching {
                    contentResolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                }.getOrNull()
                val outcome = FontInstaller(contentResolver).install(uri, displayName, targets, filesDir)
                publish {
                    announcement = when (outcome) {
                        is FontInstaller.Outcome.Installed -> outcome.notice
                        is FontInstaller.Outcome.Rejected -> outcome.reason
                    }
                    refreshGameStates()
                }
            } catch (failure: Exception) {
                publish {
                    announcement = "Could not install the font. " +
                        (failure.message ?: failure.javaClass.simpleName)
                    refreshGameStates()
                }
            } finally {
                importJob = null
                publish {
                    importingGame = null
                    refreshGameStates()
                }
            }
        }
    }

    /**
     * Opens a folder picker for one title.
     *
     * The whole install is in one folder, so there is nothing to ask for twice and
     * no order to get wrong: pick it once and the importer takes what it needs.
     */
    private fun requestImport(gameId: String) {
        if (importingGame != null) return
        pendingGame = gameId
        announcement = "Select the folder that contains your ${titleName(gameId)} files."
        folderPicker.launch(null)
    }

    /** Opens SAF individual multi-file selection for TH08 (`th08.dat`, `thbgm.dat`, `.pak`). */
    private fun requestTh08Files() {
        if (importingGame != null) return
        pendingGame = "th08"
        announcement = "Select th08.dat (or th08.pak), and optionally thbgm.dat (or thbgm.pak) for music."
        th08FilesPicker.launch(arrayOf("*/*"))
    }

    private fun importTh08Files(uris: List<Uri>) {
        if (activeImport != null) {
            importingGame = activeImport
            return
        }
        pendingGame = null
        importingGame = "th08"
        messageGame = "th08"
        announcement = "Copying and validating TH08 files…"
        importJob = worker.submit {
            activeImport = "th08"
            try {
                val outcome = Th08FileImporter(contentResolver).importFiles(uris, filesDir)
                publish {
                    messageGame = "th08"
                    announcement = when (outcome) {
                        is Th08FileImporter.Outcome.Installed -> {
                            refreshGameStates()
                            val list = outcome.names.joinToString(", ")
                            val musicNote = if (outcome.musicIncluded) {
                                "Music archive installed."
                            } else {
                                "No thbgm.dat/thbgm.pak installed yet — the game runs with SFX only; " +
                                    "you can pick thbgm.dat later to add music."
                            }
                            "TH08 installed ($list). $musicNote"
                        }
                        is Th08FileImporter.Outcome.Rejected -> {
                            refreshGameStates()
                            outcome.reason
                        }
                    }
                    refreshGameStates()
                }
            } catch (failure: Exception) {
                publish {
                    messageGame = "th08"
                    announcement = "Could not install TH08. " +
                        (failure.message ?: failure.javaClass.simpleName) +
                        " Files already in place were kept."
                    refreshGameStates()
                }
            } finally {
                importJob = null
                publish {
                    importingGame = null
                    pendingGame = null
                    refreshGameStates()
                }
                activeImport = null
            }
        }
    }

    /**
     * Copies a whole game folder in one go.
     *
     * Which files are needed, and what to say when one is missing, is
     * [FolderImport]'s job; this only moves the bytes and reports the result.
     * Music is copied when the folder has it and never blocks Play.
     */
    private fun importFolder(tree: Uri) {
        // A configuration change re-registers the picker; if the previous instance
        // already started an import, this one must not start a second copy over the
        // same private directory.
        if (activeImport != null) {
            importingGame = activeImport
            return
        }
        val game = pendingGame ?: return
        pendingGame = null
        importingGame = game
        announcement = "Copying ${titleName(game)} files from the folder you chose…"
        importJob = worker.submit {
            activeImport = game
            try {
                val outcome = FolderGameImporter(contentResolver).import(game, tree, filesDir)
                publish {
                    announcement = when (outcome) {
                        is FolderGameImporter.Outcome.Installed -> {
                            refreshGameStates()
                            val list = outcome.names.joinToString(", ")
                            val notices = buildList {
                                if (!outcome.musicIncluded) {
                                    add(
                                        "The folder had no thbgm.dat, so the game will start without " +
                                            "music. Add it to the folder and import again to get sound."
                                    )
                                }
                                // Not a warning any more: the app ships a font, so the
                                // absence of msgothic.ttc costs nothing. Mentioned only
                                // because the original face is what some players want.
                                if (game == "th06" && outcome.missingFont) {
                                    add(
                                        "The folder had no msgothic.ttc, so the text will use the font " +
                                            "that comes with the app. You can add the original from this " +
                                            "game's page."
                                    )
                                }
                            }
                            "${titleName(game)} installed ($list). " + notices.joinToString(" ")
                        }
                        is FolderGameImporter.Outcome.Rejected -> {
                            refreshGameStates()
                            outcome.reason
                        }
                    }
                    refreshGameStates()
                }
            } catch (failure: Exception) {
                publish {
                    announcement = "Could not install ${titleName(game)}. " +
                        (failure.message ?: failure.javaClass.simpleName) +
                        " Files already in place were kept."
                    refreshGameStates()
                }
            } finally {
                importJob = null
                publish {
                    importingGame = null
                    pendingGame = null
                    refreshGameStates()
                }
                activeImport = null
            }
        }
    }

    /**
     * Fetches the English patch for [gameId] and writes it over the installed
     * archives, then re-checks the install so Play reflects what is on disk.
     */
    private fun installTranslation(gameId: String) {
        if (translatingGame != null || importingGame != null) return
        if (!PatchInstallPlan.supportedFor(gameId)) {
            announcement = "Translations are not available for ${titleName(gameId)}: its text " +
                "lives inside ${titleName(gameId)}'s own data, which cannot be replaced file by file."
            return
        }
        translatingGame = gameId
        announcement = "Contacting Touhou Patch Center for the English patch…"
        worker.submit {
            val installer = TranslationInstaller(File(filesDir, "games"))
            val result = runCatching {
                val offer = installer.offersFor(gameId).firstOrNull()
                    ?: error("Touhou Patch Center lists no English patch this game can load")
                val patch = installer.patch(offer.repository, offer.patchId)
                installer.install(gameId, patch) { message ->
                    publish { announcement = "$message for ${titleName(gameId)}…" }
                }
            }
            publish {
                translatingGame = null
                refreshGameStates()
                announcement = result.fold(
                    onSuccess = { names ->
                        if (names.isEmpty()) {
                            "The translation changed no files."
                        } else {
                            "English translation installed (${names.joinToString(", ")})."
                        }
                    },
                    onFailure = { failure ->
                        "Could not install the translation: " +
                            (failure.message ?: failure.javaClass.simpleName) +
                            " Nothing was changed."
                    }
                )
            }
        }
    }

    private fun publish(update: MainActivity.() -> Unit) {
        val target = listener?.get() ?: return
        target.runOnUiThread { target.update() }
    }

    /**
     * True only when nothing can draw text and the app cannot fix it.
     *
     * Deliberately not "no font file is present": the bundled font is written
     * when a title is launched, so testing the files here would show a first
     * screen for a problem the app solves two seconds later. What matters is
     * whether *any* working source exists — the app's own copy, which every
     * imported title receives, or a font already in a title's directory.
     */
    private fun needsFontSetup(): Boolean = FontSetupState.offer(
        fontWorks = appFontInstalled || th06FontInstalled || th07FontInstalled || th08FontInstalled,
        bundledAvailable = bundledFontAvailable
    ) == FontSetupState.Offer.REQUIRED

    private fun refreshGameStates() {
        val registry = GameRegistry(this)
        th06Installed = registry.isImported("th06")
        th07Installed = registry.isImported("th07")
        th08Installed = registry.isImported("th08")
        // Reported separately from "installed": the font is what makes a launch
        // that would otherwise stop at startup succeed, so it gets its own state.
        th06FontInstalled = registry.hasFont("th06")
        th07FontInstalled = registry.hasFont("th07")
        th08FontInstalled = registry.hasFont("th08")
        th08MusicInstalled = Th08ImportRules.hasMusic(File(filesDir, Th08LaunchConfig.DATA_RELATIVE_DIR))
        // The app-level copy is separate from the per-title ones: it is what a
        // game imported later receives, and what the first-launch screen checks.
        appFontInstalled = FontStore.isInstalled(filesDir)
    }

    /**
     * Gives the app's font to any title that has game data but no font.
     *
     * Runs on the worker because it copies the file: `msgothic.ttc` is around ten
     * megabytes, and this is called from `onResume`, where blocking the main
     * thread would be felt. In the steady state it is a size comparison per title,
     * because a copy that is already the same size is left alone.
     *
     * This is what makes a font installed before a game reach that game: the game
     * activity also checks before the engine starts, but that only runs when the
     * player presses Play.
     */
    private fun backfillFonts() {
        // Read on the main thread and captured: `assets` and `filesDir` from the
        // worker would be reaching into the activity at an arbitrary later time.
        val appCopy = FontStore.isInstalled(filesDir)
        // Nothing installed and nothing to fall back on: no timer here, but the
        // title can still receive the bundled font when it is launched, which is
        // the only moment the engine looks.
        if (!appCopy && !bundledFontAvailable) return
        val assetManager = assets
        val storage = filesDir
        worker.submit {
            val before = listOf("th06", "th07", "th08").associateWith { GameRegistry(this).hasFont(it) }
            runCatching {
                if (appCopy) FontStore.installIntoAll(storage)
                // A font the player installed wins; the bundled one only fills a
                // gap, so a game never stops for want of a file the APK contains.
                BundledFont.installIntoGames(assetManager, storage)
            }
            val after = listOf("th06", "th07", "th08").associateWith { GameRegistry(this).hasFont(it) }
            if (before != after) {
                publish { refreshGameStates() }
            }
        }
    }

    override fun onDestroy() {
        // The shared worker is deliberately not cancelled or shut down here: an
        // import that started before a rotation or finish must complete and be
        // adopted by the next activity instance (which reads activeImport).
        listener?.let { reference -> if (reference.get() === this) reference.clear() }
        super.onDestroy()
    }

    companion object {
        private const val PREFERENCES = "launcher_preferences"
        private const val DARK_THEME = "dark_theme"
        /** Set when the player chose to continue without the font. */
        private const val FONT_SETUP_DISMISSED = "font_setup_dismissed"
        private const val STATE_PENDING_GAME = "pending_game"
        // Public because Th07GameActivity is Java, and `internal` Kotlin members
        // are not visible to Java sources compiled in the same module. A `const`
        // already compiles to a static field, so @JvmField cannot be added to it.
        const val EXTRA_LAUNCH_FAILURE_TITLE = "launch_failure_title"
        const val EXTRA_LAUNCH_FAILURE_REASON = "launch_failure_reason"
        /**
         * Save directory, relative to filesDir. Shared with the game activity so
         * the crash note is looked for where the engine writes it.
         */
        const val TH06_SAVE_DIRECTORY = "saves/th06"
        const val EXTRA_LAUNCH_FAILURE_LOG = "launch_failure_log"

        private const val STARTER_ANNOUNCEMENT =
            "Open a title to import its data. No game data is bundled with this app."

        private val worker: ExecutorService = Executors.newSingleThreadExecutor()
        private var importJob: Future<*>? = null

        @Volatile
        private var activeImport: String? = null

        /** Weak reference to the visible activity so background results never leak or target a dead instance. */
        private var listener: WeakReference<MainActivity>? = null
    }
}

// ---------------------------------------------------------------------------
// Theme
// ---------------------------------------------------------------------------

private val ComponentShape = RoundedCornerShape(6.dp)
private val ButtonShape = RoundedCornerShape(6.dp)
private val CardShape = RoundedCornerShape(8.dp)
private val CollectionShapes = Shapes(
    extraSmall = ComponentShape,
    small = ComponentShape,
    medium = ButtonShape,
    large = CardShape,
    extraLarge = CardShape
)

private enum class Destination(val title: String) {
    Home("Home"), Library("Library"), Settings("Settings");

    @Composable
    fun icon() {
        val image = when (this) {
            Home -> Icons.Outlined.Home
            Library -> Icons.Outlined.GridView
            Settings -> Icons.Outlined.Settings
        }
        Icon(imageVector = image, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TouhouTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    // Dark is the product's default look; the light palette stays available
    // from Settings and keeps the same structure.
    val light = lightColorScheme(
        primary = Color(0xFF111111),
        onPrimary = Color(0xFFFFFFFF),
        secondary = Color(0xFFC40812),
        onSecondary = Color(0xFFFFFFFF),
        background = Color(0xFFFAFAFA),
        onBackground = Color(0xFF111111),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF111111),
        surfaceVariant = Color(0xFFF2F2F2),
        onSurfaceVariant = Color(0xFF666666),
        outline = Color(0xFFDDDDDD),
        outlineVariant = Color(0xFFEDEDED),
        error = Color(0xFFDC2626)
    )
    val dark = darkColorScheme(
        primary = Color(0xFFFFFFFF),
        onPrimary = Color(0xFF000000),
        secondary = Color(0xFFFF2A2A),
        onSecondary = Color(0xFF000000),
        background = Color(0xFF000000),
        onBackground = Color(0xFFF5F5F5),
        surface = Color(0xFF0B0B0B),
        onSurface = Color(0xFFF5F5F5),
        surfaceVariant = Color(0xFF191919),
        onSurfaceVariant = Color(0xFFA8A8A8),
        outline = Color(0xFF3A3A3A),
        outlineVariant = Color(0xFF232323),
        error = Color(0xFFFF6B6B)
    )
    MaterialTheme(
        colorScheme = if (darkTheme) dark else light,
        shapes = CollectionShapes,
        content = content
    )
}

// ---------------------------------------------------------------------------
// App shell
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TouhouApp(
    th06Installed: Boolean,
    th07Installed: Boolean,
    th08Installed: Boolean,
    th06FontInstalled: Boolean,
    th07FontInstalled: Boolean,
    th08FontInstalled: Boolean,
    th08MusicInstalled: Boolean,
    importingGame: String?,
    translatingGame: String?,
    announcement: String,
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    /** True when the on-screen game buttons go on the left. */
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    onImport: (String) -> Unit,
    onImportFiles: () -> Unit,
    onPlay: (String) -> Unit,
    onTranslate: (String) -> Unit,
    onInstallFont: (String) -> Unit,
    showMessageOverTitle: Boolean,
    /** Which title the current message is about, or null for one about the app. */
    messageGame: String?,
    onMessageSeen: () -> Unit,
    /** The report for the message on screen, when there is one. */
    currentReport: String?,
    onCopyLog: () -> Unit,
    fontSetup: FontSetupUi,
    onSetupPermission: () -> Unit,
    onSetupScan: () -> Unit,
    onSetupPickFolder: () -> Unit,
    onSetupPickFile: () -> Unit,
    onSetupInstallFound: (Uri) -> Unit,
    onSetupSkip: () -> Unit
) {
    var destinationName by rememberSaveable { mutableStateOf(Destination.Home.name) }
    var selectedGame by rememberSaveable { mutableStateOf<String?>(null) }
    val destination = Destination.valueOf(destinationName)
    BackHandler(enabled = selectedGame != null) { selectedGame = null }
    // A failed launch arrives with the title page possibly still open; close it so
    // the reason is on screen rather than behind a page.
    LaunchedEffect(showMessageOverTitle) {
        if (showMessageOverTitle) {
            selectedGame = null
            onMessageSeen()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectedGame != null) titleName(selectedGame!!) else "Touhou",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (selectedGame != null) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.secondary
                    )
                },
                navigationIcon = {
                    if (selectedGame != null) {
                        IconButton(onClick = { selectedGame = null }) {
                            Icon(Icons.Outlined.ArrowBack, contentDescription = "Back to titles")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Destination.entries.forEach { item ->
                            val selected = destination == item && selectedGame == null
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .background(
                                        color = if (selected) MaterialTheme.colorScheme.surfaceVariant
                                        else Color.Transparent,
                                        shape = ComponentShape
                                    )
                                    .selectable(
                                        selected = selected,
                                        role = Role.Tab,
                                        onClick = {
                                            destinationName = item.name
                                            selectedGame = null
                                        }
                                    )
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                item.icon()
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.onBackground
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val game = selectedGame
                if (fontSetup.visible) {
                    // Shown in place of the library rather than over it: a first
                    // launch should have one thing to do, not a dialog on top of
                    // controls that cannot be used yet.
                    FontSetupScreen(
                        setup = fontSetup,
                        onPermission = onSetupPermission,
                        onScanFolder = onSetupPickFolder,
                        onPickFile = onSetupPickFile,
                        onInstallFound = onSetupInstallFound,
                        onSkip = onSetupSkip
                    )
                } else if (game != null) {
                    TitlePage(
                        gameId = game,
                        installed = when (game) {
                            "th06" -> th06Installed
                            "th07" -> th07Installed
                            "th08" -> th08Installed
                            else -> false
                        },
                        fontInstalled = when (game) {
                            "th06" -> th06FontInstalled
                            "th07" -> th07FontInstalled
                            "th08" -> th08FontInstalled
                            else -> false
                        },
                        musicInstalled = if (game == "th08") th08MusicInstalled else false,
                        isImporting = importingGame == game,
                        isTranslating = translatingGame == game,
                        statusOverride = if (
                            importingGame == null &&
                            translatingGame == null &&
                            (messageGame == null || messageGame == game)
                        ) {
                            announcement
                        } else {
                            null
                        },
                        currentReport = currentReport,
                        onCopyLog = onCopyLog,
                        onImport = onImport,
                        onImportFiles = onImportFiles,
                        onPlay = onPlay,
                        onTranslate = onTranslate,
                        onInstallFont = onInstallFont
                    )
                } else {
                    when (destination) {
                        Destination.Home, Destination.Library -> TitleRow(
                            th06Installed,
                            th07Installed,
                            th08Installed,
                            statusGame = messageGame,
                            status = announcement,
                            showCopyLog = LaunchReport.shouldOffer(announcement, currentReport),
                            onCopyLog = onCopyLog,
                            onOpenGame = { selectedGame = it }
                        )
                        Destination.Settings -> SettingsScreen(
                            darkTheme = darkTheme,
                            onDarkThemeChanged = onDarkThemeChanged,
                            leftHanded = leftHanded,
                            onLeftHandedChanged = onLeftHandedChanged
                        )
                    }
                    // The launcher's messages used to be rendered only on a title
                    // page, so anything said while the library was showing -- above
                    // all why a game had just stopped -- was never on screen at all.
                    //
                    // A message about one game now appears on that game's card instead
                    // (see TitleRow's status), so it is not shown again here: a player
                    // opening the other game used to be told about a crash in this one.
                    // Only messages about the app as a whole land on this line.
                    if (messageGame == null) {
                        StatusLine(announcement)
                        CopyLogButton(
                            // Keyed to the message, so a report that arrives after a
                            // newer message does not offer itself as that message's log.
                            visible = LaunchReport.shouldOffer(announcement, currentReport),
                            onCopy = onCopyLog
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Poster row: artwork fills the tile, title is drawn over the image
// ---------------------------------------------------------------------------

@Composable
private fun TitleRow(
    th06Installed: Boolean,
    th07Installed: Boolean,
    th08Installed: Boolean,
    /** Which title the current message is about, or null for one about the app. */
    statusGame: String?,
    status: String,
    showCopyLog: Boolean,
    onCopyLog: () -> Unit,
    onOpenGame: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        for ((gameId, installed) in listOf(
            "th06" to th06Installed,
            "th07" to th07Installed,
            "th08" to th08Installed
        )) {
            Column(Modifier.weight(1f)) {
                PosterTile(gameId, installed, onOpenGame)
                // A failure is about one game, so it is shown on that game's card and
                // nowhere else: a player opening the other game is not told about a
                // crash they were not running, and is not offered its log.
                if (statusGame == gameId) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    CopyLogButton(visible = showCopyLog, onCopy = onCopyLog)
                }
            }
        }
    }
}

@Composable
private fun PosterTile(
    gameId: String,
    installed: Boolean,
    onOpenGame: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4f)
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClickLabel = "Open ${titleName(gameId)}") { onOpenGame(gameId) }
            .semantics(mergeDescendants = true) {
                contentDescription = if (installed) {
                    "${titleName(gameId)}, data installed"
                } else {
                    "${titleName(gameId)}, data not installed"
                }
            }
    ) {
        Image(
            painter = painterResource(coverResource(gameId)),
            contentDescription = null, // the tile itself carries the accessible name
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        // Bottom scrim so the title stays legible over any artwork.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1f to Color(0xE6000000)
                    )
                )
        )
        Text(
            titleSubtitle(gameId),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.82f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * What the first-launch font screen is told to show.
 *
 * A plain value rather than a set of flags: the screen has one job, and every
 * combination it can render is decided in [FontSetupState] where it is tested.
 */
private data class FontSetupUi(
    val visible: Boolean,
    val message: FontSetupState.ScanMessage,
    val installLabel: String,
    /** A readable copy the search found, if any. */
    val foundUri: Uri?,
    val showPermission: Boolean,
    val scanning: Boolean,
    /** A failure to show in place, such as a file that was not a font. */
    val error: String?
)

/**
 * The launcher's current message.
 *
 * A single composable used by both the library and a title page: previously each
 * had its own copy, and the library had none, which is why a message about a game
 * that had just stopped was invisible on the screen the app opens on.
 */
@Composable
private fun StatusLine(message: String) {
    if (message.isBlank()) return
    Text(
        message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

/** How long the copied confirmation stays on the button before it resets. */
private const val COPIED_LABEL_MILLIS = 2_000L

/**
 * The one control that turns "it crashed" into something reportable.
 *
 * Present only when the message on screen is a failure with a report behind it, so
 * it never appears beside an ordinary message and never copies a stale report. The
 * confirmation is a short change of the button's own label rather than a toast: the
 * thing to paste is already on the clipboard at that point, and the label is where
 * the player is already looking.
 */
@Composable
private fun CopyLogButton(visible: Boolean, onCopy: () -> Unit) {
    if (!visible) return
    var copied by remember { mutableStateOf(false) }
    // Resets after a moment so a second copy works. The delay is a suspended
    // continuation rather than a coroutine `delay`: this module does not otherwise
    // depend on kotlinx-coroutines, and the effect's own cancellation means the
    // pending callback cannot touch a screen that has already closed.
    LaunchedEffect(copied) {
        if (!copied) return@LaunchedEffect
        suspendCancellableCoroutine<Unit> { resume ->
            android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed({ if (resume.isActive) resume.resume(Unit) }, COPIED_LABEL_MILLIS)
        }
        copied = false
    }
    OutlinedButton(
        onClick = {
            onCopy()
            copied = true
        },
        shape = ButtonShape,
        modifier = Modifier.fillMaxWidth().height(44.dp)
    ) {
        Text(
            if (copied) "Error log copied to clipboard" else "Copy error log",
            fontWeight = FontWeight.SemiBold
        )
    }
}

// ---------------------------------------------------------------------------
// The font screen: the original font, offered rather than demanded
// ---------------------------------------------------------------------------

/**
 * Where a player adds the original font, if they want it.
 *
 * A game always has a font to draw with, because the app ships one, so this is a
 * preference screen rather than a gate. It is reachable from a title's page, and
 * shown at startup only in a build that somehow lacks the bundled font — the one
 * case where a game really could not start.
 *
 * The search matters because the font is not part of any game install: Windows
 * keeps it in `C:\Windows\Fonts`, so people often have it on a PC but not on the
 * device. It looks for a copy already on the device and offers both a folder to
 * search and a file to pick. "Continue without it" is always available, because
 * the font may be somewhere the app cannot see and nothing depends on it.
 */
@Composable
private fun FontSetupScreen(
    setup: FontSetupUi,
    onPermission: () -> Unit,
    onScanFolder: () -> Unit,
    onPickFile: () -> Unit,
    onInstallFound: (Uri) -> Unit,
    onSkip: () -> Unit
) {
    // No scroll container of its own: this renders inside the library's scrolling
    // column, and nesting a second one in the same direction leaves the inner one
    // with no viewport to scroll.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "The original font (optional)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        // A game already draws its text with the font this app ships, so this is
        // offered as a preference and never as a step that must be taken. Saying
        // otherwise would send people hunting for a file they do not need.
        Text(
            "The games already have a font and run without this. Both were drawn with " +
                "${FontStore.FILE_NAME} — the font Windows calls MS Gothic — and adding it makes " +
                "the menus look the way they did originally.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "${FontStore.FILE_NAME} belongs to Microsoft and cannot be included with this app. If " +
                "you have a Windows PC it is in C:\\Windows\\Fonts; copy it to this device, or " +
                "point the app at it wherever it already is.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = MaterialTheme.shapes.medium
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Look for it on this device", style = MaterialTheme.typography.titleSmall)
                if (setup.scanning) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Searching…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(
                        when (setup.message) {
                            FontSetupState.ScanMessage.NOT_LOOKED -> "Not searched yet."
                            FontSetupState.ScanMessage.FOUND_ON_DEVICE ->
                                "Found a copy on this device. Nothing else is needed."
                            FontSetupState.ScanMessage.NOT_FOUND ->
                                "No copy in the places this app can read. It may still be elsewhere " +
                                    "on the device, for example inside another app's storage."
                            FontSetupState.ScanMessage.NOT_FOUND_LOOKED_PARTIALLY ->
                                "The app is not allowed to look through this device's files, so this " +
                                    "is not a complete answer. Choosing a folder below searches it " +
                                    "without any permission."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        }

        if (setup.error != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    setup.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .padding(12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        // The found copy first: it is the shortest route to a working install.
        if (setup.foundUri != null && !setup.scanning) {
            Button(
                onClick = { onInstallFound(setup.foundUri) },
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text("Install the copy found on this device", fontWeight = FontWeight.SemiBold)
            }
        }

        OutlinedButton(
            onClick = onScanFolder,
            enabled = !setup.scanning,
            shape = ButtonShape,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Text("Search a folder")
        }

        if (setup.showPermission) {
            OutlinedButton(
                onClick = onPermission,
                enabled = !setup.scanning,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text("Allow file access, then search this device")
            }
        }

        Button(
            onClick = onPickFile,
            enabled = !setup.scanning,
            shape = ButtonShape,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Text(setup.installLabel, fontWeight = FontWeight.SemiBold)
        }

        TextButton(
            onClick = onSkip,
            enabled = !setup.scanning,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Continue without it")
        }
        Text(
            "Games run either way. This only changes which font the text is drawn with, and you " +
                "can do it later from the game's page.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------------------------
// Title page: everything about one game, shown only after opening it
// ---------------------------------------------------------------------------

@Composable
private fun TitlePage(
    gameId: String,
    installed: Boolean,
    fontInstalled: Boolean,
    musicInstalled: Boolean,
    isImporting: Boolean,
    isTranslating: Boolean,
    statusOverride: String?,
    /** The report for the message on screen, when there is one. */
    currentReport: String?,
    onCopyLog: () -> Unit,
    onImport: (String) -> Unit,
    onImportFiles: () -> Unit,
    onPlay: (String) -> Unit,
    onTranslate: (String) -> Unit,
    onInstallFont: (String) -> Unit
) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(CardShape)
        ) {
            Image(
                painter = painterResource(coverResource(gameId)),
                contentDescription = "${titleName(gameId)} artwork",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xFF000000))
                    )
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Both shipped titles now have an integrated engine; the guard stays
            // so a title without one cannot offer a Play control that would only
            // ever launch something invented.
            if (playableTitle(gameId)) {
                Button(
                    onClick = { onPlay(gameId) },
                    enabled = installed && !isImporting,
                    shape = ButtonShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.weight(1f).height(44.dp)
                ) {
                    Text("Play", fontWeight = FontWeight.SemiBold)
                }
            }
            OutlinedButton(
                onClick = { if (gameId == "th08") onImportFiles() else onImport(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                // Full width when it is the only control on the row.
                modifier = if (playableTitle(gameId)) Modifier.weight(1f).height(44.dp)
                else Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(
                    when {
                        gameId == "th08" && installed -> "Import / add files"
                        gameId == "th08" -> "Select game files"
                        installed -> "Choose the folder again"
                        else -> "Select game folder"
                    }
                )
            }
        }

        if (gameId == "th08") {
            OutlinedButton(
                onClick = { onImport(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(if (installed) "Choose the folder again" else "Select game folder")
            }
            if (installed) {
                Text(
                    if (musicInstalled) {
                        "TH08 data ready · Music archive installed (thbgm.dat / thbgm.pak)."
                    } else {
                        "TH08 data ready · No music archive yet (optional: select thbgm.dat or thbgm.pak)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // The games draw their text with MS Gothic, which Windows keeps in its own
        // font folder rather than beside the game. The app now ships a
        // redistributable Japanese font, so this is a *choice*: install MS Gothic
        // to get the original face, or keep the bundled one. Worded as the
        // preference it is, never as a step the game is waiting for.
        if (installed) {
            OutlinedButton(
                onClick = { onInstallFont(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(
                    when {
                        fontInstalled -> "Use a different font (e.g. MS Gothic)"
                        else -> "Install MS Gothic (optional)"
                    }
                )
            }
        }

        // Translations are only offered where they can actually change what the
        // game displays; elsewhere the control is absent rather than disabled so
        // it never implies a feature that will not work.
        if (installed && PatchInstallPlan.supportedFor(gameId)) {
            OutlinedButton(
                onClick = { onTranslate(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(if (isTranslating) "Installing translation…" else "Install English translation")
            }
        }

        // Import progress and results. Nothing here appears on the poster row.
        when {
            isImporting -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                CircularProgressIndicator(
                    Modifier.size(18.dp).semantics { contentDescription = "Import in progress" },
                    strokeWidth = 2.dp
                )
                Text(
                    "Copying and validating files. Keep the app open.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            isTranslating -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                CircularProgressIndicator(
                    Modifier.size(18.dp).semantics { contentDescription = "Translation install in progress" },
                    strokeWidth = 2.dp
                )
                Text(
                    "Downloading the English patch from Touhou Patch Center and replacing this " +
                        "game's text archives.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            statusOverride != null -> {
                Text(
                    statusOverride,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                CopyLogButton(
                    visible = LaunchReport.shouldOffer(statusOverride, currentReport),
                    onCopy = onCopyLog
                )
            }
            !installed -> Text(
                if (gameId == "th08") {
                    "No game data installed. Select th08.dat (or th08.pak) — and optionally " +
                        "thbgm.dat (or thbgm.pak) for music — using individual files or a game folder."
                } else {
                    "No game data installed. Select the folder that contains your own copy of this " +
                        "game's files. Music is used if it is in the folder and never required."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
private fun SettingsScreen(
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = CardShape,
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Dark appearance", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "On by default.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DarkAppearanceToggle(checked = darkTheme, onCheckedChange = onDarkThemeChanged)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Left-handed controls", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Puts the on-screen buttons on the left. The joystick is the whole " +
                                "screen either way, so the other thumb still steers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LeftHandedToggle(checked = leftHanded, onCheckedChange = onLeftHandedChanged)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    "Game data is imported from a folder you choose and copied into private app storage. " +
                        "No copyrighted game files are bundled or downloaded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * The left-handed switch.
 *
 * Deliberately the same widget as [DarkAppearanceToggle] and made the same way: a
 * 48dp toggleable box with a switch role and an accessible name, so TalkBack announces
 * a switch and the touch target is the platform minimum rather than the drawn track.
 */
@Composable
private fun LeftHandedToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = "Left-handed controls" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .clip(ButtonShape)
                .background(
                    if (checked) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .border(
                    width = 1.dp,
                    color = if (checked) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.outline,
                    shape = ButtonShape
                ),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                Modifier
                    .padding(horizontal = 4.dp)
                    .size(16.dp)
                    .background(
                        if (checked) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        ComponentShape
                    )
            )
        }
    }
}

@Composable
private fun DarkAppearanceToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = "Dark appearance" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .clip(ButtonShape)
                .background(
                    if (checked) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .border(
                    width = 1.dp,
                    color = if (checked) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.outline,
                    shape = ButtonShape
                ),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                Modifier
                    .padding(horizontal = 4.dp)
                    .size(16.dp)
                    .background(
                        if (checked) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        ComponentShape
                    )
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Copy and resources
// ---------------------------------------------------------------------------

/** True for titles with an integrated engine, i.e. one that can be launched. */
private fun playableTitle(gameId: String): Boolean = gameId == "th06" || gameId == "th07" || gameId == "th08"

/**
 * Artwork is original art drawn for this project; no official Touhou assets are
 * bundled. The full title is drawn over each poster, so cards no longer carry a
 * separate label block.
 */
private fun coverResource(gameId: String): Int = when (gameId) {
    "th06" -> R.drawable.th06_poster
    "th08" -> R.drawable.th08_poster
    else -> R.drawable.th07_poster
}

/**
 * The label shown on a title card and in messages.
 *
 * The cards are artwork plus a game number, so the launcher names a title the way
 * the community does ("TH06"), not by an English subtitle. [titleSubtitle] keeps
 * the full name for places that need to be unambiguous.
 */
private fun titleName(gameId: String): String = when (gameId) {
    "th06" -> "TH06"
    "th07" -> "TH07"
    "th08" -> "TH08"
    else -> gameId.uppercase()
}

/** Full English name, used only where a bare number would be ambiguous. */
private fun titleSubtitle(gameId: String): String = when (gameId) {
    "th06" -> "Embodiment of Scarlet Devil"
    "th07" -> "Perfect Cherry Blossom"
    "th08" -> "Imperishable Night"
    else -> ""
}
