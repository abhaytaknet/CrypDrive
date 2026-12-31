package com.pdrive.shared.security

import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import java.io.File
import java.util.Base64

/**
 * Windows DPAPI (CurrentUser scope) wrapper for optional "Remember this device" unlock
 * (Blueprint Section 4 & Phase 5).
 *
 * Security properties:
 * - Uses Windows ProtectedData::Protect / Unprotect scoped to the logged-in Windows user.
 * - Passes raw key bytes via stdin pipe only (never command-line arguments or temp plaintext files).
 * - Uses application-specific entropy so other user-level processes cannot trivially unwrap.
 * - Zeroizes temporary byte buffers immediately after use.
 */
class WindowsDpapiVaultLocker(
    private val storageFile: File,
    private val entropyLabel: String = DEFAULT_ENTROPY_LABEL
) {
    companion object {
        const val DEFAULT_ENTROPY_LABEL = "PersonalCloudDrive.DPAPI.VaultMasterKey.v1"

        fun defaultStorageFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: File(System.getProperty("user.home"), ".pdrive").absolutePath
            val dir = File(localAppData, "CrypDriveData").also { it.mkdirs() }
            return File(dir, "vault_dpapi.bin")
        }

        fun isWindows(): Boolean =
            System.getProperty("os.name").orEmpty().lowercase().contains("win")
    }

    fun isAvailable(): Boolean = isWindows()

    fun hasStoredKey(): Boolean = storageFile.isFile && storageFile.length() > 0L

    fun clearStoredKey() {
        if (storageFile.exists()) {
            storageFile.delete()
        }
    }

    /**
     * Protects arbitrary sensitive bytes with Windows DPAPI (CurrentUser) and writes only ciphertext atomically.
     */
    fun protectBytes(rawBytes: ByteArray) {
        check(isWindows()) { "Windows DPAPI is only available on Windows" }
        storageFile.parentFile?.mkdirs()

        val inputB64 = Base64.getEncoder().encodeToString(rawBytes)
        val safeEntropy = entropyLabel.replace("'", "''")
        val script = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Security
            ${'$'}inB64 = [Console]::In.ReadToEnd().Trim()
            ${'$'}raw = [Convert]::FromBase64String(${'$'}inB64)
            ${'$'}entropy = [Text.Encoding]::UTF8.GetBytes('$safeEntropy')
            ${'$'}protected = [System.Security.Cryptography.ProtectedData]::Protect(
                ${'$'}raw, ${'$'}entropy, [System.Security.Cryptography.DataProtectionScope]::CurrentUser
            )
            [Array]::Clear(${'$'}raw, 0, ${'$'}raw.Length)
            [Console]::Out.Write([Convert]::ToBase64String(${'$'}protected))
        """.trimIndent()

        val protectedB64 = runPowerShell(script, inputB64).trim()
        val protectedBytes = Base64.getDecoder().decode(protectedB64)
        val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmpFile.writeBytes(protectedBytes)
        if (!tmpFile.renameTo(storageFile)) {
            storageFile.writeBytes(protectedBytes)
            tmpFile.delete()
        }
    }

    /**
     * Unprotects DPAPI ciphertext from [storageFile]. Caller must zeroize the returned array.
     */
    fun unprotectBytes(): ByteArray {
        check(isWindows()) { "Windows DPAPI is only available on Windows" }
        require(hasStoredKey()) { "No stored DPAPI blob found" }

        val protectedB64 = Base64.getEncoder().encodeToString(storageFile.readBytes())
        val safeEntropy = entropyLabel.replace("'", "''")
        val script = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Security
            ${'$'}inB64 = [Console]::In.ReadToEnd().Trim()
            ${'$'}protected = [Convert]::FromBase64String(${'$'}inB64)
            ${'$'}entropy = [Text.Encoding]::UTF8.GetBytes('$safeEntropy')
            ${'$'}raw = [System.Security.Cryptography.ProtectedData]::Unprotect(
                ${'$'}protected, ${'$'}entropy, [System.Security.Cryptography.DataProtectionScope]::CurrentUser
            )
            ${'$'}outB64 = [Convert]::ToBase64String(${'$'}raw)
            [Array]::Clear(${'$'}raw, 0, ${'$'}raw.Length)
            [Console]::Out.Write(${'$'}outB64)
        """.trimIndent()

        val rawB64 = runPowerShell(script, protectedB64).trim()
        return Base64.getDecoder().decode(rawB64)
    }

    /**
     * Protects [masterKey] with Windows DPAPI (CurrentUser) and writes only ciphertext to [storageFile].
     */
    fun protectMasterKey(masterKey: VaultMasterKey) {
        val rawBytes = masterKey.copyBytes()
        try {
            protectBytes(rawBytes)
        } finally {
            rawBytes.zeroize()
        }
    }

    /**
     * Unprotects the DPAPI blob from [storageFile] and returns a fresh [VaultMasterKey].
     */
    fun unprotectMasterKey(): VaultMasterKey {
        val rawBytes = unprotectBytes()
        return try {
            VaultMasterKey(rawBytes)
        } finally {
            rawBytes.zeroize()
        }
    }

    private fun runPowerShell(script: String, stdinPayload: String): String {
        val process = ProcessBuilder(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-Command", script
        ).redirectErrorStream(false).start()

        process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(stdinPayload)
            writer.flush()
        }

        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val stderr = process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            error("DPAPI PowerShell operation failed (exit=$exitCode): ${stderr.trim()}")
        }
        return stdout
    }
}
