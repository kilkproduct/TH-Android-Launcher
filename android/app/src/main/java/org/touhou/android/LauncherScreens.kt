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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.semantics.Role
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

    Scaffold(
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
            if (screenMode == ScreenMode.Collection || screenMode == ScreenMode.Settings) {
                LauncherBottomBar(
                    current = destination,
                    hasErrorLog = currentReport != null,
                    onSelect = { next ->
                        destinationName = next.name
                        selectedGame = null
                    },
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
                    fadeIn(animationSpec = tween(200)) togetherWith fadeOut(animationSpec = tween(160))
                },
                label = "launcher_screen",
            ) { (mode, gameId) ->
                Column(
                    modifier = Modifier
                        .widthIn(max = 880.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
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
                    Spacer(Modifier.height(8.dp))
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
                    Column {
                        Text(
                            text = "${meta.code} · ${meta.year}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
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
                        text = "Game Font",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                ScreenMode.Collection -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Subtle vermilion shrine-seal accent bar
                        Box(
                            modifier = Modifier
                                .size(width = 4.dp, height = 22.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(palette.brandAccent)
                        )
                        Text(
                            text = "Touhou Launcher",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }
            }
        },
        actions = {
            if (screenMode == ScreenMode.Collection) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (readyCount > 0) palette.readyContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(end = 12.dp),
                ) {
                    Text(
                        text = "$readyCount/$totalCount ready",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (readyCount > 0) palette.readyContent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        },
    )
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
                        if (dest == LauncherDestination.Settings && hasErrorLog) {
                            BadgedBox(
                                badge = {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.error,
                                    )
                                }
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

// ---------------------------------------------------------------------------
// Collection screen (adaptive: showcase stack on phones, gallery on tablets)
// ---------------------------------------------------------------------------

@Composable
private fun CollectionScreen(
    installedMap: Map<String, Boolean>,
    importingGame: String?,
    translatingGame: String?,
    onOpenGame: (String) -> Unit,
    onQuickPlay: (String) -> Unit,
) {
    val readyCount = installedMap.values.count { it }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val wideLayout = maxWidth >= 600.dp
        if (wideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TitleCatalog.all.forEach { meta ->
                    val installed = installedMap[meta.id] == true
                    val busy = importingGame == meta.id || translatingGame == meta.id
                    Box(modifier = Modifier.weight(1f)) {
                        GalleryPosterCard(
                            meta = meta,
                            installed = installed,
                            busy = busy,
                            onOpen = { onOpenGame(meta.id) },
                            onQuickPlay = { onQuickPlay(meta.id) },
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TitleCatalog.all.forEach { meta ->
                    val installed = installedMap[meta.id] == true
                    val busy = importingGame == meta.id || translatingGame == meta.id
                    ShowcaseTitleCard(
                        meta = meta,
                        installed = installed,
                        busy = busy,
                        onOpen = { onOpenGame(meta.id) },
                        onQuickPlay = { onQuickPlay(meta.id) },
                    )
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
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Bring your own PC game files",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Tap any title above to pick your PC install folder. Files are copied into private app storage and never bundled.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShowcaseTitleCard(
    meta: TitleMeta,
    installed: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val accent = meta.accent(palette.isDark)
    val cardShape = MaterialTheme.shapes.large

    Card(
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (installed) accent.copy(alpha = 0.45f) else palette.hairline,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(onClickLabel = "Open ${meta.code} ${meta.subtitle}") { onOpen() },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 186.dp),
        ) {
            Image(
                painter = painterResource(meta.posterRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            // Rich directional scrim keeping poster artwork vivid while guaranteeing AAA contrast on text
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x6608090F),
                            0.42f to Color(0x5508090F),
                            0.74f to Color(0xCC090B12),
                            1.0f to Color(0xF2090B12),
                        )
                    )
            )
            // Subtle signature left accent bar
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(vertical = 18.dp)
                    .width(3.dp)
                    .height(48.dp)
                    .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                    .background(accent)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 186.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xB80A0C14),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
                    ) {
                        Text(
                            text = "${meta.code} · ${meta.year}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color(0xFFF8F6F2),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    ReadinessPill(installed = installed, busy = busy, onDarkBackdrop = true)
                }

                Spacer(Modifier.height(32.dp))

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
                                    "${meta.code} ${meta.subtitle}, ready to play"
                                } else {
                                    "${meta.code} ${meta.subtitle}, game data not imported"
                                }
                            },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = meta.subtitle,
                            style = MaterialTheme.typography.titleLarge,
                            color = Color(0xFFFDFBF7),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (installed) "Tap card for font, patch & folder" else "Tap to import game folder",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD2D5E2),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (installed && TitleCatalog.isPlayable(meta.id) && !busy) {
                        Button(
                            onClick = onQuickPlay,
                            shape = RoundedCornerShape(999.dp),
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
                            Text(
                                text = "Play",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x99121521),
                            border = BorderStroke(1.dp, Color(0x4DFFFFFF)),
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Color(0xFFF8F6F2),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryPosterCard(
    meta: TitleMeta,
    installed: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val palette = LocalTouhouPalette.current
    val accent = meta.accent(palette.isDark)
    val cardShape = MaterialTheme.shapes.large

    Card(
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (installed) accent.copy(alpha = 0.5f) else palette.hairline,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(onClickLabel = "Open ${meta.code} ${meta.subtitle}") { onOpen() },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f),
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
                                0.0f to Color(0x5508090F),
                                0.45f to Color.Transparent,
                                0.72f to Color(0xBF090B12),
                                1.0f to Color(0xF5090B12),
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xB80A0C14),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
                    ) {
                        Text(
                            text = meta.code,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color(0xFFF8F6F2),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                    ReadinessPill(installed = installed, busy = busy, onDarkBackdrop = true)
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = meta.year,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = accent,
                    )
                    Text(
                        text = meta.subtitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                        color = Color(0xFFFDFBF7),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (installed && TitleCatalog.isPlayable(meta.id) && !busy) {
                Box(modifier = Modifier.padding(10.dp)) {
                    Button(
                        onClick = onQuickPlay,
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
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Play ${meta.code}", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessPill(
    installed: Boolean,
    busy: Boolean,
    onDarkBackdrop: Boolean,
) {
    val palette = LocalTouhouPalette.current
    val container = when {
        busy -> Color(0xCC1E2438)
        installed -> if (onDarkBackdrop) Color(0xD9103322) else palette.readyContainer
        else -> if (onDarkBackdrop) Color(0xD93A2611) else palette.pendingContainer
    }
    val content = when {
        busy -> Color(0xFFE3E7F5)
        installed -> if (onDarkBackdrop) Color(0xFFA7F3C8) else palette.readyContent
        else -> if (onDarkBackdrop) Color(0xFFFFDDA8) else palette.pendingContent
    }
    val text = when {
        busy -> "Working…"
        installed -> "Ready"
        else -> "Import needed"
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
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

    // Hero poster header
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp),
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
                            0.0f to Color(0x4D08090F),
                            0.40f to Color(0x3308090F),
                            0.72f to Color(0xCC090B12),
                            1.0f to Color(0xF7090B12),
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
            ) {
                ReadinessPill(installed = installed, busy = busy, onDarkBackdrop = true)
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
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = accent,
                )
                Text(
                    text = meta.subtitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color(0xFFFDFBF7),
                )
            }
        }
    }

    // Primary action buttons
    if (installed && TitleCatalog.isPlayable(meta.id)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onPlay,
                enabled = !busy,
                shape = MaterialTheme.shapes.medium,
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
                shape = MaterialTheme.shapes.medium,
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
            shape = MaterialTheme.shapes.medium,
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

    // Live operation progress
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
                        text = if (isImporting) "Importing ${meta.code} files…" else "Installing English translation…",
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
            isError = false,
        )
    }

    // Truthful readiness & extras card
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = palette.cardElevated),
        border = BorderStroke(1.dp, palette.hairline),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Title status & options",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                    .semantics { heading() },
            )

            DetailRow(
                icon = if (installed) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                iconTint = if (installed) palette.readyContent else palette.pendingContent,
                iconBg = if (installed) palette.readyContainer else palette.pendingContainer,
                title = "Game data",
                subtitle = if (installed) {
                    "Verified and stored in private app storage. Music is used if present."
                } else {
                    "Required. Pick your PC ${meta.code} folder — music is optional."
                },
            )

            if (installed) {
                HorizontalDivider(
                    color = palette.hairline,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                DetailRow(
                    icon = Icons.Rounded.FontDownload,
                    iconTint = MaterialTheme.colorScheme.primary,
                    iconBg = MaterialTheme.colorScheme.primaryContainer,
                    title = "Game font",
                    subtitle = if (fontInstalled) {
                        "Font file installed in ${meta.code}. You can switch to MS Gothic anytime."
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
                    iconTint = if (patched) palette.readyContent else MaterialTheme.colorScheme.primary,
                    iconBg = if (patched) palette.readyContainer else MaterialTheme.colorScheme.primaryContainer,
                    title = "English patch (thpatch)",
                    subtitle = if (patched) {
                        "English patch installed from Touhou Patch Center (srv.thpatch.net)."
                    } else {
                        "Optional community English patch from Touhou Patch Center (srv.thpatch.net)."
                    },
                    actionLabel = when {
                        isTranslating -> "Installing…"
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
                iconBg = MaterialTheme.colorScheme.surfaceContainerHigh,
                title = "Touch controls",
                subtitle = (if (leftHanded) "Left-handed cluster" else "Right-handed cluster") +
                    " · Drag anywhere to steer · Drag up/down in pause menu to scroll.",
            )
        }
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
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
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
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

    // Show active error logs right at the top of Settings so players don't have to hunt for them.
    if (currentReport != null) {
        SettingsErrorLogsSection(
            report = currentReport,
            onCopyLog = onCopyLog,
            onClearLog = onClearLog,
        )
    }

    // Appearance section
    SettingsSectionCard(title = "Appearance") {
        SettingsSwitchRow(
            icon = Icons.Rounded.DarkMode,
            title = "Dark appearance",
            subtitle = if (darkTheme) {
                "Lacquered Obsidian theme active."
            } else {
                "Warm Washi Paper light theme active."
            },
            checked = darkTheme,
            onCheckedChange = onDarkThemeChanged,
        )
    }

    // Touch controls section with live handedness diagram
    SettingsSectionCard(title = "On-screen controls") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ControlsLayoutPreview(leftHanded = leftHanded)
        }
        HorizontalDivider(
            color = palette.hairline,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        SettingsSwitchRow(
            icon = Icons.Rounded.TouchApp,
            title = "Left-handed controls",
            subtitle = "Places Shoot, Focus, Bomb, Auto, and Pause on the left. Drag anywhere else to steer.",
            checked = leftHanded,
            onCheckedChange = onLeftHandedChanged,
        )
        HorizontalDivider(
            color = palette.hairline,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Pause menu navigation",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Tap II to open the game's pause menu. Drag up or down anywhere off the buttons to scroll through options, then tap Shoot to confirm.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    // Empty-state error logs section at the bottom when no errors have occurred.
    if (currentReport == null) {
        SettingsErrorLogsSection(
            report = null,
            onCopyLog = onCopyLog,
            onClearLog = onClearLog,
        )
    }

    // Storage & privacy note
    SettingsSectionCard(title = "Storage & ownership") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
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
                .padding(horizontal = 4.dp)
                .semantics { heading() },
        )
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = palette.cardElevated),
            border = BorderStroke(1.dp, palette.hairline),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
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
        Switch(
            checked = checked,
            onCheckedChange = null, // handled by the full-row toggleable for a generous touch target
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            ),
        )
    }
}

@Composable
private fun ControlsLayoutPreview(leftHanded: Boolean) {
    val palette = LocalTouhouPalette.current
    val boardBg = if (palette.isDark) Color(0xFF0C0E16) else Color(0xFF1A1E2B)
    val clusterSide = if (leftHanded) Alignment.BottomStart else Alignment.BottomEnd
    val pauseSide = if (leftHanded) Alignment.TopStart else Alignment.TopEnd
    val stickSide = if (leftHanded) Alignment.CenterEnd else Alignment.CenterStart

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(124.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(boardBg)
            .border(1.dp, palette.hairline, MaterialTheme.shapes.medium)
            .padding(10.dp)
            .semantics {
                contentDescription = if (leftHanded) {
                    "Preview: buttons and pause on the left, steering area on the right"
                } else {
                    "Preview: buttons and pause on the right, steering area on the left"
                }
            },
    ) {
        // Pause badge
        Box(
            modifier = Modifier
                .align(pauseSide)
                .size(24.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x33FFFFFF))
                .border(1.dp, Color(0x88FFFFFF), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("II", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }

        // Steering area indicator
        Column(
            modifier = Modifier
                .align(stickSide)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, Color(0x55FFFFFF), CircleShape)
                    .background(Color(0x18FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(palette.brandAccent.copy(alpha = 0.85f))
                )
            }
            Text(
                text = "Steer / Scroll",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFC5C9D8),
            )
        }

        // Action cluster matching TouchBoard geometry
        Column(
            modifier = Modifier.align(clusterSide),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            horizontalAlignment = if (leftHanded) Alignment.Start else Alignment.End,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (leftHanded) {
                    PreviewButtonChip("Shoot", wide = true)
                    PreviewButtonChip("Focus", wide = false)
                } else {
                    PreviewButtonChip("Focus", wide = false)
                    PreviewButtonChip("Shoot", wide = true)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (leftHanded) {
                    PreviewButtonChip("Auto", wide = false)
                    PreviewButtonChip("Bomb", wide = true)
                } else {
                    PreviewButtonChip("Bomb", wide = true)
                    PreviewButtonChip("Auto", wide = false)
                }
            }
        }
    }
}

@Composable
private fun PreviewButtonChip(label: String, wide: Boolean) {
    Box(
        modifier = Modifier
            .height(26.dp)
            .width(if (wide) 52.dp else 44.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x2EFFFFFF))
            .border(1.dp, Color(0x70FFFFFF), RoundedCornerShape(999.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = Color(0xFFF5F6FA),
            maxLines = 1,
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

        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = palette.cardElevated),
            border = BorderStroke(1.dp, palette.hairline),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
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
                        tint = MaterialTheme.colorScheme.primary,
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
                        Text("Searching…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(
                        text = when (setup.message) {
                            FontSetupState.ScanMessage.NOT_LOOKED -> "Not searched yet."
                            FontSetupState.ScanMessage.FOUND_ON_DEVICE ->
                                "Found a copy on this device. Tap below to install it."
                            FontSetupState.ScanMessage.NOT_FOUND ->
                                "No copy found in readable storage. You can search a specific folder or pick ${FontStore.FILE_NAME} directly."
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
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = setup.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .padding(14.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        if (setup.foundUri != null && !setup.scanning) {
            Button(
                onClick = { onInstallFound(setup.foundUri) },
                shape = MaterialTheme.shapes.medium,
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
            shape = MaterialTheme.shapes.medium,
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
                shape = MaterialTheme.shapes.medium,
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
            shape = MaterialTheme.shapes.medium,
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
// Settings error logs section & shared status cards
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
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = palette.readyContent,
                        modifier = Modifier.size(20.dp),
                    )
                }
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
