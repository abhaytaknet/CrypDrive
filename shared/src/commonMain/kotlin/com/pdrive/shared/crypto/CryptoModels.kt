package com.pdrive.shared.crypto

import kotlinx.serialization.Serializable

/**
 * Cryptographic and binary format errors.
 */
sealed class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)
class InvalidCredentialsException(message: String, cause: Throwable? = null) : CryptoException(message, cause)
class TamperDetectedException(message: String, cause: Throwable? = null) : CryptoException(message, cause)
class FormatException(message: String, cause: Throwable? = null) : CryptoException(message, cause)

/**
 * Object types stored in the private Telegram channel.
 */
enum class ObjectType(val code: Byte) {
    FILE_CHUNK(1),
    JOURNAL_ENTRY(2),
    INDEX_SNAPSHOT(3),
    THUMBNAIL(4);

    companion object {
        fun fromCode(code: Byte): ObjectType =
            entries.firstOrNull { it.code == code }
                ?: throw FormatException("Unknown PDRV object type code: $code")
    }
}

/**
 * Fixed 43-byte binary header at the start of every PDRV v1 encrypted object:
 *   magic           : 4 bytes ("PDRV")
 *   version         : 2 bytes (uint16 big-endian, currently 1)
 *   objectType      : 1 byte  (ObjectType.code)
 *   fileId          : 16 bytes (UUID raw bytes)
 *   chunkIndex      : 4 bytes (uint32 big-endian, 0-based)
 *   chunkCount      : 4 bytes (uint32 big-endian, >= 1)
 *   segmentSize     : 4 bytes (uint32 big-endian, default 1 MiB)
 *   plaintextLength : 8 bytes (uint64 big-endian, exact plaintext size of this chunk)
 */
data class ObjectHeader(
    val version: Int = CURRENT_VERSION,
    val objectType: ObjectType,
    val fileId: ByteArray,
    val chunkIndex: Int,
    val chunkCount: Int,
    val segmentSize: Int = DEFAULT_SEGMENT_SIZE,
    val plaintextLength: Long
) {
    init {
        require(version == CURRENT_VERSION) { "Unsupported PDRV version: $version" }
        require(fileId.size == FILE_ID_BYTES) { "fileId must be exactly $FILE_ID_BYTES bytes" }
        require(chunkIndex >= 0) { "chunkIndex must be >= 0" }
        require(chunkCount >= 1) { "chunkCount must be >= 1" }
        require(chunkIndex < chunkCount) { "chunkIndex ($chunkIndex) must be < chunkCount ($chunkCount)" }
        require(segmentSize in MIN_SEGMENT_SIZE..MAX_SEGMENT_SIZE) {
            "segmentSize must be between $MIN_SEGMENT_SIZE and $MAX_SEGMENT_SIZE"
        }
        require(plaintextLength >= 0L) { "plaintextLength must be >= 0" }
    }

    /**
     * Exact number of encrypted segments in this chunk.
     * Even an empty chunk (0 bytes) produces 1 authenticated segment so truncation/tampering is detected.
     */
    val segmentCount: Int
        get() = if (plaintextLength == 0L) {
            1
        } else {
            ((plaintextLength + segmentSize - 1L) / segmentSize).toInt()
        }

    fun encode(): ByteArray {
        val out = ByteArray(HEADER_BYTES)
        var pos = 0
        MAGIC.copyInto(out, pos); pos += 4
        out[pos++] = ((version ushr 8) and 0xFF).toByte()
        out[pos++] = (version and 0xFF).toByte()
        out[pos++] = objectType.code
        fileId.copyInto(out, pos); pos += FILE_ID_BYTES
        writeIntBE(out, pos, chunkIndex); pos += 4
        writeIntBE(out, pos, chunkCount); pos += 4
        writeIntBE(out, pos, segmentSize); pos += 4
        writeLongBE(out, pos, plaintextLength)
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ObjectHeader) return false
        return version == other.version &&
            objectType == other.objectType &&
            fileId.contentEquals(other.fileId) &&
            chunkIndex == other.chunkIndex &&
            chunkCount == other.chunkCount &&
            segmentSize == other.segmentSize &&
            plaintextLength == other.plaintextLength
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + objectType.hashCode()
        result = 31 * result + fileId.contentHashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + chunkCount
        result = 31 * result + segmentSize
        result = 31 * result + plaintextLength.hashCode()
        return result
    }

    companion object {
        val MAGIC: ByteArray = byteArrayOf('P'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(), 'V'.code.toByte())
        const val CURRENT_VERSION: Int = 1
        const val FILE_ID_BYTES: Int = 16
        const val HEADER_BYTES: Int = 43
        const val DEFAULT_SEGMENT_SIZE: Int = 1024 * 1024 // 1 MiB
        const val MIN_SEGMENT_SIZE: Int = 4096 // 4 KiB (useful for tests & small objects)
        const val MAX_SEGMENT_SIZE: Int = 4 * 1024 * 1024 // 4 MiB
        const val NONCE_BYTES: Int = 12
        const val TAG_BYTES: Int = 16

        fun decode(bytes: ByteArray): ObjectHeader {
            if (bytes.size < HEADER_BYTES) {
                throw FormatException("Truncated PDRV header: expected $HEADER_BYTES bytes, got ${bytes.size}")
            }
            for (i in 0 until 4) {
                if (bytes[i] != MAGIC[i]) {
                    throw FormatException("Invalid PDRV magic bytes")
                }
            }
            var pos = 4
            val version = ((bytes[pos++].toInt() and 0xFF) shl 8) or (bytes[pos++].toInt() and 0xFF)
            if (version != CURRENT_VERSION) {
                throw FormatException("Unsupported PDRV version: $version")
            }
            val objectType = ObjectType.fromCode(bytes[pos++])
            val fileId = bytes.copyOfRange(pos, pos + FILE_ID_BYTES); pos += FILE_ID_BYTES
            val chunkIndex = readIntBE(bytes, pos); pos += 4
            val chunkCount = readIntBE(bytes, pos); pos += 4
            val segmentSize = readIntBE(bytes, pos); pos += 4
            val plaintextLength = readLongBE(bytes, pos)

            return try {
                ObjectHeader(
                    version = version,
                    objectType = objectType,
                    fileId = fileId,
                    chunkIndex = chunkIndex,
                    chunkCount = chunkCount,
                    segmentSize = segmentSize,
                    plaintextLength = plaintextLength
                )
            } catch (e: IllegalArgumentException) {
                throw FormatException("Invalid PDRV header fields: ${e.message}", e)
            }
        }

        private fun writeIntBE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = ((value ushr 24) and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 3] = (value and 0xFF).toByte()
        }

        private fun writeLongBE(buf: ByteArray, offset: Int, value: Long) {
            for (i in 0 until 8) {
                buf[offset + i] = ((value ushr (56 - i * 8)) and 0xFF).toByte()
            }
        }

        private fun readIntBE(buf: ByteArray, offset: Int): Int =
            ((buf[offset].toInt() and 0xFF) shl 24) or
                ((buf[offset + 1].toInt() and 0xFF) shl 16) or
                ((buf[offset + 2].toInt() and 0xFF) shl 8) or
                (buf[offset + 3].toInt() and 0xFF)

        private fun readLongBE(buf: ByteArray, offset: Int): Long {
            var v = 0L
            for (i in 0 until 8) {
                v = (v shl 8) or (buf[offset + i].toLong() and 0xFF)
            }
            return v
        }
    }
}

/**
 * Argon2id KDF parameters stored in the pinned VaultHeader.
 * Blueprint starting defaults: 64 MiB memory, 3 iterations, parallelism 4.
 */
@Serializable
data class Argon2Params(
    val algorithm: String = "argon2id",
    val version: Int = 19, // Argon2 v1.3 (0x13)
    val memoryKiB: Int = 65_536, // 64 MiB
    val iterations: Int = 3,
    val parallelism: Int = 4,
    val saltBase64: String
)

/**
 * AES-256-GCM wrapped key material (nonce + ciphertext+tag).
 */
@Serializable
data class WrappedKey(
    val nonceBase64: String,
    val ciphertextBase64: String
)

/**
 * Pinned in the private Telegram channel with caption "header".
 * Contains KDF parameters and the Vault Master Key wrapped independently by:
 *   1. The user's vault password (Argon2id -> AES-256-GCM)
 *   2. The user's 256-bit paper recovery code (HKDF-SHA256 -> AES-256-GCM)
 * Changing the password only replaces [kdf] and [passwordWrappedMasterKey].
 */
@Serializable
data class VaultHeader(
    val formatVersion: Int = 1,
    val vaultId: String,
    val kdf: Argon2Params,
    val passwordWrappedMasterKey: WrappedKey,
    val recoveryWrappedMasterKey: WrappedKey
)
