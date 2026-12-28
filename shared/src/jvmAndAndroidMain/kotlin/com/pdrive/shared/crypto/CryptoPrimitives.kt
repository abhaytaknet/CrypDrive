package com.pdrive.shared.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Standard, reviewed cryptographic primitives only:
 * - AES-256-GCM via JCA
 * - Argon2id via Bouncy Castle
 * - HKDF-SHA256 (RFC 5869) & HMAC-SHA256 via JCA
 * - CSPRNG via java.security.SecureRandom
 */
object CryptoPrimitives {
    const val KEY_BYTES: Int = 32 // 256-bit
    const val SALT_BYTES: Int = 16 // 128-bit
    const val NONCE_BYTES: Int = 12 // 96-bit GCM nonce
    const val TAG_BITS: Int = 128 // 16-byte GCM authentication tag

    private val secureRandom = SecureRandom()

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { secureRandom.nextBytes(it) }

    fun aesGcmEncrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        require(key.size == KEY_BYTES) { "AES-256 key must be $KEY_BYTES bytes" }
        require(nonce.size == NONCE_BYTES) { "AES-GCM nonce must be $NONCE_BYTES bytes" }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(TAG_BITS, nonce)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), spec)
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun aesGcmDecrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray
    ): ByteArray {
        require(key.size == KEY_BYTES) { "AES-256 key must be $KEY_BYTES bytes" }
        require(nonce.size == NONCE_BYTES) { "AES-GCM nonce must be $NONCE_BYTES bytes" }
        if (ciphertextWithTag.size < ObjectHeader.TAG_BYTES) {
            throw TamperDetectedException("Ciphertext shorter than GCM tag")
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(TAG_BITS, nonce)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), spec)
        cipher.updateAAD(aad)
        return try {
            cipher.doFinal(ciphertextWithTag)
        } catch (e: AEADBadTagException) {
            throw TamperDetectedException("AES-GCM authentication failed (tampered data or wrong key)", e)
        }
    }

    /**
     * Derives a 256-bit key from a password using Argon2id (Bouncy Castle).
     */
    fun deriveArgon2idKey(
        password: CharArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int
    ): ByteArray {
        require(salt.size >= SALT_BYTES) { "Argon2id salt must be at least $SALT_BYTES bytes" }
        require(memoryKiB >= 8_192) { "Argon2id memoryKiB too low: $memoryKiB" }
        require(iterations >= 1) { "Argon2id iterations must be >= 1" }
        require(parallelism >= 1) { "Argon2id parallelism must be >= 1" }

        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .build()

        val generator = Argon2BytesGenerator()
        generator.init(params)
        val out = ByteArray(KEY_BYTES)
        generator.generateBytes(password, out)
        return out
    }

    /**
     * RFC 5869 HKDF-SHA256 (single 32-byte block output for domain-separated subkey derivation).
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = KEY_BYTES): ByteArray {
        require(length in 1..255 * 32) { "Invalid HKDF output length: $length" }
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        try {
            val out = ByteArray(length)
            var prev = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < length) {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(prev)
                mac.update(info)
                mac.update(counter.toByte())
                prev = mac.doFinal()
                val toCopy = minOf(prev.size, length - offset)
                prev.copyInto(out, offset, 0, toCopy)
                offset += toCopy
                counter++
            }
            return out
        } finally {
            prk.zeroize()
        }
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * Streaming keyed HMAC-SHA256 for duplicate detection without revealing plaintext hashes.
     */
    fun hmacSha256Stream(key: ByteArray, input: InputStream): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            mac.update(buffer, 0, read)
        }
        return mac.doFinal()
    }
}

fun ByteArray.zeroize() {
    fill(0)
}

fun CharArray.zeroize() {
    fill('\u0000')
}

fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
