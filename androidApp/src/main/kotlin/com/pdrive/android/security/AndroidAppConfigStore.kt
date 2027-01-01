package com.pdrive.android.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.zeroize
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class AndroidSessionConfig(
    val apiId: Int = 0,
    val apiHash: String = "",
    val tdlibDbKeyBase64: String? = null,
    val channelChatId: Long? = null,
    val channelTitle: String = "Personal Cloud Vault",
    val vaultHeaderJson: String? = null,
    val cameraBackupEnabled: Boolean = false,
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
        return runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull()?.takeIf { it.size == 32 }
    }

    fun vaultHeader(json: Json = Json { ignoreUnknownKeys = true }): VaultHeader? {
        val raw = vaultHeaderJson ?: return null
        return runCatching { json.decodeFromString<VaultHeader>(raw) }.getOrNull()
    }

    override fun toString(): String =
        "AndroidSessionConfig(apiId=$apiId, apiHash=<redacted>, hasTdlibKey=${tdlibDbKeyBase64 != null}, channelChatId=$channelChatId, hasHeader=${vaultHeaderJson != null})"
}

/**
 * Encrypts non-VaultMasterKey app session config (Telegram API credentials, TDLib DB key,
 * storage channel ID, cached VaultHeader) using a dedicated Android Keystore AES-256-GCM key.
 *
 * Kept strictly separate from [AndroidKeystoreVaultLocker], which wraps VaultMasterKey behind
 * AUTH_BIOMETRIC_STRONG + CryptoObject.
 */
class AndroidAppConfigStore(private val context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "pdrive_app_session_cfg_v1"
        private const val PREFS_NAME = "pdrive_session_config"
        private const val PREF_CT = "cfg_ct"
        private const val PREF_IV = "cfg_iv"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val legacyTdlibKeyFile = File(context.filesDir, "tdlib_local.key")

    fun load(): AndroidSessionConfig {
        val ctB64 = prefs.getString(PREF_CT, null)
        val ivB64 = prefs.getString(PREF_IV, null)
        var config = if (ctB64 != null && ivB64 != null) {
            runCatching {
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                val ct = Base64.decode(ctB64, Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                    init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                }
                val plain = cipher.doFinal(ct)
                try {
                    json.decodeFromString<AndroidSessionConfig>(String(plain, Charsets.UTF_8))
                } finally {
                    plain.zeroize()
                }
            }.getOrNull() ?: AndroidSessionConfig()
        } else {
            AndroidSessionConfig()
        }

        // Migrate and delete legacy plaintext tdlib_local.key
        if (config.tdlibDbKeyBase64 == null && legacyTdlibKeyFile.isFile && legacyTdlibKeyFile.length() == 32L) {
            val legacyBytes = legacyTdlibKeyFile.readBytes()
            try {
                config = config.copy(tdlibDbKeyBase64 = Base64.encodeToString(legacyBytes, Base64.NO_WRAP))
                if (save(config)) {
                    legacyTdlibKeyFile.writeBytes(ByteArray(32))
                    legacyTdlibKeyFile.delete()
                }
            } finally {
                legacyBytes.zeroize()
            }
        }
        return config
    }

    fun getOrCreateTdlibDbKey(current: AndroidSessionConfig): Pair<AndroidSessionConfig, ByteArray> {
        val existing = current.tdlibDbKeyBytes()
        if (existing != null) return current to existing

        val newKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val updated = current.copy(tdlibDbKeyBase64 = Base64.encodeToString(newKey, Base64.NO_WRAP))
        save(updated)
        return updated to newKey
    }

    fun save(config: AndroidSessionConfig): Boolean {
        val plain = json.encodeToString(config).toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            }
            val ct = cipher.doFinal(plain)
            val iv = cipher.iv
            val ok = prefs.edit()
                .putString(PREF_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
                .putString(PREF_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .commit()
            ok
        } catch (_: Exception) {
            false
        } finally {
            plain.zeroize()
        }
    }

    fun encodeVaultHeader(header: VaultHeader): String = json.encodeToString(header)

    fun clear() {
        prefs.edit().remove(PREF_CT).remove(PREF_IV).apply()
        if (legacyTdlibKeyFile.exists()) {
            runCatching { legacyTdlibKeyFile.writeBytes(ByteArray(32)) }
            legacyTdlibKeyFile.delete()
        }
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }
}
