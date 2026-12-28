package com.example.bravesongrecorderv3

import java.io.ByteArrayOutputStream

class SongSplitter(
    private val target: OutputTarget,
    private val delayMs: Long = 0L,
    private val onStatus: (String) -> Unit
) {
    private var currentSink: WavSink? = null
    private var currentSong: Song? = null
    private var pendingCutAtMs: Long? = null
    private var pendingSong: Song? = null
    private var heldAudio: ByteArrayOutputStream? = null
    private var playing: Boolean = false
    private var idleSinceMs: Long? = null
    private var lastPosSec: Double = 0.0
    val done: MutableSet<String> = mutableSetOf()

    fun safeName(text: String): String {
        val cleaned = buildString {
            for (c in text) {
                if (c in "/\\:*?\"<>|" || c.code < 32) append('_') else append(c)
            }
        }
        val bytes = cleaned.toByteArray(Charsets.UTF_8)
        val truncated = if (bytes.size > 200) String(bytes, 0, 200, Charsets.UTF_8) else cleaned
        return truncated.trim(' ', '.').ifEmpty { "Unknown" }
    }

    private fun isFull(song: Song, sink: WavSink): Boolean {
        return song.lengthSec > 0 && sink.seconds() >= song.lengthSec - 3.0
    }

    fun update(song: Song?) {
        val now = System.currentTimeMillis()
        val isAd = song != null && ("/ad/" in song.track || ":ad:" in song.track)
        val isPlaying = song != null && song.track.isNotBlank() && song.playing && !isAd

        playing = isPlaying
        if (!isPlaying) {
            heldAudio?.let { held ->
                currentSink?.write(held.toByteArray(), held.size())
                pendingCutAtMs = null
                pendingSong = null
                heldAudio = null
            }
            if (song != null && !isAd) {
                saveIfStopped(song, now)
            }
            return
        }

        idleSinceMs = null
        val targetSong = pendingSong ?: currentSong
        if (targetSong == null || song!!.track != targetSong.track) {
            val wait = if (currentSink != null) delayMs else 0L
            pendingCutAtMs = now + wait
            pendingSong = song
        } else if (pendingCutAtMs == null && currentSink != null && currentSong != null &&
            isFull(currentSong!!, currentSink!!) && song.posSec < lastPosSec - 2.0
        ) {
            pendingCutAtMs = now + 500L
            pendingSong = song
            heldAudio = ByteArrayOutputStream()
        }

        if (heldAudio == null) {
            lastPosSec = song!!.posSec
        }
    }

    private fun saveIfStopped(song: Song, now: Long) {
        val sink = currentSink ?: return
        val cur = currentSong ?: return
        if (idleSinceMs == null) idleSinceMs = now
        val moved = song.track != cur.track || song.posSec < 1.0
        if (moved && isFull(cur, sink) && now - idleSinceMs!! > 2000L) {
            saveCurrent()
        }
    }

    fun writePcm(buffer: ByteArray, length: Int) {
        if (!playing || length <= 0) return
        val held = heldAudio
        if (held != null) {
            held.write(buffer, 0, length)
        } else {
            currentSink?.write(buffer, length)
        }
    }

    fun cutIfDue(): Boolean {
        val cutAt = pendingCutAtMs ?: return false
        val song = pendingSong ?: return false
        if (System.currentTimeMillis() < cutAt) return false

        pendingCutAtMs = null
        pendingSong = null
        saveCurrent()

        if (song.track in done) {
            onStatus("Done - saved song repeated (${done.size} full)")
            return true
        }

        val sink = target.createTempSink()
        heldAudio?.let {
            sink.write(it.toByteArray(), it.size())
            heldAudio = null
        }
        currentSink = sink
        currentSong = song
        onStatus("REC: ${song.name}")
        return false
    }

    fun saveCurrent() {
        val sink = currentSink ?: return
        val song = currentSong ?: return
        val secs = sink.seconds()
        val full = isFull(song, sink)

        if (secs < 2.0) {
            sink.closeAndFinalize(keep = false)
        } else {
            val baseName = safeName(song.name) + if (full) "" else " (partial)"
            val finalName = target.allocateFreeName(baseName)
            sink.closeAndFinalize(keep = true, finalDisplayName = finalName)
            if (full) done.add(song.track)
            onStatus("SAVED: $finalName (${secs.toInt()}s)")
        }

        currentSink = null
        currentSong = null
    }

    fun close() {
        saveCurrent()
    }
}
