package org.touhou.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Kotlin/Compose owns launcher and Android coordination; the native engine
 * owns game execution. The launcher UI follows a restrained monochrome
 * (Vercel-inspired) palette: black surfaces, hairline borders, one accent.
 */
class MainActivity : ComponentActivity() {
    private var pendingGame: String? = null
    private var importingGame: String? = null
    private lateinit var folderPicker: ActivityResultLauncher<Uri?>

    private var th06Installed by mutableStateOf(false)
    private var th07Installed by mutableStateOf(false)
    private var announcement by mutableStateOf(STARTER_ANNOUNCEMENT)
    private var darkTheme by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingGame = savedInstanceState?.getString(STATE_PENDING_GAME)
        importingGame = activeImport
        folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) importSelectedTree(uri) else pendingGame = null
        }
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        darkTheme = preferences.getBoolean(DARK_THEME, true)
        listener = WeakReference(this)
        refreshGameStates()
        setContent {
            TouhouTheme(darkTheme = darkTheme) {
                TouhouApp(
                    th06Installed = th06Installed,
                    th07Installed = th07Installed,
                    importingGame = importingGame,
                    announcement = announcement,
                    darkTheme = darkTheme,
                    onDarkThemeChanged = { enabled ->
                        darkTheme = enabled
                        preferences.edit().putBoolean(DARK_THEME, enabled).apply()
                    },
                    onImport = ::requestImport,
                    onPlay = ::launchGame
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        listener = WeakReference(this)
        if (activeImport == null) importingGame = null
        refreshGameStates()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PENDING_GAME, pendingGame)
        super.onSaveInstanceState(outState)
    }

    private fun launchGame(gameId: String) {
        val target = if (gameId == "th06") Th06GameActivity::class.java else Th07GameActivity::class.java
        startActivity(Intent(this, target))
    }

    private fun requestImport(gameId: String) {
        if (importingGame != null) return
        pendingGame = gameId
        folderPicker.launch(null)
    }

    private fun importSelectedTree(uri: Uri) {
        // A configuration change re-registers the picker; if the previous
        // activity already started an import, this new instance must not start
        // a second concurrent copy over the same private directory.
        if (activeImport != null) {
            pendingGame = null
            importingGame = activeImport
            return
        }
        val game = pendingGame ?: return
        pendingGame = null
        importingGame = game
        announcement = "Copying and validating the selected $game folder in private staging storage…"
        // The worker is shared across configuration changes so a rotation does
        // not abort an import halfway through.
        importJob = worker.submit {
            activeImport = game
            try {
                val result = if (game == "th07") {
                    val imported = Th07Importer(contentResolver, filesDir).importTree(uri)
                    imported.filesCopied to imported.bytesCopied
                } else {
                    val imported = Th06Importer(contentResolver, filesDir).importTree(uri)
                    imported.filesCopied to imported.bytesCopied
                }
                publish {
                    announcement = if (game == "th07") {
                        "Imported TH07: ${result.first} files (${result.second} bytes). Device launch, gameplay, and audio are not verified."
                    } else {
                        "Imported TH06: ${result.first} files (${result.second} bytes). Validation passed. Open TH06 and press Play — device verification is still pending."
                    }
                    refreshGameStates()
                }
            } catch (failure: Exception) {
                publish {
                    announcement = "$game import failed; the previous installation was preserved. ${failure.message ?: failure.javaClass.simpleName}"
                    refreshGameStates()
                }
            } finally {
                importJob = null
                publish {
                    importingGame = null
                    refreshGameStates()
                }
                // Cleared even when no activity is listening; otherwise a later
                // instance would block every import on a finished job.
                activeImport = null
            }
        }
    }

    private fun publish(update: MainActivity.() -> Unit) {
        val target = listener?.get() ?: return
        target.runOnUiThread { target.update() }
    }

    private fun refreshGameStates() {
        val registry = GameRegistry(this)
        th06Installed = registry.isImported("th06")
        th07Installed = registry.isImported("th07")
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
        private const val STATE_PENDING_GAME = "pending_game"
        private const val STARTER_ANNOUNCEMENT =
            "Choose a game, then import files you own. No game data is bundled."

        private val worker: ExecutorService = Executors.newSingleThreadExecutor()
        private var importJob: Future<*>? = null

        @Volatile
        private var activeImport: String? = null
        /** Weak reference to the visible activity so background results never leak or target a dead instance. */
        private var listener: WeakReference<MainActivity>? = null
    }
}

// ---------------------------------------------------------------------------
// Theme: monochrome first, one blue accent. Dark is the default appearance.
// ---------------------------------------------------------------------------

private val ComponentShape = RoundedCornerShape(4.dp)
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
    Home("Touhou Native"), Library("Game library"), Settings("Settings");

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
    val light = lightColorScheme(
        primary = Color(0xFF0A0A0A),
        onPrimary = Color(0xFFFFFFFF),
        secondary = Color(0xFF0070F3),
        onSecondary = Color(0xFFFFFFFF),
        background = Color(0xFFFAFAFA),
        onBackground = Color(0xFF0A0A0A),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF0A0A0A),
        surfaceVariant = Color(0xFFF2F2F2),
        onSurfaceVariant = Color(0xFF666666),
        outline = Color(0xFFE5E5E5),
        outlineVariant = Color(0xFFEEEEEE),
        error = Color(0xFFDC2626)
    )
    val dark = darkColorScheme(
        primary = Color(0xFFF2F2F2),
        onPrimary = Color(0xFF0A0A0A),
        secondary = Color(0xFF52A8FF),
        onSecondary = Color(0xFF0A0A0A),
        background = Color(0xFF000000),
        onBackground = Color(0xFFEDEDED),
        surface = Color(0xFF0A0A0A),
        onSurface = Color(0xFFEDEDED),
        surfaceVariant = Color(0xFF111111),
        onSurfaceVariant = Color(0xFFA1A1A1),
        outline = Color(0xFF2E2E2E),
        outlineVariant = Color(0xFF1F1F1F),
        error = Color(0xFFF87171)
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
    importingGame: String?,
    announcement: String,
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    onImport: (String) -> Unit,
    onPlay: (String) -> Unit
) {
    var destinationName by rememberSaveable { mutableStateOf(Destination.Home.name) }
    var selectedGame by rememberSaveable { mutableStateOf<String?>(null) }
    val destination = Destination.valueOf(destinationName)
    BackHandler(enabled = selectedGame != null) { selectedGame = null }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            selectedGame?.let(::gameTitle) ?: destination.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium
                        )
                    },
                    navigationIcon = {
                        if (selectedGame != null) {
                            IconButton(onClick = { selectedGame = null }) {
                                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back to game library")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Destination.entries.forEach { item ->
                            val selected = destination == item && selectedGame == null
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .background(
                                        color = if (selected) MaterialTheme.colorScheme.surfaceVariant
                                        else MaterialTheme.colorScheme.background,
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
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Surface(Modifier.fillMaxSize().padding(padding), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (selectedGame != null) {
                        GameDetail(
                            gameId = selectedGame!!,
                            installed = if (selectedGame == "th06") th06Installed else th07Installed,
                            isImporting = importingGame == selectedGame,
                            announcement = announcement,
                            onImport = onImport,
                            onPlay = onPlay
                        )
                    } else when (destination) {
                        Destination.Home -> HomeScreen(
                            th06Installed, th07Installed, importingGame, announcement,
                            onOpenGame = { selectedGame = it }
                        )
                        Destination.Library -> LibraryScreen(
                            th06Installed, th07Installed, importingGame, announcement,
                            onOpenGame = { selectedGame = it }
                        )
                        Destination.Settings -> SettingsScreen(darkTheme, onDarkThemeChanged)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Screens
// ---------------------------------------------------------------------------

@Composable
private fun HomeScreen(
    th06Installed: Boolean,
    th07Installed: Boolean,
    importingGame: String?,
    announcement: String,
    onOpenGame: (String) -> Unit
) {
    SectionHeader("Your games", "Import data you own, then play. Game data is never bundled.")
    StatusCard(announcement, importingGame != null)
    TitleGrid(th06Installed, th07Installed, importingGame, onOpenGame)
}

@Composable
private fun LibraryScreen(
    th06Installed: Boolean,
    th07Installed: Boolean,
    importingGame: String?,
    announcement: String,
    onOpenGame: (String) -> Unit
) {
    SectionHeader("Game library", "Installed data and available engine capabilities.")
    StatusCard(announcement, importingGame != null)
    TitleGrid(th06Installed, th07Installed, importingGame, onOpenGame)
    Text(
        "Other titles remain research entries; unintegrated games are not shown as playable.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Two title cards per row, each led by its cover artwork. */
@Composable
private fun TitleGrid(
    th06Installed: Boolean,
    th07Installed: Boolean,
    importingGame: String?,
    onOpenGame: (String) -> Unit
) {
    val rows = listOf(
        listOf("th06" to th06Installed, "th07" to th07Installed)
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { (gameId, isInstalled) ->
                    TitleCard(
                        gameId = gameId,
                        installed = isInstalled,
                        importing = importingGame == gameId,
                        onOpenGame = onOpenGame,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TitleCard(
    gameId: String,
    installed: Boolean,
    importing: Boolean,
    onOpenGame: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        // One merged accessible node per card: TalkBack announces the title,
        // install state and engine note as a single clickable item.
        modifier = modifier
            .clickable(onClickLabel = "Open ${gameLabel(gameId)} details") { onOpenGame(gameId) }
            .semantics(mergeDescendants = true) { },
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Image(
                painter = painterResource(coverResource(gameId)),
                contentDescription = "${gameLabel(gameId)} cover artwork",
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f),
                contentScale = ContentScale.Crop
            )
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        gameLabel(gameId),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(
                        when {
                            importing -> "IMPORTING"
                            installed -> "READY"
                            else -> "NO DATA"
                        }
                    )
                }
                Text(
                    gameSubtitle(gameId),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (installed) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.outline
                            )
                    )
                    Text(
                        cardStatus(gameId, installed),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String) {
    Box(
        Modifier
            .clip(ComponentShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, ComponentShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GameDetail(
    gameId: String,
    installed: Boolean,
    isImporting: Boolean,
    announcement: String,
    onImport: (String) -> Unit,
    onPlay: (String) -> Unit
) {
    Image(
        painter = painterResource(coverResource(gameId)),
        contentDescription = "${gameLabel(gameId)} cover artwork",
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 7f).clip(CardShape),
        contentScale = ContentScale.Crop
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            gameTitle(gameId),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        StatusPill(
            when {
                isImporting -> "IMPORTING"
                installed -> "READY"
                else -> "NO DATA"
            }
        )
    }
    Text(gameDescription(gameId), color = MaterialTheme.colorScheme.onSurfaceVariant)
    StatusCard(announcement, isImporting)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = CardShape,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Actions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            OutlinedButton(
                onClick = { onImport(gameId) },
                enabled = !isImporting,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (installed) "Replace imported data" else "Import game data")
            }
            Button(
                onClick = { onPlay(gameId) },
                enabled = installed && !isImporting,
                shape = ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (installed) "Play ${gameLabel(gameId)}" else "Play · import data first")
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                detailNote(gameId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusCard(message: String, loading: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = ButtonShape,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (loading) {
                CircularProgressIndicator(
                    Modifier.size(20.dp).semantics { contentDescription = "Import in progress" },
                    strokeWidth = 2.dp
                )
            }
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsScreen(darkTheme: Boolean, onDarkThemeChanged: (Boolean) -> Unit) {
    SectionHeader("Preferences", "Launcher appearance and privacy notes.")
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
                        "On by default; switch back to the light palette at any time.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DarkAppearanceToggle(checked = darkTheme, onCheckedChange = onDarkThemeChanged)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Game audio", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Audio settings belong to each native engine. TH07 music and sound effects have not yet been verified on an Android device.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Data and privacy", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Game data is imported from a folder you select and copied to private app storage. No copyrighted game files are bundled.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DarkAppearanceToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .semantics { contentDescription = "Dark appearance" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .clip(ButtonShape)
                .background(
                    if (checked) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .border(
                    width = 1.dp,
                    color = if (checked) MaterialTheme.colorScheme.primary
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
                        if (checked) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        ComponentShape
                    )
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Copy: short card labels, longer detail strings, truthful status lines.
// ---------------------------------------------------------------------------

private fun gameLabel(gameId: String): String = when (gameId) {
    "th06" -> "TH06"
    else -> "TH07"
}

private fun gameSubtitle(gameId: String): String = when (gameId) {
    "th06" -> "Embodiment of Scarlet Devil"
    else -> "Perfect Cherry Blossom"
}

/** AI-generated art direction stand-ins; no official assets are redistributed. */
private fun coverResource(gameId: String): Int = when (gameId) {
    "th06" -> R.drawable.th06_cover
    else -> R.drawable.th07_cover
}

private fun gameTitle(gameId: String): String = when (gameId) {
    "th06" -> "TH06 · Embodiment of Scarlet Devil"
    else -> "TH07 · Perfect Cherry Blossom"
}

private fun gameDescription(gameId: String): String = when (gameId) {
    "th06" -> "A native danmaku engine authored in this repository runs the six archives you import. Host simulations, PBG3 validation, and CI builds pass; on-device play is still pending verification."
    else -> "A pinned native SDL3 engine is integrated. Import the required original data you own; Android gameplay and music are not device-verified."
}

private fun cardStatus(gameId: String, installed: Boolean): String = when {
    gameId == "th06" && installed -> "Engine ready · not device-verified"
    gameId == "th06" -> "Import TH06 data to play"
    installed -> "Installed · runtime not device-verified"
    else -> "Select valid TH07 1.00b data"
}

private fun detailNote(gameId: String): String = when (gameId) {
    "th06" -> "Play re-validates all six archives at launch. No game data ships with the app. Device verification (launch, gameplay, audio) is still outstanding."
    else -> "Play launches the pinned engine with your imported files. No game data ships with the app. Device launch, gameplay, and audio still need verification."
}
