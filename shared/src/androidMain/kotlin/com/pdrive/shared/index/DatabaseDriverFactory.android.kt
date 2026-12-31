package com.pdrive.shared.index

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.pdrive.shared.index.db.DriveDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Android implementation using SQLCipher for Android with SQLDelight.
 */
actual class EncryptedDatabaseDriverFactory(
    private val context: Context
) {
    actual fun createDriver(dbPath: String, encryptionKeyHex: String): SqlDriver {
        require(encryptionKeyHex.length == 64 && encryptionKeyHex.all { it in "0123456789abcdefABCDEF" }) {
            "Encryption key must be a 64-character hex string (256-bit key)."
        }
        System.loadLibrary("sqlcipher")

        val keyBytes = "x'$encryptionKeyHex'".toByteArray(Charsets.UTF_8)
        val factory = SupportOpenHelperFactory(keyBytes)

        val driver = AndroidSqliteDriver(
            schema = DriveDatabase.Schema,
            context = context,
            name = dbPath,
            factory = factory,
            callback = object : AndroidSqliteDriver.Callback(DriveDatabase.Schema) {
                override fun onConfigure(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }

                override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    super.onOpen(db)
                    // Ensure existing pre-v1.0.1 databases receive the transfer_chunks table without data loss
                    db.execSQL(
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
                        """.trimIndent()
                    )
                }
            }
        )
        return driver
    }
}
