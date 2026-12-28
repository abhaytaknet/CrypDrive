package com.pdrive.shared.security

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.VaultMasterKey
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class WindowsDpapiVaultLockerTest {

    @Test
    fun dpapiProtectsUnprotectsAndRejectsTampering(@TempDir tempDir: File) {
        assumeTrue(WindowsDpapiVaultLocker.isWindows(), "DPAPI test runs on Windows only")

        val blobFile = File(tempDir, "test_dpapi.bin")
        val locker = WindowsDpapiVaultLocker(blobFile)
        assertFalse(locker.hasStoredKey())

        val originalBytes = CryptoPrimitives.randomBytes(32)
        VaultMasterKey(originalBytes).use { masterKey ->
            locker.protectMasterKey(masterKey)
        }

        assertTrue(locker.hasStoredKey())
        val storedBytes = blobFile.readBytes()
        assertFalse(storedBytes.contentEquals(originalBytes))

        locker.unprotectMasterKey().use { recovered ->
            assertArrayEquals(originalBytes, recovered.copyBytes())
        }

        storedBytes[storedBytes.size / 2] = (storedBytes[storedBytes.size / 2].toInt() xor 0xFF).toByte()
        blobFile.writeBytes(storedBytes)
        assertThrows(IllegalStateException::class.java) {
            locker.unprotectMasterKey()
        }

        locker.clearStoredKey()
        assertFalse(locker.hasStoredKey())
    }
}
