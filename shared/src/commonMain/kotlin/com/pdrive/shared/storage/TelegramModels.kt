package com.pdrive.shared.storage

/**
 * Metadata for the user's private Telegram storage channel.
 */
data class StorageChannel(
    val chatId: Long,
    val title: String
)

/**
 * Confirmed upload result containing the FINAL Telegram message ID
 * (resolved only after TDLib emits UpdateMessageSendSucceeded).
 */
data class ConfirmedUpload(
    val chatId: Long,
    val finalMessageId: Long,
    val sizeBytes: Long
)

/**
 * Lightweight descriptor of a message stored in the private Telegram channel.
 * Captions contain ONLY a [CaptionType] marker — never plaintext file names or metadata.
 */
data class ChannelMessage(
    val chatId: Long,
    val messageId: Long,
    val captionType: CaptionType?,
    val timestampSeconds: Long,
    val documentSizeBytes: Long
)

/**
 * Progress event for active uploads and downloads.
 */
data class TransferProgress(
    val transferredBytes: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Caption markers allowed on Telegram messages (strictly no plaintext file names or metadata).
 */
enum class CaptionType(val marker: String) {
    OBJECT("object"),
    JOURNAL("journal"),
    SNAPSHOT("snapshot"),
    HEADER("header");

    companion object {
        fun fromMarker(text: String?): CaptionType? {
            val clean = text?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.marker == clean }
        }
    }
}

/**
 * Typed exception for Telegram FLOOD_WAIT / FLOOD_PREMIUM_WAIT rate limits.
 */
class TelegramFloodWaitException(
    val retryAfterSeconds: Int,
    message: String = "Telegram rate limit: retry after ${retryAfterSeconds}s"
) : Exception(message)
