package com.pdrive.shared.media

import com.pdrive.shared.crypto.CryptoPrimitives
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Windows localhost-only loopback range-based streaming server with per-session
 * cryptographic bearer tokens (Blueprint Phase 6 & Phase 7 Security Review).
 *
 * Security invariants:
 * - Strictly bound to loopback address on an ephemeral port (never wildcard 0.0.0.0).
 * - Rejects any non-loopback client address.
 * - Requires a 256-bit random session token compared in constant time (`MessageDigest.isEqual`).
 * - Supports HTTP `206 Partial Content` and `Accept-Ranges: bytes` for video seeking.
 * - Zero plaintext files written to disk; shuts down cleanly on vault lock.
 */
class LocalLoopbackMediaServer(
    private val streamSource: EncryptedMediaStreamSource
) : Closeable {

    companion object {
        private val LOOPBACK_ADDR: InetAddress = InetAddress.getLoopbackAddress()
    }

    private val tokens = ConcurrentHashMap<String, String>() // token -> nodeId
    private val executor = Executors.newCachedThreadPool()
    private val server: HttpServer = HttpServer.create(
        InetSocketAddress(LOOPBACK_ADDR, 0),
        16
    ).apply {
        createContext("/stream") { exchange -> handleStreamRequest(exchange) }
        executor = this@LocalLoopbackMediaServer.executor
    }

    val port: Int
        get() = server.address.port

    fun start() {
        server.start()
    }

    /**
     * Issues a fresh 256-bit random token URI strictly scoped to [nodeId] on loopback.
     */
    fun createStreamUri(nodeId: String): URI {
        val tokenBytes = CryptoPrimitives.randomBytes(32)
        val token = tokenBytes.joinToString("") { "%02x".format(it) }
        tokens[token] = nodeId
        return URI("http", null, LOOPBACK_ADDR.hostAddress, port, "/stream/$token", null, null)
    }

    fun revokeAllTokens() {
        tokens.clear()
    }

    override fun close() {
        revokeAllTokens()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handleStreamRequest(exchange: HttpExchange) {
        try {
            if (!exchange.remoteAddress.address.isLoopbackAddress) {
                sendStatus(exchange, 403, "Forbidden")
                return
            }

            val method = exchange.requestMethod.uppercase()
            if (method != "GET" && method != "HEAD") {
                sendStatus(exchange, 405, "Method Not Allowed")
                return
            }

            val pathParts = exchange.requestURI.path.trim('/').split('/')
            if (pathParts.size != 2 || pathParts[0] != "stream") {
                sendStatus(exchange, 404, "Not Found")
                return
            }

            val providedToken = pathParts[1]
            val nodeId = resolveNodeIdConstantTime(providedToken)
            if (nodeId == null) {
                sendStatus(exchange, 403, "Invalid stream token")
                return
            }

            val meta = streamSource.inspectMedia(nodeId)
            val totalSize = meta.totalPlaintextBytes
            val rangeHeader = exchange.requestHeaders.getFirst("Range")

            exchange.responseHeaders.set("Content-Type", meta.mimeType)
            exchange.responseHeaders.set("Accept-Ranges", "bytes")
            exchange.responseHeaders.set("Cache-Control", "no-store")

            if (totalSize == 0L) {
                exchange.sendResponseHeaders(200, -1)
                return
            }

            val (start, end, isPartial) = if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val parsed = parseByteRange(rangeHeader, totalSize)
                if (parsed == null) {
                    exchange.responseHeaders.set("Content-Range", "bytes */$totalSize")
                    sendStatus(exchange, 416, "Range Not Satisfiable")
                    return
                }
                Triple(parsed.first, parsed.second, true)
            } else {
                Triple(0L, totalSize - 1L, false)
            }

            val contentLength = end - start + 1L
            if (isPartial) {
                exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$totalSize")
            }

            if (method == "HEAD") {
                exchange.responseHeaders.set("Content-Length", contentLength.toString())
                exchange.sendResponseHeaders(if (isPartial) 206 else 200, -1)
                return
            }

            // Stream in bounded 4 MB slices so multi-GB movies (e.g. 3.5 GB MKV) never OOM!
            val sliceBytes = 4L * 1024L * 1024L
            exchange.sendResponseHeaders(if (isPartial) 206 else 200, contentLength)
            exchange.responseBody.use { out ->
                var cursor = start
                while (cursor <= end) {
                    val chunkEnd = minOf(end, cursor + sliceBytes - 1L)
                    val bytes = runBlocking { streamSource.readRange(nodeId, cursor, chunkEnd) }
                    if (bytes.isEmpty()) break
                    out.write(bytes)
                    cursor += bytes.size
                }
                out.flush()
            }
        } catch (_: java.io.IOException) {
            // Normal when media player closes connection during seeking or pause
        } catch (_: Exception) {
            runCatching { sendStatus(exchange, 500, "Stream error") }
        } finally {
            exchange.close()
        }
    }

    private fun resolveNodeIdConstantTime(candidate: String): String? {
        val candidateBytes = candidate.toByteArray(StandardCharsets.UTF_8)
        var matchedNodeId: String? = null
        for ((validToken, nodeId) in tokens) {
            val validBytes = validToken.toByteArray(StandardCharsets.UTF_8)
            if (MessageDigest.isEqual(candidateBytes, validBytes)) {
                matchedNodeId = nodeId
            }
        }
        return matchedNodeId
    }

    private fun parseByteRange(header: String, totalSize: Long): Pair<Long, Long>? {
        val spec = header.removePrefix("bytes=").substringBefore(",").trim()
        val parts = spec.split("-", limit = 2)
        if (parts.size != 2) return null

        val startStr = parts[0].trim()
        val endStr = parts[1].trim()

        return if (startStr.isEmpty()) {
            val suffixLen = endStr.toLongOrNull() ?: return null
            if (suffixLen <= 0L) return null
            val start = maxOf(0L, totalSize - suffixLen)
            start to (totalSize - 1L)
        } else {
            val start = startStr.toLongOrNull() ?: return null
            val end = if (endStr.isEmpty()) totalSize - 1L else (endStr.toLongOrNull() ?: return null)
            if (start < 0L || start >= totalSize || end < start) return null
            start to minOf(end, totalSize - 1L)
        }
    }

    private fun sendStatus(exchange: HttpExchange, code: Int, message: String) {
        val body = message.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(code, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }
}
