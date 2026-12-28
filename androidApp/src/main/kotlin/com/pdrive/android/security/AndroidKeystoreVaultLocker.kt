package com.pdrive.android.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.pdrive.android.R
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps and unwraps the 32-byte VaultMasterKey using an Android Keystore AES-256-GCM key
 * gated by BiometricPrompt + CryptoObject (AUTH_BIOMETRIC_STRONG).
 *
 * Security properties (Blueprint Section 4 & 8):
 * - Key never leaves Android Keystore hardware/TEE.
 * - setInvalidatedByBiometricEnrollment(true): adding a new fingerprint invalidates the key,
 *   requiring a one-time vault password unlock before re-enabling biometric unlock.
 * - Zero plaintext key material written to disk or logs.
 */
class AndroidKeystoreVaultLocker(private val context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "pdrive_vault_master_wrap_v1"
        private const val PREFS_NAME = "pdrive_vault_keystore_wrap"
        private const val PREF_WRAPPED_CIPHERTEXT = "wrapped_mk_ct"
        private const val PREF_WRAPPED_IV = "wrapped_mk_iv"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isBiometricHardwareReady(): Boolean {
        val manager = BiometricManager.from(context)
        return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun hasWrappedKey(): Boolean {
        return prefs.contains(PREF_WRAPPED_CIPHERTEXT) && prefs.contains(PREF_WRAPPED_IV)
    }

    fun clearWrappedKey() {
        prefs.edit()
            .remove(PREF_WRAPPED_CIPHERTEXT)
            .remove(PREF_WRAPPED_IV)
            .apply()
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }
    }

    /**
     * Prompts for strong biometric authentication and encrypts [masterKey] into private storage.
     */
    fun enrollAndWrapKey(
        activity: FragmentActivity,
        masterKey: VaultMasterKey,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val cipher = try {
            val secretKey = generateOrGetKey(forceRegenerate = true)
            Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, secretKey)
            }
        } catch (t: Throwable) {
            onError(t.message ?: "Failed to initialize biometric cipher")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authedCipher = result.cryptoObject?.cipher
                    if (authedCipher == null) {
                        onError("Biometric CryptoObject missing")
                        return
                    }
                    try {
                        val rawBytes = masterKey.copyBytes()
                        try {
                            val ciphertext = authedCipher.doFinal(rawBytes)
                            val iv = authedCipher.iv
                            prefs.edit()
                                .putString(PREF_WRAPPED_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                                .putString(PREF_WRAPPED_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                                .apply()
                            onSuccess()
                        } finally {
                            rawBytes.zeroize()
                        }
                    } catch (t: Throwable) {
                        onError(t.message ?: "Failed to wrap vault key")
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.biometric_prompt_title))
            .setSubtitle(activity.getString(R.string.biometric_prompt_subtitle))
            .setNegativeButtonText(activity.getString(R.string.biometric_prompt_negative))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /**
     * Prompts for strong biometric authentication and unwraps the stored [VaultMasterKey].
     * If a new biometric was enrolled on the device, catches [KeyPermanentlyInvalidatedException],
     * clears the invalidated blob, and invokes [onInvalidated].
     */
    fun unlockWithBiometric(
        activity: FragmentActivity,
        onUnlocked: (VaultMasterKey) -> Unit,
        onInvalidated: () -> Unit,
        onError: (String) -> Unit
    ) {
        val ctB64 = prefs.getString(PREF_WRAPPED_CIPHERTEXT, null)
        val ivB64 = prefs.getString(PREF_WRAPPED_IV, null)
        if (ctB64 == null || ivB64 == null) {
            onError("No biometric-wrapped key found")
            return
        }

        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val ciphertext = Base64.decode(ctB64, Base64.NO_WRAP)

        val cipher = try {
            val secretKey = generateOrGetKey(forceRegenerate = false)
            Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            clearWrappedKey()
            onInvalidated()
            return
        } catch (t: Throwable) {
            onError(t.message ?: "Biometric unlock unavailable")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authedCipher = result.cryptoObject?.cipher
                    if (authedCipher == null) {
                        onError("Biometric CryptoObject missing")
                        return
                    }
                    try {
                        val rawKey = authedCipher.doFinal(ciphertext)
                        try {
                            onUnlocked(VaultMasterKey(rawKey))
                        } finally {
                            rawKey.zeroize()
                        }
                    } catch (t: Throwable) {
                        onError(t.message ?: "Failed to decrypt vault key")
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.biometric_prompt_title))
            .setSubtitle(activity.getString(R.string.biometric_prompt_subtitle))
            .setNegativeButtonText(activity.getString(R.string.biometric_prompt_negative))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    private fun generateOrGetKey(forceRegenerate: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!forceRegenerate && keyStore.containsAlias(KEY_ALIAS)) {
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val specBuilder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            specBuilder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            specBuilder.setUserAuthenticationValidityDurationSeconds(-1)
        }

        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }
}
