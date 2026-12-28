package com.pdrive.shared.config

/**
 * Telegram API credentials supplied from local git-ignored config (local.properties)
 * or entered by the user at runtime. Never hard-code or log apiHash.
 */
data class TelegramApiCredentials(
    val apiId: Int,
    val apiHash: String
) {
    val isValid: Boolean
        get() = apiId > 0 && apiHash.isNotBlank() && apiHash != "REPLACE_WITH_YOUR_API_HASH"

    override fun toString(): String = "TelegramApiCredentials(apiId=$apiId, apiHash=<redacted>)"
}

/**
 * Runtime storage paths for TDLib database, downloaded files, and encrypted SQLite index.
 */
data class StoragePaths(
    val tdlibDatabaseDir: String,
    val tdlibFilesDir: String,
    val indexDbPath: String,
    val tempDir: String
)
