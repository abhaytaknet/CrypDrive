package com.pdrive.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.pdrive.android.R
import com.pdrive.shared.update.AvailableUpdate
import com.pdrive.shared.update.GitHubUpdateConfig
import com.pdrive.shared.update.GitHubUpdateManager
import com.pdrive.shared.update.UpdateDownloadProgress
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen mandatory update gate for Android.
 * Back button is blocked and there is no skip/dismiss option — users must update
 * to the latest GitHub Release APK before entering CrypDrive.
 */
@Composable
fun AndroidMandatoryUpdateScreen(
    update: AvailableUpdate
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<UpdateDownloadProgress?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var statusText by remember { mutableStateOf("A newer version of CrypDrive is required to continue.") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var needsInstallPermission by remember { mutableStateOf(false) }

    // Prevent bypassing mandatory update with the system Back button
    BackHandler(enabled = true) { }

    fun launchApkInstall(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            needsInstallPermission = true
            statusText = "Allow 'Install unknown apps' for CrypDrive, then return and tap Install Update."
            runCatching {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
            }
            return
        }
        needsInstallPermission = false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        statusText = "Tap 'Update' in the Android installer prompt to finish."
    }

    fun startUpdateFlow() {
        val existing = downloadedApk
        if (existing != null && existing.isFile && existing.length() > 0L) {
            runCatching { launchApkInstall(existing) }
                .onFailure { errorText = it.message ?: "Could not open installer." }
            return
        }
        if (downloading) return
        downloading = true
        errorText = null
        statusText = "Downloading ${update.assetName}..."
        scope.launch {
            runCatching {
                val updatesDir = File(context.cacheDir, "updates").also { it.mkdirs() }
                val safeName = update.assetName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dest = File(updatesDir, safeName)
                val apk = GitHubUpdateManager.downloadUpdate(update, dest) { p ->
                    progress = p
                }
                downloadedApk = apk
                downloading = false
                statusText = if (update.sha256Hex != null) "Verified SHA-256! Opening installer..." else "Opening installer..."
                launchApkInstall(apk)
            }.onFailure { err ->
                downloading = false
                errorText = err.message ?: "Download failed. Please retry."
                statusText = "Could not complete update."
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.crypdrive_logo),
                        contentDescription = "CrypDrive logo",
                        modifier = Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))
                    )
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
                                if (update.sizeBytes > 0L) "  •  ${formatAndroidUpdateBytes(update.sizeBytes)}" else "",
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
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp, max = 180.dp)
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
                                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                            )
                            if (prog != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        "${(frac * 100f).toInt()}% • ${formatAndroidUpdateBytes(prog.downloadedBytes)} / ${formatAndroidUpdateBytes(prog.totalBytes)}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Text(
                                        "${formatAndroidUpdateBytes(prog.speedBytesPerSec)}/s",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    if (!errorText.isNullOrBlank()) {
                        Text(errorText!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    Button(
                        enabled = !downloading,
                        onClick = { startUpdateFlow() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = when {
                                downloading -> "Downloading Update…"
                                needsInstallPermission || downloadedApk != null -> "Install Update"
                                errorText != null -> "Retry Update Now"
                                else -> "Update Now"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (errorText != null) {
                        TextButton(onClick = { openExternal(context, update.htmlUrl) }) {
                            Text("Download manually from GitHub Releases")
                        }
                    }

                    Text(
                        text = "This update cannot be skipped. Your encrypted files in Telegram stay completely safe.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun openExternal(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun formatAndroidUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
