package org.touhou.android

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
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
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.coroutines.resume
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

/** Pure, unit-testable presentation helpers shared across launcher screens. */
internal object LauncherUiLogic {
    /**
     * Chooses which title leads the Collection spotlight: the first installed title,
     * falling back to the first catalog entry when no titles have been imported yet.
     */
    fun pickFeaturedTitle(
        catalog: List<TitleMeta>,
        installedMap: Map<String, Boolean>,
    ): TitleMeta =
        catalog.firstOrNull { installedMap[it.id] == true } ?: catalog.first()

    /** Concise, truthful single-line status for one title on Collection cards. */
    fun titleStatusLine(
        installed: Boolean,
        fontInstalled: Boolean,
        patched: Boolean,
        busy: Boolean,
    ): String {
        if (busy) return "Working..."
        if (!installed) return "Import PC folder"
        val parts = mutableListOf<String>()
        if (patched) parts += "English patch"
        parts += if (fontInstalled) "MS Gothic" else "M+ 1p font"
        return parts.joinToString(" · ")
    }

    /** True when a launcher announcement reports an import, patch, or launch failure. */
    fun looksLikeErrorNotice(message: String): Boolean {
        val lower = message.lowercase()
        return listOf(
            "failed",
            "not a valid",
            "missing",
            "cannot",
            "could not",
            "unable",
            "error",
            "rejected",
            "corrupt",
            "empty",
        ).any { it in lower }
    }
}

private enum class LauncherDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    Collection("Collection", Icons.Rounded.GridView, Icons.Outlined.GridView),
    Settings("Settings", Icons.Rounded.Tune, Icons.Outlined.Tune),
}

private enum class ScreenMode {
    FontSetup,
    Detail,
    Collection,
    Settings,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TouhouApp(
    th06Installed: Boolean,
    th07Installed: Boolean,
    th08Installed: Boolean,
    th09Installed: Boolean = false,
    th10Installed: Boolean = false,
    th06FontInstalled: Boolean,
    th07FontInstalled: Boolean,
    th08FontInstalled: Boolean,
    th09FontInstalled: Boolean = false,
    th10FontInstalled: Boolean = false,
    th06Patched: Boolean,
    th07Patched: Boolean,
    th08Patched: Boolean,
    th09Patched: Boolean = false,
    th10Patched: Boolean = false,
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
    showMessageOverTitle: Boolean,
    messageGame: String?,
    onMessageSeen: () -> Unit,
    currentReport: String?,
    onCopyLog: () -> Unit,
    onClearLog: () -> Unit,
    fontSetup: FontSetupUi,
    onSetupPermission: () -> Unit,
    onSetupPickFolder: () -> Unit,
    onSetupPickFile: () -> Unit,
    onSetupInstallFound: (Uri) -> Unit,
    onSetupSkip: () -> Unit,
) {
    var destinationName by rememberSaveable { mutableStateOf(LauncherDestination.Collection.name) }
    var selectedGame by rememberSaveable { mutableStateOf<String?>(null) }
    val destination = LauncherDestination.valueOf(destinationName)

    BackHandler(enabled = selectedGame != null) { selectedGame = null }

    LaunchedEffect(showMessageOverTitle) {
        if (showMessageOverTitle) {
            selectedGame = null
            onMessageSeen()
        }
    }

    val installedMap = remember(th06Installed, th07Installed, th08Installed, th09Installed, th10Installed) {
        mapOf(
            "th06" to th06Installed,
            "th07" to th07Installed,
            "th08" to th08Installed,
            "th09" to th09Installed,
            "th10" to th10Installed,
        )
    }
    val fontMap = remember(th06FontInstalled, th07FontInstalled, th08FontInstalled, th09FontInstalled, th10FontInstalled) {
        mapOf(
            "th06" to th06FontInstalled,
            "th07" to th07FontInstalled,
            "th08" to th08FontInstalled,
            "th09" to th09FontInstalled,
            "th10" to th10FontInstalled,
        )
    }
    val patchedMap = remember(th06Patched, th07Patched, th08Patched, th09Patched, th10Patched) {
        mapOf(
            "th06" to th06Patched,
            "th07" to th07Patched,
            "th08" to th08Patched,
            "th09" to th09Patched,
            "th10" to th10Patched,
        )
    }
    val readyCount = installedMap.values.count { it }

    val screenMode = when {
        fontSetup.visible -> ScreenMode.FontSetup
        selectedGame != null -> ScreenMode.Detail
        destination == LauncherDestination.Settings -> ScreenMode.Settings
        else -> ScreenMode.Collection
    }
    val showTopLevelNav = screenMode == ScreenMode.Collection || screenMode == ScreenMode.Settings
    val onSelectDestination: (LauncherDestination) -> Unit = { next ->
        destinationName = next.name
        selectedGame = null
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val useNavigationRail = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (useNavigationRail && showTopLevelNav) {
                LauncherNavigationRail(
                    current = destination,
                    hasErrorLog = currentReport != null,
                    onSelect = onSelectDestination,
                )
                VerticalDivider(
                    thickness = 1.dp,
                    color = LocalTouhouPalette.current.hairline,
                )
            }

            Scaffold(
                modifier = Modifier.weight(1f),
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    LauncherTopBar(
                        screenMode = screenMode,
                        selectedGame = selectedGame,
                        readyCount = readyCount,
                        totalCount = TitleCatalog.all.size,
                        onBack = { selectedGame = null },
                    )
                },
                bottomBar = {
                    if (!useNavigationRail && showTopLevelNav) {
                        LauncherBottomBar(
                            current = destination,
                            hasErrorLog = currentReport != null,
                            onSelect = onSelectDestination,
                        )
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    AnimatedContent(
                        targetState = Pair(screenMode, selectedGame),
                        transitionSpec = {
                            fadeIn(animationSpec = tween(180)) togetherWith
                                fadeOut(animationSpec = tween(140))
                        },
                        label = "launcher_screen",
                    ) { (mode, gameId) ->
                        Column(
                            modifier = Modifier
                                .widthIn(max = 960.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(
                                    horizontal = if (useNavigationRail) 24.dp else 16.dp,
                                    vertical = 12.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            when (mode) {
                                ScreenMode.FontSetup -> FontSetupScreen(
                                    setup = fontSetup,
                                    onPermission = onSetupPermission,
                                    onScanFolder = onSetupPickFolder,
                                    onPickFile = onSetupPickFile,
                                    onInstallFound = onSetupInstallFound,
                                    onSkip = onSetupSkip,
                                )
                                ScreenMode.Detail -> {
                                    val activeId = gameId ?: "th06"
                                    TitleDetailScreen(
                                        meta = TitleCatalog.of(activeId),
                                        installed = installedMap[activeId] == true,
                                        fontInstalled = fontMap[activeId] == true,
                                        patched = patchedMap[activeId] == true,
                                        leftHanded = leftHanded,
                                        isImporting = importingGame == activeId,
                                        isTranslating = translatingGame == activeId,
                                        statusOverride = if (
                                            importingGame == null &&
                                            translatingGame == null &&
                                            (messageGame == null || messageGame == activeId)
                                        ) {
                                            announcement
                                        } else {
                                            null
                                        },
                                        onImport = { onImport(activeId) },
                                        onPlay = { onPlay(activeId) },
                                        onTranslate = { onTranslate(activeId) },
                                        onInstallFont = { onInstallFont(activeId) },
                                    )
                                }
                                ScreenMode.Collection -> CollectionScreen(
                                    installedMap = installedMap,
                                    fontMap = fontMap,
                                    patchedMap = patchedMap,
                                    importingGame = importingGame,
                                    translatingGame = translatingGame,
                                    onOpenGame = { selectedGame = it },
                                    onQuickPlay = onPlay,
                                )
                                ScreenMode.Settings -> SettingsScreen(
                                    darkTheme = darkTheme,
                                    onDarkThemeChanged = onDarkThemeChanged,
                                    leftHanded = leftHanded,
                                    onLeftHandedChanged = onLeftHandedChanged,
                                    currentReport = currentReport,
                                    onCopyLog = onCopyLog,
                                    onClearLog = onClearLog,
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LauncherTopBar(
    screenMode: ScreenMode,
    selectedGame: String?,
    readyCount: Int,
    totalCount: Int,
    onBack: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    Column {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = MaterialTheme.colorScheme.surface,
            ),
            navigationIcon = {
                if (screenMode == ScreenMode.Detail) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to collection",
                        )
                    }
                }
            },
            title = {
                when (screenMode) {
                    ScreenMode.Detail -> {
                        val meta = TitleCatalog.of(selectedGame ?: "th06")
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "${meta.code} · ${meta.year}",
                                style = MaterialTheme.typography.labelMedium,
                                color = meta.accent(palette.isDark),
                            )
                            Text(
                                text = meta.subtitle,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                    }
                    ScreenMode.Settings -> {
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    ScreenMode.FontSetup -> {
                        Text(
                            text = "Game font",
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    ScreenMode.Collection -> {
                        Text(
                            text = "Touhou Launcher",
                            style = MaterialTheme.typography.headlineSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }
            },
            actions = {
                if (screenMode == ScreenMode.Collection) {
                    Row(
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "$readyCount of $totalCount titles ready to play"
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (readyCount > 0) palette.readyContent
                                    else MaterialTheme.colorScheme.outline
                                )
                        )
                        Text(
                            text = "$readyCount / $totalCount ready",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
        HorizontalDivider(thickness = 1.dp, color = palette.hairline.copy(alpha = 0.7f))
    }
}

@Composable
private fun LauncherBottomBar(
    current: LauncherDestination,
    hasErrorLog: Boolean,
    onSelect: (LauncherDestination) -> Unit,
) {
    val palette = LocalTouhouPalette.current
    Column {
        HorizontalDivider(thickness = 1.dp, color = palette.hairline)
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            LauncherDestination.entries.forEach { dest ->
                val selected = current == dest
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(dest) },
                    icon = {
                        DestinationIcon(
                            dest = dest,
                            selected = selected,
                            hasErrorLog = hasErrorLog,
                        )
                    },
                    label = {
                        Text(
                            text = dest.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}

@Composable
private fun LauncherNavigationRail(
    current: LauncherDestination,
    hasErrorLog: Boolean,
    onSelect: (LauncherDestination) -> Unit,
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxHeight(),
    ) {
        Spacer(Modifier.height(16.dp))
        LauncherDestination.entries.forEach { dest ->
            val selected = current == dest
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(dest) },
                icon = {
                    DestinationIcon(
                        dest = dest,
                        selected = selected,
                        hasErrorLog = hasErrorLog,
                    )
                },
                label = {
                    Text(
                        text = dest.label,
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: LauncherDestination,
    selected: Boolean,
    hasErrorLog: Boolean,
) {
    if (dest == LauncherDestination.Settings && hasErrorLog) {
        BadgedBox(
            badge = {
                Badge(containerColor = MaterialTheme.colorScheme.error)
            },
        ) {
            Icon(
                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                contentDescription = "Settings, error log available",
            )
        }
    } else {
        Icon(
            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
            contentDescription = null,
        )
    }
}

// ---------------------------------------------------------------------------
// Collection screen (1 featured spotlight + balanced 4-title anthology grid)
// ---------------------------------------------------------------------------

@Composable
private fun CollectionScreen(
    installedMap: Map<String, Boolean>,
    fontMap: Map<String, Boolean>,
    patchedMap: Map<String, Boolean>,
    importingGame: String?,
    translatingGame: String?,
    onOpenGame: (String) -> Unit,
    onQuickPlay: (String) -> Unit,
) {
    val readyCount = installedMap.values.count { it }
    val featured = remember(installedMap) {
        LauncherUiLogic.pickFeaturedTitle(TitleCatalog.all, installedMap)
    }
    val remaining = remember(featured) {
        TitleCatalog.all.filter { it.id != featured.id }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val expanded = maxWidth >= 600.dp
        val fourColumnGrid = maxWidth >= 820.dp

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            FeaturedTitleCard(
                meta = featured,
                installed = installedMap[featured.id] == true,
                fontInstalled = fontMap[featured.id] == true,
                patched = patchedMap[featured.id] == true,
                busy = importingGame == featured.id || translatingGame == featured.id,
                expanded = expanded,
                onOpen = { onOpenGame(featured.id) },
                onQuickPlay = { onQuickPlay(featured.id) },
            )

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Anthology",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .semantics { heading() },
                )

                if (fourColumnGrid) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        remaining.forEach { meta ->
                            Box(modifier = Modifier.weight(1f)) {
                                AnthologyPosterCard(
                                    meta = meta,
                                    installed = installedMap[meta.id] == true,
                                    fontInstalled = fontMap[meta.id] == true,
                                    patched = patchedMap[meta.id] == true,
                                    busy = importingGame == meta.id || translatingGame == meta.id,
                                    onOpen = { onOpenGame(meta.id) },
                                    onQuickPlay = { onQuickPlay(meta.id) },
                                )
                            }
                        }
                    }
                } else {
                    remaining.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            pair.forEach { meta ->
                                Box(modifier = Modifier.weight(1f)) {
                                    AnthologyPosterCard(
                                        meta = meta,
                                        installed = installedMap[meta.id] == true,
                                        fontInstalled = fontMap[meta.id] == true,
                                        patched = patchedMap[meta.id] == true,
                                        busy = importingGame == meta.id || translatingGame == meta.id,
                                        onOpen = { onOpenGame(meta.id) },
                                        onQuickPlay = { onQuickPlay(meta.id) },
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    if (readyCount == 0) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, LocalTouhouPalette.current.hairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Bring your own PC game files",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Select any title above to pick its PC install folder. Files are copied into private app storage and never bundled.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturedTitleCard(
    meta: TitleMeta,
    installed: Boolean,
    fontInstalled: Boolean,
    patched: Boolean,
    busy: Boolean,
    expanded: Boolean,
    onOpen: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val accent = meta.accent(palette.isDark)
    val shape = MaterialTheme.shapes.extraLarge
    val statusLine = LauncherUiLogic.titleStatusLine(installed, fontInstalled, patched, busy)

    Surface(
        shape = shape,
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClickLabel = "Open ${meta.code} ${meta.subtitle}") { onOpen() },
    ) {
        if (expanded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.1f)
                        .heightIn(min = 236.dp)
                        .aspectRatio(16f / 10f),
                ) {
                    Image(
                        painter = painterResource(meta.posterRes),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${meta.code} · ${meta.year}",
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                            )
                            ReadinessBadge(installed = installed, busy = busy, onDarkBackdrop = false)
                        }
                        Text(
                            text = meta.subtitle,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statusLine,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (installed && TitleCatalog.isPlayable(meta.id) && !busy) {
                            Button(
                                onClick = onQuickPlay,
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = meta.ctaContainer(palette.isDark),
                                    contentColor = meta.ctaContent(palette.isDark),
                                ),
                                modifier = Modifier
                                    .weight(1.2f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Play ${meta.code}", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = onOpen,
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, palette.hairline),
                                modifier = Modifier
                                    .weight(0.9f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("Manage", maxLines = 1)
                            }
                        } else {
                            Button(
                                onClick = onOpen,
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = meta.ctaContainer(palette.isDark),
                                    contentColor = meta.ctaContent(palette.isDark),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Import ${meta.code}", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .heightIn(min = 212.dp),
            ) {
                Image(
                    painter = painterResource(meta.posterRes),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0x380B0A0D),
                                0.45f to Color.Transparent,
                                0.72f to Color(0xBA0B0A0D),
                                1.0f to Color(0xF00B0A0D),
                            )
                        )
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = Color(0xB80E0D12),
                        ) {
                            Text(
                                text = "${meta.code} · ${meta.year}",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFF6F2EA),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        ReadinessBadge(installed = installed, busy = busy, onDarkBackdrop = true)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (installed) {
                                        "${meta.code} ${meta.subtitle}, ready to play, $statusLine"
                                    } else {
                                        "${meta.code} ${meta.subtitle}, import required"
                                    }
                                },
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = meta.subtitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = Color(0xFFFAF7F0),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = statusLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFD5CFC5),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (installed && TitleCatalog.isPlayable(meta.id) && !busy) {
                            Button(
                                onClick = onQuickPlay,
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = meta.ctaContainer(palette.isDark),
                                    contentColor = meta.ctaContent(palette.isDark),
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Play", style = MaterialTheme.typography.labelLarge)
                            }
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = Color(0x9916141B),
                                border = BorderStroke(1.dp, Color(0x3DFFFFFF)),
                                modifier = Modifier.size(44.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = Color(0xFFFAF7F0),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnthologyPosterCard(
    meta: TitleMeta,
    installed: Boolean,
    fontInstalled: Boolean,
    patched: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val shape = MaterialTheme.shapes.large
    val statusLine = LauncherUiLogic.titleStatusLine(installed, fontInstalled, patched, busy)

    Surface(
        shape = shape,
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClickLabel = "Open ${meta.code} ${meta.subtitle}") { onOpen() },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 5f),
            ) {
                Image(
                    painter = painterResource(meta.posterRes),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0x2E0B0A0D),
                                0.48f to Color.Transparent,
                                0.76f to Color(0xB80B0A0D),
                                1.0f to Color(0xF00B0A0D),
                            )
                        )
                )

                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = Color(0xB80E0D12),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = "${meta.code} · ${meta.year}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFF6F2EA),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = meta.subtitle,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Serif,
                            lineHeight = 20.sp,
                        ),
                        color = Color(0xFFFAF7F0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {
                            contentDescription = if (installed) {
                                "${meta.code} ready, $statusLine"
                            } else {
                                "${meta.code} import needed"
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    busy -> MaterialTheme.colorScheme.onSurfaceVariant
                                    installed -> palette.readyContent
                                    else -> palette.pendingContent
                                }
                            )
                    )
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (installed && TitleCatalog.isPlayable(meta.id) && !busy) {
                    FilledIconButton(
                        onClick = onQuickPlay,
                        shape = MaterialTheme.shapes.small,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = meta.ctaContainer(palette.isDark),
                            contentColor = meta.ctaContent(palette.isDark),
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play ${meta.code}",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessBadge(
    installed: Boolean,
    busy: Boolean,
    onDarkBackdrop: Boolean,
) {
    val palette = LocalTouhouPalette.current
    val container = when {
        busy -> Color(0xCC201E26)
        installed -> if (onDarkBackdrop) Color(0xD9142E22) else palette.readyContainer
        else -> if (onDarkBackdrop) Color(0xD9332515) else palette.pendingContainer
    }
    val content = when {
        busy -> Color(0xFFE6E1D9)
        installed -> if (onDarkBackdrop) Color(0xFF9CE8BE) else palette.readyContent
        else -> if (onDarkBackdrop) Color(0xFFF4CE96) else palette.pendingContent
    }
    val text = when {
        busy -> "Working..."
        installed -> "Ready"
        else -> "Import needed"
    }
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(content)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = content,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Title detail screen
// ---------------------------------------------------------------------------

@Composable
private fun TitleDetailScreen(
    meta: TitleMeta,
    installed: Boolean,
    fontInstalled: Boolean,
    patched: Boolean,
    leftHanded: Boolean,
    isImporting: Boolean,
    isTranslating: Boolean,
    statusOverride: String?,
    onImport: () -> Unit,
    onPlay: () -> Unit,
    onTranslate: () -> Unit,
    onInstallFont: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val accent = meta.accent(palette.isDark)
    val busy = isImporting || isTranslating

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp),
        ) {
            Image(
                painter = painterResource(meta.posterRes),
                contentDescription = "${meta.code} ${meta.subtitle} artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x360B0A0D),
                            0.44f to Color.Transparent,
                            0.74f to Color(0xCC0B0A0D),
                            1.0f to Color(0xF50B0A0D),
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
            ) {
                ReadinessBadge(installed = installed, busy = busy, onDarkBackdrop = true)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "${meta.code} · ${meta.year}",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                )
                Text(
                    text = meta.subtitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color(0xFFFAF7F0),
                )
            }
        }
    }

    // Primary and optional secondary action
    if (installed && TitleCatalog.isPlayable(meta.id)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onPlay,
                enabled = !busy,
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = meta.ctaContainer(palette.isDark),
                    contentColor = meta.ctaContent(palette.isDark),
                ),
                modifier = Modifier
                    .weight(1.35f)
                    .heightIn(min = 52.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Play ${meta.code}", style = MaterialTheme.typography.labelLarge)
            }
            FilledTonalButton(
                onClick = onImport,
                enabled = !busy,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Re-import", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    } else {
        Button(
            onClick = onImport,
            enabled = !busy,
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(
                containerColor = meta.ctaContainer(palette.isDark),
                contentColor = meta.ctaContent(palette.isDark),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("Select ${meta.code} game folder", style = MaterialTheme.typography.labelLarge)
        }
    }

    if (isImporting || isTranslating) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isImporting) "Importing ${meta.code} files..." else "Installing English patch...",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = if (isImporting) {
                            "Copying and validating archives into private storage. Keep the app open."
                        } else {
                            "Downloading English patch files from Touhou Patch Center (srv.thpatch.net)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    } else if (statusOverride != null && statusOverride.isNotBlank()) {
        NoticeCard(
            message = statusOverride,
            isError = LauncherUiLogic.looksLikeErrorNotice(statusOverride),
        )
    }

    // Grouped setup & options list
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Title setup",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .semantics { heading() },
        )
        Surface(
            shape = MaterialTheme.shapes.large,
            color = palette.cardElevated,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                DetailRow(
                    icon = if (installed) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                    iconTint = if (installed) palette.readyContent else palette.pendingContent,
                    title = "Game data",
                    subtitle = if (installed) {
                        "Verified in private app storage. Background music plays when present."
                    } else {
                        "Required. Pick your PC ${meta.code} folder (music is optional)."
                    },
                )

                if (installed) {
                    HorizontalDivider(
                        color = palette.hairline,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    DetailRow(
                        icon = Icons.Rounded.FontDownload,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        title = "Game font",
                        subtitle = if (fontInstalled) {
                            "Custom font installed for ${meta.code}. Switch back or replace anytime."
                        } else {
                            "Using bundled M+ 1p Japanese font. MS Gothic is optional."
                        },
                        actionLabel = if (fontInstalled) "Change" else "Add MS Gothic",
                        actionEnabled = !busy,
                        onAction = onInstallFont,
                    )
                }

                if (installed && PatchInstallPlan.supportedFor(meta.id)) {
                    HorizontalDivider(
                        color = palette.hairline,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    DetailRow(
                        icon = Icons.Rounded.Translate,
                        iconTint = if (patched) palette.readyContent else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = "English patch (thpatch)",
                        subtitle = if (patched) {
                            "Installed from Touhou Patch Center (srv.thpatch.net)."
                        } else {
                            "Optional community translation from Touhou Patch Center (srv.thpatch.net)."
                        },
                        actionLabel = when {
                            isTranslating -> "Installing..."
                            patched -> "Update"
                            else -> "Install"
                        },
                        actionEnabled = !busy,
                        onAction = onTranslate,
                    )
                }

                HorizontalDivider(
                    color = palette.hairline,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                DetailRow(
                    icon = Icons.Rounded.SportsEsports,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    title = "Touch controls",
                    subtitle = (if (leftHanded) "Left-handed cluster" else "Right-handed cluster") +
                        ". Drag anywhere to steer; swipe 4 ways in menus and keyboards.",
                )
            }
        }
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(
                onClick = onAction,
                enabled = actionEnabled,
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings screen
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    leftHanded: Boolean,
    onLeftHandedChanged: (Boolean) -> Unit,
    currentReport: String?,
    onCopyLog: () -> Unit,
    onClearLog: () -> Unit,
) {
    val palette = LocalTouhouPalette.current

    if (currentReport != null) {
        SettingsErrorLogsSection(
            report = currentReport,
            onCopyLog = onCopyLog,
            onClearLog = onClearLog,
        )
    }

    SettingsSectionCard(title = "Appearance") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = "Theme", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (darkTheme) {
                        "Sumi Obsidian dark surface"
                    } else {
                        "Washi Paper light surface"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                    modifier = Modifier.heightIn(min = 48.dp),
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
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Light")
                }
            }
        }
    }

    SettingsSectionCard(title = "On-screen controls") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ControlsLayoutPreview(leftHanded = leftHanded)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text = "Button cluster side", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Places Shoot, Focus, Bomb, Auto, and Pause on your preferred thumb side.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = leftHanded,
                        onClick = { onLeftHandedChanged(true) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Left side")
                    }
                    SegmentedButton(
                        selected = !leftHanded,
                        onClick = { onLeftHandedChanged(false) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Right side")
                    }
                }
            }
        }

        HorizontalDivider(
            color = palette.hairline,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Menu and keyboard swiping",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Tap II to open pause. Swipe up, down, left, or right anywhere off the buttons to move through pause menus and leaderboard name-entry keyboards, then tap Shoot to confirm.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (currentReport == null) {
        SettingsErrorLogsSection(
            report = null,
            onCopyLog = onCopyLog,
            onClearLog = onClearLog,
        )
    }

    SettingsSectionCard(title = "Storage and ownership") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp),
            )
            Text(
                text = "Game data is imported from folders you choose and stored privately on this device. No copyrighted game archives, audio, or proprietary fonts are bundled with this app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .semantics { heading() },
        )
        Surface(
            shape = MaterialTheme.shapes.large,
            color = palette.cardElevated,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun ControlsLayoutPreview(leftHanded: Boolean) {
    val palette = LocalTouhouPalette.current
    val boardBg = Color(0xFF121116)
    val clusterSide = if (leftHanded) Alignment.BottomStart else Alignment.BottomEnd
    val pauseSide = if (leftHanded) Alignment.TopStart else Alignment.TopEnd
    val stickSide = if (leftHanded) Alignment.CenterEnd else Alignment.CenterStart

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(144.dp)
            .clip(MaterialTheme.shapes.small)
            .background(boardBg)
            .border(1.dp, palette.hairline, MaterialTheme.shapes.small)
            .padding(12.dp)
            .semantics {
                contentDescription = if (leftHanded) {
                    "Preview: buttons and pause on the left, 4-way steering and swipe area on the right"
                } else {
                    "Preview: buttons and pause on the right, 4-way steering and swipe area on the left"
                }
            },
    ) {
        // Pause keycap
        Box(
            modifier = Modifier
                .align(pauseSide)
                .size(26.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x28FFFFFF))
                .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("II", style = MaterialTheme.typography.labelSmall, color = Color(0xFFF4EFE6))
        }

        // Floating stick / 4-way menu & keyboard swipe indicator
        Column(
            modifier = Modifier
                .align(stickSide)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, Color(0x55FFFFFF), CircleShape)
                    .background(Color(0x14FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(palette.brandAccent)
                )
            }
            Text(
                text = "Steer / 4-way swipe",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFC8C2B8),
            )
        }

        // Action cluster matching TouchBoardView circular geometry
        Column(
            modifier = Modifier.align(clusterSide),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = if (leftHanded) Alignment.Start else Alignment.End,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leftHanded) {
                    PreviewButtonCircle("Shoot", large = true)
                    PreviewButtonCircle("Focus", large = false)
                } else {
                    PreviewButtonCircle("Focus", large = false)
                    PreviewButtonCircle("Shoot", large = true)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leftHanded) {
                    PreviewButtonCircle("Auto", large = false)
                    PreviewButtonCircle("Bomb", large = true)
                } else {
                    PreviewButtonCircle("Bomb", large = true)
                    PreviewButtonCircle("Auto", large = false)
                }
            }
        }
    }
}

@Composable
private fun PreviewButtonCircle(label: String, large: Boolean) {
    val diameter = if (large) 44.dp else 38.dp
    Box(
        modifier = Modifier
            .size(diameter)
            .clip(CircleShape)
            .background(Color(0x28FFFFFF))
            .border(1.dp, Color(0x66FFFFFF), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
            color = Color(0xFFF4EFE6),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

// ---------------------------------------------------------------------------
// Font setup screen (optional / fallback)
// ---------------------------------------------------------------------------

@Composable
private fun FontSetupScreen(
    setup: FontSetupUi,
    onPermission: () -> Unit,
    onScanFolder: () -> Unit,
    onPickFile: () -> Unit,
    onInstallFound: (Uri) -> Unit,
    onSkip: () -> Unit,
) {
    val palette = LocalTouhouPalette.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Original Japanese font (optional)",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "Games already draw text using the bundled M+ 1p font and run without this step. Adding ${FontStore.FILE_NAME} (Windows MS Gothic) restores the original PC typeface.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Surface(
            shape = MaterialTheme.shapes.large,
            color = palette.cardElevated,
            border = BorderStroke(1.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Device check", style = MaterialTheme.typography.titleSmall)
                }
                if (setup.scanning) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Searching...", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(
                        text = when (setup.message) {
                            FontSetupState.ScanMessage.NOT_LOOKED -> "Not searched yet."
                            FontSetupState.ScanMessage.FOUND_ON_DEVICE ->
                                "Found a copy on this device. Tap below to install it."
                            FontSetupState.ScanMessage.NOT_FOUND ->
                                "No copy found in readable storage. Search a specific folder or pick ${FontStore.FILE_NAME} directly."
                            FontSetupState.ScanMessage.NOT_FOUND_LOOKED_PARTIALLY ->
                                "Storage access is restricted, so this search was partial. Choose a folder below to search without extra permission."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }

        if (setup.error != null) {
            NoticeCard(message = setup.error, isError = true)
        }

        if (setup.foundUri != null && !setup.scanning) {
            Button(
                onClick = { onInstallFound(setup.foundUri) },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Install the copy found on this device")
            }
        }

        FilledTonalButton(
            onClick = onScanFolder,
            enabled = !setup.scanning,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Search a folder")
        }

        if (setup.showPermission) {
            OutlinedButton(
                onClick = onPermission,
                enabled = !setup.scanning,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Allow file access, then search this device")
            }
        }

        Button(
            onClick = onPickFile,
            enabled = !setup.scanning,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(setup.installLabel)
        }

        TextButton(
            onClick = onSkip,
            enabled = !setup.scanning,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Continue without it")
        }
    }
}

// ---------------------------------------------------------------------------
// Settings error logs section & shared status notices
// ---------------------------------------------------------------------------

@Composable
private fun SettingsErrorLogsSection(
    report: String?,
    onCopyLog: () -> Unit,
    onClearLog: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    SettingsSectionCard(title = "Error logs") {
        if (report == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = palette.readyContent,
                    modifier = Modifier.size(22.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "No error logs recorded",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Launch errors, native crash notes, and patch failures appear here so you can inspect or copy them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            val summary = remember(report) { LaunchReport.summary(report) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 84.dp, max = 260.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = report,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 18.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        CopyLogButton(visible = true, onCopy = onCopyLog)
                    }
                    TextButton(
                        onClick = onClearLog,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Clear")
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(
    message: String,
    isError: Boolean,
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = container,
        border = if (isError) null else BorderStroke(1.dp, LocalTouhouPalette.current.hairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = content,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private const val COPIED_LABEL_MILLIS = 2_000L

@Composable
private fun CopyLogButton(visible: Boolean, onCopy: () -> Unit) {
    if (!visible) return
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (!copied) return@LaunchedEffect
        suspendCancellableCoroutine<Unit> { resume ->
            Handler(Looper.getMainLooper())
                .postDelayed({ if (resume.isActive) resume.resume(Unit) }, COPIED_LABEL_MILLIS)
        }
        copied = false
    }
    OutlinedButton(
        onClick = {
            onCopy()
            copied = true
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (copied) "Error log copied" else "Copy error log",
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
