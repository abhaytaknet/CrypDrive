package com.pdrive.shared.storage

import java.io.File
import java.nio.file.Files

/** Only rebuildable caches. Never remove staged uploads, exports or active temp files. */
object DriveCache {
    private fun files(base: File) = sequence {
        val root = base.canonicalFile
        for (name in listOf("tdlib-files", "thumb_cache", "tmp/thumb_cache", "tmp/stream_cache")) {
            val dir = File(root, name)
            if (!dir.isDirectory || dir.canonicalFile != dir) continue
            yieldAll(dir.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
                .filter { !Files.isSymbolicLink(it.toPath()) && it.isFile })
        }
    }

    fun size(base: File) = files(base).sumOf { it.length() }

    fun clear(base: File) = files(base).sumOf {
        val bytes = it.length()
        if (it.delete()) bytes else 0L
    }
}
