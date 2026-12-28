package com.pdrive.shared.security

import java.io.File

/**
 * Hardens all local file download and staging paths against path traversal (`../`),
 * absolute path injection, null bytes, control characters, and Windows reserved device names
 * (Blueprint Phase 7 Security Review).
 */
object PathSanitizer {

    private val WINDOWS_RESERVED = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    private val INVALID_CHARS = Regex("[<>:\"/\\\\|?*\\u0000-\\u001F]")

    /**
     * Converts any untrusted file name (from a journal, remote sync, or share intent)
     * into a strictly safe single-segment filename.
     */
    fun sanitizeFileName(rawName: String, fallback: String = "file"): String {
        // Strip any directory components (Unix or Windows separators)
        val leaf = rawName
            .replace('\\', '/')
            .substringAfterLast('/')
            .trim()
            .replace(INVALID_CHARS, "_")
            .trim('.', ' ')

        if (leaf.isEmpty() || leaf == "." || leaf == "..") {
            return fallback
        }

        val stem = leaf.substringBefore('.').uppercase()
        val safe = if (stem in WINDOWS_RESERVED) "_$leaf" else leaf
        return safe.take(200)
    }

    /**
     * Resolves [untrustedFileName] strictly inside [baseDir] and verifies via canonical paths
     * that the resulting file cannot escape [baseDir].
     */
    fun safeChildFile(baseDir: File, untrustedFileName: String): File {
        baseDir.mkdirs()
        val cleanName = sanitizeFileName(untrustedFileName)
        val candidate = File(baseDir, cleanName)
        val canonicalBase = baseDir.canonicalFile
        val canonicalCandidate = candidate.canonicalFile

        val basePath = canonicalBase.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (!canonicalCandidate.path.startsWith(basePath)) {
            throw SecurityException("Path traversal blocked for filename: $cleanName")
        }
        return canonicalCandidate
    }
}
