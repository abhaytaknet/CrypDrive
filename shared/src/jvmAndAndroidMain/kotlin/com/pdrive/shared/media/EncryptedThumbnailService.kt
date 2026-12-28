package com.pdrive.shared.media

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.FileKey
import com.pdrive.shared.crypto.ObjectHeader
import com.pdrive.shared.crypto.ObjectType
import com.pdrive.shared.crypto.PdrvObjectCipher
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Encrypts and caches photo/video thumbnails using the PDRV v1 format (`ObjectType.THUMBNAIL`)
 * so zero plaintext thumbnails are ever persisted to disk (Blueprint Phase 6 & Threat Model).
 */
class EncryptedThumbnailService(
    private val masterKey: VaultMasterKey,
    private val vaultId: String,
    private val encryptedCacheDir: File
) {
    init {
        encryptedCacheDir.mkdirs()
    }

    /**
     * Encrypts [thumbnailBytes] (e.g., JPEG/WebP preview) bound to [nodeId] + [versionId]
     * and stores only authenticated PDRV v1 ciphertext in [encryptedCacheDir].
     */
    fun encryptAndCacheThumbnail(
        nodeId: String,
        versionId: String,
        thumbnailBytes: ByteArray
    ): File {
        val fileId = deriveThumbnailFileId(nodeId, versionId)
        val thumbKey = deriveThumbnailKey(nodeId, versionId)
        return try {
            val cipherBytes = PdrvObjectCipher.encryptBytes(
                plaintext = thumbnailBytes,
                fileKey = thumbKey,
                fileId = fileId,
                chunkIndex = 0,
                chunkCount = 1,
                objectType = ObjectType.THUMBNAIL
            )
            val cacheFile = cacheFileFor(nodeId, versionId)
            val tmp = File(encryptedCacheDir, "${cacheFile.name}.tmp")
            tmp.writeBytes(cipherBytes)
            if (cacheFile.exists()) cacheFile.delete()
            check(tmp.renameTo(cacheFile)) { "Failed to commit encrypted thumbnail cache file" }
            cacheFile
        } finally {
            thumbKey.close()
        }
    }

    /**
     * Decrypts a cached thumbnail into memory after verifying its full PDRV v1 header & GCM tag.
     * Returns null if not cached.
     */
    fun loadDecryptedThumbnail(nodeId: String, versionId: String): ByteArray? {
        val cacheFile = cacheFileFor(nodeId, versionId)
        if (!cacheFile.isFile) return null

        val fileId = deriveThumbnailFileId(nodeId, versionId)
        val thumbKey = deriveThumbnailKey(nodeId, versionId)
        return try {
            val (_, plain) = PdrvObjectCipher.decryptBytes(
                ciphertext = cacheFile.readBytes(),
                fileKey = thumbKey,
                expectedFileId = fileId,
                expectedChunkIndex = 0,
                expectedChunkCount = 1,
                expectedObjectType = ObjectType.THUMBNAIL
            )
            plain
        } finally {
            thumbKey.close()
        }
    }

    fun deleteCachedThumbnail(nodeId: String, versionId: String) {
        val f = cacheFileFor(nodeId, versionId)
        if (f.exists()) f.delete()
    }

    fun clearAllCachedThumbnails() {
        encryptedCacheDir.listFiles()?.forEach { it.delete() }
    }

    private fun cacheFileFor(nodeId: String, versionId: String): File {
        val idHash = CryptoPrimitives.hmacSha256(
            key = vaultId.toByteArray(StandardCharsets.UTF_8),
            data = "$nodeId:$versionId".toByteArray(StandardCharsets.UTF_8)
        ).take(16).joinToString("") { "%02x".format(it) }
        return File(encryptedCacheDir, "th_$idHash.pdrv")
    }

    private fun deriveThumbnailFileId(nodeId: String, versionId: String): ByteArray {
        val full = CryptoPrimitives.hkdfSha256(
            ikm = "$vaultId:$nodeId:$versionId".toByteArray(StandardCharsets.UTF_8),
            salt = "pdrive:v1:thumb:fileid".toByteArray(StandardCharsets.UTF_8),
            info = "thumbnail-file-id".toByteArray(StandardCharsets.UTF_8),
            length = ObjectHeader.FILE_ID_BYTES
        )
        return full
    }

    private fun deriveThumbnailKey(nodeId: String, versionId: String): FileKey {
        val subkey = VaultKeyManager.deriveContentHmacKey(masterKey, vaultId)
        val derived = try {
            CryptoPrimitives.hkdfSha256(
                ikm = subkey,
                salt = vaultId.toByteArray(StandardCharsets.UTF_8),
                info = "pdrive:v1:thumb:key:$nodeId:$versionId".toByteArray(StandardCharsets.UTF_8),
                length = CryptoPrimitives.KEY_BYTES
            )
        } finally {
            subkey.zeroize()
        }
        return FileKey(derived)
    }
}
