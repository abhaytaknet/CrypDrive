package com.pdrive.shared.restore

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.InvalidCredentialsException
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.transfer.InMemoryChannelGateway
import com.pdrive.shared.transfer.TransferEngine
import com.pdrive.shared.transfer.TransferOutcome
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

/**
 * Phase 3 mandatory verification (Blueprint p.9 & p.11):
 * "Delete local data and get everything back" from password OR paper recovery code,
 * plus Rebuild Index action with and without pinned snapshots.
 */
class VaultRestoreServiceTest {

    @Test
    fun `delete all local data and restore everything on an empty device via password and recovery code`(@TempDir tempDir: Path) = runTest {
        val gateway = InMemoryChannelGateway()
        val chatId = -100999L
        val driverFactory = EncryptedDatabaseDriverFactory()

        // --- DEVICE A: Create vault, upload files, trigger snapshot, add more changes ---
        val initialPassword = "my-strong-vault-passphrase-one".toCharArray()
        val vault = VaultKeyManager.createVault(initialPassword, memoryKiB = 16_384, iterations = 2, parallelism = 2)
        val recoveryCodeString = vault.recoveryCode.toDisplayString()

        val deviceADir = tempDir.resolve("deviceA").toFile().also { it.mkdirs() }
        val tmpA = deviceADir.resolve("tmp").also { it.mkdirs() }

        // Publish & pin VaultHeader in Telegram channel
        VaultRestoreService.publishPinnedVaultHeader(gateway, chatId, vault.header, tmpA)

        val dbKeyA = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val driverA = driverFactory.createDriver(deviceADir.resolve("indexA.db").absolutePath, dbKeyA)
        val repoA = DriveIndexRepository(DriveDatabase(driverA))
        val engineA = TransferEngine(
            gateway = gateway,
            index = repoA,
            masterKey = vault.masterKey,
            vaultId = vault.header.vaultId,
            chatId = chatId,
            tempDir = tmpA,
            chunkSizeBytes = 16_384L,
            segmentSizeBytes = 4_096,
            snapshotInterval = 3 // auto-pins snapshot after 3rd journal entry
        )

        // 1. Create folder "Work"
        val workFolderId = UUID.randomUUID().toString()
        engineA.publishAndApplyJournal(JournalOperation.CreateFolder(workFolderId, null, "Work", 1000L))

        // 2. Upload multi-chunk file inside Work
        val bigFile = deviceADir.resolve("report_2026.pdf").apply { writeBytes(CryptoPrimitives.randomBytes(40_000)) }
        val bigBytes = bigFile.readBytes()
        engineA.enqueueUpload(bigFile, parentId = workFolderId, mime = "application/pdf")
        val bigNodeId = (engineA.processNextTransfer() as TransferOutcome.Completed).nodeId

        // 3. Upload 0-byte empty file -> 3rd journal entry triggers automatic pinned snapshot!
        val emptyFile = deviceADir.resolve("empty.txt").apply { writeBytes(ByteArray(0)) }
        engineA.enqueueUpload(emptyFile, parentId = null, mime = "text/plain")
        val emptyNodeId = (engineA.processNextTransfer() as TransferOutcome.Completed).nodeId

        // 4. AFTER snapshot: upload Hindi+emoji file, rename Work -> Office, star bigFile, trash emptyFile
        val hindiFile = deviceADir.resolve("किताब_📚.txt").apply { writeText("नमस्ते दुनिया — Phase 3 Restore!") }
        val hindiBytes = hindiFile.readBytes()
        engineA.enqueueUpload(hindiFile, parentId = workFolderId, mime = "text/plain")
        val hindiNodeId = (engineA.processNextTransfer() as TransferOutcome.Completed).nodeId

        engineA.publishAndApplyJournal(JournalOperation.RenameNode(workFolderId, "Office", 2000L))
        engineA.publishAndApplyJournal(JournalOperation.SetStarred(bigNodeId, true, 2100L))
        engineA.publishAndApplyJournal(JournalOperation.TrashNode(emptyNodeId, 2200L))

        // 5. Rotate vault password and pin updated header (files are NOT re-uploaded!)
        val rotatedPassword = "my-rotated-passphrase-two".toCharArray()
        val rotatedHeader = VaultKeyManager.changePassword(vault.header, vault.masterKey, rotatedPassword)
        VaultRestoreService.publishPinnedVaultHeader(gateway, chatId, rotatedHeader, tmpA)

        // Destroy ALL local data on Device A!
        driverA.close()
        vault.masterKey.close()
        vault.recoveryCode.close()
        deviceADir.deleteRecursively()
        assertFalse(deviceADir.exists())

        // --- DEVICE B (EMPTY): Restore using rotated password ---
        val deviceBDir = tempDir.resolve("deviceB").toFile().also { it.mkdirs() }
        val tmpB = deviceBDir.resolve("tmp").also { it.mkdirs() }

        // Old password MUST fail on empty-device restore
        assertThrows(InvalidCredentialsException::class.java) {
            kotlinx.coroutines.runBlocking {
                VaultRestoreService.restoreWithPassword(
                    gateway, chatId, initialPassword,
                    deviceBDir.resolve("should_not_open.db").absolutePath, tmpB, driverFactory
                )
            }
        }

        // Rotated password restores everything (pinned snapshot + 4 post-snapshot journal entries!)
        VaultRestoreService.restoreWithPassword(
            gateway = gateway,
            chatId = chatId,
            password = rotatedPassword,
            indexDbPath = deviceBDir.resolve("indexB.db").absolutePath,
            tempDir = tmpB,
            driverFactory = driverFactory
        ).use { restoredB ->
            assertTrue(restoredB.stats.usedSnapshot, "Should have loaded newest pinned encrypted snapshot")
            // 7 total journal entries with snapshotInterval=3 -> snapshot #1 at entry 3, snapshot #2 at entry 6, plus 1 tail entry (#7)
            assertEquals(1, restoredB.stats.replayedJournalEntries, "Should replay the 1 journal entry after the newest snapshot")
            assertEquals(4L, restoredB.stats.totalNodes)

            val officeFolder = restoredB.index.getNode(workFolderId)
            assertNotNull(officeFolder)
            assertEquals("Office", officeFolder!!.name)

            assertEquals(listOf(bigNodeId), restoredB.index.listStarred().map { it.id })
            assertEquals(listOf(emptyNodeId), restoredB.index.listTrashed().map { it.id })

            // Download & decrypt both files on brand-new Device B and verify byte-for-byte match
            val engineB = TransferEngine(gateway, restoredB.index, restoredB.masterKey, restoredB.header.vaultId, chatId, tmpB)
            val dlBig = deviceBDir.resolve("dl_report.pdf")
            engineB.downloadFile(bigNodeId, dlBig)
            assertArrayEquals(bigBytes, dlBig.readBytes())

            val dlHindi = deviceBDir.resolve("dl_hindi.txt")
            engineB.downloadFile(hindiNodeId, dlHindi)
            assertArrayEquals(hindiBytes, dlHindi.readBytes())
        }

        // --- DEVICE C (EMPTY): Restore using Paper Recovery Code ---
        val deviceCDir = tempDir.resolve("deviceC").toFile().also { it.mkdirs() }
        val tmpC = deviceCDir.resolve("tmp").also { it.mkdirs() }

        VaultRestoreService.restoreWithRecoveryCode(
            gateway = gateway,
            chatId = chatId,
            recoveryCodeText = recoveryCodeString,
            indexDbPath = deviceCDir.resolve("indexC.db").absolutePath,
            tempDir = tmpC,
            driverFactory = driverFactory
        ).use { restoredC ->
            assertTrue(restoredC.stats.usedSnapshot)
            assertEquals(4L, restoredC.stats.totalNodes)

            // Verify Rebuild Index action on an existing device works identically
            val rebuildStats = VaultRestoreService.rebuildIndex(
                gateway = gateway,
                chatId = chatId,
                masterKey = restoredC.masterKey,
                vaultId = restoredC.header.vaultId,
                index = restoredC.index,
                tempDir = tmpC
            )
            assertTrue(rebuildStats.usedSnapshot)
            assertEquals(4L, rebuildStats.totalNodes)

            val engineC = TransferEngine(gateway, restoredC.index, restoredC.masterKey, restoredC.header.vaultId, chatId, tmpC)
            val dlBigC = deviceCDir.resolve("dl_report_c.pdf")
            engineC.downloadFile(bigNodeId, dlBigC)
            assertArrayEquals(bigBytes, dlBigC.readBytes())
        }
    }

    @Test
    fun `restore works cleanly even when NO snapshot has been pinned yet (journal-only replay)`(@TempDir tempDir: Path) = runTest {
        val gateway = InMemoryChannelGateway()
        val chatId = -100999L
        val driverFactory = EncryptedDatabaseDriverFactory()
        val password = "journal-only-pass".toCharArray()
        val vault = VaultKeyManager.createVault(password, 16_384, 2, 2)
        val tmpA = tempDir.resolve("tmpA").toFile().also { it.mkdirs() }

        VaultRestoreService.publishPinnedVaultHeader(gateway, chatId, vault.header, tmpA)

        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val driverA = driverFactory.createDriver(tempDir.resolve("a.db").toFile().absolutePath, dbKey)
        val repoA = DriveIndexRepository(DriveDatabase(driverA))
        val engineA = TransferEngine(gateway, repoA, vault.masterKey, vault.header.vaultId, chatId, tmpA, snapshotInterval = 500)

        val src = tempDir.resolve("small.txt").toFile().apply { writeText("Hello without snapshot!") }
        engineA.enqueueUpload(src, parentId = null)
        val nodeId = (engineA.processNextTransfer() as TransferOutcome.Completed).nodeId
        driverA.close()
        vault.masterKey.close()
        vault.recoveryCode.close()

        // Restore on empty device with 0 snapshots in channel
        val tmpB = tempDir.resolve("tmpB").toFile().also { it.mkdirs() }
        VaultRestoreService.restoreWithPassword(
            gateway = gateway,
            chatId = chatId,
            password = password,
            indexDbPath = tempDir.resolve("b.db").toFile().absolutePath,
            tempDir = tmpB,
            driverFactory = driverFactory
        ).use { restored ->
            assertFalse(restored.stats.usedSnapshot)
            assertEquals(1, restored.stats.replayedJournalEntries)
            assertEquals(1L, restored.stats.totalNodes)

            val engineB = TransferEngine(gateway, restored.index, restored.masterKey, restored.header.vaultId, chatId, tmpB)
            val out = tempDir.resolve("out.txt").toFile()
            engineB.downloadFile(nodeId, out)
            assertEquals("Hello without snapshot!", out.readText())
        }
    }
}
