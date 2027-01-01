package com.pdrive.desktop

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.zeroize
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The key is passed to Secret Service on stdin and never appears in argv or on disk. */
internal class LinuxSessionFile(
    private val dir: File,
    private val secret: (String, String, ByteArray?) -> ByteArray = ::secretTool
) {
    private val file = File(dir, "session_config.enc")
    private val legacy = File(dir, "session_config.json")
    private val aad = "CrypDrive.session.v1".toByteArray()

    private fun id(bytes: ByteArray) = UUID.fromString(String(bytes, 0, 36, Charsets.US_ASCII)).toString()

    private fun decode(bytes: ByteArray): ByteArray {
        val key = secret("lookup", id(bytes), null)
        try {
            return CryptoPrimitives.aesGcmDecrypt(key, bytes.copyOfRange(36, 48),
                bytes.copyOfRange(48, bytes.size), aad)
        } finally {
            key.zeroize()
        }
    }

    fun load(): ByteArray? {
        if (file.exists()) return decode(file.readBytes())
        if (!legacy.exists()) return null
        val plain = legacy.readBytes()
        try {
            save(plain)
            return plain
        } catch (failure: Exception) {
            plain.zeroize()
            throw failure
        }
    }

    fun save(plain: ByteArray) {
        val fresh = !file.exists()
        val id = if (fresh) UUID.randomUUID().toString() else id(file.readBytes())
        val key = if (fresh) CryptoPrimitives.randomBytes(32) else secret("lookup", id, null)
        try {
            if (fresh) secret("store", id, key)
            val nonce = CryptoPrimitives.randomBytes(12)
            val encrypted = id.toByteArray() + nonce + CryptoPrimitives.aesGcmEncrypt(key, nonce, plain, aad)
            if (fresh) {
                val checkBytes = decode(encrypted)
                try { check(checkBytes.contentEquals(plain)) } finally { checkBytes.zeroize() }
            }
            val tmp = Files.createTempFile(dir.toPath(), ".session-", ".tmp")
            try {
                Files.write(tmp, encrypted)
                Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(tmp)
            }
            Files.deleteIfExists(legacy.toPath())
            Files.deleteIfExists(File(dir, "session_config.json.tmp").toPath())
        } finally {
            key.zeroize()
        }
    }

    fun clear(): Boolean {
        var ok = true
        if (file.exists()) {
            val id = runCatching { id(file.readBytes()) }.getOrNull()
            if (runCatching { Files.deleteIfExists(file.toPath()) }.isFailure) ok = false
            if (id != null && runCatching { secret("clear", id, null) }.isFailure) ok = false
        }
        return ok
    }
}

private fun secretTool(action: String, id: String, key: ByteArray?): ByteArray {
    val args = mutableListOf("/usr/bin/secret-tool", action)
    if (key != null) args.add("--label=CrypDrive session")
    args.addAll(listOf("application", "CrypDrive", "session", id))
    val process = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        process.outputStream.use { out ->
            if (key != null) {
                val encoded = Base64.getEncoder().encode(key)
                try { out.write(encoded) } finally { encoded.zeroize() }
            }
        }
        check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) {
            "Unlock your Linux Secret Service keyring and retry."
        }
        if (action != "lookup") return byteArrayOf()
        val data = process.inputStream.use { it.readNBytes(128) }
        return try {
            Base64.getMimeDecoder().decode(data).also { check(it.size == 32) }
        } finally {
            data.zeroize()
        }
    } finally {
        process.destroyForcibly()
    }
}
