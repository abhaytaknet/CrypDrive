package com.pdrive.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.android.R
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.session.DownloadTransferItem

@Composable
internal fun TransferListPane(
    transfers: List<Transfers>,
    downloads: List<DownloadTransferItem>,
    uploadSpeedBytesPerSec: Long,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetry: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onCancel: (String) -> Unit,
    onClearCompleted: () -> Unit
) {
    if (transfers.isEmpty() && downloads.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.SwapVert, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                Text(stringResource(R.string.empty_transfers), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    val hasActive = transfers.any { it.state == "uploading" || it.state == "queued" || it.state == "waiting" }
    val hasPaused = transfers.any { it.state == "paused" }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasActive) OutlinedButton(onClick = onPauseAll) { Text("Pause All") }
            if (hasPaused) OutlinedButton(onClick = onResumeAll) { Text("Resume All") }
            if (transfers.any { it.state == "failed" }) OutlinedButton(onClick = onRetryAllFailed) { Text("Retry Failed") }
            if (transfers.any { it.state == "done" } || downloads.any { it.state != "downloading" }) {
                TextButton(onClick = onClearCompleted) { Text("Clear Done") }
            }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (downloads.isNotEmpty()) {
                item { Text("Downloads (${downloads.size})", fontWeight = FontWeight.Bold) }
                items(downloads, key = { "dl_${it.id}" }) { d ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${d.state} • ${formatBytes(d.doneBytes)} / ${formatBytes(d.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val prog = if (d.totalBytes > 0L) (d.doneBytes.toFloat() / d.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth())
                            if (!d.error.isNullOrBlank()) Text(d.error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            if (transfers.isNotEmpty()) {
                item { Text("Uploads (${transfers.size})", fontWeight = FontWeight.Bold) }
                items(transfers, key = { "ul_${it.id}" }) { t ->
                    val etaText = if (t.state == "uploading" && uploadSpeedBytesPerSec > 0L && t.total_bytes > t.done_bytes) {
                        val secs = ((t.total_bytes - t.done_bytes) / uploadSpeedBytesPerSec).coerceAtLeast(1L)
                        " • ETA ${formatEta(secs)}"
                    } else ""
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(t.target_name ?: t.source, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${t.state} • ${formatBytes(t.done_bytes)} / ${formatBytes(t.total_bytes)}$etaText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val progress = if (t.total_bytes > 0L) (t.done_bytes.toFloat() / t.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            val errorText = t.error
                            if (!errorText.isNullOrBlank()) {
                                Text(errorText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (t.state != "done") {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (t.state == "uploading" || t.state == "queued" || t.state == "waiting") {
                                        OutlinedButton(onClick = { onPause(t.id) }) { Text("Pause") }
                                    }
                                    if (t.state == "paused") {
                                        Button(onClick = { onResume(t.id) }) { Text("Resume") }
                                    }
                                    if (t.state == "failed" || t.state == "waiting") {
                                        OutlinedButton(onClick = { onRetry(t.id) }) { Text("Retry") }
                                    }
                                    TextButton(onClick = { onCancel(t.id) }) {
                                        Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatEta(seconds: Long): String = when {
    seconds < 60L -> "${seconds}s"
    seconds < 3600L -> "${seconds / 60L}m ${seconds % 60L}s"
    else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m"
}
