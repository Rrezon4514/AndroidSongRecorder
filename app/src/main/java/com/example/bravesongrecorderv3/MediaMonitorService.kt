package com.example.bravesongrecorderv3

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService

class MediaMonitorService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var polling = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling) return
            pollActiveMedia()
            handler.postDelayed(this, 200L)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        polling = true
        handler.post(pollRunnable)
    }

    override fun onListenerDisconnected() {
        polling = false
        handler.removeCallbacks(pollRunnable)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        polling = false
        handler.removeCallbacks(pollRunnable)
        super.onDestroy()
    }

    private fun pollActiveMedia() {
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val component = ComponentName(this, MediaMonitorService::class.java)
        val controllers: List<MediaController> = try {
            msm.getActiveSessions(component)
        } catch (_: SecurityException) {
            return
        }

        if (controllers.isEmpty()) {
            RecordingService.updateTrack(null)
            return
        }

        val chosen = controllers.firstOrNull {
            it.packageName == BRAVE_PKG && it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull {
            it.packageName == BRAVE_PKG
        } ?: controllers.first()

        val meta = chosen.metadata
        val state = chosen.playbackState
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val posMs = state?.position ?: 0L
        val playing = state?.state == PlaybackState.STATE_PLAYING

        val name = if (artist.isNotBlank()) "$artist - $title" else title
        val trackId = "${chosen.packageName}|$artist|$title|${durationMs / 1000}"

        val song = if (title.isNotBlank()) {
            Song(
                track = trackId,
                name = name,
                lengthSec = durationMs / 1000.0,
                posSec = posMs / 1000.0,
                playing = playing
            )
        } else {
            null
        }

        lastTrackText = if (song != null) {
            val st = if (song.playing) "PLAYING" else "PAUSED"
            "[$st] ${song.name} (${chosen.packageName})"
        } else {
            "Detected track: none"
        }
        trackListener?.invoke(lastTrackText)
        RecordingService.updateTrack(song)
    }

    companion object {
        const val BRAVE_PKG = "com.brave.browser"
        @Volatile
        var lastTrackText: String = "Detected track: none"
        var trackListener: ((String) -> Unit)? = null
    }
}
