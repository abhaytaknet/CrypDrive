package com.pdrive.shared.index

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Append-only journal operations encrypted and published to the private Telegram channel
 * with caption "journal". Applied in ascending Telegram message_id order across all devices.
 */
@Serializable
sealed interface JournalOperation {

    @Serializable
    @SerialName("create_folder")
    data class CreateFolder(
        val nodeId: String,
        val parentId: String?,
        val name: String,
        val createdMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("add_file")
    data class AddFile(
        val nodeId: String,
        val parentId: String?,
        val name: String,
        val sizeBytes: Long,
        val mime: String?,
        val versionId: String,
        val fileIdBase64: String,
        val wrappedFileKeyBase64: String,
        val contentHmacBase64: String,
        val chunks: List<ChunkRecord>,
        val createdMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("rename_node")
    data class RenameNode(
        val nodeId: String,
        val newName: String,
        val modifiedMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("move_node")
    data class MoveNode(
        val nodeId: String,
        val newParentId: String?,
        val modifiedMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("set_starred")
    data class SetStarred(
        val nodeId: String,
        val starred: Boolean,
        val modifiedMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("trash_node")
    data class TrashNode(
        val nodeId: String,
        val trashedAtMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("restore_node")
    data class RestoreNode(
        val nodeId: String,
        val modifiedMillis: Long
    ) : JournalOperation

    @Serializable
    @SerialName("permanent_delete")
    data class PermanentDeleteNode(
        val nodeId: String,
        val deletedMillis: Long
    ) : JournalOperation
}

@Serializable
data class ChunkRecord(
    val chunkIndex: Int,
    val messageId: Long,
    val cipherSize: Long,
    val cipherHashBase64: String
)

@Serializable
data class JournalEntryPayload(
    val formatVersion: Int = 1,
    val opId: String,
    val timestampMillis: Long,
    val operation: JournalOperation
)

@Serializable
data class SnapshotNode(
    val id: String,
    val parentId: String?,
    val type: String,
    val name: String,
    val size: Long,
    val mime: String?,
    val created: Long,
    val modified: Long,
    val starred: Boolean,
    val trashedAt: Long?
)

@Serializable
data class SnapshotVersion(
    val id: String,
    val nodeId: String,
    val fileIdBase64: String,
    val wrappedFileKeyBase64: String,
    val contentHmacBase64: String,
    val chunkCount: Int,
    val created: Long
)

@Serializable
data class SnapshotChunk(
    val versionId: String,
    val chunkIndex: Int,
    val messageId: Long,
    val cipherSize: Long,
    val cipherHashBase64: String
)

/**
 * Encrypted full-index snapshot uploaded and pinned every 500 journal entries (Blueprint p.6).
 * A new device loads the newest pinned snapshot, then replays only journal entries after [lastMessageId].
 */
@Serializable
data class IndexSnapshotPayload(
    val formatVersion: Int = 1,
    val vaultId: String,
    val lastMessageId: Long,
    val createdMillis: Long,
    val nodes: List<SnapshotNode>,
    val versions: List<SnapshotVersion>,
    val chunks: List<SnapshotChunk>
)
