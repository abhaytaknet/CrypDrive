package com.pdrive.shared.transfer

import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.TamperDetectedException
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.storage.AuthState
import com.pdrive.shared.storage.CaptionType
import com.pdrive.shared.storage.ChannelMessage
import com.pdrive.shared.storage.ConfirmedUpload
import com.pdrive.shared.storage.StorageChannel
import com.pdrive.shared.storage.TelegramFloodWaitException
import com.pdrive.shared.storage.TelegramGateway
import com.pdrive.shared.storage.TransferProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.UUID

/**
 * Shared in-memory fake Telegram channel gateway for Phase 2 & Phase 3 integration testing.
 * Supports fault injection (simulated crash, flood wait, byte tampering) and multi-device sync.
 */
class InMemoryChannelGateway : TelegramGateway {
    private val _authState = MutableStateFlow<AuthState>(AuthState.Ready)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    data class StoredMessage(
        val chatId: Long,
        val messageId: Long,
        val captionType: CaptionType,
        val bytes: ByteArray,
        val timestampSeconds: Long
    )

    private var nextMessageId = 100L
    val messages = mutableListOf<StoredMessage>()
    val pinnedMessageIds = mutableListOf<Long>()
    var uploadCounter = 0
    var failDelete = false

    // Optional fault injection hooks
    var failOnObjectUploadNumber: Int? = null
    var floodWaitOnNextUploadSeconds: Int? = null

    override suspend fun start(credentials: TelegramApiCredentials, paths: StoragePaths, tdlibDbEncryptionKey: ByteArray) = Unit
    override suspend fun submitPhoneNumber(phoneNumber: String) = Unit
    override suspend fun submitAuthCode(code: String) = Unit
    override suspend fun submitTwoFactorPassword(password: String) = Unit
    override suspend fun logout() = Unit
    override suspend fun close() = Unit
    override suspend fun createPrivateStorageChannel(title: String) = StorageChannel(-100999L, title)
    override suspend fun findPrivateStorageChannel(title: String) = StorageChannel(-100999L, title)

    override suspend fun uploadDocument(
        chatId: Long,
        localFilePath: String,
        captionType: CaptionType,
        onProgress: (TransferProgress) -> Unit
    ): ConfirmedUpload {
        val flood = floodWaitOnNextUploadSeconds
        if (flood != null) {
            floodWaitOnNextUploadSeconds = null
            throw TelegramFloodWaitException(flood)
        }
        if (captionType == CaptionType.OBJECT) {
            uploadCounter++
            if (failOnObjectUploadNumber == uploadCounter) {
                failOnObjectUploadNumber = null
                throw RuntimeException("Simulated forced crash / network drop during chunk upload #$uploadCounter")
            }
        }
        val bytes = File(localFilePath).readBytes()
        val msgId = nextMessageId++
        messages.add(StoredMessage(chatId, msgId, captionType, bytes, System.currentTimeMillis() / 1000))
        onProgress(TransferProgress(bytes.size.toLong(), bytes.size.toLong()))
        return ConfirmedUpload(chatId, msgId, bytes.size.toLong())
    }

    override suspend fun downloadDocumentByMessageId(
        chatId: Long,
        messageId: Long,
        destinationPath: String,
        onProgress: (TransferProgress) -> Unit
    ): Long {
        val stored = messages.firstOrNull { it.chatId == chatId && it.messageId == messageId }
            ?: error("Message $messageId not found in fake channel")
        val dest = File(destinationPath)
        dest.parentFile?.mkdirs()
        dest.writeBytes(stored.bytes)
        onProgress(TransferProgress(stored.bytes.size.toLong(), stored.bytes.size.toLong()))
        return stored.bytes.size.toLong()
    }

    override suspend fun pinMessage(chatId: Long, messageId: Long) {
        if (!pinnedMessageIds.contains(messageId)) pinnedMessageIds.add(messageId)
    }

    override suspend fun getPinnedMessages(chatId: Long): List<ChannelMessage> =
        messages.filter { it.chatId == chatId && pinnedMessageIds.contains(it.messageId) }
            .sortedBy { it.messageId }
            .map { ChannelMessage(it.chatId, it.messageId, it.captionType, it.timestampSeconds, it.bytes.size.toLong()) }

    override suspend fun listMessagesAfter(
        chatId: Long,
        afterMessageId: Long,
        captionFilter: CaptionType?
    ): List<ChannelMessage> =
        messages.filter {
            it.chatId == chatId && it.messageId > afterMessageId &&
                (captionFilter == null || it.captionType == captionFilter)
        }.sortedBy { it.messageId }
            .map { ChannelMessage(it.chatId, it.messageId, it.captionType, it.timestampSeconds, it.bytes.size.toLong()) }

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) {
        check(!failDelete) { "Simulated cleanup failure" }
        messages.removeAll { it.chatId == chatId && messageIds.contains(it.messageId) }
        pinnedMessageIds.removeAll(messageIds.toSet())
    }

    fun tamperMessageByte(messageId: Long, byteIndex: Int) {
        val idx = messages.indexOfFirst { it.messageId == messageId }
        val orig = messages[idx]
        val copy = orig.bytes.copyOf()
        copy[byteIndex] = (copy[byteIndex].toInt() xor 0xFF).toByte()
        messages[idx] = orig.copy(bytes = copy)
    }
}

class TransferEngineTest {

    private fun openRepo(dbFile: File, keyHex: String): Pair<app.cash.sqldelight.db.SqlDriver, DriveIndexRepository> {
        val driver = EncryptedDatabaseDriverFactory().createDriver(dbFile.absolutePath, keyHex)
        return driver to DriveIndexRepository(DriveDatabase(driver))
    }

    @Test
    fun `upload succeeds with strict foreign_keys enforcement on active connection`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("fk-check-pass".toCharArray(), memoryKiB = 16_384, iterations = 2, parallelism = 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val dbFile = tempDir.resolve("fk_test.db").toFile()
        val tmpDir = tempDir.resolve("tmp").toFile()
        val gateway = InMemoryChannelGateway()
        val (driver, repo) = openRepo(dbFile, dbKey)
        try {
            // Explicitly enforce foreign_keys on the exact connection used by TransferEngine (mirrors AndroidSqliteDriver)
            driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
            val engine = TransferEngine(gateway, repo, vault.masterKey, vault.header.vaultId, -100999L, tmpDir, 16_384L, 4_096)
            val src = tempDir.resolve("movie_sample.bin").toFile().apply { writeBytes(CryptoPrimitives.randomBytes(40_000)) }
            val q = engine.enqueueUpload(src, parentId = null) as EnqueueResult.Queued
            val res = engine.processNextTransfer()
            assertTrue(res is TransferOutcome.Completed, "Upload must not fail with FK constraint 787! Got: $res")
            assertEquals(0, repo.getTransferChunks(q.transferId).size, "Staging transfer_chunks must be cleared on completion")
            assertEquals(3, repo.getChunksForVersion(repo.getLatestVersion((res as TransferOutcome.Completed).nodeId)!!.id).size)
        } finally {
            driver.close()
            vault.masterKey.close()
            vault.recoveryCode.close()
        }
    }

    @Test
    fun `multi-chunk upload survives forced crash and resumes from last confirmed chunk without re-uploading`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("engine-test-pass".toCharArray(), memoryKiB = 16_384, iterations = 2, parallelism = 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val dbFile = tempDir.resolve("deviceA.db").toFile()
        val tmpDir = tempDir.resolve("tmp").toFile()
        val gateway = InMemoryChannelGateway()
        val chatId = -100999L

        // 5-chunk file (chunkSize = 16 KiB, segmentSize = 4 KiB -> 5 chunks = 70 KiB)
        val sourceFile = tempDir.resolve("नमस्ते_video_🚀.mp4").toFile()
        val originalBytes = CryptoPrimitives.randomBytes(16_384 * 4 + 5_000)
        sourceFile.writeBytes(originalBytes)

        // Fail on chunk #3 (upload #3) to simulate a forced app crash mid-upload
        gateway.failOnObjectUploadNumber = 3

        val (driver1, repo1) = openRepo(dbFile, dbKey)
        val engine1 = TransferEngine(
            gateway = gateway,
            index = repo1,
            masterKey = vault.masterKey,
            vaultId = vault.header.vaultId,
            chatId = chatId,
            tempDir = tmpDir,
            chunkSizeBytes = 16_384L,
            segmentSizeBytes = 4_096
        )

        val enqueued = engine1.enqueueUpload(sourceFile, parentId = null, mime = "video/mp4") as EnqueueResult.Queued
        val outcome1 = engine1.processNextTransfer()
        assertTrue(outcome1 is TransferOutcome.Failed, "Expected simulated crash failure on chunk 3")

        // Half-finished upload MUST NOT appear in nodes yet!
        assertEquals(0L, repo1.countNodes())
        // Chunks 0 and 1 were confirmed; transfer state is "failed" at next_chunk_index = 2
        val savedTransfer = repo1.getTransfer(enqueued.transferId)!!
        assertEquals(2L, savedTransfer.next_chunk_index)
        assertEquals(32_768L, savedTransfer.done_bytes)
        // Re-queue failed transfer (simulating restart/retry)
        repo1.updateTransferState(savedTransfer.id, savedTransfer.next_chunk_index, savedTransfer.done_bytes, "queued")
        driver1.close()

        // Restart: brand-new DB connection + brand-new TransferEngine instance
        val (driver2, repo2) = openRepo(dbFile, dbKey)
        val engine2 = TransferEngine(
            gateway = gateway,
            index = repo2,
            masterKey = vault.masterKey,
            vaultId = vault.header.vaultId,
            chatId = chatId,
            tempDir = tmpDir,
            chunkSizeBytes = 16_384L,
            segmentSizeBytes = 4_096
        )

        val outcome2 = engine2.processNextTransfer()
        assertTrue(outcome2 is TransferOutcome.Completed, "Expected resume to complete cleanly, got $outcome2")
        val nodeId = (outcome2 as TransferOutcome.Completed).nodeId

        // Total OBJECT uploads should be 6 attempts (2 succeeded + 1 failed + 3 resumed = 5 confirmed chunks)
        val storedObjects = gateway.messages.filter { it.captionType == CaptionType.OBJECT }
        assertEquals(5, storedObjects.size, "Chunks 0 and 1 must NOT be re-uploaded on resume!")
        assertEquals(1, repo2.countNodes())

        // Download & verify exact byte-for-byte match
        val downloaded = tempDir.resolve("restored.mp4").toFile()
        engine2.downloadFile(nodeId, downloaded)
        assertArrayEquals(originalBytes, downloaded.readBytes())

        // Temp directory must have zero leftover chunk files
        assertEquals(0, tmpDir.listFiles()?.size ?: 0)

        driver2.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `flood wait pauses transfer with retry_at and succeeds after wait expires`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("flood-test".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val (driver, repo) = openRepo(tempDir.resolve("flood.db").toFile(), dbKey)
        val gateway = InMemoryChannelGateway()

        var fakeNow = 1_000_000L
        val engine = TransferEngine(
            gateway = gateway,
            index = repo,
            masterKey = vault.masterKey,
            vaultId = vault.header.vaultId,
            chatId = -100999L,
            tempDir = tempDir.resolve("tmp").toFile(),
            chunkSizeBytes = 16_384L,
            segmentSizeBytes = 4_096,
            nowProvider = { fakeNow }
        )

        val src = tempDir.resolve("doc.txt").toFile().apply { writeText("Flood wait test content") }
        engine.enqueueUpload(src, parentId = null)

        gateway.floodWaitOnNextUploadSeconds = 12
        val first = engine.processNextTransfer()
        assertTrue(first is TransferOutcome.WaitingFlood)
        assertEquals(12, (first as TransferOutcome.WaitingFlood).retryAfterSeconds)

        // Before 12s elapse, nothing is runnable
        fakeNow += 5_000L
        assertNull(engine.processNextTransfer())

        // After 12s elapse, upload completes
        fakeNow += 8_000L
        val second = engine.processNextTransfer()
        assertTrue(second is TransferOutcome.Completed)

        driver.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `modified source file mid-upload resets with a fresh fileId and FileKey`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("mod-test".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val (driver, repo) = openRepo(tempDir.resolve("mod.db").toFile(), dbKey)
        val gateway = InMemoryChannelGateway()
        val engine = TransferEngine(
            gateway = gateway,
            index = repo,
            masterKey = vault.masterKey,
            vaultId = vault.header.vaultId,
            chatId = -100999L,
            tempDir = tempDir.resolve("tmp").toFile(),
            chunkSizeBytes = 8_192L,
            segmentSizeBytes = 4_096
        )

        val src = tempDir.resolve("changing.bin").toFile()
        src.writeBytes(CryptoPrimitives.randomBytes(20_000))
        val queued = engine.enqueueUpload(src, parentId = null) as EnqueueResult.Queued

        gateway.failOnObjectUploadNumber = 2
        assertTrue(engine.processNextTransfer() is TransferOutcome.Failed)

        // User edits the file on disk before retrying!
        val updatedContent = CryptoPrimitives.randomBytes(12_000)
        src.writeBytes(updatedContent)
        val failedT = repo.getTransfer(queued.transferId)!!
        repo.updateTransferState(failedT.id, failedT.next_chunk_index, failedT.done_bytes, "queued")

        val completed = engine.processNextTransfer() as TransferOutcome.Completed
        val downloaded = tempDir.resolve("out_changed.bin").toFile()
        engine.downloadFile(completed.nodeId, downloaded)
        assertArrayEquals(updatedContent, downloaded.readBytes())

        driver.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `two devices sync journal deterministically, suffix duplicate names, and auto-pin snapshot`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("sync-test".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val gateway = InMemoryChannelGateway()

        val (driverA, repoA) = openRepo(tempDir.resolve("devA.db").toFile(), dbKey)
        val (driverB, repoB) = openRepo(tempDir.resolve("devB.db").toFile(), dbKey)

        // snapshotInterval = 3 so we verify automatic encrypted snapshot pinning
        val engineA = TransferEngine(gateway, repoA, vault.masterKey, vault.header.vaultId, -100999L, tempDir.resolve("tmpA").toFile(), 16_384L, 4_096, snapshotInterval = 3)
        val engineB = TransferEngine(gateway, repoB, vault.masterKey, vault.header.vaultId, -100999L, tempDir.resolve("tmpB").toFile(), 16_384L, 4_096, snapshotInterval = 3)

        // Device A and Device B both create a file named "notes.txt" in root
        val fileA = tempDir.resolve("a.txt").toFile().apply { writeText("From Device A") }
        val fileB = tempDir.resolve("b.txt").toFile().apply { writeText("From Device B") }

        engineA.enqueueUpload(fileA, parentId = null, targetName = "notes.txt")
        engineA.processNextTransfer()

        engineB.enqueueUpload(fileB, parentId = null, targetName = "notes.txt")
        engineB.processNextTransfer()

        // Device A also creates a folder -> 3rd journal entry on A triggers pinned snapshot
        engineA.publishAndApplyJournal(JournalOperation.CreateFolder(UUID.randomUUID().toString(), null, "Docs", 100L))
        engineA.publishAndApplyJournal(JournalOperation.CreateFolder(UUID.randomUUID().toString(), null, "Photos", 200L))

        // Sync both devices
        engineA.syncJournalFromChannel()
        engineB.syncJournalFromChannel()

        val namesA = repoA.listChildren(null).map { it.name }.sorted()
        val namesB = repoB.listChildren(null).map { it.name }.sorted()
        assertEquals(listOf("Docs", "Photos", "notes (2).txt", "notes.txt"), namesA)
        assertEquals(namesA, namesB, "Both devices must converge on identical directory listing")

        assertEquals(repoA.listChildren(null).associate { it.id to it.name },
            repoB.listChildren(null).associate { it.id to it.name }, "Suffixes must resolve to the same files")

        // Verify at least 1 encrypted snapshot was pinned in Telegram channel
        val pinnedSnapshots = gateway.getPinnedMessages(-100999L).filter { it.captionType == CaptionType.SNAPSHOT }
        assertTrue(pinnedSnapshots.isNotEmpty(), "Expected auto-pinned encrypted snapshot")

        // Duplicate detection check on Device A
        val dupResult = engineA.enqueueUpload(fileA, parentId = null, skipIfDuplicate = true)
        assertTrue(dupResult is EnqueueResult.DuplicateFound)

        driverA.close()
        driverB.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `tampered chunk on download fails and leaves NO partial plaintext file`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("tamper-dl".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val (driver, repo) = openRepo(tempDir.resolve("tamper.db").toFile(), dbKey)
        val gateway = InMemoryChannelGateway()
        val tmpDir = tempDir.resolve("tmp").toFile()
        val engine = TransferEngine(gateway, repo, vault.masterKey, vault.header.vaultId, -100999L, tmpDir, 16_384L, 4_096)

        val src = tempDir.resolve("secret.bin").toFile().apply { writeBytes(CryptoPrimitives.randomBytes(20_000)) }
        engine.enqueueUpload(src, parentId = null)
        val completed = engine.processNextTransfer() as TransferOutcome.Completed

        // Flip 1 byte in chunk #1 inside the Telegram channel
        val chunkMsgId = repo.getMessageIdsForNode(completed.nodeId).last()
        gateway.tamperMessageByte(chunkMsgId, 60)

        val dest = tempDir.resolve("must_not_exist.bin").toFile()
        assertThrows(TamperDetectedException::class.java) {
            kotlinx.coroutines.runBlocking { engine.downloadFile(completed.nodeId, dest) }
        }

        assertFalse(dest.exists(), "Partial plaintext must NOT exist at destination on tamper failure")
        assertEquals(0, tmpDir.listFiles()?.size ?: 0, "Temp plaintext file must be deleted on failure")

        driver.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
    }
}
