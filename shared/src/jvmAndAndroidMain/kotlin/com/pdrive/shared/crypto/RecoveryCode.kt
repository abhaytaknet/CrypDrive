package com.pdrive.shared.crypto

import java.security.MessageDigest

/**
 * Random 256-bit paper recovery code encoded in Crockford Base32 with a 16-bit SHA-256 checksum.
 *
 * Layout: 32 raw key bytes + 2 checksum bytes = 34 bytes = 272 bits -> 55 Crockford Base32 chars,
 * formatted into 11 groups of 5 characters separated by hyphens for easy paper backup & verification.
 * Example: XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX-XXXXX
 */
class RecoveryCode private constructor(
    private val rawBytes: ByteArray
) : AutoCloseable {

    init {
        require(rawBytes.size == CryptoPrimitives.KEY_BYTES) {
            "RecoveryCode raw key must be ${CryptoPrimitives.KEY_BYTES} bytes"
        }
    }

    /**
     * Returns a copy of the 32-byte raw recovery secret. Caller must zeroize after use.
     */
    fun copyRawBytes(): ByteArray = rawBytes.copyOf()

    /**
     * Formats the recovery code for one-time paper display.
     */
    fun toDisplayString(): String {
        val checksum = computeChecksum(rawBytes)
        val payload = ByteArray(rawBytes.size + CHECKSUM_BYTES)
        rawBytes.copyInto(payload, 0)
        checksum.copyInto(payload, rawBytes.size)
        val encoded = encodeCrockfordBase32(payload)
        payload.zeroize()
        return encoded.chunked(GROUP_SIZE).joinToString("-")
    }

    /**
     * Verifies that the user accurately wrote down the requested 1-based group indices
     * (Blueprint p.6: "Show the recovery code once, ask the user to type part of it back").
     */
    fun verifyGroups(expectedGroupInputs: Map<Int, String>): Boolean {
        if (expectedGroupInputs.isEmpty()) return false
        val groups = toDisplayString().split("-")
        return expectedGroupInputs.all { (oneBasedIndex, userInput) ->
            val idx = oneBasedIndex - 1
            if (idx !in groups.indices) return@all false
            normalizeCrockford(userInput) == groups[idx]
        }
    }

    override fun close() {
        rawBytes.zeroize()
    }

    override fun toString(): String = "RecoveryCode(<redacted>)"

    companion object {
        private const val CHECKSUM_BYTES = 2
        private const val GROUP_SIZE = 5
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun generate(): RecoveryCode = RecoveryCode(CryptoPrimitives.randomBytes(CryptoPrimitives.KEY_BYTES))

        fun parse(formatted: String): RecoveryCode {
            val clean = normalizeCrockford(formatted)
            if (clean.length != 55) {
                throw InvalidCredentialsException("Invalid recovery code length")
            }
            val decoded = decodeCrockfordBase32(clean, CryptoPrimitives.KEY_BYTES + CHECKSUM_BYTES)
            val keyPart = decoded.copyOfRange(0, CryptoPrimitives.KEY_BYTES)
            val suppliedChecksum = decoded.copyOfRange(CryptoPrimitives.KEY_BYTES, decoded.size)
            decoded.zeroize()

            val expectedChecksum = computeChecksum(keyPart)
            if (!MessageDigest.isEqual(suppliedChecksum, expectedChecksum)) {
                keyPart.zeroize()
                throw InvalidCredentialsException("Recovery code checksum mismatch (check for typos)")
            }
            return RecoveryCode(keyPart)
        }

        private fun computeChecksum(data: ByteArray): ByteArray {
            val hash = MessageDigest.getInstance("SHA-256").digest(data)
            return hash.copyOfRange(0, CHECKSUM_BYTES)
        }

        private fun normalizeCrockford(input: String): String =
            input.uppercase()
                .replace("-", "")
                .replace(" ", "")
                .replace("\t", "")
                .replace("\n", "")
                .replace("\r", "")
                .replace('I', '1')
                .replace('L', '1')
                .replace('O', '0')

        private fun encodeCrockfordBase32(bytes: ByteArray): String {
            val sb = StringBuilder((bytes.size * 8 + 4) / 5)
            var buffer = 0
            var bitsLeft = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bitsLeft += 8
                while (bitsLeft >= 5) {
                    bitsLeft -= 5
                    sb.append(ALPHABET[(buffer ushr bitsLeft) and 0x1F])
                }
            }
            if (bitsLeft > 0) {
                sb.append(ALPHABET[(buffer shl (5 - bitsLeft)) and 0x1F])
            }
            return sb.toString()
        }

        private fun decodeCrockfordBase32(clean: String, expectedByteLength: Int): ByteArray {
            val out = ByteArray(expectedByteLength)
            var buffer = 0
            var bitsLeft = 0
            var outIdx = 0
            for (ch in clean) {
                val value = ALPHABET.indexOf(ch)
                if (value < 0) {
                    out.zeroize()
                    throw InvalidCredentialsException("Invalid character in recovery code")
                }
                buffer = (buffer shl 5) or value
                bitsLeft += 5
                if (bitsLeft >= 8) {
                    bitsLeft -= 8
                    if (outIdx < expectedByteLength) {
                        out[outIdx++] = ((buffer ushr bitsLeft) and 0xFF).toByte()
                    }
                }
            }
            if (outIdx != expectedByteLength) {
                out.zeroize()
                throw InvalidCredentialsException("Incomplete recovery code")
            }
            if (bitsLeft > 0 && (buffer and ((1 shl bitsLeft) - 1)) != 0) {
                out.zeroize()
                throw InvalidCredentialsException("Non-canonical trailing bits in recovery code")
            }
            return out
        }
    }
}
