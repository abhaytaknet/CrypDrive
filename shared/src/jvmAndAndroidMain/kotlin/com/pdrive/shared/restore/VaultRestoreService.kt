package com.pdrive.shared.restore

import app.cash.sqldelight.db.SqlDriver
import com.pdrive.shared.crypto.ObjectType
import com.pdrive.shared.crypto.PdrvObjectCipher
import com.pdrive.shared.crypto.RecoveryCode
import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.IndexSnapshotPayload
import com.pdrive.shared.index.JournalEntryPayload
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.storage.CaptionType
import com.pdrive.shared.storage.TelegramGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class RebuildStats(
    val usedSnapshot: Boolean,
    val snapshotMessageId: Long?,
    val replayedJournalEntries: Int,
    val totalNodes: Long
)

data class RestoredVault(
    val header: VaultHeader,
    val masterKey: VaultMasterKey,
    val driver: SqlDriver,
    val index: DriveIndexRepository,
    val stats: RebuildStats
) : AutoCloseable {
    override fun close() {
        runCatching { driver.close() }
        masterKey.close()
    }
}

/**
 * Handles vault header publishing, empty-device restore (from password or paper recovery code),
 * and the "Rebuild index" recovery action (Phase 3).
 */
object VaultRestoreService {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Uploads a [VaultHeader] JSON document with caption "header" and pins it in the channel.
     * Used on initial vault creation and whenever the user changes their vault password.
     */
    suspend fun publishPinnedVaultHeader(
        gateway: TelegramGateway,
        chatId: Long,
        header: VaultHeader,
        tempDir: File
    ): Long = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val tempFile = File(tempDir, "hdr_${UUID.randomUUID()}.json")
        try {
            tempFile.writeText(json.encodeToString(header), Charsets.UTF_8)
            val confirmed = gateway.uploadDocument(chatId, tempFile.absolutePath, CaptionType.HEADER)
            gateway.pinMessage(chatId, confirmed.finalMessageId)
            confirmed.finalMessageId
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Fetches the newest pinned VaultHeader from the private Telegram channel.
     * Returns null ONLY when the channel query succeeded and genuinely has no pinned header.
     * Throws on any network, TDLib, download, or JSON parse error so callers never overwrite an existing vault.
     */
    suspend fun fetchLatestVaultHeaderOrNull(
        gateway: TelegramGateway,
        chatId: Long,
        tempDir: File
    ): VaultHeader? = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val pinnedHeaders = gateway.getPinnedMessages(chatId)
            .filter { it.captionType == CaptionType.HEADER }
            .sortedBy { it.messageId }

        val latest = pinnedHeaders.lastOrNull() ?: return@withContext null

        val tempFile = File(tempDir, "hdr_dl_${UUID.randomUUID()}.json")
        try {
            gateway.downloadDocumentByMessageId(chatId, latest.messageId, tempFile.absolutePath)
            json.decodeFromString<VaultHeader>(tempFile.readText(Charsets.UTF_8))
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Fetches the newest pinned VaultHeader from the private Telegram channel.
     */
    suspend fun fetchLatestVaultHeader(
        gateway: TelegramGateway,
        chatId: Long,
        tempDir: File
    ): VaultHeader = fetchLatestVaultHeaderOrNull(gateway, chatId, tempDir)
        ?: error("No pinned vault header found in private storage channel.")

    /**
     * Restores a vault from scratch on an empty device using only the Telegram channel + vault password.
     */
    suspend fun restoreWithPassword(
        gateway: TelegramGateway,
        chatId: Long,
        password: CharArray,
        indexDbPath: String,
        tempDir: File,
        driverFactory: EncryptedDatabaseDriverFactory
    ): RestoredVault {
        val header = fetchLatestVaultHeader(gateway, chatId, tempDir)
        val masterKey = VaultKeyManager.unlockWithPassword(header, password)
        return completeRestore(gateway, chatId, header, masterKey, indexDbPath, tempDir, driverFactory)
    }

    /**
     * Restores a vault from scratch on an empty device using only the Telegram channel + paper recovery code.
     */
    suspend fun restoreWithRecoveryCode(
        gateway: TelegramGateway,
        chatId: Long,
        recoveryCodeText: String,
        indexDbPath: String,
        tempDir: File,
        driverFactory: EncryptedDatabaseDriverFactory
    ): RestoredVault {
        val header = fetchLatestVaultHeader(gateway, chatId, tempDir)
        val masterKey = RecoveryCode.parse(recoveryCodeText).use { parsedCode ->
            VaultKeyManager.unlockWithRecoveryCode(header, parsedCode)
        }
        return completeRestore(gateway, chatId, header, masterKey, indexDbPath, tempDir, driverFactory)
    }

    private suspend fun completeRestore(
        gateway: TelegramGateway,
        chatId: Long,
        header: VaultHeader,
        masterKey: VaultMasterKey,
        indexDbPath: String,
        tempDir: File,
        driverFactory: EncryptedDatabaseDriverFactory
    ): RestoredVault {
        val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, header.vaultId)
        val driver = try {
            driverFactory.createDriver(indexDbPath, dbKeyHex)
        } catch (e: Exception) {
            masterKey.close()
            throw e
        }

        val index = DriveIndexRepository(DriveDatabase(driver))
        return try {
            val stats = rebuildIndex(
                gateway = gateway,
                chatId = chatId,
                masterKey = masterKey,
                vaultId = header.vaultId,
                index = index,
                tempDir = tempDir
            )
            RestoredVault(
                header = header,
                masterKey = masterKey,
                driver = driver,
                index = index,
                stats = stats
            )
        } catch (e: Exception) {
            runCatching { driver.close() }
            masterKey.close()
            throw e
        }
    }

    /**
     * Rebuilds the local encrypted index from scratch using:
     * 1. The newest pinned encrypted snapshot (if one exists), followed by
     * 2. All encrypted journal entries after the snapshot's [lastMessageId] in ascending message_id order.
     */
    suspend fun rebuildIndex(
        gateway: TelegramGateway,
        chatId: Long,
        masterKey: VaultMasterKey,
        vaultId: String,
        index: DriveIndexRepository,
        tempDir: File
    ): RebuildStats = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val journalKey = VaultKeyManager.deriveJournalKey(masterKey, vaultId)

        try {
            val pinnedSnapshots = gateway.getPinnedMessages(chatId)
                .filter { it.captionType == CaptionType.SNAPSHOT }
                .sortedBy { it.messageId }

            val newestSnapshotMsg = pinnedSnapshots.lastOrNull()
            var startAfterMessageId = 0L
            var usedSnapshot = false

            if (newestSnapshotMsg != null) {
                val tempSnap = File(tempDir, "snap_dl_${UUID.randomUUID()}.pdrv")
                try {
                    gateway.downloadDocumentByMessageId(chatId, newestSnapshotMsg.messageId, tempSnap.absolutePath)
                    val (_, plaintext) = PdrvObjectCipher.decryptBytes(
                        ciphertext = tempSnap.readBytes(),
                        fileKey = journalKey,
                        expectedObjectType = ObjectType.INDEX_SNAPSHOT
                    )
                    val snapshot = json.decodeFromString<IndexSnapshotPayload>(String(plaintext, Charsets.UTF_8))
                    require(snapshot.vaultId == vaultId) {
                        "Snapshot vaultId mismatch (${snapshot.vaultId} != $vaultId)"
                    }
                    index.importSnapshot(snapshot)
                    startAfterMessageId = snapshot.lastMessageId
                    usedSnapshot = true
                } finally {
                    tempSnap.delete()
                }
            } else {
                // No snapshot yet: start from an empty index and replay from message 0
                index.importSnapshot(
                    IndexSnapshotPayload(
                        vaultId = vaultId,
                        lastMessageId = 0L,
                        createdMillis = System.currentTimeMillis(),
                        nodes = emptyList(),
                        versions = emptyList(),
                        chunks = emptyList()
                    )
                )
            }

            // Replay all journal entries strictly after startAfterMessageId in ascending messageId order
            val journalMessages = gateway.listMessagesAfter(chatId, startAfterMessageId, CaptionType.JOURNAL)
            var replayed = 0
            var highestSeen = startAfterMessageId

            for (msg in journalMessages) {
                val tempJnl = File(tempDir, "jnl_dl_${UUID.randomUUID()}.pdrv")
                try {
                    gateway.downloadDocumentByMessageId(chatId, msg.messageId, tempJnl.absolutePath)
                    val (_, plaintext) = PdrvObjectCipher.decryptBytes(
                        ciphertext = tempJnl.readBytes(),
                        fileKey = journalKey,
                        expectedObjectType = ObjectType.JOURNAL_ENTRY
                    )
                    val entry = json.decodeFromString<JournalEntryPayload>(String(plaintext, Charsets.UTF_8))
                    if (index.applyJournalEntry(msg.messageId, entry)) {
                        replayed++
                    }
                    if (msg.messageId > highestSeen) {
                        highestSeen = msg.messageId
                    }
                } finally {
                    tempJnl.delete()
                }
            }

            if (highestSeen > startAfterMessageId) {
                index.setLastSyncedMessageId(highestSeen)
            }

            RebuildStats(
                usedSnapshot = usedSnapshot,
                snapshotMessageId = newestSnapshotMsg?.messageId,
                replayedJournalEntries = replayed,
                totalNodes = index.countNodes()
            )
        } finally {
            journalKey.close()
        }
    }
}
