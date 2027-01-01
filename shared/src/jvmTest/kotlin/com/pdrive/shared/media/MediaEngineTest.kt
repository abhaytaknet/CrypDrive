package com.pdrive.shared.media

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.TamperDetectedException
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.transfer.InMemoryChannelGateway
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

class MediaEngineTest {

    @Test
    fun cameraBackupDeduplicatesAndEncryptedThumbnailsAndRangeStreamingWork(@TempDir tempDir: File) = runTest {
        val gateway = InMemoryChannelGateway()
        val channel = gateway.createPrivateStorageChannel("Media Vault")
        val created = VaultKeyManager.createVault("MediaPhase6Pass!2026".toCharArray())
        val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(
            File(tempDir, "media_index.db").absolutePath,
            dbKeyHex
        )

        try {
            val index = DriveIndexRepository(DriveDatabase(driver))
            val engine = com.pdrive.shared.transfer.TransferEngine(
                gateway = gateway,
                index = index,
                masterKey = created.masterKey,
                vaultId = created.header.vaultId,
                chatId = channel.chatId,
                tempDir = File(tempDir, "tmp")
            )

            // 1. Camera Backup deduplication test
            val photo1 = File(tempDir, "IMG_001.jpg").apply { writeBytes(CryptoPrimitives.randomBytes(8 * 1024)) }
            val photo1Copy = File(tempDir, "IMG_001_copy.jpg").apply { writeBytes(photo1.readBytes()) }
            val backupMgr = CameraBackupManager(index, engine, created.masterKey, created.header.vaultId)

            val firstScan = backupMgr.scanAndEnqueue(
                listOf(
                    CameraMediaCandidate("content://media/1", photo1, "image/jpeg"),
                    CameraMediaCandidate("content://media/2", photo1Copy, "image/jpeg")
                )
            )
            assertEquals(1, firstScan.queuedForUpload)
            assertEquals(1, firstScan.skippedDuplicateContent)

            // A pending upload suppresses duplicate queue entries but is not a confirmed backup.
            val secondScan = backupMgr.scanAndEnqueue(
                listOf(CameraMediaCandidate("content://media/1", photo1, "image/jpeg"))
            )
            assertEquals(0, secondScan.queuedForUpload)
            assertEquals(0, secondScan.skippedAlreadyBackedUp)
            assertEquals(1, secondScan.skippedDuplicateContent)

            // 2. Encrypted Thumbnail Service round-trip & tamper check
            val thumbDir = File(tempDir, "thumbs")
            val thumbSvc = EncryptedThumbnailService(created.masterKey, created.header.vaultId, thumbDir)
            val rawThumb = CryptoPrimitives.randomBytes(4096)
            val cachedThumbFile = thumbSvc.encryptAndCacheThumbnail("node-1", "ver-1", rawThumb)
            assertTrue(cachedThumbFile.isFile)
            assertArrayEquals(rawThumb, thumbSvc.loadDecryptedThumbnail("node-1", "ver-1"))

            // Tamper with cached encrypted thumbnail -> must throw TamperDetectedException
            val tampered = cachedThumbFile.readBytes()
            tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0xFF).toByte()
            cachedThumbFile.writeBytes(tampered)
            assertThrows(TamperDetectedException::class.java) {
                thumbSvc.loadDecryptedThumbnail("node-1", "ver-1")
            }

            // 3. Multi-segment random-access video streaming + Windows localhost 206 Range server
            // Create a 2.5 MiB synthetic video spanning 3 x 1 MiB PDRV segments
            val videoBytes = CryptoPrimitives.randomBytes(2 * 1024 * 1024 + 512 * 1024)
            val videoFile = File(tempDir, "clip.mp4").apply { writeBytes(videoBytes) }
            engine.enqueueUpload(videoFile, parentId = null, mime = "video/mp4")
            while (engine.processNextTransfer() != null) {
                // drain upload queue
            }
            val videoNode = index.listChildren(null).firstOrNull { it.name == "clip.mp4" }
            assertNotNull(videoNode)

            val streamSource = EncryptedMediaStreamSource(
                gateway = gateway,
                index = index,
                masterKey = created.masterKey,
                chatId = channel.chatId,
                encryptedChunkCacheDir = File(tempDir, "stream_cache")
            )

            // Seek across segment 0 -> segment 1 boundary (offset 1 MiB - 100 to 1 MiB + 100)
            val boundaryStart = (1024 * 1024 - 100).toLong()
            val boundaryEnd = (1024 * 1024 + 99).toLong()
            val boundarySlice = streamSource.readRange(videoNode!!.id, boundaryStart, boundaryEnd)
            assertArrayEquals(
                videoBytes.copyOfRange(boundaryStart.toInt(), boundaryEnd.toInt() + 1),
                boundarySlice
            )

            // Test live localhost loopback HTTP Range server
            LocalLoopbackMediaServer(streamSource).use { server ->
                server.start()
                val validUri = server.createStreamUri(videoNode.id)

                // Valid token + Range request -> 206 Partial Content with exact bytes
                val conn = (validUri.toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=$boundaryStart-$boundaryEnd")
                }
                assertEquals(206, conn.responseCode)
                assertEquals("bytes $boundaryStart-$boundaryEnd/${videoBytes.size}", conn.getHeaderField("Content-Range"))
                val httpBody = conn.inputStream.use { it.readBytes() }
                assertArrayEquals(boundarySlice, httpBody)
                conn.disconnect()

                // Invalid token -> 403 Forbidden
                val badUri = URI("http", null, validUri.host, validUri.port, "/stream/0000deadbeef", null, null)
                val badConn = (badUri.toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                }
                assertEquals(403, badConn.responseCode)
                badConn.disconnect()

                // Out-of-bounds range -> 416 Range Not Satisfiable
                val oobConn = (validUri.toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=99999999-100000000")
                }
                assertEquals(416, oobConn.responseCode)
                oobConn.disconnect()
            }
        } finally {
            driver.close()
            created.masterKey.close()
        }
    }
}
