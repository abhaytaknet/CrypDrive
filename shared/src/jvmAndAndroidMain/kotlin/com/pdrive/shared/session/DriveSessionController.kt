package com.pdrive.shared.session

import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.JournalOperation
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.restore.RebuildStats
import com.pdrive.shared.restore.VaultRestoreService
import com.pdrive.shared.storage.TelegramGateway
import com.pdrive.shared.transfer.EnqueueResult
import com.pdrive.shared.transfer.TransferEngine
import com.pdrive.shared.transfer.TransferOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID

enum class DriveSection {
    HOME,
    FILES,
    PHOTOS,
    VIDEOS,
    RECENT,
    STARRED,
    TRASH,
    TRANSFERS
}

enum class SortOrder {
    NAME_ASC,
    MODIFIED_DESC,
    SIZE_DESC,
    TYPE_ASC
}

enum class FileTypeFilter(val label: String) {
    ALL("All"),
    FOLDERS("Folders"),
    IMAGES("Photos"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    PDFS("PDFs"),
    DOCUMENTS("Docs"),
    ARCHIVES("Archives"),
    OTHER("Other")
}

enum class ModifiedFilter(val label: String) {
    ANY_TIME("Any time"),
    TODAY("Today"),
    LAST_7_DAYS("Last 7 days"),
    LAST_30_DAYS("Last 30 days")
}

data class DownloadTransferItem(
    val id: String,
    val nodeId: String,
    val name: String,
    val destinationPath: String?,
    val doneBytes: Long,
    val totalBytes: Long,
    val state: String, // "downloading", "done", "failed"
    val error: String? = null,
    val startedMillis: Long = System.currentTimeMillis()
)

data class StorageDashboardStats(
    val totalUsedBytes: Long,
    val trashBytes: Long,
    val fileCount: Int,
    val folderCount: Int,
    val photoCount: Int,
    val videoCount: Int,
    val trashedCount: Int,
    val byCategoryBytes: Map<FileTypeFilter, Long>,
    val largestFiles: List<Nodes>
)

data class Breadcrumb(
    val nodeId: String?,
    val label: String
)

data class DriveUiState(
    val isLocked: Boolean = false,
    val section: DriveSection = DriveSection.HOME,
    val currentFolderId: String? = null,
    val breadcrumbs: List<Breadcrumb> = listOf(Breadcrumb(null, "My Drive")),
    val searchQuery: String = "",
    val fileTypeFilter: FileTypeFilter = FileTypeFilter.ALL,
    val modifiedFilter: ModifiedFilter = ModifiedFilter.ANY_TIME,
    val sortOrder: SortOrder = SortOrder.NAME_ASC,
    val sortReversed: Boolean = false,
    val isGridView: Boolean = false,
    val isDarkTheme: Boolean = true,
    val items: List<Nodes> = emptyList(),
    val recentItems: List<Nodes> = emptyList(),
    val availableFolders: List<Nodes> = emptyList(),
    val transfers: List<Transfers> = emptyList(),
    val downloads: List<DownloadTransferItem> = emptyList(),
    val uploadSpeedBytesPerSec: Long = 0L,
    val storageUsedBytes: Long = 0L,
    val storageStats: StorageDashboardStats? = null,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Shared Drive state & use-case controller for both Android (Phase 4) and Windows (Phase 5).
 * Manages navigation, search, sorting, file/folder mutations, 30-day trash purge,
 * transfer queue execution, index rebuild, and 2-minute background auto-lock.
 */
class DriveSessionController(
    private val gateway: TelegramGateway,
    private val index: DriveIndexRepository,
    private val engine: TransferEngine,
    private var header: VaultHeader,
    private var masterKey: VaultMasterKey?,
    private val chatId: Long,
    private val tempDir: File,
    private val autoLockTimeoutMillis: Long = DEFAULT_AUTO_LOCK_MILLIS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow(DriveUiState(isLocked = masterKey == null))
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    private var backgroundedAtMillis: Long? = null

    companion object {
        const val DEFAULT_AUTO_LOCK_MILLIS: Long = 2L * 60L * 1000L // 2 minutes (Blueprint p.6)
        const val TRASH_RETENTION_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L // 30 days (Blueprint p.8)
    }

    init {
        if (masterKey != null) {
            refresh()
        }
    }

    /**
     * Records when the app entered background (for Android 2-minute auto-lock).
     */
    fun onAppBackgrounded() {
        if (!_state.value.isLocked) {
            backgroundedAtMillis = nowProvider()
        }
    }

    /**
     * Checks elapsed background time on foreground resume; locks vault if >= [autoLockTimeoutMillis].
     */
    fun onAppForegrounded(): Boolean {
        val bgAt = backgroundedAtMillis ?: return _state.value.isLocked
        backgroundedAtMillis = null
        if (nowProvider() - bgAt >= autoLockTimeoutMillis) {
            lockVault()
            return true
        }
        return _state.value.isLocked
    }

    fun currentHeader(): VaultHeader = header

    fun currentChatId(): Long = chatId

    /**
     * Returns a fresh defensive copy of the unlocked VaultMasterKey (caller MUST close/zeroize it).
     * Used strictly by user-approved LAN device pairing.
     */
    fun copyMasterKey(): VaultMasterKey? {
        val key = masterKey ?: return null
        val bytes = key.copyBytes()
        return try {
            VaultMasterKey(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /**
     * Immediately locks the vault and zeroizes the in-memory VaultMasterKey.
     */
    fun lockVault() {
        masterKey?.close()
        masterKey = null
        backgroundedAtMillis = null
        _state.update {
            it.copy(
                isLocked = true,
                items = emptyList(),
                recentItems = emptyList(),
                availableFolders = emptyList(),
                statusMessage = "Vault locked"
            )
        }
    }

    /**
     * Restores an unlocked VaultMasterKey after biometric or password authentication.
     */
    fun unlockWithKey(unlockedKey: VaultMasterKey) {
        masterKey?.close()
        masterKey = unlockedKey
        backgroundedAtMillis = null
        _state.update { it.copy(isLocked = false, errorMessage = null, statusMessage = "Vault unlocked") }
        refresh()
    }

    fun selectSection(section: DriveSection) {
        _state.update {
            it.copy(
                section = section,
                searchQuery = "",
                fileTypeFilter = FileTypeFilter.ALL,
                modifiedFilter = ModifiedFilter.ANY_TIME,
                currentFolderId = if (section == DriveSection.FILES || section == DriveSection.HOME) it.currentFolderId else null
            )
        }
        refresh()
    }

    fun openFolder(folderId: String?) {
        val trail = buildBreadcrumbs(folderId)
        _state.update {
            it.copy(
                section = DriveSection.FILES,
                currentFolderId = folderId,
                breadcrumbs = trail,
                searchQuery = "",
                fileTypeFilter = FileTypeFilter.ALL,
                modifiedFilter = ModifiedFilter.ANY_TIME
            )
        }
        refresh()
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
        refresh()
    }

    fun setFileTypeFilter(filter: FileTypeFilter) {
        _state.update { it.copy(fileTypeFilter = filter) }
        refresh()
    }

    fun setModifiedFilter(filter: ModifiedFilter) {
        _state.update { it.copy(modifiedFilter = filter) }
        refresh()
    }

    fun setSortOrder(order: SortOrder) {
        _state.update { it.copy(sortOrder = order) }
        refresh()
    }

    fun toggleSortDirection() {
        _state.update { it.copy(sortReversed = !it.sortReversed) }
        refresh()
    }

    fun toggleGridView() {
        _state.update { it.copy(isGridView = !it.isGridView) }
    }

    fun toggleTheme() {
        _state.update { it.copy(isDarkTheme = !it.isDarkTheme) }
    }

    fun refresh() {
        if (_state.value.isLocked) return
        val current = _state.value
        val allNodes = index.listAllNodes()
        val rawItems = when {
            current.searchQuery.isNotBlank() -> index.searchByName(current.searchQuery.trim())
            // Google Drive behavior: type filter chips on My Drive / Recent scan the ENTIRE Drive
            // so files inside subfolders are always found (never falsely "No videos found").
            current.fileTypeFilter != FileTypeFilter.ALL &&
                (current.section == DriveSection.HOME || current.section == DriveSection.FILES || current.section == DriveSection.RECENT) ->
                allNodes.filter { it.trashed_at == null }
            else -> when (current.section) {
                DriveSection.HOME -> index.listChildren(null)
                DriveSection.FILES -> index.listChildren(current.currentFolderId)
                DriveSection.PHOTOS -> allNodes.filter {
                    it.trashed_at == null && it.type == "file" && classifyFileFilter(it) == FileTypeFilter.IMAGES
                }.sortedByDescending { it.modified }
                DriveSection.VIDEOS -> allNodes.filter {
                    it.trashed_at == null && it.type == "file" && classifyFileFilter(it) == FileTypeFilter.VIDEOS
                }.sortedByDescending { it.modified }
                DriveSection.RECENT -> index.listRecent(50L)
                DriveSection.STARRED -> index.listStarred()
                DriveSection.TRASH -> index.listTrashed()
                DriveSection.TRANSFERS -> emptyList()
            }
        }

        val typeFiltered = if (current.fileTypeFilter == FileTypeFilter.ALL ||
            current.section == DriveSection.PHOTOS ||
            current.section == DriveSection.VIDEOS
        ) {
            rawItems
        } else {
            rawItems.filter { classifyFileFilter(it) == current.fileTypeFilter }
        }

        val filtered = if (current.modifiedFilter == ModifiedFilter.ANY_TIME) {
            typeFiltered
        } else {
            val now = nowProvider()
            val cutoff = when (current.modifiedFilter) {
                ModifiedFilter.TODAY -> now - 24L * 60L * 60L * 1000L
                ModifiedFilter.LAST_7_DAYS -> now - 7L * 24L * 60L * 60L * 1000L
                ModifiedFilter.LAST_30_DAYS -> now - 30L * 24L * 60L * 60L * 1000L
                ModifiedFilter.ANY_TIME -> 0L
            }
            typeFiltered.filter { it.modified >= cutoff }
        }

        val sorted = sortItems(filtered, current.sortOrder, current.sortReversed)
        val stats = computeStorageStats(allNodes)
        _state.update {
            it.copy(
                items = sorted,
                recentItems = index.listRecent(10L),
                availableFolders = index.listAllFolders(),
                transfers = index.listTransfers(),
                storageUsedBytes = stats.totalUsedBytes,
                storageStats = stats
            )
        }
    }

    suspend fun createFolder(name: String, parentId: String? = _state.value.currentFolderId): String {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Folder name cannot be empty" }
        val nodeId = UUID.randomUUID().toString()
        engine.publishAndApplyJournal(
            JournalOperation.CreateFolder(
                nodeId = nodeId,
                parentId = parentId,
                name = clean,
                createdMillis = nowProvider()
            )
        )
        refresh()
        return nodeId
    }

    suspend fun renameNode(nodeId: String, newName: String) {
        val clean = newName.trim()
        require(clean.isNotEmpty()) { "New name cannot be empty" }
        engine.publishAndApplyJournal(
            JournalOperation.RenameNode(nodeId = nodeId, newName = clean, modifiedMillis = nowProvider())
        )
        refresh()
    }

    suspend fun moveNode(nodeId: String, newParentId: String?) {
        require(nodeId != newParentId) { "Cannot move a folder into itself" }
        if (newParentId != null) {
            val subtree = index.collectSubtreeIds(nodeId)
            require(newParentId !in subtree) { "Cannot move a folder into its own subfolder" }
        }
        engine.publishAndApplyJournal(
            JournalOperation.MoveNode(nodeId = nodeId, newParentId = newParentId, modifiedMillis = nowProvider())
        )
        refresh()
    }

    suspend fun setStarred(nodeId: String, starred: Boolean) {
        engine.publishAndApplyJournal(
            JournalOperation.SetStarred(nodeId = nodeId, starred = starred, modifiedMillis = nowProvider())
        )
        refresh()
    }

    suspend fun moveToTrash(nodeId: String) {
        engine.publishAndApplyJournal(
            JournalOperation.TrashNode(nodeId = nodeId, trashedAtMillis = nowProvider())
        )
        refresh()
    }

    suspend fun restoreFromTrash(nodeId: String) {
        engine.publishAndApplyJournal(
            JournalOperation.RestoreNode(nodeId = nodeId, modifiedMillis = nowProvider())
        )
        refresh()
    }

    /**
     * Permanently deletes a trashed node and its entire descendant subtree (if it is a folder):
     * deletes all Telegram chunk messages first, then publishes a PermanentDeleteNode journal entry.
     */
    suspend fun permanentlyDeleteNode(nodeId: String) {
        val subtreeIds = index.collectSubtreeIds(nodeId)
        val messageIds = subtreeIds.flatMap { index.getMessageIdsForNode(it) }.distinct()
        if (messageIds.isNotEmpty()) {
            gateway.deleteMessages(chatId, messageIds)
        }
        engine.publishAndApplyJournal(
            JournalOperation.PermanentDeleteNode(nodeId = nodeId, deletedMillis = nowProvider())
        )
        refresh()
    }

    /**
     * Permanently deletes all items currently in Trash.
     */
    suspend fun emptyTrash(): Int {
        val trashed = index.listTrashed()
        for (node in trashed) {
            permanentlyDeleteNode(node.id)
        }
        return trashed.size
    }

    /**
     * Recursively uploads a local folder preserving its nested subfolder hierarchy in Drive.
     * Returns (createdFolderCount, queuedFileCount).
     */
    suspend fun enqueueFolderUpload(
        rootFolder: File,
        parentId: String? = _state.value.currentFolderId,
        mimeResolver: (File) -> String? = { null }
    ): Pair<Int, Int> {
        require(rootFolder.isDirectory) { "Not a directory: ${rootFolder.name}" }
        val folderIdMap = mutableMapOf<String, String>()
        var createdFolders = 0
        var queuedFiles = 0

        val rootDriveId = createFolder(rootFolder.name, parentId)
        folderIdMap[rootFolder.canonicalPath] = rootDriveId
        createdFolders++

        val entries = rootFolder.walkTopDown().toList().drop(1)
        for (entry in entries) {
            val parentCanonical = entry.parentFile?.canonicalPath ?: continue
            val driveParentId = folderIdMap[parentCanonical] ?: rootDriveId
            if (entry.isDirectory) {
                val createdId = createFolder(entry.name, driveParentId)
                folderIdMap[entry.canonicalPath] = createdId
                createdFolders++
            } else if (entry.isFile && entry.canRead()) {
                enqueueFileUpload(file = entry, parentId = driveParentId, mime = mimeResolver(entry))
                queuedFiles++
            }
        }
        refresh()
        return createdFolders to queuedFiles
    }

    /**
     * Rotates the vault password by re-wrapping the existing VaultMasterKey and pinning a new header.
     * Existing files do NOT need to be re-encrypted or re-uploaded.
     */
    suspend fun changeVaultPassword(newPassword: CharArray): VaultHeader {
        val key = masterKey ?: error("Vault is locked")
        require(newPassword.size >= 12) { "New vault password must be at least 12 characters." }
        val rotated = com.pdrive.shared.crypto.VaultKeyManager.changePassword(
            currentHeader = header,
            masterKey = key,
            newPassword = newPassword
        )
        VaultRestoreService.publishPinnedVaultHeader(gateway, chatId, rotated, tempDir)
        header = rotated
        return rotated
    }

    fun nextWaitingRetryAtMillis(): Long? = engine.nextWaitingRetryAtMillis()

    fun retryTransfer(transferId: String) {
        engine.retryTransfer(transferId)
        refresh()
    }

    fun retryAllFailedTransfers() {
        engine.retryAllFailedTransfers()
        refresh()
    }

    fun getNode(nodeId: String): Nodes? = index.getNode(nodeId)

    fun listChildren(parentId: String?): List<Nodes> = index.listChildren(parentId)

    fun folderSizeSummary(folderId: String): Pair<Int, Long> {
        val subtreeIds = index.collectSubtreeIds(folderId).filter { it != folderId }
        var fileCount = 0
        var totalBytes = 0L
        for (id in subtreeIds) {
            val n = index.getNode(id) ?: continue
            if (n.type == "file" && n.trashed_at == null) {
                fileCount++
                totalBytes += n.size
            }
        }
        return fileCount to totalBytes
    }

    /**
     * Quick local index integrity check: reports total active files, total chunks, and any missing/corrupt chunk references.
     */
    fun verifyIndexIntegrity(): Triple<Int, Int, List<String>> {
        val activeFiles = index.listAllNodes().filter { it.type == "file" && it.trashed_at == null }
        var chunkCount = 0
        val issues = mutableListOf<String>()
        for (file in activeFiles) {
            val version = index.getLatestVersion(file.id)
            if (version == null) {
                issues.add("${file.name}: missing version metadata")
                continue
            }
            val chunks = index.getChunksForVersion(version.id)
            chunkCount += chunks.size
            if (chunks.size != version.chunk_count.toInt()) {
                issues.add("${file.name}: expected ${version.chunk_count} chunk(s), found ${chunks.size}")
            }
        }
        return Triple(activeFiles.size, chunkCount, issues)
    }

    fun pauseTransfer(transferId: String) {
        engine.pauseTransfer(transferId)
        refresh()
    }

    fun resumeTransfer(transferId: String) {
        engine.resumeTransfer(transferId)
        refresh()
    }

    fun pauseAllTransfers() {
        engine.pauseAllTransfers()
        refresh()
    }

    fun resumeAllTransfers() {
        engine.resumeAllTransfers()
        refresh()
    }

    fun resetStuckUploadingTransfers() {
        engine.resetStuckUploadingTransfers()
        refresh()
    }

    fun cancelTransfer(transferId: String) {
        engine.cancelTransfer(transferId)
        refresh()
    }

    fun clearCompletedTransfers() {
        engine.clearCompletedTransfers()
        _state.update { st ->
            st.copy(downloads = st.downloads.filter { it.state == "downloading" })
        }
        refresh()
    }

    suspend fun bulkSetStarred(nodeIds: Collection<String>, starred: Boolean) {
        for (id in nodeIds) {
            setStarred(id, starred)
        }
    }

    suspend fun bulkMove(nodeIds: Collection<String>, newParentId: String?) {
        for (id in nodeIds) {
            runCatching { moveNode(id, newParentId) }
        }
    }

    suspend fun bulkTrash(nodeIds: Collection<String>) {
        for (id in nodeIds) {
            moveToTrash(id)
        }
    }

    suspend fun bulkRestore(nodeIds: Collection<String>) {
        for (id in nodeIds) {
            restoreFromTrash(id)
        }
    }

    suspend fun bulkPermanentlyDelete(nodeIds: Collection<String>) {
        for (id in nodeIds) {
            permanentlyDeleteNode(id)
        }
    }

    fun getNodePathLabel(nodeId: String): String {
        val node = index.getNode(nodeId) ?: return "My Drive"
        val trail = buildBreadcrumbs(node.parent_id)
        return trail.joinToString(" / ") { it.label }
    }

    /**
     * Makes an independent encrypted copy of [nodeId] ("Copy of <name>") in the same folder.
     * Stages into tempDir/copy_staging and cleans up the staging file automatically after upload completes.
     */
    suspend fun duplicateFile(nodeId: String): EnqueueResult {
        val node = index.getNode(nodeId) ?: error("File not found")
        require(node.type == "file") { "Only files can be duplicated directly." }
        val stagingDir = File(tempDir, "copy_staging").also { it.mkdirs() }
        val safeName = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(node.name)
        val stagedFile = com.pdrive.shared.security.PathSanitizer.safeChildFile(
            stagingDir,
            "${UUID.randomUUID()}_$safeName"
        )
        engine.downloadFile(nodeId, stagedFile)
        val result = engine.enqueueUpload(
            sourceFile = stagedFile,
            parentId = node.parent_id,
            targetName = "Copy of ${node.name}",
            mime = node.mime,
            skipIfDuplicate = false
        )
        refresh()
        return result
    }

    /**
     * Downloads and decrypts a small file into memory (capped at [maxBytes]) for in-app preview,
     * deleting the temporary file immediately afterwards.
     */
    suspend fun downloadFileBytes(nodeId: String, maxBytes: Long = 8L * 1024L * 1024L): ByteArray {
        val node = index.getNode(nodeId) ?: error("File not found")
        require(node.type == "file") { "Cannot preview a folder." }
        require(node.size <= maxBytes) { "File is too large for inline preview (${node.size} bytes). Use Download instead." }
        val tmpFile = File(tempDir, "preview_${UUID.randomUUID()}.tmp")
        return try {
            downloadFile(nodeId, tmpFile)
            tmpFile.readBytes()
        } finally {
            tmpFile.delete()
        }
    }

    /**
     * Recursively downloads and decrypts an entire Drive folder (preserving subfolder structure)
     * into [destinationRoot]. Returns (createdFolderCount, downloadedFileCount).
     */
    suspend fun downloadFolder(folderId: String, destinationRoot: File): Pair<Int, Int> {
        val folder = index.getNode(folderId) ?: error("Folder not found")
        require(folder.type == "folder") { "Not a folder" }
        val targetFolder = com.pdrive.shared.security.PathSanitizer.safeChildFile(destinationRoot, folder.name)
        targetFolder.mkdirs()
        return downloadChildrenRecursive(folder.id, targetFolder, initialFolders = 1)
    }

    /**
     * Exports all non-trashed files and folders from My Drive root into [destinationRoot].
     * Returns (createdFolderCount, downloadedFileCount).
     */
    suspend fun exportAllFiles(destinationRoot: File): Pair<Int, Int> {
        destinationRoot.mkdirs()
        return downloadChildrenRecursive(null, destinationRoot, initialFolders = 0)
    }

    private suspend fun downloadChildrenRecursive(
        parentId: String?,
        localDir: File,
        initialFolders: Int
    ): Pair<Int, Int> {
        var folders = initialFolders
        var files = 0
        for (child in index.listChildren(parentId)) {
            if (child.type == "folder") {
                val subDir = com.pdrive.shared.security.PathSanitizer.safeChildFile(localDir, child.name)
                subDir.mkdirs()
                folders++
                val (subF, subFiles) = downloadChildrenRecursive(child.id, subDir, initialFolders = 0)
                folders += subF
                files += subFiles
            } else {
                val targetFile = com.pdrive.shared.security.PathSanitizer.safeChildFile(localDir, child.name)
                downloadFile(child.id, targetFile)
                files++
            }
        }
        return folders to files
    }

    fun getTransfer(transferId: String): Transfers? = index.getTransfer(transferId)

    fun listTransfers(): List<Transfers> = index.listTransfers()

    fun getLatestVersion(nodeId: String) = index.getLatestVersion(nodeId)

    fun createThumbnailService(encryptedCacheDir: File = File(tempDir, "thumb_cache")): com.pdrive.shared.media.EncryptedThumbnailService? {
        val key = masterKey ?: return null
        return com.pdrive.shared.media.EncryptedThumbnailService(
            masterKey = key,
            vaultId = header.vaultId,
            encryptedCacheDir = encryptedCacheDir
        )
    }

    /**
     * Purges all items that have been in Trash for >= 30 days (Blueprint p.8).
     */
    suspend fun purgeExpiredTrash(): Int {
        val cutoff = nowProvider() - TRASH_RETENTION_MILLIS
        val expired = index.listExpiredTrashed(cutoff)
        for (node in expired) {
            permanentlyDeleteNode(node.id)
        }
        return expired.size
    }

    suspend fun enqueueFileUpload(
        file: File,
        parentId: String? = _state.value.currentFolderId,
        mime: String? = null
    ): EnqueueResult {
        val result = engine.enqueueUpload(sourceFile = file, parentId = parentId, mime = mime)
        refresh()
        return result
    }

    suspend fun processNextUpload(
        onProgress: (transferId: String, progress: com.pdrive.shared.storage.TransferProgress) -> Unit = { _, _ -> }
    ): TransferOutcome? {
        _state.update { it.copy(isBusy = true, errorMessage = null) }
        var lastRefreshMs = 0L
        var lastSpeedSampleMs = nowProvider()
        var lastSpeedBytes = 0L
        return try {
            val outcome = engine.processNextTransfer(onProgress = { id, prog ->
                val now = nowProvider()
                val elapsed = now - lastSpeedSampleMs
                if (elapsed >= 400L) {
                    val deltaBytes = (prog.transferredBytes - lastSpeedBytes).coerceAtLeast(0L)
                    val speed = (deltaBytes * 1000L) / elapsed.coerceAtLeast(1L)
                    lastSpeedSampleMs = now
                    lastSpeedBytes = prog.transferredBytes
                    _state.update { it.copy(uploadSpeedBytesPerSec = speed) }
                }
                if (now - lastRefreshMs >= 300L || prog.transferredBytes >= prog.totalBytes) {
                    lastRefreshMs = now
                    refresh()
                }
                onProgress(id, prog)
            })
            if (outcome is TransferOutcome.Completed) {
                cleanupCopyStagingIfOwned(outcome.transferId)
            }
            refresh()
            outcome
        } finally {
            _state.update { it.copy(isBusy = false, uploadSpeedBytesPerSec = 0L) }
        }
    }

    private fun cleanupCopyStagingIfOwned(transferId: String) {
        val transfer = index.getTransfer(transferId) ?: return
        val copyRoot = File(tempDir, "copy_staging").canonicalFile
        runCatching {
            val src = File(transfer.source).canonicalFile
            if (src.path.startsWith(copyRoot.path + File.separator) && src.exists()) {
                src.delete()
            }
        }
    }

    suspend fun downloadFile(nodeId: String, destination: File): File {
        val node = index.getNode(nodeId)
        val dlId = UUID.randomUUID().toString()
        val item = DownloadTransferItem(
            id = dlId,
            nodeId = nodeId,
            name = node?.name ?: destination.name,
            destinationPath = destination.absolutePath,
            doneBytes = 0L,
            totalBytes = node?.size ?: 0L,
            state = "downloading",
            startedMillis = nowProvider()
        )
        _state.update { it.copy(isBusy = true, errorMessage = null, downloads = listOf(item) + it.downloads) }
        var lastUpdateMs = 0L
        return try {
            val result = engine.downloadFile(nodeId, destination) { prog ->
                val now = nowProvider()
                if (now - lastUpdateMs >= 250L || prog.transferredBytes >= prog.totalBytes) {
                    lastUpdateMs = now
                    _state.update { st ->
                        st.copy(
                            downloads = st.downloads.map { d ->
                                if (d.id == dlId) d.copy(doneBytes = prog.transferredBytes, totalBytes = prog.totalBytes) else d
                            }
                        )
                    }
                }
            }
            _state.update { st ->
                st.copy(
                    downloads = st.downloads.map { d ->
                        if (d.id == dlId) d.copy(doneBytes = result.length(), totalBytes = result.length(), state = "done") else d
                    }
                )
            }
            result
        } catch (e: Exception) {
            _state.update { st ->
                st.copy(
                    downloads = st.downloads.map { d ->
                        if (d.id == dlId) d.copy(state = "failed", error = e.message ?: "Download failed") else d
                    }
                )
            }
            throw e
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    suspend fun syncChannel(): Int {
        _state.update { it.copy(isBusy = true, errorMessage = null) }
        return try {
            val count = engine.syncJournalFromChannel()
            refresh()
            count
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    suspend fun rebuildIndex(): RebuildStats {
        val key = masterKey ?: error("Vault is locked")
        _state.update { it.copy(isBusy = true, errorMessage = null) }
        return try {
            val stats = VaultRestoreService.rebuildIndex(
                gateway = gateway,
                chatId = chatId,
                masterKey = key,
                vaultId = header.vaultId,
                index = index,
                tempDir = tempDir
            )
            refresh()
            stats
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    fun createCameraBackupManager(): com.pdrive.shared.media.CameraBackupManager? {
        val key = masterKey ?: return null
        return com.pdrive.shared.media.CameraBackupManager(
            index = index,
            engine = engine,
            masterKey = key,
            vaultId = header.vaultId
        )
    }

    fun createMediaStreamSource(): com.pdrive.shared.media.EncryptedMediaStreamSource? {
        val key = masterKey ?: return null
        return com.pdrive.shared.media.EncryptedMediaStreamSource(
            gateway = gateway,
            index = index,
            masterKey = key,
            chatId = chatId,
            encryptedChunkCacheDir = File(tempDir, "stream_cache")
        )
    }

    private fun buildBreadcrumbs(folderId: String?): List<Breadcrumb> {
        val chain = mutableListOf<Breadcrumb>()
        var cursor = folderId
        val visited = mutableSetOf<String>()
        while (cursor != null && visited.add(cursor)) {
            val node = index.getNode(cursor) ?: break
            chain.add(Breadcrumb(node.id, node.name))
            cursor = node.parent_id
        }
        chain.add(Breadcrumb(null, "My Drive"))
        return chain.reversed()
    }

    private fun sortItems(items: List<Nodes>, order: SortOrder, reversed: Boolean): List<Nodes> {
        val foldersFirst = compareBy<Nodes> { if (it.type == "folder") 0 else 1 }
        val itemComparator = when (order) {
            SortOrder.NAME_ASC -> compareBy<Nodes, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
            SortOrder.MODIFIED_DESC -> compareByDescending<Nodes> { it.modified }
            SortOrder.SIZE_DESC -> compareByDescending<Nodes> { it.size }
            SortOrder.TYPE_ASC -> compareBy<Nodes, String>(String.CASE_INSENSITIVE_ORDER) {
                it.name.substringAfterLast('.', "")
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        val effective = if (reversed) itemComparator.reversed() else itemComparator
        return items.sortedWith(foldersFirst.then(effective))
    }

    fun classifyFileFilter(node: Nodes): FileTypeFilter {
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

    private fun computeStorageStats(allNodes: List<Nodes>): StorageDashboardStats {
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
}

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg")
private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp")
private val AUDIO_EXTS = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus")
private val DOC_EXTS = setOf("txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "xml", "log", "rtf", "odt", "kt", "java", "py", "js", "ts", "html", "css")
private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso")
