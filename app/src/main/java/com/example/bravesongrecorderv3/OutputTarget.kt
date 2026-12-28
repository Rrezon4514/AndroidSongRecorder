package com.example.bravesongrecorderv3

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface WavSink {
    val displayName: String
    val dataBytes: Long
    fun seconds(): Double
    fun write(bytes: ByteArray, length: Int)
    fun closeAndFinalize(keep: Boolean, finalDisplayName: String? = null)
}

class FileWavSink(
    private val file: File,
    private val sampleRate: Int = 48000,
    private val channels: Int = 2,
    private val bitsPerSample: Int = 16
) : WavSink {
    override val displayName: String = file.name
    private val raf = RandomAccessFile(file, "rw")
    override var dataBytes: Long = 0L
        private set

    init {
        raf.setLength(0)
        raf.write(ByteArray(44))
    }

    override fun write(bytes: ByteArray, length: Int) {
        if (length <= 0) return
        raf.write(bytes, 0, length)
        dataBytes += length
    }

    override fun seconds(): Double {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        return if (byteRate > 0) dataBytes.toDouble() / byteRate else 0.0
    }

    override fun closeAndFinalize(keep: Boolean, finalDisplayName: String?) {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + dataBytes).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray())
            putInt(dataBytes.toInt())
        }.array()

        raf.seek(0)
        raf.write(header)
        raf.close()

        if (!keep) {
            file.delete()
        } else if (finalDisplayName != null) {
            val dest = File(file.parentFile, finalDisplayName)
            file.renameTo(dest)
        }
    }
}

class SafWavSink(
    private val resolver: ContentResolver,
    private val docUri: Uri,
    override val displayName: String,
    private val sampleRate: Int = 48000,
    private val channels: Int = 2,
    private val bitsPerSample: Int = 16
) : WavSink {
    private val pfd: ParcelFileDescriptor = resolver.openFileDescriptor(docUri, "rw")
        ?: throw IllegalStateException("Cannot open SAF URI: $docUri")
    private val fos = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
    override var dataBytes: Long = 0L
        private set

    init {
        fos.write(ByteArray(44))
    }

    override fun write(bytes: ByteArray, length: Int) {
        if (length <= 0) return
        fos.write(bytes, 0, length)
        dataBytes += length
    }

    override fun seconds(): Double {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        return if (byteRate > 0) dataBytes.toDouble() / byteRate else 0.0
    }

    override fun closeAndFinalize(keep: Boolean, finalDisplayName: String?) {
        try {
            fos.flush()
            fos.close()
        } catch (_: Exception) {
        }

        if (!keep) {
            try {
                DocumentsContract.deleteDocument(resolver, docUri)
            } catch (_: Exception) {
            }
            return
        }

        try {
            resolver.openFileDescriptor(docUri, "w")?.use { outPfd ->
                ParcelFileDescriptor.AutoCloseOutputStream(outPfd).use { out ->
                    val byteRate = sampleRate * channels * (bitsPerSample / 8)
                    val blockAlign = (channels * (bitsPerSample / 8)).toShort()
                    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                        put("RIFF".toByteArray())
                        putInt((36 + dataBytes).toInt())
                        put("WAVE".toByteArray())
                        put("fmt ".toByteArray())
                        putInt(16)
                        putShort(1)
                        putShort(channels.toShort())
                        putInt(sampleRate)
                        putInt(byteRate)
                        putShort(blockAlign)
                        putShort(bitsPerSample.toShort())
                        put("data".toByteArray())
                        putInt(dataBytes.toInt())
                    }.array()
                    out.write(header)
                }
            }
        } catch (_: Exception) {
        }

        if (finalDisplayName != null) {
            try {
                DocumentsContract.renameDocument(resolver, docUri, finalDisplayName)
            } catch (_: Exception) {
            }
        }
    }
}

class OutputTarget(
    private val resolver: ContentResolver,
    private val fallbackDir: File,
    private val treeUri: Uri?
) {
    private val treeDocId: String? = treeUri?.let { DocumentsContract.getTreeDocumentId(it) }
    private val existingNames: MutableSet<String> = mutableSetOf()

    init {
        if (treeUri == null) {
            fallbackDir.mkdirs()
        }
    }

    fun allocateFreeName(baseName: String): String {
        var candidate = "$baseName.wav"
        var n = 2
        while (exists(candidate)) {
            candidate = "$baseName ($n).wav"
            n++
        }
        existingNames.add(candidate)
        return candidate
    }

    private fun exists(name: String): Boolean {
        if (name in existingNames) return true
        return if (treeUri != null && treeDocId != null) {
            querySafExists(name)
        } else {
            File(fallbackDir, name).exists()
        }
    }

    private fun querySafExists(name: String): Boolean {
        val uri = treeUri ?: return false
        val docId = treeDocId ?: return false
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(uri, docId)
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (idx >= 0 && cursor.getString(idx) == name) return true
            }
        }
        return false
    }

    fun createTempSink(): WavSink {
        val tempName = "_recording_${System.nanoTime()}.wav"
        if (treeUri != null && treeDocId != null) {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val created = DocumentsContract.createDocument(resolver, parentUri, "audio/wav", tempName)
            if (created != null) {
                return SafWavSink(resolver, created, tempName)
            }
        }
        return FileWavSink(File(fallbackDir, tempName))
    }
}
