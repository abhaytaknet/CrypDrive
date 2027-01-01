package com.pdrive.shared.security

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.FileKey
import com.pdrive.shared.crypto.InvalidCredentialsException
import com.pdrive.shared.crypto.ObjectType
import com.pdrive.shared.crypto.PdrvObjectCipher
import com.pdrive.shared.crypto.RecoveryCode
import com.pdrive.shared.crypto.TamperDetectedException
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.storage.CaptionType
import com.pdrive.shared.transfer.InMemoryChannelGateway
import com.pdrive.shared.transfer.TransferEngine
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Phase 7 Security Review & Edge-Case Verification Suite (Blueprint p.11).
 */
class SecurityHardeningTest {

    @Test
    fun pathSanitizerBlocksTraversalAndWindowsReservedNames(@TempDir tempDir: File) {
        val baseDir = File(tempDir, "downloads").apply { mkdirs() }
        val canonicalBase = baseDir.canonicalPath

        val attacks = listOf(
            "../../evil.exe",
            "..\\..\\Windows\\System32\\cmd.exe",
            "C:\\Users\\victim\\secret.txt",
            "/etc/passwd",
            "normal\u0000.txt",
            "CON",
            "nul.txt",
            "COM1.doc",
            "...",
            "   "
        )

        for (attack in attacks) {
            val safeFile = PathSanitizer.safeChildFile(baseDir, attack)
            assertTrue(
                safeFile.canonicalPath.startsWith(canonicalBase + File.separator),
                "Expected $safeFile to stay inside $canonicalBase"
            )
            assertFalse(safeFile.name.contains(".."))
            assertFalse(safeFile.name.contains("/") || safeFile.name.contains("\\"))
        }

        // Unicode / Hindi filenames must be preserved cleanly
        val hindiFile = PathSanitizer.safeChildFile(baseDir, "मेरी_फ़ाइल_2026.pdf")
        assertEquals("मेरी_फ़ाइल_2026.pdf", hindiFile.name)
    }

    @Test
    fun secretKeyTypesRedactToStringAndZeroizeOnClose() {
        val rawMaster = CryptoPrimitives.randomBytes(32)
        val created = VaultKeyManager.createVault("HardeningTestPass!2026".toCharArray())
        val fileKey = VaultKeyManager.generateFileKey()

        assertFalse(created.masterKey.toString().contains(rawMaster[0].toString()))
        assertTrue(created.masterKey.toString().contains("redacted"))
        assertTrue(fileKey.toString().contains("redacted"))
        assertTrue(created.recoveryCode.toString().contains("redacted"))

        // Closing must zeroize internal buffers
        val buffer = created.masterKey.withBytes { it }
        created.masterKey.close()
        assertTrue(buffer.all { it == 0.toByte() })
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { created.masterKey.copyBytes() }

        fileKey.close()
        assertTrue(fileKey.copyBytes().all { it == 0.toByte() })

        created.recoveryCode.close()
        assertTrue(created.recoveryCode.copyRawBytes().all { it == 0.toByte() })
    }

    @Test
    fun zeroPlaintextLeaksInTelegramCaptionsAndEdgeCaseRoundTrips(@TempDir tempDir: File) = runTest {
        val gateway = InMemoryChannelGateway()
        val channel = gateway.createPrivateStorageChannel("Hardened Vault")
        val created = VaultKeyManager.createVault("HardenedVaultPass#99".toCharArray())
        val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(
            File(tempDir, "hardened.db").absolutePath,
            dbKeyHex
        )

        try {
            val index = DriveIndexRepository(DriveDatabase(driver))
            val engine = TransferEngine(
                gateway = gateway,
                index = index,
                masterKey = created.masterKey,
                vaultId = created.header.vaultId,
                chatId = channel.chatId,
                tempDir = File(tempDir, "tmp")
            )

            // Edge case 1: 0-byte empty file
            val emptyFile = File(tempDir, "empty_doc.txt").apply { writeBytes(ByteArray(0)) }
            // Edge case 2: Hindi / Unicode filename
            val hindiPayload = "नमस्ते Personal Cloud Drive 2026".toByteArray(Charsets.UTF_8)
            val hindiFile = File(tempDir, "दस्तावेज़_2026.txt").apply { writeBytes(hindiPayload) }

            engine.enqueueUpload(emptyFile, parentId = null, mime = "text/plain")
            engine.enqueueUpload(hindiFile, parentId = null, mime = "text/plain")
            while (engine.processNextTransfer() != null) {
                // drain
            }

            // Verify zero plaintext leaks in Telegram message captions (only enum values allowed)
            val allowedCaptions = setOf(
                CaptionType.OBJECT, CaptionType.JOURNAL, CaptionType.SNAPSHOT, CaptionType.HEADER
            )
            val allMsgs = gateway.listMessagesAfter(channel.chatId, 0L)
            assertTrue(allMsgs.isNotEmpty())
            assertTrue(allMsgs.all { it.captionType in allowedCaptions })

            // Verify 0-byte file download round-trip
            val emptyNode = index.listChildren(null).firstOrNull { it.name == "empty_doc.txt" }
            assertNotNull(emptyNode)
            val emptyOut = File(tempDir, "empty_out.txt")
            engine.downloadFile(emptyNode!!.id, emptyOut)
            assertEquals(0L, emptyOut.length())

            // Verify Unicode/Hindi file download round-trip
            val hindiNode = index.listChildren(null).firstOrNull { it.name == "दस्तावेज़_2026.txt" }
            assertNotNull(hindiNode)
            val hindiOut = File(tempDir, "hindi_out.txt")
            engine.downloadFile(hindiNode!!.id, hindiOut)
            assertArrayEquals(hindiPayload, hindiOut.readBytes())

            // Edge case 3: Wrong password must throw InvalidCredentialsException
            assertThrows(InvalidCredentialsException::class.java) {
                VaultKeyManager.unlockWithPassword(created.header, "DefinitelyWrongPass!".toCharArray())
            }

            // Edge case 4: Truncated PDRV ciphertext must throw TamperDetectedException
            val fk = VaultKeyManager.generateFileKey()
            val ct = PdrvObjectCipher.encryptBytes(
                plaintext = "integrity-check".toByteArray(),
                fileKey = fk,
                fileId = CryptoPrimitives.randomBytes(16),
                chunkIndex = 0,
                chunkCount = 1,
                objectType = ObjectType.FILE_CHUNK
            )
            val truncated = ct.copyOf(ct.size - 5)
            assertThrows(TamperDetectedException::class.java) {
                PdrvObjectCipher.decryptBytes(truncated, fk)
            }
            fk.close()
        } finally {
            driver.close()
            created.masterKey.close()
        }
    }
}
