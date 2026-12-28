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
    RECENT,
    STARRED,
    TRASH,
    TRANSFERS
}

enum class SortOrder {
    NAME_ASC,
    MODIFIED_DESC,
    SIZE_DESC
}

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
    val sortOrder: SortOrder = SortOrder.NAME_ASC,
    val isGridView: Boolean = false,
    val isDarkTheme: Boolean = true,
    val items: List<Nodes> = emptyList(),
    val recentItems: List<Nodes> = emptyList(),
    val transfers: List<Transfers> = emptyList(),
    val storageUsedBytes: Long = 0L,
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
    private val header: VaultHeader,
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
                searchQuery = ""
            )
        }
        refresh()
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
        refresh()
    }

    fun setSortOrder(order: SortOrder) {
        _state.update { it.copy(sortOrder = order) }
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
        val rawItems = if (current.searchQuery.isNotBlank()) {
            index.searchByName(current.searchQuery.trim())
        } else {
            when (current.section) {
                DriveSection.HOME -> index.listChildren(null)
                DriveSection.FILES -> index.listChildren(current.currentFolderId)
                DriveSection.PHOTOS -> index.listRecent(200L).filter {
                    val mime = it.mime?.lowercase().orEmpty()
                    mime.startsWith("image/") || mime.startsWith("video/")
                }
                DriveSection.RECENT -> index.listRecent(50L)
                DriveSection.STARRED -> index.listStarred()
                DriveSection.TRASH -> index.listTrashed()
                DriveSection.TRANSFERS -> emptyList()
            }
        }

        val sorted = sortItems(rawItems, current.sortOrder)
        _state.update {
            it.copy(
                items = sorted,
                recentItems = index.listRecent(10L),
                transfers = index.listTransfers(),
                storageUsedBytes = index.totalStorageBytes()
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
     * Permanently deletes a trashed node: deletes its Telegram chunk messages first,
     * then publishes a PermanentDeleteNode journal entry.
     */
    suspend fun permanentlyDeleteNode(nodeId: String) {
        val messageIds = index.getMessageIdsForNode(nodeId)
        if (messageIds.isNotEmpty()) {
            gateway.deleteMessages(chatId, messageIds)
        }
        engine.publishAndApplyJournal(
            JournalOperation.PermanentDeleteNode(nodeId = nodeId, deletedMillis = nowProvider())
        )
        refresh()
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

    suspend fun processNextUpload(): TransferOutcome? {
        _state.update { it.copy(isBusy = true, errorMessage = null) }
        return try {
            val outcome = engine.processNextTransfer()
            refresh()
            outcome
        } finally {
            _state.update { it.copy(isBusy = false) }
        }
    }

    suspend fun downloadFile(nodeId: String, destination: File): File {
        _state.update { it.copy(isBusy = true, errorMessage = null) }
        return try {
            engine.downloadFile(nodeId, destination)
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

    private fun sortItems(items: List<Nodes>, order: SortOrder): List<Nodes> {
        val foldersFirst = compareBy<Nodes> { if (it.type == "folder") 0 else 1 }
        return when (order) {
            SortOrder.NAME_ASC -> items.sortedWith(foldersFirst.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            SortOrder.MODIFIED_DESC -> items.sortedWith(foldersFirst.thenByDescending { it.modified })
            SortOrder.SIZE_DESC -> items.sortedWith(foldersFirst.thenByDescending { it.size })
        }
    }
}
