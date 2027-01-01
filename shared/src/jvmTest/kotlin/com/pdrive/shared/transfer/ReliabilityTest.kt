package com.pdrive.shared.transfer

import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.media.CameraBackupManager
import com.pdrive.shared.media.CameraMediaCandidate
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.storage.CaptionType
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReliabilityTest {
    @TempDir lateinit var root: File

    private class Device(val folder: File, val gateway: InMemoryChannelGateway = InMemoryChannelGateway()) : AutoCloseable {
        val vault = VaultKeyManager.createVault("sample-password".toCharArray(), 16384, 2, 2)
        val vaultId = vault.header.vaultId
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(File(folder, "index.db").absolutePath, dbKey)
        val repo = DriveIndexRepository(DriveDatabase(driver))
        val engine = TransferEngine(gateway, repo, vault.masterKey, vaultId, 100L, folder, chunkSizeBytes = 4096)
        val controller = DriveSessionController(gateway, repo, engine, vault.header, vault.masterKey, 100L, folder)
        val source = File(folder, "demo.dat").apply { writeBytes(ByteArray(9000) { it.toByte() }) }

        suspend fun upload(): String {
            engine.enqueueUpload(source, null)
            return (engine.processNextTransfer() as TransferOutcome.Completed).nodeId
        }

        override fun close() {
            controller.lockVault()
            driver.close()
            vault.recoveryCode.close()
        }
    }

    @Test
    fun `lock rejects writes then reauthentication restores transfers and preserves existing downloads`() = runTest {
        Device(root).use { d ->
            val id = d.upload()
            d.controller.lockVault()
            assertTrue(runCatching { d.upload() }.exceptionOrNull() is IllegalStateException)
            d.controller.unlockWithKey(VaultKeyManager.unlockWithPassword(d.vault.header, "sample-password".toCharArray()))
            val file = File(root, "result")
            d.engine.downloadFile(id, file)
            assertArrayEquals(d.source.readBytes(), file.readBytes())
            file.writeText("existing")
            assertTrue(runCatching { d.engine.downloadFile(id, file) }.isFailure)
            assertEquals("existing", file.readText())
            val next = d.upload()
            d.controller.rebuildIndex()
            assertNotNull(d.repo.getNode(next))
        }
    }

    @Test
    fun `snapshot includes earlier unseen remote journal and fallback tries older snapshot then full history`() = runTest {
        Device(root).use { d ->
            val other = EncryptedDatabaseDriverFactory().createDriver(File(root, "other.db").absolutePath, d.dbKey)
            try {
                val remote = TransferEngine(d.gateway, DriveIndexRepository(DriveDatabase(other)), d.vault.masterKey, d.vaultId, 100, root)
                remote.publishAndApplyJournal(JournalOperation.CreateFolder("remote", null, "First", 1))
                d.controller.createFolder("Second")
                val first = d.engine.publishPinnedSnapshot()
                assertEquals(2L, d.repo.countNodes())
                d.controller.createFolder("Third")
                val second = d.engine.publishPinnedSnapshot()
                d.gateway.tamperMessageByte(second, 15)
                assertEquals(first, d.controller.rebuildIndex().snapshotMessageId)
                assertEquals(3L, d.repo.countNodes())
                d.gateway.tamperMessageByte(first, 15)
                assertFalse(d.controller.rebuildIndex().usedSnapshot)
                assertNotNull(d.repo.getNode("remote"))
                val missing = d.gateway.messages.first { it.captionType == CaptionType.JOURNAL }
                d.gateway.messages.remove(missing)
                assertTrue(runCatching { d.controller.rebuildIndex() }.isFailure)
                assertNotNull(d.repo.getNode("remote"))
                d.gateway.messages.add(missing)
                d.gateway.tamperMessageByte(d.gateway.messages.last { it.captionType == CaptionType.JOURNAL }.messageId, 16)
                assertTrue(runCatching { d.controller.rebuildIndex() }.isFailure)
                assertEquals(3L, d.repo.countNodes())
            } finally { other.close() }
        }
    }

    @Test
    fun `failed journal keeps chunks and failed cleanup retries after restart`() = runTest {
        Device(root).use { d ->
            val id = d.upload()
            val ids = d.repo.getMessageIdsForNode(id)
            d.controller.moveToTrash(id)
            d.gateway.floodWaitOnNextUploadSeconds = 1
            assertTrue(runCatching { d.controller.permanentlyDeleteNode(id) }.isFailure)
            assertNotNull(d.repo.getNode(id))
            assertTrue(ids.all { target -> d.gateway.messages.any { it.messageId == target } })
            d.gateway.failDelete = true
            d.controller.permanentlyDeleteNode(id)
            assertNull(d.repo.getNode(id))
            assertEquals(ids.toSet(), d.repo.pendingDeletes().toSet())
            d.gateway.failDelete = false
            TransferEngine(d.gateway, d.repo, d.vault.masterKey, d.vaultId, 100L, root).syncJournalFromChannel()
            assertTrue(d.repo.pendingDeletes().isEmpty())
            assertTrue(d.gateway.messages.none { it.messageId in ids })
        }
    }

    @Test
    fun `cancel failed camera upload cleans partial chunks and next scan retries`() = runTest {
        Device(root).use { d ->
            val backup = CameraBackupManager(d.repo, d.engine, d.vault.masterKey, d.vaultId)
            val item = CameraMediaCandidate("camera:test", d.source, "image/jpeg")
            val batch = listOf(item)
            assertEquals(1, backup.scanAndEnqueue(batch).queuedForUpload)
            d.gateway.failOnObjectUploadNumber = 2
            val failed = d.engine.processNextTransfer() as TransferOutcome.Failed
            assertNull(d.repo.getBackupItemByUri(item.mediaUri))
            d.engine.cancelTransfer(failed.transferId)
            assertTrue(d.gateway.messages.none { it.captionType == CaptionType.OBJECT })
            assertEquals(1, backup.scanAndEnqueue(batch).queuedForUpload)
            val uploaded = d.engine.processNextTransfer() as TransferOutcome.Completed
            assertEquals(uploaded.nodeId, d.repo.getBackupItemByUri(item.mediaUri)?.node_id)
            assertEquals(1, backup.scanAndEnqueue(batch).skippedAlreadyBackedUp)
        }
    }

    @Test
    fun `locking during an upload preserves confirmed chunks and resumes with the new session`() = runTest {
        Device(root).use { d ->
            d.engine.enqueueUpload(d.source, null)
            d.engine.processNextTransfer { _, _ -> d.controller.lockVault() }
            assertEquals(1, d.gateway.uploadCounter)
            assertEquals("queued", d.repo.listTransfers().single().state)
            d.controller.unlockWithKey(VaultKeyManager.unlockWithPassword(d.vault.header, "sample-password".toCharArray()))
            val id = (d.engine.processNextTransfer() as TransferOutcome.Completed).nodeId
            assertEquals(3, d.gateway.uploadCounter)
            assertArrayEquals(d.source.readBytes(), d.controller.downloadFileBytes(id))
        }
    }

    @Test
    fun `clearing caches leaves staged files and active downloads untouched`() {
        val staged = File(root, "tmp/copy_staging/item").apply { parentFile.mkdirs(); writeText("queued") }
        val download = File(root, "tmp/download.part").apply { writeText("busy") }
        val cache = File(root, "tmp/stream_cache/video").apply { parentFile.mkdirs(); writeText("cache") }
        assertEquals(5L, com.pdrive.shared.storage.DriveCache.clear(root))
        assertFalse(cache.exists())
        assertTrue(download.exists() && staged.exists())
    }

    @Test
    fun `large snapshot import rolls back if a later version cannot be decoded`() {
        Device(root).use { d ->
            val snapshot = d.repo.exportSnapshot(d.vaultId).copy(
                nodes = List(2500) {
                    com.pdrive.shared.index.SnapshotNode("id$it", null, "folder", "folder$it", 0, null, 1, 1, false, null)
                }
            )
            d.repo.importSnapshot(snapshot)
            d.controller.refresh()
            assertEquals(2500, d.controller.state.value.items.size)
            val bad = snapshot.copy(nodes = emptyList(), versions = listOf(
                com.pdrive.shared.index.SnapshotVersion("v", "missing", "!", "", "", 1, 1)
            ))
            assertTrue(runCatching { d.repo.replaceIndex(bad, emptyList()) }.isFailure)
            assertEquals(2500L, d.repo.countNodes())
        }
    }

    @Test
    fun `mid-upload same-length source mutation resets upload instead of publishing mismatched HMAC`() = runTest {
        Device(root).use { d ->
            val src = File(root, "mutable.dat").apply { writeBytes(ByteArray(10_000) { 0x11 }) }
            d.engine.enqueueUpload(src, null)
            var mutated = false
            val res = d.engine.processNextTransfer { _, prog ->
                if (!mutated && prog.transferredBytes >= 4096L) {
                    mutated = true
                    // Overwrite last chunk with same total length mid-upload
                    val replacement = ByteArray(10_000) { if (it >= 8192) 0x77 else 0x11 }
                    src.writeBytes(replacement)
                }
            }
            assertTrue(res is TransferOutcome.Failed, "Expected mid-upload mutation to fail safely, got: $res")
            assertEquals(0L, d.repo.countNodes(), "Corrupt file must NOT enter index")
            assertEquals("queued", d.repo.listTransfers().single().state, "Transfer should re-queue cleanly")
            // Retry now uploads consistent mutated bytes and downloads cleanly
            val ok = d.engine.processNextTransfer() as TransferOutcome.Completed
            val downloaded = File(root, "verified.dat")
            d.engine.downloadFile(ok.nodeId, downloaded)
            assertArrayEquals(src.readBytes(), downloaded.readBytes())
        }
    }

    @Test
    fun `bulkMove reports exact moved count and failed names on partial failure`() = runTest {
        Device(root).use { d ->
            val f1 = d.controller.createFolder("A")
            val f2 = d.controller.createFolder("B")
            val dest = d.controller.createFolder("Dest")
            val sub = d.controller.createFolder("Sub", parentId = f2)
            // Moving f2 into its own descendant (sub) fails; moving f1 succeeds
            val res = d.controller.bulkMove(listOf(f1, f2), sub)
            assertEquals(1, res.movedCount)
            assertEquals(listOf("B"), res.failedNames)
            assertEquals(sub, d.repo.getNode(f1)?.parent_id)
            assertNull(d.repo.getNode(f2)?.parent_id)
            assertNotNull(dest)
        }
    }

    @Test
    fun `pendingDeletes persist across real database close and reopen`() = runTest {
        val dbFile = File(root, "persist.db")
        val vault = VaultKeyManager.createVault("persist-pass".toCharArray(), 16384, 2, 2)
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vault.masterKey, vault.header.vaultId)
        val gw = InMemoryChannelGateway()
        val src = File(root, "del.bin").apply { writeBytes(ByteArray(5000) { 0x42 }) }
        val chunkIds: List<Long>

        val d1 = EncryptedDatabaseDriverFactory().createDriver(dbFile.absolutePath, dbKey)
        try {
            val repo1 = DriveIndexRepository(DriveDatabase(d1))
            val eng1 = TransferEngine(gw, repo1, vault.masterKey, vault.header.vaultId, 100L, root, chunkSizeBytes = 4096)
            val ctrl1 = DriveSessionController(gw, repo1, eng1, vault.header, vault.masterKey, 100L, root)
            eng1.enqueueUpload(src, null)
            val nodeId = (eng1.processNextTransfer() as TransferOutcome.Completed).nodeId
            chunkIds = repo1.getMessageIdsForNode(nodeId)
            ctrl1.moveToTrash(nodeId)
            gw.failDelete = true
            ctrl1.permanentlyDeleteNode(nodeId)
            assertEquals(chunkIds.toSet(), repo1.pendingDeletes().toSet())
        } finally {
            d1.close()
        }

        // Reopen brand-new driver from disk after full close
        val d2 = EncryptedDatabaseDriverFactory().createDriver(dbFile.absolutePath, dbKey)
        try {
            val repo2 = DriveIndexRepository(DriveDatabase(d2))
            assertEquals(chunkIds.toSet(), repo2.pendingDeletes().toSet())
            gw.failDelete = false
            TransferEngine(gw, repo2, vault.masterKey, vault.header.vaultId, 100L, root).syncJournalFromChannel()
            assertTrue(repo2.pendingDeletes().isEmpty())
            assertTrue(gw.messages.none { it.messageId in chunkIds })
        } finally {
            d2.close()
            vault.masterKey.close()
            vault.recoveryCode.close()
        }
    }
}
