package com.pdrive.shared.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/**
 * Single place to configure CrypDrive's GitHub Releases auto-updater.
 * Push a new GitHub Release tagged e.g. `v1.0.1` containing `.msi`, `.deb`, and `.apk` assets
 * to trigger mandatory updates across Windows, Linux, and Android automatically.
 */
object GitHubUpdateConfig {
    const val CURRENT_VERSION: String = "1.0.2"
    const val CURRENT_VERSION_CODE: Int = 10002
    const val GITHUB_OWNER: String = "abhaytaknet"
    const val GITHUB_REPO: String = "CrypDrive"

    val LATEST_RELEASE_API_URL: String
        get() = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

    val RELEASES_PAGE_URL: String
        get() = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
}

enum class UpdatePlatform(val displayName: String) {
    WINDOWS("Windows"),
    LINUX("Linux"),
    ANDROID("Android")
}

data class AvailableUpdate(
    val version: String,
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val assetName: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val htmlUrl: String,
    val isMandatory: Boolean = true
)

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class UpdateRequired(val update: AvailableUpdate) : UpdateCheckResult
    data class Unavailable(val reason: String) : UpdateCheckResult
}

data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
)

@Serializable
internal data class GitHubReleaseAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L,
    val digest: String? = null
)

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubReleaseAssetDto> = emptyList()
)

object GitHubUpdateManager {

    private val json = Json { ignoreUnknownKeys = true }

    private val ALLOWED_HTTPS_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val DOWNLOAD_BUFFER_BYTES = 128 * 1024
    private const val MAX_REDIRECTS = 5

    fun detectDesktopPlatform(): UpdatePlatform {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return if (os.contains("win")) UpdatePlatform.WINDOWS else UpdatePlatform.LINUX
    }

    /**
     * Checks GitHub Releases for a newer version than [currentVersion].
     *
     * Safety design:
     * - Returns [UpdateCheckResult.Unavailable] when offline, repo not yet created (404), or GitHub
     *   is unreachable, so users are NEVER locked out of their encrypted vault during outages.
     * - Returns [UpdateCheckResult.UpdateRequired] ONLY when a newer release with a matching
     *   platform installer asset (or valid release URL) is confirmed over HTTPS.
     */
    suspend fun checkForUpdates(
        platform: UpdatePlatform,
        currentVersion: String = GitHubUpdateConfig.CURRENT_VERSION,
        apiUrl: String = GitHubUpdateConfig.LATEST_RELEASE_API_URL
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            if (!isAllowedHttpsUrl(apiUrl)) {
                return@withContext UpdateCheckResult.Unavailable("Invalid update URL.")
            }
            val body = httpGetText(apiUrl)
                ?: return@withContext UpdateCheckResult.Unavailable("No published release found yet.")
            parseReleaseResponse(body, platform, currentVersion)
        } catch (e: Exception) {
            UpdateCheckResult.Unavailable(e.message ?: "Unable to reach GitHub Releases.")
        }
    }

    internal fun parseReleaseResponse(
        rawJson: String,
        platform: UpdatePlatform,
        currentVersion: String
    ): UpdateCheckResult {
        val release = runCatching { json.decodeFromString<GitHubReleaseDto>(rawJson) }
            .getOrElse { return UpdateCheckResult.Unavailable("Invalid release metadata.") }

        if (release.draft || release.prerelease || release.tagName.isBlank()) {
            return UpdateCheckResult.UpToDate
        }

        val latestVersion = normalizeVersion(release.tagName)
        if (compareVersions(latestVersion, normalizeVersion(currentVersion)) <= 0) {
            return UpdateCheckResult.UpToDate
        }

        val asset = findBestAsset(release.assets, platform)
            ?: return UpdateCheckResult.Unavailable(
                "New release v$latestVersion found, but no ${platform.displayName} installer is attached yet."
            )

        if (!isAllowedHttpsUrl(asset.browserDownloadUrl)) {
            return UpdateCheckResult.Unavailable("Release asset URL is not an approved GitHub HTTPS endpoint.")
        }

        val sha256 = asset.digest
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(":")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

            ?: return UpdateCheckResult.Unavailable("Installer is missing a valid SHA-256 digest.")

        val notes = release.body?.trim().orEmpty()
            .ifBlank { "New mandatory CrypDrive update with improvements and fixes." }

        val htmlUrl = release.htmlUrl.takeIf { isAllowedHttpsUrl(it) } ?: GitHubUpdateConfig.RELEASES_PAGE_URL

        return UpdateCheckResult.UpdateRequired(
            AvailableUpdate(
                version = latestVersion,
                tagName = release.tagName,
                title = release.name?.takeIf { it.isNotBlank() } ?: "CrypDrive v$latestVersion",
                releaseNotes = notes,
                downloadUrl = asset.browserDownloadUrl,
                assetName = asset.name.ifBlank { "CrypDrive-$latestVersion" },
                sizeBytes = asset.size,
                sha256Hex = sha256,
                htmlUrl = htmlUrl,
                isMandatory = true
            )
        )
    }

    internal fun findBestAsset(
        assets: List<GitHubReleaseAssetDto>,
        platform: UpdatePlatform
    ): GitHubReleaseAssetDto? {
        val safeAssets = assets.filter { it.browserDownloadUrl.isNotBlank() && isAllowedHttpsUrl(it.browserDownloadUrl) }
        return when (platform) {
            UpdatePlatform.WINDOWS -> {
                safeAssets.firstOrNull { it.name.endsWith(".msi", ignoreCase = true) }
                    ?: safeAssets.firstOrNull { it.name.endsWith(".exe", ignoreCase = true) }
            }
            UpdatePlatform.LINUX -> {
                safeAssets.firstOrNull { it.name.endsWith(".deb", ignoreCase = true) }
                    ?: safeAssets.firstOrNull { it.name.endsWith(".AppImage", ignoreCase = true) }
            }
            UpdatePlatform.ANDROID -> {
                safeAssets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            }
        }
    }

    internal fun isAllowedHttpsUrl(urlStr: String): Boolean = runCatching {
        val uri = URI(urlStr.trim())
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase() ?: return@runCatching false
        scheme == "https" && host in ALLOWED_HTTPS_HOSTS
    }.getOrDefault(false)

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

    /**
     * Numeric semver comparison (`1.0.10 > 1.0.2`, `1.2.0 > 1.1.9`).
     */
    fun compareVersions(left: String, right: String): Int {
        val lParts = normalizeVersion(left).split(".").map { it.toIntOrNull() ?: 0 }
        val rParts = normalizeVersion(right).split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(lParts.size, rParts.size)
        for (i in 0 until maxLen) {
            val l = lParts.getOrElse(i) { 0 }
            val r = rParts.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    /**
     * Streams the update installer over HTTPS with redirect-host validation and mandatory SHA-256 verification.
     */
    suspend fun verifyInstaller(update: AvailableUpdate, file: File) = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual.equals(update.sha256Hex, ignoreCase = true)) { "Installer verification failed." }
    }

    suspend fun downloadUpdate(
        update: AvailableUpdate,
        destinationFile: File,
        onProgress: (UpdateDownloadProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(update.sha256Hex.matches(Regex("[a-fA-F0-9]{64}"))) { "Missing update checksum" }
        destinationFile.parentFile?.mkdirs()
        val conn = openValidatedConnection(update.downloadUrl, acceptHeader = "application/octet-stream")
        val partFile = File.createTempFile("crypdrive-update-", ".part", destinationFile.absoluteFile.parentFile)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed (HTTP $code).")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: update.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            val startedNs = System.nanoTime()
            var lastEmitMs = 0L

            conn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(partFile), DOWNLOAD_BUFFER_BYTES).use { output ->
                    val buf = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastEmitMs >= 100L || (total > 0L && downloaded >= total)) {
                            lastEmitMs = nowMs
                            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                            val speed = (downloaded / elapsedSec).toLong()
                            onProgress(UpdateDownloadProgress(downloaded, total, speed))
                        }
                    }
                    output.flush()
                }
            }

            val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHex.equals(update.sha256Hex, ignoreCase = true)) {
                throw SecurityException("Update checksum mismatch.")
            }

            if (destinationFile.exists()) destinationFile.delete()
            check(partFile.renameTo(destinationFile)) { "Failed to finalize downloaded update file." }
            destinationFile
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetText(urlStr: String): String? {
        val conn = openValidatedConnection(urlStr, acceptHeader = "application/vnd.github+json")
        return try {
            val code = conn.responseCode
            when (code) {
                404 -> null
                in 200..299 -> conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                else -> throw IllegalStateException("GitHub API returned HTTP $code.")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openValidatedConnection(initialUrl: String, acceptHeader: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowedHttpsUrl(currentUrl)) {
                throw SecurityException("Blocked non-approved update host: $currentUrl")
            }
            val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "CrypDrive/${GitHubUpdateConfig.CURRENT_VERSION}")
                setRequestProperty("Accept", acceptHeader)
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header.")
                currentUrl = URI(currentUrl).resolve(location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while downloading update.")
    }
}
