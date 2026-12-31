package com.pdrive.shared.index

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.pdrive.shared.index.db.DriveDatabase
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File

/**
 * Windows / JVM implementation using sqlite-jdbc-crypt configured in SQLCipher v4 mode.
 */
actual class EncryptedDatabaseDriverFactory {
    actual fun createDriver(dbPath: String, encryptionKeyHex: String): SqlDriver {
        require(encryptionKeyHex.length == 64 && encryptionKeyHex.all { it in "0123456789abcdefABCDEF" }) {
            "Encryption key must be a 64-character hex string (256-bit key)."
        }

        val dbFile = File(dbPath)
        dbFile.parentFile?.mkdirs()

        val config = SQLiteMCSqlCipherConfig.getV4Defaults()
            .withRawUnsaltedKey(hexToBytes(encryptionKeyHex))
            .build()

        val driver = JdbcSqliteDriver(
            url = "jdbc:sqlite:${dbFile.absolutePath}",
            properties = config.toProperties()
        )

        // Verify the database is readable with this key and create schema if new
        DriveDatabase.Schema.create(driver)
        // Ensure existing databases receive the transfer_chunks staging table without data loss
        driver.execute(
            null,
            """
            CREATE TABLE IF NOT EXISTS transfer_chunks (
                transfer_id TEXT NOT NULL,
                chunk_index INTEGER NOT NULL,
                message_id INTEGER NOT NULL,
                cipher_size INTEGER NOT NULL,
                cipher_hash BLOB NOT NULL,
                PRIMARY KEY (transfer_id, chunk_index),
                FOREIGN KEY (transfer_id) REFERENCES transfers(id) ON DELETE CASCADE
            );
            """.trimIndent(),
            0
        )
        // SQLite disables foreign key enforcement by default per connection; enable so ON DELETE CASCADE works.
        driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
        return driver
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val idx = i * 2
            out[i] = ((hex[idx].digitToInt(16) shl 4) or hex[idx + 1].digitToInt(16)).toByte()
        }
        return out
    }
}
