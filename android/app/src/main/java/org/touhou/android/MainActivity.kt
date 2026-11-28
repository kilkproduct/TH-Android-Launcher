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
    private lateinit var importButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "TH06 Android port infrastructure is under development. The game is not playable yet.\n\nImport copies a user-selected TH06 installation into this app's private storage. No game data is included."
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(28, 24, 28, 24)
        }
        importButton = Button(this).apply {
            text = "Import TH06 game folder"
            setOnClickListener { openFolderPicker() }
        }
        val launchButton = Button(this).apply {
            text = "Play (not available yet)"
            isEnabled = false
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            addView(status)
            addView(importButton)
            addView(launchButton)
        })
    }

    private fun openFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivityForResult(intent, REQUEST_FOLDER)
    }

    @Deprecated("Required for compatibility with ACTION_OPEN_DOCUMENT_TREE")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FOLDER || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        importButton.isEnabled = false
        status.text = "Copying and validating selected files…"
        importJob = worker.submit {
            try {
                val result = Th06Importer(contentResolver, filesDir).importTree(uri)
                runOnUiThread { status.text = "Imported ${result.filesCopied} files (${result.bytesCopied} bytes) into private storage. The game engine is not yet available; this import cannot be launched." }
            } catch (failure: Exception) {
                runOnUiThread { status.text = "Import failed; any previous install was preserved. ${failure.message ?: failure.javaClass.simpleName}" }
            } finally {
                runOnUiThread { importButton.isEnabled = true }
            }
        }
    }

    override fun onDestroy() {
        importJob?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object { private const val REQUEST_FOLDER = 7041 }
}
