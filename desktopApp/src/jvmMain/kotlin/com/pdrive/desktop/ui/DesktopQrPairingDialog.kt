package com.pdrive.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.toComposeImageBitmap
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
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage

/**
 * Generates a short-lived QR code on Desktop (Windows or Linux) to link ANY other device
 * (Android phone, Windows PC, or Linux laptop):
 * - Default mode: Safe Setup QR (api_id, api_hash, channelChatId, channelTitle; 120s TTL; NO key or password).
 * - Optional toggle: Same-Wi-Fi 6-digit-confirmed VaultMasterKey transfer over ephemeral encrypted TCP
 *   (requires matching 6-digit SAS code and clicking "Approve" explicitly on this host device).
 */
@Composable
fun LinkMobileDeviceDialog(
    credentials: TelegramApiCredentials,
    channelChatId: Long,
    channelTitle: String,
    vaultHeaderJson: String,
    masterKeyProvider: () -> VaultMasterKey?,
    onDismiss: () -> Unit
) {
    val lanHosts = remember { DevicePairingProtocol.detectLocalLanIpv4Addresses() }
    var selectedHost by remember(lanHosts) { mutableStateOf(lanHosts.firstOrNull().orEmpty()) }
    var includeLanKeyTransfer by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    var activeServer by remember { mutableStateOf<LanPairingServer?>(null) }
    var encodedQr by remember { mutableStateOf("") }
    var expiresAtMillis by remember { mutableLongStateOf(0L) }
    var remainingSeconds by remember { mutableIntStateOf(120) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }

    // Rebuild QR payload & ephemeral LAN server whenever mode, host, or Refresh changes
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
        copiedNotice = false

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
        if (encodedQr.isBlank()) null else runCatching { renderQrBitmap(encodedQr, 300) }.getOrNull()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link Another Device (QR)") },
        text = {
            Column(
                modifier = Modifier.widthIn(min = 360.dp, max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Scan this QR on your phone, or copy the Setup Code to paste into another PC (Windows / Linux). Never share it with others.",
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
                            "Same-Wi-Fi unlock unavailable (no LAN IPv4 detected)"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (includeLanKeyTransfer && lanHosts.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                    text = "Approve ONLY if the other device displays the exact same 6 digits.",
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
                        Text("Approved! Sending encrypted vault key to the other device…", color = MaterialTheme.colorScheme.primary)
                    }
                    LanPairingState.Completed -> {
                        Text("Device paired securely! All pairing secrets have been wiped.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    LanPairingState.Rejected -> {
                        Text("Pairing rejected and session closed.", color = MaterialTheme.colorScheme.error)
                    }
                    LanPairingState.Expired -> {
                        Text("Pairing session expired. Click 'Regenerate QR' for a new one.", color = MaterialTheme.colorScheme.error)
                    }
                    LanPairingState.WaitingForScan -> {
                        if (remainingSeconds == 0) {
                            Text("QR expired. Click 'Regenerate QR' to create a fresh code.", color = MaterialTheme.colorScheme.error)
                        } else if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .background(Color.White, RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap,
                                    contentDescription = "Mobile pairing QR code",
                                    modifier = Modifier.size(260.dp)
                                )
                            }
                            Text(
                                text = if (includeLanKeyTransfer) {
                                    "Expires in ${remainingSeconds}s • Wi-Fi: $selectedHost"
                                } else {
                                    "Expires in ${remainingSeconds}s • Safe setup mode (password asked on other device)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { refreshNonce++ }) {
                        Text("Regenerate QR")
                    }
                    if (remainingSeconds > 0 && serverState !is LanPairingState.Completed) {
                        OutlinedButton(onClick = {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(encodedQr), null)
                                copiedNotice = true
                            }
                        }) {
                            Text(if (copiedNotice) "Copied!" else "Copy Setup Code")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

private fun renderQrBitmap(content: String, sizePx: Int): ImageBitmap {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 1
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val img = BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) {
            img.setRGB(x, y, if (matrix.get(x, y)) 0x000000 else 0xFFFFFF)
        }
    }
    return img.toComposeImageBitmap()
}
