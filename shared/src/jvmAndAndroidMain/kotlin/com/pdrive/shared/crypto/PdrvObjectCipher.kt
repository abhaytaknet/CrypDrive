package com.pdrive.shared.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Streaming and random-access authenticated encryption for the PDRV v1 object format.
 *
 * Wire layout:
 *   [43-byte ObjectHeader]
 *   [Segment 0: 12-byte random nonce | AES-256-GCM ciphertext | 16-byte tag]
 *   [Segment 1: 12-byte random nonce | AES-256-GCM ciphertext | 16-byte tag]
 *   ...
 *
 * Every segment's GCM Additional Authenticated Data (AAD) is:
 *   encodedHeader (43 bytes) || segmentIndex (4-byte uint32 BE) || isFinalSegment (1 byte: 0 or 1)
 *
 * This guarantees that:
 * - Any header tampering, bit-flip, segment deletion, segment reordering, truncation,
 *   trailing garbage, chunk swap, or cross-file swap is immediately rejected.
 * - Any single 1 MiB segment can be decrypted independently for range-based video seeking.
 */
object PdrvObjectCipher {

    /**
     * Encrypts [header.plaintextLength] bytes from [input] into [output] in authenticated segments.
     */
    fun encryptChunk(
        input: InputStream,
        output: OutputStream,
        fileKey: FileKey,
        header: ObjectHeader
    ) {
        val encodedHeader = header.encode()
        output.write(encodedHeader)

        val totalSegments = header.segmentCount
        var remaining = header.plaintextLength
        val buffer = ByteArray(header.segmentSize)

        for (segIdx in 0 until totalSegments) {
            val expectedPlainLen = if (header.plaintextLength == 0L) {
                0
            } else {
                minOf(header.segmentSize.toLong(), remaining).toInt()
            }

            val plaintext = if (expectedPlainLen == 0) {
                ByteArray(0)
            } else {
                readFully(input, buffer, expectedPlainLen)
                if (expectedPlainLen == buffer.size) buffer else buffer.copyOf(expectedPlainLen)
            }

            val isFinal = (segIdx == totalSegments - 1)
            val nonce = CryptoPrimitives.randomBytes(ObjectHeader.NONCE_BYTES)
            val aad = buildSegmentAad(encodedHeader, segIdx, isFinal)
            val ciphertextWithTag = CryptoPrimitives.aesGcmEncrypt(fileKey.raw(), nonce, plaintext, aad)

            output.write(nonce)
            output.write(ciphertextWithTag)
            remaining -= expectedPlainLen
        }
        output.flush()
    }

    /**
     * Convenience helper for in-memory payloads (journals, snapshots, thumbnails, tests).
     */
    fun encryptBytes(
        plaintext: ByteArray,
        fileKey: FileKey,
        objectType: ObjectType,
        fileId: ByteArray,
        chunkIndex: Int = 0,
        chunkCount: Int = 1,
        segmentSize: Int = ObjectHeader.DEFAULT_SEGMENT_SIZE
    ): ByteArray {
        val header = ObjectHeader(
            objectType = objectType,
            fileId = fileId,
            chunkIndex = chunkIndex,
            chunkCount = chunkCount,
            segmentSize = segmentSize,
            plaintextLength = plaintext.size.toLong()
        )
        val out = ByteArrayOutputStream()
        encryptChunk(ByteArrayInputStream(plaintext), out, fileKey, header)
        return out.toByteArray()
    }

    /**
     * Decrypts and verifies every segment of a PDRV v1 object stream.
     * Enforces expected [expectedFileId], [expectedChunkIndex], [expectedChunkCount], and [expectedObjectType]
     * if provided, so swapped chunks or transplanted objects are rejected before plaintext is trusted.
     */
    fun decryptChunk(
        input: InputStream,
        output: OutputStream,
        fileKey: FileKey,
        expectedFileId: ByteArray? = null,
        expectedChunkIndex: Int? = null,
        expectedChunkCount: Int? = null,
        expectedObjectType: ObjectType? = null
    ): ObjectHeader {
        val encodedHeader = ByteArray(ObjectHeader.HEADER_BYTES)
        try {
            readFully(input, encodedHeader, ObjectHeader.HEADER_BYTES)
        } catch (e: EOFException) {
            throw FormatException("Truncated PDRV object header", e)
        }

        val header = ObjectHeader.decode(encodedHeader)

        if (expectedObjectType != null && header.objectType != expectedObjectType) {
            throw TamperDetectedException("Object type mismatch: expected $expectedObjectType, got ${header.objectType}")
        }
        if (expectedFileId != null && !header.fileId.contentEquals(expectedFileId)) {
            throw TamperDetectedException("File ID mismatch (possible cross-file swap)")
        }
        if (expectedChunkIndex != null && header.chunkIndex != expectedChunkIndex) {
            throw TamperDetectedException("Chunk index mismatch: expected $expectedChunkIndex, got ${header.chunkIndex}")
        }
        if (expectedChunkCount != null && header.chunkCount != expectedChunkCount) {
            throw TamperDetectedException("Chunk count mismatch: expected $expectedChunkCount, got ${header.chunkCount}")
        }

        val totalSegments = header.segmentCount
        var remaining = header.plaintextLength

        for (segIdx in 0 until totalSegments) {
            val expectedPlainLen = if (header.plaintextLength == 0L) {
                0
            } else {
                minOf(header.segmentSize.toLong(), remaining).toInt()
            }

            val nonce = ByteArray(ObjectHeader.NONCE_BYTES)
            val ctWithTag = ByteArray(expectedPlainLen + ObjectHeader.TAG_BYTES)
            try {
                readFully(input, nonce, nonce.size)
                readFully(input, ctWithTag, ctWithTag.size)
            } catch (e: EOFException) {
                throw TamperDetectedException("Truncated PDRV object at segment $segIdx of $totalSegments", e)
            }

            val isFinal = (segIdx == totalSegments - 1)
            val aad = buildSegmentAad(encodedHeader, segIdx, isFinal)
            val plaintext = CryptoPrimitives.aesGcmDecrypt(fileKey.raw(), nonce, ctWithTag, aad)

            if (plaintext.size != expectedPlainLen) {
                throw TamperDetectedException("Decrypted segment length mismatch")
            }
            if (plaintext.isNotEmpty()) {
                output.write(plaintext)
            }
            remaining -= expectedPlainLen
        }

        // Reject any trailing unauthenticated garbage appended after the final segment
        if (input.read() != -1) {
            throw TamperDetectedException("Unexpected trailing bytes after final PDRV segment")
        }

        output.flush()
        return header
    }

    fun decryptBytes(
        ciphertext: ByteArray,
        fileKey: FileKey,
        expectedFileId: ByteArray? = null,
        expectedChunkIndex: Int? = null,
        expectedChunkCount: Int? = null,
        expectedObjectType: ObjectType? = null
    ): Pair<ObjectHeader, ByteArray> {
        val out = ByteArrayOutputStream()
        val header = decryptChunk(
            input = ByteArrayInputStream(ciphertext),
            output = out,
            fileKey = fileKey,
            expectedFileId = expectedFileId,
            expectedChunkIndex = expectedChunkIndex,
            expectedChunkCount = expectedChunkCount,
            expectedObjectType = expectedObjectType
        )
        return header to out.toByteArray()
    }

    /**
     * Random-access single-segment decryption for range-based video streaming (Blueprint p.5 & p.8).
     * Reads only the 43-byte header + the requested segment from disk and verifies its full AAD + GCM tag.
     */
    fun decryptSingleSegment(
        cipherFile: File,
        fileKey: FileKey,
        segmentIndex: Int
    ): ByteArray {
        RandomAccessFile(cipherFile, "r").use { raf ->
            val encodedHeader = ByteArray(ObjectHeader.HEADER_BYTES)
            raf.readFully(encodedHeader)
            val header = ObjectHeader.decode(encodedHeader)

            if (segmentIndex !in 0 until header.segmentCount) {
                throw IndexOutOfBoundsException("Segment $segmentIndex out of range 0 until ${header.segmentCount}")
            }

            val fullSegCipherSize = ObjectHeader.NONCE_BYTES.toLong() + header.segmentSize.toLong() + ObjectHeader.TAG_BYTES.toLong()
            val segmentOffset = ObjectHeader.HEADER_BYTES.toLong() + segmentIndex.toLong() * fullSegCipherSize

            val isFinal = (segmentIndex == header.segmentCount - 1)
            val expectedPlainLen = if (header.plaintextLength == 0L) {
                0
            } else if (!isFinal) {
                header.segmentSize
            } else {
                val rem = (header.plaintextLength % header.segmentSize).toInt()
                if (rem == 0) header.segmentSize else rem
            }

            raf.seek(segmentOffset)
            val nonce = ByteArray(ObjectHeader.NONCE_BYTES)
            val ctWithTag = ByteArray(expectedPlainLen + ObjectHeader.TAG_BYTES)
            try {
                raf.readFully(nonce)
                raf.readFully(ctWithTag)
            } catch (e: EOFException) {
                throw TamperDetectedException("Truncated segment $segmentIndex in cipher file", e)
            }

            val aad = buildSegmentAad(encodedHeader, segmentIndex, isFinal)
            return CryptoPrimitives.aesGcmDecrypt(fileKey.raw(), nonce, ctWithTag, aad)
        }
    }

    internal fun buildSegmentAad(encodedHeader: ByteArray, segmentIndex: Int, isFinal: Boolean): ByteArray {
        val aad = ByteArray(encodedHeader.size + 5)
        encodedHeader.copyInto(aad, 0)
        val pos = encodedHeader.size
        aad[pos] = ((segmentIndex ushr 24) and 0xFF).toByte()
        aad[pos + 1] = ((segmentIndex ushr 16) and 0xFF).toByte()
        aad[pos + 2] = ((segmentIndex ushr 8) and 0xFF).toByte()
        aad[pos + 3] = (segmentIndex and 0xFF).toByte()
        aad[pos + 4] = if (isFinal) 1 else 0
        return aad
    }

    private fun readFully(input: InputStream, dest: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = input.read(dest, offset, length - offset)
            if (read == -1) {
                throw EOFException("Expected $length bytes, reached EOF after $offset bytes")
            }
            offset += read
        }
    }
}
