package com.pdrive.android.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.pdrive.shared.media.EncryptedMediaStreamSource
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Android Media3 ExoPlayer custom DataSource that decrypts PDRV v1 video segments on the fly
 * for seekable streaming without ever writing decrypted video plaintext to disk (Blueprint Phase 6).
 */
@UnstableApi
class EncryptedMediaDataSource(
    private val streamSource: EncryptedMediaStreamSource
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val streamSource: EncryptedMediaStreamSource
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = EncryptedMediaDataSource(streamSource)
    }

    private var currentUri: Uri? = null
    private var nodeId: String? = null
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        val extractedNodeId = uri.lastPathSegment
            ?: throw IOException("Missing nodeId in pdrive media URI: $uri")
        val meta = streamSource.inspectMedia(extractedNodeId)

        if (dataSpec.position > meta.totalPlaintextBytes) {
            throw IOException("Seek position ${dataSpec.position} exceeds media length ${meta.totalPlaintextBytes}")
        }

        currentUri = uri
        nodeId = extractedNodeId
        currentPosition = dataSpec.position
        val available = meta.totalPlaintextBytes - dataSpec.position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(available, dataSpec.length)
        } else {
            available
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val id = nodeId ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val endInclusive = currentPosition + toRead - 1L
        val decrypted = try {
            runBlocking { streamSource.readRange(id, currentPosition, endInclusive) }
        } catch (t: Throwable) {
            throw IOException("Failed to decrypt video range [$currentPosition..$endInclusive]", t)
        }

        if (decrypted.isEmpty()) return C.RESULT_END_OF_INPUT
        decrypted.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = decrypted.size)
        currentPosition += decrypted.size
        bytesRemaining -= decrypted.size
        bytesTransferred(decrypted.size)
        return decrypted.size
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        nodeId = null
        bytesRemaining = 0L
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
