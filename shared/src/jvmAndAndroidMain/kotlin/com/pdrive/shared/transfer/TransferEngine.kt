package com.pdrive.shared.transfer

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.FileKey
import com.pdrive.shared.crypto.ObjectHeader
import com.pdrive.shared.crypto.ObjectType
import com.pdrive.shared.crypto.PdrvObjectCipher
import com.pdrive.shared.crypto.TamperDetectedException
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import com.pdrive.shared.index.ChunkRecord
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.IndexSnapshotPayload
import com.pdrive.shared.index.JournalEntryPayload
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.storage.CaptionType
import com.pdrive.shared.storage.TelegramFloodWaitException
import com.pdrive.shared.storage.TelegramGateway
import com.pdrive.shared.storage.TransferProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * Core transfer, chunking, crash-resume, journal publishing, and snapshot engine (Phase 2).
 *
 * Enforces every Blueprint reliability & security rule:
 * - Default 64 MiB chunks (configurable for tests), 1 MiB authenticated segments inside each chunk.
 * - Serialized uploads (1 active upload at a time by default via [uploadMutex]).
 * - Free disk space check before encrypting a temp chunk; temp chunk deleted immediately after upload.
 * - Crash-safe resume: confirmed chunk message IDs are persisted after EVERY chunk.
 * - If source file changed mid-upload, discards old progress and starts fresh with a new fileId & FileKey.
 * - A file appears in the index ONLY after ALL chunks succeed and the encrypted journal entry is published.
 * - Flood-wait backoff: records retry_at on TelegramFloodWaitException and transitions transfer to "waiting".
 * - Publishes & pins an encrypted full-index snapshot every [snapshotInterval] journal entries (default 500).
 * - Downloads verify cipher_hash, every segment GCM tag, and final content_hmac; deletes temp file on ANY error.
 */
class TransferEngine(
    private val gateway: TelegramGateway,
    private val index: DriveIndexRepository,
    private val masterKey: VaultMasterKey,
    private val vaultId: String,
    private val chatId: Long,
    private val tempDir: File,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    private val segmentSizeBytes: Int = ObjectHeader.DEFAULT_SEGMENT_SIZE,
    private val snapshotInterval: Int = DEFAULT_SNAPSHOT_INTERVAL,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val uploadMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val b64 = Base64.getEncoder()
    private val b64Dec = Base64.getDecoder()

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES: Long = 64L * 1024L * 1024L // 64 MiB
        const val DEFAULT_SNAPSHOT_INTERVAL: Int = 500
        private const val DISK_SAFETY_MARGIN_BYTES: Long = 16L * 1024L * 1024L // 16 MiB headroom
    }

    init {
        tempDir.mkdirs()
    }

    /**
     * Enqueues a local file for chunked encrypted upload.
     * Computes keyed content_hmac first to detect existing non-trashed duplicates.
     */
    suspend fun enqueueUpload(
        sourceFile: File,
        parentId: String?,
        targetName: String = sourceFile.name,
        mime: String? = null,
        skipIfDuplicate: Boolean = false
    ): EnqueueResult = withContext(Dispatchers.IO) {
        require(sourceFile.isFile) { "Source file does not exist" }

        val contentHmac = computeContentHmac(sourceFile)
        val duplicate = index.findDuplicateByContentHmac(contentHmac)
        if (skipIfDuplicate && duplicate != null) {
            return@withContext EnqueueResult.DuplicateFound(existingNodeId = duplicate.node_id)
        }

        val transferId = UUID.randomUUID().toString()
        val versionId = UUID.randomUUID().toString()
        val fileId = CryptoPrimitives.randomBytes(ObjectHeader.FILE_ID_BYTES)
        val fileKey = VaultKeyManager.generateFileKey()
        val wrappedFileKey = try {
            VaultKeyManager.wrapFileKey(masterKey, fileId, versionId, fileKey)
        } finally {
            fileKey.close()
        }

        val totalBytes = sourceFile.length()
        val chunkCount = if (totalBytes == 0L) 1L else (totalBytes + chunkSizeBytes - 1L) / chunkSizeBytes

        index.upsertTransfer(
            Transfers(
                id = transferId,
                direction = "upload",
                source = sourceFile.absolutePath,
                target_parent_id = parentId,
                target_name = targetName,
                mime = mime,
                file_id = fileId,
                version_id = versionId,
                wrapped_file_key = wrappedFileKey,
                content_hmac = contentHmac,
                total_bytes = totalBytes,
                chunk_size = chunkSizeBytes,
                chunk_count = chunkCount,
                next_chunk_index = 0L,
                state = "queued",
                done_bytes = 0L,
                retry_at = null,
                error = null,
                created = nowProvider()
            )
        )

        EnqueueResult.Queued(
            transferId = transferId,
            duplicateNodeId = duplicate?.node_id
        )
    }

    /**
     * Processes the next runnable queued/uploading/waiting transfer (serialized: 1 upload at a time).
     * Returns null if no runnable transfer is currently ready.
     */
    suspend fun processNextTransfer(
        onProgress: (transferId: String, progress: TransferProgress) -> Unit = { _, _ -> }
    ): TransferOutcome? = uploadMutex.withLock {
        val transfer = index.getNextRunnableTransfer(nowProvider()) ?: return null
        return executeUploadTransfer(transfer, onProgress)
    }

    private suspend fun executeUploadTransfer(
        initialTransfer: Transfers,
        onProgress: (String, TransferProgress) -> Unit
    ): TransferOutcome = withContext(Dispatchers.IO) {
        var transfer = initialTransfer
        val sourceFile = File(transfer.source)
        if (!sourceFile.isFile) {
            index.updateTransferState(
                id = transfer.id,
                nextChunkIndex = transfer.next_chunk_index,
                doneBytes = transfer.done_bytes,
                state = "failed",
                error = "Source file is missing"
            )
            return@withContext TransferOutcome.Failed(transfer.id, "Source file is missing")
        }

        // Blueprint p.5: "A changed source file gets a new file ID and key; never continue an old upload with new content."
        val currentHmac = computeContentHmac(sourceFile)
        val savedHmac = transfer.content_hmac
        if (savedHmac == null || !MessageDigest.isEqual(savedHmac, currentHmac) || sourceFile.length() != transfer.total_bytes) {
            index.clearTransferChunks(transfer.id)
            val newFileId = CryptoPrimitives.randomBytes(ObjectHeader.FILE_ID_BYTES)
            val newVersionId = UUID.randomUUID().toString()
            val newKey = VaultKeyManager.generateFileKey()
            val newWrappedKey = try {
                VaultKeyManager.wrapFileKey(masterKey, newFileId, newVersionId, newKey)
            } finally {
                newKey.close()
            }
            val newTotal = sourceFile.length()
            val newChunkCount = if (newTotal == 0L) 1L else (newTotal + transfer.chunk_size - 1L) / transfer.chunk_size
            transfer = transfer.copy(
                file_id = newFileId,
                version_id = newVersionId,
                wrapped_file_key = newWrappedKey,
                content_hmac = currentHmac,
                total_bytes = newTotal,
                chunk_count = newChunkCount,
                next_chunk_index = 0L,
                done_bytes = 0L,
                state = "uploading",
                retry_at = null,
                error = null
            )
            index.upsertTransfer(transfer)
        } else {
            index.updateTransferState(
                id = transfer.id,
                nextChunkIndex = transfer.next_chunk_index,
                doneBytes = transfer.done_bytes,
                state = "uploading"
            )
        }

        val fileId = transfer.file_id ?: error("Missing file_id on transfer")
        val versionId = transfer.version_id ?: error("Missing version_id on transfer")
        val wrappedFileKey = transfer.wrapped_file_key ?: error("Missing wrapped_file_key on transfer")
        val chunkCount = transfer.chunk_count.toInt()
        val chunkSize = transfer.chunk_size

        val fileKey = VaultKeyManager.unwrapFileKey(masterKey, fileId, versionId, wrappedFileKey)
        try {
            var doneBytes = transfer.done_bytes

            for (chunkIdx in transfer.next_chunk_index.toInt() until chunkCount) {
                val offset = chunkIdx.toLong() * chunkSize
                val plainLen = if (transfer.total_bytes == 0L) {
                    0L
                } else {
                    minOf(chunkSize, transfer.total_bytes - offset)
                }

                // Blueprint p.9: Check free disk space before encrypting temp chunk
                val requiredBytes = plainLen + DISK_SAFETY_MARGIN_BYTES
                if (tempDir.usableSpace < requiredBytes) {
                    val err = "Insufficient disk space to encrypt temporary chunk"
                    index.updateTransferState(transfer.id, chunkIdx.toLong(), doneBytes, "failed", error = err)
                    return@withContext TransferOutcome.Failed(transfer.id, err)
                }

                val tempChunkFile = File(tempDir, "enc_${UUID.randomUUID()}.pdrv")
                try {
                    val header = ObjectHeader(
                        objectType = ObjectType.FILE_CHUNK,
                        fileId = fileId,
                        chunkIndex = chunkIdx,
                        chunkCount = chunkCount,
                        segmentSize = segmentSizeBytes,
                        plaintextLength = plainLen
                    )

                    FileInputStream(sourceFile).use { fis ->
                        if (offset > 0L) skipFully(fis, offset)
                        FileOutputStream(tempChunkFile).use { fos ->
                            PdrvObjectCipher.encryptChunk(fis, fos, fileKey, header)
                        }
                    }

                    val cipherHash = sha256File(tempChunkFile)
                    val cipherSize = tempChunkFile.length()

                    var lastProgressPersistMs = 0L
                    val confirmed = gateway.uploadDocument(
                        chatId = chatId,
                        localFilePath = tempChunkFile.absolutePath,
                        captionType = CaptionType.OBJECT
                    ) { chunkProg ->
                        val estimatedPlain = if (cipherSize > 0L) {
                            (plainLen * chunkProg.transferredBytes) / cipherSize
                        } else {
                            0L
                        }.coerceIn(0L, plainLen)
                        val totalDone = (doneBytes + estimatedPlain).coerceAtMost(transfer.total_bytes)
                        val nowMs = nowProvider()
                        if (nowMs - lastProgressPersistMs >= 300L || chunkProg.transferredBytes >= chunkProg.totalBytes) {
                            lastProgressPersistMs = nowMs
                            index.updateTransferState(
                                id = transfer.id,
                                nextChunkIndex = chunkIdx.toLong(),
                                doneBytes = totalDone,
                                state = "uploading"
                            )
                            onProgress(
                                transfer.id,
                                TransferProgress(
                                    transferredBytes = totalDone,
                                    totalBytes = transfer.total_bytes
                                )
                            )
                        }
                    }

                    // Persist confirmed chunk immediately in transfer_chunks (FK references transfers.id, which
                    // already exists!) so crash/restart resumes cleanly without violating versions.id FK.
                    index.saveTransferChunk(
                        transferId = transfer.id,
                        chunkIndex = chunkIdx,
                        messageId = confirmed.finalMessageId,
                        cipherSize = cipherSize,
                        cipherHash = cipherHash
                    )
                    doneBytes += plainLen
                    index.updateTransferState(
                        id = transfer.id,
                        nextChunkIndex = (chunkIdx + 1).toLong(),
                        doneBytes = doneBytes,
                        state = "uploading"
                    )
                    onProgress(transfer.id, TransferProgress(doneBytes, transfer.total_bytes))
                } catch (ce: CancellationException) {
                    // Pausing cancels the active chunk coroutine cleanly while preserving all confirmed chunks!
                    index.updateTransferState(
                        id = transfer.id,
                        nextChunkIndex = chunkIdx.toLong(),
                        doneBytes = doneBytes,
                        state = "paused",
                        retryAt = null,
                        error = null
                    )
                    throw ce
                } catch (flood: TelegramFloodWaitException) {
                    val retryAt = nowProvider() + flood.retryAfterSeconds * 1000L
                    index.updateTransferState(
                        id = transfer.id,
                        nextChunkIndex = chunkIdx.toLong(),
                        doneBytes = doneBytes,
                        state = "waiting",
                        retryAt = retryAt,
                        error = "Waiting ${flood.retryAfterSeconds}s (Telegram rate limit)"
                    )
                    return@withContext TransferOutcome.WaitingFlood(transfer.id, flood.retryAfterSeconds, retryAt)
                } catch (e: Exception) {
                    index.updateTransferState(
                        id = transfer.id,
                        nextChunkIndex = chunkIdx.toLong(),
                        doneBytes = doneBytes,
                        state = "failed",
                        error = e.message ?: "Chunk upload failed"
                    )
                    return@withContext TransferOutcome.Failed(transfer.id, e.message ?: "Chunk upload failed")
                } finally {
                    // Always delete temporary encrypted chunk immediately
                    tempChunkFile.delete()
                }
            }

            // ONLY after ALL chunks succeed: publish one encrypted AddFile journal entry
            val confirmedChunks = index.getTransferChunks(transfer.id).map {
                ChunkRecord(
                    chunkIndex = it.chunk_index.toInt(),
                    messageId = it.message_id,
                    cipherSize = it.cipher_size,
                    cipherHashBase64 = b64.encodeToString(it.cipher_hash)
                )
            }
            require(confirmedChunks.size == chunkCount) {
                "Confirmed chunk count mismatch (${confirmedChunks.size} != $chunkCount)"
            }

            val nodeId = UUID.randomUUID().toString()
            val op = JournalOperation.AddFile(
                nodeId = nodeId,
                parentId = transfer.target_parent_id,
                name = transfer.target_name ?: sourceFile.name,
                sizeBytes = transfer.total_bytes,
                mime = transfer.mime,
                versionId = versionId,
                fileIdBase64 = b64.encodeToString(fileId),
                wrappedFileKeyBase64 = b64.encodeToString(wrappedFileKey),
                contentHmacBase64 = b64.encodeToString(currentHmac),
                chunks = confirmedChunks,
                createdMillis = nowProvider()
            )
            publishAndApplyJournal(op)
            index.clearTransferChunks(transfer.id)

            index.updateTransferState(
                id = transfer.id,
                nextChunkIndex = chunkCount.toLong(),
                doneBytes = transfer.total_bytes,
                state = "done"
            )
            TransferOutcome.Completed(transferId = transfer.id, nodeId = nodeId)
        } finally {
            fileKey.close()
        }
    }

    /**
     * Downloads a file by nodeId, verifies every chunk's cipher_hash, every 1 MiB segment GCM tag,
     * and the final content_hmac before atomically renaming the temporary file to [destinationFile].
     * On ANY failure, deletes temporary files so NO partial plaintext is ever left behind.
     */
    suspend fun downloadFile(
        nodeId: String,
        destinationFile: File,
        onProgress: (TransferProgress) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val node = index.getNode(nodeId) ?: error("Node not found: $nodeId")
        val version = index.getLatestVersion(nodeId) ?: error("No version found for node: $nodeId")
        val chunks = index.getChunksForVersion(version.id)
        require(chunks.size == version.chunk_count.toInt()) { "Missing chunks in local index for $nodeId" }

        val fileKey = VaultKeyManager.unwrapFileKey(masterKey, version.file_id, version.id, version.wrapped_file_key)
        val tempPlain = File(tempDir, "dec_${UUID.randomUUID()}.tmp")

        try {
            var downloadedPlain = 0L
            FileOutputStream(tempPlain).use { plainOut ->
                for (chunk in chunks) {
                    val tempCipher = File(tempDir, "dl_${UUID.randomUUID()}.pdrv")
                    try {
                        gateway.downloadDocumentByMessageId(
                            chatId = chatId,
                            messageId = chunk.message_id,
                            destinationPath = tempCipher.absolutePath
                        )

                        // 1. Verify ciphertext SHA-256 matches recorded cipher_hash
                        val actualCipherHash = sha256File(tempCipher)
                        if (!MessageDigest.isEqual(actualCipherHash, chunk.cipher_hash)) {
                            throw TamperDetectedException("Chunk ${chunk.chunk_index} ciphertext hash mismatch")
                        }

                        // 2. Decrypt & verify every GCM tag + expected fileId/chunkIndex/chunkCount
                        FileInputStream(tempCipher).use { cipherIn ->
                            val header = PdrvObjectCipher.decryptChunk(
                                input = cipherIn,
                                output = plainOut,
                                fileKey = fileKey,
                                expectedFileId = version.file_id,
                                expectedChunkIndex = chunk.chunk_index.toInt(),
                                expectedChunkCount = version.chunk_count.toInt(),
                                expectedObjectType = ObjectType.FILE_CHUNK
                            )
                            downloadedPlain += header.plaintextLength
                            onProgress(TransferProgress(downloadedPlain, node.size))
                        }
                    } finally {
                        tempCipher.delete()
                    }
                }
            }

            // 3. Verify final full-file content HMAC
            val actualContentHmac = computeContentHmac(tempPlain)
            if (!MessageDigest.isEqual(actualContentHmac, version.content_hmac)) {
                throw TamperDetectedException("Final decrypted file HMAC mismatch")
            }

            // 4. Atomically move verified plaintext to final destination
            destinationFile.parentFile?.mkdirs()
            Files.move(tempPlain.toPath(), destinationFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            destinationFile
        } catch (e: Exception) {
            tempPlain.delete()
            throw e
        } finally {
            fileKey.close()
        }
    }

    /**
     * Encrypts and publishes a journal operation to the private Telegram channel with caption "journal",
     * applies it locally, and uploads + pins a full index snapshot every [snapshotInterval] entries.
     */
    suspend fun publishAndApplyJournal(operation: JournalOperation): Long = withContext(Dispatchers.IO) {
        val entry = JournalEntryPayload(
            opId = UUID.randomUUID().toString(),
            timestampMillis = nowProvider(),
            operation = operation
        )
        val payloadBytes = json.encodeToString(entry).toByteArray(Charsets.UTF_8)
        val journalKey = VaultKeyManager.deriveJournalKey(masterKey, vaultId)
        val tempFile = File(tempDir, "jnl_${UUID.randomUUID()}.pdrv")

        try {
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = payloadBytes,
                fileKey = journalKey,
                objectType = ObjectType.JOURNAL_ENTRY,
                fileId = CryptoPrimitives.randomBytes(ObjectHeader.FILE_ID_BYTES),
                segmentSize = segmentSizeBytes
            )
            tempFile.writeBytes(encrypted)
            val confirmed = gateway.uploadDocument(chatId, tempFile.absolutePath, CaptionType.JOURNAL)
            index.applyJournalEntry(confirmed.finalMessageId, entry)

            // Note: do NOT advance last_synced_message_id here. Another device may have published a
            // journal entry with a lower messageId that we have not fetched yet; only syncJournalFromChannel()
            // and rebuildIndex() advance last_synced_message_id sequentially with zero gaps.
            val entriesSinceSnapshot = index.getEntriesSinceSnapshot() + 1
            if (entriesSinceSnapshot >= snapshotInterval) {
                publishPinnedSnapshot()
                index.setEntriesSinceSnapshot(0)
            } else {
                index.setEntriesSinceSnapshot(entriesSinceSnapshot)
            }

            confirmed.finalMessageId
        } finally {
            journalKey.close()
            tempFile.delete()
        }
    }

    /**
     * Encrypts the full local index snapshot, uploads it with caption "snapshot", and pins it.
     */
    suspend fun publishPinnedSnapshot(): Long = withContext(Dispatchers.IO) {
        val snapshot = index.exportSnapshot(vaultId, nowProvider())
        val payloadBytes = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        val journalKey = VaultKeyManager.deriveJournalKey(masterKey, vaultId)
        val tempFile = File(tempDir, "snap_${UUID.randomUUID()}.pdrv")

        try {
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = payloadBytes,
                fileKey = journalKey,
                objectType = ObjectType.INDEX_SNAPSHOT,
                fileId = CryptoPrimitives.randomBytes(ObjectHeader.FILE_ID_BYTES),
                segmentSize = segmentSizeBytes
            )
            tempFile.writeBytes(encrypted)
            val confirmed = gateway.uploadDocument(chatId, tempFile.absolutePath, CaptionType.SNAPSHOT)
            gateway.pinMessage(chatId, confirmed.finalMessageId)
            confirmed.finalMessageId
        } finally {
            journalKey.close()
            tempFile.delete()
        }
    }

    /**
     * Fetches and applies any journal entries posted to the private channel after our last applied message_id,
     * strictly in ascending Telegram message_id order.
     */
    suspend fun syncJournalFromChannel(): Int = withContext(Dispatchers.IO) {
        val lastSynced = index.getLastSyncedMessageId()
        val messages = gateway.listMessagesAfter(chatId, lastSynced, CaptionType.JOURNAL)
        if (messages.isEmpty()) return@withContext 0

        val journalKey = VaultKeyManager.deriveJournalKey(masterKey, vaultId)
        var appliedCount = 0
        var highestSeen = lastSynced
        try {
            for (msg in messages) {
                val tempCipher = File(tempDir, "sync_${UUID.randomUUID()}.pdrv")
                try {
                    gateway.downloadDocumentByMessageId(chatId, msg.messageId, tempCipher.absolutePath)
                    val (_, plaintext) = PdrvObjectCipher.decryptBytes(
                        ciphertext = tempCipher.readBytes(),
                        fileKey = journalKey,
                        expectedObjectType = ObjectType.JOURNAL_ENTRY
                    )
                    val entry = json.decodeFromString<JournalEntryPayload>(String(plaintext, Charsets.UTF_8))
                    if (index.applyJournalEntry(msg.messageId, entry)) {
                        appliedCount++
                    }
                    if (msg.messageId > highestSeen) {
                        highestSeen = msg.messageId
                    }
                } finally {
                    tempCipher.delete()
                }
            }
            if (highestSeen > lastSynced) {
                index.setLastSyncedMessageId(highestSeen)
            }
            appliedCount
        } finally {
            journalKey.close()
        }
    }

    fun nextWaitingRetryAtMillis(): Long? = index.getNextWaitingRetryAt()

    fun retryTransfer(transferId: String) {
        index.requeueTransfer(transferId)
    }

    fun retryAllFailedTransfers() {
        index.requeueAllFailedTransfers()
    }

    fun pauseTransfer(transferId: String) {
        index.pauseTransfer(transferId)
    }

    fun resumeTransfer(transferId: String) {
        index.resumeTransfer(transferId)
    }

    fun pauseAllTransfers() {
        index.pauseAllActiveTransfers()
    }

    fun resumeAllTransfers() {
        index.resumeAllPausedTransfers()
    }

    fun resetStuckUploadingTransfers() {
        index.resetStuckUploadingTransfers()
    }

    fun cancelTransfer(transferId: String) {
        val transfer = index.getTransfer(transferId) ?: return
        if (transfer.state == "done") return
        index.clearTransferChunks(transferId)
        index.deleteTransfer(transferId)
    }

    fun clearCompletedTransfers() {
        index.clearCompletedTransfers()
    }

    private fun computeContentHmac(file: File): ByteArray {
        val hmacKey = VaultKeyManager.deriveContentHmacKey(masterKey, vaultId)
        return try {
            FileInputStream(file).use { fis ->
                CryptoPrimitives.hmacSha256Stream(hmacKey, fis)
            }
        } finally {
            hmacKey.zeroize()
        }
    }

    private fun sha256File(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest()
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() == -1) break
                remaining--
            }
        }
    }
}

sealed interface EnqueueResult {
    data class Queued(val transferId: String, val duplicateNodeId: String? = null) : EnqueueResult
    data class DuplicateFound(val existingNodeId: String) : EnqueueResult
}

sealed interface TransferOutcome {
    data class Completed(val transferId: String, val nodeId: String) : TransferOutcome
    data class WaitingFlood(val transferId: String, val retryAfterSeconds: Int, val retryAtMillis: Long) : TransferOutcome
    data class Failed(val transferId: String, val reason: String) : TransferOutcome
}
