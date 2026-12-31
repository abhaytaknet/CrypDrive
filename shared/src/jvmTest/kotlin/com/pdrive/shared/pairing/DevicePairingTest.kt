package com.pdrive.shared.pairing

import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.TamperDetectedException
import com.pdrive.shared.crypto.VaultMasterKey
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class DevicePairingTest {

    @Test
    fun `qr payload encodes, decodes, redacts secrets, and rejects expired or invalid payloads`() {
        val now = 1_700_000_000_000L
        val payload = DevicePairingQrPayload(
            apiId = 123456,
            apiHash = "abcdef0123456789abcdef0123456789",
            channelChatId = -1001234567890L,
            channelTitle = "Personal Cloud Vault",
            expiresAtMillis = now + 120_000L,
            lan = null
        )

        assertFalse(payload.toString().contains(payload.apiHash), "apiHash must be redacted in toString()")

        val encoded = DevicePairingProtocol.encodeQrPayload(payload)
        assertTrue(encoded.startsWith(DevicePairingQrPayload.QR_PREFIX))

        val decoded = DevicePairingProtocol.decodeQrPayload(encoded, nowMillis = now + 10_000L)
        assertEquals(payload.apiId, decoded.apiId)
        assertEquals(payload.apiHash, decoded.apiHash)
        assertEquals(payload.channelChatId, decoded.channelChatId)
        assertEquals(payload.channelTitle, decoded.channelTitle)
        assertNull(decoded.lan)

        // Expired QR rejected
        assertThrows(PairingException::class.java) {
            DevicePairingProtocol.decodeQrPayload(encoded, nowMillis = now + 120_001L)
        }

        // Wrong prefix / garbage rejected
        assertThrows(PairingException::class.java) {
            DevicePairingProtocol.decodeQrPayload("https://example.com/not-a-pairing-qr", nowMillis = now)
        }
    }

    @Test
    fun `live TCP ECDH pairing matches 6-digit SAS, transfers encrypted key only after approval, and blocks reuse`() = runTest {
        val originalKeyBytes = CryptoPrimitives.randomBytes(32)
        val masterKey = VaultMasterKey(originalKeyBytes.copyOf())
        val fakeHeaderJson = """{"formatVersion":1,"vaultId":"v-123"}"""

        LanPairingServer(
            bindHost = "127.0.0.1",
            vaultHeaderJson = fakeHeaderJson,
            masterKeyProvider = { VaultMasterKey(masterKey.copyBytes()) },
            ttlMillis = 30_000L
        ).use { server ->
            server.start()
            val lanDesc = server.descriptor()
            assertFalse(lanDesc.toString().contains(lanDesc.secretB64))

            val clientSession = LanPairingClient.requestPairing(lanDesc)

            // Wait for PC server to transition to AwaitingApproval and verify exact 6-digit SAS match
            val awaiting = withTimeout(5_000L) {
                server.state.first { it is LanPairingState.AwaitingApproval }
            } as LanPairingState.AwaitingApproval
            assertEquals(6, awaiting.sasCode.length)
            assertEquals(awaiting.sasCode, clientSession.sasCode, "6-digit SAS code must match on PC and Phone")

            // A second phone/attacker trying to claim the same QR session MUST be rejected
            assertThrows(PairingException::class.java) {
                kotlinx.coroutines.runBlocking {
                    LanPairingClient.requestPairing(lanDesc)
                }
            }

            // Phone starts waiting for approval
            val waitJob = async {
                LanPairingClient.waitForApproval(clientSession, timeoutMillis = 10_000L, pollIntervalMillis = 100L)
            }

            // Explicit manual approval on PC
            assertTrue(server.approve())

            val transferred = waitJob.await()
            assertEquals(fakeHeaderJson, transferred.vaultHeaderJson)
            val receivedKeyBytes = Base64.getDecoder().decode(transferred.masterKeyBase64)
            assertArrayEquals(originalKeyBytes, receivedKeyBytes)

            // Server's own copy stays intact until closed; our original key is untouched
            assertArrayEquals(originalKeyBytes, masterKey.copyBytes())
        }
        masterKey.close()
    }

    @Test
    fun `rejected pairing fails cleanly and tampered ciphertext is rejected`() = runTest {
        val masterKey = VaultMasterKey(CryptoPrimitives.randomBytes(32))
        LanPairingServer(
            bindHost = "127.0.0.1",
            vaultHeaderJson = """{"formatVersion":1,"vaultId":"v-rej"}""",
            masterKeyProvider = { VaultMasterKey(masterKey.copyBytes()) },
            ttlMillis = 30_000L
        ).use { server ->
            server.start()
            val session = LanPairingClient.requestPairing(server.descriptor())
            withTimeout(5_000L) { server.state.first { it is LanPairingState.AwaitingApproval } }

            server.reject()
            assertThrows(PairingException::class.java) {
                kotlinx.coroutines.runBlocking {
                    LanPairingClient.waitForApproval(session, timeoutMillis = 5_000L, pollIntervalMillis = 100L)
                }
            }
        }
        masterKey.close()

        // GCM tamper check on transfer encryption
        val key = CryptoPrimitives.randomBytes(32)
        val (nonceB64, ctB64) = DevicePairingProtocol.encryptVaultTransfer(
            pairKey = key,
            sessionId = "0123456789abcdef0123456789abcdef",
            payload = PairedVaultSecretPayload("{}", Base64.getEncoder().encodeToString(key))
        )
        val ctBytes = DevicePairingProtocol.decodeUrlBase64(ctB64)
        ctBytes[0] = (ctBytes[0].toInt() xor 0xFF).toByte()
        val tamperedCtB64 = DevicePairingProtocol.encodeUrlBase64(ctBytes)
        assertThrows(TamperDetectedException::class.java) {
            DevicePairingProtocol.decryptVaultTransfer(key, "0123456789abcdef0123456789abcdef", nonceB64, tamperedCtB64)
        }
    }
}
