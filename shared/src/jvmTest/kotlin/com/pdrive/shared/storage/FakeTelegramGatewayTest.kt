package com.pdrive.shared.storage

import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiCredentials
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest

/**
 * In-memory fake TelegramGateway used to verify Phase 0 login state machine
 * (including 2FA password) and final message ID upload/download round-trip.
 */
class FakeTelegramGatewayTest {

    private class FakeTelegramGateway(private val require2Fa: Boolean = true) : TelegramGateway {
        private val _authState = MutableStateFlow<AuthState>(AuthState.Disconnected)
        override val authState: StateFlow<AuthState> = _authState.asStateFlow()

        private var nextChatId = -1001000000L
        private var nextMessageId = 1000L
        private val channels = mutableMapOf<Long, StorageChannel>()
        private val storedDocuments = mutableMapOf<Pair<Long, Long>, ByteArray>()

        override suspend fun start(
            credentials: TelegramApiCredentials,
            paths: StoragePaths,
            tdlibDbEncryptionKey: ByteArray
        ) {
            require(credentials.isValid)
            _authState.value = AuthState.WaitingPhoneNumber
        }

        override suspend fun submitPhoneNumber(phoneNumber: String) {
            _authState.value = AuthState.WaitingCode(codeLength = 5)
        }

        override suspend fun submitAuthCode(code: String) {
            _authState.value = if (require2Fa) {
                AuthState.WaitingPassword(passwordHint = "vault-2fa")
            } else {
                AuthState.Ready
            }
        }

        override suspend fun submitTwoFactorPassword(password: String) {
            _authState.value = AuthState.Ready
        }

        override suspend fun logout() {
            _authState.value = AuthState.WaitingPhoneNumber
        }

        override suspend fun close() {
            _authState.value = AuthState.Closed
        }

        override suspend fun createPrivateStorageChannel(title: String): StorageChannel {
            val channel = StorageChannel(chatId = nextChatId--, title = title)
            channels[channel.chatId] = channel
            return channel
        }

        override suspend fun findPrivateStorageChannel(title: String): StorageChannel? =
            channels.values.firstOrNull { it.title == title }

        override suspend fun uploadDocument(
            chatId: Long,
            localFilePath: String,
            captionType: CaptionType,
            onProgress: (TransferProgress) -> Unit
        ): ConfirmedUpload {
            val bytes = File(localFilePath).readBytes()
            val finalId = nextMessageId++
            storedDocuments[chatId to finalId] = bytes
            onProgress(TransferProgress(bytes.size.toLong(), bytes.size.toLong()))
            return ConfirmedUpload(chatId, finalId, bytes.size.toLong())
        }

        override suspend fun downloadDocumentByMessageId(
            chatId: Long,
            messageId: Long,
            destinationPath: String,
            onProgress: (TransferProgress) -> Unit
        ): Long {
            val bytes = storedDocuments[chatId to messageId]
                ?: error("Document not found for ($chatId, $messageId)")
            val dest = File(destinationPath)
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
            onProgress(TransferProgress(bytes.size.toLong(), bytes.size.toLong()))
            return bytes.size.toLong()
        }

        override suspend fun pinMessage(chatId: Long, messageId: Long) = Unit
        override suspend fun getPinnedMessages(chatId: Long): List<ChannelMessage> = emptyList()
        override suspend fun listMessagesAfter(chatId: Long, afterMessageId: Long, captionFilter: CaptionType?): List<ChannelMessage> = emptyList()
        override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) = Unit
    }

    @Test
    fun `full login with 2FA and private channel test file round-trip`(@TempDir tempDir: Path) = runTest {
        val gateway = FakeTelegramGateway(require2Fa = true)
        val creds = TelegramApiCredentials(apiId = 123456, apiHash = "0123456789abcdef0123456789abcdef")
        val paths = StoragePaths(
            tdlibDatabaseDir = tempDir.resolve("db").toString(),
            tdlibFilesDir = tempDir.resolve("files").toString(),
            indexDbPath = tempDir.resolve("index.db").toString(),
            tempDir = tempDir.resolve("tmp").toString()
        )

        gateway.start(creds, paths, ByteArray(32) { 7 })
        assertEquals(AuthState.WaitingPhoneNumber, gateway.authState.value)

        gateway.submitPhoneNumber("+919999999999")
        assertEquals(AuthState.WaitingCode(5), gateway.authState.value)

        gateway.submitAuthCode("12345")
        assertEquals(AuthState.WaitingPassword("vault-2fa"), gateway.authState.value)

        gateway.submitTwoFactorPassword("correct-horse-battery-staple")
        assertEquals(AuthState.Ready, gateway.authState.value)

        val channel = gateway.createPrivateStorageChannel("PDrive Vault Test")
        val found = gateway.findPrivateStorageChannel("PDrive Vault Test")
        assertEquals(channel, found)

        val sourceFile = tempDir.resolve("hello.bin").toFile()
        sourceFile.writeBytes("Personal Cloud Drive Phase 0 Test Payload 🚀 नमस्ते".toByteArray(Charsets.UTF_8))

        val uploaded = gateway.uploadDocument(channel.chatId, sourceFile.absolutePath, CaptionType.OBJECT)
        assertNotEquals(0L, uploaded.finalMessageId)

        val downloadedFile = tempDir.resolve("downloaded.bin").toFile()
        gateway.downloadDocumentByMessageId(channel.chatId, uploaded.finalMessageId, downloadedFile.absolutePath)

        val digest = MessageDigest.getInstance("SHA-256")
        val srcHash = digest.digest(sourceFile.readBytes())
        val dstHash = digest.digest(downloadedFile.readBytes())
        assertArrayEquals(srcHash, dstHash)

        gateway.close()
        assertEquals(AuthState.Closed, gateway.authState.value)
    }
}
