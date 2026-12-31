package com.pdrive.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.session.FileTypeFilter
import com.pdrive.shared.session.StorageDashboardStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.nio.charset.StandardCharsets

private val TEXT_PREVIEW_EXTS = setOf(
    "txt", "md", "log", "csv", "tsv", "json", "xml", "yaml", "yml",
    "kt", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "sql",
    "sh", "bat", "ps1", "ini", "toml", "properties", "gradle", "gitignore"
)

fun isImagePreviewable(node: Nodes): Boolean {
    if (node.type != "file") return false
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
}

fun isTextPreviewable(node: Nodes): Boolean {
    if (node.type != "file") return false
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" || ext in TEXT_PREVIEW_EXTS
}

@Composable
fun DesktopFilePreviewDialog(
    node: Nodes,
    onLoadBytes: suspend (Nodes) -> ByteArray,
    onDownload: () -> Unit,
    onToggleStar: () -> Unit,
    onShowInfo: () -> Unit,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var loading by remember(node.id) { mutableStateOf(true) }
    var errorMsg by remember(node.id) { mutableStateOf<String?>(null) }
    var imageBitmap by remember(node.id) { mutableStateOf<ImageBitmap?>(null) }
    var textContent by remember(node.id) { mutableStateOf<String?>(null) }
    var copied by remember(node.id) { mutableStateOf(false) }

    LaunchedEffect(node.id) {
        loading = true
        errorMsg = null
        imageBitmap = null
        textContent = null
        runCatching {
            val bytes = withContext(Dispatchers.IO) { onLoadBytes(node) }
            if (isImagePreviewable(node)) {
                val decoded = org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
                imageBitmap = decoded
            } else if (isTextPreviewable(node)) {
                textContent = String(bytes, StandardCharsets.UTF_8)
            }
        }.onFailure { err ->
            errorMsg = err.message ?: "Unable to preview this file."
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = onToggleStar) {
                    Text(if (node.starred == 1L) "★ Starred" else "☆ Star")
                }
            }
        },
        text = {
            Box(
                modifier = Modifier.widthIn(min = 520.dp, max = 820.dp).heightIn(min = 240.dp, max = 520.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    loading -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator()
                        Text("Decrypting preview in memory…", style = MaterialTheme.typography.bodySmall)
                    }
                    errorMsg != null -> Text(errorMsg!!, color = MaterialTheme.colorScheme.error)
                    imageBitmap != null -> Image(
                        bitmap = imageBitmap!!,
                        contentDescription = node.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                    )
                    textContent != null -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = {
                                runCatching {
                                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(textContent!!), null)
                                    copied = true
                                }
                            }) { Text(if (copied) "Copied!" else "Copy text") }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Text(
                                text = textContent!!,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(12.dp)
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                    else -> Text("No inline preview available for this file type. Use Download to open locally.")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDownload) { Text("Download…") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onPrevious != null) {
                    TextButton(onClick = onPrevious) { Text("← Prev") }
                }
                if (onNext != null) {
                    TextButton(onClick = onNext) { Text("Next →") }
                }
                TextButton(onClick = onShowInfo) { Text("Info") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

@Composable
fun DesktopShortcutsDialog(onDismiss: () -> Unit) {
    val items = listOf(
        "Ctrl + U" to "Upload files",
        "Ctrl + Shift + U" to "Upload folder (keeps structure)",
        "Ctrl + Shift + N" to "Create new folder",
        "Ctrl + V" to "Paste & upload files from Explorer",
        "Ctrl + A" to "Select all visible items",
        "Ctrl + F" to "Focus search bar",
        "F2" to "Rename selected item",
        "Delete" to "Move selected item(s) to Trash",
        "F5" to "Sync from Telegram channel",
        "Ctrl + L" to "Lock CrypDrive now",
        "Esc" to "Clear selection / search",
        "Right-Click" to "Context menu on items or empty space"
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keyboard Shortcuts") },
        text = {
            Column(
                modifier = Modifier.widthIn(min = 380.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items.forEach { (key, desc) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(6.dp)) {
                            Text(key, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        Text(desc, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun DesktopStorageDashboardDialog(
    stats: StorageDashboardStats,
    formatBytes: (Long) -> String,
    onExportAll: () -> Unit,
    onEmptyTrash: () -> Unit,
    onDownloadNode: (Nodes) -> Unit,
    onTrashNode: (Nodes) -> Unit,
    onDismiss: () -> Unit
) {
    val total = stats.totalUsedBytes.coerceAtLeast(1L)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Storage Dashboard") },
        text = {
            Column(
                modifier = Modifier.widthIn(min = 440.dp, max = 560.dp).heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(formatBytes(stats.totalUsedBytes), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "${stats.fileCount} files • ${stats.folderCount} folders • Trash: ${formatBytes(stats.trashBytes)} (${stats.trashedCount} item(s))",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text("Breakdown by Category", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (stats.byCategoryBytes.isEmpty()) {
                    Text("No active files uploaded yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    stats.byCategoryBytes.entries.sortedByDescending { it.value }.forEach { (cat, bytes) ->
                        val frac = (bytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(cat.label, style = MaterialTheme.typography.bodySmall)
                                Text(formatBytes(bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }

                if (stats.largestFiles.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Largest Files", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    stats.largestFiles.forEach { file ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(formatBytes(file.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { onDownloadNode(file) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("DL") }
                            TextButton(onClick = { onTrashNode(file) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text("Trash", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onDismiss(); onExportAll() }) {
                        Text("Export All Files…")
                    }
                    if (stats.trashedCount > 0) {
                        OutlinedButton(onClick = { onDismiss(); onEmptyTrash() }) {
                            Text("Empty Trash", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        }
    )
}
