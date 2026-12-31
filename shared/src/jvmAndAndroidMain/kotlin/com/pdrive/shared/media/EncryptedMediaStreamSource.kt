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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val headerCache = ConcurrentHashMap<String, ObjectHeader>()
    private val chunkMutexes = ConcurrentHashMap<String, Mutex>()
    // Bounded in-memory LRU cache (max 4 x 1 MiB segments, zero disk plaintext!) so ExoPlayer's
    // 64 KB sequential reads don't re-decrypt the same 1 MiB AES-256-GCM segment 16 times.
    private val segmentCache = object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > MAX_CACHED_SEGMENTS
    }
    private val _bufferingStatus = MutableStateFlow<String?>(null)
    val bufferingStatus: StateFlow<String?> = _bufferingStatus.asStateFlow()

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
            val output = ByteArrayOutputStream(requestedLength)

            var globalCursor = 0L
            for ((idx, chunk) in chunks.withIndex()) {
                val cacheKey = "${version.id}_${chunk.chunk_index}_${chunk.cipher_size}"
                val cachedHeader = headerCache[cacheKey]
                val cachedCipher = File(encryptedChunkCacheDir, "${version.id}_chunk_${chunk.chunk_index}.pdrv")

                // Fast-skip chunks strictly before clampedStart WITHOUT downloading them first!
                val knownPlainLen = when {
                    cachedHeader != null -> cachedHeader.plaintextLength
                    cachedCipher.isFile && cachedCipher.length() == chunk.cipher_size -> {
                        val h = readHeaderFromFile(cachedCipher)
                        headerCache[cacheKey] = h
                        h.plaintextLength
                    }
                    idx < chunks.lastIndex && chunk.cipher_size == STANDARD_FULL_CHUNK_CIPHER_BYTES -> {
                        DEFAULT_CHUNK_PLAIN_BYTES
                    }
                    else -> null
                }

                if (knownPlainLen != null && globalCursor + knownPlainLen - 1L < clampedStart) {
                    globalCursor += knownPlainLen
                    continue
                }

                // Lazily fetch & cache only the chunk(s) overlapping [clampedStart..clampedEnd]
                ensureChunkDownloaded(version.id, cachedCipher, chunk, chunks.size)
                val header = headerCache[cacheKey] ?: readHeaderFromFile(cachedCipher).also { headerCache[cacheKey] = it }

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
                    val segKey = "${version.id}_${chunk.chunk_index}_$segIdx"
                    val segPlain = synchronized(segmentCache) { segmentCache[segKey] }
                        ?: PdrvObjectCipher.decryptSingleSegment(
                            cipherFile = cachedCipher,
                            fileKey = fileKey,
                            segmentIndex = segIdx
                        ).also { decrypted ->
                            synchronized(segmentCache) { segmentCache[segKey] = decrypted }
                        }
                    val segGlobalStart = segIdx.toLong() * header.segmentSize
                    val copyFrom = maxOf(0L, localStart - segGlobalStart).toInt()
                    val copyToExclusive = minOf(segPlain.size.toLong(), localEnd - segGlobalStart + 1L).toInt()
                    if (copyToExclusive > copyFrom) {
                        output.write(segPlain, copyFrom, copyToExclusive - copyFrom)
                    }
                }
            }
            _bufferingStatus.value = null
            output.toByteArray()
        } finally {
            fileKey.close()
        }
    }

    fun clearEncryptedChunkCache() {
        headerCache.clear()
        synchronized(segmentCache) {
            segmentCache.values.forEach { it.fill(0) }
            segmentCache.clear()
        }
        _bufferingStatus.value = null
        encryptedChunkCacheDir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun ensureChunkDownloaded(
        versionId: String,
        cachedCipher: File,
        chunk: Chunks,
        totalChunks: Int
    ) {
        if (cachedCipher.isFile && cachedCipher.length() == chunk.cipher_size) return
        val lockKey = "${versionId}_${chunk.chunk_index}"
        val mutex = chunkMutexes.computeIfAbsent(lockKey) { Mutex() }
        mutex.withLock {
            if (cachedCipher.isFile && cachedCipher.length() == chunk.cipher_size) return
            val tmp = File(encryptedChunkCacheDir, "${cachedCipher.name}.${UUID.randomUUID()}.dl")
            try {
                _bufferingStatus.value = "Buffering chunk ${chunk.chunk_index + 1}/$totalChunks…"
                gateway.downloadDocumentByMessageId(chatId, chunk.message_id, tmp.absolutePath) { prog ->
                    val total = if (prog.totalBytes > 0L) prog.totalBytes else chunk.cipher_size
                    val pct = if (total > 0L) ((prog.transferredBytes * 100L) / total).toInt().coerceIn(0, 100) else 0
                    val doneMb = prog.transferredBytes / (1024.0 * 1024.0)
                    val totalMb = total / (1024.0 * 1024.0)
                    _bufferingStatus.value = "Buffering chunk ${chunk.chunk_index + 1}/$totalChunks • %.1f / %.1f MB (%d%%)".format(doneMb, totalMb, pct)
                }
                if (cachedCipher.exists()) cachedCipher.delete()
                check(tmp.renameTo(cachedCipher)) { "Failed to cache encrypted chunk ${chunk.chunk_index}" }
            } finally {
                if (tmp.exists()) tmp.delete()
                _bufferingStatus.value = null
            }
        }
    }

    private fun readHeaderFromFile(cipherFile: File): ObjectHeader =
        RandomAccessFile(cipherFile, "r").use { raf ->
            val raw = ByteArray(ObjectHeader.HEADER_BYTES)
            raf.readFully(raw)
            ObjectHeader.decode(raw)
        }

    companion object {
        const val DEFAULT_CHUNK_PLAIN_BYTES: Long = 64L * 1024L * 1024L
        private const val MAX_CACHED_SEGMENTS: Int = 4
        private const val STANDARD_FULL_CHUNK_SEGMENTS: Long =
            DEFAULT_CHUNK_PLAIN_BYTES / ObjectHeader.DEFAULT_SEGMENT_SIZE.toLong()
        private const val STANDARD_FULL_CHUNK_CIPHER_BYTES: Long =
            ObjectHeader.HEADER_BYTES.toLong() +
                STANDARD_FULL_CHUNK_SEGMENTS * (ObjectHeader.NONCE_BYTES + ObjectHeader.TAG_BYTES).toLong() +
                DEFAULT_CHUNK_PLAIN_BYTES
    }
}
