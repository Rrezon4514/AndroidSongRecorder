package com.example.bravesongrecorderv3

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class RecordingService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var splitter: SongSplitter? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                val treeUriString = intent.getStringExtra(EXTRA_TREE_URI)
                if (resultCode == Activity.RESULT_OK && data != null) {
                    startForeground(NOTIF_ID, buildNotification("Recording audio..."))
                    startCapture(resultCode, data, treeUriString?.let(Uri::parse))
                }
            }
            ACTION_STOP -> {
                stopCapture()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent, treeUri: Uri?) {
        if (running.getAndSet(true)) return

        val fallbackDir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "Recordings")
        val outputTarget = OutputTarget(contentResolver, fallbackDir, treeUri)
        val localSplitter = SongSplitter(outputTarget) { msg ->
            lastStatus = msg
            statusListener?.invoke(msg)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(msg))
        }
        splitter = localSplitter
        activeSplitter = localSplitter

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data)
        mediaProjection = projection

        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .build()

        val sampleRate = 48000
        val channelMask = AudioFormat.CHANNEL_IN_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding)
        val bufferSize = maxOf(minBuf * 2, 16384)

        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        audioRecord = record
        record.startRecording()

        workerThread = Thread {
            val buf = ByteArray(8192)
            while (running.get()) {
                val read = record.read(buf, 0, buf.size)
                if (read > 0) {
                    localSplitter.writePcm(buf, read)
                }
                if (localSplitter.cutIfDue()) {
                    running.set(false)
                    break
                }
            }
            localSplitter.close()
            stopSelf()
        }.apply { start() }
    }

    private fun stopCapture() {
        running.set(false)
        try {
            workerThread?.join(1500)
        } catch (_: InterruptedException) {
        }
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        mediaProjection?.stop()
        mediaProjection = null
        splitter?.close()
        activeSplitter = null
        splitter = null
        isRecording = false
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "BraveSongRecorderV3 Recording",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("BraveSongRecorderV3")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.example.bravesongrecorderv3.START"
        const val ACTION_STOP = "com.example.bravesongrecorderv3.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_TREE_URI = "tree_uri"
        private const val CHANNEL_ID = "rec_channel_v3"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRecording: Boolean = false
        @Volatile
        var lastStatus: String = "Idle"
        @Volatile
        var activeSplitter: SongSplitter? = null
        var statusListener: ((String) -> Unit)? = null

        fun updateTrack(song: Song?) {
            activeSplitter?.update(song)
        }
    }
}
