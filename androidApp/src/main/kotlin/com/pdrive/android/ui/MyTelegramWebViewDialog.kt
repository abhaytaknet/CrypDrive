package com.pdrive.android.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pdrive.shared.config.TelegramApiClipboardParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

/**
 * Visible, sandboxed in-app browser helper for `https://my.telegram.org/apps`.
 *
 * Security & policy guarantees:
 * - Never automates login, clicks, submissions, or bypasses CAPTCHAs/anti-bot checks.
 * - Restricts navigation strictly to HTTPS `telegram.org` domains.
 * - Disables file access, content access, and mixed content.
 * - Reads `document.body.innerText` strictly on explicit user tap ("Capture API Keys").
 * - Clears cookies, cache, form data, and history immediately when closed.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MyTelegramWebViewDialog(
    onCredentialsCaptured: (apiId: Int, apiHash: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var statusMessage by remember {
        mutableStateOf("Log in with your own Telegram account, open 'API development tools', then tap 'Capture API Keys'.")
    }
    var pageUrl by remember { mutableStateOf("https://my.telegram.org/apps") }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.apply {
                    stopLoading()
                    clearHistory()
                    clearFormData()
                    clearCache(true)
                    destroy()
                }
            }
            webViewRef = null
            runCatching {
                CookieManager.getInstance().apply {
                    removeAllCookies(null)
                    flush()
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Get Your Telegram API Keys", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = pageUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(380.dp),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.setSupportMultipleWindows(false)
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val uri = request?.url ?: return true
                                    val scheme = uri.scheme?.lowercase().orEmpty()
                                    val host = uri.host?.lowercase().orEmpty()
                                    val allowed = scheme == "https" && (host == "telegram.org" || host.endsWith(".telegram.org"))
                                    if (allowed) {
                                        pageUrl = uri.toString()
                                        return false
                                    }
                                    statusMessage = "External link blocked for security. Stay on my.telegram.org."
                                    return true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) pageUrl = url
                                }
                            }
                            loadUrl("https://my.telegram.org/apps")
                            webViewRef = this
                        }
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { webViewRef?.reload() }
                    ) { Text("Reload") }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps"))
                                )
                            }
                        }
                    ) { Text("Open Browser") }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val wv = webViewRef ?: return@Button
                    wv.evaluateJavascript("document.body ? document.body.innerText : ''") { rawResult ->
                        val text = rawResult?.let { raw ->
                            runCatching {
                                val el = Json.parseToJsonElement(raw)
                                el.jsonPrimitive.content
                            }.getOrNull()
                        }.orEmpty()
                        val parsed = TelegramApiClipboardParser.parse(text)
                        val capId = parsed.apiId
                        val capHash = parsed.apiHash
                        if (capId != null && capId > 0 && !capHash.isNullOrBlank()) {
                            onCredentialsCaptured(capId, capHash)
                        } else {
                            statusMessage = "API keys not visible yet. Log in and open 'API development tools', then tap 'Capture API Keys' again."
                        }
                    }
                }
            ) { Text("Capture API Keys") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
