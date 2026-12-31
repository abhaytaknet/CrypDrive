package com.pdrive.shared.session

import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.transfer.InMemoryChannelGateway
import com.pdrive.shared.transfer.TransferEngine
import com.pdrive.shared.transfer.TransferOutcome
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class DriveSessionControllerTest {

    @Test
    fun `folder navigation, breadcrumbs, trash 30-day purge, and 2-minute auto-lock work`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("session-pass".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(tempDir.resolve("sess.db").toFile().absolutePath, dbKey)
        val repo = DriveIndexRepository(DriveDatabase(driver))
        val gateway = InMemoryChannelGateway()
        val tmpDir = tempDir.resolve("tmp").toFile()

        var fakeNow = 10_000_000L
        val engine = TransferEngine(gateway, repo, vault.masterKey, vault.header.vaultId, -100999L, tmpDir, nowProvider = { fakeNow })
        val controller = DriveSessionController(
            gateway = gateway,
            index = repo,
            engine = engine,
            header = vault.header,
            masterKey = vault.masterKey,
            chatId = -100999L,
            tempDir = tmpDir,
            autoLockTimeoutMillis = 120_000L, // 2 minutes
            nowProvider = { fakeNow }
        )

        // 1. Create nested folders & verify breadcrumbs
        val workId = controller.createFolder("Work", null)
        val subId = controller.createFolder("2026", workId)
        controller.openFolder(subId)
        assertEquals(listOf("My Drive", "Work", "2026"), controller.state.value.breadcrumbs.map { it.label })

        // 2. Upload file into "2026"
        val file = tempDir.resolve("invoice.pdf").toFile().apply { writeText("Invoice #1") }
        controller.enqueueFileUpload(file, parentId = subId, mime = "application/pdf")
        val completed = controller.processNextUpload() as TransferOutcome.Completed
        assertEquals(1, controller.state.value.items.size)
        assertEquals("invoice.pdf", controller.state.value.items.first().name)

        // 3. Search & Star
        controller.setStarred(completed.nodeId, true)
        controller.selectSection(DriveSection.STARRED)
        assertEquals(1, controller.state.value.items.size)

        controller.setSearchQuery("invoice")
        assertEquals(1, controller.state.value.items.size)

        // 4. Move to trash, verify 30-day purge removes Telegram chunk messages too
        val chunkMsgIdsBefore = repo.getMessageIdsForNode(completed.nodeId)
        assertTrue(chunkMsgIdsBefore.isNotEmpty())
        controller.moveToTrash(completed.nodeId)
        assertEquals(0, controller.purgeExpiredTrash()) // not expired yet

        // Advance clock by 31 days
        fakeNow += 31L * 24L * 60L * 60L * 1000L
        assertEquals(1, controller.purgeExpiredTrash())
        assertTrue(gateway.messages.none { it.messageId in chunkMsgIdsBefore }, "Telegram chunks must be deleted on permanent purge")

        // 5. Auto-lock after 2 minutes in background
        controller.onAppBackgrounded()
        fakeNow += 60_000L // 1 minute: stays unlocked
        assertFalse(controller.onAppForegrounded())
        assertFalse(controller.state.value.isLocked)

        controller.onAppBackgrounded()
        fakeNow += 125_000L // > 2 minutes: auto-locks!
        assertTrue(controller.onAppForegrounded())
        assertTrue(controller.state.value.isLocked)
        assertTrue(controller.state.value.items.isEmpty())

        driver.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `recursive folder delete, folder upload hierarchy, search escaping, move cycle guard, retry-cancel, and password rotation`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("initial-strong-pass-123".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(tempDir.resolve("fixes.db").toFile().absolutePath, dbKey)
        val repo = DriveIndexRepository(DriveDatabase(driver))
        val gateway = InMemoryChannelGateway()
        val tmpDir = tempDir.resolve("tmp").toFile()

        var fakeNow = 50_000_000L
        val engine = TransferEngine(gateway, repo, vault.masterKey, vault.header.vaultId, -100999L, tmpDir, nowProvider = { fakeNow })
        val controller = DriveSessionController(gateway, repo, engine, vault.header, vault.masterKey, -100999L, tmpDir, nowProvider = { fakeNow })

        // 1. Folder upload preserves nested directory hierarchy
        val localRoot = tempDir.resolve("Projects").toFile().apply { mkdirs() }
        val localSub = localRoot.resolve("Alpha").apply { mkdirs() }
        localRoot.resolve("readme.txt").writeText("root file")
        localSub.resolve("100%_exact_match.txt").writeText("nested file")

        val (createdFolders, queuedFiles) = controller.enqueueFolderUpload(localRoot) { "text/plain" }
        assertEquals(2, createdFolders)
        assertEquals(2, queuedFiles)
        while (controller.processNextUpload() != null) { /* drain */ }

        val driveProjects = repo.listChildren(null).first { it.name == "Projects" }
        val driveAlpha = repo.listChildren(driveProjects.id).first { it.name == "Alpha" }
        assertEquals(listOf("100%_exact_match.txt"), repo.listChildren(driveAlpha.id).map { it.name })

        // 2. Move cycle guard rejects moving folder into its own descendant
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { controller.moveNode(driveProjects.id, driveAlpha.id) }
        }

        // 3. Search escapes SQL LIKE wildcards ('%', '_')
        controller.setSearchQuery("100%_exact")
        assertEquals(listOf("100%_exact_match.txt"), controller.state.value.items.map { it.name })
        controller.setSearchQuery("100Xexact")
        assertTrue(controller.state.value.items.isEmpty())
        controller.setSearchQuery("")

        // 4. Recursive permanent folder delete removes nested files & Telegram chunk messages
        val nestedFile = repo.listChildren(driveAlpha.id).first()
        val nestedChunkIds = repo.getMessageIdsForNode(nestedFile.id)
        assertTrue(nestedChunkIds.isNotEmpty())
        controller.moveToTrash(driveProjects.id)
        controller.emptyTrash()
        assertEquals(0L, repo.countNodes())
        assertTrue(gateway.messages.none { it.messageId in nestedChunkIds }, "Subtree Telegram chunks must be deleted!")

        // 5. Flood wait nextWaitingRetryAtMillis, retry, and cancel
        val src = tempDir.resolve("retry.txt").toFile().apply { writeText("retry me") }
        val q = controller.enqueueFileUpload(src) as com.pdrive.shared.transfer.EnqueueResult.Queued
        gateway.floodWaitOnNextUploadSeconds = 15
        val waitOutcome = controller.processNextUpload()
        assertTrue(waitOutcome is TransferOutcome.WaitingFlood)
        assertEquals(fakeNow + 15_000L, controller.nextWaitingRetryAtMillis())
        controller.retryTransfer(q.transferId)
        assertTrue(controller.processNextUpload() is TransferOutcome.Completed)

        val cancelSrc = tempDir.resolve("cancel.txt").toFile().apply { writeText("cancel me") }
        val qCancel = controller.enqueueFileUpload(cancelSrc) as com.pdrive.shared.transfer.EnqueueResult.Queued
        controller.cancelTransfer(qCancel.transferId)
        assertTrue(controller.getTransfer(qCancel.transferId) == null)

        // 6. Password rotation pins new header without losing access
        val rotated = controller.changeVaultPassword("new-strong-password-456".toCharArray())
        val unlockedWithNew = VaultKeyManager.unlockWithPassword(rotated, "new-strong-password-456".toCharArray())
        unlockedWithNew.close()
        assertTrue(gateway.getPinnedMessages(-100999L).any { it.captionType == com.pdrive.shared.storage.CaptionType.HEADER })

        // 7. fetchLatestVaultHeaderOrNull returns null on empty channel and throws on error
        val emptyGateway = InMemoryChannelGateway()
        assertEquals(null, com.pdrive.shared.restore.VaultRestoreService.fetchLatestVaultHeaderOrNull(emptyGateway, -100999L, tmpDir))
        val failingGateway = object : com.pdrive.shared.storage.TelegramGateway by emptyGateway {
            override suspend fun getPinnedMessages(chatId: Long): List<com.pdrive.shared.storage.ChannelMessage> {
                throw IllegalStateException("Simulated TDLib network error")
            }
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                com.pdrive.shared.restore.VaultRestoreService.fetchLatestVaultHeaderOrNull(failingGateway, -100999L, tmpDir)
            }
        }

        // 8. Flood-wait parser handles FLOOD_WAIT, FLOOD_PREMIUM_WAIT, and retry after
        assertEquals(42, com.pdrive.shared.storage.parseFloodWaitSeconds("FLOOD_WAIT_42"))
        assertEquals(15, com.pdrive.shared.storage.parseFloodWaitSeconds("FLOOD_PREMIUM_WAIT_15"))
        assertEquals(30, com.pdrive.shared.storage.parseFloodWaitSeconds("Too Many Requests: retry after 30"))
        assertEquals(null, com.pdrive.shared.storage.parseFloodWaitSeconds("CHAT_ADMIN_REQUIRED"))

        // 9. Photos section is not capped at 200 recent non-media files
        val baseTime = fakeNow
        val oldPhoto = tempDir.resolve("old_photo.jpg").toFile().apply { writeText("img") }
        fakeNow = 100L
        controller.enqueueFileUpload(oldPhoto, mime = "image/jpeg")
        controller.processNextUpload()
        fakeNow = baseTime + 500L
        for (i in 1..205) {
            repo.applyJournalEntry(
                messageId = 1000L + i,
                entry = com.pdrive.shared.index.JournalEntryPayload(
                    opId = "photo-cap-$i",
                    timestampMillis = baseTime + i,
                    operation = com.pdrive.shared.index.JournalOperation.AddFile(
                        nodeId = "txt-$i",
                        parentId = null,
                        name = "doc_$i.txt",
                        sizeBytes = 10L,
                        mime = "text/plain",
                        versionId = "v-$i",
                        fileIdBase64 = java.util.Base64.getEncoder().encodeToString(ByteArray(16) { i.toByte() }),
                        wrappedFileKeyBase64 = java.util.Base64.getEncoder().encodeToString(ByteArray(60)),
                        contentHmacBase64 = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { i.toByte() }),
                        chunks = emptyList(),
                        createdMillis = baseTime + i
                    )
                )
            )
        }
        controller.selectSection(DriveSection.PHOTOS)
        assertEquals(listOf("old_photo.jpg"), controller.state.value.items.map { it.name })

        // 10. Videos (even with null MIME) appear ONLY in Videos, never in Photos!
        val movieFile = tempDir.resolve("Movie.mkv").toFile().apply { writeText("mkv-data") }
        controller.enqueueFileUpload(movieFile, mime = null)
        controller.processNextUpload()
        controller.selectSection(DriveSection.PHOTOS)
        assertEquals(listOf("old_photo.jpg"), controller.state.value.items.map { it.name })
        controller.selectSection(DriveSection.VIDEOS)
        assertEquals(listOf("Movie.mkv"), controller.state.value.items.map { it.name })
        assertEquals(1, controller.state.value.storageStats?.photoCount)
        assertEquals(1, controller.state.value.storageStats?.videoCount)

        // 11. Global type filter chips from My Drive root / Recent find items inside nested folders
        val folderA = controller.createFolder("Trips", null)
        val folderB = controller.createFolder("Goa", folderA)
        val nestedVid = tempDir.resolve("Beach.mp4").toFile().apply { writeText("mp4-data") }
        controller.enqueueFileUpload(nestedVid, parentId = folderB, mime = null)
        controller.processNextUpload()
        controller.openFolder(null)
        controller.setFileTypeFilter(FileTypeFilter.VIDEOS)
        assertEquals(setOf("Movie.mkv", "Beach.mp4"), controller.state.value.items.map { it.name }.toSet())
        controller.setFileTypeFilter(FileTypeFilter.IMAGES)
        assertEquals(listOf("old_photo.jpg"), controller.state.value.items.map { it.name })
        controller.selectSection(DriveSection.RECENT)
        controller.setFileTypeFilter(FileTypeFilter.FOLDERS)
        assertEquals(setOf("Trips", "Goa"), controller.state.value.items.map { it.name }.toSet())

        // 12. copyMasterKey returns non-zero independent key matching original derived DB key
        val expectedDbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        controller.copyMasterKey()!!.use { copy ->
            assertFalse(copy.copyBytes().all { it == 0.toByte() })
            assertEquals(expectedDbKeyHex, VaultKeyManager.deriveIndexDbKeyHex(copy, vault.header.vaultId))
        }

        driver.close()
        vault.recoveryCode.close()
    }

    @Test
    fun `file filters, sort reverse, duplicate copy, folder download, export all, storage stats, bulk ops, and download tracking work`(@TempDir tempDir: Path) = runTest {
        val vault = VaultKeyManager.createVault("drive-ux-pass-789".toCharArray(), 16_384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(tempDir.resolve("ux.db").toFile().absolutePath, dbKey)
        val repo = DriveIndexRepository(DriveDatabase(driver))
        val gateway = InMemoryChannelGateway()
        val tmpDir = tempDir.resolve("tmp").toFile()

        val engine = TransferEngine(gateway, repo, vault.masterKey, vault.header.vaultId, -100999L, tmpDir)
        val controller = DriveSessionController(gateway, repo, engine, vault.header, vault.masterKey, -100999L, tmpDir)

        val folderId = controller.createFolder("Docs")
        val pdfFile = tempDir.resolve("report.pdf").toFile().apply { writeText("PDF-DATA-123") }
        val imgFile = tempDir.resolve("pic.png").toFile().apply { writeText("PNG-DATA-456") }
        val noteFile = tempDir.resolve("notes.txt").toFile().apply { writeText("Hello preview!") }

        controller.enqueueFileUpload(pdfFile, parentId = folderId, mime = "application/pdf")
        controller.enqueueFileUpload(imgFile, parentId = folderId, mime = "image/png")
        controller.enqueueFileUpload(noteFile, parentId = folderId, mime = "text/plain")
        while (controller.processNextUpload() != null) { /* drain */ }

        // Open Docs and test filters + sort direction
        controller.openFolder(folderId)
        assertEquals(3, controller.state.value.items.size)
        controller.setFileTypeFilter(FileTypeFilter.PDFS)
        assertEquals(listOf("report.pdf"), controller.state.value.items.map { it.name })
        controller.setFileTypeFilter(FileTypeFilter.ALL)
        controller.setSortOrder(SortOrder.NAME_ASC)
        assertEquals(listOf("notes.txt", "pic.png", "report.pdf"), controller.state.value.items.map { it.name })
        controller.toggleSortDirection()
        assertEquals(listOf("report.pdf", "pic.png", "notes.txt"), controller.state.value.items.map { it.name })

        // Preview bytes helper (no leftover temp file)
        val noteNode = controller.state.value.items.first { it.name == "notes.txt" }
        assertEquals("Hello preview!", String(controller.downloadFileBytes(noteNode.id), Charsets.UTF_8))
        assertEquals("My Drive / Docs", controller.getNodePathLabel(noteNode.id))
        assertTrue(controller.state.value.downloads.any { it.name == "notes.txt" && it.state == "done" })

        // Duplicate file ("Copy of notes.txt") creates an independent encrypted copy
        controller.duplicateFile(noteNode.id)
        while (controller.processNextUpload() != null) { /* drain */ }
        assertTrue(repo.listChildren(folderId).any { it.name == "Copy of notes.txt" })

        // Download folder recursively preserving structure
        val dlRoot = tempDir.resolve("dl_out").toFile()
        val (dlFolders, dlFiles) = controller.downloadFolder(folderId, dlRoot)
        assertEquals(1, dlFolders)
        assertEquals(4, dlFiles)
        assertEquals("Hello preview!", dlRoot.resolve("Docs/notes.txt").readText())
        assertEquals("Hello preview!", dlRoot.resolve("Docs/Copy of notes.txt").readText())

        // Export all files from My Drive root
        val exportRoot = tempDir.resolve("export_out").toFile()
        val (expFolders, expFiles) = controller.exportAllFiles(exportRoot)
        assertEquals(1, expFolders)
        assertEquals(4, expFiles)
        assertTrue(exportRoot.resolve("Docs/report.pdf").isFile)

        // Storage dashboard stats
        val stats = controller.state.value.storageStats!!
        assertEquals(4, stats.fileCount)
        assertEquals(1, stats.folderCount)
        assertTrue((stats.byCategoryBytes[FileTypeFilter.PDFS] ?: 0L) > 0L)
        assertTrue((stats.byCategoryBytes[FileTypeFilter.IMAGES] ?: 0L) > 0L)

        // Bulk star & clear completed transfers
        val allChildIds = repo.listChildren(folderId).map { it.id }
        controller.bulkSetStarred(allChildIds, true)
        assertEquals(4, repo.listStarred().size)
        controller.clearCompletedTransfers()
        assertTrue(controller.state.value.transfers.none { it.state == "done" })
        assertTrue(controller.state.value.downloads.none { it.state == "done" })

        // Bulk trash & restore
        controller.bulkTrash(allChildIds)
        assertEquals(0, repo.listChildren(folderId).size)
        controller.bulkRestore(allChildIds)
        assertEquals(4, repo.listChildren(folderId).size)

        // Folder size summary & index integrity check
        val (fCount, fBytes) = controller.folderSizeSummary(folderId)
        assertEquals(4, fCount)
        assertTrue(fBytes > 0L)
        val (intFiles, intChunks, issues) = controller.verifyIndexIntegrity()
        assertEquals(4, intFiles)
        assertEquals(4, intChunks)
        assertTrue(issues.isEmpty())

        // Pause / Resume / Pause All / Resume All / Reset Stuck Uploading
        val pFile1 = tempDir.resolve("p1.txt").toFile().apply { writeText("pause test 1") }
        val pFile2 = tempDir.resolve("p2.txt").toFile().apply { writeText("pause test 2") }
        val t1 = controller.enqueueFileUpload(pFile1) as com.pdrive.shared.transfer.EnqueueResult.Queued
        val t2 = controller.enqueueFileUpload(pFile2) as com.pdrive.shared.transfer.EnqueueResult.Queued

        controller.pauseTransfer(t1.transferId)
        assertEquals("paused", controller.getTransfer(t1.transferId)!!.state)
        controller.resumeTransfer(t1.transferId)
        assertEquals("queued", controller.getTransfer(t1.transferId)!!.state)

        controller.pauseAllTransfers()
        assertEquals("paused", controller.getTransfer(t1.transferId)!!.state)
        assertEquals("paused", controller.getTransfer(t2.transferId)!!.state)
        // Paused transfers MUST NOT be picked up by processNextUpload
        assertEquals(null, controller.processNextUpload())

        controller.resumeAllTransfers()
        assertEquals("queued", controller.getTransfer(t1.transferId)!!.state)
        assertEquals("queued", controller.getTransfer(t2.transferId)!!.state)

        // Stuck "uploading" row resets back to "queued" on startup recovery
        repo.updateTransferState(t1.transferId, 0L, 0L, "uploading")
        controller.resetStuckUploadingTransfers()
        assertEquals("queued", controller.getTransfer(t1.transferId)!!.state)

        driver.close()
        vault.recoveryCode.close()
    }
}
