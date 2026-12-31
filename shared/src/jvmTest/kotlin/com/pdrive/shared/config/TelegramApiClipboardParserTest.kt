package com.pdrive.shared.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TelegramApiClipboardParserTest {

    @Test
    fun `parses labeled api_id and api_hash from noisy Ctrl+A page copy`() {
        val rawPage = """
            Telegram API development tools
            Phone: +919876543210
            App configuration
            App api_id: 24819204
            App api_hash: 0123456789ABCDEF0123456789abcdef
            Test configuration: 149.154.167.40:443
            Copyright 2026
        """.trimIndent()

        val parsed = TelegramApiClipboardParser.parse(rawPage)
        assertTrue(parsed.isComplete)
        assertEquals(24819204, parsed.apiId)
        assertEquals("0123456789abcdef0123456789abcdef", parsed.apiHash)
    }

    @Test
    fun `ignores phone number digits when labeled api_id is present`() {
        val raw = "Contact 9876543210 then api-id = 1234567 and API_HASH: fedcba9876543210fedcba9876543210"
        val parsed = TelegramApiClipboardParser.parse(raw)
        assertTrue(parsed.isComplete)
        assertEquals(1234567, parsed.apiId)
        assertEquals("fedcba9876543210fedcba9876543210", parsed.apiHash)
    }

    @Test
    fun `parses generic unlabeled values`() {
        val parsed = TelegramApiClipboardParser.parse("19283746 aabbccddeeff00112233445566778899")
        assertTrue(parsed.isComplete)
        assertEquals(19283746, parsed.apiId)
        assertEquals("aabbccddeeff00112233445566778899", parsed.apiHash)
    }

    @Test
    fun `returns incomplete for empty or unrelated clipboard text`() {
        val empty = TelegramApiClipboardParser.parse("")
        assertFalse(empty.isComplete)
        assertNull(empty.apiId)
        assertNull(empty.apiHash)

        val unrelated = TelegramApiClipboardParser.parse("Hello CrypDrive world")
        assertFalse(unrelated.isComplete)
        assertNull(unrelated.apiId)
        assertNull(unrelated.apiHash)

        val hashOnly = TelegramApiClipboardParser.parse("0123456789abcdef0123456789abcdef")
        assertFalse(hashOnly.isComplete)
        assertNull(hashOnly.apiId)
        assertEquals("0123456789abcdef0123456789abcdef", hashOnly.apiHash)
    }
}
