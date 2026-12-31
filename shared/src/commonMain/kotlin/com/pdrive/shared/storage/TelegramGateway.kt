package com.pdrive.shared.storage

import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiCredentials
import kotlinx.coroutines.flow.StateFlow

/**
 * The ONLY module allowed to communicate with Telegram (via TDLib).
 * Handles authorization, private storage channel setup, document send/fetch,
 * pinned header/snapshot lookup, journal history listing, and permanent deletion.
 */
interface TelegramGateway {
    val authState: StateFlow<AuthState>

    suspend fun start(
        credentials: TelegramApiCredentials,
        paths: StoragePaths,
        tdlibDbEncryptionKey: ByteArray
    )

    suspend fun submitPhoneNumber(phoneNumber: String)
    suspend fun submitAuthCode(code: String)
    suspend fun submitTwoFactorPassword(password: String)
    suspend fun logout()
    suspend fun close()

    suspend fun createPrivateStorageChannel(title: String): StorageChannel
    suspend fun findPrivateStorageChannel(title: String): StorageChannel?
    suspend fun getPrivateStorageChannel(chatId: Long): StorageChannel? = null
    suspend fun getCurrentUser(): TelegramAccountInfo? = null

    /**
     * Uploads a local file as a Telegram document with a random filename and a strict type-only caption.
     * Suspends until TDLib confirms the final message ID (UpdateMessageSendSucceeded).
     */
    suspend fun uploadDocument(
        chatId: Long,
        localFilePath: String,
        captionType: CaptionType,
        onProgress: (TransferProgress) -> Unit = {}
    ): ConfirmedUpload

    /**
     * Fetches a document by permanent (chatId, messageId), downloads it via TDLib,
     * and writes it to [destinationPath]. Never relies on ephemeral TDLib file IDs.
     */
    suspend fun downloadDocumentByMessageId(
        chatId: Long,
        messageId: Long,
        destinationPath: String,
        onProgress: (TransferProgress) -> Unit = {}
    ): Long

    /**
     * Pins a message (used for VaultHeader and periodic Index Snapshots).
     */
    suspend fun pinMessage(chatId: Long, messageId: Long)

    /**
     * Returns pinned messages in the private storage channel, ordered by ascending messageId.
     */
    suspend fun getPinnedMessages(chatId: Long): List<ChannelMessage>

    /**
     * Lists messages in the private channel with messageId > [afterMessageId],
     * ordered by ascending messageId (oldest first) for deterministic journal replay.
     */
    suspend fun listMessagesAfter(
        chatId: Long,
        afterMessageId: Long,
        captionFilter: CaptionType? = null
    ): List<ChannelMessage>

    /**
     * Permanently deletes Telegram messages (used only when emptying trash or expiring 30-day trash).
     */
    suspend fun deleteMessages(chatId: Long, messageIds: List<Long>)
}
