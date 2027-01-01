package com.pdrive.shared.session

import com.pdrive.shared.index.db.Nodes

internal fun classifyFileFilter(node: Nodes): FileTypeFilter {
    if (node.type == "folder") return FileTypeFilter.FOLDERS
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("image/") || ext in IMAGE_EXTS -> FileTypeFilter.IMAGES
        mime.startsWith("video/") || ext in VIDEO_EXTS -> FileTypeFilter.VIDEOS
        mime.startsWith("audio/") || ext in AUDIO_EXTS -> FileTypeFilter.AUDIO
        mime == "application/pdf" || ext == "pdf" -> FileTypeFilter.PDFS
        mime.startsWith("text/") || mime == "application/json" || ext in DOC_EXTS -> FileTypeFilter.DOCUMENTS
        mime.contains("zip") || mime.contains("tar") || mime.contains("rar") || mime.contains("7z") || ext in ARCHIVE_EXTS -> FileTypeFilter.ARCHIVES
        else -> FileTypeFilter.OTHER
    }
}

internal fun computeStorageStats(allNodes: List<Nodes>): StorageDashboardStats {
    val active = allNodes.filter { it.trashed_at == null }
    val trashed = allNodes.filter { it.trashed_at != null }
    val activeFiles = active.filter { it.type == "file" }
    var photoCount = 0
    var videoCount = 0
    val categories = linkedMapOf<FileTypeFilter, Long>()
    for (file in activeFiles) {
        val cat = classifyFileFilter(file)
        if (cat == FileTypeFilter.IMAGES) photoCount++
        if (cat == FileTypeFilter.VIDEOS) videoCount++
        categories[cat] = (categories[cat] ?: 0L) + file.size
    }
    return StorageDashboardStats(
        totalUsedBytes = activeFiles.sumOf { it.size },
        trashBytes = trashed.filter { it.type == "file" }.sumOf { it.size },
        fileCount = activeFiles.size,
        folderCount = active.count { it.type == "folder" },
        photoCount = photoCount,
        videoCount = videoCount,
        trashedCount = trashed.size,
        byCategoryBytes = categories,
        largestFiles = activeFiles.sortedByDescending { it.size }.take(10)
    )
}

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg")
private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp")
private val AUDIO_EXTS = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus")
private val DOC_EXTS = setOf("txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "xml", "log", "rtf", "odt", "kt", "java", "py", "js", "ts", "html", "css")
private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso")
