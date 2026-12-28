package com.pdrive.shared.crypto

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VaultKeyManagerTest {

    // Slightly smaller memory for fast unit test execution while still exercising Argon2id v1.3
    private val testMemoryKiB = 16_384
    private val testIterations = 2
    private val testParallelism = 2

    @Test
    fun `create vault, unlock with password and recovery code, reject wrong credentials`() {
        val password = "correct-horse-battery-staple-2026".toCharArray()
        val created = VaultKeyManager.createVault(
            password = password,
            memoryKiB = testMemoryKiB,
            iterations = testIterations,
            parallelism = testParallelism
        )

        val expectedVmk = created.masterKey.copyBytes()
        val recoveryText = created.recoveryCode.toDisplayString()

        // JSON round-trip of VaultHeader (as pinned in Telegram channel)
        val json = Json.encodeToString(created.header)
        val decodedHeader = Json.decodeFromString<VaultHeader>(json)
        assertEquals(created.header, decodedHeader)

        // 1. Unlock with correct password succeeds and yields identical VMK
        VaultKeyManager.unlockWithPassword(decodedHeader, password).use { unlocked ->
            assertArrayEquals(expectedVmk, unlocked.copyBytes())
        }

        // 2. Wrong password MUST fail
        assertThrows(InvalidCredentialsException::class.java) {
            VaultKeyManager.unlockWithPassword(decodedHeader, "wrong-password-123".toCharArray())
        }

        // 3. Unlock with parsed paper recovery code (including lowercase / ambiguous chars I,L,O)
        val messyUserInput = recoveryText.lowercase().replace('1', 'l').replace('0', 'o')
        RecoveryCode.parse(messyUserInput).use { parsedCode ->
            VaultKeyManager.unlockWithRecoveryCode(decodedHeader, parsedCode).use { unlocked ->
                assertArrayEquals(expectedVmk, unlocked.copyBytes())
            }
        }

        // 4. Corrupted recovery code fails checksum immediately
        val badRecoveryText = recoveryText.dropLast(1) + if (recoveryText.last() == 'A') 'B' else 'A'
        assertThrows(InvalidCredentialsException::class.java) {
            RecoveryCode.parse(badRecoveryText)
        }

        // 5. Another random recovery code fails unwrap
        RecoveryCode.generate().use { otherCode ->
            assertThrows(InvalidCredentialsException::class.java) {
                VaultKeyManager.unlockWithRecoveryCode(decodedHeader, otherCode)
            }
        }

        // 6. Tampering vaultId in header breaks AAD and fails unlock
        val tamperedHeader = decodedHeader.copy(vaultId = "00000000-0000-0000-0000-000000000000")
        assertThrows(InvalidCredentialsException::class.java) {
            VaultKeyManager.unlockWithPassword(tamperedHeader, password)
        }

        created.masterKey.close()
        created.recoveryCode.close()
    }

    @Test
    fun `changing password only re-wraps master key without changing VMK or recovery code`() {
        val oldPass = "first-vault-passphrase".toCharArray()
        val newPass = "second-stronger-passphrase".toCharArray()
        val created = VaultKeyManager.createVault(oldPass, testMemoryKiB, testIterations, testParallelism)
        val originalVmk = created.masterKey.copyBytes()

        val rotatedHeader = VaultKeyManager.changePassword(created.header, created.masterKey, newPass)
        assertNotEquals(created.header.kdf.saltBase64, rotatedHeader.kdf.saltBase64)

        // Old password must fail on rotated header
        assertThrows(InvalidCredentialsException::class.java) {
            VaultKeyManager.unlockWithPassword(rotatedHeader, oldPass)
        }

        // New password must unlock the exact same VMK
        VaultKeyManager.unlockWithPassword(rotatedHeader, newPass).use { unlocked ->
            assertArrayEquals(originalVmk, unlocked.copyBytes())
        }

        // Recovery code still unlocks the exact same VMK
        VaultKeyManager.unlockWithRecoveryCode(rotatedHeader, created.recoveryCode).use { unlocked ->
            assertArrayEquals(originalVmk, unlocked.copyBytes())
        }

        created.masterKey.close()
        created.recoveryCode.close()
    }

    @Test
    fun `file key wrapping binds fileId and versionId via AAD`() {
        val vmk = VaultMasterKey(CryptoPrimitives.randomBytes(32))
        val fileKey = VaultKeyManager.generateFileKey()
        val fileId1 = CryptoPrimitives.randomBytes(16)
        val fileId2 = CryptoPrimitives.randomBytes(16)

        val wrapped = VaultKeyManager.wrapFileKey(vmk, fileId1, "ver-1", fileKey)

        // Correct (fileId, versionId) unwraps cleanly
        VaultKeyManager.unwrapFileKey(vmk, fileId1, "ver-1", wrapped).use { unwrapped ->
            assertArrayEquals(fileKey.copyBytes(), unwrapped.copyBytes())
        }

        // Swapped fileId MUST fail
        assertThrows(TamperDetectedException::class.java) {
            VaultKeyManager.unwrapFileKey(vmk, fileId2, "ver-1", wrapped)
        }

        // Swapped versionId MUST fail
        assertThrows(TamperDetectedException::class.java) {
            VaultKeyManager.unwrapFileKey(vmk, fileId1, "ver-2", wrapped)
        }

        // Domain-separated subkeys are distinct
        val dbKey = VaultKeyManager.deriveIndexDbKeyHex(vmk, "vault-1")
        val tdKey = VaultKeyManager.deriveTdlibDbKey(vmk, "vault-1").toHexString()
        val hmacKey = VaultKeyManager.deriveContentHmacKey(vmk, "vault-1").toHexString()
        assertEquals(64, dbKey.length)
        assertNotEquals(dbKey, tdKey)
        assertNotEquals(dbKey, hmacKey)
        assertNotEquals(tdKey, hmacKey)

        fileKey.close()
        vmk.close()
    }

    @Test
    fun `recovery code partial group verification works for paper backup check`() {
        RecoveryCode.generate().use { code ->
            val groups = code.toDisplayString().split("-")
            assertEquals(11, groups.size)
            assertTrue(code.verifyGroups(mapOf(2 to groups[1], 7 to groups[6].lowercase())))
            assertFalse(code.verifyGroups(mapOf(2 to "ZZZZZ")))
        }
    }

    @Test
    fun `default blueprint Argon2id settings (64 MiB, 3 iter, p=4) succeed`() {
        val created = VaultKeyManager.createVault("blueprint-default-check".toCharArray())
        assertEquals(65_536, created.header.kdf.memoryKiB)
        assertEquals(3, created.header.kdf.iterations)
        assertEquals(4, created.header.kdf.parallelism)
        VaultKeyManager.unlockWithPassword(created.header, "blueprint-default-check".toCharArray()).use { unlocked ->
            assertArrayEquals(created.masterKey.copyBytes(), unlocked.copyBytes())
        }
        created.masterKey.close()
        created.recoveryCode.close()
    }
}
