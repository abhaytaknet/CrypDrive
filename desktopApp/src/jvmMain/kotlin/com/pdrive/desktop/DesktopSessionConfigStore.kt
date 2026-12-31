package com.pdrive.desktop

import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.zeroize
import com.pdrive.shared.security.WindowsDpapiVaultLocker
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

@Serializable
data class DesktopSessionConfig(
    val apiId: Int = 0,
    val apiHash: String = "",
    val tdlibDbKeyBase64: String? = null,
    val channelChatId: Long? = null,
    val channelTitle: String = "Personal Cloud Vault",
    val vaultHeaderJson: String? = null,
    val requirePasswordOnOpen: Boolean = false,
    val minimizeToTrayOnClose: Boolean = false,
    val autoSyncIntervalSeconds: Int = 60,
    val telegramDisplayName: String = "",
    val telegramUsername: String = "",
    val customDisplayName: String = ""
) {
    fun effectiveAccountName(): String =
        customDisplayName.trim()
            .ifBlank { telegramDisplayName.trim() }
            .ifBlank { "CrypDrive Account" }

    fun credentials(): TelegramApiCredentials? {
        val creds = TelegramApiCredentials(apiId = apiId, apiHash = apiHash)
        return creds.takeIf { it.isValid }
    }

    fun tdlibDbKeyBytes(): ByteArray? {
        val b64 = tdlibDbKeyBase64 ?: return null
        return runCatching { Base64.getDecoder().decode(b64) }.getOrNull()?.takeIf { it.size == 32 }
    }

    fun vaultHeader(json: Json = Json { ignoreUnknownKeys = true }): VaultHeader? {
        val raw = vaultHeaderJson ?: return null
        return runCatching { json.decodeFromString<VaultHeader>(raw) }.getOrNull()
    }

    override fun toString(): String =
        "DesktopSessionConfig(apiId=$apiId, apiHash=<redacted>, hasTdlibKey=${tdlibDbKeyBase64 != null}, channelChatId=$channelChatId, hasHeader=${vaultHeaderJson != null}, requirePasswordOnOpen=$requirePasswordOnOpen)"
}

sealed interface ConfigLoadResult {
    data object Missing : ConfigLoadResult
    data class Loaded(val config: DesktopSessionConfig) : ConfigLoadResult
    data class Error(val message: String) : ConfigLoadResult
}

/**
 * Persists desktop Telegram API credentials, TDLib DB encryption key, storage channel ID,
 * cached VaultHeader, and startup/tray preferences encrypted via Windows DPAPI (CurrentUser scope).
 *
 * Also migrates any legacy plaintext `tdlib_local.key` into DPAPI storage and deletes the plaintext file.
 */
class DesktopSessionConfigStore(
    private val baseDir: File
) {
    private val json = Json { ignoreUnknownKeys = true }
    // Keep legacy entropy label untouched so existing DPAPI blobs continue decrypting cleanly!
    private val locker = WindowsDpapiVaultLocker(
        storageFile = File(baseDir, "session_config.dpapi"),
        entropyLabel = "PersonalCloudDrive.DPAPI.SessionConfig.v1"
    )
    private val legacyTdlibKeyFile = File(baseDir, "tdlib_local.key")
    private val posixConfigFile = File(baseDir, "session_config.json")

    fun loadWithStatus(): ConfigLoadResult {
        baseDir.mkdirs()
        var config: DesktopSessionConfig? = null
        if (locker.isAvailable()) {
            if (locker.hasStoredKey()) {
                try {
                    val raw = locker.unprotectBytes()
                    config = try {
                        json.decodeFromString<DesktopSessionConfig>(String(raw, Charsets.UTF_8))
                    } finally {
                        raw.zeroize()
                    }
                } catch (e: Exception) {
                    return ConfigLoadResult.Error(e.message ?: "Failed to decrypt saved Windows session config.")
                }
            }
        } else if (posixConfigFile.isFile) {
            try {
                val rawText = posixConfigFile.readText(Charsets.UTF_8)
                config = json.decodeFromString<DesktopSessionConfig>(rawText)
            } catch (e: Exception) {
                return ConfigLoadResult.Error(e.message ?: "Failed to load saved Linux session config.")
            }
        }

        var effective = config ?: DesktopSessionConfig()

        // Migrate legacy plaintext tdlib_local.key into DPAPI storage and delete plaintext copy
        if (effective.tdlibDbKeyBase64 == null && legacyTdlibKeyFile.isFile && legacyTdlibKeyFile.length() == 32L) {
            val legacyBytes = legacyTdlibKeyFile.readBytes()
            try {
                effective = effective.copy(tdlibDbKeyBase64 = Base64.getEncoder().encodeToString(legacyBytes))
                if (locker.isAvailable() && save(effective)) {
                    legacyTdlibKeyFile.writeBytes(ByteArray(32))
                    legacyTdlibKeyFile.delete()
                }
            } finally {
                legacyBytes.zeroize()
            }
        }

        return if (config != null || effective.tdlibDbKeyBase64 != null) {
            ConfigLoadResult.Loaded(effective)
        } else {
            ConfigLoadResult.Missing
        }
    }

    fun load(): DesktopSessionConfig = when (val res = loadWithStatus()) {
        is ConfigLoadResult.Loaded -> res.config
        else -> DesktopSessionConfig()
    }

    fun getOrCreateTdlibDbKey(current: DesktopSessionConfig): Pair<DesktopSessionConfig, ByteArray> {
        val existing = current.tdlibDbKeyBytes()
        if (existing != null) return current to existing

        val newKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val updated = current.copy(tdlibDbKeyBase64 = Base64.getEncoder().encodeToString(newKey))
        save(updated)
        return updated to newKey
    }

    fun save(config: DesktopSessionConfig): Boolean {
        baseDir.mkdirs()
        if (locker.isAvailable()) {
            val encoded = json.encodeToString(config).toByteArray(Charsets.UTF_8)
            return try {
                locker.protectBytes(encoded)
                true
            } catch (_: Exception) {
                false
            } finally {
                encoded.zeroize()
            }
        }
        // Linux / macOS: store non-VaultMasterKey session config with strict owner-only 0600 permissions.
        // VaultMasterKey itself is NEVER written to disk without Windows DPAPI.
        return runCatching {
            val tmp = File(baseDir, "${posixConfigFile.name}.tmp")
            tmp.writeText(json.encodeToString(config), Charsets.UTF_8)
            runCatching {
                Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
            if (!tmp.renameTo(posixConfigFile)) {
                posixConfigFile.writeText(json.encodeToString(config), Charsets.UTF_8)
                tmp.delete()
            }
            runCatching {
                Files.setPosixFilePermissions(posixConfigFile.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
            true
        }.getOrDefault(false)
    }

    fun encodeVaultHeader(header: VaultHeader): String = json.encodeToString(header)

    fun clear() {
        locker.clearStoredKey()
        if (posixConfigFile.exists()) {
            runCatching { posixConfigFile.delete() }
        }
        if (legacyTdlibKeyFile.exists()) {
            runCatching { legacyTdlibKeyFile.writeBytes(ByteArray(32)) }
            legacyTdlibKeyFile.delete()
        }
    }
}
