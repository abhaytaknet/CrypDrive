package com.pdrive.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.widget.Toast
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.pairing.DevicePairingProtocol
import com.pdrive.shared.pairing.DevicePairingQrPayload
import com.pdrive.shared.pairing.LanPairingServer
import com.pdrive.shared.pairing.LanPairingState
import kotlinx.coroutines.delay

/**
 * Generates a short-lived pairing QR code on Android so the user can link ANY other device
 * (Windows PC, Linux laptop, or another Android phone) cleanly — zero manual API typing!
 *
 * Security invariants:
 * - 120s TTL, short-lived ephemeral session.
 * - Optional same-Wi-Fi encrypted key transfer uses ECDH P-256 + 6-digit SAS code + explicit Approve button.
 */
@Composable
fun AndroidLinkDeviceDialog(
    credentials: TelegramApiCredentials,
    channelChatId: Long,
    channelTitle: String,
    vaultHeaderJson: String,
    masterKeyProvider: () -> VaultMasterKey?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lanHosts = remember { DevicePairingProtocol.detectLocalLanIpv4Addresses() }
    var selectedHost by remember(lanHosts) { mutableStateOf(lanHosts.firstOrNull().orEmpty()) }
    var includeLanKeyTransfer by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    var activeServer by remember { mutableStateOf<LanPairingServer?>(null) }
    var encodedQr by remember { mutableStateOf("") }
    var expiresAtMillis by remember { mutableLongStateOf(0L) }
    var remainingSeconds by remember { mutableIntStateOf(120) }
    var statusError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(includeLanKeyTransfer, selectedHost, refreshNonce) {
        val createdServer = if (includeLanKeyTransfer && selectedHost.isNotBlank()) {
            runCatching {
                LanPairingServer(
                    bindHost = selectedHost,
                    vaultHeaderJson = vaultHeaderJson,
                    masterKeyProvider = masterKeyProvider,
                    ttlMillis = DevicePairingQrPayload.DEFAULT_TTL_MILLIS
                ).also { it.start() }
            }.onFailure { err ->
                statusError = "Could not start Wi-Fi pairing listener: ${err.message}"
            }.getOrNull()
        } else {
            null
        }

        activeServer = createdServer
        val expires = createdServer?.expiresAtMillis ?: (System.currentTimeMillis() + DevicePairingQrPayload.DEFAULT_TTL_MILLIS)
        expiresAtMillis = expires
        if (createdServer != null || !includeLanKeyTransfer) {
            statusError = null
        }

        val payload = DevicePairingQrPayload(
            apiId = credentials.apiId,
            apiHash = credentials.apiHash,
            channelChatId = channelChatId,
            channelTitle = channelTitle,
            expiresAtMillis = expires,
            lan = createdServer?.descriptor()
        )
        encodedQr = DevicePairingProtocol.encodeQrPayload(payload)

        onDispose {
            createdServer?.close()
            if (activeServer === createdServer) activeServer = null
        }
    }

    val serverState by (activeServer?.state?.collectAsState() ?: remember { mutableStateOf(LanPairingState.WaitingForScan) })

    LaunchedEffect(expiresAtMillis) {
        while (true) {
            val left = ((expiresAtMillis - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            remainingSeconds = left
            if (left == 0) break
            delay(500L)
        }
    }

    val qrBitmap = remember(encodedQr) {
        if (encodedQr.isBlank()) null else runCatching { renderAndroidQrBitmap(encodedQr, 560) }.getOrNull()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link Another Device (QR)", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Scan this QR on your other phone, or copy the Setup Code to paste into CrypDrive on Windows / Linux. Never share it publicly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = includeLanKeyTransfer,
                        onCheckedChange = { includeLanKeyTransfer = it },
                        enabled = lanHosts.isNotEmpty()
                    )
                    Text(
                        text = if (lanHosts.isNotEmpty()) {
                            "Also allow one-tap unlock over same Wi-Fi (6-digit code + Approve)"
                        } else {
                            "Same-Wi-Fi unlock unavailable (connect to Wi-Fi first)"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (includeLanKeyTransfer && lanHosts.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("IP:", style = MaterialTheme.typography.labelSmall)
                        lanHosts.forEach { ip ->
                            FilterChip(
                                selected = selectedHost == ip,
                                onClick = { selectedHost = ip },
                                label = { Text(ip, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                if (!statusError.isNullOrBlank()) {
                    Text(statusError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                when (val s = serverState) {
                    is LanPairingState.AwaitingApproval -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Confirm 6-Digit Pairing Code", fontWeight = FontWeight.Bold)
                                Text(
                                    text = s.sasCode.chunked(3).joinToString(" "),
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Tap Approve ONLY if your other device shows the exact same 6 digits.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = { activeServer?.approve() }) { Text("Approve") }
                                    OutlinedButton(onClick = { activeServer?.reject() }) { Text("Reject") }
                                }
                            }
                        }
                    }
                    LanPairingState.ApprovedWaitingPickup -> {
                        Text("Approved! Sending encrypted vault key…", color = MaterialTheme.colorScheme.primary)
                    }
                    LanPairingState.Completed -> {
                        Text("Device paired securely! Ephemeral secrets wiped.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    LanPairingState.Rejected -> {
                        Text("Pairing rejected and closed.", color = MaterialTheme.colorScheme.error)
                    }
                    LanPairingState.Expired -> {
                        Text("Pairing session expired. Tap 'Regenerate' for a fresh QR.", color = MaterialTheme.colorScheme.error)
                    }
                    LanPairingState.WaitingForScan -> {
                        if (remainingSeconds == 0) {
                            Text("QR expired. Tap 'Regenerate' for a fresh code.", color = MaterialTheme.colorScheme.error)
                        } else if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .background(Color.White, RoundedCornerShape(12.dp))
                                    .padding(10.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap,
                                    contentDescription = "Device pairing QR code",
                                    modifier = Modifier.size(220.dp)
                                )
                            }
                            Text(
                                text = if (includeLanKeyTransfer) {
                                    "Expires in ${remainingSeconds}s • Wi-Fi: $selectedHost"
                                } else {
                                    "Expires in ${remainingSeconds}s • Safe setup mode"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { refreshNonce++ },
                        modifier = Modifier.weight(1f)
                    ) { Text("Regenerate") }
                    if (remainingSeconds > 0 && serverState !is LanPairingState.Completed) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("CrypDrive Setup Code", encodedQr))
                                Toast.makeText(context, "Setup Code copied!", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Copy Code") }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

private fun renderAndroidQrBitmap(content: String, sizePx: Int): ImageBitmap {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 1
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val bmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) {
            bmp.setPixel(x, y, if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    return bmp.asImageBitmap()
}
