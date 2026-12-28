package com.pdrive.shared.media

import com.pdrive.shared.crypto.FileKey
import com.pdrive.shared.crypto.ObjectHeader
import com.pdrive.shared.crypto.PdrvObjectCipher
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.db.Chunks
import com.pdrive.shared.storage.TelegramGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

data class MediaStreamMetadata(
    val nodeId: String,
    val versionId: String,
    val totalPlaintextBytes: Long,
    val mimeType: String,
    val chunkPlaintextSize: Long
)

/**
 * Random-access byte-range decryption source for encrypted PDRV v1 videos and audio (Blueprint Phase 6).
 *
 * Maps any arbitrary byte range `[startOffset, endOffsetInclusive]` directly to the minimal set of
 * 64 MiB Telegram chunks and 1 MiB AES-256-GCM segments (`PdrvObjectCipher.decryptSingleSegment`),
 * without ever writing decrypted video plaintext to disk.
 */
class EncryptedMediaStreamSource(
    private val gateway: TelegramGateway,
    private val index: DriveIndexRepository,
    private val masterKey: VaultMasterKey,
    private val chatId: Long,
    private val encryptedChunkCacheDir: File
) {
    init {
        encryptedChunkCacheDir.mkdirs()
    }

    fun inspectMedia(nodeId: String): MediaStreamMetadata {
        val node = index.getNode(nodeId) ?: error("Media node not found: $nodeId")
        val version = index.getLatestVersion(nodeId) ?: error("No version found for node: $nodeId")
        return MediaStreamMetadata(
            nodeId = node.id,
            versionId = version.id,
            totalPlaintextBytes = node.size,
            mimeType = node.mime ?: "application/octet-stream",
            chunkPlaintextSize = DEFAULT_CHUNK_PLAIN_BYTES
        )
    }

    /**
     * Reads and decrypts exactly `[startOffset, endOffsetInclusive]` bytes from the encrypted media file.
     */
    suspend fun readRange(
        nodeId: String,
        startOffset: Long,
        endOffsetInclusive: Long
    ): ByteArray = withContext(Dispatchers.IO) {
        val node = index.getNode(nodeId) ?: error("Media node not found: $nodeId")
        val version = index.getLatestVersion(nodeId) ?: error("No version found for node: $nodeId")
        val chunks = index.getChunksForVersion(version.id)
        require(chunks.isNotEmpty()) { "No chunks recorded for version ${version.id}" }

        if (node.size == 0L || startOffset > endOffsetInclusive || startOffset >= node.size) {
            return@withContext ByteArray(0)
        }
        val clampedStart = startOffset.coerceAtLeast(0L)
        val clampedEnd = endOffsetInclusive.coerceAtMost(node.size - 1L)
        val requestedLength = (clampedEnd - clampedStart + 1L).toInt()

        val fileKey: FileKey = VaultKeyManager.unwrapFileKey(
            masterKey = masterKey,
            fileId = version.file_id,
            versionId = version.id,
            wrappedBlob = version.wrapped_file_key
        )

        try {
            val chunkHeaders = loadChunkLayout(version.id, chunks)
            val output = ByteArrayOutputStream(requestedLength)

            var globalCursor = 0L
            for ((chunk, cipherFile, header) in chunkHeaders) {
                val chunkStart = globalCursor
                val chunkEnd = globalCursor + header.plaintextLength - 1L
                globalCursor += header.plaintextLength

                if (chunkEnd < clampedStart) continue
                if (chunkStart > clampedEnd) break

                val localStart = maxOf(0L, clampedStart - chunkStart)
                val localEnd = minOf(header.plaintextLength - 1L, clampedEnd - chunkStart)

                val firstSeg = (localStart / header.segmentSize).toInt()
                val lastSeg = (localEnd / header.segmentSize).toInt()

                for (segIdx in firstSeg..lastSeg) {
                    val segPlain = PdrvObjectCipher.decryptSingleSegment(
                        cipherFile = cipherFile,
                        fileKey = fileKey,
                        segmentIndex = segIdx
                    )
                    val segGlobalStart = segIdx.toLong() * header.segmentSize
                    val copyFrom = maxOf(0L, localStart - segGlobalStart).toInt()
                    val copyToExclusive = minOf(segPlain.size.toLong(), localEnd - segGlobalStart + 1L).toInt()
                    if (copyToExclusive > copyFrom) {
                        output.write(segPlain, copyFrom, copyToExclusive - copyFrom)
                    }
                }
            }
            output.toByteArray()
        } finally {
            fileKey.close()
        }
    }

    fun clearEncryptedChunkCache() {
        encryptedChunkCacheDir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun loadChunkLayout(
        versionId: String,
        chunks: List<Chunks>
    ): List<Triple<Chunks, File, ObjectHeader>> {
        val result = ArrayList<Triple<Chunks, File, ObjectHeader>>(chunks.size)
        for (chunk in chunks) {
            val cachedCipher = File(encryptedChunkCacheDir, "${versionId}_chunk_${chunk.chunk_index}.pdrv")
            if (!cachedCipher.isFile || cachedCipher.length() != chunk.cipher_size) {
                val tmp = File(encryptedChunkCacheDir, "${cachedCipher.name}.dl")
                gateway.downloadDocumentByMessageId(chatId, chunk.message_id, tmp.absolutePath)
                if (cachedCipher.exists()) cachedCipher.delete()
                check(tmp.renameTo(cachedCipher)) { "Failed to cache encrypted chunk ${chunk.chunk_index}" }
            }
            val header = RandomAccessFile(cachedCipher, "r").use { raf ->
                val raw = ByteArray(ObjectHeader.HEADER_BYTES)
                raf.readFully(raw)
                ObjectHeader.decode(raw)
            }
            result.add(Triple(chunk, cachedCipher, header))
        }
        return result
    }

    companion object {
        const val DEFAULT_CHUNK_PLAIN_BYTES: Long = 64L * 1024L * 1024L
    }
}
