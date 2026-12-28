package org.touhou.android

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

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
    private lateinit var fontPicker: ActivityResultLauncher<Array<String>>
    /** Folder picker for "look in a folder" on the font screen. */
    private lateinit var fontFolderPicker: ActivityResultLauncher<Uri?>
    private lateinit var fontPermissionRequest: ActivityResultLauncher<Array<String>>
    private lateinit var installPermissionLauncher: ActivityResultLauncher<Intent>
    // Issue #19: data folder picker
    private lateinit var dataFolderPicker: ActivityResultLauncher<Uri?>
    private lateinit var saveImportPicker: ActivityResultLauncher<Array<String>>
    /** Backup zips found in the media backups folder, newest first. */
    private var saveBackups by mutableStateOf<List<File>>(emptyList())
    /** Whether the Save Manager dialog is showing. */
    private var showSaveBackups by mutableStateOf(false)
    /** Games that currently have saves to export, for per-game backup rows. */
    private var saveExportGames by mutableStateOf<List<String>>(emptyList())
    // Developer mode overlay permission
    private lateinit var overlayPermissionLauncher: ActivityResultLauncher<Intent>
    private lateinit var diagnosticsExportPicker: ActivityResultLauncher<String>
    private var updateCoordinator: AppUpdateCoordinator? = null
    private var updateState by mutableStateOf<UpdateUiState>(UpdateUiState.Idle)
    private var pendingInstallApkPath: String? = null
    private var pendingInstallRelease: UpdateRelease? = null
    private var installedVersionName: String = "1.1.0"
    private var installedVersionCode: Long = 10100L

    // ── Developer mode ──────────────────────────────────────────────
    private var developerMode by mutableStateOf(false)
    private var developerTapCount by mutableStateOf(0)
    private var developerMonitorShown by mutableStateOf(false)
    private var diagnosticIncidents by mutableStateOf<List<DiagnosticIncident>>(emptyList())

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
    private var th09Installed by mutableStateOf(false)
    private var th10Installed by mutableStateOf(false)
    private var th11Installed by mutableStateOf(false)
    private var th12Installed by mutableStateOf(false)
    private var th13Installed by mutableStateOf(false)
    private var th14Installed by mutableStateOf(false)
    private var th15Installed by mutableStateOf(false)
    private var th16Installed by mutableStateOf(false)
    private var th17Installed by mutableStateOf(false)
    private var th19Installed by mutableStateOf(false)
    private var th20Installed by mutableStateOf(false)
    private var th075Installed by mutableStateOf(false)
    private var th075FontInstalled by mutableStateOf(false)
    private var th095Installed by mutableStateOf(false)
    private var th095FontInstalled by mutableStateOf(false)
    /** Whether the font each engine draws its text with is in place. */
    private var th06FontInstalled by mutableStateOf(false)
    private var th07FontInstalled by mutableStateOf(false)
    private var th08FontInstalled by mutableStateOf(false)
    private var th09FontInstalled by mutableStateOf(false)
    private var th10FontInstalled by mutableStateOf(false)
    private var th11FontInstalled by mutableStateOf(false)
    private var th12FontInstalled by mutableStateOf(false)
    private var th13FontInstalled by mutableStateOf(false)
    private var th14FontInstalled by mutableStateOf(false)
    private var th15FontInstalled by mutableStateOf(false)
    private var th16FontInstalled by mutableStateOf(false)
    private var th17FontInstalled by mutableStateOf(false)
    private var th19FontInstalled by mutableStateOf(false)
    private var th20FontInstalled by mutableStateOf(false)
    private var th06Patched by mutableStateOf(false)
    private var th07Patched by mutableStateOf(false)
    private var th08Patched by mutableStateOf(false)
    private var th09Patched by mutableStateOf(false)
    private var th10Patched by mutableStateOf(false)
    private var th11Patched by mutableStateOf(false)
    private var th12Patched by mutableStateOf(false)
    private var th13Patched by mutableStateOf(false)
    private var th14Patched by mutableStateOf(false)
    private var th15Patched by mutableStateOf(false)
    private var th16Patched by mutableStateOf(false)
    private var th17Patched by mutableStateOf(false)
    private var th19Patched by mutableStateOf(false)
    private var th20Patched by mutableStateOf(false)
    private var th075Patched by mutableStateOf(false)
    private var th095Patched by mutableStateOf(false)
    /** Set while a translation is being downloaded and written. */
    private var translatingGame by mutableStateOf<String?>(null)
    /** Language repository manifest (null until fetched or loaded from cache). */
    private var languageManifest by mutableStateOf<LanguageRepository.Manifest?>(null)
    /** Release base that served [languageManifest]; packages download from there. */
    private var languageManifestBaseUrl by mutableStateOf(LanguageRepository.REPOSITORY_BASE)
    /** True when [languageManifest] is the on-device cache (repository unreachable). */
    private var languageManifestStale by mutableStateOf(false)
    /** Why discovery failed with nothing cached, shown in the language list. */
    private var languageRepoError by mutableStateOf<String?>(null)
    /** Last failed install per game, shown as "(language) failed to be fetched". */
    private var translationFailures by mutableStateOf<Map<String, TranslationFailure>>(emptyMap())
    /** True while the language list is being discovered from the server. */
    private var isTranslationDiscoveryInProgress by mutableStateOf(false)
    /** True while a translation download is showing progress in the UI. */
    private var isTranslating by mutableStateOf(false)
    /** Download progress 0.0–1.0 during translation install. */
    private var translationProgress by mutableStateOf(0f)
    /** Human-readable progress message during translation install. */
    private var translationProgressMessage by mutableStateOf("")
    private var announcement by mutableStateOf(STARTER_ANNOUNCEMENT)
    private var darkTheme by mutableStateOf(true)
    /**
     * Which side the in-game buttons go on. Read by Th06GameActivity.
     *
     * Seeded from [TouchPreferences.isLeftHanded] rather than a literal, because
     * left is what the app ships with and the default belongs in one place.
     */
    private var leftHanded by mutableStateOf(TouchPreferences.isLeftHanded(null))

    // The settings below used to be read straight out of SharedPreferences while
    // composing. A preferences read is not observable state, so tapping a choice
    // stored the value and drew nothing: the row only looked selected after the
    // screen was rebuilt from scratch. Each one is state here, written and stored
    // by the same setter, the way [darkTheme] and [leftHanded] already were.
    /** GPU/power mode: "performance", "balanced" or "power_saver". */
    private var gpuMode by mutableStateOf(TouchPreferences.GPU_MODE_PERFORMANCE)
    /** Movement scheme for the on-screen board. */
    private var touchControlMethod by mutableStateOf(TouchPreferences.CONTROL_METHOD_DEFAULT)

    /** Where the arrow-key pad sits; null follows the buttons. */
    private var arrowPadSide by mutableStateOf<TouchBoard.Handedness?>(null)
    /** Per-button adjustments made in the layout editor. */
    private var touchLayout by mutableStateOf(TouchLayout.DEFAULT)
    /** On-screen button cluster size multiplier. */
    private var touchButtonSize by mutableStateOf(1f)
    /** On-screen button opacity, 0.1–1.0. */
    private var touchButtonOpacity by mutableStateOf(0.85f)
    /** Analog stick dead zone, as a fraction of the board height. */
    private var touchJoystickDeadZone by mutableStateOf(0.06f)
    /** Language patch to install from Touhou Patch Center. */
    private var translationLanguage by mutableStateOf(TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT)
    /**
     * The launcher's own UI language: a qualifier such as "ja", or [AppLanguage.SYSTEM].
     *
     * The resources in play are fixed by [attachBaseContext] before any of this is
     * composed, so changing it stores the choice and recreates the activity rather
     * than trying to redraw strings that were resolved once.
     */
    private var appLanguage by mutableStateOf(AppLanguage.SYSTEM)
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

    /**
     * Choose the UI language before anything is inflated.
     *
     * Android resolves every string against the activity's configuration, and this is
     * the only hook that runs before that happens. [AppLanguage.SYSTEM] hands back the
     * context unchanged, so an install that never opened this setting behaves exactly
     * as it did before the setting existed.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        val stored = newBase
            .getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .getString(AppLanguage.KEY, AppLanguage.SYSTEM)
        super.attachBaseContext(AppLanguage.wrap(newBase, stored))
    }

    /**
     * Store a language choice and rebuild the activity so it takes effect.
     *
     * Recreating is what applies it: the strings this window already drew came from
     * the previous configuration, and swapping them one at a time would leave a screen
     * half in each language.
     */
    private fun changeAppLanguage(qualifier: String) {
        val chosen = AppLanguage.normalize(qualifier)
        if (chosen == appLanguage) return
        appLanguage = chosen
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putString(AppLanguage.KEY, chosen)
            .apply()
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashHandler()
        // Copy legacy internal saves/language packs into the shared media
        // layout (GameStorage). Off-thread, once per process, and the
        // legacy copies are left in place.
        GameStorage.migrateInBackground(
            this,
            listOf("th06", "th07", "th075", "th08", "th09", "th095", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20"),
        )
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
        // The font is one file which both engines open by name, so it is picked
        // with the same file picker rather than by importing a game folder again.
        // No MIME filter: Android reports .ttc as often nothing at all as it does
        // font/*, and a filter would hide the very file being asked for.
        // The only pick left is the first-launch screen's: a font is app-wide, so there
        // is nothing to choose per title any more.
        fontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) installFontForSetup(uri)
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
        // Save backup. Export writes the zip straight into the media backups
        // folder (visible in any file manager, re-importable from there); the
        // import picker takes any zip, because the check that matters is
        // inside the archive (SaveArchive.safePathOf plus manifest CRC32
        // verification) rather than in the picker's MIME filter, which
        // reports .zip as often nothing at all.
        saveImportPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) restoreSaveArchive(uri)
        }
        // Diagnostics export (Developer Mode only): the Storage Access Framework
        // create-document picker writes the JSON report where the user chooses,
        // with no storage permission involved.
        diagnosticsExportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                writeDiagnosticsExport(uri)
            } else {
                announcement = getString(R.string.diag_export_cancelled)
            }
        }
        // Issue #19: data folder picker lets the player export saves/replays and
        // import translation/mod data files into their games.
        dataFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree == null) return@registerForActivityResult
            browseDataFolder(tree)
        }
        installPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apkPath = pendingInstallApkPath
            val release = pendingInstallRelease
            if (apkPath != null && release != null && UpdateInstallHandoff.canRequestPackageInstalls(this)) {
                launchVerifiedApkInstaller(release, apkPath)
            }
        }
        overlayPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            // Overlay permission result: if granted and monitor was requested, start it.
            if (result.resultCode == Activity.RESULT_OK && developerMonitorShown) {
                startSystemMonitor()
            }
        }
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        darkTheme = preferences.getBoolean(DARK_THEME, true)
        leftHanded = TouchPreferences.isLeftHanded(preferences.getString(TouchPreferences.HANDEDNESS, null))
        gpuMode = TouchPreferences.gpuMode(preferences)
        touchControlMethod = TouchPreferences.controlMethod(preferences)
        arrowPadSide = TouchPreferences.arrowPadSide(preferences)
        touchLayout = TouchPreferences.touchLayout(preferences)
        touchButtonSize = TouchPreferences.buttonSize(preferences)
        touchButtonOpacity = TouchPreferences.buttonOpacity(preferences)
        touchJoystickDeadZone = TouchPreferences.joystickDeadZone(preferences)
        translationLanguage = TouchPreferences.translationLanguage(preferences)
        appLanguage = AppLanguage.read(preferences)
        fontSetupDismissed = preferences.getBoolean(FONT_SETUP_DISMISSED, false)
        dataFolderUri = preferences.getString("data_folder_uri", null)
        bundledFontAvailable = BundledFont.isAvailable(assets)
        developerMode = TouchPreferences.isDeveloperMode(preferences)
        if (developerMode) {
            // Collection starts only on the explicit unlock: with developer mode
            // off this never runs and the store is never created.
            CrashDiagnostics.install(this)
            refreshDiagnosticIncidents()
        }
        developerTapCount = TouchPreferences.developerTapCount(preferences)
        developerMonitorShown = TouchPreferences.developerMonitorShown(preferences)
        // A monitor left switched on comes back with the launcher. Without overlay
        // permission there is no window to bring back, so the switch is cleared
        // instead of sitting on over nothing and needing two taps to work again.
        if (developerMonitorShown) {
            if (SystemMonitorManager.hasOverlayPermission(this)) {
                SystemMonitorManager.init(this).show()
            } else {
                developerMonitorShown = false
                preferences.edit()
                    .putBoolean(TouchPreferences.DEVELOPER_MONITOR_SHOWN, false)
                    .apply()
            }
        }
        initAppUpdater(preferences)
        listener = WeakReference(this)
        refreshGameStates()
        backfillFonts()
        refreshLanguageManifest()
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
        enableEdgeToEdge(
            statusBarStyle = if (darkTheme) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
            navigationBarStyle = if (darkTheme) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
        )
        setContent {
            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                )
            }
            TouhouTheme(darkTheme = darkTheme) {
                TouhouApp(
                    th06Installed = th06Installed,
                    th07Installed = th07Installed,
                    th075Installed = th075Installed,
                    th08Installed = th08Installed,
                    th09Installed = th09Installed,
                    th095Installed = th095Installed,
                    th10Installed = th10Installed,
                    th11Installed = th11Installed,
                    th12Installed = th12Installed,
                    th13Installed = th13Installed,
                    th14Installed = th14Installed,
                    th15Installed = th15Installed,
                    th16Installed = th16Installed,
                    th17Installed = th17Installed,
                    th19Installed = th19Installed,
                    th20Installed = th20Installed,
                    th06FontInstalled = th06FontInstalled,
                    th07FontInstalled = th07FontInstalled,
                    th075FontInstalled = th075FontInstalled,
                    th08FontInstalled = th08FontInstalled,
                    th09FontInstalled = th09FontInstalled,
                    th095FontInstalled = th095FontInstalled,
                    th10FontInstalled = th10FontInstalled,
                    th11FontInstalled = th11FontInstalled,
                    th12FontInstalled = th12FontInstalled,
                    th13FontInstalled = th13FontInstalled,
                    th14FontInstalled = th14FontInstalled,
                    th15FontInstalled = th15FontInstalled,
                    th16FontInstalled = th16FontInstalled,
                    th17FontInstalled = th17FontInstalled,
                    th19FontInstalled = th19FontInstalled,
                    th20FontInstalled = th20FontInstalled,
                    th06Patched = th06Patched,
                    th07Patched = th07Patched,
                    th075Patched = th075Patched,
                    th08Patched = th08Patched,
                    th09Patched = th09Patched,
                    th095Patched = th095Patched,
                    th10Patched = th10Patched,
                    th11Patched = th11Patched,
                    th12Patched = th12Patched,
                    th13Patched = th13Patched,
                    th14Patched = th14Patched,
                    th15Patched = th15Patched,
                    th16Patched = th16Patched,
                    th17Patched = th17Patched,
                    th19Patched = th19Patched,
                    th20Patched = th20Patched,
                    importingGame = importingGame,
                    translatingGame = translatingGame,
                    announcement = announcement,
                    darkTheme = darkTheme,
                    onDarkThemeChanged = { enabled ->
                        darkTheme = enabled
                        preferences.edit().putBoolean(DARK_THEME, enabled).apply()
                    },
                    appLanguage = appLanguage,
                    onAppLanguageChanged = ::changeAppLanguage,
                    leftHanded = leftHanded,
                    onLeftHandedChanged = { left ->
                        leftHanded = left
                        preferences.edit()
                            .putString(TouchPreferences.HANDEDNESS, TouchPreferences.valueFor(left))
                            .apply()
                    },
                    onImport = ::requestImport,
                    onPlay = ::launchGame,
                    // The settings screen installs a chosen language for a chosen game;
                    // a title's sheet installs the stored language for that title.
                    onTranslate = { gameId, language -> installTranslation(gameId, language) },
                    showMessageOverTitle = showMessageOverTitle,
                    messageGame = messageGame,
                    onMessageSeen = { showMessageOverTitle = false },
                    currentReport = launchReport,
                    onCopyLog = { copyLaunchReport() },
                    onClearLog = { clearLaunchReport() },
                    fontSetup = fontSetupState,
                    onSetupPermission = ::requestFontStoragePermission,
                    onSetupPickFolder = ::requestFontFolderScan,
                    onSetupPickFile = ::requestFontForSetup,
                    onSetupInstallFound = ::installFoundFont,
                    onSetupSkip = ::dismissFontSetup,
                    installedVersionName = installedVersionName,
                    updateState = updateState,
                    onCheckForUpdates = { updateCoordinator?.checkForUpdates(manual = true) },
                    onStartUpdateDownload = { release -> updateCoordinator?.startDownload(release) },
                    onPostponeUpdate = { release -> updateCoordinator?.postpone(release) },
                    onCancelUpdateDownload = { updateCoordinator?.cancelDownload() },
                    onRequestInstallPermission = ::requestInstallUnknownAppsPermission,
                    onLaunchUpdateInstaller = ::launchVerifiedApkInstaller,
                    onDismissUpdateDialog = { updateState = UpdateUiState.Idle },
                    // Issue #16: translation language (all thcrap languages, with download progress)
                    translationLanguage = translationLanguage,
                    onTranslationLanguageChanged = { lang ->
                        translationLanguage = lang
                        preferences.edit().putString(TouchPreferences.TRANSLATION_LANGUAGE, lang).apply()
                    },
                    languageManifest = languageManifest,
                    languageManifestStale = languageManifestStale,
                    languageRepoError = languageRepoError,
                    translationFailures = translationFailures,
                    isTranslationDiscoveryInProgress = isTranslationDiscoveryInProgress,
                    onDiscoverLanguages = ::refreshLanguageManifest,
                    isTranslating = isTranslating,
                    translationProgress = translationProgress,
                    translationProgressMessage = translationProgressMessage,
                    // Issue #17: GPU / power mode
                    gpuMode = gpuMode,
                    onGpuModeChanged = { mode ->
                        gpuMode = mode
                        preferences.edit().putString(TouchPreferences.GPU_MODE, mode).apply()
                    },
                    // Issue #20: touch control options
                    touchButtonSize = touchButtonSize,
                    onTouchButtonSizeChanged = { size ->
                        touchButtonSize = size.coerceIn(0.5f, 2.0f)
                        preferences.edit()
                            .putString(TouchPreferences.BUTTON_SIZE, touchButtonSize.toString())
                            .apply()
                    },
                    touchButtonOpacity = touchButtonOpacity,
                    onTouchButtonOpacityChanged = { opacity ->
                        touchButtonOpacity = opacity.coerceIn(0.1f, 1.0f)
                        preferences.edit()
                            .putString(TouchPreferences.BUTTON_OPACITY, touchButtonOpacity.toString())
                            .apply()
                    },
                    touchJoystickDeadZone = touchJoystickDeadZone,
                    onTouchJoystickDeadZoneChanged = { zone ->
                        touchJoystickDeadZone = zone.coerceIn(0.02f, 0.15f)
                        preferences.edit()
                            .putString(TouchPreferences.JOYSTICK_DEAD_ZONE, touchJoystickDeadZone.toString())
                            .apply()
                    },
                    // Issue #22: control method
                    touchControlMethod = touchControlMethod,
                    onTouchControlMethodChanged = { method ->
                        touchControlMethod = method
                        preferences.edit().putString(TouchPreferences.CONTROL_METHOD, method).apply()
                    },
                    arrowPadSide = arrowPadSide,
                    onArrowPadSideChanged = { side ->
                        arrowPadSide = side
                        val stored = TouchPreferences.arrowPadSideValue(side)
                        val editor = preferences.edit()
                        if (stored == null) {
                            editor.remove(TouchPreferences.ARROW_PAD_SIDE)
                        } else {
                            editor.putString(TouchPreferences.ARROW_PAD_SIDE, stored)
                        }
                        editor.apply()
                    },
                    // Issue #19: data folder access
                    onBrowseDataFolder = { dataFolderPicker.launch(null) },
                    touchLayout = touchLayout,
                    onTouchLayoutChanged = { changed ->
                        // Stored as it is edited: a layout is not a form with a Save
                        // button, and backing out of the editor must not lose the work.
                        touchLayout = changed
                        TouchPreferences.writeTouchLayout(preferences, changed)
                    },
                    onExportSaves = { beginSaveExport(null) },
                    onImportSaves = { saveImportPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    onManageBackups = {
                        showSaveBackups = true
                        refreshSaveBackups()
                    },
                    saveBackups = saveBackups,
                    showSaveBackups = showSaveBackups,
                    onDismissBackups = { showSaveBackups = false },
                    saveExportGames = saveExportGames,
                    onExportGameSaves = { gameId -> beginSaveExport(gameId) },
                    onRestoreBackup = { file -> restoreBackupFile(file) },
                    onDeleteBackup = { file -> deleteBackup(file) },
                    onRenameBackup = { file, name -> renameBackup(file, name) },
                    // Developer mode
                    developerMode = developerMode,
                    developerTapCount = developerTapCount,
                    developerMonitorShown = developerMonitorShown,
                    onVersionTap = ::handleVersionTap,
                    onToggleDeveloperMonitor = {
                        if (developerMonitorShown) stopSystemMonitor() else startSystemMonitor()
                    },
                    diagnosticIncidents = diagnosticIncidents,
                    onExportDiagnostics = {
                        diagnosticsExportPicker.launch(CrashDiagnostics.exportFileName())
                    },
                    onClearDiagnostics = {
                        CrashDiagnostics.clearHistory()
                        diagnosticIncidents = emptyList()
                        announcement = getString(R.string.diag_cleared)
                    },
                )
            }
        }
    }

    /** Issue #19: handles a folder chosen for browsing the app's data folder. */
    /** Issue #19: stored data folder URI for save/import/export access. */
    private var dataFolderUri by mutableStateOf<String?>(null)

    private fun browseDataFolder(tree: Uri) {
        // Take a persistable permission so the folder grant survives across sessions.
        try {
            contentResolver.takePersistableUriPermission(
                tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Persistable permission may not be granted on all devices; session-only access still works.
        }
        dataFolderUri = tree.toString()
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit().putString("data_folder_uri", tree.toString()).apply()
        announcement = "Data folder access granted. You can now export saves/replays to this folder and import translation or mod data files from it using your device's file manager."
    }

    /**
     * The `saves/` directory under the shared storage root, which is where
     * every title keeps its progress (`GameStorage` media layout).
     *
     * Not `games/` and not the legacy internal `filesDir/saves/`: the
     * engines write through the shared root since the storage migration,
     * and an export that read the legacy root found nothing.
     */
    private fun savesRoot(): File = GameStorage.savesRoot(this)

    /** The `backups/` directory export writes into and imports read from. */
    private fun backupsRootFile(): File = GameStorage.backupsRoot(this)

    /**
     * Exports saves automatically: one `.zip` (manifest.json v2, per-file
     * CRC32) written straight into the shared media backups folder —
     * visible in any file manager and re-importable from the Save Manager
     * or the import picker. [gameId] exports one title; null exports all.
     */
    private fun beginSaveExport(gameId: String?) {
        val wanted = if (gameId == null) emptyList() else listOf(gameId)
        val gamesLabel = gameId ?: "all titles"
        announcement = "Exporting saves for $gamesLabel…"
        worker.submit {
            val result = runCatching {
                val entries = SaveArchive.collect(savesRoot(), wanted)
                if (entries.isEmpty()) {
                    return@runCatching Triple(entries, null as File?, savesRoot())
                }
                val backups = backupsRootFile()
                if (!backups.isDirectory && !backups.mkdirs()) {
                    throw java.io.IOException("Could not create the backups folder ${backups.absolutePath}")
                }
                val target = File(
                    backups,
                    SaveArchive.archiveName(SaveArchive.titlesOf(entries), SaveArchive.nowStamp())
                )
                target.outputStream().use { out ->
                    SaveArchive.write(entries, out, gameId = gameId)
                }
                Triple(entries, target, backups)
            }
            publish {
                announcement = result.fold(
                    onSuccess = { (entries, target, _) ->
                        if (entries.isEmpty()) {
                            "No saves to export yet for $gamesLabel: ${savesRoot().absolutePath} holds none. " +
                                "Play a game once and it keeps its score, profile and replays there."
                        } else {
                            "Exported ${entries.size} save files from " +
                                SaveArchive.titlesOf(entries).joinToString(", ") +
                                " to ${target?.absolutePath}. Re-import it any time from Save backups."
                        }
                    },
                    onFailure = { failure ->
                        "Could not write the save backup: " +
                            (failure.message ?: failure.javaClass.simpleName)
                    },
                )
                refreshSaveBackups()
            }
        }
    }

    /** Re-reads the backups folder and the exportable-games list for the manager. */
    private fun refreshSaveBackups() {
        worker.submit {
            val backups = SaveArchive.listBackups(backupsRootFile())
            val games = SaveArchive.collect(savesRoot()).map { it.path.substringBefore('/') }
                .distinct().sorted()
            publish {
                saveBackups = backups
                saveExportGames = games
            }
        }
    }

    private fun restoreSaveArchive(uri: Uri) {
        announcement = "Reading the save archive…"
        worker.submit {
            val result = runCatching {
                val contents = contentResolver.openInputStream(uri)?.use { SaveArchive.read(it) }
                    ?: error("that file could not be read")
                val outcome = SaveArchive.restoreValidated(savesRoot(), backupsRootFile(), contents)
                Triple(contents, outcome, null as String?)
            }
            publish { finishRestore(result, "the chosen file") }
        }
    }

    /** Restores one backup zip from the media backups folder (validated). */
    private fun restoreBackupFile(file: File) {
        announcement = "Reading ${file.name}…"
        worker.submit {
            val result = runCatching {
                if (!file.isFile) error("${file.name} is no longer there")
                val contents = file.inputStream().use { SaveArchive.read(it) }
                val outcome = SaveArchive.restoreValidated(savesRoot(), backupsRootFile(), contents)
                Triple(contents, outcome, file.name)
            }
            publish { finishRestore(result, file.name) }
        }
    }

    private fun finishRestore(
        result: Result<Triple<SaveArchive.Contents, SaveArchive.RestoreOutcome, String?>>,
        sourceLabel: String,
    ) {
        refreshGameStates()
        announcement = result.fold(
            onSuccess = { (contents, outcome, _) ->
                val refused = if (contents.rejected.isEmpty()) {
                    ""
                } else {
                    " ${contents.rejected.size} entries were refused because they do " +
                        "not point at a title's own save files."
                }
                val safety = outcome.preRestoreBackup?.let {
                    " Your previous saves were backed up to ${it.absolutePath} first."
                }.orEmpty()
                "Restored ${outcome.written} save files from $sourceLabel. " +
                    "${SaveArchive.summary(contents)}$refused$safety"
            },
            onFailure = { failure ->
                "Nothing was restored: " + (failure.message ?: failure.javaClass.simpleName)
            },
        )
        refreshSaveBackups()
    }

    private fun deleteBackup(file: File) {
        worker.submit {
            val deleted = runCatching { file.isFile && file.delete() }.getOrDefault(false)
            publish {
                announcement = if (deleted) {
                    "Deleted backup ${file.name}."
                } else {
                    "Could not delete ${file.name}."
                }
                refreshSaveBackups()
            }
        }
    }

    private fun renameBackup(file: File, requested: String) {
        worker.submit {
            val result = runCatching {
                val cleaned = requested.trim().replace('\\', '/').substringAfterLast('/')
                require(cleaned.isNotBlank()) { "the new name is blank" }
                require(!cleaned.contains("..")) { "the new name is not valid" }
                val finalName = if (cleaned.lowercase().endsWith(".zip")) cleaned else "$cleaned.zip"
                val target = File(backupsRootFile(), finalName)
                require(!target.exists()) { "$finalName already exists" }
                require(file.renameTo(target)) { "the rename failed" }
                target
            }
            publish {
                announcement = result.fold(
                    onSuccess = { "Renamed the backup to ${it.name}." },
                    onFailure = { failure ->
                        "Could not rename ${file.name}: " + (failure.message ?: failure.javaClass.simpleName)
                    },
                )
                refreshSaveBackups()
            }
        }
    }

    /** Called when the version text in Settings is tapped. Unlocks developer mode at 7 taps. */
    private fun handleVersionTap() {
        if (developerMode) return
        developerTapCount = (developerTapCount + 1).coerceAtMost(TouchPreferences.DEVELOPER_MODE_TAPS_REQUIRED)
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        prefs.edit().putInt(TouchPreferences.DEVELOPER_TAP_COUNT, developerTapCount).apply()
        if (developerTapCount >= TouchPreferences.DEVELOPER_MODE_TAPS_REQUIRED && !developerMode) {
            developerMode = true
            prefs.edit().putBoolean(TouchPreferences.DEVELOPER_MODE, true).apply()
            // The unlock is the consent: diagnostics collection starts now, and
            // only now. With developer mode off the store is never created.
            CrashDiagnostics.install(this)
            refreshDiagnosticIncidents()
            announcement = "Developer mode unlocked."
        }
    }

    /** Starts the floating system monitor overlay, requesting overlay permission if needed. */
    private fun startSystemMonitor() {
        if (!developerMode) return
        developerMonitorShown = true
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        prefs.edit().putBoolean(TouchPreferences.DEVELOPER_MONITOR_SHOWN, true).apply()
        if (SystemMonitorManager.hasOverlayPermission(this)) {
            val manager = SystemMonitorManager.init(this)
            manager.show()
        } else {
            SystemMonitorManager.requestOverlayPermission(this, overlayPermissionLauncher)
        }
    }

    /** Stops and hides the floating system monitor overlay. */
    private fun stopSystemMonitor() {
        developerMonitorShown = false
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        prefs.edit().putBoolean(TouchPreferences.DEVELOPER_MONITOR_SHOWN, false).apply()
        SystemMonitorManager.getInstance()?.hide()
    }

    @Suppress("DEPRECATION")
    private fun initAppUpdater(preferences: android.content.SharedPreferences) {
        val pkgInfo = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                packageManager.getPackageInfo(packageName, 0)
            }
        }.getOrNull()
        // The commit is part of what Settings shows, because a CI build installs over
        // the last one without changing its version: "did the new APK actually install?"
        // is otherwise unanswerable on the phone.
        val versionName = (pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: "1.1.0") +
            " (" + BuildConfig.BUILD_SHA + ")"
        val versionCode = if (pkgInfo != null) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                pkgInfo.versionCode.toLong()
            }
        } else {
            10100L
        }
        installedVersionName = versionName
        val policy = UpdateCheckPolicy(SharedPrefsUpdateStore(preferences))
        val coordinator = AppUpdateCoordinator(
            context = applicationContext,
            installedVersionName = versionName,
            installedVersionCode = versionCode,
            policy = policy,
            onStateChanged = { next ->
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) {
                        updateState = next
                        if (next is UpdateUiState.ReadyToInstall) {
                            launchVerifiedApkInstaller(next.release, next.verifiedApkPath)
                        }
                    }
                }
            },
        )
        updateCoordinator = coordinator
        // Asynchronous, non-blocking startup check (24h cached, silent on network failure).
        coordinator.checkForUpdates(manual = false)
    }

    private fun requestInstallUnknownAppsPermission(release: UpdateRelease, verifiedApkPath: String) {
        pendingInstallRelease = release
        pendingInstallApkPath = verifiedApkPath
        runCatching {
            installPermissionLauncher.launch(UpdateInstallHandoff.buildUnknownSourcesIntent(packageName))
        }.onFailure {
            updateState = UpdateUiState.Failed(
                "Could not open Android's Install Unknown Apps setting.",
                release = release,
            )
        }
    }

    private fun launchVerifiedApkInstaller(release: UpdateRelease, verifiedApkPath: String) {
        val apkFile = File(verifiedApkPath)
        if (!apkFile.isFile) {
            updateState = UpdateUiState.Failed(
                "Verified update file is no longer available. Please download again.",
                release = release,
            )
            return
        }
        pendingInstallRelease = null
        pendingInstallApkPath = null
        runCatching {
            val uri = UpdateInstallHandoff.contentUriForApk(this, apkFile)
            startActivity(UpdateInstallHandoff.buildInstallIntent(uri))
            updateState = UpdateUiState.Idle
        }.onFailure { err ->
            updateState = UpdateUiState.Failed(
                "Could not open Android's package installer: ${err.message ?: "unknown error"}.",
                release = release,
            )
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
        val root = GameStorage.savesDirPath(GameStorage.roots(this), "th06")
        // Read before consume(), which deletes the marker along with the note.
        val sessionNeverEnded = LaunchCrashNote.sessionWasStarting(root)
        val note = LaunchCrashNote.consume(root)
        if (note == null) {
            if (!sessionNeverEnded || launchReport != null) return
            val stored = LaunchReport.last(filesDir) ?: return
            launchReport = stored
            return
        }
        val reason = LaunchCrashNote.describe(note)
        // The note is already deleted by consume(), so the report is the only copy
        // left: built now, kept on disk, and shown in Settings -> Error logs.
        publishLaunchReport(title = "TH06", reason = reason, crashNote = note)
    }

    /**
     * Builds the copyable report for a failed launch, and remembers it.
     *
     * Called at the moment of failure rather than when the button is pressed,
     * because everything it reads is one-shot: the crash note is deleted as it is
     * read, and the log is written by an engine that is no longer running.
     */
    /** Reloads the Developer Mode diagnostics list off the main thread. */
    private fun refreshDiagnosticIncidents() {
        if (!CrashDiagnostics.isEnabled()) {
            diagnosticIncidents = emptyList()
            return
        }
        worker.submit {
            val loaded = CrashDiagnostics.loadIncidents()
            runOnUiThread { diagnosticIncidents = loaded }
        }
    }

    /** Writes the JSON diagnostics export to the SAF destination the user picked. */
    private fun writeDiagnosticsExport(uri: android.net.Uri) {
        worker.submit {
            val outcome = runCatching {
                val json = CrashDiagnostics.buildExportJson()
                val stream = contentResolver.openOutputStream(uri)
                    ?: throw java.io.IOException("no output stream for export")
                stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            runOnUiThread {
                // No success pill: the export already landed where the player
                // picked it, and the announcement banner is for failures.
                if (!outcome.isSuccess) {
                    announcement = outcome.exceptionOrNull()?.message ?: "Export failed."
                }
            }
        }
    }

    private fun publishLaunchReport(
        title: String,
        reason: String,
        crashNote: String?,
        extraLog: File? = null,
        slug: String? = null,
    ) {
        // Diagnostics (Developer Mode only): every user-visible launch refusal
        // is also recorded as an incident, and the launch watchdog stands down
        // because this launch has concluded. Both no-op when collection is off.
        CrashDiagnostics.recordLaunchFailure(title, reason, slug)
        CrashDiagnostics.endGameLaunchClean()
        refreshDiagnosticIncidents()
        // Captured here: the worker may run after the activity is gone, and reading
        // these from it then would be reaching into a dead instance.
        // The storage slug is not the title: TH07.5 imports into games/th075,
        // while title.lowercase() would say games/th07.5 and miss both the real
        // directory and the engine log beside it (Issue #22).
        val storage = filesDir
        val dirSlug = slug ?: title.lowercase()
        val saveRoot = GameStorage.savesDirPath(GameStorage.roots(this), dirSlug)
        val dataRoot = File(storage, "games/$dirSlug")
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
        Thread.setDefaultUncaughtExceptionHandler(
            CrashHandler(existing, filesRoot, GameStorage.roots(this), version, platform)
        )
    }

    private class CrashHandler(
        private val previous: Thread.UncaughtExceptionHandler?,
        private val filesDir: File,
        private val storageRoots: GameStorage.Roots,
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
                        saveDirectory = storageRoots.savesRoot,
                        logs = LaunchReport.logsFor(GameStorage.savesDirPath(storageRoots, "th06"), null) +
                            LaunchReport.logsFor(GameStorage.savesDirPath(storageRoots, "th07"), null) +
                            LaunchReport.logsFor(GameStorage.savesDirPath(storageRoots, "th08"), null)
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
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Error log", report))
    }

    private fun clearLaunchReport() {
        launchReport = null
        runCatching { File(filesDir, LaunchReport.FILE_NAME).delete() }
    }

    /**
     * What the report says about the device, on one line.
     *
     * The ABI list alone says what the device can run, not what this build is doing:
     * a universal APK installs one ABI and every process in the app uses it. The
     * pointer size of the process is the fact that decides whether a crash address
     * like `0xefa15bd8` is a plausible heap address (32-bit) or cannot belong to an
     * allocation at all (64-bit), so the report states it.
     */
    private fun platformSummary(): String =
        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android " +
            "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}, " +
            "${android.os.Build.SUPPORTED_ABIS.joinToString(",")}, " +
            "app process ${if (android.os.Process.is64Bit()) "64-bit" else "32-bit"})"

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
        val reason = intent.getStringExtra(EXTRA_LAUNCH_FAILURE_REASON).orEmpty().trim()
        val log = intent.getStringExtra(EXTRA_LAUNCH_FAILURE_LOG)
        val slug = intent.getStringExtra(EXTRA_LAUNCH_FAILURE_SLUG)
        publishLaunchReport(title = title, reason = reason, crashNote = null, extraLog = log?.let { File(it) }, slug = slug)
        // Consume it, so a rotation does not replay a failure that is over.
        intent.removeExtra(EXTRA_LAUNCH_FAILURE_TITLE)
    }

    override fun onResume() {
        super.onResume()
        // Returning from a game: ingest any native crash file it left, then
        // stand the launch watchdog down (a clean exit records nothing).
        CrashDiagnostics.onLauncherResumed()
        if (CrashDiagnostics.isEnabled()) refreshDiagnosticIncidents()
        listener = WeakReference(this)
        if (activeImport == null) importingGame = null
        showLaunchFailure(intent)
        // A crash is reported before the activity's onDestroy can run, so it
        // arrives as a note on disk rather than as an intent extra.
        reportCrashNote()
        reportTh08Error()
        reportTh09Error()
        reportTh10Error()
        reportTh11Error()
        reportTh12Error()
        reportTh13Error()
        reportTh14Error()
        reportTh15Error()
        reportTh16Error()
        reportTh17Error()
        reportTh19Error()
        reportTh20Error()
        if (launchReport == null) {
            launchReport = LaunchReport.last(filesDir)
        }
        refreshGameStates()
        backfillFonts()
    }

    /** Reports a startup or runtime failure written by the isolated `:th08` process. */
    private fun reportTh08Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th08")
        val errorText = Th08LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th08LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH08",
            reason = reason,
            crashNote = errorText,
            extraLog = File(saveDir, Th08LaunchConfig.LOG_NAME)
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th09` process. */
    private fun reportTh09Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th09")
        val errorText = Th09LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th09LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH09",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th10` process. */
    private fun reportTh10Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th10")
        val errorText = Th10LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th10LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH10",
            reason = reason,
            crashNote = errorText,
            extraLog = File(saveDir, "th10-android.log")
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th11` process. */
    private fun reportTh11Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th11")
        val errorText = Th11LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th11LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH11",
            reason = reason,
            crashNote = errorText,
            extraLog = File(saveDir, "th11-android.log")
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th12` process. */
    private fun reportTh12Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th12")
        val errorText = Th12LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th12LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH12",
            reason = reason,
            crashNote = errorText,
            extraLog = File(saveDir, "th12-android.log")
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th13` process. */
    private fun reportTh13Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th13")
        val errorText = Th13LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th13LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH13",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th14` process. */
    private fun reportTh14Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th14")
        val errorText = Th14LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th14LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH14",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th15` process. */
    private fun reportTh15Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th15")
        val errorText = Th15LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th15LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH15",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th16` process. */
    private fun reportTh16Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th16")
        val errorText = Th16LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th16LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH16",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th17` process. */
    private fun reportTh17Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th17")
        val errorText = Th17LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th17LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH17",
            reason = reason,
            crashNote = errorText
        )
    }


    /** Reports a startup or runtime failure written by the isolated `:th19` process. */
    private fun reportTh19Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th19")
        val errorText = Th19LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th19LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH19",
            reason = reason,
            crashNote = errorText
        )
    }

    /** Reports a startup or runtime failure written by the isolated `:th20` process. */
    private fun reportTh20Error() {
        val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th20")
        val errorText = Th20LaunchConfig.consumeLastError(saveDir) ?: return
        val reason = Th20LaunchConfig.headline(errorText)
        publishLaunchReport(
            title = "TH20",
            reason = reason,
            crashNote = errorText
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PENDING_GAME, pendingGame)
        super.onSaveInstanceState(outState)
    }

    private fun launchGame(gameId: String) {
        CrashDiagnostics.markOperation("launch:$gameId")
        CrashDiagnostics.beginGameLaunch(
            gameId = gameId,
            gameTitle = titleName(gameId),
            engineId = CrashDiagnostics.engineIdFor(gameId) ?: gameId,
            stage = "validation",
        )
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        // Clear any previous error log when starting a new session.
        launchReport = null
        runCatching { File(filesDir, LaunchReport.FILE_NAME).delete() }
        if (gameId == "th08") {
            val dataDir = File(filesDir, Th08LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th08InstallValidation.inspect(dataDir)
            if (validation is Th08InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH08",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            val saveDir = GameStorage.savesDirPath(GameStorage.roots(this), "th08")
            Th08LaunchConfig.clearLastError(saveDir)
            val gpuMode = when (TouchPreferences.gpuMode(preferences)) {
                TouchPreferences.GPU_MODE_POWER_SAVER -> TouchPreferences.GPU_MODE_POWER_SAVER
                TouchPreferences.GPU_MODE_BALANCED -> TouchPreferences.GPU_MODE_BALANCED
                else -> TouchPreferences.GPU_MODE_PERFORMANCE
            }
            val intent = Intent(this, Th08GameActivity::class.java)
                .putExtra(Th08GameActivity.EXTRA_LEFT_HANDED, leftHanded)
                .putExtra(Th08GameActivity.EXTRA_GPU_MODE, gpuMode)
            startActivity(intent)
            return
        }
        if (gameId == "th09") {
            val dataDir = File(filesDir, Th09LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th09InstallValidation.inspect(dataDir)
            if (validation is Th09InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH09",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th09GameActivity::class.java))
            return
        }
        if (gameId == "th10") {
            val dataDir = File(filesDir, Th10LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th10InstallValidation.inspect(dataDir)
            if (validation is Th10InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH10",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th10GameActivity::class.java))
            return
        }
        if (gameId == "th11") {
            val dataDir = File(filesDir, Th11LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th11InstallValidation.inspect(dataDir)
            if (validation is Th11InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH11",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th11GameActivity::class.java))
            return
        }
        if (gameId == "th12") {
            val dataDir = File(filesDir, Th12LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th12InstallValidation.inspect(dataDir)
            if (validation is Th12InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH12",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th12GameActivity::class.java))
            return
        }
        if (gameId == "th13") {
            val dataDir = File(filesDir, Th13LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th13InstallValidation.inspect(dataDir)
            if (validation is Th13InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH13",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th13GameActivity::class.java))
            return
        }
        if (gameId == "th14") {
            val dataDir = File(filesDir, Th14LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th14InstallValidation.inspect(dataDir)
            if (validation is Th14InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH14",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th14GameActivity::class.java))
            return
        }
        if (gameId == "th15") {
            val dataDir = File(filesDir, Th15LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th15InstallValidation.inspect(dataDir)
            if (validation is Th15InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH15",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th15GameActivity::class.java))
            return
        }
        if (gameId == "th16") {
            val dataDir = File(filesDir, Th16LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th16InstallValidation.inspect(dataDir)
            if (validation is Th16InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH16",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th16GameActivity::class.java))
            return
        }
        if (gameId == "th17") {
            val dataDir = File(filesDir, Th17LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th17InstallValidation.inspect(dataDir)
            if (validation is Th17InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH17",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th17GameActivity::class.java))
            return
        }
        if (gameId == "th19") {
            val dataDir = File(filesDir, Th19LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th19InstallValidation.inspect(dataDir)
            if (validation is Th19InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH19",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            val gpuMode = TouchPreferences.gpuMode(preferences)
            Intent(this, Th19GameActivity::class.java).apply {
                putExtra(Th19GameActivity.EXTRA_GPU_MODE, gpuMode)
            }.let { startActivity(it) }
            return
        }
        if (gameId == "th20") {
            val dataDir = File(filesDir, Th20LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th20InstallValidation.inspect(dataDir)
            if (validation is Th20InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH20",
                    reason = validation.reason,
                    crashNote = null
                )
                return
            }
            startActivity(Intent(this, Th20GameActivity::class.java))
            return
        }
        if (gameId == "th075") {
            val dataDir = File(filesDir, Th075LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th075InstallValidation.inspect(dataDir)
            if (validation is Th075InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH07.5",
                    reason = validation.reason,
                    crashNote = null,
                    slug = Th075LaunchConfig.SLUG
                )
                return
            }
            startActivity(Intent(this, Th075GameActivity::class.java))
            return
        }
        if (gameId == "th095") {
            val dataDir = File(filesDir, Th095LaunchConfig.DATA_RELATIVE_DIR)
            val validation = Th095InstallValidation.inspect(dataDir)
            if (validation is Th095InstallValidation.Outcome.Rejected) {
                publishLaunchReport(
                    title = "TH09.5",
                    reason = validation.reason,
                    crashNote = null,
                    slug = Th095LaunchConfig.SLUG
                )
                return
            }
            CrashDiagnostics.markStage("validated")
            startActivity(Intent(this, Th095GameActivity::class.java))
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
            val targets = listOf("th06", "th07", "th075", "th08", "th09", "th095", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20").filter { GameRegistry(this).isImported(it) }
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
     * Opens a folder picker for one title.
     *
     * The whole install is in one folder, so there is nothing to ask for twice and
     * no order to get wrong: pick it once and the importer takes what it needs.
     */
    private fun requestImport(gameId: String) {
        if (importingGame != null) return
        pendingGame = gameId
        announcement = "Select the folder containing your ${titleName(gameId)} game files."
        folderPicker.launch(null)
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
        announcement = "Importing ${titleName(game)} game files…"
        importJob = worker.submit {
            activeImport = game
            try {
                val outcome = FolderGameImporter(contentResolver).import(game, tree, filesDir)
                publish {
                    announcement = when (outcome) {
                        is FolderGameImporter.Outcome.Installed -> {
                            refreshGameStates()
                            val notices = buildList {
                                if (!outcome.musicIncluded) {
                                    add(
                                        "No background music files were found, so the game will start silently. " +
                                            "Add your music files and import game files again to enable music."
                                    )
                                }
                                // A file that was copied but not recognised: it is
                                // installed, so saying nothing would leave the player
                                // with a silent game and no idea which file to blame.
                                outcome.musicNote?.let { add(it) }
                                // Not a warning any more: the app ships a font, so the
                                // absence of msgothic.ttc costs nothing. Mentioned only
                                // because the original face is what some players want.
                                if (game == "th06" && outcome.missingFont) {
                                    add(
                                        "Using the bundled Japanese font. You can add a custom Japanese font " +
                                            "anytime from Setup."
                                    )
                                }
                            }
                            ("${titleName(game)} game files imported and ready to play. " + notices.joinToString(" ")).trim()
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
                    announcement = "Could not import ${titleName(game)} game files. " +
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
     * Installs the [language] patch for [gameId] from this launcher's own
     * language repository (the `language-data` branch; see [LanguageRepository]).
     *
     * - TH08 with English runs `libth08.so`'s built-in `th08-thcrap` compiler via
     *   [Th08PatchNative] and enables `game_text = en` in `saves/th08/port.cfg`.
     * - Everything else downloads the manifest's package for this game,
     *   verifies its SHA-256, and installs the loadable entries into the
     *   game's languages folder. A failed fetch or verification is shown
     *   on the game's row as "(language) failed to be fetched" — never
     *   silently, and never as a success.
     *
     * [language] is explicit on purpose. It used to default to whatever was stored in
     * preferences, and the settings screen called this with a *language code* where a
     * game id belonged, so every install from settings was rejected as an unsupported
     * title and nothing was ever downloaded.
     */
    private fun installTranslation(gameId: String, language: String) {
        if (translatingGame != null || importingGame != null) return
        if (!TranslationLanguages.supportsLanguage(gameId, language)) {
            announcement = if (PatchInstallPlan.supportedFor(gameId)) {
                "${titleName(gameId)} can only use the ${TranslationLanguages.displayName(TranslationLanguages.DEFAULT)} patch."
            } else {
                "Translation installation is not available for ${titleName(gameId)}."
            }
            return
        }
        translatingGame = gameId
        messageGame = gameId
        isTranslating = true
        translationProgress = 0f
        translationFailures = translationFailures - gameId
        val languageName = TranslationLanguages.displayName(language)
        translationProgressMessage = "Contacting this launcher's language repository for $languageName…"
        val storage = filesDir
        worker.submit {
            val result = runCatching {
                if (gameId == "th08" && language == TranslationLanguages.DEFAULT) {
                    val outcome = Th08PatchNative.installEnglish(
                        dataDir = File(storage, Th08LaunchConfig.DATA_RELATIVE_DIR),
                        saveDir = GameStorage.savesDir(this, "th08"),
                        onProgress = { line -> publish { translationProgressMessage = line } }
                    )
                    val pct = outcome.coveragePercent?.let { " (${it.toInt()}% translated)" }.orEmpty()
                    "$languageName patch installed for TH08$pct."
                } else {
                    val installer = TranslationInstaller(
                        File(storage, "games"),
                        GameStorage.languagesRoot(this),
                    )
                    val (manifest, baseUrl) = languageManifestAndBase()
                    val pkg = manifest.packageFor(language, gameId)
                        ?: error("This launcher's language repository lists no $languageName package for ${titleName(gameId)}")
                    val outcome = installer.downloadAndInstallPackage(gameId, baseUrl, pkg, language) { message, transferred, total ->
                        val pct = if (total > 0) transferred.toFloat() / total else 0f
                        publish {
                            translationProgress = pct
                            translationProgressMessage = "$message for ${titleName(gameId)}"
                        }
                    }
                    val skippedNote = if (outcome.skippedUnsupported > 0) {
                        " ${outcome.skippedUnsupported} further entries use thcrap patch formats this launcher cannot apply yet and were skipped."
                    } else {
                        ""
                    }
                    if (outcome.installed.isEmpty()) {
                        "The translation changed no files.$skippedNote"
                    } else {
                        "$languageName patch installed for ${titleName(gameId)} (${outcome.installed.size} files from this launcher's language repository).$skippedNote"
                    }
                }
            }
            publish {
                translatingGame = null
                isTranslating = false
                translationProgress = 0f
                refreshGameStates()
                result.fold(
                    onSuccess = { summary ->
                        translationFailures = translationFailures - gameId
                        messageGame = gameId
                        announcement = summary
                    },
                    onFailure = { failure ->
                        val detail = failure.message ?: failure.javaClass.simpleName
                        translationFailures = translationFailures +
                            (gameId to TranslationFailure(language, detail))
                        publishLaunchReport(
                            title = gameId.uppercase(),
                            reason = "$language patch failed: $detail",
                            crashNote = failure.stackTraceToString()
                        )
                        messageGame = gameId
                        announcement = "$languageName failed to be fetched. See Error logs in Settings for details."
                    }
                )
            }
        }
    }

    /**
     * Fetches (or falls back to the cached copy of) the language
     * repository manifest, which decides which languages the settings
     * screen offers for which games. Called once on startup and whenever
     * the user taps refresh. Failure is surfaced, never silent: with no
     * cached manifest the language list shows the repository error while
     * still offering the built-in catalogue names.
     */
    private fun refreshLanguageManifest() {
        if (isTranslationDiscoveryInProgress) return
        isTranslationDiscoveryInProgress = true
        translationProgressMessage = "Asking the language repository which languages exist…"
        worker.submit {
            when (val result = newManifestFetcher().fetch()) {
                is LanguageManifestFetcher.Result.Fresh -> publish {
                    isTranslationDiscoveryInProgress = false
                    applyManifest(result.manifest, result.baseUrl, stale = false)
                    translationProgressMessage = "${result.manifest.languages.size} language(s) available."
                }
                is LanguageManifestFetcher.Result.Cached -> publish {
                    isTranslationDiscoveryInProgress = false
                    applyManifest(result.manifest, result.baseUrl, stale = true)
                    translationProgressMessage = "Showing the cached language list."
                }
                is LanguageManifestFetcher.Result.Failed -> publish {
                    isTranslationDiscoveryInProgress = false
                    languageRepoError = result.detail
                    translationProgressMessage = if (result.detail.startsWith("HTTP 404")) {
                        "Language repository not published yet."
                    } else {
                        "Language repository unreachable."
                    }
                }
            }
        }
    }

    private fun newManifestFetcher() = LanguageManifestFetcher(
        cacheDir = File(filesDir, "language-repository"),
    )

    /** Applies a fetched/cached manifest to the observable state (UI thread). */
    private fun applyManifest(
        manifest: LanguageRepository.Manifest,
        baseUrl: String,
        stale: Boolean,
    ) {
        languageManifest = manifest
        languageManifestBaseUrl = baseUrl
        languageManifestStale = stale
        languageRepoError = null
    }

    /**
     * The manifest and release base an install downloads from, fetching
     * fresh when nothing is loaded yet. Throws when the repository is
     * unreachable and no cached manifest exists — installing without a
     * manifest would mean trusting unverified bytes, which this launcher
     * never does; the caller turns the throw into the row's
     * "(language) failed to be fetched" subtitle. Runs on the worker.
     */
    private fun languageManifestAndBase(): Pair<LanguageRepository.Manifest, String> {
        val loaded = languageManifest
        if (loaded != null) return loaded to languageManifestBaseUrl
        return when (val result = newManifestFetcher().fetch()) {
            is LanguageManifestFetcher.Result.Fresh -> {
                publish { applyManifest(result.manifest, result.baseUrl, stale = false) }
                result.manifest to result.baseUrl
            }
            is LanguageManifestFetcher.Result.Cached -> {
                publish { applyManifest(result.manifest, result.baseUrl, stale = true) }
                result.manifest to result.baseUrl
            }
            is LanguageManifestFetcher.Result.Failed ->
                throw IOException("Language repository unreachable: ${result.detail}")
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
        fontWorks = appFontInstalled || th06FontInstalled || th07FontInstalled ||
            th08FontInstalled || th09FontInstalled || th10FontInstalled ||
            th11FontInstalled || th12FontInstalled || th13FontInstalled ||
            th14FontInstalled || th15FontInstalled || th16FontInstalled ||
            th17FontInstalled || th19FontInstalled || th20FontInstalled,
        bundledAvailable = bundledFontAvailable
    ) == FontSetupState.Offer.REQUIRED

    private fun refreshGameStates() {
        val registry = GameRegistry(this)
        th06Installed = registry.isImported("th06")
        th07Installed = registry.isImported("th07")
        th08Installed = registry.isImported("th08")
        th09Installed = registry.isImported("th09")
        th10Installed = registry.isImported("th10")
        th11Installed = registry.isImported("th11")
        th12Installed = registry.isImported("th12")
        th13Installed = registry.isImported("th13")
        th14Installed = registry.isImported("th14")
        th15Installed = registry.isImported("th15")
        th16Installed = registry.isImported("th16")
        th17Installed = registry.isImported("th17")
        th19Installed = registry.isImported("th19")
        th20Installed = registry.isImported("th20")
        th075Installed = registry.isImported("th075")
        th075FontInstalled = registry.hasFont("th075")
        th075Patched = registry.hasEnglishPatch("th075")
        th095Installed = registry.isImported("th095")
        th095FontInstalled = registry.hasFont("th095")
        th095Patched = registry.hasEnglishPatch("th095")
        // Reported separately from "installed": the font is what makes a launch
        // that would otherwise stop at startup succeed, so it gets its own state.
        th06FontInstalled = registry.hasFont("th06")
        th07FontInstalled = registry.hasFont("th07")
        th08FontInstalled = registry.hasFont("th08")
        th09FontInstalled = registry.hasFont("th09")
        th10FontInstalled = registry.hasFont("th10")
        th11FontInstalled = registry.hasFont("th11")
        th12FontInstalled = registry.hasFont("th12")
        th13FontInstalled = registry.hasFont("th13")
        th14FontInstalled = registry.hasFont("th14")
        th15FontInstalled = registry.hasFont("th15")
        th16FontInstalled = registry.hasFont("th16")
        th17FontInstalled = registry.hasFont("th17")
        th19FontInstalled = registry.hasFont("th19")
        th20FontInstalled = registry.hasFont("th20")
        th06Patched = registry.hasEnglishPatch("th06")
        th07Patched = registry.hasEnglishPatch("th07")
        th08Patched = registry.hasEnglishPatch("th08")
        th09Patched = registry.hasEnglishPatch("th09")
        th10Patched = registry.hasEnglishPatch("th10")
        th11Patched = registry.hasEnglishPatch("th11")
        th12Patched = registry.hasEnglishPatch("th12")
        th13Patched = registry.hasEnglishPatch("th13")
        th14Patched = registry.hasEnglishPatch("th14")
        th15Patched = registry.hasEnglishPatch("th15")
        th16Patched = registry.hasEnglishPatch("th16")
        th17Patched = registry.hasEnglishPatch("th17")
        th19Patched = registry.hasEnglishPatch("th19")
        th20Patched = registry.hasEnglishPatch("th20")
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
            val allGames = listOf("th06", "th07", "th075", "th08", "th09", "th095", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20")
            val before = allGames.associateWith { GameRegistry(this).hasFont(it) }
            runCatching {
                if (appCopy) FontStore.installIntoAll(storage)
                // A font the player installed wins; the bundled one only fills a
                // gap, so a game never stops for want of a file the APK contains.
                BundledFont.installIntoGames(assetManager, storage)
            }
            val after = allGames.associateWith { GameRegistry(this).hasFont(it) }
            if (before != after) {
                publish { refreshGameStates() }
            }
        }
    }

    override fun onDestroy() {
        // The shared worker is deliberately not cancelled or shut down here: an
        // import that started before a rotation or finish must complete and be
        // adopted by the next activity instance (which reads activeImport).
        updateCoordinator?.shutdown()
        updateCoordinator = null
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
        const val EXTRA_LAUNCH_FAILURE_LOG = "launch_failure_log"
        const val EXTRA_LAUNCH_FAILURE_SLUG = "launch_failure_slug"

        private const val STARTER_ANNOUNCEMENT = ""

        private val worker: ExecutorService = Executors.newSingleThreadExecutor()
        private var importJob: Future<*>? = null

        @Volatile
        private var activeImport: String? = null

        /** Weak reference to the visible activity so background results never leak or target a dead instance. */
        private var listener: WeakReference<MainActivity>? = null
    }
}


private fun titleName(gameId: String): String = when (gameId) {
    "th06" -> "TH06"
    "th07" -> "TH07"
    "th075" -> "TH07.5"
    "th08" -> "TH08"
    "th095" -> "TH09.5"
    "th09" -> "TH09"
    "th10" -> "TH10"
    "th11" -> "TH11"
    "th12" -> "TH12"
    "th13" -> "TH13"
    "th14" -> "TH14"
    "th15" -> "TH15"
    "th16" -> "TH16"
    "th17" -> "TH17"
    "th19" -> "TH19"
    "th20" -> "TH20"
    else -> gameId.uppercase()
}
