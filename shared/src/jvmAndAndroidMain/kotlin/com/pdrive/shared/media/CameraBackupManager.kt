package com.pdrive.shared.media

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.transfer.TransferEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class CameraMediaCandidate(
    val mediaUri: String,
    val sourceFile: File,
    val mime: String,
    val modifiedMillis: Long = sourceFile.lastModified(),
    val sizeBytes: Long = sourceFile.length()
)

data class CameraBackupScanSummary(
    val scanned: Int,
    val queuedForUpload: Int,
    val skippedAlreadyBackedUp: Int,
    val skippedDuplicateContent: Int,
    val backupFolderId: String
)

/**
 * Deduplicated Camera Backup coordinator (Blueprint Phase 6).
 *
 * - Ensures a "Camera Uploads" folder exists in the Drive index.
 * - Computes keyed HMAC-SHA256 using the vault's derived content-HMAC subkey so duplicate
 *   photos/videos are skipped without exposing plaintext SHA-256 hashes.
 * - Tracks backed-up media URIs in the encrypted `backup_items` SQLCipher table.
 */
class CameraBackupManager(
    private val index: DriveIndexRepository,
    private val engine: TransferEngine,
    private val masterKey: VaultMasterKey,
    private val vaultId: String,
    private val backupFolderName: String = DEFAULT_BACKUP_FOLDER_NAME
) {
    companion object {
        const val DEFAULT_BACKUP_FOLDER_NAME = "Camera Uploads"
    }

    suspend fun ensureBackupFolder(): String {
        val existing = index.listChildren(null).firstOrNull {
            it.type == "folder" && it.name.equals(backupFolderName, ignoreCase = true)
        }
        if (existing != null) return existing.id

        val folderId = UUID.randomUUID().toString()
        engine.publishAndApplyJournal(
            JournalOperation.CreateFolder(
                nodeId = folderId,
                parentId = null,
                name = backupFolderName,
                createdMillis = System.currentTimeMillis()
            )
        )
        return folderId
    }

    suspend fun scanAndEnqueue(candidates: List<CameraMediaCandidate>): CameraBackupScanSummary =
        withContext(Dispatchers.IO) {
            val folderId = ensureBackupFolder()
            var queued = 0
            var skippedUri = 0
            var skippedDup = 0

            val hmacKey = VaultKeyManager.deriveContentHmacKey(masterKey, vaultId)
            try {
                for (item in candidates) {
                    if (!item.sourceFile.isFile || !item.sourceFile.canRead()) continue

                    // Fast path: already recorded with identical URI, size, and mtime
                    val prevByUri = index.getBackupItemByUri(item.mediaUri)
                    if (prevByUri != null &&
                        prevByUri.size == item.sizeBytes &&
                        prevByUri.modified == item.modifiedMillis
                    ) {
                        skippedUri++
                        continue
                    }

                    val contentHmac = item.sourceFile.inputStream().buffered().use { stream ->
                        CryptoPrimitives.hmacSha256Stream(hmacKey, stream)
                    }

                    // Deduplicate across URIs/renames using keyed content HMAC
                    val existingBackup = index.getBackupItemByHmac(contentHmac)
                    val existingVersion = index.findDuplicateByContentHmac(contentHmac)
                    if (existingBackup != null || existingVersion != null) {
                        val linkedNodeId = existingBackup?.node_id ?: existingVersion?.node_id
                        index.upsertBackupItem(
                            mediaUri = item.mediaUri,
                            modified = item.modifiedMillis,
                            size = item.sizeBytes,
                            contentHmac = contentHmac,
                            nodeId = linkedNodeId
                        )
                        skippedDup++
                        continue
                    }

                    val result = engine.enqueueUpload(
                        sourceFile = item.sourceFile,
                        parentId = folderId,
                        mime = item.mime,
                        skipIfDuplicate = true
                    )
                    when (result) {
                        is com.pdrive.shared.transfer.EnqueueResult.DuplicateFound -> {
                            index.upsertBackupItem(
                                mediaUri = item.mediaUri,
                                modified = item.modifiedMillis,
                                size = item.sizeBytes,
                                contentHmac = contentHmac,
                                nodeId = result.existingNodeId
                            )
                            skippedDup++
                        }
                        is com.pdrive.shared.transfer.EnqueueResult.Queued -> {
                            index.upsertBackupItem(
                                mediaUri = item.mediaUri,
                                modified = item.modifiedMillis,
                                size = item.sizeBytes,
                                contentHmac = contentHmac,
                                nodeId = result.duplicateNodeId
                            )
                            queued++
                        }
                    }
                }
            } finally {
                hmacKey.zeroize()
            }

            CameraBackupScanSummary(
                scanned = candidates.size,
                queuedForUpload = queued,
                skippedAlreadyBackedUp = skippedUri,
                skippedDuplicateContent = skippedDup,
                backupFolderId = folderId
            )
        }
}
