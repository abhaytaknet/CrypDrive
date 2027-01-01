package com.pdrive.shared.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GitHubUpdateManagerTest {

    @Test
    fun `semver comparison handles multi-digit and v-prefixed tags`() {
        assertTrue(GitHubUpdateManager.compareVersions("v1.0.10", "1.0.2") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("v1.1.0", "1.0.9") > 0)
        assertEquals(0, GitHubUpdateManager.compareVersions("v1.0.0", "1.0.0"))
        assertTrue(GitHubUpdateManager.compareVersions("1.0.0", "1.0.1") < 0)
        assertTrue(GitHubUpdateManager.compareVersions("2.0", "1.9.9") > 0)
    }

    @Test
    fun `parses GitHub release JSON and picks correct platform installer with sha256 digest`() {
        val sampleJson = """
            {
              "tag_name": "v1.0.2",
              "name": "CrypDrive v1.0.2",
              "body": "Bug fixes and speed improvements",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/abhaytaknet/CrypDrive/releases/tag/v1.0.2",
              "assets": [
                {
                  "name": "CrypDrive-1.0.2.msi",
                  "browser_download_url": "https://github.com/abhaytaknet/CrypDrive/releases/download/v1.0.2/CrypDrive-1.0.2.msi",
                  "size": 110000000,
                  "digest": "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                },
                {
                  "name": "crypdrive_1.0.2_amd64.deb",
                  "browser_download_url": "https://github.com/abhaytaknet/CrypDrive/releases/download/v1.0.2/crypdrive_1.0.2_amd64.deb",
                  "size": 107000000,
                  "digest": "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                },
                {
                  "name": "CrypDrive-Android.apk",
                  "browser_download_url": "https://github.com/abhaytaknet/CrypDrive/releases/download/v1.0.2/CrypDrive-Android.apk",
                  "size": 132000000,
                  "digest": "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                }
              ]
            }
        """.trimIndent()

        for (bad in listOf("invalid", "sha256:1234", "")) {
            val result = GitHubUpdateManager.parseReleaseResponse(
                sampleJson.replace("sha256:" + "a".repeat(64), bad), UpdatePlatform.LINUX, "1.0.0"
            )
            assertTrue(result is UpdateCheckResult.Unavailable)
        }

        val win = GitHubUpdateManager.parseReleaseResponse(sampleJson, UpdatePlatform.WINDOWS, "1.0.0")
        assertTrue(win is UpdateCheckResult.UpdateRequired)
        win as UpdateCheckResult.UpdateRequired
        assertEquals("1.0.2", win.update.version)
        assertEquals("CrypDrive-1.0.2.msi", win.update.assetName)
        val installer = java.io.File.createTempFile("installer", ".test")
        try {
            installer.writeText("abc")
            val update = win.update.copy(sha256Hex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            kotlinx.coroutines.runBlocking {
                GitHubUpdateManager.verifyInstaller(update, installer)
                installer.appendText("changed")
                assertTrue(runCatching { GitHubUpdateManager.verifyInstaller(update, installer) }.isFailure)
            }
        } finally { installer.delete() }
        assertTrue(win.update.isMandatory)

        val linux = GitHubUpdateManager.parseReleaseResponse(sampleJson, UpdatePlatform.LINUX, "1.0.0")
        assertTrue(linux is UpdateCheckResult.UpdateRequired)
        assertEquals("crypdrive_1.0.2_amd64.deb", (linux as UpdateCheckResult.UpdateRequired).update.assetName)

        val android = GitHubUpdateManager.parseReleaseResponse(sampleJson, UpdatePlatform.ANDROID, "1.0.0")
        assertTrue(android is UpdateCheckResult.UpdateRequired)
        assertEquals("CrypDrive-Android.apk", (android as UpdateCheckResult.UpdateRequired).update.assetName)

        val upToDate = GitHubUpdateManager.parseReleaseResponse(sampleJson, UpdatePlatform.WINDOWS, "1.0.2")
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
    }

    @Test
    fun `rejects non-https and non-github download URLs`() {
        assertTrue(GitHubUpdateManager.isAllowedHttpsUrl("https://github.com/abhaytaknet/CrypDrive/releases/latest"))
        assertTrue(GitHubUpdateManager.isAllowedHttpsUrl("https://objects.githubusercontent.com/file.apk"))
        assertFalse(GitHubUpdateManager.isAllowedHttpsUrl("http://github.com/abhaytaknet/CrypDrive/releases/latest"))
        assertFalse(GitHubUpdateManager.isAllowedHttpsUrl("https://evil.example.com/CrypDrive.msi"))
    }
}
