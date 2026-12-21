package org.touhou.android

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Slider
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class FontSetupUi(
    val visible: Boolean,
    val message: FontSetupState.ScanMessage,
    val installLabel: String,
    val foundUri: Uri?,
    val showPermission: Boolean,
    val scanning: Boolean,
    val error: String?,
)

/**
 * Pure presentation helpers for the Stage launcher, kept free of Android types so
 * every behavior can be unit-tested on the JVM.
 */
internal object LauncherUiLogic {

    /**
     * Picks the title to focus first on the Cover-Art Stage: the first installed
     * title in catalog order, falling back to the first catalog entry when nothing
     * is imported yet.
     */
    fun pickFeaturedTitle(titles: List<TitleMeta>, installed: Map<String, Boolean>): TitleMeta =
        titles.firstOrNull { installed[it.id] == true } ?: titles.first()

    /** Index of [pickFeaturedTitle] inside [titles], or 0 if empty. */
    fun pickInitialPageIndex(titles: List<TitleMeta>, installed: Map<String, Boolean>): Int {
        if (titles.isEmpty()) return 0
        val target = pickFeaturedTitle(titles, installed).id
        return titles.indexOfFirst { it.id == target }.coerceAtLeast(0)
    }

    /** Count of titles currently imported and ready to play. */
    fun installedCount(titles: List<TitleMeta>, installed: Map<String, Boolean>): Int =
        titles.count { installed[it.id] == true }

    /** Concise single-line readiness subtitle shown on the Stage dossier. */
    fun stageSummary(
        title: TitleMeta,
        installed: Boolean,
        fontInstalled: Boolean,
        patched: Boolean,
    ): String {
        if (!installed) return "Import game files to play"
        val parts = mutableListOf<String>()
        if (patched) parts += "Translation patch"
        parts += if (fontInstalled) "Japanese font ready" else "Bundled M+ 1p font"
        parts += "Touch & gamepad"
        return parts.joinToString(" · ")
    }

    /** Required game files summary used in setup and diagnostics for each title. */
    fun requiredArchiveSummary(gameId: String): String = when (gameId) {
        "th06" -> "TH06 game files"
        "th07" -> "TH07 game files"
        "th075" -> "TH07.5 game files"
        "th08" -> "TH08 game files"
        "th09" -> "TH09 game files"
        "th095" -> "TH09.5 game files (v1.02a)"
        "th10" -> "TH10 game files"
        "th11" -> "TH11 game files"
        "th12" -> "TH12 game files (v1.00b)"
        "th13" -> "TH13 game files (v1.00c)"
        "th14" -> "TH14 game files (v1.00b)"
        "th15" -> "TH15 game files (v1.00b)"
        "th16" -> "TH16 game files (v1.00a)"
        "th17" -> "TH17 game files (v1.00b)"
        "th18" -> "TH18 game files"
        "th19" -> "TH19 game files"
        "th20" -> "TH20 game files (v1.00a)"
        else -> "game files"
    }

    /** Optional files automatically picked up from the chosen game files folder. */
    fun optionalFilesSummary(gameId: String): String = when (gameId) {
        "th06", "th07", "th075", "th08", "th09", "th095", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th18", "th19", "th20" ->
            "Background music, custom Japanese fonts, and existing saves are imported automatically when present."
        else -> "Background music, fonts, and saves are imported automatically when present."
    }

    /** True when a transient launcher notice describes a failure or rejection. */
    fun looksLikeErrorNotice(message: String): Boolean {
        val text = message.lowercase()
        return text.contains("could not") ||
            text.contains("failed") ||
            text.contains("missing") ||
            text.contains("not a valid") ||
            text.contains("cannot ") ||
            text.contains("empty") ||
            text.contains("stopped") ||
            text.contains("unable")
    }
}

private val StageBgColor = Color(0xFF0D0D10)
private val DeckInkPrimary = Color(0xFFF5F3EE)
private val DeckInkSecondary = Color(0xFFBBB6AE)
private val DeckInkMuted = Color(0xFF8E8A84)
private val DeckReadyGreen = Color(0xFF7AD9A3)
private val DeckActionBg = Color(0xFFF5F3EE)
private val DeckActionInk = Color(0xFF111114)
private val DeckSecondaryBg = Color(0xFF1C1C22)
private val DeckSecondaryBorder = Color(0xFF383844)
private val TopBarShadow = Shadow(
    color = Color(0xCC000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 6f,
)

private enum class LauncherRoute { Stage, Settings, TouchLayout }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TouhouApp(
    th06Installed: Boolean,
    th07Installed: Boolean,
    th075Installed: Boolean,
    th08Installed: Boolean,
    th09Installed: Boolean,
    th095Installed: Boolean = false,
    th10Installed: Boolean,
    th11Installed: Boolean,
    th12Installed: Boolean,
    th13Installed: Boolean = false,
    th14Installed: Boolean = false,
    th15Installed: Boolean = false,
    th16Installed: Boolean = false,
    th17Installed: Boolean = false,
    th18Installed: Boolean = false,
    th19Installed: Boolean = false,
    th20Installed: Boolean = false,
    th06FontInstalled: Boolean,
    th07FontInstalled: Boolean,
    th075FontInstalled: Boolean,
    th08FontInstalled: Boolean,
    th09FontInstalled: Boolean,
    th095FontInstalled: Boolean = false,
    th10FontInstalled: Boolean,
    th11FontInstalled: Boolean,
    th12FontInstalled: Boolean,
    th13FontInstalled: Boolean = false,
    th14FontInstalled: Boolean = false,
    th15FontInstalled: Boolean = false,
    th16FontInstalled: Boolean = false,
    th17FontInstalled: Boolean = false,
    th18FontInstalled: Boolean = false,
    th19FontInstalled: Boolean = false,
    th20FontInstalled: Boolean = false,
    th06Patched: Boolean,
    th07Patched: Boolean,
    th075Patched: Boolean,
    th08Patched: Boolean,
    th09Patched: Boolean,
    th095Patched: Boolean = false,
    th10Patched: Boolean,
    th11Patched: Boolean,
    th12Patched: Boolean,
    th13Patched: Boolean = false,
    th14Patched: Boolean = false,
    th15Patched: Boolean = false,
    th16Patched: Boolean = false,
    th17Patched: Boolean = false,
    th18Patched: Boolean = false,
    th19Patched: Boolean = false,
    th20Patched: Boolean = false,
    importingGame: String?,
    translatingGame: String?,
    announcement: String,
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    // The launcher's own UI language, and the way to change it. Defaulted to "follow
    // the device" so a caller that does not care still gets a valid screen.
    appLanguage: String = AppLanguage.SYSTEM,
    onAppLanguageChanged: (String) -> Unit = {},
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    onImport: (String) -> Unit,
    onPlay: (String) -> Unit,
    onTranslate: (gameId: String, language: String) -> Unit,
    showMessageOverTitle: Boolean = false,
    messageGame: String? = null,
    onMessageSeen: () -> Unit = {},
    currentReport: String? = null,
    onCopyLog: () -> Unit = {},
    onClearLog: () -> Unit = {},
    fontSetup: FontSetupUi? = null,
    onSetupPermission: () -> Unit = {},
    onSetupPickFolder: () -> Unit = {},
    onSetupPickFile: () -> Unit = {},
    onSetupInstallFound: (Uri) -> Unit = {},
    onSetupSkip: () -> Unit = {},
    installedVersionName: String = "1.1.0",
    updateState: UpdateUiState = UpdateUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
    onStartUpdateDownload: (UpdateRelease) -> Unit = {},
    onPostponeUpdate: (UpdateRelease) -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onRequestInstallPermission: (UpdateRelease, String) -> Unit = { _, _ -> },
    onLaunchUpdateInstaller: (UpdateRelease, String) -> Unit = { _, _ -> },
    onDismissUpdateDialog: () -> Unit = {},
    // Issue #16: translation language (all thcrap languages, with download progress)
    translationLanguage: String = TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT,
    onTranslationLanguageChanged: (String) -> Unit = {},
    availableLanguages: List<String> = emptyList(),
    isTranslationDiscoveryInProgress: Boolean = false,
    onDiscoverLanguages: () -> Unit = {},
    isTranslating: Boolean = false,
    translationProgress: Float = 0f,
    translationProgressMessage: String = "",
    // Issue #17: GPU / power mode
    gpuMode: String = TouchPreferences.GPU_MODE_PERFORMANCE,
    onGpuModeChanged: (String) -> Unit = {},
    // Issue #20: touch control options
    touchButtonSize: Float = 1.0f,
    onTouchButtonSizeChanged: (Float) -> Unit = {},
    touchButtonOpacity: Float = 0.85f,
    onTouchButtonOpacityChanged: (Float) -> Unit = {},
    touchJoystickDeadZone: Float = 0.06f,
    onTouchJoystickDeadZoneChanged: (Float) -> Unit = {},
    // Issue #22: TH07.5 control method
    touchControlMethod: String = TouchPreferences.CONTROL_METHOD_DEFAULT,
    onTouchControlMethodChanged: (String) -> Unit = {},
    // Which side the arrow-key pad sits on; null follows the buttons.
    arrowPadSide: TouchBoard.Handedness? = null,
    onArrowPadSideChanged: (TouchBoard.Handedness?) -> Unit = {},
    // Issue #19: data folder access
    onBrowseDataFolder: () -> Unit = {},
    // Per-button adjustments from the layout editor.
    touchLayout: TouchLayout = TouchLayout.DEFAULT,
    onTouchLayoutChanged: (TouchLayout) -> Unit = {},
    // Save backup: one zip the player owns, restored from the same screen.
    onExportSaves: () -> Unit = {},
    onImportSaves: () -> Unit = {},
    // Developer mode
    developerMode: Boolean = false,
    developerTapCount: Int = 0,
    developerMonitorShown: Boolean = false,
    onVersionTap: () -> Unit = {},
    onToggleDeveloperMonitor: () -> Unit = {},
    diagnosticIncidents: List<DiagnosticIncident> = emptyList(),
    onExportDiagnostics: () -> Unit = {},
    onClearDiagnostics: () -> Unit = {},
    discoveredPatches: Map<String, ThcrapPatch> = emptyMap(),
) {
    if (fontSetup?.visible == true) {
        FontSetupScreen(
            setup = fontSetup,
            onRequestPermission = onSetupPermission,
            onPickFolder = onSetupPickFolder,
            onPickFile = onSetupPickFile,
            onInstallFound = onSetupInstallFound,
            onSkip = onSetupSkip,
        )
        return
    }

    val titles = TitleCatalog.all
    val installedMap = remember(
        th06Installed, th07Installed, th075Installed, th08Installed, th09Installed, th095Installed, th10Installed, th11Installed, th12Installed, th13Installed, th14Installed, th15Installed, th16Installed, th17Installed, th18Installed, th19Installed, th20Installed,
    ) {
        mapOf(
            "th06" to th06Installed,
            "th07" to th07Installed,
            "th075" to th075Installed,
            "th08" to th08Installed,
            "th09" to th09Installed,
            "th095" to th095Installed,
            "th10" to th10Installed,
            "th11" to th11Installed,
            "th12" to th12Installed,
            "th13" to th13Installed,
            "th14" to th14Installed,
            "th15" to th15Installed,
            "th16" to th16Installed,
            "th17" to th17Installed,
            "th18" to th18Installed,
            "th19" to th19Installed,
            "th20" to th20Installed,
        )
    }
    val fontMap = remember(
        th06FontInstalled, th07FontInstalled, th075FontInstalled, th08FontInstalled,
        th09FontInstalled, th095FontInstalled, th10FontInstalled, th11FontInstalled, th12FontInstalled, th13FontInstalled, th14FontInstalled, th15FontInstalled, th16FontInstalled, th17FontInstalled, th18FontInstalled, th19FontInstalled, th20FontInstalled,
    ) {
        mapOf(
            "th06" to th06FontInstalled,
            "th07" to th07FontInstalled,
            "th075" to th075FontInstalled,
            "th08" to th08FontInstalled,
            "th09" to th09FontInstalled,
            "th095" to th095FontInstalled,
            "th10" to th10FontInstalled,
            "th11" to th11FontInstalled,
            "th12" to th12FontInstalled,
            "th13" to th13FontInstalled,
            "th14" to th14FontInstalled,
            "th15" to th15FontInstalled,
            "th16" to th16FontInstalled,
            "th17" to th17FontInstalled,
            "th18" to th18FontInstalled,
            "th19" to th19FontInstalled,
            "th20" to th20FontInstalled,
        )
    }
    val patchedMap = remember(
        th06Patched, th07Patched, th075Patched, th08Patched, th09Patched, th095Patched, th10Patched, th11Patched, th12Patched, th13Patched, th14Patched, th15Patched, th16Patched, th17Patched, th18Patched, th19Patched, th20Patched,
    ) {
        mapOf(
            "th06" to th06Patched,
            "th07" to th07Patched,
            "th075" to th075Patched,
            "th08" to th08Patched,
            "th09" to th09Patched,
            "th095" to th095Patched,
            "th10" to th10Patched,
            "th11" to th11Patched,
            "th12" to th12Patched,
            "th13" to th13Patched,
            "th14" to th14Patched,
            "th15" to th15Patched,
            "th16" to th16Patched,
            "th17" to th17Patched,
            "th18" to th18Patched,
            "th19" to th19Patched,
            "th20" to th20Patched,
        )
    }

    var route by rememberSaveable { mutableStateOf(LauncherRoute.Stage) }
    var setupSheetGameId by rememberSaveable { mutableStateOf<String?>(null) }

    val initialPage = remember { LauncherUiLogic.pickInitialPageIndex(titles, installedMap) }
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { titles.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(showMessageOverTitle, messageGame) {
        if (showMessageOverTitle) {
            setupSheetGameId = null
            route = LauncherRoute.Stage
            if (messageGame != null) {
                val targetIndex = titles.indexOfFirst { it.id == messageGame }
                if (targetIndex >= 0 && targetIndex != pagerState.currentPage) {
                    pagerState.animateScrollToPage(targetIndex)
                }
            }
            onMessageSeen()
        }
    }

    BackHandler(enabled = route != LauncherRoute.Stage) {
        route = if (route == LauncherRoute.TouchLayout) LauncherRoute.Settings else LauncherRoute.Stage
    }

    AnimatedContent(
        targetState = route,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
        label = "launcher_route",
    ) { activeRoute ->
        when (activeRoute) {
            LauncherRoute.Stage -> {
                CoverArtStageScreen(
                    titles = titles,
                    pagerState = pagerState,
                    installedMap = installedMap,
                    fontMap = fontMap,
                    patchedMap = patchedMap,
                    importingGame = importingGame,
                    translatingGame = translatingGame,
                    announcement = announcement,
                    messageGame = messageGame,
                    hasErrorReport = currentReport != null,
                    onPlay = onPlay,
                    onImport = onImport,
                    onOpenSetup = { gameId -> setupSheetGameId = gameId },
                    onOpenSettings = { route = LauncherRoute.Settings },
                    onSelectPage = { index ->
                        scope.launch { pagerState.animateScrollToPage(index) }
                    },
                )
            }
            LauncherRoute.Settings -> {
                SettingsScreen(
                    titles = titles,
                    installedMap = installedMap,
                    fontMap = fontMap,
                    patchedMap = patchedMap,
                    darkTheme = darkTheme,
                    onDarkThemeChanged = onDarkThemeChanged,
                    appLanguage = appLanguage,
                    onAppLanguageChanged = onAppLanguageChanged,
                    leftHanded = leftHanded,
                    onLeftHandedChanged = onLeftHandedChanged,
                    currentReport = currentReport,
                    onCopyLog = onCopyLog,
                    onClearLog = onClearLog,
                    onBack = { route = LauncherRoute.Stage },
                    onJumpToTitle = { index ->
                        route = LauncherRoute.Stage
                        scope.launch { pagerState.scrollToPage(index) }
                    },
                    installedVersionName = installedVersionName,
                    updateState = updateState,
                    onCheckForUpdates = onCheckForUpdates,
                    translationLanguage = translationLanguage,
                    onTranslationLanguageChanged = onTranslationLanguageChanged,
                    availableLanguages = availableLanguages,
                    isTranslationDiscoveryInProgress = isTranslationDiscoveryInProgress,
                    onDiscoverLanguages = onDiscoverLanguages,
                    isTranslating = isTranslating,
                    translationProgress = translationProgress,
                    translationProgressMessage = translationProgressMessage,
                    onInstallTranslation = onTranslate,
                    translatingGame = translatingGame,
                    gpuMode = gpuMode,
                    onGpuModeChanged = onGpuModeChanged,
                    touchButtonSize = touchButtonSize,
                    onTouchButtonSizeChanged = onTouchButtonSizeChanged,
                    touchButtonOpacity = touchButtonOpacity,
                    onTouchButtonOpacityChanged = onTouchButtonOpacityChanged,
                    touchJoystickDeadZone = touchJoystickDeadZone,
                    onTouchJoystickDeadZoneChanged = onTouchJoystickDeadZoneChanged,
                    touchControlMethod = touchControlMethod,
                    onTouchControlMethodChanged = onTouchControlMethodChanged,
                    arrowPadSide = arrowPadSide,
                    onArrowPadSideChanged = onArrowPadSideChanged,
                    onBrowseDataFolder = onBrowseDataFolder,
                    touchLayout = touchLayout,
                    onEditTouchLayout = { route = LauncherRoute.TouchLayout },
                    saveNotice = announcement,
                    onExportSaves = onExportSaves,
                    onImportSaves = onImportSaves,
                    developerMode = developerMode,
                    developerTapCount = developerTapCount,
                    developerMonitorShown = developerMonitorShown,
                    onVersionTap = onVersionTap,
                    onToggleDeveloperMonitor = onToggleDeveloperMonitor,
                    diagnosticIncidents = diagnosticIncidents,
                    onExportDiagnostics = onExportDiagnostics,
                    onClearDiagnostics = onClearDiagnostics,
                    discoveredPatches = discoveredPatches,
                )
            }
            LauncherRoute.TouchLayout -> {
                TouchLayoutEditorScreen(
                    layout = touchLayout,
                    onLayoutChanged = onTouchLayoutChanged,
                    onBack = { route = LauncherRoute.Settings },
                    handedness = if (leftHanded) TouchBoard.Handedness.LEFT else TouchBoard.Handedness.RIGHT,
                    arrowPadSide = arrowPadSide,
                    controlMethod = touchControlMethod,
                    buttonSize = touchButtonSize,
                )
            }
        }
    }

    AppUpdateDialog(
        state = updateState,
        installedVersion = installedVersionName,
        onStartDownload = onStartUpdateDownload,
        onPostpone = onPostponeUpdate,
        onCancelDownload = onCancelUpdateDownload,
        onRequestInstallPermission = onRequestInstallPermission,
        onLaunchInstaller = onLaunchUpdateInstaller,
        onDismiss = onDismissUpdateDialog,
    )

    val sheetGame = setupSheetGameId?.let { id -> titles.firstOrNull { it.id == id } }
    if (sheetGame != null && route == LauncherRoute.Stage) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { setupSheetGameId = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            TitleSetupSheetContent(
                title = sheetGame,
                installed = installedMap[sheetGame.id] == true,
                translationLanguage = translationLanguage,
                busyImporting = importingGame == sheetGame.id,
                anyBusy = importingGame != null || translatingGame != null,
                leftHanded = leftHanded,
                announcement = announcement.takeIf { messageGame == null || messageGame == sheetGame.id }.orEmpty(),
                onImport = { onImport(sheetGame.id) },
                onOpenSettings = {
                    setupSheetGameId = null
                    route = LauncherRoute.Settings
                },
            )
        }
    }
}

/**
 * Full-screen cover-art launcher stage.
 *
 * Each official TH06-TH20 CD cover is decoded off the UI thread as RGB_565 and
 * stretched edge-to-edge across the viewport (ContentScale.FillBounds). Chrome
 * stays quiet and grounded on a single lightweight overlay scrim so the cover
 * artwork carries all the color and swipes stay smooth at 60/120 Hz.
 */
@Composable
private fun CoverArtStageScreen(
    titles: List<TitleMeta>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    installedMap: Map<String, Boolean>,
    fontMap: Map<String, Boolean>,
    patchedMap: Map<String, Boolean>,
    importingGame: String?,
    translatingGame: String?,
    announcement: String,
    messageGame: String?,
    hasErrorReport: Boolean,
    onPlay: (String) -> Unit,
    onImport: (String) -> Unit,
    onOpenSetup: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSelectPage: (Int) -> Unit,
) {
    val context = LocalContext.current
    val currentPage by remember(pagerState, titles.size) {
        derivedStateOf { pagerState.currentPage.coerceIn(0, titles.lastIndex) }
    }
    val activeTitle = titles[currentPage]
    val readyCount = remember(titles, installedMap) {
        LauncherUiLogic.installedCount(titles, installedMap)
    }
    val activeInstalled = installedMap[activeTitle.id] == true
    val activeFont = fontMap[activeTitle.id] == true
    val activePatched = patchedMap[activeTitle.id] == true
    val activeImporting = importingGame == activeTitle.id
    val activeTranslating = translatingGame == activeTitle.id
    val anyBusy = importingGame != null || translatingGame != null

    val dockListState = rememberLazyListState()

    // Prewarm small RGB_565 thumbnails once off the UI thread so the selector strip never stutters.
    LaunchedEffect(titles) {
        PosterBitmapCache.prewarm(
            context = context,
            resIds = titles.map { it.posterRes },
            thumbnail = true,
        )
    }

    // Prewarm the active and adjacent full-screen covers so swiping stays frame-paced.
    LaunchedEffect(currentPage, titles) {
        val neighbors = buildList {
            add(titles[currentPage].posterRes)
            if (currentPage + 1 < titles.size) add(titles[currentPage + 1].posterRes)
            if (currentPage - 1 >= 0) add(titles[currentPage - 1].posterRes)
        }
        PosterBitmapCache.prewarm(
            context = context,
            resIds = neighbors,
            thumbnail = false,
        )
    }

    // Keep the active title visible in the bottom strip once a pager fling settles.
    LaunchedEffect(currentPage, pagerState.isScrollInProgress) {
        if (!pagerState.isScrollInProgress) {
            val visible = dockListState.layoutInfo.visibleItemsInfo
            val fullyVisible = visible.any { info ->
                info.index == currentPage &&
                    info.offset >= 0 &&
                    info.offset + info.size <= dockListState.layoutInfo.viewportEndOffset
            }
            if (!fullyVisible) {
                dockListState.animateScrollToItem((currentPage - 1).coerceAtLeast(0))
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(StageBgColor),
    ) {
        val isWide = maxWidth >= 600.dp

        // Full-bleed swipeable covers stretched edge-to-edge across the screen.
        HorizontalPager(
            state = pagerState,
            key = { index -> titles[index].id },
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { page ->
            val title = titles[page]
            val bitmap = rememberPosterBitmap(resId = title.posterRes, thumbnail = false)
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "${title.code} ${title.subtitle} cover art",
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(StageBgColor),
                )
            }
        }

        // Single non-scrolling readability scrim drawn once over the viewport (not per page).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val topFade = Brush.verticalGradient(
                        0.0f to Color(0x9E0B0B0E),
                        0.16f to Color.Transparent,
                        startY = 0f,
                        endY = size.height,
                    )
                    val bottomFade = if (isWide) {
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.38f to Color(0x450B0B0E),
                            0.72f to Color(0xD80B0B0E),
                            1.0f to Color(0xF50B0B0E),
                            startY = 0f,
                            endY = size.height,
                        )
                    } else {
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.48f to Color(0x280B0B0E),
                            0.68f to Color(0xC80B0B0E),
                            0.84f to Color(0xEB0B0B0E),
                            1.0f to Color(0xF70B0B0E),
                            startY = 0f,
                            endY = size.height,
                        )
                    }
                    onDrawBehind {
                        drawRect(topFade)
                        drawRect(bottomFade)
                    }
                },
        )

        // Quiet foreground header, grounded action deck, and flat CD cover strip.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            StageTopBar(
                readyCount = readyCount,
                totalCount = titles.size,
                hasErrorReport = hasErrorReport,
                onOpenSettings = onOpenSettings,
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = if (isWide) 28.dp else 20.dp),
            ) {
                val showNotice = announcement.isNotBlank() &&
                    (messageGame == null || messageGame == activeTitle.id)

                StageActionDeck(
                    title = activeTitle,
                    installed = activeInstalled,
                    fontInstalled = activeFont,
                    patched = activePatched,
                    busyImporting = activeImporting,
                    busyTranslating = activeTranslating,
                    anyBusy = anyBusy,
                    notice = if (showNotice) announcement else "",
                    hasErrorReport = hasErrorReport,
                    onPlay = { onPlay(activeTitle.id) },
                    onImport = { onImport(activeTitle.id) },
                    onOpenSetup = { onOpenSetup(activeTitle.id) },
                    onOpenSettings = onOpenSettings,
                    modifier = Modifier
                        .align(if (isWide) Alignment.BottomEnd else Alignment.BottomStart)
                        .widthIn(max = if (isWide) 420.dp else 520.dp)
                        .padding(bottom = 14.dp),
                )
            }

            CoverSelectorStrip(
                titles = titles,
                activeIndex = currentPage,
                installedMap = installedMap,
                listState = dockListState,
                onSelect = onSelectPage,
            )
        }
    }
}

@Composable
private fun StageTopBar(
    readyCount: Int,
    totalCount: Int,
    hasErrorReport: Boolean,
    onOpenSettings: () -> Unit,
) {
    // Resolved here, in composition: the semantics block below is not composable, so
    // a stringResource() call inside it would not compile.
    val settingsDescription = stringResource(
        if (hasErrorReport) R.string.stage_settings_with_error_log else R.string.stage_settings,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = CreditsCatalog.PROJECT_NAME,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    shadow = TopBarShadow,
                ),
                color = DeckInkPrimary,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { heading() },
            )
            Text(
                text = "$readyCount/$totalCount",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum",
                    shadow = TopBarShadow,
                ),
                color = DeckInkSecondary,
            )
        }

        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = settingsDescription
                },
        ) {
            BadgedBox(
                badge = {
                    if (hasErrorReport) {
                        Badge(containerColor = Color(0xFFE0525E))
                    }
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    tint = DeckInkPrimary,
                )
            }
        }
    }
}

@Composable
private fun StageActionDeck(
    title: TitleMeta,
    installed: Boolean,
    fontInstalled: Boolean,
    patched: Boolean,
    busyImporting: Boolean,
    busyTranslating: Boolean,
    anyBusy: Boolean,
    notice: String,
    hasErrorReport: Boolean,
    onPlay: () -> Unit,
    onImport: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "${title.code}  ${title.year}",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = DeckInkSecondary,
            )
            Text(
                text = stringResource(
                    if (installed) R.string.stage_ready else R.string.stage_not_imported,
                ),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (installed) DeckReadyGreen else DeckInkMuted,
            )
        }

        Text(
            text = title.subtitle,
            style = MaterialTheme.typography.displaySmall,
            color = DeckInkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Text(
            text = LauncherUiLogic.stageSummary(
                title = title,
                installed = installed,
                fontInstalled = fontInstalled,
                patched = patched,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = DeckInkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (busyImporting || busyTranslating) {
            // Resolved before the Surface: the line below falls back to this text
            // inside a lambda, which is not a composable position for stringResource.
            val busyText = if (busyImporting) {
                stringResource(R.string.stage_importing_game_files, title.code)
            } else {
                stringResource(R.string.stage_installing_translation)
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xE618181E),
                border = BorderStroke(1.dp, DeckSecondaryBorder),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = DeckInkPrimary,
                    )
                    Text(
                        text = notice.ifBlank { busyText },
                        style = MaterialTheme.typography.bodySmall,
                        color = DeckInkPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else if (notice.isNotBlank()) {
            val isError = LauncherUiLogic.looksLikeErrorNotice(notice)
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (isError) Color(0xEB35151A) else Color(0xE618181E),
                border = BorderStroke(
                    1.dp,
                    if (isError) Color(0x99E5737C) else DeckSecondaryBorder,
                ),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                        contentDescription = null,
                        tint = if (isError) Color(0xFFFFB2B8) else DeckInkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = DeckInkPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isError && hasErrorReport) {
                        TextButton(
                            onClick = onOpenSettings,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.stage_open_error_log),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFFFC5CA),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = if (installed) onPlay else onImport,
                enabled = !anyBusy,
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = DeckActionBg,
                    contentColor = DeckActionInk,
                    disabledContainerColor = Color(0xFF34343D),
                    disabledContentColor = Color(0xFF8C8C96),
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = if (installed) Icons.Rounded.PlayArrow else Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (installed) {
                        stringResource(R.string.stage_play_game, title.code)
                    } else {
                        stringResource(R.string.stage_import_files)
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Surface(
                onClick = onOpenSetup,
                shape = RoundedCornerShape(6.dp),
                color = DeckSecondaryBg,
                border = BorderStroke(1.dp, DeckSecondaryBorder),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = DeckInkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.stage_manage),
                        style = MaterialTheme.typography.labelLarge,
                        color = DeckInkPrimary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Flat, zero-animation bottom selector strip showing square CD covers for TH06-TH20.
 */
@Composable
private fun CoverSelectorStrip(
    titles: List<TitleMeta>,
    activeIndex: Int,
    installedMap: Map<String, Boolean>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
    ) {
        HorizontalDivider(
            color = Color(0x20FFFFFF),
            thickness = 1.dp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(titles, key = { _, item -> item.id }) { index, title ->
                val isSelected = index == activeIndex
                val isInstalled = installedMap[title.id] == true
                val thumbBitmap = rememberPosterBitmap(resId = title.posterRes, thumbnail = true)
                // The cover's description is built from a translated state word and a
                // game's own title, so the state is resolved here and the sentence is
                // assembled in one place rather than inside the semantics block.
                val installState = stringResource(
                    if (isInstalled) R.string.cover_ready_to_play else R.string.cover_not_imported,
                )
                val coverDescription = "${title.code} ${title.subtitle}, $installState"

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelect(index) }
                        .padding(horizontal = 2.dp, vertical = 2.dp)
                        .semantics {
                            selected = isSelected
                            contentDescription = coverDescription
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF1A1A20))
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) DeckInkPrimary else Color(0x33FFFFFF),
                                shape = RoundedCornerShape(4.dp),
                            ),
                    ) {
                        if (thumbBitmap != null) {
                            Image(
                                bitmap = thumbBitmap,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                filterQuality = FilterQuality.Low,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (!isSelected) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x52000000)),
                            )
                        }
                    }
                    Text(
                        text = title.code,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (isSelected) DeckInkPrimary else DeckInkMuted,
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(2.dp)
                            .background(
                                if (isInstalled) DeckReadyGreen else Color.Transparent,
                            ),
                    )
                }
            }
        }
    }
}

/**
 * In-context Material 3 ModalBottomSheet for per-title data import, font choice,
 * translation patch management, and controls summary.
 */
@Composable
private fun TitleSetupSheetContent(
    title: TitleMeta,
    installed: Boolean,
    translationLanguage: String,
    busyImporting: Boolean,
    anyBusy: Boolean,
    leftHanded: Boolean,
    announcement: String,
    onImport: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val supportsPatch = PatchInstallPlan.supportedFor(title.id)
    val thumbBitmap = rememberPosterBitmap(resId = title.posterRes, thumbnail = true)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Sheet Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, palette.hairline, RoundedCornerShape(6.dp)),
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        filterQuality = FilterQuality.Medium,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${title.code}  ${title.year}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = title.subtitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        if (announcement.isNotBlank()) {
            val isError = LauncherUiLogic.looksLikeErrorNotice(announcement)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isError) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ) {
                Text(
                    text = announcement,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        HorizontalDivider(color = palette.hairline)

        // 1. Game Files Row
        SetupActionRow(
            icon = Icons.Rounded.FolderOpen,
            title = stringResource(R.string.manage_game_files_title),
            detail = (if (installed) {
                stringResource(R.string.manage_game_files_imported)
            } else {
                stringResource(R.string.manage_import_to_play, title.code)
            }) + stringResource(
                if (PatchInstallPlan.supportedFor(title.id)) {
                    R.string.manage_optional_files
                } else {
                    R.string.manage_optional_files_generic
                }
            ),
            actionLabel = stringResource(
                if (installed) R.string.manage_reimport else R.string.manage_import_game_files
            ),
            busy = busyImporting,
            enabled = !anyBusy,
            onAction = onImport,
        )

        HorizontalDivider(color = palette.hairline)

        // 2. Translation row
        //
        // One row, and it is the list of languages. The font row is gone: the bundled
        // M+ 1p font already covers every title, so the only thing that row could do
        // was replace a font that worked with one the player had to go and find. The
        // per-language "install" row is gone too: it installed whichever language was
        // chosen globally, from behind a second screen, and the language list it now
        // sits next to does the same job with the choice in front of the player.
        if (supportsPatch) {
            SetupActionRow(
                icon = Icons.Rounded.Language,
                title = stringResource(R.string.manage_translation_title),
                detail = stringResource(R.string.manage_translation_detail),
                actionLabel = stringResource(R.string.manage_open_settings),
                busy = false,
                enabled = true,
                onAction = onOpenSettings,
            )
            HorizontalDivider(color = palette.hairline)
        }

        // 4. Touch & Gamepad Row
        SetupActionRow(
            icon = Icons.Rounded.SportsEsports,
            title = stringResource(R.string.manage_touch_title),
            detail = stringResource(
                if (leftHanded) R.string.manage_touch_detail_left else R.string.manage_touch_detail_right
            ),
            actionLabel = stringResource(R.string.manage_configure),
            busy = false,
            enabled = true,
            onAction = onOpenSettings,
        )
    }
}

@Composable
private fun SetupActionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    actionLabel: String,
    busy: Boolean,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(
            onClick = onAction,
            enabled = enabled && !busy,
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 40.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Full-screen Settings screen with Appearance, On-Screen Controls diagram,
 * Error Logs, 6-title Library jump overview, and Storage note.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    titles: List<TitleMeta>,
    installedMap: Map<String, Boolean>,
    fontMap: Map<String, Boolean>,
    patchedMap: Map<String, Boolean>,
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    appLanguage: String = AppLanguage.SYSTEM,
    onAppLanguageChanged: (String) -> Unit = {},
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    currentReport: String?,
    onCopyLog: () -> Unit,
    onClearLog: () -> Unit,
    onBack: () -> Unit,
    onJumpToTitle: (Int) -> Unit,
    installedVersionName: String = "1.1.0",
    updateState: UpdateUiState = UpdateUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
    // Issue #16: translation language
    translationLanguage: String = TouchPreferences.TRANSLATION_LANGUAGE_DEFAULT,
    onTranslationLanguageChanged: (String) -> Unit = {},
    availableLanguages: List<String> = emptyList(),
    isTranslationDiscoveryInProgress: Boolean = false,
    onDiscoverLanguages: () -> Unit = {},
    isTranslating: Boolean = false,
    translatingGame: String? = null,
    translationProgress: Float = 0f,
    translationProgressMessage: String = "",
    onInstallTranslation: (gameId: String, language: String) -> Unit = { _, _ -> },
    // Issue #17: GPU / power mode
    gpuMode: String = TouchPreferences.GPU_MODE_PERFORMANCE,
    onGpuModeChanged: (String) -> Unit = {},
    // Issue #20: touch control options
    touchButtonSize: Float = 1.0f,
    onTouchButtonSizeChanged: (Float) -> Unit = {},
    touchButtonOpacity: Float = 0.85f,
    onTouchButtonOpacityChanged: (Float) -> Unit = {},
    touchJoystickDeadZone: Float = 0.06f,
    onTouchJoystickDeadZoneChanged: (Float) -> Unit = {},
    // Issue #22: TH07.5 control method
    touchControlMethod: String = TouchPreferences.CONTROL_METHOD_DEFAULT,
    onTouchControlMethodChanged: (String) -> Unit = {},
    // Which side the arrow-key pad sits on; null follows the buttons.
    arrowPadSide: TouchBoard.Handedness? = null,
    onArrowPadSideChanged: (TouchBoard.Handedness?) -> Unit = {},
    // Issue #19: data folder access
    onBrowseDataFolder: () -> Unit = {},
    // Per-button adjustments from the layout editor.
    touchLayout: TouchLayout = TouchLayout.DEFAULT,
    onEditTouchLayout: () -> Unit = {},
    // Save backup: one zip the player owns, restored from the same screen.
    // The outcome of the last backup action, shown beside the buttons: export and
    // import report through it, and without it the buttons answered nothing --
    // "Export saves" looked like it did nothing at all.
    saveNotice: String = "",
    onExportSaves: () -> Unit = {},
    onImportSaves: () -> Unit = {},
    // Developer mode
    developerMode: Boolean = false,
    developerTapCount: Int = 0,
    developerMonitorShown: Boolean = false,
    onVersionTap: () -> Unit = {},
    onToggleDeveloperMonitor: () -> Unit = {},
    diagnosticIncidents: List<DiagnosticIncident> = emptyList(),
    onExportDiagnostics: () -> Unit = {},
    onClearDiagnostics: () -> Unit = {},
    discoveredPatches: Map<String, ThcrapPatch> = emptyMap(),
) {
    val palette = LocalTouhouPalette.current
    val uriHandler = LocalUriHandler.current
    var copiedFeedback by remember { mutableStateOf(false) }
    var gameLanguagesExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delayMainThread(1800L)
            copiedFeedback = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back_to_library),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 1. Error logs (surfaced first when present)
            if (currentReport != null) {
                SettingsSection(title = stringResource(R.string.settings_error_log_section)) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = LaunchReport.summary(currentReport),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            SelectionContainer {
                                Text(
                                    text = currentReport.take(4000),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 12,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        onCopyLog()
                                        copiedFeedback = true
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (copiedFeedback) stringResource(R.string.settings_copied) else stringResource(R.string.settings_copy_error_log))
                                }
                                OutlinedButton(
                                    onClick = onClearLog,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.settings_clear))
                                }
                            }
                        }
                    }
                }
            }

            // 2. Appearance
            SettingsSection(title = stringResource(R.string.settings_appearance)) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = darkTheme,
                        onClick = { onDarkThemeChanged(true) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        modifier = Modifier.weight(1f),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        label = { Text(stringResource(R.string.settings_dark)) },
                    )
                    SegmentedButton(
                        selected = !darkTheme,
                        onClick = { onDarkThemeChanged(false) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        modifier = Modifier.weight(1f),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.LightMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        label = { Text(stringResource(R.string.settings_light)) },
                    )
                }
            }

            // 2b. The launcher's own language.
            //
            // Closed by default and showing the language in force: the build ships fifteen
            // of them, and a list that long pushes the rest of Settings off the screen every
            // time the page is opened. Tapping the row unfolds it; picking a language folds
            // it back, because the answer has been given.
            //
            // The list comes from AppLanguage.supported, so adding a language is a resource
            // folder plus one entry there — this screen does not change.
            SettingsSection(title = stringResource(R.string.settings_language)) {
                var languageExpanded by rememberSaveable { mutableStateOf(false) }
                val currentLanguage = if (AppLanguage.isSystem(appLanguage)) {
                    stringResource(R.string.settings_language_system)
                } else {
                    AppLanguage.supported
                        .firstOrNull { it.qualifier == AppLanguage.normalize(appLanguage) }
                        ?.nativeName
                        ?: AppLanguage.supported.first().nativeName
                }
                SettingsExpandRow(
                    label = stringResource(R.string.settings_language),
                    current = currentLanguage,
                    expanded = languageExpanded,
                    onToggle = { languageExpanded = !languageExpanded },
                )
                if (languageExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SettingsChoiceRow(
                            label = stringResource(R.string.settings_language_system),
                            description = stringResource(R.string.settings_language_description),
                            selected = AppLanguage.isSystem(appLanguage),
                            onSelect = {
                                onAppLanguageChanged(AppLanguage.SYSTEM)
                                languageExpanded = false
                            },
                        )
                        AppLanguage.supported.forEach { option ->
                            SettingsChoiceRow(
                                label = option.nativeName,
                                description = "",
                                selected = !AppLanguage.isSystem(appLanguage) &&
                                    AppLanguage.normalize(appLanguage) == option.qualifier,
                                onSelect = {
                                    onAppLanguageChanged(option.qualifier)
                                    languageExpanded = false
                                },
                            )
                        }
                    }
                }
            }

            // 3. Performance
            //
            // Three options, each named in full. A segmented row gave every option a
            // third of the width and "Performance" was cut to "Performanc"; a row per
            // option wraps instead, and says what each one does next to the choice
            // rather than in a paragraph underneath all three.
            SettingsSection(title = stringResource(R.string.settings_gpu_section)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SettingsChoiceRow(
                        label = stringResource(R.string.settings_gpu_performance),
                        description = stringResource(R.string.settings_gpu_performance_detail),
                        selected = gpuMode == TouchPreferences.GPU_MODE_PERFORMANCE,
                        onSelect = { onGpuModeChanged(TouchPreferences.GPU_MODE_PERFORMANCE) },
                    )
                    SettingsChoiceRow(
                        label = stringResource(R.string.settings_gpu_balanced),
                        description = stringResource(R.string.settings_gpu_balanced_detail),
                        selected = gpuMode == TouchPreferences.GPU_MODE_BALANCED,
                        onSelect = { onGpuModeChanged(TouchPreferences.GPU_MODE_BALANCED) },
                    )
                    SettingsChoiceRow(
                        label = stringResource(R.string.settings_gpu_saver),
                        description = stringResource(R.string.settings_gpu_saver_detail),
                        selected = gpuMode == TouchPreferences.GPU_MODE_POWER_SAVER,
                        onSelect = { onGpuModeChanged(TouchPreferences.GPU_MODE_POWER_SAVER) },
                    )
                }
            }

            // 4. On-screen controls
            SettingsSection(title = stringResource(R.string.settings_controls_section)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = !leftHanded,
                            onClick = { onLeftHandedChanged(false) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            modifier = Modifier.weight(1f),
                            label = { Text(stringResource(R.string.settings_buttons_right)) },
                        )
                        SegmentedButton(
                            selected = leftHanded,
                            onClick = { onLeftHandedChanged(true) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            modifier = Modifier.weight(1f),
                            label = { Text(stringResource(R.string.settings_buttons_left)) },
                        )
                    }
                    // The sketch describes the shipped layout. Once a player has moved
                    // a button it would be a drawing that no longer matches the board,
                    // so it steps aside for a line pointing at the editor instead.
                    if (touchLayout.isDefault) {
                        ControlsDiagram(
                            leftHanded = leftHanded,
                            arrowKeys = touchControlMethod == TouchPreferences.CONTROL_METHOD_ARROW_KEYS,
                            dpad = touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD,
                            // The same rule the board uses: no explicit side means the side the
                            // buttons are not on, so the sketch and the board cannot disagree.
                            arrowPadLeft = (arrowPadSide ?: if (leftHanded) {
                                TouchBoard.Handedness.RIGHT
                            } else {
                                TouchBoard.Handedness.LEFT
                            }) == TouchBoard.Handedness.LEFT,
                        )
                    } else {
                        Text(
                            text = stringResource(
                                R.string.settings_custom_layout_note,
                                touchLayout.changedNames().joinToString(", "),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = onEditTouchLayout,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (touchLayout.isDefault) {
                                stringResource(R.string.settings_edit_layout)
                            } else {
                                stringResource(
                                    R.string.settings_edit_layout_changed,
                                    touchLayout.changedNames().size,
                                )
                            }
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_drag_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 4a. Control method
            SettingsSection(title = stringResource(R.string.settings_control_method_section)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        // weight(1f) on each cell: left to their own content the
                        // cells were sized by their labels, so "Arrow keys" and
                        // "Analog stick" came out different widths in one control.
                        SegmentedButton(
                            selected = touchControlMethod == TouchPreferences.CONTROL_METHOD_REGULAR,
                            onClick = { onTouchControlMethodChanged(TouchPreferences.CONTROL_METHOD_REGULAR) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                            modifier = Modifier.weight(1f),
                            label = { Text(stringResource(R.string.settings_control_analog), maxLines = 1) },
                        )
                        SegmentedButton(
                            selected = touchControlMethod == TouchPreferences.CONTROL_METHOD_ARROW_KEYS,
                            onClick = { onTouchControlMethodChanged(TouchPreferences.CONTROL_METHOD_ARROW_KEYS) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                            modifier = Modifier.weight(1f),
                            label = { Text(stringResource(R.string.settings_control_arrows), maxLines = 1) },
                        )
                        SegmentedButton(
                            selected = touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD,
                            onClick = { onTouchControlMethodChanged(TouchPreferences.CONTROL_METHOD_DPAD) },
                            shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                            modifier = Modifier.weight(1f),
                            label = { Text(stringResource(R.string.settings_control_dpad), maxLines = 1) },
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_control_method_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (touchControlMethod == TouchPreferences.CONTROL_METHOD_ARROW_KEYS ||
                        touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD
                    ) {
                        // The pad has a side of its own: one thumb moves, the other
                        // shoots, and which is which is the player's call. Only shown
                        // for the schemes that draw it, so the setting cannot look
                        // broken on a board with no pad on screen.
                        Text(
                            text = stringResource(
                                if (touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD) {
                                    R.string.settings_dpad_on
                                } else {
                                    R.string.settings_arrows_on
                                },
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            // Three states, because "follow the buttons" is a real choice
                            // and not the absence of one: a two-button row with nothing
                            // selected when the default applies reads as broken.
                            SegmentedButton(
                                selected = arrowPadSide == null,
                                onClick = { onArrowPadSideChanged(null) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.settings_arrows_auto), maxLines = 1) },
                            )
                            SegmentedButton(
                                selected = arrowPadSide == TouchBoard.Handedness.LEFT,
                                onClick = { onArrowPadSideChanged(TouchBoard.Handedness.LEFT) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.settings_arrows_left), maxLines = 1) },
                            )
                            SegmentedButton(
                                selected = arrowPadSide == TouchBoard.Handedness.RIGHT,
                                onClick = { onArrowPadSideChanged(TouchBoard.Handedness.RIGHT) },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.settings_arrows_right), maxLines = 1) },
                            )
                        }
                        Text(
                            text = if (arrowPadSide == null) {
                                stringResource(
                                    if (touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD) {
                                        R.string.settings_dpad_auto_detail
                                    } else {
                                        R.string.settings_arrows_auto_detail
                                    },
                                    stringResource(
                                        if (leftHanded) R.string.settings_side_right else R.string.settings_side_left,
                                    ),
                                    stringResource(
                                        if (leftHanded) R.string.settings_side_left else R.string.settings_side_right,
                                    ),
                                )
                            } else {
                                stringResource(
                                    if (touchControlMethod == TouchPreferences.CONTROL_METHOD_DPAD) {
                                        R.string.settings_dpad_pinned_detail
                                    } else {
                                        R.string.settings_arrows_pinned_detail
                                    },
                                    stringResource(
                                        if (arrowPadSide == TouchBoard.Handedness.LEFT) {
                                            R.string.settings_side_left
                                        } else {
                                            R.string.settings_side_right
                                        },
                                    ),
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 4b. Touch control options
            SettingsSection(title = stringResource(R.string.settings_touch_section)) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    // Every slider shows its value and its own scale, and the three
                    // share one shape instead of three slightly different ones.
                    SettingsSlider(
                        label = stringResource(R.string.settings_button_size),
                        valueLabel = touchButtonSize.toStringAsMultiple(),
                        value = touchButtonSize,
                        onValueChange = onTouchButtonSizeChanged,
                        valueRange = 0.5f..2.0f,
                        steps = 3,
                    )
                    SettingsSlider(
                        label = stringResource(R.string.settings_button_opacity),
                        valueLabel = touchButtonOpacity.toStringAsPercent(),
                        value = touchButtonOpacity,
                        onValueChange = onTouchButtonOpacityChanged,
                        valueRange = 0.1f..1.0f,
                        steps = 9,
                    )
                    SettingsSlider(
                        label = stringResource(R.string.settings_joystick_dead_zone),
                        valueLabel = touchJoystickDeadZone.toStringAsPercent(),
                        value = touchJoystickDeadZone,
                        onValueChange = onTouchJoystickDeadZoneChanged,
                        valueRange = 0.02f..0.15f,
                        steps = 7,
                    )
                    Text(
                        text = stringResource(R.string.settings_touch_options_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 5. Translations: the language, then a row per imported title
            // The built-in names come first so the list is usable before the server
            // answers; discovery only adds languages this build has not heard of.
            val languages = (availableLanguages + TranslationLanguages.catalogue).distinct()
            SettingsSection(title = stringResource(R.string.settings_game_languages_title)) {
                SettingsExpandRow(
                    label = stringResource(R.string.settings_game_languages_title),
                    current = stringResource(R.string.settings_game_languages_summary),
                    expanded = gameLanguagesExpanded,
                    onToggle = { gameLanguagesExpanded = !gameLanguagesExpanded },
                )
                AnimatedVisibility(visible = gameLanguagesExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.settings_game_languages_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    when {
                        isTranslationDiscoveryInProgress -> {
                            // A progress spinner is a status glyph, not a section. Left to
                            // fill the width it drew an arc the size of the screen and
                            // pushed everything below it out of place.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = stringResource(R.string.settings_translation_discovering),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        else -> {
                            // A plain column, not a scrolling list inside a scrolling
                            // screen: two vertical scrollers fighting over the same
                            // gesture is why the list dragged the whole page with it.
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = palette.cardElevated,
                                border = BorderStroke(1.dp, palette.hairline),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    languages.forEachIndexed { index, langCode ->
                                        val selected = translationLanguage == langCode
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .selectable(
                                                    selected = selected,
                                                    role = Role.RadioButton,
                                                    onClick = { onTranslationLanguageChanged(langCode) },
                                                )
                                                .padding(horizontal = 16.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Text(
                                                text = TranslationLanguages.displayName(langCode),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                        if (index < languages.lastIndex) {
                                            HorizontalDivider(
                                                color = palette.hairline,
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            Text(
                                text = TranslationLanguages.description(translationLanguage),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (discoveredPatches.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.settings_translation_no_metadata),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = onDiscoverLanguages,
                                enabled = !isTranslationDiscoveryInProgress,
                            ) {
                                Text(stringResource(R.string.settings_translation_refresh))
                            }
                        }
                    }

                    if (isTranslating) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            progress = { translationProgress.coerceIn(0f, 1f) },
                        )
                        Text(
                            text = translationProgressMessage.takeIf { it.isNotEmpty() }
                                ?: stringResource(
                                    R.string.settings_translation_downloading,
                                    TranslationLanguages.displayName(translationLanguage),
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                }
            }

            // 5a. Install the chosen language, per imported title.
            //
            // A patch overlays one game, so installing needs a game: the old single
            // button passed the language code to the install path where a game id
            // belonged, and every press was refused as an unsupported title.
            val patchableTitles = titles.filter { title ->
                installedMap[title.id] == true && PatchInstallPlan.supportedFor(title.id)
            }
            if (gameLanguagesExpanded) {
            SettingsSection(
                title = stringResource(
                    R.string.settings_install_patch_title,
                    TranslationLanguages.displayName(translationLanguage),
                ),
            ) {
                val anyAvailable = patchableTitles.any { candidate ->
                    TranslationLanguages.availability(candidate.id, translationLanguage, discoveredPatches) ==
                        TranslationLanguages.Availability.AVAILABLE
                }
                if (patchableTitles.isEmpty() || !anyAvailable) {
                    Text(
                        text = if (patchableTitles.isEmpty()) {
                            stringResource(R.string.settings_translation_no_titles)
                        } else {
                            stringResource(
                                R.string.settings_translation_none_can_show,
                                TranslationLanguages.displayName(translationLanguage),
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardElevated,
                        border = BorderStroke(1.dp, palette.hairline),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            patchableTitles.forEachIndexed { index, title ->
                                val patched = patchedMap[title.id] == true
                                val busy = translatingGame == title.id
                                val availability = TranslationLanguages.availability(
                                    title.id, translationLanguage, discoveredPatches
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = "${title.code}  ${title.subtitle}",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = when {
                                                availability == TranslationLanguages.Availability.PATCH_DOES_NOT_COVER_TITLE ||
                                                    availability == TranslationLanguages.Availability.ENGLISH_ONLY_TITLE ->
                                                    stringResource(
                                                        R.string.settings_translation_not_for_game,
                                                        TranslationLanguages.displayName(translationLanguage),
                                                        title.code,
                                                    )
                                                patched -> stringResource(R.string.settings_patch_installed)
                                                else -> stringResource(R.string.settings_no_patch)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (patched) {
                                                palette.readyContent
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { onInstallTranslation(title.id, translationLanguage) },
                                        enabled = availability == TranslationLanguages.Availability.AVAILABLE && !isTranslating,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            when {
                                                busy -> stringResource(R.string.settings_action_installing)
                                                patched -> stringResource(R.string.settings_action_update)
                                                else -> stringResource(R.string.settings_action_install)
                                            }
                                        )
                                    }
                                }
                                if (index < patchableTitles.lastIndex) {
                                    HorizontalDivider(
                                        color = palette.hairline,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }

            // 6. Library
            SettingsSection(
                title = stringResource(
                    R.string.settings_library_title,
                    LauncherUiLogic.installedCount(titles, installedMap),
                    titles.size,
                )
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        titles.forEachIndexed { index, title ->
                            val ready = installedMap[title.id] == true
                            val patched = patchedMap[title.id] == true
                            val hasFont = fontMap[title.id] == true
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onJumpToTitle(index) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = title.code,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = title.accent(palette.isDark),
                                    modifier = Modifier.width(46.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title.subtitle,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = when {
                                            !ready -> stringResource(R.string.stage_not_imported)
                                            patched -> stringResource(R.string.settings_library_patched, TranslationLanguages.displayName(translationLanguage))
                                            hasFont -> stringResource(R.string.settings_ready_japanese_font)
                                            else -> stringResource(R.string.settings_ready_bundled_font)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (ready) palette.readyContent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (index < titles.lastIndex) {
                                HorizontalDivider(
                                    color = palette.hairline,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 7. App updates
            SettingsSection(title = stringResource(R.string.settings_updates_section)) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_version, installedVersionName),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val statusText = when (updateState) {
                                UpdateUiState.Checking -> stringResource(R.string.settings_update_checking_releases)
                                is UpdateUiState.UpToDate -> stringResource(R.string.settings_update_latest)
                                is UpdateUiState.Available ->
                                    stringResource(
                                        R.string.settings_update_available,
                                        updateState.release.version,
                                    )
                                else -> stringResource(R.string.settings_update_note)
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        FilledTonalButton(
                            onClick = onCheckForUpdates,
                            enabled = updateState !is UpdateUiState.Checking &&
                                updateState !is UpdateUiState.Downloading &&
                                updateState !is UpdateUiState.Verifying,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(if (updateState is UpdateUiState.Checking) stringResource(R.string.settings_update_checking) else stringResource(R.string.settings_update_check))
                        }
                    }
                }
            }

            // 8. Storage & game files
            SettingsSection(title = stringResource(R.string.settings_storage_section)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_storage_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onBrowseDataFolder,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_browse_data_folder))
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_data_folder_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onExportSaves,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_export_saves))
                        }
                        OutlinedButton(
                            onClick = onImportSaves,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestorePage,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_import_saves))
                        }
                    }
                    if (saveNotice.isNotBlank()) {
                        val isError = LauncherUiLogic.looksLikeErrorNotice(saveNotice)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ) {
                            Text(
                                text = saveNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_saves_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 9. Credits: this app
            SettingsSection(title = stringResource(R.string.settings_credits_app)) {
                CreditListCard(
                    entries = CreditsCatalog.appCredits,
                    onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
                )
            }

            // 10. Credits: game engines
            SettingsSection(title = stringResource(R.string.settings_credits_engines)) {
                CreditListCard(
                    entries = CreditsCatalog.engineCredits,
                    onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
                )
            }

            // 11. Credits: libraries, fonts & translations
            SettingsSection(title = stringResource(R.string.settings_credits_libraries)) {
                CreditListCard(
                    entries = CreditsCatalog.libraryCredits,
                    onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
                )
            }

            // 12. Version and repository
            HorizontalDivider(color = palette.hairline)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Version text: tap 7 times to unlock developer mode.
                val versionText = "${CreditsCatalog.PROJECT_NAME} v$installedVersionName" +
                    (if (developerMode) "  🔧" else "") +
                    (if (!developerMode && developerTapCount > 0) "  (${developerTapCount}/7)" else "")
                Text(
                    text = versionText,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (developerMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                // Resolved in composition: clearAndSetSemantics below is not a
                // composable position, so the translated text has to exist first.
                val versionTapDescription = if (developerMode) {
                    stringResource(R.string.settings_developer_unlocked)
                } else {
                    stringResource(
                        R.string.settings_developer_unlock_hint,
                        7 - developerTapCount,
                        CreditsCatalog.PROJECT_NAME,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            onVersionTap()
                            runCatching { uriHandler.openUri(CreditsCatalog.PROJECT_REPO_URL) }
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = versionTapDescription
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = CreditsCatalog.PROJECT_REPO_LABEL,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                }

                // Developer mode section (only visible when unlocked).
                if (developerMode) {
                    DeveloperSection(
                        monitorShown = developerMonitorShown,
                        onToggleMonitor = onToggleDeveloperMonitor,
                        incidents = diagnosticIncidents,
                        onExportDiagnostics = onExportDiagnostics,
                        onClearDiagnostics = onClearDiagnostics,
                    )
                }
            }
        }
    }
}

/**
 * Developer mode section shown in Settings after unlocking.
 * Contains a toggle for the floating system monitor overlay.
 */
@Composable
private fun DeveloperSection(
    monitorShown: Boolean,
    onToggleMonitor: () -> Unit,
    incidents: List<DiagnosticIncident> = emptyList(),
    onExportDiagnostics: () -> Unit = {},
    onClearDiagnostics: () -> Unit = {},
) {
    val palette = LocalTouhouPalette.current
    SettingsSection(title = stringResource(R.string.dev_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dev_monitor_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.dev_monitor_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = monitorShown,
                    onCheckedChange = { _ -> onToggleMonitor() },
                )
            }
            if (monitorShown) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.dev_monitor_active_title),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.dev_monitor_active_detail),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider(color = palette.hairline)
            DiagnosticsBlock(
                incidents = incidents,
                onExportDiagnostics = onExportDiagnostics,
                onClearDiagnostics = onClearDiagnostics,
            )
        }
    }
}

/**
 * Crash diagnostics, inside Developer Mode only: collection status, the
 * recorded incidents (newest first), per-incident details, JSON export and
 * history clearing. Hidden entirely while developer mode is off, because
 * DeveloperSection itself is.
 */
@Composable
private fun DiagnosticsBlock(
    incidents: List<DiagnosticIncident>,
    onExportDiagnostics: () -> Unit,
    onClearDiagnostics: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    var expandedId by remember { mutableStateOf<String?>(null) }
    val timestampFormat = remember {
        java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.SHORT,
            java.text.DateFormat.SHORT,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.diag_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.diag_status_on),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (incidents.isEmpty()) {
            Text(
                text = stringResource(R.string.diag_status_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            incidents.take(20).forEach { incident ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = incident.category.name,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = timestampFormat.format(java.util.Date(incident.timestampMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = incident.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(
                                R.string.diag_line_game_engine,
                                incident.gameTitle ?: stringResource(R.string.diag_no_game),
                                incident.engineId ?: "-",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = {
                            expandedId = if (expandedId == incident.id) null else incident.id
                        }) {
                            Text(stringResource(R.string.diag_details))
                        }
                        if (expandedId == incident.id) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                DetailLine(stringResource(R.string.diag_field_confidence), incident.confidence)
                                incident.exceptionType?.let {
                                    DetailLine(stringResource(R.string.diag_field_exception), it)
                                }
                                incident.nativeSignal?.let {
                                    DetailLine(stringResource(R.string.diag_field_signal), it)
                                }
                                incident.launchStage?.let {
                                    DetailLine(stringResource(R.string.diag_field_stage), it)
                                }
                                incident.lastOperation?.let {
                                    DetailLine(stringResource(R.string.diag_field_operation), it)
                                }
                                incident.message?.takeIf { it.isNotBlank() }?.let { message ->
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (incident.stackTrace.isNotEmpty()) {
                                    Text(
                                        text = incident.stackTrace.take(10).joinToString("\n"),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (incident.nativeBacktrace.isNotEmpty()) {
                                    Text(
                                        text = incident.nativeBacktrace.take(10).joinToString("\n"),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                incident.causeChain.forEach { cause ->
                                    Text(
                                        text = cause,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = onExportDiagnostics,
                enabled = incidents.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(stringResource(R.string.diag_export))
            }
            TextButton(
                onClick = onClearDiagnostics,
                enabled = incidents.isNotEmpty(),
            ) {
                Text(stringResource(R.string.diag_clear))
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Text(
        text = "$label: $value",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CreditListCard(
    entries: List<CreditEntry>,
    onOpenUrl: (String) -> Unit,
) {
    val palette = LocalTouhouPalette.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            entries.forEachIndexed { index, entry ->
                val url = entry.url
                val rowModifier = if (url != null) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onOpenUrl(url) }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = "${entry.title}, ${entry.license}, opens external link"
                        }
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                }
                Row(
                    modifier = rowModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = entry.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = entry.license,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (url != null) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (index < entries.lastIndex) {
                    HorizontalDivider(
                        color = palette.hairline,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

/**
 * One option of a short list, as a full-width row: radio button, name, and what it does.
 *
 * This exists because a segmented row is the wrong control for three long labels. The
 * GPU mode setting had "Performance", "Balanced" and "Power saver" in a row of three
 * equal cells, and "Performance" -- the longest -- was ellipsised to "Performanc" on a
 * phone. A row per option cannot clip: the label wraps, the description sits under it,
 * and the whole row is the touch target (role RadioButton, so TalkBack announces the
 * choice and whether it is selected) instead of a third of a thin bar.
 */
/**
 * A settings row that opens a list instead of choosing a value itself.
 *
 * The current value stays visible while the list is closed, so a folded row still
 * answers "what is this set to?" without being opened.
 */
@Composable
private fun SettingsExpandRow(
    label: String,
    current: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = expanded, role = Role.Button, onClick = onToggle)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = current,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A glyph rather than a drawn icon: it reads in every script and needs no
        // asset for a control this small.
        Text(
            text = if (expanded) "\u25B4" else "\u25BE",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsChoiceRow(
    label: String,
    description: String,
    selected: Boolean,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // A language row has nothing to explain: its label is the language's own
            // name. Drawing an empty Text anyway would reserve a blank line under
            // every row and space the list out for no reason.
            if (description.isNotEmpty()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

/** Tactile landscape schematic illustrating left- vs right-handed button placement. */
/**
 * A sketch of the board the player is about to get.
 *
 * It shows what the settings above it do: which side the buttons are on, and -- for the
 * arrow-key scheme -- the pad, on the side that was chosen. When the pad is asked for on
 * the buttons' own side the board stacks it above them, so the sketch does too, and it
 * gets the extra height that needs rather than pretending the two can share a row.
 */
@Composable
private fun ControlsDiagram(
    leftHanded: Boolean,
    arrowKeys: Boolean = false,
    dpad: Boolean = false,
    arrowPadLeft: Boolean = !leftHanded,
) {
    val palette = LocalTouhouPalette.current
    // Both keyed schemes draw a movement pad in the arrow pad's corner, so the
    // sketch lays them out the same way and only the art differs.
    val showsPad = arrowKeys || dpad
    val padAboveButtons = showsPad && arrowPadLeft == leftHanded
    val padBesidePlayfield = showsPad && !padAboveButtons
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(if (padAboveButtons) 150.dp else 104.dp)
            .semantics {
                contentDescription = diagramDescription(leftHanded, arrowKeys, dpad, arrowPadLeft)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leftHanded) {
                ButtonsColumn(leftHanded = true, padAbove = padAboveButtons, dpad = dpad)
                PlayfieldPreview(modifier = Modifier.weight(1f), arrowKeys = arrowKeys, dpad = dpad)
                if (padBesidePlayfield) MovementPadPreview(dpad = dpad)
            } else {
                if (padBesidePlayfield) MovementPadPreview(dpad = dpad)
                PlayfieldPreview(modifier = Modifier.weight(1f), arrowKeys = arrowKeys, dpad = dpad)
                ButtonsColumn(leftHanded = false, padAbove = padAboveButtons, dpad = dpad)
            }
        }
    }
}

/** What the sketch says to a screen reader, in the same terms as the settings. */
private fun diagramDescription(
    leftHanded: Boolean,
    arrowKeys: Boolean,
    dpad: Boolean,
    arrowPadLeft: Boolean,
): String {
    val buttons = if (leftHanded) "left" else "right"
    if (!arrowKeys && !dpad) {
        return "Action buttons on the $buttons side, movement zone across the rest of the screen"
    }
    val pad = if (arrowPadLeft) "left" else "right"
    val where = if (arrowPadLeft == leftHanded) "above the buttons" else "on the opposite side"
    val scheme = if (dpad) "D-pad" else "Arrow keys"
    return "$scheme on the $pad, $where. Action buttons on the $buttons side"
}

@Composable
private fun ButtonsColumn(leftHanded: Boolean, padAbove: Boolean, dpad: Boolean = false) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (padAbove) MovementPadPreview(dpad = dpad)
        ButtonClusterPreview(leftHanded = leftHanded)
    }
}

/** The movement pad the sketch draws: the four-arrow plus, or the integrated d-pad. */
@Composable
private fun MovementPadPreview(dpad: Boolean) {
    if (dpad) DpadPreview() else ArrowPadPreview()
}

/** The integrated d-pad: one square the thumb stays on, with its knob at rest. */
@Composable
private fun DpadPreview() {
    val palette = LocalTouhouPalette.current
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
            .border(1.dp, palette.hairline, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f))
                .border(1.dp, palette.hairline, CircleShape),
        )
    }
}

/** The arrow-key plus: one dot per direction, in the shape a thumb expects. */
@Composable
private fun ArrowPadPreview() {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MiniArrowDot("↑")
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            MiniArrowDot("←")
            MiniArrowDot("↓")
            MiniArrowDot("→")
        }
    }
}

@Composable
private fun MiniArrowDot(label: String) {
    val palette = LocalTouhouPalette.current
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
            .border(1.dp, palette.hairline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayfieldPreview(
    modifier: Modifier = Modifier,
    arrowKeys: Boolean = false,
    dpad: Boolean = false,
) {
    val palette = LocalTouhouPalette.current
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .border(1.dp, palette.hairline, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            // All three schemes steer by touch; only one of them has a stick, and
            // saying "drag to steer" over a keyed board was a promise the board
            // did not keep.
            text = when {
                dpad -> "4:3 Game · D-pad"
                arrowKeys -> "4:3 Game · Arrow keys"
                else -> "4:3 Game · Drag to steer"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ButtonClusterPreview(leftHanded: Boolean = false) {
    // Three columns and two rows, the same grid the board is built from: Focus and Auto
    // are one cell, Shoot and Bomb span two. The old sketch was a plain 2x2 square, which
    // showed two buttons per row where the board has a circle and a pill.
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (leftHanded) {
                MiniControlPill("SHT")
                MiniControlDot("FOC")
            } else {
                MiniControlDot("FOC")
                MiniControlPill("SHT")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (leftHanded) {
                MiniControlDot("AUTO")
                MiniControlPill("BOM")
            } else {
                MiniControlPill("BOM")
                MiniControlDot("AUTO")
            }
        }
    }
}

@Composable
private fun MiniControlPill(label: String) {
    val palette = LocalTouhouPalette.current
    Box(
        modifier = Modifier
            .width(74.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
            .border(1.dp, palette.hairline, RoundedCornerShape(17.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
        )
    }
}

@Composable
private fun MiniControlDot(label: String) {
    val palette = LocalTouhouPalette.current
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
            .border(1.dp, palette.hairline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
        )
    }
}

/**
 * Fallback first-launch font setup screen shown only when a build lacks the
 * bundled Japanese font asset.
 */
@Composable
private fun FontSetupScreen(
    setup: FontSetupUi,
    onRequestPermission: () -> Unit,
    onPickFolder: () -> Unit,
    onPickFile: () -> Unit,
    onInstallFound: (Uri) -> Unit,
    onSkip: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Japanese font setup",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = when (setup.message) {
                    FontSetupState.ScanMessage.NOT_LOOKED ->
                        "Looking for msgothic.ttc on this device..."
                    FontSetupState.ScanMessage.FOUND_ON_DEVICE ->
                        "Found msgothic.ttc on this device. Install it so every game renders Japanese text cleanly."
                    FontSetupState.ScanMessage.NOT_FOUND_LOOKED_PARTIALLY ->
                        "Could not find msgothic.ttc yet. Allow storage access or pick the file directly."
                    FontSetupState.ScanMessage.NOT_FOUND ->
                        "Select msgothic.ttc or a folder containing it so menus and dialogue render properly."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (setup.error != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = setup.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                    )
                }
            }
            if (setup.scanning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Checking storage...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (setup.foundUri != null) {
                Button(
                    onClick = { onInstallFound(setup.foundUri) },
                    enabled = !setup.scanning,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(setup.installLabel)
                }
            }
            if (setup.showPermission) {
                FilledTonalButton(
                    onClick = onRequestPermission,
                    enabled = !setup.scanning,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Search device storage")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onPickFolder,
                    enabled = !setup.scanning,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Pick folder")
                }
                OutlinedButton(
                    onClick = onPickFile,
                    enabled = !setup.scanning,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.FontDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Pick file")
                }
            }
            HorizontalDivider(color = palette.hairline)
            TextButton(
                onClick = onSkip,
                enabled = !setup.scanning,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("Continue without adding a font")
            }
        }
    }
}

/** A slider value shown the way a person reads it, e.g. `1.25×` or `85%`. */
private fun Float.toStringAsMultiple(): String {
    val rounded = (this * 100f).roundToInt() / 100f
    val text = if (rounded == rounded.toInt().toFloat()) rounded.toInt().toString() else rounded.toString()
    return "$text×"
}

private fun Float.toStringAsPercent(): String = "${(this * 100f).roundToInt()}%"

/**
 * One slider row: label on the left, current value on the right, track below.
 *
 * The screen had three sliders with three slightly different label treatments and
 * no value shown at all, so a half-way thumb meant nothing and a drag that did
 * register looked exactly like one that did not. The value doubles as the
 * slider's state description, so TalkBack announces it instead of a percentage
 * of the track.
 */
@Composable
private fun SettingsSlider(
    label: String,
    valueLabel: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { stateDescription = valueLabel },
        )
    }
}

private suspend fun delayMainThread(millis: Long) = suspendCancellableCoroutine<Unit> { cont ->
    val handler = Handler(Looper.getMainLooper())
    val runnable = Runnable {
        if (cont.isActive) cont.resume(Unit)
    }
    handler.postDelayed(runnable, millis)
    cont.invokeOnCancellation { handler.removeCallbacks(runnable) }
}
