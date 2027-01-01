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
import kotlinx.coroutines.ensureActive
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

            // v1 snapshots used the largest locally applied ID, which could hide gaps.
            // Replay from zero for these channels. Never replace a live index until the
            // entire candidate and journal tail have authenticated.
            var problem: Exception? = null
            for (candidate in pinnedSnapshots.asReversed() + listOf(null)) {
                try {
                    val snapshot = if (candidate == null) {
                        IndexSnapshotPayload(
                            vaultId = vaultId, lastMessageId = 0, createdMillis = System.currentTimeMillis(),
                            nodes = emptyList(), versions = emptyList(), chunks = emptyList()
                        )
                    } else {
                        val file = File.createTempFile("snap_", ".pdrv", tempDir)
                        try {
                            gateway.downloadDocumentByMessageId(chatId, candidate.messageId, file.absolutePath)
                            val (_, bytes) = PdrvObjectCipher.decryptBytes(
                                ciphertext = file.readBytes(), fileKey = journalKey,
                                expectedObjectType = ObjectType.INDEX_SNAPSHOT
                            )
                            json.decodeFromString<IndexSnapshotPayload>(String(bytes, Charsets.UTF_8)).also {
                                require(it.vaultId == vaultId && it.formatVersion == 2)
                                require(it.lastMessageId in 0L until candidate.messageId)
                                val counts = it.chunks.groupingBy { chunk -> chunk.versionId }.eachCount()
                                require(it.versions.all { version -> counts[version.id] == version.chunkCount })
                            }
                        } finally {
                            file.delete()
                        }
                    }
                    val history = gateway.listMessagesAfter(chatId, snapshot.lastMessageId, CaptionType.JOURNAL)
                        .sortedBy { it.messageId }
                    if (candidate == null && history.isEmpty() && (problem != null || index.countNodes() > 0)) {
                        throw IllegalStateException("No usable snapshot or journal. Local index preserved.", problem)
                    }
                    val latest = history.lastOrNull()?.messageId ?: snapshot.lastMessageId
                    check(latest >= index.getLastAppliedMessageId()) {
                        "Channel history is behind the local index. Retry sync later."
                    }
                    val tailIds = history.mapTo(hashSetOf()) { it.messageId }
                    check(tailIds.containsAll(index.appliedSince(snapshot.lastMessageId))) {
                        "Channel history is incomplete. Local index preserved."
                    }
                    val replay = history.map { msg ->
                        val file = File.createTempFile("jnl_", ".pdrv", tempDir)
                        try {
                            gateway.downloadDocumentByMessageId(chatId, msg.messageId, file.absolutePath)
                            val (_, bytes) = PdrvObjectCipher.decryptBytes(
                                ciphertext = file.readBytes(), fileKey = journalKey,
                                expectedObjectType = ObjectType.JOURNAL_ENTRY
                            )
                            msg.messageId to json.decodeFromString<JournalEntryPayload>(String(bytes, Charsets.UTF_8))
                        } finally {
                            file.delete()
                        }
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val replayed = index.replaceIndex(snapshot, replay)
                    return@withContext RebuildStats(candidate != null, candidate?.messageId, replayed, index.countNodes())
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (wait: com.pdrive.shared.storage.TelegramFloodWaitException) {
                    throw wait
                } catch (failure: Exception) {
                    if (candidate == null) throw failure
                    problem = failure
                }
            }
            error("Unable to rebuild index")
        } finally {
            journalKey.close()
        }
    }
}
