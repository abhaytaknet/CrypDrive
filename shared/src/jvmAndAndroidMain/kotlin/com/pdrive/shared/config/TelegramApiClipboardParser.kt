package com.pdrive.shared.config

/**
 * Smart parser that extracts a user's own Telegram `api_id` and 32-character hex `api_hash`
 * from copied text (e.g. from `https://my.telegram.org/apps`, even if the user pressed Ctrl+A / Ctrl+C).
 */
data class ParsedApiCredentials(
    val apiId: Int? = null,
    val apiHash: String? = null
) {
    val isComplete: Boolean
        get() = apiId != null && apiId > 0 && !apiHash.isNullOrBlank()
}

object TelegramApiClipboardParser {

    private val LABELED_API_ID = Regex("""(?:api[_\s-]*id)\s*[:=\-]?\s*(\d{5,11})\b""", RegexOption.IGNORE_CASE)
    private val LABELED_API_HASH = Regex("""(?:api[_\s-]*hash)\s*[:=\-]?\s*([a-fA-F0-9]{32})\b""", RegexOption.IGNORE_CASE)
    private val GENERIC_API_ID = Regex("""\b(\d{6,10})\b""")
    private val GENERIC_API_HASH = Regex("""\b([a-fA-F0-9]{32})\b""")

    fun parse(rawText: String?): ParsedApiCredentials {
        if (rawText.isNullOrBlank()) return ParsedApiCredentials()

        val idStr = LABELED_API_ID.find(rawText)?.groupValues?.getOrNull(1)
            ?: GENERIC_API_ID.find(rawText)?.groupValues?.getOrNull(1)
        val hashStr = LABELED_API_HASH.find(rawText)?.groupValues?.getOrNull(1)
            ?: GENERIC_API_HASH.find(rawText)?.groupValues?.getOrNull(1)

        val apiId = idStr?.toIntOrNull()?.takeIf { it > 0 }
        return ParsedApiCredentials(apiId = apiId, apiHash = hashStr?.lowercase())
    }
}
