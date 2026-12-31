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
        val snapshotBytes = originalBytes.copyOf()
        assertFalse(snapshotBytes.all { it == 0.toByte() }, "Generated random key must not be all zeros")
        VaultMasterKey(originalBytes).use { masterKey ->
            // Caller zeroizing its source array after constructing VaultMasterKey must NOT corrupt the key
            originalBytes.fill(0)
            locker.protectMasterKey(masterKey)
        }

        assertTrue(locker.hasStoredKey())
        val storedBytes = blobFile.readBytes()
        assertFalse(storedBytes.contentEquals(snapshotBytes))

        locker.unprotectMasterKey().use { recovered ->
            val recoveredBytes = recovered.copyBytes()
            assertFalse(recoveredBytes.all { it == 0.toByte() }, "Unprotected VaultMasterKey must not be zeroized")
            assertArrayEquals(snapshotBytes, recoveredBytes)
        }

        storedBytes[storedBytes.size / 2] = (storedBytes[storedBytes.size / 2].toInt() xor 0xFF).toByte()
        blobFile.writeBytes(storedBytes)
        assertThrows(IllegalStateException::class.java) {
            locker.unprotectMasterKey()
        }

        locker.clearStoredKey()
        assertFalse(locker.hasStoredKey())

        // Verify custom-entropy protectBytes / unprotectBytes rejects mismatched entropy
        val cfgFile = File(tempDir, "session_cfg.dpapi")
        val cfgLocker = WindowsDpapiVaultLocker(cfgFile, entropyLabel = "Test.Entropy.A")
        val wrongEntropyLocker = WindowsDpapiVaultLocker(cfgFile, entropyLabel = "Test.Entropy.B")
        val payload = "secret-session-config".toByteArray(Charsets.UTF_8)
        cfgLocker.protectBytes(payload)
        assertArrayEquals(payload, cfgLocker.unprotectBytes())
        assertThrows(IllegalStateException::class.java) {
            wrongEntropyLocker.unprotectBytes()
        }
        cfgLocker.clearStoredKey()
    }
}
