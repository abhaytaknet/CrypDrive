package com.pdrive.shared.index

import app.cash.sqldelight.db.SqlDriver

/**
 * Platform-specific factory that opens an encrypted SQLCipher database for SQLDelight.
 */
expect class EncryptedDatabaseDriverFactory {
    fun createDriver(dbPath: String, encryptionKeyHex: String): SqlDriver
}
