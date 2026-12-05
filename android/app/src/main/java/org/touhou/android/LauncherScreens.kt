package org.touhou.android

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.coroutines.resume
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
        if (patched) parts += "English patch"
        parts += if (fontInstalled) "Japanese font ready" else "Bundled M+ 1p font"
        parts += "Touch & gamepad"
        return parts.joinToString(" · ")
    }

    /** Required game files summary used in setup and diagnostics for each title. */
    fun requiredArchiveSummary(gameId: String): String = when (gameId) {
        "th06" -> "TH06 game files"
        "th07" -> "TH07 game files"
        "th08" -> "TH08 game files"
        "th09" -> "TH09 game files"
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
        "th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th18", "th19", "th20" ->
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

private val TopScrimBrush = Brush.verticalGradient(
    colors = listOf(Color(0xC809080C), Color.Transparent),
)
private val WideHorizontalScrimBrush = Brush.horizontalGradient(
    0.0f to Color(0x1809080C),
    0.42f to Color(0x7009080C),
    0.72f to Color(0xDC09080C),
    1.0f to Color(0xF509080C),
)
private val WideBottomScrimBrush = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color(0xF009080C)),
)
private val PortraitBottomScrimBrush = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.35f to Color(0x9909080C),
    0.68f to Color(0xE609080C),
    1.0f to Color(0xFA09080C),
)

private enum class LauncherRoute { Stage, Settings }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TouhouApp(
    th06Installed: Boolean,
    th07Installed: Boolean,
    th08Installed: Boolean,
    th09Installed: Boolean,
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
    th08FontInstalled: Boolean,
    th09FontInstalled: Boolean,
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
    th08Patched: Boolean,
    th09Patched: Boolean,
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
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    onImport: (String) -> Unit,
    onPlay: (String) -> Unit,
    onTranslate: (String) -> Unit,
    onInstallFont: (String) -> Unit,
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
    installedVersionName: String = "1.0.0",
    updateState: UpdateUiState = UpdateUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
    onStartUpdateDownload: (UpdateRelease) -> Unit = {},
    onPostponeUpdate: (UpdateRelease) -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onRequestInstallPermission: (UpdateRelease, String) -> Unit = { _, _ -> },
    onLaunchUpdateInstaller: (UpdateRelease, String) -> Unit = { _, _ -> },
    onDismissUpdateDialog: () -> Unit = {},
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
        th06Installed, th07Installed, th08Installed, th09Installed, th10Installed, th11Installed, th12Installed, th13Installed, th14Installed, th15Installed, th16Installed, th17Installed, th18Installed, th19Installed, th20Installed,
    ) {
        mapOf(
            "th06" to th06Installed,
            "th07" to th07Installed,
            "th08" to th08Installed,
            "th09" to th09Installed,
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
        th06FontInstalled, th07FontInstalled, th08FontInstalled,
        th09FontInstalled, th10FontInstalled, th11FontInstalled, th12FontInstalled, th13FontInstalled, th14FontInstalled, th15FontInstalled, th16FontInstalled, th17FontInstalled, th18FontInstalled, th19FontInstalled, th20FontInstalled,
    ) {
        mapOf(
            "th06" to th06FontInstalled,
            "th07" to th07FontInstalled,
            "th08" to th08FontInstalled,
            "th09" to th09FontInstalled,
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
        th06Patched, th07Patched, th08Patched, th09Patched, th10Patched, th11Patched, th12Patched, th13Patched, th14Patched, th15Patched, th16Patched, th17Patched, th18Patched, th19Patched, th20Patched,
    ) {
        mapOf(
            "th06" to th06Patched,
            "th07" to th07Patched,
            "th08" to th08Patched,
            "th09" to th09Patched,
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

    BackHandler(enabled = route == LauncherRoute.Settings) {
        route = LauncherRoute.Stage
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
                fontInstalled = fontMap[sheetGame.id] == true,
                patched = patchedMap[sheetGame.id] == true,
                busyImporting = importingGame == sheetGame.id,
                busyTranslating = translatingGame == sheetGame.id,
                anyBusy = importingGame != null || translatingGame != null,
                leftHanded = leftHanded,
                announcement = announcement.takeIf { messageGame == null || messageGame == sheetGame.id }.orEmpty(),
                onImport = { onImport(sheetGame.id) },
                onInstallFont = { onInstallFont(sheetGame.id) },
                onTranslate = { onTranslate(sheetGame.id) },
                onOpenSettings = {
                    setupSheetGameId = null
                    route = LauncherRoute.Settings
                },
            )
        }
    }
}

/**
 * Full-viewport console Cover-Art Stage.
 *
 * Replaces vertical card lists with a live horizontal artwork stage, a floating
 * top bar, an editorial dossier + instant action row, and a 6-title cover dock.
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
    LaunchedEffect(currentPage) {
        dockListState.animateScrollToItem(currentPage)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A090D)),
    ) {
        val isWide = maxWidth >= 600.dp

        // Full-bleed swipeable poster backdrop across all titles.
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { page ->
            val title = titles[page]
            Box(modifier = Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = title.posterRes),
                    contentDescription = "${title.code} ${title.subtitle} artwork",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // Top scrim for chrome legibility.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .align(Alignment.TopCenter)
                        .background(TopScrimBrush),
                )
                // Editorial bottom / lateral vignette for dossier & dock contrast.
                if (isWide) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(WideHorizontalScrimBrush),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .align(Alignment.BottomCenter)
                            .background(WideBottomScrimBrush),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.68f)
                            .align(Alignment.BottomCenter)
                            .background(PortraitBottomScrimBrush),
                    )
                }
            }
        }

        // Foreground chrome, active title dossier, and 6-title Cover-Art Dock.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Floating Top Bar
            StageTopBar(
                readyCount = readyCount,
                totalCount = titles.size,
                hasErrorReport = hasErrorReport,
                onOpenSettings = onOpenSettings,
            )

            // Active Title Dossier & Action Row
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = if (isWide) 32.dp else 20.dp),
            ) {
                val showNotice = announcement.isNotBlank() &&
                    (messageGame == null || messageGame == activeTitle.id)

                StageDossier(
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
                        .align(if (isWide) Alignment.CenterEnd else Alignment.BottomStart)
                        .widthIn(max = if (isWide) 420.dp else 520.dp)
                        .padding(bottom = if (isWide) 12.dp else 18.dp),
                )
            }

            // Bottom Cover-Art Dock
            CoverArtDock(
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0x99111016),
            border = BorderStroke(1.dp, Color(0x28FFFFFF)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Touhou",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color(0xFFF6F2EB),
                    modifier = Modifier.semantics { heading() },
                )
                Box(
                    modifier = Modifier
                        .size(width = 1.dp, height = 14.dp)
                        .background(Color(0x38FFFFFF)),
                )
                Text(
                    text = "$readyCount / $totalCount ready",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = Color(0xFFCFC8BF),
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = Color(0x99111016),
            border = BorderStroke(1.dp, Color(0x28FFFFFF)),
        ) {
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = if (hasErrorReport) {
                            "Settings, error log available"
                        } else {
                            "Settings"
                        }
                    },
            ) {
                BadgedBox(
                    badge = {
                        if (hasErrorReport) {
                            Badge(containerColor = Color(0xFFFF6B76))
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = Color(0xFFF6F2EB),
                    )
                }
            }
        }
    }
}

@Composable
private fun StageDossier(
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
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Eyebrow: Chapter code + Year + Crisp Status Pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${title.code} · ${title.year}",
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = title.accentDark,
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (installed) Color(0xCC123524) else Color(0xB82D2418),
                border = BorderStroke(
                    1.dp,
                    if (installed) Color(0x6649C585) else Color(0x55EAB86E),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (installed) Color(0xFF7BE8AD) else Color(0xFFF5C97B)),
                    )
                    Text(
                        text = if (installed) "Ready" else "Not imported",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (installed) Color(0xFFD9FDE9) else Color(0xFFFFE7BE),
                    )
                }
            }
        }

        // Editorial Serif Title
        Text(
            text = title.subtitle,
            style = MaterialTheme.typography.displaySmall.copy(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 36.sp,
                letterSpacing = (-0.3).sp,
            ),
            color = Color(0xFFFAF7F2),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        // Single concise metadata line
        Text(
            text = LauncherUiLogic.stageSummary(
                title = title,
                installed = installed,
                fontInstalled = fontInstalled,
                patched = patched,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFD4CEC5),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        // Inline live progress or truthful status banner
        if (busyImporting || busyTranslating) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCC16141C),
                border = BorderStroke(1.dp, Color(0x33FFFFFF)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = title.accentDark,
                    )
                    Text(
                        text = notice.ifBlank {
                            if (busyImporting) "Importing ${title.code} game files..." else "Installing English patch..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFF3EFE8),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else if (notice.isNotBlank()) {
            val isError = LauncherUiLogic.looksLikeErrorNotice(notice)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isError) Color(0xDB3B141A) else Color(0xCC16151C),
                border = BorderStroke(
                    1.dp,
                    if (isError) Color(0x88FF7B86) else Color(0x2EFFFFFF),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                        contentDescription = null,
                        tint = if (isError) Color(0xFFFFB2B8) else Color(0xFFD5CFC6),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFF7F3EC),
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
                                text = "Log",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFFFC5CA),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Primary Action Row (Play/Import + Setup)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (installed) {
                Button(
                    onClick = onPlay,
                    enabled = !anyBusy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = title.ctaContainerDark,
                        contentColor = title.ctaContentDark,
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Play ${title.code}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            } else {
                Button(
                    onClick = onImport,
                    enabled = !anyBusy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = title.ctaContainerDark,
                        contentColor = title.ctaContentDark,
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Import game files",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                onClick = onOpenSetup,
                shape = RoundedCornerShape(14.dp),
                color = Color(0xB818171F),
                border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = Color(0xFFF6F2EB),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Setup",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFF6F2EB),
                    )
                }
            }
        }
    }
}

/**
 * Horizontal 6-title Cover-Art Dock pinned cleanly across the bottom of the Stage.
 */
@Composable
private fun CoverArtDock(
    titles: List<TitleMeta>,
    activeIndex: Int,
    installedMap: Map<String, Boolean>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
    ) {
        HorizontalDivider(
            color = Color(0x1EFFFFFF),
            thickness = 1.dp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(titles, key = { _, item -> item.id }) { index, title ->
                val isSelected = index == activeIndex
                val isInstalled = installedMap[title.id] == true
                val tileScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.0f else 0.86f,
                    animationSpec = tween(160),
                    label = "dock_scale_${title.id}",
                )
                val tileAlpha by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0.62f,
                    animationSpec = tween(160),
                    label = "dock_alpha_${title.id}",
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(index) }
                        .padding(horizontal = 2.dp, vertical = 2.dp)
                        .semantics {
                            selected = isSelected
                            contentDescription = "${title.code} ${title.subtitle}, " +
                                if (isInstalled) "ready to play" else "not imported"
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .width(64.dp)
                            .aspectRatio(3f / 4f)
                            .graphicsLayer {
                                scaleX = tileScale
                                scaleY = tileScale
                                alpha = tileAlpha
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) title.accentDark else Color(0x33FFFFFF),
                                shape = RoundedCornerShape(10.dp),
                            ),
                    ) {
                        Image(
                            painter = painterResource(id = title.posterRes),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (isInstalled) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(5.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF0A090D))
                                    .padding(1.5.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF6FE8A8)),
                            )
                        }
                    }
                    Text(
                        text = title.code,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (isSelected) title.accentDark else Color(0xFFB5AEA4),
                    )
                }
            }
        }
    }
}

/**
 * In-context Material 3 ModalBottomSheet for per-title data import, font choice,
 * English patch management, and controls summary.
 */
@Composable
private fun TitleSetupSheetContent(
    title: TitleMeta,
    installed: Boolean,
    fontInstalled: Boolean,
    patched: Boolean,
    busyImporting: Boolean,
    busyTranslating: Boolean,
    anyBusy: Boolean,
    leftHanded: Boolean,
    announcement: String,
    onImport: () -> Unit,
    onInstallFont: () -> Unit,
    onTranslate: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val supportsPatch = PatchInstallPlan.supportedFor(title.id)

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
            Image(
                painter = painterResource(id = title.posterRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(52.dp)
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, palette.hairline, RoundedCornerShape(10.dp)),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${title.code} · ${title.year}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = title.accent(palette.isDark),
                )
                Text(
                    text = title.subtitle,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                    ),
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
            title = "Game files",
            detail = buildString {
                append(
                    if (installed) {
                        "Game files imported into private app storage. "
                    } else {
                        "Import ${LauncherUiLogic.requiredArchiveSummary(title.id)} to play. "
                    },
                )
                append(LauncherUiLogic.optionalFilesSummary(title.id))
            },
            actionLabel = if (installed) "Re-import" else "Import game files",
            busy = busyImporting,
            enabled = !anyBusy,
            onAction = onImport,
        )

        HorizontalDivider(color = palette.hairline)

        // 2. Font Row
        SetupActionRow(
            icon = Icons.Rounded.FontDownload,
            title = "Japanese font",
            detail = if (fontInstalled) {
                "Japanese font is ready in private storage. You can replace it with a custom Japanese font anytime."
            } else {
                "Uses the bundled M+ 1p Japanese font automatically. Add a custom Japanese font if you prefer."
            },
            actionLabel = if (fontInstalled) "Change" else "Add font",
            busy = false,
            enabled = !anyBusy,
            onAction = onInstallFont,
        )

        HorizontalDivider(color = palette.hairline)

        // 3. Translation Row
        if (supportsPatch) {
            SetupActionRow(
                icon = Icons.Rounded.Translate,
                title = "English patch",
                detail = if (patched) {
                    "Touhou Patch Center English overlay installed."
                } else {
                    "Optional download from Touhou Patch Center (thpatch.net)."
                },
                actionLabel = if (patched) "Update" else "Install",
                busy = busyTranslating,
                enabled = installed && !anyBusy,
                onAction = onTranslate,
            )
            HorizontalDivider(color = palette.hairline)
        }

        // 4. Touch & Gamepad Row
        SetupActionRow(
            icon = Icons.Rounded.SportsEsports,
            title = "Touch & gamepad",
            detail = "${if (leftHanded) "Left-handed" else "Right-handed"} on-screen buttons, 360-degree touch steering, and 4-way menu & name-entry swiping.",
            actionLabel = "Configure",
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
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    currentReport: String?,
    onCopyLog: () -> Unit,
    onClearLog: () -> Unit,
    onBack: () -> Unit,
    onJumpToTitle: (Int) -> Unit,
    installedVersionName: String = "1.0.0",
    updateState: UpdateUiState = UpdateUiState.Idle,
    onCheckForUpdates: () -> Unit = {},
) {
    val palette = LocalTouhouPalette.current
    var copiedFeedback by remember { mutableStateOf(false) }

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
                        text = "Settings",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to library",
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
                SettingsSection(title = "Error log") {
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
                                    Text(if (copiedFeedback) "Copied" else "Copy error log")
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
                                    Text("Clear")
                                }
                            }
                        }
                    }
                }
            }

            // 2. Appearance
            SettingsSection(title = "Appearance") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = darkTheme,
                        onClick = { onDarkThemeChanged(true) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    ) {
                        Text("Dark")
                    }
                    SegmentedButton(
                        selected = !darkTheme,
                        onClick = { onDarkThemeChanged(false) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.LightMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    ) {
                        Text("Light")
                    }
                }
            }

            // 3. On-Screen Controls
            SettingsSection(title = "On-screen controls") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = !leftHanded,
                            onClick = { onLeftHandedChanged(false) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        ) {
                            Text("Buttons on right")
                        }
                        SegmentedButton(
                            selected = leftHanded,
                            onClick = { onLeftHandedChanged(true) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        ) {
                            Text("Buttons on left")
                        }
                    }
                    ControlsDiagram(leftHanded = leftHanded)
                    Text(
                        text = "Drag anywhere outside the buttons to steer in 360 degrees. In pause menus and high-score or replay name-entry screens, swipe up, down, left, or right to navigate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 4. Library Overview (All Titles TH06–TH12)
            SettingsSection(title = "Library (${LauncherUiLogic.installedCount(titles, installedMap)} of ${titles.size} ready)") {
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
                                            !ready -> "Not imported"
                                            patched -> "Ready · English patch"
                                            hasFont -> "Ready · Japanese font"
                                            else -> "Ready · Bundled font"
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

            // 5. App Updates
            SettingsSection(title = "App updates") {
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
                                text = "Version $installedVersionName",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val statusText = when (updateState) {
                                UpdateUiState.Checking -> "Checking GitHub Releases…"
                                is UpdateUiState.UpToDate -> "You are on the latest stable release."
                                is UpdateUiState.Available -> "Update v${updateState.release.version} is available."
                                else -> "Stable updates are verified with SHA-256 and signing certificate checks."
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
                            Text(if (updateState is UpdateUiState.Checking) "Checking…" else "Check")
                        }
                    }
                }
            }

            // 6. Storage & Ownership Note
            SettingsSection(title = "Storage & game files") {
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
                        text = "Imported game files, saves, replays, and settings stay inside private app storage. No copyrighted Touhou game files are bundled with this launcher.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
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
@Composable
private fun ControlsDiagram(leftHanded: Boolean) {
    val palette = LocalTouhouPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp)
            .semantics {
                contentDescription = if (leftHanded) {
                    "Action buttons on the left side, movement zone across the rest of the screen"
                } else {
                    "Action buttons on the right side, movement zone across the rest of the screen"
                }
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
                ButtonClusterPreview()
                PlayfieldPreview(modifier = Modifier.weight(1f))
            } else {
                PlayfieldPreview(modifier = Modifier.weight(1f))
                ButtonClusterPreview()
            }
        }
    }
}

@Composable
private fun PlayfieldPreview(modifier: Modifier = Modifier) {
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
            text = "4:3 Game · Drag to steer",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ButtonClusterPreview() {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniControlDot("FOC")
            MiniControlDot("BOM")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniControlDot("AUTO")
            MiniControlDot("SHT")
        }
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
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                ),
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

private suspend fun delayMainThread(millis: Long) = suspendCancellableCoroutine<Unit> { cont ->
    val handler = Handler(Looper.getMainLooper())
    val runnable = Runnable {
        if (cont.isActive) cont.resume(Unit)
    }
    handler.postDelayed(runnable, millis)
    cont.invokeOnCancellation { handler.removeCallbacks(runnable) }
}
