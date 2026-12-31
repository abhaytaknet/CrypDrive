package com.pdrive.shared.pairing

import com.pdrive.shared.crypto.zeroize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

@Serializable
private data class ClientPairingWireRequest(
    val action: String,
    val sessionId: String,
    val clientPubKeyB64: String,
    val proofB64: String
)

class ActiveLanPairingSession(
    val descriptor: LanPairingDescriptor,
    val clientPubKeyB64: String,
    val sasCode: String,
    private val pairingSecret: ByteArray,
    private val pairKey: ByteArray
) : Closeable {
    internal fun secret(): ByteArray = pairingSecret
    internal fun key(): ByteArray = pairKey

    override fun close() {
        pairingSecret.zeroize()
        pairKey.zeroize()
    }
}

/**
 * TCP framed client for same-Wi-Fi 6-digit-confirmed pairing.
 * Works cleanly on Android with `usesCleartextTraffic=false` and on JVM tests.
 */
object LanPairingClient {

    private const val MAX_FRAME_BYTES: Int = 64 * 1024
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun requestPairing(lan: LanPairingDescriptor): ActiveLanPairingSession = withContext(Dispatchers.IO) {
        val secret = DevicePairingProtocol.decodeUrlBase64(lan.secretB64)
        val clientKp = DevicePairingProtocol.generateEphemeralEcKeyPair()
        val clientPubB64 = DevicePairingProtocol.encodePublicKey(clientKp)
        val shared = DevicePairingProtocol.computeEcdhSharedSecret(clientKp.private, lan.pcPubKeyB64)
        val pairKey = try {
            DevicePairingProtocol.derivePairKey(shared, secret, lan.sessionId)
        } finally {
            shared.zeroize()
        }
        val sasCode = DevicePairingProtocol.deriveSasCode(pairKey, lan.sessionId)
        val proof = DevicePairingProtocol.computeProof(secret, "req", lan.sessionId, clientPubB64)
        val req = ClientPairingWireRequest(
            action = "request",
            sessionId = lan.sessionId,
            clientPubKeyB64 = clientPubB64,
            proofB64 = proof
        )

        val resp = try {
            sendFrame(lan.host, lan.port, req)
        } catch (e: Exception) {
            secret.zeroize()
            pairKey.zeroize()
            throw PairingException(
                "Could not reach the host device on Wi-Fi (${lan.host}:${lan.port}). Make sure both devices are on the same Wi-Fi and no firewall blocks local connections.",
                e
            )
        }
        if (resp.status != "waiting_approval") {
            secret.zeroize()
            pairKey.zeroize()
            throw PairingException("Pairing request rejected by host device (${resp.status}).")
        }

        ActiveLanPairingSession(
            descriptor = lan,
            clientPubKeyB64 = clientPubB64,
            sasCode = sasCode,
            pairingSecret = secret,
            pairKey = pairKey
        )
    }

    suspend fun waitForApproval(
        session: ActiveLanPairingSession,
        timeoutMillis: Long = 120_000L,
        pollIntervalMillis: Long = 1_200L
    ): PairedVaultSecretPayload = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        try {
            while (System.currentTimeMillis() <= deadline) {
                val proof = DevicePairingProtocol.computeProof(
                    pairingSecret = session.secret(),
                    purpose = "status",
                    sessionId = session.descriptor.sessionId,
                    clientPubKeyB64 = session.clientPubKeyB64
                )
                val req = ClientPairingWireRequest(
                    action = "status",
                    sessionId = session.descriptor.sessionId,
                    clientPubKeyB64 = session.clientPubKeyB64,
                    proofB64 = proof
                )
                val parsed = sendFrame(session.descriptor.host, session.descriptor.port, req)
                when (parsed.status) {
                    "waiting_approval" -> delay(pollIntervalMillis)
                    "approved" -> {
                        val nonce = parsed.nonceB64 ?: throw PairingException("Missing nonce in approved pairing response")
                        val ct = parsed.ciphertextB64 ?: throw PairingException("Missing ciphertext in approved pairing response")
                        return@withContext DevicePairingProtocol.decryptVaultTransfer(
                            pairKey = session.key(),
                            sessionId = session.descriptor.sessionId,
                            nonceB64 = nonce,
                            ciphertextB64 = ct
                        )
                    }
                    "rejected" -> throw PairingException("Pairing was rejected on the host device.")
                    "expired" -> throw PairingException("Pairing session expired on the host device.")
                    else -> throw PairingException("Pairing error (${parsed.status}).")
                }
            }
            throw PairingException("Timed out waiting for approval on the host device.")
        } finally {
            session.close()
        }
    }

    private fun sendFrame(host: String, port: Int, req: ClientPairingWireRequest): PairingStatusResponseBody {
        val payload = json.encodeToString(req).toByteArray(StandardCharsets.UTF_8)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 5_000)
            socket.soTimeout = 5_000
            val out = DataOutputStream(socket.getOutputStream())
            out.writeInt(payload.size)
            out.write(payload)
            out.flush()

            val input = DataInputStream(socket.getInputStream())
            val len = input.readInt()
            if (len <= 0 || len > MAX_FRAME_BYTES) {
                throw PairingException("Invalid response frame length: $len")
            }
            val buf = ByteArray(len)
            input.readFully(buf)
            return json.decodeFromString(String(buf, StandardCharsets.UTF_8))
        }
    }
}
