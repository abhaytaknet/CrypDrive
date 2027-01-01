package com.pdrive.desktop

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LinuxSessionFileTest {
    @Test
    fun `migration preserves legacy on failure and encrypted sessions require keyring`(@TempDir root: File) {
        val legacy = File(root, "session_config.json").apply { writeText("PRIVATE_DEMO_SESSION") }
        val locked = LinuxSessionFile(root) { _, _, _ -> error("locked") }
        assertThrows(IllegalStateException::class.java) { locked.load() }
        assertTrue(legacy.exists())
        val keys = mutableMapOf<String, ByteArray>()
        val store = LinuxSessionFile(root) { op, id, bytes ->
            when (op) {
                "store" -> { keys[id] = bytes!!.copyOf(); byteArrayOf() }
                "lookup" -> keys.getValue(id).copyOf()
                else -> { keys.remove(id); byteArrayOf() }
            }
        }
        assertEquals("PRIVATE_DEMO_SESSION", String(store.load()!!))
        assertFalse(legacy.exists())
        val encrypted = File(root, "session_config.enc")
        assertFalse(encrypted.readText().contains("PRIVATE_DEMO_SESSION"))
        store.save("UPDATED".toByteArray())
        assertThrows(IllegalStateException::class.java) { locked.save("bad".toByteArray()) }
        assertEquals("UPDATED", String(store.load()!!))
        store.clear()
        assertTrue(keys.isEmpty())
        assertNull(store.load())
    }
}
