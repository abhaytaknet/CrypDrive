package com.pdrive.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pdrive.shared.update.AvailableUpdate
import com.pdrive.shared.update.GitHubUpdateConfig
import com.pdrive.shared.update.GitHubUpdateManager
import com.pdrive.shared.update.UpdateDownloadProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI

/**
 * Full-screen mandatory update gate for Windows & Linux.
 * When a newer GitHub Release exists, users MUST download and install the update
 * before accessing CrypDrive (no skip, cancel, or bypass button).
 */
@Composable
fun DesktopMandatoryUpdateScreen(
    update: AvailableUpdate,
    onInstallLaunchedExit: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<UpdateDownloadProgress?>(null) }
    var statusText by remember { mutableStateOf("A newer version of CrypDrive is required to continue.") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var downloadedFile by remember { mutableStateOf<File?>(null) }

    val isWindows = remember { System.getProperty("os.name").orEmpty().lowercase().contains("win") }

    fun startDownloadAndInstall() {
        if (downloading) return
        downloading = true
        errorText = null
        statusText = "Downloading ${update.assetName}..."
        scope.launch {
            runCatching {
                val existing = downloadedFile
                val targetFile = if (existing != null && existing.isFile && existing.length() > 0L) {
                    downloadedFile = null
                    GitHubUpdateManager.verifyInstaller(update, existing)
                    downloadedFile = existing
                    existing
                } else {
                    val tempDir = java.nio.file.Files.createTempDirectory("crypdrive-update-").toFile()
                    val safeName = update.assetName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(tempDir, safeName)
                    GitHubUpdateManager.downloadUpdate(update, dest) { p ->
                        progress = p
                    }.also { downloadedFile = it }
                }

                statusText = "Verified SHA-256! Launching installer..."

                withContext(Dispatchers.IO) {
                    launchDesktopInstallerAndRelaunch(targetFile, isWindows)
                }
                delay(400L)
                onInstallLaunchedExit()
            }.onFailure { err ->
                errorText = err.message ?: "Update failed. Please retry."
                statusText = "Could not complete update."
                downloading = false
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier.widthIn(min = 420.dp, max = 560.dp).fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    DesktopBrandAssets.windowIconBitmap?.let { logo ->
                        Image(
                            bitmap = logo,
                            contentDescription = "CrypDrive logo",
                            modifier = Modifier.size(64.dp)
                        )
                    }
                    Text(
                        text = "Update Required",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Text(
                            text = "v${GitHubUpdateConfig.CURRENT_VERSION}  →  v${update.version}" +
                                if (update.sizeBytes > 0L) "  •  ${formatUpdateBytes(update.sizeBytes)}" else "",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }

                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp, max = 160.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("What's New in ${update.title}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(update.releaseNotes, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    val prog = progress
                    if (downloading || prog != null) {
                        val frac = if (prog != null && prog.totalBytes > 0L) {
                            (prog.downloadedBytes.toFloat() / prog.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth().height(8.dp)
                            )
                            if (prog != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        text = "${(frac * 100f).toInt()}% • ${formatUpdateBytes(prog.downloadedBytes)} / ${formatUpdateBytes(prog.totalBytes)}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Text(
                                        text = "${formatUpdateBytes(prog.speedBytesPerSec)}/s",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    if (!errorText.isNullOrBlank()) {
                        Text(
                            text = errorText!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Button(
                        enabled = !downloading,
                        onClick = { startDownloadAndInstall() },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = when {
                                downloading -> "Updating…"
                                errorText != null -> "Retry Update Now"
                                downloadedFile != null -> "Install Update & Relaunch"
                                else -> "Update Now"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (errorText != null) {
                        TextButton(
                            onClick = {
                                runCatching {
                                    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                                        Desktop.getDesktop().browse(URI(update.htmlUrl))
                                    }
                                }
                            }
                        ) { Text("Download manually from GitHub Releases") }
                    }

                    Text(
                        text = "This update cannot be skipped. Your encrypted files in Telegram remain completely safe.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun launchDesktopInstallerAndRelaunch(installerFile: File, isWindows: Boolean) {
    if (isWindows) {
        val msiPath = installerFile.absolutePath.replace("\"", "")
        val localAppData = System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
        val installedExe = File(localAppData, "CrypDrive\\CrypDrive.exe").absolutePath
        val scriptFile = File(installerFile.parentFile, "crypdrive-apply-update.cmd")
        val cmd = buildString {
            appendLine("@echo off")
            appendLine("timeout /t 2 /nobreak >nul")
            appendLine("msiexec /i \"$msiPath\" /passive /norestart")
            appendLine("if exist \"$installedExe\" start \"\" \"$installedExe\"")
            appendLine("del /f /q \"$msiPath\" >nul 2>&1")
            appendLine("del /f /q \"%~f0\" >nul 2>&1")
        }
        scriptFile.writeText(cmd, Charsets.UTF_8)
        ProcessBuilder("cmd.exe", "/c", "start", "\"\"", "/min", scriptFile.absolutePath)
            .directory(installerFile.parentFile)
            .start()
    } else {
        val debPath = installerFile.absolutePath
        val hasPkexec = runCatching {
            ProcessBuilder("which", "pkexec").start().waitFor() == 0
        }.getOrDefault(false)
        if (hasPkexec && debPath.endsWith(".deb", ignoreCase = true)) {
            val shFile = File(installerFile.parentFile, "crypdrive-apply-update.sh")
            val escapedDeb = debPath.replace("'", "'\"'\"'")
            val sh = buildString {
                appendLine("#!/usr/bin/env bash")
                appendLine("sleep 1")
                appendLine("if pkexec dpkg -i '$escapedDeb'; then")
                appendLine("  if command -v crypdrive >/dev/null 2>&1; then nohup crypdrive >/dev/null 2>&1 &")
                appendLine("  elif [ -x /opt/crypdrive/bin/CrypDrive ]; then nohup /opt/crypdrive/bin/CrypDrive >/dev/null 2>&1 & fi")
                appendLine("  rm -f '$escapedDeb'")
                appendLine("fi")
                appendLine("rm -f \"\$0\"")
            }
            shFile.writeText(sh, Charsets.UTF_8)
            shFile.setExecutable(true)
            ProcessBuilder("bash", shFile.absolutePath).start()
        } else {
            ProcessBuilder("xdg-open", debPath).start()
        }
    }
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
