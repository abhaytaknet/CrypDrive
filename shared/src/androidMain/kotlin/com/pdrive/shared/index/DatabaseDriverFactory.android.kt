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

        return AndroidSqliteDriver(
            schema = DriveDatabase.Schema,
            context = context,
            name = dbPath,
            factory = factory
        )
    }
}
