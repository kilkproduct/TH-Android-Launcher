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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Kotlin/Compose owns launcher and Android coordination; the native engine owns game execution. */
class MainActivity : ComponentActivity() {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private var importJob: Future<*>? = null
    private var pendingGame: String? = null
    private lateinit var folderPicker: ActivityResultLauncher<Uri?>

    private var th06Installed by mutableStateOf(false)
    private var th07Installed by mutableStateOf(false)
    private var importingGame by mutableStateOf<String?>(null)
    private var announcement by mutableStateOf("Choose a game, then import files you own. No game data is bundled.")
    private var darkTheme by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) importSelectedTree(uri) else pendingGame = null
        }
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        darkTheme = preferences.getBoolean(DARK_THEME, false)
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
                    onPlayTh07 = { startActivity(Intent(this, Th07GameActivity::class.java)) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshGameStates()
    }

    private fun requestImport(gameId: String) {
        if (importingGame != null) return
        pendingGame = gameId
        folderPicker.launch(null)
    }

    private fun importSelectedTree(uri: Uri) {
        val game = pendingGame ?: return
        pendingGame = null
        importingGame = game
        announcement = "Copying and validating the selected $game folder in private staging storage…"
        importJob = worker.submit {
            try {
                val result = if (game == "th07") {
                    val imported = Th07Importer(contentResolver, filesDir).importTree(uri)
                    imported.filesCopied to imported.bytesCopied
                } else {
                    val imported = Th06Importer(contentResolver, filesDir).importTree(uri)
                    imported.filesCopied to imported.bytesCopied
                }
                runOnUiThread {
                    announcement = if (game == "th07") {
                        "Imported TH07: ${result.first} files (${result.second} bytes). Device launch, gameplay, and audio are not verified."
                    } else {
                        "Imported TH06: ${result.first} files (${result.second} bytes). Validation passed; no gameplay engine is integrated."
                    }
                    refreshGameStates()
                }
            } catch (failure: Exception) {
                runOnUiThread {
                    announcement = "$game import failed; the previous installation was preserved. ${failure.message ?: failure.javaClass.simpleName}"
                    refreshGameStates()
                }
            } finally {
                runOnUiThread {
                    importingGame = null
                    refreshGameStates()
                }
            }
        }
    }

    private fun refreshGameStates() {
        val registry = GameRegistry(this)
        th06Installed = registry.isImported("th06")
        th07Installed = registry.isImported("th07")
    }

    override fun onDestroy() {
        importJob?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val PREFERENCES = "launcher_preferences"
        private const val DARK_THEME = "dark_theme"
    }
}

private val ComponentShape = RoundedCornerShape(4.dp)
private val CollectionShapes = Shapes(
    extraSmall = ComponentShape,
    small = ComponentShape,
    medium = ComponentShape,
    large = ComponentShape,
    extraLarge = ComponentShape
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
        primary = androidx.compose.ui.graphics.Color(0xFF4F46E5),
        onPrimary = androidx.compose.ui.graphics.Color.White,
        secondary = androidx.compose.ui.graphics.Color(0xFF4F46E5),
        background = androidx.compose.ui.graphics.Color(0xFFF8F9FB),
        surface = androidx.compose.ui.graphics.Color(0xFFFFFFFF),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFFF1F3F6),
        onSurface = androidx.compose.ui.graphics.Color(0xFF171A21),
        onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFF626B7A),
        outline = androidx.compose.ui.graphics.Color(0xFFD7DBE2),
        outlineVariant = androidx.compose.ui.graphics.Color(0xFFE5E8ED)
    )
    val dark = darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFFA5B4FC),
        onPrimary = androidx.compose.ui.graphics.Color(0xFF171A21),
        secondary = androidx.compose.ui.graphics.Color(0xFFA5B4FC),
        background = androidx.compose.ui.graphics.Color(0xFF111318),
        surface = androidx.compose.ui.graphics.Color(0xFF171A21),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFF20242C),
        onSurface = androidx.compose.ui.graphics.Color(0xFFE7EAF0),
        onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFF9AA3B2),
        outline = androidx.compose.ui.graphics.Color(0xFF3B414C),
        outlineVariant = androidx.compose.ui.graphics.Color(0xFF2B303A)
    )
    MaterialTheme(
        colorScheme = if (darkTheme) dark else light,
        shapes = CollectionShapes,
        content = content
    )
}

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
    onPlayTh07: () -> Unit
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
                        .widthIn(max = 680.dp)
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
                            onPlayTh07 = onPlayTh07
                        )
                    } else when (destination) {
                        Destination.Home -> HomeScreen(
                            th06Installed, th07Installed, importingGame, announcement,
                            onOpenGame = { selectedGame = it }, onImport = onImport, onPlayTh07 = onPlayTh07
                        )
                        Destination.Library -> LibraryScreen(
                            th06Installed, th07Installed, importingGame, announcement,
                            onOpenGame = { selectedGame = it }, onImport = onImport, onPlayTh07 = onPlayTh07
                        )
                        Destination.Settings -> SettingsScreen(darkTheme, onDarkThemeChanged)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    th06Installed: Boolean,
    th07Installed: Boolean,
    importingGame: String?,
    announcement: String,
    onOpenGame: (String) -> Unit,
    onImport: (String) -> Unit,
    onPlayTh07: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Your games", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Text(
            "Manage local installations and engine status. Game data is never bundled.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    StatusCard(announcement, importingGame != null)
    GameCard("th06", th06Installed, importingGame, onOpenGame, onImport, onPlayTh07)
    GameCard("th07", th07Installed, importingGame, onOpenGame, onImport, onPlayTh07)
}

@Composable
private fun LibraryScreen(
    th06Installed: Boolean,
    th07Installed: Boolean,
    importingGame: String?,
    announcement: String,
    onOpenGame: (String) -> Unit,
    onImport: (String) -> Unit,
    onPlayTh07: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Game library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Text("Installed data and available engine capabilities.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    StatusCard(announcement, importingGame != null)
    GameCard("th06", th06Installed, importingGame, onOpenGame, onImport, onPlayTh07)
    GameCard("th07", th07Installed, importingGame, onOpenGame, onImport, onPlayTh07)
    Text(
        "Other titles remain research entries; unintegrated games are not shown as playable.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun GameCard(
    gameId: String,
    installed: Boolean,
    importingGame: String?,
    onOpenGame: (String) -> Unit,
    onImport: (String) -> Unit,
    onPlayTh07: () -> Unit
) {
    val isImporting = importingGame == gameId
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = ComponentShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(gameTitle(gameId), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
            Text(gameDescription(gameId), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                gameStatus(gameId, installed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            if (isImporting) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Import in progress", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpenGame(gameId) }, modifier = Modifier.weight(1f)) {
                    Text("Details")
                }
                Button(
                    onClick = { onImport(gameId) },
                    enabled = importingGame == null,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (installed) "Import again" else "Import data")
                }
            }
            if (gameId == "th07") {
                Button(
                    onClick = onPlayTh07,
                    enabled = installed && importingGame == null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (installed) "Launch TH07 · not device-verified" else "Launch unavailable · import required")
                }
            }
        }
    }
}

@Composable
private fun GameDetail(
    gameId: String,
    installed: Boolean,
    isImporting: Boolean,
    announcement: String,
    onImport: (String) -> Unit,
    onPlayTh07: () -> Unit
) {
    Text(gameDescription(gameId), color = MaterialTheme.colorScheme.onSurfaceVariant)
    StatusCard(announcement, isImporting)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = ComponentShape,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Installation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text(gameStatus(gameId, installed), color = MaterialTheme.colorScheme.primary)
            Text(
                if (gameId == "th06") {
                    "TH06 archive import and PBG3 checks are available. No TH06 gameplay engine is integrated."
                } else {
                    "The native SDL engine is integrated and the required user files can be imported. Device launch, gameplay, and audio still need verification."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { onImport(gameId) },
                enabled = !isImporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (installed) "Replace imported data" else "Choose game data folder")
            }
            if (gameId == "th07") {
                Button(
                    onClick = onPlayTh07,
                    enabled = installed && !isImporting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Launch TH07 · not device-verified")
                }
            } else {
                Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text("Gameplay unavailable")
                }
            }
        }
    }
}

@Composable
private fun StatusCard(message: String, loading: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = ComponentShape,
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
    Text("Preferences", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = ComponentShape,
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
                    Text("Use the dark palette for the launcher.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DarkAppearanceToggle(
                    checked = darkTheme,
                    onCheckedChange = onDarkThemeChanged
                )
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
                .clip(ComponentShape)
                .background(
                    if (checked) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .border(
                    width = 1.dp,
                    color = if (checked) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                    shape = ComponentShape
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

private fun gameTitle(gameId: String): String = when (gameId) {
    "th06" -> "TH06 · Embodiment of Scarlet Devil"
    else -> "TH07 · Perfect Cherry Blossom"
}

private fun gameDescription(gameId: String): String = when (gameId) {
    "th06" -> "TH06 game-data import and PBG3 validation are available. A playable TH06 engine is not integrated."
    else -> "A pinned native SDL3 engine is integrated. Import the required original data you own; Android gameplay and music are not device-verified."
}

private fun gameStatus(gameId: String, installed: Boolean): String = when {
    gameId == "th06" && installed -> "Data installed · gameplay engine unavailable"
    gameId == "th06" -> "Not installed · gameplay engine unavailable"
    installed -> "Required files installed · runtime not device-verified"
    else -> "Not installed · select valid TH07 1.00b data"
}
