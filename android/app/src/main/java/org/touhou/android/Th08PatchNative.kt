package org.touhou.android

import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * JNI bridge to `libth08.so`'s built-in `th08-thcrap` pack importer (`src/translations.rs`).
 *
 * Fetches English patches from Touhou Patch Center (`https://srv.thpatch.net/`), builds a
 * native presentation pack under `<saves/th08>/packs/`, and enables `game_text = en` in
 * `<saves/th08>/port.cfg` so TH08 launches with full translated text and graphics.
 */
internal object Th08PatchNative {
    private const val PORT_CONFIG_NAME = "port.cfg"
    private const val PACKS_DIR_NAME = "packs"

    private val libraryLoaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("th08")
            true
        }.getOrElse { false }
    }

    @JvmStatic
    private external fun call(requestJson: String): String

    data class InstallOutcome(
        val packId: String,
        val revision: String,
        val coveragePercent: Double?,
    )

    /** Returns true when a TH08 English presentation pack is already installed under [saveDir]. */
    fun hasEnglishPack(saveDir: File): Boolean {
        val packsDir = File(saveDir, PACKS_DIR_NAME)
        if (!packsDir.isDirectory) return false
        val direct = File(packsDir, "lang_en")
        if (direct.isDirectory && File(direct, "pack.toml").isFile) return true
        return packsDir.listFiles()?.any { child ->
            child.isDirectory &&
                File(child, "pack.toml").let { manifest ->
                    manifest.isFile &&
                        runCatching { manifest.readText(Charsets.UTF_8) }
                            .getOrDefault("")
                            .contains("language = \"en\"")
                }
        } == true
    }

    /**
     * Installs or refreshes the English presentation pack for TH08 from `https://srv.thpatch.net/`.
     * Must be called on a background thread.
     */
    fun installEnglish(
        dataDir: File,
        saveDir: File,
        onProgress: (String) -> Unit,
    ): InstallOutcome {
        if (!libraryLoaded) {
            throw IOException("TH08 native library could not be loaded for patch installation.")
        }
        if (!saveDir.isDirectory && !saveDir.mkdirs()) {
            throw IOException("Could not create TH08 configuration directory at ${saveDir.absolutePath}.")
        }
        onProgress("Connecting to Touhou Patch Center for TH08...")
        val installReq = JSONObject()
            .put("op", "install")
            .put("config", saveDir.absolutePath)
            .put("dir", dataDir.absolutePath)
            .put("code", "en")
            .toString()

        val initial = JSONObject(call(installReq))
        if (initial.has("error")) {
            throw IOException(initial.optString("error", "TH08 patch request failed."))
        }
        if (!initial.optBoolean("accepted", false)) {
            throw IOException(
                "TH08 patch install was rejected — make sure TH08 game files are imported first."
            )
        }

        val statusReq = JSONObject()
            .put("op", "status")
            .put("config", saveDir.absolutePath)
            .put("dir", dataDir.absolutePath)
            .toString()

        var state = initial
        var lastMessage = ""
        val deadlineMs = System.currentTimeMillis() + 5 * 60 * 1000L
        while (!state.isNull("busy")) {
            if (System.currentTimeMillis() > deadlineMs) {
                throw IOException("Timed out waiting for Touhou Patch Center download.")
            }
            val done = state.optInt("done", 0)
            val total = state.optInt("total", 0)
            val building = state.optBoolean("building", false)
            val line = state.optString("line", "").trim()
            val message = when {
                building -> "Building TH08 English pack..."
                total > 0 -> "Downloading TH08 English patch ($done/$total)..."
                line.isNotEmpty() -> line
                else -> "Downloading TH08 English patch..."
            }
            if (message != lastMessage) {
                lastMessage = message
                onProgress(message)
            }
            Thread.sleep(200L)
            state = JSONObject(call(statusReq))
            if (state.has("error")) {
                throw IOException(state.optString("error", "TH08 patch status check failed."))
            }
        }

        val outcome = state.optJSONObject("outcome")
        val kind = outcome?.optString("kind", "").orEmpty()
        if (kind == "failed") {
            val detail = outcome?.optString("error", "").orEmpty()
            throw IOException(
                if (detail.isNotEmpty()) "TH08 English patch failed: $detail"
                else "TH08 English patch failed."
            )
        }

        enableEnglishInPortConfig(saveDir)

        val installed = state.optJSONArray("installed")
        if (installed != null) {
            for (i in 0 until installed.length()) {
                val item = installed.optJSONObject(i) ?: continue
                if (item.optString("language").equals("en", ignoreCase = true)) {
                    val coverage = if (item.isNull("coverage")) null else item.optDouble("coverage")
                    return InstallOutcome(
                        packId = item.optString("id", "lang_en"),
                        revision = item.optString("revision", ""),
                        coveragePercent = coverage,
                    )
                }
            }
        }
        return InstallOutcome(packId = "lang_en", revision = "", coveragePercent = null)
    }

    /** Sets `game_text = en` in `<saveDir>/port.cfg` without disturbing other keys. */
    internal fun enableEnglishInPortConfig(saveDir: File) {
        if (!saveDir.isDirectory) saveDir.mkdirs()
        val cfg = File(saveDir, PORT_CONFIG_NAME)
        val existingLines = if (cfg.isFile) {
            runCatching { cfg.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val updated = mutableListOf<String>()
        var replaced = false
        for (line in existingLines) {
            val key = line.substringBefore('=', "").trim()
            if (key == "game_text") {
                if (!replaced) {
                    updated.add("game_text = en")
                    replaced = true
                }
            } else {
                updated.add(line)
            }
        }
        if (!replaced) {
            updated.add("game_text = en")
        }
        cfg.writeText(updated.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }
}
