package com.pdrive.shared.config

import java.io.File
import java.util.Properties

/**
 * Loads Telegram API credentials from a git-ignored local.properties file.
 * Returns null if missing or still containing placeholder values.
 */
object LocalPropertiesLoader {
    fun loadCredentials(projectRoot: File = File(".")): TelegramApiCredentials? {
        val candidates = listOf(
            File(projectRoot, "local.properties"),
            File(projectRoot.parentFile ?: projectRoot, "local.properties")
        )
        val file = candidates.firstOrNull { it.isFile } ?: return null

        val props = Properties()
        file.inputStream().use { props.load(it) }

        val apiId = props.getProperty("telegram.api_id")?.trim()?.toIntOrNull() ?: return null
        val apiHash = props.getProperty("telegram.api_hash")?.trim().orEmpty()
        val creds = TelegramApiCredentials(apiId = apiId, apiHash = apiHash)
        return creds.takeIf { it.isValid }
    }
}
