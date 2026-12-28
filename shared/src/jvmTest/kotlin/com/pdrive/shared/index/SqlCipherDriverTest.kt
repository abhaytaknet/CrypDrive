package com.pdrive.shared.index

import com.pdrive.shared.index.db.DriveDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

/**
 * Phase 0 mandatory verification (Blueprint p.4):
 * Verifies that the Windows SQLCipher driver works with SQLDelight,
 * encrypts the database on disk (no plaintext header/content), and rejects wrong keys.
 */
class SqlCipherDriverTest {

    private val validKeyHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val wrongKeyHex = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

    @Test
    fun `encrypted SQLDelight database persists rows and hides plaintext on disk`(@TempDir tempDir: Path) {
        val dbFile = tempDir.resolve("vault_index.db").toFile()
        val factory = EncryptedDatabaseDriverFactory()

        // 1. Create encrypted DB and insert a node with a distinctive secret filename
        val driver = factory.createDriver(dbFile.absolutePath, validKeyHex)
        val db = DriveDatabase(driver)
        db.driveIndexQueries.insertNode(
            id = "node-1",
            parent_id = null,
            type = "file",
            name = "SUPER_SECRET_TAX_RETURN_2026.pdf",
            size = 4096L,
            mime = "application/pdf",
            created = 1700000000L,
            modified = 1700000000L,
            starred = 0L,
            trashed_at = null
        )
        assertEquals(1L, db.driveIndexQueries.countNodes().executeAsOne())
        driver.close()

        // 2. Verify raw bytes on disk do NOT contain SQLite plaintext header or filename
        val rawBytes = dbFile.readBytes()
        val rawAscii = String(rawBytes, Charsets.ISO_8859_1)
        assertFalse(rawAscii.startsWith("SQLite format 3"), "Database must be encrypted, not plaintext SQLite!")
        assertFalse(rawAscii.contains("SUPER_SECRET_TAX_RETURN_2026"), "Filename must not appear in plaintext on disk!")

        // 3. Re-open with the SAME key and verify row is intact
        val driverReopen = factory.createDriver(dbFile.absolutePath, validKeyHex)
        val dbReopen = DriveDatabase(driverReopen)
        val loaded = dbReopen.driveIndexQueries.selectNodeById("node-1").executeAsOne()
        assertEquals("SUPER_SECRET_TAX_RETURN_2026.pdf", loaded.name)
        driverReopen.close()

        // 4. Re-open with WRONG key must fail
        assertThrows(Exception::class.java) {
            val badDriver = factory.createDriver(dbFile.absolutePath, wrongKeyHex)
            try {
                DriveDatabase(badDriver).driveIndexQueries.countNodes().executeAsOne()
            } finally {
                badDriver.close()
            }
        }
    }
}
