package com.pdrive.shared.index

import com.pdrive.shared.index.db.Chunks
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfer_chunks
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.index.db.Versions
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * Local encrypted SQLCipher index repository.
 * Enforces deterministic journal replay ordered by Telegram channel message_id,
 * conflict-safe sibling naming (duplicate names receive " (2)", " (3)", ...),
 * and full snapshot export/import for fast new-device restore.
 */
class DriveIndexRepository(
    private val db: DriveDatabase
) {
    private val queries = db.driveIndexQueries
    private val b64 = Base64.getEncoder()
    private val b64Dec = Base64.getDecoder()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Applies one journal entry idempotently in channel message_id order.
     * Returns true if newly applied, false if opId was already recorded.
     */
    fun applyJournalEntry(messageId: Long, entry: JournalEntryPayload): Boolean {
        if (queries.selectJournalByOpId(entry.opId).executeAsOneOrNull() != null) {
            return false
        }

        val serialized = json.encodeToString(entry).toByteArray(Charsets.UTF_8)

        db.transaction {
            when (val op = entry.operation) {
                is JournalOperation.CreateFolder -> {
                    val uniqueName = resolveConflictFreeName(op.parentId, op.name, excludeNodeId = op.nodeId)
                    queries.insertNode(
                        id = op.nodeId,
                        parent_id = op.parentId,
                        type = "folder",
                        name = uniqueName,
                        size = 0L,
                        mime = null,
                        created = op.createdMillis,
                        modified = op.createdMillis,
                        starred = 0L,
                        trashed_at = null
                    )
                }

                is JournalOperation.AddFile -> {
                    val uniqueName = resolveConflictFreeName(op.parentId, op.name, excludeNodeId = op.nodeId)
                    queries.insertNode(
                        id = op.nodeId,
                        parent_id = op.parentId,
                        type = "file",
                        name = uniqueName,
                        size = op.sizeBytes,
                        mime = op.mime,
                        created = op.createdMillis,
                        modified = op.createdMillis,
                        starred = 0L,
                        trashed_at = null
                    )
                    queries.insertVersion(
                        id = op.versionId,
                        node_id = op.nodeId,
                        file_id = b64Dec.decode(op.fileIdBase64),
                        wrapped_file_key = b64Dec.decode(op.wrappedFileKeyBase64),
                        content_hmac = b64Dec.decode(op.contentHmacBase64),
                        chunk_count = op.chunks.size.toLong(),
                        created = op.createdMillis
                    )
                    for (chunk in op.chunks) {
                        queries.insertChunk(
                            version_id = op.versionId,
                            chunk_index = chunk.chunkIndex.toLong(),
                            message_id = chunk.messageId,
                            cipher_size = chunk.cipherSize,
                            cipher_hash = b64Dec.decode(chunk.cipherHashBase64)
                        )
                    }
                }

                is JournalOperation.RenameNode -> {
                    val existing = queries.selectNodeById(op.nodeId).executeAsOneOrNull()
                    if (existing != null) {
                        val uniqueName = resolveConflictFreeName(existing.parent_id, op.newName, excludeNodeId = op.nodeId)
                        queries.updateNodeName(name = uniqueName, modified = op.modifiedMillis, id = op.nodeId)
                    }
                }

                is JournalOperation.MoveNode -> {
                    val existing = queries.selectNodeById(op.nodeId).executeAsOneOrNull()
                    if (existing != null) {
                        val uniqueName = resolveConflictFreeName(op.newParentId, existing.name, excludeNodeId = op.nodeId)
                        queries.updateNodeParent(parent_id = op.newParentId, modified = op.modifiedMillis, id = op.nodeId)
                        if (uniqueName != existing.name) {
                            queries.updateNodeName(name = uniqueName, modified = op.modifiedMillis, id = op.nodeId)
                        }
                    }
                }

                is JournalOperation.SetStarred -> {
                    queries.updateNodeStarred(
                        starred = if (op.starred) 1L else 0L,
                        modified = op.modifiedMillis,
                        id = op.nodeId
                    )
                }

                is JournalOperation.TrashNode -> {
                    queries.updateNodeTrashedAt(
                        trashed_at = op.trashedAtMillis,
                        modified = op.trashedAtMillis,
                        id = op.nodeId
                    )
                }

                is JournalOperation.RestoreNode -> {
                    val existing = queries.selectNodeById(op.nodeId).executeAsOneOrNull()
                    if (existing != null) {
                        val uniqueName = resolveConflictFreeName(existing.parent_id, existing.name, excludeNodeId = op.nodeId)
                        queries.updateNodeTrashedAt(trashed_at = null, modified = op.modifiedMillis, id = op.nodeId)
                        if (uniqueName != existing.name) {
                            queries.updateNodeName(name = uniqueName, modified = op.modifiedMillis, id = op.nodeId)
                        }
                    }
                }

                is JournalOperation.PermanentDeleteNode -> {
                    val subtreeIds = collectSubtreeIds(op.nodeId)
                    for (id in subtreeIds) {
                        queries.deleteChunksForNode(id)
                        queries.deleteVersionsForNode(id)
                        queries.deleteNodeById(id)
                    }
                }
            }

            queries.insertJournalEntry(
                op_id = entry.opId,
                message_id = messageId,
                operation = serialized,
                applied = 1L
            )
        }

        return true
    }

    /**
     * Resolves duplicate sibling names deterministically (e.g., "notes.pdf" -> "notes (2).pdf").
     */
    internal fun resolveConflictFreeName(parentId: String?, desiredName: String, excludeNodeId: String? = null): String {
        val existing = queries.selectSiblingByName(parentId = parentId, name = desiredName).executeAsList()
        if (existing.none { it.id != excludeNodeId }) {
            return desiredName
        }

        val dotIdx = desiredName.lastIndexOf('.')
        val (stem, ext) = if (dotIdx > 0 && dotIdx < desiredName.length - 1) {
            desiredName.substring(0, dotIdx) to desiredName.substring(dotIdx)
        } else {
            desiredName to ""
        }

        var suffix = 2
        while (true) {
            val candidate = "$stem ($suffix)$ext"
            val conflict = queries.selectSiblingByName(parentId = parentId, name = candidate).executeAsList()
            if (conflict.none { it.id != excludeNodeId }) {
                return candidate
            }
            suffix++
        }
    }

    fun exportSnapshot(vaultId: String, nowMillis: Long = System.currentTimeMillis()): IndexSnapshotPayload {
        val nodes = queries.selectAllNodes().executeAsList().map {
            SnapshotNode(
                id = it.id,
                parentId = it.parent_id,
                type = it.type,
                name = it.name,
                size = it.size,
                mime = it.mime,
                created = it.created,
                modified = it.modified,
                starred = it.starred != 0L,
                trashedAt = it.trashed_at
            )
        }
        val versions = queries.selectAllVersions().executeAsList().map {
            SnapshotVersion(
                id = it.id,
                nodeId = it.node_id,
                fileIdBase64 = b64.encodeToString(it.file_id),
                wrappedFileKeyBase64 = b64.encodeToString(it.wrapped_file_key),
                contentHmacBase64 = b64.encodeToString(it.content_hmac),
                chunkCount = it.chunk_count.toInt(),
                created = it.created
            )
        }
        val chunks = queries.selectAllChunks().executeAsList().map {
            SnapshotChunk(
                versionId = it.version_id,
                chunkIndex = it.chunk_index.toInt(),
                messageId = it.message_id,
                cipherSize = it.cipher_size,
                cipherHashBase64 = b64.encodeToString(it.cipher_hash)
            )
        }
        return IndexSnapshotPayload(
            vaultId = vaultId,
            formatVersion = 2,
            lastMessageId = getLastSyncedMessageId(),
            createdMillis = nowMillis,
            nodes = nodes,
            versions = versions,
            chunks = chunks
        )
    }

    fun importSnapshot(snapshot: IndexSnapshotPayload) {
        db.transaction {
            queries.clearAllIndexTables()
            for (n in snapshot.nodes) {
                queries.insertNode(
                    id = n.id,
                    parent_id = n.parentId,
                    type = n.type,
                    name = n.name,
                    size = n.size,
                    mime = n.mime,
                    created = n.created,
                    modified = n.modified,
                    starred = if (n.starred) 1L else 0L,
                    trashed_at = n.trashedAt
                )
            }
            for (v in snapshot.versions) {
                queries.insertVersion(
                    id = v.id,
                    node_id = v.nodeId,
                    file_id = b64Dec.decode(v.fileIdBase64),
                    wrapped_file_key = b64Dec.decode(v.wrappedFileKeyBase64),
                    content_hmac = b64Dec.decode(v.contentHmacBase64),
                    chunk_count = v.chunkCount.toLong(),
                    created = v.created
                )
            }
            for (c in snapshot.chunks) {
                queries.insertChunk(
                    version_id = c.versionId,
                    chunk_index = c.chunkIndex.toLong(),
                    message_id = c.messageId,
                    cipher_size = c.cipherSize,
                    cipher_hash = b64Dec.decode(c.cipherHashBase64)
                )
            }
            queries.putVaultMeta("last_synced_message_id", snapshot.lastMessageId.toString())
            queries.putVaultMeta("entries_since_snapshot", "0")
        }
    }

    internal fun replaceIndex(snapshot: IndexSnapshotPayload, replay: List<Pair<Long, JournalEntryPayload>>): Int {
        var applied = 0
        db.transaction {
            importSnapshot(snapshot)
            for ((id, entry) in replay) if (applyJournalEntry(id, entry)) applied++
            replay.lastOrNull()?.let { setLastSyncedMessageId(it.first) }
        }
        return applied
    }

    internal fun versionNode(id: String) = queries.versionNode(id).executeAsOneOrNull()

    // Retain work across restarts in the existing encrypted DB. Never delete live objects.
    private fun scheduleDeletes(ids: List<Long>) {
        for (id in ids.distinct()) queries.putVaultMeta("delete-object:$id", "pending")
    }

    internal fun applyPublished(messageId: Long, entry: JournalEntryPayload) {
        db.transaction {
            val op = entry.operation
            if (op is JournalOperation.PermanentDeleteNode) {
                scheduleDeletes(collectSubtreeIds(op.nodeId).flatMap { getMessageIdsForNode(it) })
            }
            applyJournalEntry(messageId, entry)
        }
    }

    internal fun enqueue(transfer: Transfers, cameraUri: String?, cameraModified: Long) {
        db.transaction {
            upsertTransfer(transfer)
            if (cameraUri != null) queries.putVaultMeta("camera:${transfer.id}", "$cameraModified:$cameraUri")
        }
    }

    internal fun resetChangedUpload(transfer: Transfers, previousCount: Long) {
        db.transaction {
            val old = getTransferChunks(transfer.id)
            if (old.size.toLong() < previousCount) scheduleDeletes(old.map { it.message_id })
            clearTransferChunks(transfer.id)
            queries.removeVaultMeta("camera:${transfer.id}")
            upsertTransfer(transfer)
        }
    }

    internal fun completeUpload(transfer: Transfers, nodeId: String) {
        db.transaction {
            val record = queries.getVaultMeta("camera:${transfer.id}").executeAsOneOrNull()
            if (record != null && transfer.content_hmac != null) {
                upsertBackupItem(record.substringAfter(':'), record.substringBefore(':').toLong(),
                    transfer.total_bytes, transfer.content_hmac, nodeId)
                queries.removeVaultMeta("camera:${transfer.id}")
            }
            clearTransferChunks(transfer.id)
            updateTransferState(transfer.id, transfer.chunk_count, transfer.total_bytes, "done")
        }
    }

    internal fun discardUpload(id: String, cleanup: Boolean) {
        db.transaction {
            if (cleanup) scheduleDeletes(getTransferChunks(id).map { it.message_id })
            clearTransferChunks(id)
            queries.removeVaultMeta("camera:$id")
            deleteTransfer(id)
        }
    }

    internal fun pendingDeletes() = queries.pendingObjectDeletes().executeAsList()
        .map { it.substringAfter(':').toLong() }
        .filter { queries.isReferenced(it).executeAsOne() == 0L }

    internal fun acknowledgeDeletes(ids: List<Long>) {
        db.transaction { ids.forEach { queries.removeVaultMeta("delete-object:$it") } }
    }

    // Read queries
    fun getNode(nodeId: String): Nodes? = queries.selectNodeById(nodeId).executeAsOneOrNull()
    fun listAllNodes(): List<Nodes> = queries.selectAllNodes().executeAsList()
    fun listChildren(parentId: String?): List<Nodes> = queries.selectChildren(parentId).executeAsList()
    fun listChildrenIncludingTrashed(parentId: String?): List<Nodes> =
        queries.selectChildrenIncludingTrashed(parentId).executeAsList()
    fun listAllFolders(): List<Nodes> = queries.selectAllFolders().executeAsList()
    fun listMediaFiles(): List<Nodes> = queries.selectMediaNodes().executeAsList()
    fun searchByName(query: String): List<Nodes> =
        queries.searchNodesByName(escapeLikePattern(query)).executeAsList()

    /**
     * Collects [rootNodeId] and all descendant node IDs (including trashed items) in bottom-up order,
     * with a cycle guard so corrupted parent links cannot cause infinite loops.
     */
    fun collectSubtreeIds(rootNodeId: String): List<String> {
        val visited = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        queue.add(rootNodeId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) continue
            for (child in listChildrenIncludingTrashed(current)) {
                if (child.id !in visited) {
                    queue.add(child.id)
                }
            }
        }
        return visited.toList().reversed()
    }

    private fun escapeLikePattern(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
    fun listStarred(): List<Nodes> = queries.selectStarredNodes().executeAsList()
    fun listRecent(limit: Long = 30L): List<Nodes> = queries.selectRecentNodes(limit).executeAsList()
    fun listTrashed(): List<Nodes> = queries.selectTrashedNodes().executeAsList().map {
        Nodes(it.id, it.parent_id, it.type, it.name, it.size, it.mime, it.created, it.modified, it.starred, it.trashed_at)
    }
    fun listExpiredTrashed(cutoffMillis: Long): List<Nodes> = queries.selectExpiredTrashedNodes(cutoffMillis).executeAsList().map {
        Nodes(it.id, it.parent_id, it.type, it.name, it.size, it.mime, it.created, it.modified, it.starred, it.trashed_at)
    }
    fun totalStorageBytes(): Long = queries.totalStorageBytes().executeAsOne()
    fun countNodes(): Long = queries.countNodes().executeAsOne()

    fun getLatestVersion(nodeId: String): Versions? = queries.selectLatestVersionForNode(nodeId).executeAsOneOrNull()
    fun findDuplicateByContentHmac(contentHmac: ByteArray): Versions? =
        queries.selectVersionByContentHmac(contentHmac).executeAsOneOrNull()

    fun getChunksForVersion(versionId: String): List<Chunks> = queries.selectChunksForVersion(versionId).executeAsList()
    fun getMessageIdsForNode(nodeId: String): List<Long> = queries.selectMessageIdsForNode(nodeId).executeAsList()

    fun getLastSyncedMessageId(): Long =
        queries.getVaultMeta("last_synced_message_id").executeAsOneOrNull()?.toLongOrNull() ?: 0L

    fun setLastSyncedMessageId(messageId: Long) {
        queries.putVaultMeta("last_synced_message_id", maxOf(getLastSyncedMessageId(), messageId).toString())
    }

    internal fun appliedSince(cursor: Long) = queries.appliedSince(cursor).executeAsList().toSet()

    fun getLastAppliedMessageId(): Long {
        val fromSync = getLastSyncedMessageId()
        val fromJournal = queries.selectMaxJournalMessageId().executeAsOne()
        return maxOf(fromSync, fromJournal)
    }

    fun getEntriesSinceSnapshot(): Int =
        queries.getVaultMeta("entries_since_snapshot").executeAsOneOrNull()?.toIntOrNull() ?: 0

    fun setEntriesSinceSnapshot(count: Int) {
        queries.putVaultMeta("entries_since_snapshot", count.toString())
    }

    // Transfer queue persistence
    fun upsertTransfer(transfer: Transfers) {
        queries.upsertTransfer(
            id = transfer.id,
            direction = transfer.direction,
            source = transfer.source,
            target_parent_id = transfer.target_parent_id,
            target_name = transfer.target_name,
            mime = transfer.mime,
            file_id = transfer.file_id,
            version_id = transfer.version_id,
            wrapped_file_key = transfer.wrapped_file_key,
            content_hmac = transfer.content_hmac,
            total_bytes = transfer.total_bytes,
            chunk_size = transfer.chunk_size,
            chunk_count = transfer.chunk_count,
            next_chunk_index = transfer.next_chunk_index,
            state = transfer.state,
            done_bytes = transfer.done_bytes,
            retry_at = transfer.retry_at,
            error = transfer.error,
            created = transfer.created
        )
    }

    fun saveConfirmedChunk(versionId: String, chunkIndex: Int, messageId: Long, cipherSize: Long, cipherHash: ByteArray) {
        queries.insertChunk(
            version_id = versionId,
            chunk_index = chunkIndex.toLong(),
            message_id = messageId,
            cipher_size = cipherSize,
            cipher_hash = cipherHash
        )
    }

    fun clearChunksForVersion(versionId: String) {
        queries.deleteChunksForVersion(versionId)
    }

    fun saveTransferChunk(transferId: String, chunkIndex: Int, messageId: Long, cipherSize: Long, cipherHash: ByteArray) {
        queries.insertTransferChunk(
            transfer_id = transferId,
            chunk_index = chunkIndex.toLong(),
            message_id = messageId,
            cipher_size = cipherSize,
            cipher_hash = cipherHash
        )
    }

    fun getTransferChunks(transferId: String): List<Transfer_chunks> =
        queries.selectTransferChunks(transferId).executeAsList()

    fun clearTransferChunks(transferId: String) {
        queries.deleteTransferChunks(transferId)
    }

    fun getTransfer(id: String): Transfers? = queries.selectTransferById(id).executeAsOneOrNull()
    fun getNextRunnableTransfer(nowMillis: Long): Transfers? = queries.selectNextRunnableTransfer(nowMillis).executeAsOneOrNull()
    fun getNextWaitingRetryAt(): Long? = queries.selectNextWaitingRetryAt().executeAsOneOrNull()?.min_retry_at
    fun listTransfers(): List<Transfers> = queries.selectAllTransfers().executeAsList()
    fun requeueTransfer(id: String) = queries.requeueTransfer(id)
    fun requeueAllFailedTransfers() = queries.requeueAllFailedTransfers()
    fun pauseTransfer(id: String) = queries.pauseTransfer(id)
    fun resumeTransfer(id: String) = queries.resumeTransfer(id)
    fun pauseAllActiveTransfers() = queries.pauseAllActiveTransfers()
    fun resumeAllPausedTransfers() = queries.resumeAllPausedTransfers()
    fun resetStuckUploadingTransfers() = queries.resetStuckUploadingTransfers()
    fun deleteTransfer(id: String) = queries.deleteTransferById(id)
    fun clearCompletedTransfers() = queries.deleteCompletedTransfers()

    fun updateTransferState(
        id: String,
        nextChunkIndex: Long,
        doneBytes: Long,
        state: String,
        retryAt: Long? = null,
        error: String? = null
    ) {
        queries.updateTransferProgress(
            next_chunk_index = nextChunkIndex,
            done_bytes = doneBytes,
            state = state,
            retry_at = retryAt,
            error = error,
            id = id
        )
    }

    // Camera backup deduplication tracking
    fun upsertBackupItem(mediaUri: String, modified: Long, size: Long, contentHmac: ByteArray, nodeId: String?) {
        queries.upsertBackupItem(
            media_uri = mediaUri,
            modified = modified,
            size = size,
            content_hmac = contentHmac,
            node_id = nodeId
        )
    }

    fun getBackupItemByUri(mediaUri: String) =
        queries.selectBackupItemByUri(mediaUri).executeAsOneOrNull()

    fun getBackupItemByHmac(contentHmac: ByteArray) =
        queries.selectBackupItemByHmac(contentHmac).executeAsOneOrNull()

    fun listBackupItems() = queries.selectAllBackupItems().executeAsList()
}
