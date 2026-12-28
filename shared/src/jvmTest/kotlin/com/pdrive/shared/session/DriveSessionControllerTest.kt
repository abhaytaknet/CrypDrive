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
}
