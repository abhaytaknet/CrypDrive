package com.pdrive.shared.pairing

import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class PairingWireRequest(
    val action: String, // "request" or "status"
    val sessionId: String,
    val clientPubKeyB64: String,
    val proofB64: String
)

sealed interface LanPairingState {
    data object WaitingForScan : LanPairingState
    data class AwaitingApproval(val sasCode: String) : LanPairingState
    data object ApprovedWaitingPickup : LanPairingState
    data object Completed : LanPairingState
    data object Rejected : LanPairingState
    data object Expired : LanPairingState
}

/**
 * Short-lived, single-use LAN pairing TCP server (length-prefixed JSON frames) for transferring
 * VaultMasterKey directly from an unlocked host device (Windows, Linux, or Android) to another
 * device on the same Wi-Fi network.
 *
 * Uses raw TCP rather than plaintext HTTP so Android's `usesCleartextTraffic=false` stays strict.
 * Every byte of the vault secret payload is end-to-end encrypted via ECDH P-256 + 256-bit QR secret
 * + HKDF-SHA256 + AES-256-GCM, gated by a matching 6-digit SAS code and manual "Approve" on host.
 */
class LanPairingServer(
    private val bindHost: String,
    private val vaultHeaderJson: String,
    private val masterKeyProvider: () -> VaultMasterKey?,
    private val ttlMillis: Long = DevicePairingQrPayload.DEFAULT_TTL_MILLIS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) : Closeable {

    companion object {
        const val MAX_FRAME_BYTES: Int = 64 * 1024 // 64 KiB cap against memory exhaustion
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val sessionId = DevicePairingProtocol.generateSessionId()
    private val pairingSecret = DevicePairingProtocol.generatePairingSecret()
    private val ecKeyPair: KeyPair = DevicePairingProtocol.generateEphemeralEcKeyPair()
    private val closed = AtomicBoolean(false)
    private val acceptExecutor = Executors.newSingleThreadExecutor()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    val expiresAtMillis: Long = nowProvider() + ttlMillis

    private val _state = MutableStateFlow<LanPairingState>(LanPairingState.WaitingForScan)
    val state: StateFlow<LanPairingState> = _state.asStateFlow()

    @Volatile private var claimedClientPubKeyB64: String? = null
    @Volatile private var pairKey: ByteArray? = null
    @Volatile private var encryptedApproval: Pair<String, String>? = null

    private val serverSocket: ServerSocket = ServerSocket(0, 8, InetAddress.getByName(bindHost))

    val port: Int
        get() = serverSocket.localPort

    fun descriptor(): LanPairingDescriptor = LanPairingDescriptor(
        host = bindHost,
        port = port,
        sessionId = sessionId,
        secretB64 = DevicePairingProtocol.encodeUrlBase64(pairingSecret),
        pcPubKeyB64 = DevicePairingProtocol.encodePublicKey(ecKeyPair)
    )

    fun start() {
        scheduler.schedule({
            if (!closed.get() && _state.value !is LanPairingState.Completed && _state.value !is LanPairingState.Rejected) {
                _state.value = LanPairingState.Expired
                close()
            }
        }, ttlMillis, TimeUnit.MILLISECONDS)

        acceptExecutor.submit {
            while (!closed.get()) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    continue
                }
                handleClient(socket)
            }
        }
    }

    @Synchronized
    fun approve(): Boolean {
        if (closed.get() || isExpired()) {
            _state.value = LanPairingState.Expired
            return false
        }
        val activePairKey = pairKey ?: return false
        val masterKey = masterKeyProvider() ?: return false
        val rawMaster = try {
            masterKey.copyBytes()
        } finally {
            masterKey.close()
        }
        return try {
            val secretPayload = PairedVaultSecretPayload(
                vaultHeaderJson = vaultHeaderJson,
                masterKeyBase64 = Base64.getEncoder().encodeToString(rawMaster)
            )
            encryptedApproval = DevicePairingProtocol.encryptVaultTransfer(activePairKey, sessionId, secretPayload)
            _state.value = LanPairingState.ApprovedWaitingPickup
            true
        } finally {
            rawMaster.zeroize()
        }
    }

    @Synchronized
    fun reject() {
        _state.value = LanPairingState.Rejected
        encryptedApproval = null
        pairKey?.zeroize()
        pairKey = null
        scheduleStop()
    }

    private fun isExpired(): Boolean = nowProvider() > expiresAtMillis

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 5_000
                val addr = sock.inetAddress
                if (addr == null || (!addr.isLoopbackAddress && !addr.isSiteLocalAddress)) {
                    writeFrame(sock, PairingStatusResponseBody(status = "forbidden"))
                    return
                }
                if (isExpired() || closed.get()) {
                    _state.value = LanPairingState.Expired
                    writeFrame(sock, PairingStatusResponseBody(status = "expired"))
                    scheduleStop()
                    return
                }

                val reqText = readFrame(sock) ?: return
                val req = json.decodeFromString<PairingWireRequest>(reqText)
                if (req.sessionId != sessionId) {
                    writeFrame(sock, PairingStatusResponseBody(status = "forbidden"))
                    return
                }

                when (req.action) {
                    "request" -> handlePairingRequest(sock, req)
                    "status" -> handleStatusRequest(sock, req)
                    else -> writeFrame(sock, PairingStatusResponseBody(status = "forbidden"))
                }
            }
        }
    }

    private fun handlePairingRequest(sock: Socket, req: PairingWireRequest) {
        val validProof = DevicePairingProtocol.verifyProofConstantTime(
            pairingSecret = pairingSecret,
            purpose = "req",
            sessionId = req.sessionId,
            clientPubKeyB64 = req.clientPubKeyB64,
            providedProofB64 = req.proofB64
        )
        if (!validProof) {
            writeFrame(sock, PairingStatusResponseBody(status = "forbidden"))
            return
        }

        val accepted = synchronized(this) {
            if (claimedClientPubKeyB64 != null) {
                false
            } else {
                val shared = DevicePairingProtocol.computeEcdhSharedSecret(ecKeyPair.private, req.clientPubKeyB64)
                val derivedKey = try {
                    DevicePairingProtocol.derivePairKey(shared, pairingSecret, sessionId)
                } finally {
                    shared.zeroize()
                }
                val sas = DevicePairingProtocol.deriveSasCode(derivedKey, sessionId)
                claimedClientPubKeyB64 = req.clientPubKeyB64
                pairKey = derivedKey
                _state.value = LanPairingState.AwaitingApproval(sas)
                true
            }
        }
        writeFrame(sock, PairingStatusResponseBody(status = if (accepted) "waiting_approval" else "already_claimed"))
    }

    private fun handleStatusRequest(sock: Socket, req: PairingWireRequest) {
        val validProof = claimedClientPubKeyB64 == req.clientPubKeyB64 &&
            DevicePairingProtocol.verifyProofConstantTime(
                pairingSecret = pairingSecret,
                purpose = "status",
                sessionId = req.sessionId,
                clientPubKeyB64 = req.clientPubKeyB64,
                providedProofB64 = req.proofB64
            )
        if (!validProof) {
            writeFrame(sock, PairingStatusResponseBody(status = "forbidden"))
            return
        }

        val response = synchronized(this) {
            when (_state.value) {
                is LanPairingState.AwaitingApproval -> PairingStatusResponseBody(status = "waiting_approval")
                is LanPairingState.ApprovedWaitingPickup -> {
                    val enc = encryptedApproval
                    encryptedApproval = null
                    if (enc != null) {
                        _state.value = LanPairingState.Completed
                        PairingStatusResponseBody(
                            status = "approved",
                            nonceB64 = enc.first,
                            ciphertextB64 = enc.second
                        )
                    } else {
                        PairingStatusResponseBody(status = "expired")
                    }
                }
                is LanPairingState.Rejected -> PairingStatusResponseBody(status = "rejected")
                is LanPairingState.Expired -> PairingStatusResponseBody(status = "expired")
                else -> PairingStatusResponseBody(status = "waiting_approval")
            }
        }
        writeFrame(sock, response)
        if (response.status == "approved" || response.status == "rejected" || response.status == "expired") {
            scheduleStop()
        }
    }

    private fun readFrame(socket: Socket): String? {
        val input = DataInputStream(socket.getInputStream())
        val len = input.readInt()
        if (len <= 0 || len > MAX_FRAME_BYTES) return null
        val buf = ByteArray(len)
        input.readFully(buf)
        return String(buf, StandardCharsets.UTF_8)
    }

    private fun writeFrame(socket: Socket, response: PairingStatusResponseBody) {
        val bytes = json.encodeToString(response).toByteArray(StandardCharsets.UTF_8)
        val out = DataOutputStream(socket.getOutputStream())
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun scheduleStop() {
        if (!scheduler.isShutdown) {
            runCatching { scheduler.schedule({ close() }, 250L, TimeUnit.MILLISECONDS) }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            encryptedApproval = null
            pairKey?.zeroize()
            pairKey = null
            pairingSecret.zeroize()
            runCatching { serverSocket.close() }
            acceptExecutor.shutdownNow()
            scheduler.shutdownNow()
        }
    }
}
