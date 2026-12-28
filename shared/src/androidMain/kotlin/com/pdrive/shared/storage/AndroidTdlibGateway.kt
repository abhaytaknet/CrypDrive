package com.pdrive.shared.storage

import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiCredentials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android TDLib implementation powered by prebuilt TDLib Android AAR (org.drinkless.tdlib.Client).
 * Shares identical security & reliability guarantees with the Windows implementation.
 */
class AndroidTdlibGateway : TelegramGateway {

    private val _authState = MutableStateFlow<AuthState>(AuthState.Disconnected)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private var client: Client? = null
    private var activeCredentials: TelegramApiCredentials? = null
    private var activePaths: StoragePaths? = null
    private var activeDbKey: ByteArray? = null
    private val tdlibParametersSubmitted = AtomicBoolean(false)

    private val pendingUploads = ConcurrentHashMap<Long, CompletableDeferred<ConfirmedUpload>>()
    private val pendingDownloads = ConcurrentHashMap<Int, Pair<CompletableDeferred<String>, (TransferProgress) -> Unit>>()

    override suspend fun start(
        credentials: TelegramApiCredentials,
        paths: StoragePaths,
        tdlibDbEncryptionKey: ByteArray
    ) = withContext(Dispatchers.IO) {
        require(credentials.isValid) { "Valid Telegram api_id and api_hash are required." }
        require(tdlibDbEncryptionKey.isNotEmpty()) { "TDLib database encryption key must not be empty." }

        tdlibParametersSubmitted.set(false)

        File(paths.tdlibDatabaseDir).mkdirs()
        File(paths.tdlibFilesDir).mkdirs()
        File(paths.tempDir).mkdirs()

        activeCredentials = credentials
        activePaths = paths
        activeDbKey = tdlibDbEncryptionKey.copyOf()

        Client.execute(TdApi.SetLogVerbosityLevel(0))

        val tdClient = Client.create(
            { obj -> handleUpdate(obj) },
            { ex -> _authState.value = AuthState.Error(ex.message ?: "TDLib update error") },
            { ex -> _authState.value = AuthState.Error(ex.message ?: "TDLib default error") }
        )
        client = tdClient
    }

    override suspend fun submitPhoneNumber(phoneNumber: String) {
        sendFunction<TdApi.Ok>(
            TdApi.SetAuthenticationPhoneNumber(phoneNumber.trim(), TdApi.PhoneNumberAuthenticationSettings())
        )
    }

    override suspend fun submitAuthCode(code: String) {
        sendFunction<TdApi.Ok>(TdApi.CheckAuthenticationCode(code.trim()))
    }

    override suspend fun submitTwoFactorPassword(password: String) {
        sendFunction<TdApi.Ok>(TdApi.CheckAuthenticationPassword(password))
    }

    override suspend fun logout() {
        _authState.value = AuthState.LoggingOut
        sendFunction<TdApi.Ok>(TdApi.LogOut())
    }

    override suspend fun close() {
        withContext(Dispatchers.IO) {
            try {
                runCatching { sendFunction<TdApi.Ok>(TdApi.Close()) }
            } finally {
                client = null
                activeDbKey?.fill(0)
                activeDbKey = null
                _authState.value = AuthState.Closed
            }
        }
    }

    override suspend fun createPrivateStorageChannel(title: String): StorageChannel {
        val chat = sendFunction<TdApi.Chat>(
            TdApi.CreateNewSupergroupChat(
                title,
                false,
                true,
                "Encrypted Personal Cloud Drive storage vault",
                null,
                0,
                false
            )
        )
        return StorageChannel(chatId = chat.id, title = chat.title)
    }

    override suspend fun findPrivateStorageChannel(title: String): StorageChannel? {
        val chats = sendFunction<TdApi.Chats>(TdApi.GetChats(TdApi.ChatListMain(), 100))
        for (chatId in chats.chatIds) {
            val chat = sendFunction<TdApi.Chat>(TdApi.GetChat(chatId))
            if (chat.title == title && chat.type is TdApi.ChatTypeSupergroup) {
                return StorageChannel(chatId = chat.id, title = chat.title)
            }
        }
        return null
    }

    override suspend fun uploadDocument(
        chatId: Long,
        localFilePath: String,
        captionType: CaptionType,
        onProgress: (TransferProgress) -> Unit
    ): ConfirmedUpload = withContext(Dispatchers.IO) {
        val sourceFile = File(localFilePath)
        require(sourceFile.isFile) { "Upload source file does not exist." }

        val tempDir = File(activePaths?.tempDir ?: sourceFile.parent)
        tempDir.mkdirs()
        val randomizedUploadFile = File(tempDir, "${UUID.randomUUID()}.bin")
        sourceFile.copyTo(randomizedUploadFile, overwrite = true)

        try {
            val inputDocument = TdApi.InputMessageDocument(
                TdApi.InputDocument(
                    TdApi.InputFileLocal(randomizedUploadFile.absolutePath),
                    null,
                    true
                ),
                TdApi.FormattedText(captionType.marker, emptyArray())
            )
            val sendReq = TdApi.SendMessage().apply {
                this.chatId = chatId
                inputMessageContent = inputDocument
            }
            val pendingMsg = sendFunction<TdApi.Message>(sendReq)

            if (pendingMsg.sendingState == null) {
                return@withContext ConfirmedUpload(chatId, pendingMsg.id, sourceFile.length())
            }

            val deferred = CompletableDeferred<ConfirmedUpload>()
            pendingUploads[pendingMsg.id] = deferred
            deferred.await()
        } finally {
            randomizedUploadFile.delete()
        }
    }

    override suspend fun downloadDocumentByMessageId(
        chatId: Long,
        messageId: Long,
        destinationPath: String,
        onProgress: (TransferProgress) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val message = sendFunction<TdApi.Message>(TdApi.GetMessage(chatId, messageId))
        val docContent = message.content as? TdApi.MessageDocument
            ?: error("Message $messageId does not contain a document.")

        val tdFile = docContent.document.document
        val localPath = if (tdFile.local.isDownloadingCompleted && tdFile.local.path.isNotBlank()) {
            tdFile.local.path
        } else {
            val deferred = CompletableDeferred<String>()
            pendingDownloads[tdFile.id] = deferred to onProgress
            val started = sendFunction<TdApi.File>(TdApi.DownloadFile(tdFile.id, 1, 0, 0, false))
            if (started.local.isDownloadingCompleted && started.local.path.isNotBlank()) {
                pendingDownloads.remove(tdFile.id)
                started.local.path
            } else {
                deferred.await()
            }
        }

        val destFile = File(destinationPath)
        destFile.parentFile?.mkdirs()
        File(localPath).copyTo(destFile, overwrite = true)
        destFile.length()
    }

    override suspend fun pinMessage(chatId: Long, messageId: Long) {
        sendFunction<TdApi.Ok>(TdApi.PinChatMessage(chatId, messageId, true, false))
    }

    override suspend fun getPinnedMessages(chatId: Long): List<ChannelMessage> {
        val result = mutableListOf<ChannelMessage>()
        var fromMessageId = 0L
        while (true) {
            val found = sendFunction<TdApi.FoundChatMessages>(
                TdApi.SearchChatMessages(
                    chatId,
                    null,
                    "",
                    null,
                    fromMessageId,
                    0,
                    100,
                    TdApi.SearchMessagesFilterPinned()
                )
            )
            if (found.messages.isEmpty()) break
            for (msg in found.messages) {
                result.add(msg.toChannelMessage())
            }
            if (found.nextFromMessageId == 0L || found.nextFromMessageId == fromMessageId) break
            fromMessageId = found.nextFromMessageId
        }
        return result.sortedBy { it.messageId }
    }

    override suspend fun listMessagesAfter(
        chatId: Long,
        afterMessageId: Long,
        captionFilter: CaptionType?
    ): List<ChannelMessage> {
        val collected = mutableListOf<ChannelMessage>()
        var fromMessageId = 0L
        while (true) {
            val batch = sendFunction<TdApi.Messages>(
                TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false)
            )
            if (batch.messages.isEmpty()) break
            var reachedOlder = false
            for (msg in batch.messages) {
                if (msg.id <= afterMessageId) {
                    reachedOlder = true
                    break
                }
                val cm = msg.toChannelMessage()
                if (captionFilter == null || cm.captionType == captionFilter) {
                    collected.add(cm)
                }
            }
            if (reachedOlder) break
            val oldestId = batch.messages.last().id
            if (oldestId == fromMessageId) break
            fromMessageId = oldestId
        }
        return collected.sortedBy { it.messageId }
    }

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        messageIds.chunked(100).forEach { chunk ->
            sendFunction<TdApi.Ok>(TdApi.DeleteMessages(chatId, chunk.toLongArray(), true))
        }
    }

    private fun TdApi.Message.toChannelMessage(): ChannelMessage {
        val doc = content as? TdApi.MessageDocument
        val caption = doc?.caption?.text
        return ChannelMessage(
            chatId = chatId,
            messageId = id,
            captionType = CaptionType.fromMarker(caption),
            timestampSeconds = date.toLong(),
            documentSizeBytes = doc?.document?.document?.size ?: 0L
        )
    }

    private fun handleUpdate(obj: TdApi.Object) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> handleAuthorizationState(obj.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> {
                val deferred = pendingUploads.remove(obj.oldMessageId)
                if (deferred != null) {
                    val size = (obj.message.content as? TdApi.MessageDocument)?.document?.document?.size ?: 0L
                    deferred.complete(ConfirmedUpload(obj.message.chatId, obj.message.id, size))
                }
            }
            is TdApi.UpdateMessageSendFailed -> {
                pendingUploads.remove(obj.oldMessageId)?.completeExceptionally(
                    IllegalStateException("Upload failed (${obj.error.code}): ${obj.error.message}")
                )
            }
            is TdApi.UpdateFile -> {
                val entry = pendingDownloads[obj.file.id]
                if (entry != null) {
                    val (deferred, onProgress) = entry
                    onProgress(TransferProgress(obj.file.local.downloadedSize, obj.file.expectedSize))
                    if (obj.file.local.isDownloadingCompleted && obj.file.local.path.isNotBlank()) {
                        pendingDownloads.remove(obj.file.id)
                        deferred.complete(obj.file.local.path)
                    }
                }
            }
        }
    }

    private fun handleAuthorizationState(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                _authState.value = AuthState.WaitingTdlibParameters
                val creds = activeCredentials ?: return
                val paths = activePaths ?: return
                val key = activeDbKey ?: return
                // Send SetTdlibParameters exactly once; a duplicate is rejected with "Unexpected setTdlibParameters".
                if (!tdlibParametersSubmitted.compareAndSet(false, true)) return

                client?.send(
                    TdApi.SetTdlibParameters(
                        false,
                        paths.tdlibDatabaseDir,
                        paths.tdlibFilesDir,
                        key,
                        true,
                        true,
                        true,
                        false,
                        creds.apiId,
                        creds.apiHash,
                        "en",
                        "Android",
                        android.os.Build.VERSION.RELEASE ?: "Android",
                        "0.1.0"
                    )
                ) { res ->
                    if (res is TdApi.Error) {
                        _authState.value = AuthState.Error("TDLib params error: ${res.message}")
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> _authState.value = AuthState.WaitingPhoneNumber
            is TdApi.AuthorizationStateWaitCode -> _authState.value = AuthState.WaitingCode()
            is TdApi.AuthorizationStateWaitPassword -> _authState.value = AuthState.WaitingPassword(state.passwordHint.orEmpty())
            is TdApi.AuthorizationStateReady -> _authState.value = AuthState.Ready
            is TdApi.AuthorizationStateLoggingOut -> _authState.value = AuthState.LoggingOut
            is TdApi.AuthorizationStateClosed -> _authState.value = AuthState.Closed
            else -> Unit
        }
    }

    private suspend inline fun <reified T : TdApi.Object> sendFunction(function: TdApi.Function<T>): T {
        val activeClient = client ?: error("TDLib client is not started.")
        val deferred = CompletableDeferred<T>()
        activeClient.send(function) { result ->
            when (result) {
                is T -> deferred.complete(result)
                is TdApi.Error -> deferred.completeExceptionally(
                    IllegalStateException("TDLib error ${result.code}: ${result.message}")
                )
                else -> deferred.completeExceptionally(
                    IllegalStateException("Unexpected TDLib response: ${result::class.simpleName}")
                )
            }
        }
        return deferred.await()
    }
}
