package org.touhou.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private var importJob: Future<*>? = null
    private lateinit var status: TextView
    private lateinit var importTh06Button: Button
    private lateinit var importTh07Button: Button
    private lateinit var launchTh07Button: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Touhou Native Collection\n\nTH06: import infrastructure only; gameplay engine not integrated.\nTH07: pinned native engine integration is present, but Android build and gameplay verification are pending. Import user-owned TH07 1.00b data to enable launch.\n\nNo Touhou game data is included. Imports are copied into private app storage."
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(28, 24, 28, 24)
        }
        importTh06Button = Button(this).apply {
            text = "Import TH06 game folder"
            setOnClickListener { openFolderPicker("th06") }
        }
        importTh07Button = Button(this).apply {
            text = "Import TH07 1.00b game folder"
            setOnClickListener { openFolderPicker("th07") }
        }
        launchTh07Button = Button(this).apply {
            text = "Play TH07"
            isEnabled = false
            setOnClickListener { startActivity(Intent(this@MainActivity, Th07GameActivity::class.java)) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            addView(status)
            addView(importTh06Button)
            addView(importTh07Button)
            addView(launchTh07Button)
        })
        val registry = GameRegistry(this)
        launchTh07Button.isEnabled = registry.isImported("th07")
        if (registry.isImported("th07")) status.text = "TH07 data is installed in private storage. The native engine integration is present, but Android/device runtime verification is pending. No game data is included in the app."
    }

    private fun openFolderPicker(game: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivityForResult(intent, if (game == "th07") REQUEST_TH07_FOLDER else REQUEST_TH06_FOLDER)
    }

    @Deprecated("Required for compatibility with ACTION_OPEN_DOCUMENT_TREE")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_TH06_FOLDER && requestCode != REQUEST_TH07_FOLDER) return
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val game = if (requestCode == REQUEST_TH07_FOLDER) "th07" else "th06"
        setImportButtonsEnabled(false)
        launchTh07Button.isEnabled = false
        status.text = "Copying and validating selected $game files…"
        importJob = worker.submit {
            try {
                val (files, bytes) = if (game == "th07") {
                    val result = Th07Importer(contentResolver, filesDir).importTree(uri)
                    result.filesCopied to result.bytesCopied
                } else {
                    val result = Th06Importer(contentResolver, filesDir).importTree(uri)
                    result.filesCopied to result.bytesCopied
                }
                runOnUiThread {
                    status.text = if (game == "th07") {
                        "Imported TH07: $files files ($bytes bytes) validated in private storage. Launch is enabled; Android/device gameplay verification is still pending."
                    } else {
                        "Imported TH06: $files files ($bytes bytes) validated in private storage. The TH06 engine is not integrated in this build."
                    }
                    launchTh07Button.isEnabled = GameRegistry(this).isImported("th07")
                }
            } catch (failure: Exception) {
                runOnUiThread { status.text = "$game import failed; any previous install was preserved. ${failure.message ?: failure.javaClass.simpleName}" }
            } finally {
                runOnUiThread {
                    setImportButtonsEnabled(true)
                    launchTh07Button.isEnabled = GameRegistry(this).isImported("th07")
                }
            }
        }
    }

    private fun setImportButtonsEnabled(enabled: Boolean) {
        importTh06Button.isEnabled = enabled
        importTh07Button.isEnabled = enabled
    }

    override fun onDestroy() {
        importJob?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_TH06_FOLDER = 7041
        private const val REQUEST_TH07_FOLDER = 7042
    }
}
