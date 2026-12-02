package org.touhou.android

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import java.io.File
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
    /** Set while a font pick is outstanding; holds the title it is for. */
    private var pendingFontGame: String? = null
    private lateinit var fontPicker: ActivityResultLauncher<Array<String>>

    private var th06Installed by mutableStateOf(false)
    private var th07Installed by mutableStateOf(false)
    /** Whether the font each engine draws its text with is in place. */
    private var th06FontInstalled by mutableStateOf(false)
    private var th07FontInstalled by mutableStateOf(false)
    /** Set while a translation is being downloaded and written. */
    private var translatingGame by mutableStateOf<String?>(null)
    private var announcement by mutableStateOf(STARTER_ANNOUNCEMENT)
    private var darkTheme by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        fontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val game = pendingFontGame
            pendingFontGame = null
            if (uri == null || game == null) return@registerForActivityResult
            installFont(uri, game)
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
                    th06FontInstalled = th06FontInstalled,
                    th07FontInstalled = th07FontInstalled,
                    importingGame = importingGame,
                    translatingGame = translatingGame,
                    announcement = announcement,
                    darkTheme = darkTheme,
                    onDarkThemeChanged = { enabled ->
                        darkTheme = enabled
                        preferences.edit().putBoolean(DARK_THEME, enabled).apply()
                    },
                    onImport = ::requestImport,
                    onPlay = ::launchGame,
                    onTranslate = ::installTranslation,
                    onInstallFont = ::requestFont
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
        val note = LaunchCrashNote.consume(root) ?: return
        announcement = LaunchCrashNote.describe(note)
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
        announcement = "$title could not start. $reason" +
            if (log != null) " (log: $log)" else ""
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

    private fun installFont(uri: Uri, gameId: String) {
        importingGame = gameId
        announcement = "Installing the font for ${titleName(gameId)}…"
        importJob = worker.submit {
            try {
                // Only a title that already has game data: a font in an empty
                // directory would leave the launcher claiming more than is there.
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
                                // TH06 draws all its text with this font and cannot
                                // start without it, but Windows keeps it in the system
                                // font folder, so it is usually not in the game folder.
                                if (game == "th06" && outcome.missingFont) {
                                    add(
                                        "The folder had no msgothic.ttc, the font the game draws " +
                                            "its text with. Copy it from C:\\Windows\\Fonts into the " +
                                            "game folder and import again, or Play will stop at startup."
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

    private fun refreshGameStates() {
        val registry = GameRegistry(this)
        th06Installed = registry.isImported("th06")
        th07Installed = registry.isImported("th07")
        // Reported separately from "installed": the font is what makes a launch
        // that would otherwise stop at startup succeed, so it gets its own state.
        th06FontInstalled = registry.hasFont("th06")
        th07FontInstalled = registry.hasFont("th07")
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
    th06FontInstalled: Boolean,
    th07FontInstalled: Boolean,
    importingGame: String?,
    translatingGame: String?,
    announcement: String,
    darkTheme: Boolean,
    onDarkThemeChanged: (Boolean) -> Unit,
    onImport: (String) -> Unit,
    onPlay: (String) -> Unit,
    onTranslate: (String) -> Unit,
    onInstallFont: (String) -> Unit
) {
    var destinationName by rememberSaveable { mutableStateOf(Destination.Home.name) }
    var selectedGame by rememberSaveable { mutableStateOf<String?>(null) }
    val destination = Destination.valueOf(destinationName)
    BackHandler(enabled = selectedGame != null) { selectedGame = null }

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
                if (game != null) {
                    TitlePage(
                        gameId = game,
                        installed = if (game == "th06") th06Installed else th07Installed,
                        fontInstalled = if (game == "th06") th06FontInstalled else th07FontInstalled,
                        isImporting = importingGame == game,
                        isTranslating = translatingGame == game,
                        statusOverride = if (importingGame == null && translatingGame == null) announcement else null,
                        onImport = onImport,
                        onPlay = onPlay,
                        onTranslate = onTranslate,
                        onInstallFont = onInstallFont
                    )
                } else when (destination) {
                    Destination.Home -> TitleRow(th06Installed, th07Installed, onOpenGame = { selectedGame = it })
                    Destination.Library -> TitleRow(th06Installed, th07Installed, onOpenGame = { selectedGame = it })
                    Destination.Settings -> SettingsScreen(darkTheme, onDarkThemeChanged)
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
    onOpenGame: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PosterTile("th06", th06Installed, onOpenGame, Modifier.weight(1f))
        PosterTile("th07", th07Installed, onOpenGame, Modifier.weight(1f))
    }
}

@Composable
private fun PosterTile(
    gameId: String,
    installed: Boolean,
    onOpenGame: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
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

// ---------------------------------------------------------------------------
// Title page: everything about one game, shown only after opening it
// ---------------------------------------------------------------------------

@Composable
private fun TitlePage(
    gameId: String,
    installed: Boolean,
    fontInstalled: Boolean,
    isImporting: Boolean,
    isTranslating: Boolean,
    statusOverride: String?,
    onImport: (String) -> Unit,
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
                onClick = { onImport(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                // Full width when it is the only control on the row.
                modifier = if (playableTitle(gameId)) Modifier.weight(1f).height(44.dp)
                else Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(if (installed) "Choose the folder again" else "Select game folder")
            }
        }

        // Both engines draw their text with msgothic.ttc, which Windows keeps in
        // its own font folder rather than beside the game, so a correctly
        // imported game can still stop at startup for want of it. Offered as its
        // own control so the game folder does not have to be found again just to
        // add one file. Shown only once there is a game to install it into.
        if (installed) {
            OutlinedButton(
                onClick = { onInstallFont(gameId) },
                enabled = !isImporting && !isTranslating,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(
                    when {
                        fontInstalled -> "Replace the font"
                        else -> "Install the font (msgothic.ttc)"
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
            statusOverride != null -> Text(
                statusOverride,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            !installed -> Text(
                "No game data installed. Select the folder that contains your own copy of this " +
                    "game's files. Music is used if it is in the folder and never required.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            titleSummary(gameId),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (installed && playableTitle(gameId)) {
            Text(
                "Launching has not been verified on a physical device in this project.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
private fun SettingsScreen(darkTheme: Boolean, onDarkThemeChanged: (Boolean) -> Unit) {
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

/**
 * Artwork is original art drawn for this project; no official Touhou assets are
 * bundled. The full title is drawn over each poster, so cards no longer carry a
 * separate label block.
 */
/**
 * True for titles with an actual integrated game engine. Both now run real
 * engines that read the user's imported archives: TH06 the pinned GensokyoClub
 * portable port, TH07 the pinned some100 engine. Neither has passed on-device
 * acceptance yet, which the title page states.
 */
private fun playableTitle(gameId: String): Boolean = gameId == "th06" || gameId == "th07"

private fun coverResource(gameId: String): Int = when (gameId) {
    "th06" -> R.drawable.th06_poster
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
    else -> gameId.uppercase()
}

/** Full English name, used only where a bare number would be ambiguous. */
private fun titleSubtitle(gameId: String): String = when (gameId) {
    "th06" -> "Embodiment of Scarlet Devil"
    "th07" -> "Perfect Cherry Blossom"
    else -> ""
}

private fun titleSummary(gameId: String): String = when (gameId) {
    "th06" -> "Runs the real TH06 engine (the pinned GensokyoClub portable port) against the six " +
        "PBG3 archives you import. It has not been accepted on a physical device yet."
    else -> "A pinned native engine runs the data you import. " +
        "Android gameplay and music are not yet verified on a device."
}
