package com.example.bravesongrecorderv3

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var urlInput: EditText
    private lateinit var recordBtn: Button
    private lateinit var folderText: TextView
    private lateinit var notifStatusText: TextView
    private lateinit var trackText: TextView
    private lateinit var statusText: TextView

    private val prefs by lazy { getSharedPreferences("recorder_prefs_v3", Context.MODE_PRIVATE) }

    private val folderPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (_: SecurityException) {
            }
            prefs.edit().putString(KEY_TREE_URI, uri.toString()).apply()
            refreshFolderLabel()
        }
    }

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val treeUri = prefs.getString(KEY_TREE_URI, null)
            val intent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_START
                putExtra(RecordingService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RecordingService.EXTRA_RESULT_DATA, result.data)
                if (treeUri != null) putExtra(RecordingService.EXTRA_TREE_URI, treeUri)
            }
            startForegroundService(intent)
            RecordingService.isRecording = true
            recordBtn.text = "Stop"
            statusText.text = "Waiting for playback in Brave..."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        val openBraveBtn: Button = findViewById(R.id.openBraveBtn)
        val notifAccessBtn: Button = findViewById(R.id.notifAccessBtn)
        val chooseFolderBtn: Button = findViewById(R.id.chooseFolderBtn)
        val resetFolderBtn: Button = findViewById(R.id.resetFolderBtn)
        recordBtn = findViewById(R.id.recordBtn)
        folderText = findViewById(R.id.folderText)
        notifStatusText = findViewById(R.id.notifStatusText)
        trackText = findViewById(R.id.trackText)
        statusText = findViewById(R.id.statusText)

        RecordingService.statusListener = { msg ->
            runOnUiThread { statusText.text = msg }
        }
        MediaMonitorService.trackListener = { txt ->
            runOnUiThread { trackText.text = txt }
        }

        chooseFolderBtn.setOnClickListener {
            folderPicker.launch(null)
        }

        resetFolderBtn.setOnClickListener {
            prefs.edit().remove(KEY_TREE_URI).apply()
            refreshFolderLabel()
        }

        openBraveBtn.setOnClickListener {
            val raw = urlInput.text.toString().trim()
            val url = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
            val braveIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage(MediaMonitorService.BRAVE_PKG)
            }
            try {
                startActivity(braveIntent)
            } catch (_: Exception) {
                Toast.makeText(this, "Brave not found, opening default browser", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }

        notifAccessBtn.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        recordBtn.setOnClickListener {
            if (!RecordingService.isRecording) {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            } else {
                val stopIntent = Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.ACTION_STOP
                }
                startService(stopIntent)
                RecordingService.isRecording = false
                recordBtn.text = "Record"
                statusText.text = "Stopped"
            }
        }

        refreshFolderLabel()
    }

    private fun refreshFolderLabel() {
        val uriStr = prefs.getString(KEY_TREE_URI, null)
        if (uriStr != null) {
            folderText.text = "Save folder (SAF): $uriStr"
        } else {
            val fallback = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "Recordings")
            folderText.text = "Save folder (default): ${fallback.absolutePath}"
        }
    }

    override fun onResume() {
        super.onResume()
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        notifStatusText.text = if (enabled) {
            "Notification access: ENABLED"
        } else {
            "Notification access: DISABLED (tap Notification Access)"
        }
        recordBtn.text = if (RecordingService.isRecording) "Stop" else "Record"
        trackText.text = MediaMonitorService.lastTrackText
        refreshFolderLabel()
    }

    override fun onDestroy() {
        RecordingService.statusListener = null
        MediaMonitorService.trackListener = null
        super.onDestroy()
    }

    companion object {
        private const val KEY_TREE_URI = "save_tree_uri"
    }
}
