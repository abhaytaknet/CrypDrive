package com.pdrive.shared.crypto

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Phase 1 mandatory verification (Blueprint p.9 & p.11):
 * - Round-trip for empty (0 bytes), 1 byte, exact segment boundary, boundary + 1, multi-segment
 * - Single-segment random-access decryption (for range-based video streaming)
 * - Every tamper scenario rejected: flip 1 byte (header/nonce/ciphertext/tag), remove segment,
 *   reorder segments, swap chunks, swap files, trailing garbage, wrong key.
 */
class PdrvObjectCipherTest {

    private fun testKey(): FileKey = VaultKeyManager.generateFileKey()
    private fun testFileId(): ByteArray = CryptoPrimitives.randomBytes(ObjectHeader.FILE_ID_BYTES)

    @Test
    fun `round-trip succeeds for 0 bytes, 1 byte, exact 1 MiB, 1 MiB + 1 byte, and multi-segment`() {
        val sizes = listOf(
            0,
            1,
            1024 * 1024,         // exact 1 MiB
            1024 * 1024 + 1,     // 1 MiB + 1 byte
            3 * 1024 * 1024 + 17 // 3+ MiB multi-segment
        )

        testKey().use { key ->
            for (size in sizes) {
                val fileId = testFileId()
                val plaintext = CryptoPrimitives.randomBytes(size)
                val encrypted = PdrvObjectCipher.encryptBytes(
                    plaintext = plaintext,
                    fileKey = key,
                    objectType = ObjectType.FILE_CHUNK,
                    fileId = fileId,
                    chunkIndex = 0,
                    chunkCount = 1
                )

                val (decodedHeader, decrypted) = PdrvObjectCipher.decryptBytes(
                    ciphertext = encrypted,
                    fileKey = key,
                    expectedFileId = fileId,
                    expectedChunkIndex = 0,
                    expectedChunkCount = 1,
                    expectedObjectType = ObjectType.FILE_CHUNK
                )

                assertEquals(size.toLong(), decodedHeader.plaintextLength)
                assertArrayEquals(plaintext, decrypted, "Round-trip mismatch for size=$size")
            }
        }
    }

    @Test
    fun `single-segment random access decryption matches exact byte slice`(@TempDir tempDir: Path) {
        val segSize = 4096 // 4 KiB segments for fast test
        val totalSize = segSize * 3 + 123
        val plaintext = CryptoPrimitives.randomBytes(totalSize)
        val fileId = testFileId()

        testKey().use { key ->
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = plaintext,
                fileKey = key,
                objectType = ObjectType.FILE_CHUNK,
                fileId = fileId,
                segmentSize = segSize
            )
            val cipherFile = tempDir.resolve("chunk0.pdrv").toFile()
            cipherFile.writeBytes(encrypted)

            // Seek directly to segment 2 and final segment 3 without decrypting segment 0 or 1
            val seg2 = PdrvObjectCipher.decryptSingleSegment(cipherFile, key, 2)
            assertArrayEquals(plaintext.copyOfRange(segSize * 2, segSize * 3), seg2)

            val seg3 = PdrvObjectCipher.decryptSingleSegment(cipherFile, key, 3)
            assertArrayEquals(plaintext.copyOfRange(segSize * 3, totalSize), seg3)
        }
    }

    @Test
    fun `tamper tests - flipping 1 byte anywhere in header, nonce, ciphertext, or tag fails`() {
        val segSize = 4096
        val plaintext = CryptoPrimitives.randomBytes(segSize * 2 + 500)
        val fileId = testFileId()

        testKey().use { key ->
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = plaintext,
                fileKey = key,
                objectType = ObjectType.FILE_CHUNK,
                fileId = fileId,
                segmentSize = segSize
            )

            // Test flipping a byte in: header (fileId byte), nonce0, ciphertext0, tag0, ciphertext2, tag2
            val positionsToFlip = listOf(
                10,                                       // inside header fileId
                ObjectHeader.HEADER_BYTES + 3,            // inside segment 0 nonce
                ObjectHeader.HEADER_BYTES + 12 + 100,     // inside segment 0 ciphertext
                ObjectHeader.HEADER_BYTES + 12 + segSize + 5, // inside segment 0 GCM tag
                encrypted.size - 20,                      // inside final segment ciphertext
                encrypted.size - 1                        // last byte of final GCM tag
            )

            for (pos in positionsToFlip) {
                val mutated = encrypted.copyOf()
                mutated[pos] = (mutated[pos].toInt() xor 0x01).toByte()
                assertThrows(CryptoException::class.java, {
                    PdrvObjectCipher.decryptBytes(mutated, key)
                }, "Bit flip at offset $pos MUST be rejected!")
            }
        }
    }

    @Test
    fun `tamper tests - removing a segment or truncating stream fails`() {
        val segSize = 4096
        val fullSegCipherSize = ObjectHeader.NONCE_BYTES + segSize + ObjectHeader.TAG_BYTES
        val plaintext = CryptoPrimitives.randomBytes(segSize * 3)
        val fileId = testFileId()

        testKey().use { key ->
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = plaintext,
                fileKey = key,
                objectType = ObjectType.FILE_CHUNK,
                fileId = fileId,
                segmentSize = segSize
            )

            // 1. Remove final segment (truncation)
            val truncated = encrypted.copyOfRange(0, encrypted.size - fullSegCipherSize)
            assertThrows(TamperDetectedException::class.java) {
                PdrvObjectCipher.decryptBytes(truncated, key)
            }

            // 2. Remove middle segment (segment 1)
            val seg1Start = ObjectHeader.HEADER_BYTES + fullSegCipherSize
            val seg2Start = seg1Start + fullSegCipherSize
            val missingMiddle = encrypted.copyOfRange(0, seg1Start) + encrypted.copyOfRange(seg2Start, encrypted.size)
            assertThrows(TamperDetectedException::class.java) {
                PdrvObjectCipher.decryptBytes(missingMiddle, key)
            }

            // 3. Append trailing garbage byte
            val withTrailing = encrypted + byteArrayOf(0x42)
            assertThrows(TamperDetectedException::class.java) {
                PdrvObjectCipher.decryptBytes(withTrailing, key)
            }
        }
    }

    @Test
    fun `tamper tests - swapping two segments fails due to segmentIndex AAD`() {
        val segSize = 4096
        val fullSegCipherSize = ObjectHeader.NONCE_BYTES + segSize + ObjectHeader.TAG_BYTES
        val plaintext = CryptoPrimitives.randomBytes(segSize * 2)
        val fileId = testFileId()

        testKey().use { key ->
            val encrypted = PdrvObjectCipher.encryptBytes(
                plaintext = plaintext,
                fileKey = key,
                objectType = ObjectType.FILE_CHUNK,
                fileId = fileId,
                segmentSize = segSize
            )

            val header = encrypted.copyOfRange(0, ObjectHeader.HEADER_BYTES)
            val seg0 = encrypted.copyOfRange(ObjectHeader.HEADER_BYTES, ObjectHeader.HEADER_BYTES + fullSegCipherSize)
            val seg1 = encrypted.copyOfRange(ObjectHeader.HEADER_BYTES + fullSegCipherSize, encrypted.size)
            val swapped = header + seg1 + seg0

            assertThrows(TamperDetectedException::class.java) {
                PdrvObjectCipher.decryptBytes(swapped, key)
            }
        }
    }

    @Test
    fun `tamper tests - swapping two chunks or wrong key or wrong fileId fails`() {
        val fileIdA = testFileId()
        val fileIdB = testFileId()

        testKey().use { keyA ->
            testKey().use { keyB ->
                val chunk0 = PdrvObjectCipher.encryptBytes(
                    plaintext = "chunk-zero-data".toByteArray(),
                    fileKey = keyA,
                    objectType = ObjectType.FILE_CHUNK,
                    fileId = fileIdA,
                    chunkIndex = 0,
                    chunkCount = 2
                )
                val chunk1 = PdrvObjectCipher.encryptBytes(
                    plaintext = "chunk-one-data".toByteArray(),
                    fileKey = keyA,
                    objectType = ObjectType.FILE_CHUNK,
                    fileId = fileIdA,
                    chunkIndex = 1,
                    chunkCount = 2
                )

                // Passing chunk1 where chunk0 is expected MUST fail
                assertThrows(TamperDetectedException::class.java) {
                    PdrvObjectCipher.decryptBytes(
                        ciphertext = chunk1,
                        fileKey = keyA,
                        expectedFileId = fileIdA,
                        expectedChunkIndex = 0,
                        expectedChunkCount = 2
                    )
                }

                // Passing chunk0 with wrong expected fileId MUST fail
                assertThrows(TamperDetectedException::class.java) {
                    PdrvObjectCipher.decryptBytes(
                        ciphertext = chunk0,
                        fileKey = keyA,
                        expectedFileId = fileIdB
                    )
                }

                // Decrypting with wrong key MUST fail
                assertThrows(TamperDetectedException::class.java) {
                    PdrvObjectCipher.decryptBytes(ciphertext = chunk0, fileKey = keyB)
                }
            }
        }
    }
}
