package com.pdrive.shared.crypto

import java.util.Base64
import java.util.UUID

/**
 * Holds the decrypted 256-bit Vault Master Key in memory.
 * Close/zeroize immediately on vault lock or shutdown.
 */
class VaultMasterKey(
    keyBytes: ByteArray
) : AutoCloseable {
    private val keyBytes: ByteArray = keyBytes.copyOf()

    init {
        require(this.keyBytes.size == CryptoPrimitives.KEY_BYTES) {
            "VaultMasterKey must be ${CryptoPrimitives.KEY_BYTES} bytes"
        }
    }

    private var closed = false

    @Synchronized
    internal fun <T> withBytes(action: (ByteArray) -> T): T {
        check(!closed) { "Vault is locked" }
        return action(keyBytes)
    }

    fun copyBytes(): ByteArray = withBytes { it.copyOf() }

    @Synchronized
    override fun close() {
        closed = true
        keyBytes.zeroize()
    }

    override fun toString(): String = "VaultMasterKey(<redacted>)"
}

/**
 * Holds a random 256-bit per-file-version encryption key.
 */
class FileKey(
    keyBytes: ByteArray
) : AutoCloseable {
    private val keyBytes: ByteArray = keyBytes.copyOf()

    init {
        require(this.keyBytes.size == CryptoPrimitives.KEY_BYTES) {
            "FileKey must be ${CryptoPrimitives.KEY_BYTES} bytes"
        }
    }

    internal fun raw(): ByteArray = keyBytes

    fun copyBytes(): ByteArray = keyBytes.copyOf()

    override fun close() {
        keyBytes.zeroize()
    }

    override fun toString(): String = "FileKey(<redacted>)"
}

/**
 * Result of creating a brand-new encrypted vault.
 */
data class CreatedVault(
    val header: VaultHeader,
    val masterKey: VaultMasterKey,
    val recoveryCode: RecoveryCode
)

/**
 * Implements the Blueprint key hierarchy (Page 6):
 *   vault password --Argon2id--> key A ----wraps--+
 *   recovery code  --HKDF------> key B ----wraps--+--> Vault Master Key (random 256-bit)
 *   device keystore / DPAPI ---------------wraps--+           |
 *                                                             +--> wraps each random File Key
 *                                                             +--> derives DB & HMAC subkeys via HKDF
 */
object VaultKeyManager {

    private const val PASSWORD_WRAP_AAD_PREFIX = "pdrive:v1:wrap:vmk:password:"
    private const val RECOVERY_WRAP_AAD_PREFIX = "pdrive:v1:wrap:vmk:recovery:"
    private const val FILE_KEY_WRAP_AAD_PREFIX = "pdrive:v1:wrap:filekey:"

    private val b64Encoder = Base64.getEncoder()
    private val b64Decoder = Base64.getDecoder()

    /**
     * Creates a new vault with a random 256-bit Vault Master Key, wraps it with both
     * the vault password (Argon2id) and a freshly generated 256-bit RecoveryCode.
     */
    fun createVault(
        password: CharArray,
        memoryKiB: Int = 65_536,
        iterations: Int = 3,
        parallelism: Int = 4
    ): CreatedVault {
        require(password.isNotEmpty()) { "Vault password must not be empty" }

        val vaultId = UUID.randomUUID().toString()
        val masterKeyBytes = CryptoPrimitives.randomBytes(CryptoPrimitives.KEY_BYTES)
        val masterKey = try {
            VaultMasterKey(masterKeyBytes)
        } finally {
            masterKeyBytes.zeroize()
        }
        val recoveryCode = RecoveryCode.generate()

        val salt = CryptoPrimitives.randomBytes(CryptoPrimitives.SALT_BYTES)
        val kdf = Argon2Params(
            memoryKiB = memoryKiB,
            iterations = iterations,
            parallelism = parallelism,
            saltBase64 = b64Encoder.encodeToString(salt)
        )

        val passwordKek = CryptoPrimitives.deriveArgon2idKey(
            password = password,
            salt = salt,
            memoryKiB = kdf.memoryKiB,
            iterations = kdf.iterations,
            parallelism = kdf.parallelism
        )
        val passwordWrapped = try {
            masterKey.withBytes { key -> wrapWithAad(passwordKek, key, "$PASSWORD_WRAP_AAD_PREFIX$vaultId".toByteArray()) }
        } finally {
            passwordKek.zeroize()
        }

        val recoveryKek = deriveRecoveryKek(recoveryCode, vaultId)
        val recoveryWrapped = try {
            masterKey.withBytes { key -> wrapWithAad(recoveryKek, key, "$RECOVERY_WRAP_AAD_PREFIX$vaultId".toByteArray()) }
        } finally {
            recoveryKek.zeroize()
        }

        val header = VaultHeader(
            formatVersion = 1,
            vaultId = vaultId,
            kdf = kdf,
            passwordWrappedMasterKey = passwordWrapped,
            recoveryWrappedMasterKey = recoveryWrapped
        )

        return CreatedVault(header = header, masterKey = masterKey, recoveryCode = recoveryCode)
    }

    /**
     * Unlocks the Vault Master Key using the user's vault password.
     * Throws [InvalidCredentialsException] if the password is wrong or header was tampered.
     */
    fun unlockWithPassword(header: VaultHeader, password: CharArray): VaultMasterKey {
        require(header.formatVersion == 1) { "Unsupported vault header version: ${header.formatVersion}" }
        val salt = b64Decoder.decode(header.kdf.saltBase64)
        val passwordKek = CryptoPrimitives.deriveArgon2idKey(
            password = password,
            salt = salt,
            memoryKiB = header.kdf.memoryKiB,
            iterations = header.kdf.iterations,
            parallelism = header.kdf.parallelism
        )
        return try {
            val vmkBytes = unwrapWithAad(
                kek = passwordKek,
                wrapped = header.passwordWrappedMasterKey,
                aad = "$PASSWORD_WRAP_AAD_PREFIX${header.vaultId}".toByteArray()
            )
            try {
                VaultMasterKey(vmkBytes)
            } finally {
                vmkBytes.zeroize()
            }
        } catch (e: TamperDetectedException) {
            throw InvalidCredentialsException("Incorrect vault password or tampered vault header", e)
        } finally {
            passwordKek.zeroize()
        }
    }

    /**
     * Unlocks the Vault Master Key using the paper recovery code.
     */
    fun unlockWithRecoveryCode(header: VaultHeader, recoveryCode: RecoveryCode): VaultMasterKey {
        require(header.formatVersion == 1) { "Unsupported vault header version: ${header.formatVersion}" }
        val recoveryKek = deriveRecoveryKek(recoveryCode, header.vaultId)
        return try {
            val vmkBytes = unwrapWithAad(
                kek = recoveryKek,
                wrapped = header.recoveryWrappedMasterKey,
                aad = "$RECOVERY_WRAP_AAD_PREFIX${header.vaultId}".toByteArray()
            )
            try {
                VaultMasterKey(vmkBytes)
            } finally {
                vmkBytes.zeroize()
            }
        } catch (e: TamperDetectedException) {
            throw InvalidCredentialsException("Incorrect recovery code or tampered vault header", e)
        } finally {
            recoveryKek.zeroize()
        }
    }

    /**
     * Changes the vault password by ONLY re-wrapping the existing Vault Master Key with a new salt.
     * Existing files do NOT need to be re-encrypted or re-uploaded.
     */
    fun changePassword(
        currentHeader: VaultHeader,
        masterKey: VaultMasterKey,
        newPassword: CharArray,
        memoryKiB: Int = currentHeader.kdf.memoryKiB,
        iterations: Int = currentHeader.kdf.iterations,
        parallelism: Int = currentHeader.kdf.parallelism
    ): VaultHeader {
        require(newPassword.isNotEmpty()) { "New vault password must not be empty" }
        val newSalt = CryptoPrimitives.randomBytes(CryptoPrimitives.SALT_BYTES)
        val newKdf = Argon2Params(
            memoryKiB = memoryKiB,
            iterations = iterations,
            parallelism = parallelism,
            saltBase64 = b64Encoder.encodeToString(newSalt)
        )
        val newKek = CryptoPrimitives.deriveArgon2idKey(
            password = newPassword,
            salt = newSalt,
            memoryKiB = newKdf.memoryKiB,
            iterations = newKdf.iterations,
            parallelism = newKdf.parallelism
        )
        val newWrapped = try {
            masterKey.withBytes { key -> wrapWithAad(newKek, key, "$PASSWORD_WRAP_AAD_PREFIX${currentHeader.vaultId}".toByteArray()) }
        } finally {
            newKek.zeroize()
        }
        return currentHeader.copy(
            kdf = newKdf,
            passwordWrappedMasterKey = newWrapped
        )
    }

    fun generateFileKey(): FileKey = FileKey(CryptoPrimitives.randomBytes(CryptoPrimitives.KEY_BYTES))

    /**
     * Wraps a random FileKey under the Vault Master Key, bound via AAD to (fileId, versionId)
     * so a wrapped key cannot be transplanted onto another file or version.
     */
    fun wrapFileKey(masterKey: VaultMasterKey, fileId: ByteArray, versionId: String, fileKey: FileKey): ByteArray {
        require(fileId.size == ObjectHeader.FILE_ID_BYTES)
        val nonce = CryptoPrimitives.randomBytes(CryptoPrimitives.NONCE_BYTES)
        val aad = fileKeyAad(fileId, versionId)
        val ct = masterKey.withBytes { key -> CryptoPrimitives.aesGcmEncrypt(key, nonce, fileKey.raw(), aad) }
        return nonce + ct
    }

    fun unwrapFileKey(masterKey: VaultMasterKey, fileId: ByteArray, versionId: String, wrappedBlob: ByteArray): FileKey {
        require(fileId.size == ObjectHeader.FILE_ID_BYTES)
        if (wrappedBlob.size != CryptoPrimitives.NONCE_BYTES + CryptoPrimitives.KEY_BYTES + ObjectHeader.TAG_BYTES) {
            throw TamperDetectedException("Invalid wrapped file key length: ${wrappedBlob.size}")
        }
        val nonce = wrappedBlob.copyOfRange(0, CryptoPrimitives.NONCE_BYTES)
        val ct = wrappedBlob.copyOfRange(CryptoPrimitives.NONCE_BYTES, wrappedBlob.size)
        val aad = fileKeyAad(fileId, versionId)
        return FileKey(masterKey.withBytes { key -> CryptoPrimitives.aesGcmDecrypt(key, nonce, ct, aad) })
    }

    /**
     * Domain-separated subkeys derived from the Vault Master Key via HKDF-SHA256.
     */
    fun deriveIndexDbKeyHex(masterKey: VaultMasterKey, vaultId: String): String {
        val key = deriveSubkey(masterKey, vaultId, "sqlcipher-index")
        return try {
            key.toHexString()
        } finally {
            key.zeroize()
        }
    }

    private fun deriveSubkey(masterKey: VaultMasterKey, vaultId: String, domain: String): ByteArray =
        masterKey.withBytes { key ->
            CryptoPrimitives.hkdfSha256(
                ikm = key,
                salt = vaultId.toByteArray(),
                info = "pdrive:v1:subkey:$domain".toByteArray()
            )
        }

    fun deriveTdlibDbKey(masterKey: VaultMasterKey, vaultId: String): ByteArray =
        deriveSubkey(masterKey, vaultId, "tdlib-db")

    fun deriveContentHmacKey(masterKey: VaultMasterKey, vaultId: String): ByteArray =
        deriveSubkey(masterKey, vaultId, "content-hmac")

    fun deriveJournalKey(masterKey: VaultMasterKey, vaultId: String): FileKey =
        FileKey(deriveSubkey(masterKey, vaultId, "journal-and-snapshot"))

    private fun deriveRecoveryKek(recoveryCode: RecoveryCode, vaultId: String): ByteArray {
        val raw = recoveryCode.copyRawBytes()
        return try {
            CryptoPrimitives.hkdfSha256(
                ikm = raw,
                salt = vaultId.toByteArray(),
                info = "pdrive:v1:kek:recovery".toByteArray()
            )
        } finally {
            raw.zeroize()
        }
    }

    private fun wrapWithAad(kek: ByteArray, keyMaterial: ByteArray, aad: ByteArray): WrappedKey {
        val nonce = CryptoPrimitives.randomBytes(CryptoPrimitives.NONCE_BYTES)
        val ct = CryptoPrimitives.aesGcmEncrypt(kek, nonce, keyMaterial, aad)
        return WrappedKey(
            nonceBase64 = b64Encoder.encodeToString(nonce),
            ciphertextBase64 = b64Encoder.encodeToString(ct)
        )
    }

    private fun unwrapWithAad(kek: ByteArray, wrapped: WrappedKey, aad: ByteArray): ByteArray {
        val nonce = b64Decoder.decode(wrapped.nonceBase64)
        val ct = b64Decoder.decode(wrapped.ciphertextBase64)
        return CryptoPrimitives.aesGcmDecrypt(kek, nonce, ct, aad)
    }

    private fun fileKeyAad(fileId: ByteArray, versionId: String): ByteArray =
        FILE_KEY_WRAP_AAD_PREFIX.toByteArray() + fileId + ":".toByteArray() + versionId.toByteArray()
}
