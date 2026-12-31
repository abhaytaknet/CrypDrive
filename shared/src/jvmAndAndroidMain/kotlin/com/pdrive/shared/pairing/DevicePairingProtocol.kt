package com.pdrive.shared.pairing

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.zeroize
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement

/**
 * LAN pairing descriptor embedded in the temporary QR code ONLY when the user opts into
 * same-Wi-Fi 6-digit-confirmed key transfer.
 * Never contains a vault password or VaultMasterKey.
 */
@Serializable
data class LanPairingDescriptor(
    val host: String,
    val port: Int,
    val sessionId: String,
    val secretB64: String,
    val pcPubKeyB64: String
) {
    override fun toString(): String =
        "LanPairingDescriptor(host=$host, port=$port, sessionId=$sessionId, secret=<redacted>)"
}

/**
 * Versioned QR payload generated on PC for linking a mobile device.
 *
 * Security invariants:
 * - Strictly short-lived (`expiresAtMillis`, default 120 seconds).
 * - Never carries a vault password, VaultMasterKey, or wrapped vault header.
 * - Intended strictly for linking the user's OWN second device (never share publicly).
 */
@Serializable
data class DevicePairingQrPayload(
    val v: Int = CURRENT_VERSION,
    val apiId: Int,
    val apiHash: String,
    val channelChatId: Long,
    val channelTitle: String,
    val expiresAtMillis: Long,
    val lan: LanPairingDescriptor? = null
) {
    companion object {
        const val CURRENT_VERSION: Int = 1
        const val QR_PREFIX: String = "pdrive-pair:1:"
        const val DEFAULT_TTL_MILLIS: Long = 120_000L
    }

    override fun toString(): String =
        "DevicePairingQrPayload(v=$v, apiId=$apiId, apiHash=<redacted>, channelChatId=$channelChatId, hasLan=${lan != null})"
}

@Serializable
data class PairingRequestBody(
    val sessionId: String,
    val clientPubKeyB64: String,
    val proofB64: String
)

@Serializable
data class PairingStatusRequestBody(
    val sessionId: String,
    val clientPubKeyB64: String,
    val proofB64: String
)

@Serializable
data class PairingStatusResponseBody(
    val status: String, // "waiting_approval", "approved", "rejected", "expired"
    val nonceB64: String? = null,
    val ciphertextB64: String? = null
)

@Serializable
data class PairedVaultSecretPayload(
    val vaultHeaderJson: String,
    val masterKeyBase64: String
) {
    override fun toString(): String = "PairedVaultSecretPayload(headerLen=${vaultHeaderJson.length}, masterKey=<redacted>)"
}

class PairingException(message: String, cause: Throwable? = null) : Exception(message, cause)

object DevicePairingProtocol {

    private val json = Json { ignoreUnknownKeys = true }
    private val b64UrlEnc = Base64.getUrlEncoder().withoutPadding()
    private val b64UrlDec = Base64.getUrlDecoder()

    fun encodeQrPayload(payload: DevicePairingQrPayload): String {
        require(payload.v == DevicePairingQrPayload.CURRENT_VERSION) { "Unsupported pairing version" }
        require(payload.apiId > 0 && payload.apiHash.isNotBlank()) { "Valid api_id and api_hash required" }
        return DevicePairingQrPayload.QR_PREFIX + json.encodeToString(payload)
    }

    fun decodeQrPayload(raw: String, nowMillis: Long = System.currentTimeMillis()): DevicePairingQrPayload {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(DevicePairingQrPayload.QR_PREFIX)) {
            throw PairingException("Not a valid CrypDrive pairing QR code.")
        }
        val body = trimmed.removePrefix(DevicePairingQrPayload.QR_PREFIX)
        val payload = try {
            json.decodeFromString<DevicePairingQrPayload>(body)
        } catch (e: Exception) {
            throw PairingException("Corrupted pairing QR code.", e)
        }
        if (payload.v != DevicePairingQrPayload.CURRENT_VERSION) {
            throw PairingException("Unsupported pairing QR version: ${payload.v}")
        }
        if (payload.apiId <= 0 || payload.apiHash.isBlank()) {
            throw PairingException("Pairing QR is missing valid Telegram API credentials.")
        }
        if (nowMillis > payload.expiresAtMillis) {
            throw PairingException("This pairing QR code has expired. Generate a fresh one on the host device.")
        }
        if (payload.lan != null) {
            val lan = payload.lan
            if (lan.host.isBlank() || lan.port !in 1..65535 || lan.sessionId.length < 16 || lan.secretB64.isBlank() || lan.pcPubKeyB64.isBlank()) {
                throw PairingException("Pairing QR contains invalid LAN descriptor.")
            }
        }
        return payload
    }

    fun generateSessionId(): String =
        CryptoPrimitives.randomBytes(16).joinToString("") { "%02x".format(it) }

    fun generatePairingSecret(): ByteArray = CryptoPrimitives.randomBytes(CryptoPrimitives.KEY_BYTES)

    fun encodeUrlBase64(bytes: ByteArray): String = b64UrlEnc.encodeToString(bytes)

    fun decodeUrlBase64(text: String): ByteArray = b64UrlDec.decode(text)

    fun generateEphemeralEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    fun encodePublicKey(keyPair: KeyPair): String = b64UrlEnc.encodeToString(keyPair.public.encoded)

    fun computeEcdhSharedSecret(privateKey: PrivateKey, peerPublicKeyB64: String): ByteArray {
        val peerBytes = b64UrlDec.decode(peerPublicKeyB64)
        val peerPub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerBytes))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peerPub, true)
        return ka.generateSecret()
    }

    fun derivePairKey(
        ecdhSharedSecret: ByteArray,
        pairingSecret: ByteArray,
        sessionId: String
    ): ByteArray {
        val ikm = ByteArray(ecdhSharedSecret.size + pairingSecret.size)
        ecdhSharedSecret.copyInto(ikm, 0)
        pairingSecret.copyInto(ikm, ecdhSharedSecret.size)
        return try {
            CryptoPrimitives.hkdfSha256(
                ikm = ikm,
                salt = sessionId.toByteArray(StandardCharsets.UTF_8),
                info = "pdrive:v1:pair:key".toByteArray(StandardCharsets.UTF_8),
                length = CryptoPrimitives.KEY_BYTES
            )
        } finally {
            ikm.zeroize()
        }
    }

    /**
     * Derives a 6-digit Short Authentication String (SAS) shown on BOTH computer and phone.
     * Matching digits confirm there is no active man-in-the-middle on the local Wi-Fi network.
     */
    fun deriveSasCode(pairKey: ByteArray, sessionId: String): String {
        val bytes = CryptoPrimitives.hkdfSha256(
            ikm = pairKey,
            salt = sessionId.toByteArray(StandardCharsets.UTF_8),
            info = "pdrive:v1:pair:sas".toByteArray(StandardCharsets.UTF_8),
            length = 4
        )
        val value = ByteBuffer.wrap(bytes).int and 0x7FFFFFFF
        bytes.zeroize()
        return "%06d".format(value % 1_000_000)
    }

    fun computeProof(pairingSecret: ByteArray, purpose: String, sessionId: String, clientPubKeyB64: String): String {
        val data = "$purpose:$sessionId:$clientPubKeyB64".toByteArray(StandardCharsets.UTF_8)
        val mac = CryptoPrimitives.hmacSha256(pairingSecret, data)
        return b64UrlEnc.encodeToString(mac)
    }

    fun verifyProofConstantTime(
        pairingSecret: ByteArray,
        purpose: String,
        sessionId: String,
        clientPubKeyB64: String,
        providedProofB64: String
    ): Boolean {
        val expected = computeProof(pairingSecret, purpose, sessionId, clientPubKeyB64)
            .toByteArray(StandardCharsets.UTF_8)
        val provided = providedProofB64.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expected, provided)
    }

    fun encryptVaultTransfer(
        pairKey: ByteArray,
        sessionId: String,
        payload: PairedVaultSecretPayload
    ): Pair<String, String> {
        val plain = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        return try {
            val nonce = CryptoPrimitives.randomBytes(CryptoPrimitives.NONCE_BYTES)
            val aad = "pdrive:v1:pair:transfer:$sessionId".toByteArray(StandardCharsets.UTF_8)
            val ct = CryptoPrimitives.aesGcmEncrypt(pairKey, nonce, plain, aad)
            b64UrlEnc.encodeToString(nonce) to b64UrlEnc.encodeToString(ct)
        } finally {
            plain.zeroize()
        }
    }

    fun decryptVaultTransfer(
        pairKey: ByteArray,
        sessionId: String,
        nonceB64: String,
        ciphertextB64: String
    ): PairedVaultSecretPayload {
        val nonce = b64UrlDec.decode(nonceB64)
        val ct = b64UrlDec.decode(ciphertextB64)
        val aad = "pdrive:v1:pair:transfer:$sessionId".toByteArray(StandardCharsets.UTF_8)
        val plain = CryptoPrimitives.aesGcmDecrypt(pairKey, nonce, ct, aad)
        return try {
            json.decodeFromString<PairedVaultSecretPayload>(String(plain, StandardCharsets.UTF_8))
        } finally {
            plain.zeroize()
        }
    }

    /**
     * Lists non-loopback site-local IPv4 addresses (e.g. 192.168.x.x, 10.x.x.x) suitable for same-Wi-Fi pairing.
     * Filters out common Linux/container virtual interfaces (docker, veth, br-, virbr, tun, tap, dummy)
     * and prioritizes Wi-Fi / Ethernet adapters across Windows, Linux, and Android.
     */
    fun detectLocalLanIpv4Addresses(): List<String> {
        val skippedPrefixes = listOf("lo", "docker", "veth", "br-", "virbr", "tun", "tap", "dummy", "zt", "tailscale")
        val ranked = mutableListOf<Pair<Int, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val ifaceName = iface.name.orEmpty().lowercase()
                if (skippedPrefixes.any { ifaceName.startsWith(it) }) continue
                val adapterPriority = when {
                    ifaceName.startsWith("wlan") || ifaceName.startsWith("wlp") || ifaceName.startsWith("wl") || ifaceName.startsWith("ap") -> 0
                    ifaceName.startsWith("eth") || ifaceName.startsWith("enp") || ifaceName.startsWith("eno") || ifaceName.startsWith("en") -> 1
                    else -> 2
                }
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val ipRank = when {
                            ip.startsWith("192.168.") -> 0
                            ip.startsWith("10.") -> 1
                            else -> 2
                        }
                        ranked.add((adapterPriority * 10 + ipRank) to ip)
                    }
                }
            }
        }
        return ranked.sortedBy { it.first }.map { it.second }.distinct()
    }
}
