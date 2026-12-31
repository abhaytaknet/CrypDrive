package com.pdrive.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.shared.crypto.RecoveryCode
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.session.DownloadTransferItem
import com.pdrive.shared.session.DriveSection
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.session.DriveUiState
import com.pdrive.shared.session.FileTypeFilter
import com.pdrive.shared.session.ModifiedFilter
import com.pdrive.shared.session.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.text.DateFormat
import java.util.Date

/**
 * Clean Light-Mode-only Google Drive palette for CrypDrive Windows.
 */
val DesktopLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    error = Color(0xFFDC2626),
    onError = Color.White
)

@Composable
fun DesktopRecoveryCodeScreen(
    recoveryCode: RecoveryCode,
    onVerified: () -> Unit
) {
    val displayString = remember(recoveryCode) { recoveryCode.toDisplayString() }
    val groups = remember(displayString) { displayString.split("-") }
    val checkIndices = remember(groups) {
        val pool = (1..groups.size).shuffled()
        listOf(pool[0], pool[1]).sorted()
    }
    var firstInput by remember { mutableStateOf("") }
    var secondInput by remember { mutableStateOf("") }
    var acknowledged by remember { mutableStateOf(false) }
    var verifyError by remember { mutableStateOf<String?>(null) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("Save Your Paper Recovery Code", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = "This is shown ONCE. If you forget your vault password, this code is the ONLY way to recover your files. Write it down on paper and keep it offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(displayString, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { copyToClipboard(displayString) }) { Text("Copy once") }
                                Text(
                                    text = "11 groups (numbered 1 to ${groups.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                            }
                        }
                    }
                    Text("To confirm you saved it, type group #${checkIndices[0]} and group #${checkIndices[1]}:", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(value = firstInput, onValueChange = { firstInput = it; verifyError = null }, label = { Text("Group #${checkIndices[0]}") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = secondInput, onValueChange = { secondInput = it; verifyError = null }, label = { Text("Group #${checkIndices[1]}") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
                        Text("I have written down this recovery code safely.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (!verifyError.isNullOrBlank()) {
                        Text(verifyError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        enabled = acknowledged && firstInput.isNotBlank() && secondInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        onClick = {
                            val ok = recoveryCode.verifyGroups(mapOf(checkIndices[0] to firstInput.trim(), checkIndices[1] to secondInput.trim()))
                            if (ok) onVerified() else verifyError = "Entered groups do not match. Check group #${checkIndices[0]} and #${checkIndices[1]} carefully."
                        }
                    ) { Text("Confirm & Open CrypDrive") }
                }
            }
        }
    }
}

@Composable
fun DesktopVaultLockScreen(
    canUseDpapi: Boolean,
    authStatusLabel: String?,
    errorMessage: String?,
    onDpapiUnlock: () -> Unit,
    onPasswordUnlock: (password: CharArray, rememberDevice: Boolean) -> Unit,
    onRecoveryUnlock: (recoveryCode: String, rememberDevice: Boolean) -> Unit,
    onSignOut: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var recoveryInput by remember { mutableStateOf("") }
    var useRecovery by remember { mutableStateOf(false) }
    var rememberDevice by remember { mutableStateOf(true) }
    var confirmSignOut by remember { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    DesktopBrandAssets.windowIconBitmap?.let { logo ->
                        Image(bitmap = logo, contentDescription = "CrypDrive logo", modifier = Modifier.size(60.dp))
                    }
                    Text("CrypDrive Vault Locked", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Unlock with Windows auto-key, your vault password, or your paper recovery code.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!authStatusLabel.isNullOrBlank()) {
                        Text("Telegram: $authStatusLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!errorMessage.isNullOrBlank()) {
                        Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (canUseDpapi) {
                        Button(onClick = onDpapiUnlock, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                            Text("Unlock with Windows Key")
                        }
                        HorizontalDivider()
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useRecovery, onCheckedChange = { useRecovery = it })
                        Text("Use Paper Recovery Code instead", style = MaterialTheme.typography.bodySmall)
                    }
                    if (useRecovery) {
                        OutlinedTextField(value = recoveryInput, onValueChange = { recoveryInput = it }, label = { Text("Paper Recovery Code") }, modifier = Modifier.fillMaxWidth())
                    } else {
                        OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Vault Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberDevice, onCheckedChange = { rememberDevice = it })
                        Text("Auto-open on this PC (Windows DPAPI)", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        enabled = if (useRecovery) recoveryInput.isNotBlank() else password.isNotBlank(),
                        onClick = {
                            if (useRecovery) {
                                val rec = recoveryInput.trim()
                                recoveryInput = ""
                                onRecoveryUnlock(rec, rememberDevice)
                            } else {
                                val chars = password.toCharArray()
                                password = ""
                                onPasswordUnlock(chars, rememberDevice)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) { Text("Unlock Vault") }
                    TextButton(onClick = { confirmSignOut = true }) {
                        Text("Switch Account / Reset Local Data", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign Out & Reset Local Session?") },
            text = { Text("This logs out of Telegram on this PC and clears local cache & saved keys. Your encrypted files remain completely safe in your private Telegram channel.") },
            confirmButton = {
                Button(colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), onClick = { confirmSignOut = false; onSignOut() }) {
                    Text("Sign Out & Reset")
                }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun DriveDesktopWorkspace(
    state: DriveUiState,
    isDragHovering: Boolean,
    hasDpapiKey: Boolean,
    requirePasswordOnOpen: Boolean,
    minimizeToTrayOnClose: Boolean,
    canNavigateBack: Boolean,
    canNavigateForward: Boolean,
    authStatusLabel: String?,
    accountDisplayName: String,
    telegramAccountName: String,
    telegramUsername: String,
    hasCustomAccountName: Boolean,
    onUpdateCustomAccountName: (String?) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onCheckForUpdates: () -> Unit,
    statusBanner: String?,
    onDismissBanner: () -> Unit,
    onSelectSection: (DriveSection) -> Unit,
    onOpenFolder: (String?) -> Unit,
    onNavigateBack: () -> Unit,
    onNavigateForward: () -> Unit,
    onSearchChange: (String) -> Unit,
    onFilterChange: (FileTypeFilter) -> Unit,
    onModifiedFilterChange: (ModifiedFilter) -> Unit,
    onSortChange: (SortOrder) -> Unit,
    onToggleSortDirection: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleRequirePasswordOnOpen: (Boolean) -> Unit,
    onToggleMinimizeToTrayOnClose: (Boolean) -> Unit,
    onCreateFolder: (String) -> Unit,
    onPickUploadFiles: () -> Unit,
    onPickUploadFolder: () -> Unit,
    onPasteFromClipboard: () -> Unit,
    onDownloadNode: (Nodes) -> Unit,
    onDownloadFolder: (Nodes) -> Unit,
    onDownloadSelected: (List<Nodes>) -> Unit,
    onExportAllFiles: () -> Unit,
    onDuplicateNode: (Nodes) -> Unit,
    onStreamNode: (Nodes) -> Unit,
    onLoadPreviewBytes: suspend (Nodes) -> ByteArray,
    onLoadThumbnail: suspend (Nodes) -> ImageBitmap?,
    onGetNodePath: (String) -> String,
    onGetChunkCount: (String) -> Int,
    onGetFolderSummary: (String) -> Pair<Int, Long>,
    onRenameNode: (Nodes, String) -> Unit,
    onMoveNodes: (List<Nodes>, String?) -> Unit,
    onSetNodesStarred: (List<Nodes>, Boolean) -> Unit,
    onTrashNodes: (List<Nodes>) -> Unit,
    onRestoreNodes: (List<Nodes>) -> Unit,
    onDeleteNodesForever: (List<Nodes>) -> Unit,
    onPurgeExpiredTrash: () -> Unit,
    onEmptyTrash: () -> Unit,
    onProcessQueueNow: () -> Unit,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onPauseAllTransfers: () -> Unit,
    onResumeAllTransfers: () -> Unit,
    onRetryTransfer: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onCancelTransfer: (String) -> Unit,
    onClearCompletedTransfers: () -> Unit,
    onRevealInExplorer: (String) -> Unit,
    localCacheBytes: Long,
    onClearLocalCache: () -> Unit,
    onOpenDataFolder: () -> Unit,
    onVerifyIntegrity: () -> Unit,
    onSyncChannel: () -> Unit,
    onRebuildIndex: () -> Unit,
    onChangeVaultPassword: (CharArray) -> Unit,
    onLinkMobileDevice: () -> Unit,
    onSignOut: () -> Unit,
    onLockNow: () -> Unit
) {
    var showNewMenu by remember { mutableStateOf(false) }
    var showCanvasMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showEditAccountDialog by remember { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }
    var showShortcutsDialog by remember { mutableStateOf(false) }
    var showDetailsPanel by remember { mutableStateOf(false) }
    var showModifiedMenu by remember { mutableStateOf(false) }
    var floatingTransfersExpanded by remember { mutableStateOf(true) }
    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var deleteConfirmTargets by remember { mutableStateOf<List<Nodes>?>(null) }
    var moveTargets by remember { mutableStateOf<List<Nodes>?>(null) }
    var renameTarget by remember { mutableStateOf<Nodes?>(null) }
    var infoTarget by remember { mutableStateOf<Nodes?>(null) }
    var previewTarget by remember { mutableStateOf<Nodes?>(null) }
    var isSearchFocused by remember { mutableStateOf(false) }

    val selectedIds = remember { mutableStateListOf<String>() }
    val searchFocusRequester = remember { FocusRequester() }

    val anyDialogOpen = showNewFolderDialog || showSettingsDialog || showAboutDialog || showEditAccountDialog ||
        showStorageDialog || showShortcutsDialog || showChangePasswordDialog || confirmEmptyTrash || confirmSignOut ||
        deleteConfirmTargets != null || moveTargets != null || renameTarget != null ||
        infoTarget != null || previewTarget != null

    LaunchedEffect(state.section, state.currentFolderId) {
        selectedIds.clear()
    }
    val visibleIdSet = remember(state.items) { state.items.map { it.id }.toSet() }
    val selectedNodes = remember(state.items, selectedIds.toList()) {
        state.items.filter { it.id in selectedIds }
    }
    val previewableList = remember(state.items) {
        state.items.filter { isImagePreviewable(it) || isTextPreviewable(it) }
    }

    val activeUpload = state.transfers.firstOrNull { it.state == "uploading" }
    val queuedCount = state.transfers.count { it.state == "queued" || it.state == "waiting" }
    val pausedCount = state.transfers.count { it.state == "paused" }
    val activeDownloadCount = state.downloads.count { it.state == "downloading" }
    val activeTransfersBadge = state.transfers.count { it.state != "done" } + activeDownloadCount

    fun openNodeAction(node: Nodes) {
        if (node.trashed_at != null) {
            if (node.id in selectedIds) selectedIds.remove(node.id) else selectedIds.add(node.id)
            return
        }
        when {
            node.type == "folder" -> onOpenFolder(node.id)
            isStreamableMedia(node) -> onStreamNode(node)
            isImagePreviewable(node) || isTextPreviewable(node) -> previewTarget = node
            else -> onDownloadNode(node)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && !anyDialogOpen) {
                    val typingInSearch = isSearchFocused
                    when {
                        event.isCtrlPressed && event.isShiftPressed && event.key == Key.U -> { onPickUploadFolder(); true }
                        event.isCtrlPressed && event.key == Key.U -> { onPickUploadFiles(); true }
                        event.isCtrlPressed && event.isShiftPressed && event.key == Key.N -> { showNewFolderDialog = true; true }
                        event.isCtrlPressed && event.key == Key.F -> { runCatching { searchFocusRequester.requestFocus() }; true }
                        event.isCtrlPressed && event.key == Key.L -> { onLockNow(); true }
                        event.key == Key.F5 -> { onSyncChannel(); true }
                        // Skip text-editing shortcuts while typing inside the Search box!
                        !typingInSearch && event.isCtrlPressed && event.key == Key.V -> { onPasteFromClipboard(); true }
                        !typingInSearch && event.isCtrlPressed && event.key == Key.A && state.section != DriveSection.TRANSFERS -> {
                            selectedIds.clear(); selectedIds.addAll(state.items.map { it.id }); true
                        }
                        !typingInSearch && event.key == Key.F2 && selectedNodes.size == 1 -> { renameTarget = selectedNodes.first(); true }
                        !typingInSearch && event.key == Key.Delete && selectedNodes.isNotEmpty() -> {
                            if (state.section == DriveSection.TRASH) deleteConfirmTargets = selectedNodes
                            else { onTrashNodes(selectedNodes); selectedIds.clear() }
                            true
                        }
                        event.key == Key.Escape -> {
                            when {
                                selectedIds.isNotEmpty() -> { selectedIds.clear(); true }
                                state.searchQuery.isNotEmpty() -> { onSearchChange(""); true }
                                else -> false
                            }
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxSize()) {
                // Soft slate sidebar
                Column(
                    modifier = Modifier
                        .width(244.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DesktopBrandAssets.windowIconBitmap?.let { logo ->
                            Image(bitmap = logo, contentDescription = "CrypDrive logo", modifier = Modifier.size(34.dp))
                        }
                        Column {
                            Text("CrypDrive", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text(
                                text = authStatusLabel?.let { if (it == "Ready") "Connected" else it } ?: "Offline",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (authStatusLabel == "Ready") Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Linked Telegram account chip (default = Telegram name; click to rename)
                    val initials = remember(accountDisplayName) {
                        accountDisplayName.split(" ").filter { it.isNotBlank() }.take(2)
                            .mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString("").ifBlank { "CD" }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().clickable { showEditAccountDialog = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(30.dp).background(MaterialTheme.colorScheme.primaryContainer, androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(initials, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    accountDisplayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (telegramUsername.isNotBlank()) "@$telegramUsername" else "Telegram linked • Rename",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Box {
                        Button(
                            onClick = { showNewMenu = true },
                            modifier = Modifier.fillMaxWidth().height(42.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("+  New / Upload", fontWeight = FontWeight.SemiBold)
                        }
                        DropdownMenu(expanded = showNewMenu, onDismissRequest = { showNewMenu = false }) {
                            DropdownMenuItem(text = { Text("Upload files… (Ctrl+U)") }, onClick = { showNewMenu = false; onPickUploadFiles() })
                            DropdownMenuItem(text = { Text("Upload folder… (Ctrl+Shift+U)") }, onClick = { showNewMenu = false; onPickUploadFolder() })
                            DropdownMenuItem(text = { Text("Paste files (Ctrl+V)") }, onClick = { showNewMenu = false; onPasteFromClipboard() })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("New folder (Ctrl+Shift+N)") }, onClick = { showNewMenu = false; showNewFolderDialog = true })
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    SidebarNavItem("My Drive", CrypIcon.DRIVE, state.section == DriveSection.FILES || state.section == DriveSection.HOME) { onSelectSection(DriveSection.FILES) }
                    SidebarNavItem("Recent", CrypIcon.RECENT, state.section == DriveSection.RECENT) { onSelectSection(DriveSection.RECENT) }
                    SidebarNavItem("Starred", CrypIcon.STARRED, state.section == DriveSection.STARRED) { onSelectSection(DriveSection.STARRED) }
                    SidebarNavItem("Trash", CrypIcon.TRASH, state.section == DriveSection.TRASH, badgeCount = state.storageStats?.trashedCount?.takeIf { it > 0 }) { onSelectSection(DriveSection.TRASH) }
                    SidebarNavItem("Transfers", CrypIcon.TRANSFERS, state.section == DriveSection.TRANSFERS, badgeCount = activeTransfersBadge.takeIf { it > 0 }) { onSelectSection(DriveSection.TRANSFERS) }

                    Spacer(Modifier.weight(1f))

                    // Mini live transfer widget whenever uploads/paused items exist
                    if (activeUpload != null || queuedCount > 0 || pausedCount > 0) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().clickable { onSelectSection(DriveSection.TRANSFERS) }
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                if (activeUpload != null) {
                                    val prog = if (activeUpload.total_bytes > 0L) (activeUpload.done_bytes.toFloat() / activeUpload.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                                    Text(
                                        text = "Uploading ${(prog * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(activeUpload.target_name ?: "file", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth())
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = if (state.uploadSpeedBytesPerSec > 0L) "${formatDesktopBytes(state.uploadSpeedBytesPerSec)}/s" else "$queuedCount queued",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        TextButton(onClick = onPauseAllTransfers, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                            Text("Pause", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                } else {
                                    Text(
                                        text = if (pausedCount > 0) "$pausedCount paused" else "$queuedCount queued",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    TextButton(onClick = onResumeAllTransfers, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                        Text("Resume All", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }

                    // Storage summary card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().clickable { showStorageDialog = true }
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Encrypted Storage", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                Text("›", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(formatDesktopBytes(state.storageUsedBytes), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text(
                                "${state.storageStats?.fileCount ?: 0} files • ${state.storageStats?.folderCount ?: 0} folders",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    OutlinedButton(
                        onClick = onLinkMobileDevice,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        DesktopVectorIcon(CrypIcon.QR, MaterialTheme.colorScheme.primary, size = 15.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Link Device (QR)", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { showSettingsDialog = true },
                            modifier = Modifier.weight(1f).height(38.dp),
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            DesktopVectorIcon(CrypIcon.SETTINGS, MaterialTheme.colorScheme.onSurfaceVariant, size = 14.dp)
                            Spacer(Modifier.width(5.dp))
                            Text("Settings", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onLockNow,
                            modifier = Modifier.weight(0.75f).height(38.dp),
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            DesktopVectorIcon(CrypIcon.LOCK, MaterialTheme.colorScheme.onSurfaceVariant, size = 14.dp)
                            Spacer(Modifier.width(5.dp))
                            Text("Lock", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }

                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Main white workspace
                Column(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surface)) {
                    // Uniform 40.dp aligned header toolbar
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f).height(40.dp),
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (isSearchFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                DesktopVectorIcon(CrypIcon.SEARCH, MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (state.searchQuery.isEmpty()) {
                                        Text(
                                            "Search in CrypDrive (Ctrl+F)",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                    BasicTextField(
                                        value = state.searchQuery,
                                        onValueChange = onSearchChange,
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(searchFocusRequester)
                                            .onFocusChanged { isSearchFocused = it.isFocused }
                                    )
                                }
                                if (state.searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { onSearchChange("") }, modifier = Modifier.size(26.dp)) {
                                        DesktopVectorIcon(CrypIcon.CLOSE, MaterialTheme.colorScheme.onSurfaceVariant, size = 13.dp)
                                    }
                                }
                            }
                        }

                        Button(
                            onClick = onPickUploadFiles,
                            modifier = Modifier.height(40.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                        ) {
                            DesktopVectorIcon(CrypIcon.UPLOAD, Color.White, size = 15.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Upload", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = onToggleGrid,
                            modifier = Modifier.height(40.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 0.dp)
                        ) {
                            DesktopVectorIcon(
                                if (state.isGridView) CrypIcon.LIST else CrypIcon.GRID,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 16.dp
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(if (state.isGridView) "List" else "Grid", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }

                        Box {
                            OutlinedButton(
                                onClick = { showSortMenu = true },
                                modifier = Modifier.height(40.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    text = when (state.sortOrder) {
                                        SortOrder.NAME_ASC -> "Name"
                                        SortOrder.MODIFIED_DESC -> "Date"
                                        SortOrder.SIZE_DESC -> "Size"
                                        SortOrder.TYPE_ASC -> "Type"
                                    } + if (state.sortReversed) " ↓" else " ↑",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1
                                )
                            }
                            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                DropdownMenuItem(text = { Text("Name") }, onClick = { showSortMenu = false; onSortChange(SortOrder.NAME_ASC) })
                                DropdownMenuItem(text = { Text("Last modified") }, onClick = { showSortMenu = false; onSortChange(SortOrder.MODIFIED_DESC) })
                                DropdownMenuItem(text = { Text("Size") }, onClick = { showSortMenu = false; onSortChange(SortOrder.SIZE_DESC) })
                                DropdownMenuItem(text = { Text("File type") }, onClick = { showSortMenu = false; onSortChange(SortOrder.TYPE_ASC) })
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(if (state.sortReversed) "Order: Descending ↓" else "Order: Ascending ↑") },
                                    onClick = { showSortMenu = false; onToggleSortDirection() }
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onSyncChannel,
                            modifier = Modifier.size(40.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            DesktopVectorIcon(CrypIcon.SYNC, MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
                        }

                        OutlinedButton(
                            onClick = { showDetailsPanel = !showDetailsPanel },
                            modifier = Modifier.size(40.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (showDetailsPanel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                            colors = if (showDetailsPanel) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            DesktopVectorIcon(
                                CrypIcon.INFO,
                                if (showDetailsPanel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 16.dp
                            )
                        }

                        OutlinedButton(
                            onClick = { showShortcutsDialog = true },
                            modifier = Modifier.size(40.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            DesktopVectorIcon(CrypIcon.HELP, MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
                        }
                    }

                    // Filter chips + Google Drive Modified date dropdown
                    val showTypeChips = state.section != DriveSection.TRANSFERS &&
                        (state.searchQuery.isNotBlank() ||
                            (state.section != DriveSection.PHOTOS && state.section != DriveSection.VIDEOS))
                    if (showTypeChips) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = state.fileTypeFilter == filter,
                                    onClick = { onFilterChange(filter) },
                                    modifier = Modifier.height(32.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Box {
                                FilterChip(
                                    selected = state.modifiedFilter != ModifiedFilter.ANY_TIME,
                                    onClick = { showModifiedMenu = true },
                                    modifier = Modifier.height(32.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    label = { Text("${state.modifiedFilter.label} ▾", style = MaterialTheme.typography.labelSmall) }
                                )
                                DropdownMenu(expanded = showModifiedMenu, onDismissRequest = { showModifiedMenu = false }) {
                                    ModifiedFilter.entries.forEach { mf ->
                                        DropdownMenuItem(
                                            text = { Text(mf.label) },
                                            onClick = { showModifiedMenu = false; onModifiedFilterChange(mf) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.isBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    // Sticky bulk action bar with total selected size
                    if (selectedNodes.isNotEmpty()) {
                        val selectedBytes = selectedNodes.filter { it.type == "file" }.sumOf { it.size }
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${selectedNodes.size} selected" + if (selectedBytes > 0L) " • ${formatDesktopBytes(selectedBytes)}" else "",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                TextButton(onClick = { selectedIds.clear(); selectedIds.addAll(visibleIdSet) }) { Text("Select All") }
                                if (state.section == DriveSection.TRASH) {
                                    OutlinedButton(onClick = { onRestoreNodes(selectedNodes); selectedIds.clear() }) { Text("Restore") }
                                    OutlinedButton(onClick = { deleteConfirmTargets = selectedNodes }) { Text("Delete Forever", color = MaterialTheme.colorScheme.error) }
                                } else {
                                    OutlinedButton(onClick = { onDownloadSelected(selectedNodes) }) { Text("Download…") }
                                    OutlinedButton(onClick = { onSetNodesStarred(selectedNodes, true); selectedIds.clear() }) { Text("Star") }
                                    OutlinedButton(onClick = { onSetNodesStarred(selectedNodes, false); selectedIds.clear() }) { Text("Unstar") }
                                    OutlinedButton(onClick = { moveTargets = selectedNodes }) { Text("Move…") }
                                    OutlinedButton(onClick = { onTrashNodes(selectedNodes); selectedIds.clear() }) { Text("Trash", color = MaterialTheme.colorScheme.error) }
                                }
                                TextButton(onClick = { selectedIds.clear() }) { Text("Clear") }
                            }
                        }
                    }

                    // Breadcrumbs / Section title + Back/Forward + inline summary
                    val sectionTotalBytes = remember(state.items) { state.items.filter { it.type == "file" }.sumOf { it.size } }
                    val isGlobalTypeFilter = state.searchQuery.isBlank() &&
                        state.fileTypeFilter != FileTypeFilter.ALL &&
                        (state.section == DriveSection.HOME || state.section == DriveSection.FILES || state.section == DriveSection.RECENT)
                    val showLocationColumn = state.searchQuery.isNotBlank() ||
                        isGlobalTypeFilter ||
                        state.section == DriveSection.PHOTOS ||
                        state.section == DriveSection.VIDEOS ||
                        state.section == DriveSection.RECENT ||
                        state.section == DriveSection.STARRED ||
                        state.section == DriveSection.TRASH

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).heightIn(min = 38.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (state.searchQuery.isNotBlank()) {
                            Text(
                                text = "Search results for \"${state.searchQuery}\" (${state.items.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        } else if (isGlobalTypeFilter) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                IconButton(onClick = { onFilterChange(FileTypeFilter.ALL) }, modifier = Modifier.size(30.dp)) {
                                    DesktopVectorIcon(CrypIcon.BACK, MaterialTheme.colorScheme.onSurface, size = 16.dp)
                                }
                                Text(
                                    text = "All ${state.fileTypeFilter.label}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val filterSummary = "${state.items.size} item${if (state.items.size == 1) "" else "s"}" +
                                    if (sectionTotalBytes > 0L) " • ${formatDesktopBytes(sectionTotalBytes)}" else ""
                                Text("• $filterSummary", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else if (state.section == DriveSection.FILES || state.section == DriveSection.HOME) {
                            Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(enabled = canNavigateBack, onClick = onNavigateBack, modifier = Modifier.size(30.dp)) {
                                    DesktopVectorIcon(CrypIcon.BACK, if (canNavigateBack) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, size = 16.dp)
                                }
                                IconButton(enabled = canNavigateForward, onClick = onNavigateForward, modifier = Modifier.size(30.dp)) {
                                    DesktopVectorIcon(CrypIcon.FORWARD, if (canNavigateForward) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, size = 16.dp)
                                }
                                Spacer(Modifier.width(6.dp))
                                state.breadcrumbs.forEachIndexed { idx, crumb ->
                                    if (idx > 0) Text(" / ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton(onClick = { onOpenFolder(crumb.nodeId) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                                        Text(
                                            crumb.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (idx == state.breadcrumbs.lastIndex) FontWeight.Bold else FontWeight.Normal,
                                            color = if (idx == state.breadcrumbs.lastIndex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.section.name.lowercase().replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val subtitle = when (state.section) {
                                    DriveSection.PHOTOS -> "${state.items.size} photo${if (state.items.size == 1) "" else "s"}" + if (sectionTotalBytes > 0L) " • ${formatDesktopBytes(sectionTotalBytes)}" else ""
                                    DriveSection.VIDEOS -> "${state.items.size} video${if (state.items.size == 1) "" else "s"}" + if (sectionTotalBytes > 0L) " • ${formatDesktopBytes(sectionTotalBytes)}" else ""
                                    DriveSection.RECENT -> "${state.items.size} recent file${if (state.items.size == 1) "" else "s"}"
                                    DriveSection.STARRED -> "${state.items.size} starred"
                                    DriveSection.TRASH -> "Auto-expires after 30 days"
                                    DriveSection.TRANSFERS -> if (state.uploadSpeedBytesPerSec > 0L) "${formatDesktopBytes(state.uploadSpeedBytesPerSec)}/s" else "${state.transfers.size} upload(s)"
                                    else -> ""
                                }
                                if (subtitle.isNotBlank()) {
                                    Text("• $subtitle", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        if (state.section == DriveSection.TRASH && state.items.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = onPurgeExpiredTrash) { Text("Purge 30+ days") }
                                TextButton(onClick = { confirmEmptyTrash = true }) { Text("Empty Trash", color = MaterialTheme.colorScheme.error) }
                            }
                        } else if (state.section == DriveSection.TRANSFERS) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (activeUpload != null || queuedCount > 0) {
                                    OutlinedButton(onClick = onPauseAllTransfers) { Text("Pause All") }
                                }
                                if (pausedCount > 0) {
                                    Button(onClick = onResumeAllTransfers) { Text("Resume All") }
                                }
                                if (state.transfers.any { it.state == "done" } || state.downloads.any { it.state != "downloading" }) {
                                    TextButton(onClick = onClearCompletedTransfers) { Text("Clear Done") }
                                }
                                if (state.transfers.any { it.state == "failed" }) {
                                    OutlinedButton(onClick = onRetryAllFailed) { Text("Retry Failed") }
                                }
                                if (pausedCount == 0 && (queuedCount > 0 || state.transfers.any { it.state == "waiting" })) {
                                    OutlinedButton(onClick = onProcessQueueNow) { Text("Run Now") }
                                }
                            }
                        } else if (state.items.isNotEmpty()) {
                            TextButton(onClick = {
                                if (selectedIds.size == state.items.size) selectedIds.clear()
                                else { selectedIds.clear(); selectedIds.addAll(visibleIdSet) }
                            }) {
                                Text(if (selectedIds.size == state.items.size) "Unselect All" else "Select All")
                            }
                        }
                    }

                    // Compact dismissible status pill (auto-dismisses after 4s for non-errors)
                    if (!statusBanner.isNullOrBlank()) {
                        val isErrorBanner = listOf("fail", "error", "cannot", "issue").any { statusBanner.contains(it, ignoreCase = true) }
                        Surface(
                            color = if (isErrorBanner) Color(0xFFFEE2E2) else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    statusBanner,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isErrorBanner) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = onDismissBanner, modifier = Modifier.size(22.dp)) {
                                    DesktopVectorIcon(
                                        CrypIcon.CLOSE,
                                        if (isErrorBanner) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                                        size = 12.dp
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // Body canvas with right-click menu
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .pointerInput(state.section) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val unconsumed = event.changes.none { it.isConsumed }
                                        if (unconsumed && event.type == PointerEventType.Press && event.buttons.isSecondaryPressed && state.section != DriveSection.TRANSFERS) {
                                            showCanvasMenu = true
                                        }
                                    }
                                }
                            }
                    ) {
                        DropdownMenu(expanded = showCanvasMenu, onDismissRequest = { showCanvasMenu = false }) {
                            DropdownMenuItem(text = { Text("New folder") }, onClick = { showCanvasMenu = false; showNewFolderDialog = true })
                            DropdownMenuItem(text = { Text("Upload files…") }, onClick = { showCanvasMenu = false; onPickUploadFiles() })
                            DropdownMenuItem(text = { Text("Upload folder…") }, onClick = { showCanvasMenu = false; onPickUploadFolder() })
                            DropdownMenuItem(text = { Text("Paste files (Ctrl+V)") }, onClick = { showCanvasMenu = false; onPasteFromClipboard() })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Select all") }, onClick = { showCanvasMenu = false; selectedIds.clear(); selectedIds.addAll(visibleIdSet) })
                            DropdownMenuItem(text = { Text("Refresh / Sync") }, onClick = { showCanvasMenu = false; onSyncChannel() })
                        }

                        if (state.section == DriveSection.TRANSFERS) {
                            DesktopTransferList(
                                uploads = state.transfers,
                                downloads = state.downloads,
                                uploadSpeedBytesPerSec = state.uploadSpeedBytesPerSec,
                                onPause = onPauseTransfer,
                                onResume = onResumeTransfer,
                                onRetry = onRetryTransfer,
                                onCancel = onCancelTransfer,
                                onRevealInExplorer = onRevealInExplorer
                            )
                        } else if (state.items.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                val (emptyTitle, emptySub, showUploadActions) = when {
                                    state.fileTypeFilter != FileTypeFilter.ALL -> Triple(
                                        "No ${state.fileTypeFilter.label.lowercase()} found",
                                        "Try switching back to 'All' or uploading new files.",
                                        false
                                    )
                                    state.section == DriveSection.PHOTOS -> Triple(
                                        "No photos yet",
                                        "Upload JPG, PNG, WebP or other images — movies and videos live under Videos.",
                                        true
                                    )
                                    state.section == DriveSection.VIDEOS -> Triple(
                                        "No videos yet",
                                        "Upload MP4, MKV, MOV or other video files to stream or download them.",
                                        true
                                    )
                                    state.section == DriveSection.STARRED -> Triple(
                                        "No starred items",
                                        "Click the ☆ star icon on any file or folder to pin it here.",
                                        false
                                    )
                                    state.section == DriveSection.TRASH -> Triple(
                                        "Trash is empty",
                                        "Deleted items stay here for 30 days before permanent removal.",
                                        false
                                    )
                                    else -> Triple(
                                        "No items here yet",
                                        "Drag and drop files or folders from Windows Explorer, press Ctrl+V to paste, or click Upload.",
                                        true
                                    )
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(emptyTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                    Text(emptySub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (showUploadActions) {
                                        Spacer(Modifier.height(2.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Button(onClick = onPickUploadFiles) { Text("Upload Files") }
                                            if (state.section != DriveSection.PHOTOS && state.section != DriveSection.VIDEOS) {
                                                OutlinedButton(onClick = onPickUploadFolder) { Text("Upload Folder") }
                                                OutlinedButton(onClick = { showNewFolderDialog = true }) { Text("New Folder") }
                                            }
                                        }
                                    } else if (state.fileTypeFilter != FileTypeFilter.ALL) {
                                        OutlinedButton(onClick = { onFilterChange(FileTypeFilter.ALL) }) { Text("Show All Items") }
                                    }
                                }
                            }
                        } else if (state.isGridView) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 196.dp),
                                contentPadding = PaddingValues(20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(state.items, key = { it.id }) { node ->
                                    val isSelected = node.id in selectedIds
                                    DesktopNodeGridCard(
                                        node = node,
                                        isSelected = isSelected,
                                        onGetFolderSummary = onGetFolderSummary,
                                        onToggleSelect = { if (isSelected) selectedIds.remove(node.id) else selectedIds.add(node.id) },
                                        onLoadThumbnail = onLoadThumbnail,
                                        onOpen = { openNodeAction(node) },
                                        onPreview = { previewTarget = node },
                                        onDownload = { onDownloadNode(node) },
                                        onDownloadFolder = { onDownloadFolder(node) },
                                        onDuplicate = { onDuplicateNode(node) },
                                        onStream = { onStreamNode(node) },
                                        onRename = { renameTarget = node },
                                        onMove = { moveTargets = listOf(node) },
                                        onCopyName = { copyToClipboard(node.name) },
                                        onCopyPath = { copyToClipboard("${onGetNodePath(node.id)} / ${node.name}") },
                                        onToggleStar = { onSetNodesStarred(listOf(node), node.starred == 0L) },
                                        onShowLocation = if (showLocationColumn && node.trashed_at == null) ({ onOpenFolder(node.parent_id) }) else null,
                                        onInfo = { infoTarget = node },
                                        onTrash = { onTrashNodes(listOf(node)) },
                                        onRestore = { onRestoreNodes(listOf(node)) },
                                        onDeleteForever = { deleteConfirmTargets = listOf(node) }
                                    )
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                // Clickable Google Drive-style table column headers
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                        .padding(horizontal = 20.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Spacer(Modifier.width(86.dp))
                                    val nameArrow = if (state.sortOrder == SortOrder.NAME_ASC) (if (state.sortReversed) " ↓" else " ↑") else ""
                                    Text(
                                        text = "Name$nameArrow",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (state.sortOrder == SortOrder.NAME_ASC) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f).clickable {
                                            if (state.sortOrder == SortOrder.NAME_ASC) onToggleSortDirection() else onSortChange(SortOrder.NAME_ASC)
                                        }
                                    )
                                    if (showLocationColumn) {
                                        Text("Location", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(136.dp))
                                    }
                                    val modArrow = if (state.sortOrder == SortOrder.MODIFIED_DESC) (if (state.sortReversed) " ↑" else " ↓") else ""
                                    Text(
                                        text = "Modified$modArrow",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (state.sortOrder == SortOrder.MODIFIED_DESC) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(110.dp).clickable {
                                            if (state.sortOrder == SortOrder.MODIFIED_DESC) onToggleSortDirection() else onSortChange(SortOrder.MODIFIED_DESC)
                                        }
                                    )
                                    Spacer(Modifier.width(34.dp))
                                    val sizeArrow = if (state.sortOrder == SortOrder.SIZE_DESC) (if (state.sortReversed) " ↑" else " ↓") else ""
                                    Text(
                                        text = "Size$sizeArrow",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (state.sortOrder == SortOrder.SIZE_DESC) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(96.dp).clickable {
                                            if (state.sortOrder == SortOrder.SIZE_DESC) onToggleSortDirection() else onSortChange(SortOrder.SIZE_DESC)
                                        }
                                    )
                                    Spacer(Modifier.width(34.dp))
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                LazyColumn(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                                    items(state.items, key = { it.id }) { node ->
                                        val isSelected = node.id in selectedIds
                                        val locationLabel = if (showLocationColumn) {
                                            remember(node.id, node.parent_id) { onGetNodePath(node.id) }
                                        } else null
                                        DesktopNodeListRow(
                                            node = node,
                                            locationLabel = locationLabel,
                                            isSelected = isSelected,
                                            onGetFolderSummary = onGetFolderSummary,
                                            onToggleSelect = { if (isSelected) selectedIds.remove(node.id) else selectedIds.add(node.id) },
                                            onOpen = { openNodeAction(node) },
                                            onPreview = { previewTarget = node },
                                            onDownload = { onDownloadNode(node) },
                                            onDownloadFolder = { onDownloadFolder(node) },
                                            onDuplicate = { onDuplicateNode(node) },
                                            onStream = { onStreamNode(node) },
                                            onRename = { renameTarget = node },
                                            onMove = { moveTargets = listOf(node) },
                                            onCopyName = { copyToClipboard(node.name) },
                                            onCopyPath = { copyToClipboard("${onGetNodePath(node.id)} / ${node.name}") },
                                            onToggleStar = { onSetNodesStarred(listOf(node), node.starred == 0L) },
                                            onShowLocation = if (showLocationColumn && node.trashed_at == null) ({ onOpenFolder(node.parent_id) }) else null,
                                            onInfo = { infoTarget = node },
                                            onTrash = { onTrashNodes(listOf(node)) },
                                            onRestore = { onRestoreNodes(listOf(node)) },
                                            onDeleteForever = { deleteConfirmTargets = listOf(node) }
                                        )
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
                                    }
                                }
                            }
                        }
                    }
                }

                // Toggleable Google Drive-style right-hand Details panel
                if (showDetailsPanel) {
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopDetailsPanel(
                        selectedNodes = selectedNodes,
                        stats = state.storageStats,
                        onLoadThumbnail = onLoadThumbnail,
                        onGetNodePath = onGetNodePath,
                        onGetChunkCount = onGetChunkCount,
                        onGetFolderSummary = onGetFolderSummary,
                        onOpen = { openNodeAction(it) },
                        onDownload = onDownloadNode,
                        onShowLocation = { node -> onOpenFolder(node.parent_id) },
                        onRename = { renameTarget = it },
                        onMove = { moveTargets = listOf(it) },
                        onToggleStar = { node -> onSetNodesStarred(listOf(node), node.starred == 0L) },
                        onTrash = { node -> onTrashNodes(listOf(node)); selectedIds.clear() },
                        onClose = { showDetailsPanel = false }
                    )
                }
            }
        }

        // Google Drive-style bottom-right floating transfer status card
        if (state.section != DriveSection.TRANSFERS && (activeUpload != null || queuedCount > 0 || pausedCount > 0)) {
            Card(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = if (showDetailsPanel) 316.dp else 20.dp, bottom = 18.dp)
                    .width(320.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f))
                            .clickable { floatingTransfersExpanded = !floatingTransfersExpanded }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val headerText = when {
                            activeUpload != null -> {
                                val pct = if (activeUpload.total_bytes > 0L) ((activeUpload.done_bytes * 100L) / activeUpload.total_bytes).toInt() else 0
                                "Uploading $pct% (${queuedCount + 1} active)"
                            }
                            pausedCount > 0 -> "$pausedCount upload(s) paused"
                            else -> "$queuedCount upload(s) queued"
                        }
                        Text(headerText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(if (floatingTransfersExpanded) "▾" else "▴", color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    if (floatingTransfersExpanded) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (activeUpload != null) {
                                val prog = if (activeUpload.total_bytes > 0L) (activeUpload.done_bytes.toFloat() / activeUpload.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                                Text(activeUpload.target_name ?: "file", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth())
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onSelectSection(DriveSection.TRANSFERS) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("View all") }
                                if (activeUpload != null || queuedCount > 0) {
                                    OutlinedButton(onClick = onPauseAllTransfers, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Pause") }
                                } else if (pausedCount > 0) {
                                    Button(onClick = onResumeAllTransfers, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Resume All") }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Full-window Drag & Drop overlay
        if (isDragHovering) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                    .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Drop to Encrypt & Upload", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text("Files and folders (structure preserved) will upload to ${state.breadcrumbs.lastOrNull()?.label ?: "My Drive"}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }

    // Dialogs
    val preview = previewTarget
    if (preview != null) {
        val idx = previewableList.indexOfFirst { it.id == preview.id }
        DesktopFilePreviewDialog(
            node = preview,
            onLoadBytes = onLoadPreviewBytes,
            onDownload = { onDownloadNode(preview) },
            onToggleStar = {
                onSetNodesStarred(listOf(preview), preview.starred == 0L)
                previewTarget = preview.copy(starred = if (preview.starred == 0L) 1L else 0L)
            },
            onShowInfo = { infoTarget = preview },
            onPrevious = if (idx > 0) ({ previewTarget = previewableList[idx - 1] }) else null,
            onNext = if (idx in 0 until previewableList.lastIndex) ({ previewTarget = previewableList[idx + 1] }) else null,
            onDismiss = { previewTarget = null }
        )
    }

    val stats = state.storageStats
    if (showStorageDialog && stats != null) {
        DesktopStorageDashboardDialog(
            stats = stats,
            formatBytes = ::formatDesktopBytes,
            onExportAll = onExportAllFiles,
            onEmptyTrash = { confirmEmptyTrash = true },
            onDownloadNode = onDownloadNode,
            onTrashNode = { onTrashNodes(listOf(it)) },
            onDismiss = { showStorageDialog = false }
        )
    }

    if (showShortcutsDialog) {
        DesktopShortcutsDialog(onDismiss = { showShortcutsDialog = false })
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Folder") },
            text = { OutlinedTextField(value = folderName, onValueChange = { folderName = it }, label = { Text("Folder name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Button(enabled = folderName.isNotBlank(), onClick = { val c = folderName.trim(); showNewFolderDialog = false; onCreateFolder(c) }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") } }
        )
    }

    val renaming = renameTarget
    if (renaming != null) {
        var newName by remember(renaming.id) { mutableStateOf(renaming.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Button(enabled = newName.isNotBlank(), onClick = { val c = newName.trim(); renameTarget = null; onRenameNode(renaming, c) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    val movingList = moveTargets
    if (!movingList.isNullOrEmpty()) {
        val excludedIds = remember(movingList, state.availableFolders) {
            movingList.flatMap { collectExcludedFolderIds(it.id, state.availableFolders) }.toSet()
        }
        val choices = state.availableFolders.filter { it.id !in excludedIds }
        val canMoveToRoot = movingList.any { it.parent_id != null }
        var newSubName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { moveTargets = null },
            title = { Text(if (movingList.size == 1) "Move '${movingList.first().name}' to…" else "Move ${movingList.size} items to…") },
            text = {
                Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (canMoveToRoot) {
                        OutlinedButton(onClick = { moveTargets = null; onMoveNodes(movingList, null); selectedIds.clear() }, modifier = Modifier.fillMaxWidth()) { Text("My Drive (Root)") }
                    }
                    if (choices.isEmpty() && !canMoveToRoot) Text("No other folders exist yet.", style = MaterialTheme.typography.bodySmall)
                    for (folder in choices) {
                        OutlinedButton(onClick = { moveTargets = null; onMoveNodes(movingList, folder.id); selectedIds.clear() }, modifier = Modifier.fillMaxWidth()) {
                            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Create new folder here:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newSubName,
                            onValueChange = { newSubName = it },
                            placeholder = { Text("Folder name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            enabled = newSubName.isNotBlank(),
                            onClick = {
                                val clean = newSubName.trim()
                                newSubName = ""
                                onCreateFolder(clean)
                            }
                        ) { Text("+ Add") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { moveTargets = null }) { Text("Cancel") } }
        )
    }

    val deletingList = deleteConfirmTargets
    if (!deletingList.isNullOrEmpty()) {
        AlertDialog(
            onDismissRequest = { deleteConfirmTargets = null },
            title = { Text(if (deletingList.size == 1) "Delete Permanently?" else "Delete ${deletingList.size} Items Permanently?") },
            text = { Text("Selected items (and any files inside deleted folders) will be permanently removed from Telegram. This cannot be undone.") },
            confirmButton = {
                Button(colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), onClick = { deleteConfirmTargets = null; onDeleteNodesForever(deletingList); selectedIds.clear() }) { Text("Delete Forever") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmTargets = null }) { Text("Cancel") } }
        )
    }

    if (confirmEmptyTrash) {
        AlertDialog(
            onDismissRequest = { confirmEmptyTrash = false },
            title = { Text("Empty Trash?") },
            text = { Text("All ${state.storageStats?.trashedCount ?: state.items.size} item(s) in Trash will be permanently deleted from Telegram. This cannot be undone.") },
            confirmButton = {
                Button(colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), onClick = { confirmEmptyTrash = false; onEmptyTrash() }) { Text("Empty Trash") }
            },
            dismissButton = { TextButton(onClick = { confirmEmptyTrash = false }) { Text("Cancel") } }
        )
    }

    val info = infoTarget
    if (info != null) {
        val location = remember(info.id) { onGetNodePath(info.id) }
        val chunkCount = remember(info.id) { if (info.type == "file") onGetChunkCount(info.id) else 0 }
        val folderSummary = remember(info.id) { if (info.type == "folder") onGetFolderSummary(info.id) else null }
        AlertDialog(
            onDismissRequest = { infoTarget = null },
            title = { Text(info.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Type: ${info.type}")
                    Text("Location: $location")
                    if (folderSummary != null) {
                        Text("Contains: ${folderSummary.first} file(s) • ${formatDesktopBytes(folderSummary.second)}")
                    } else {
                        Text("Size: ${formatDesktopBytes(info.size)} (${info.size} bytes)")
                        Text("Encrypted chunks: $chunkCount (PDRV v1 AES-256-GCM)")
                    }
                    if (!info.mime.isNullOrBlank()) Text("MIME: ${info.mime}")
                    Text("Starred: ${if (info.starred == 1L) "Yes" else "No"}")
                    Text("Created: ${DateFormat.getDateTimeInstance().format(Date(info.created))}")
                    Text("Modified: ${DateFormat.getDateTimeInstance().format(Date(info.modified))}")
                }
            },
            confirmButton = { Button(onClick = { infoTarget = null }) { Text("OK") } }
        )
    }

    if (showChangePasswordDialog) {
        var newPass by remember { mutableStateOf("") }
        var confirmPass by remember { mutableStateOf("") }
        val valid = newPass.length >= 12 && newPass == confirmPass
        AlertDialog(
            onDismissRequest = { showChangePasswordDialog = false },
            title = { Text("Change Vault Password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Only re-wraps the Vault Master Key and pins a new header. Your files are not re-uploaded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = newPass, onValueChange = { newPass = it }, label = { Text("New Password (12+ chars)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = confirmPass, onValueChange = { confirmPass = it }, label = { Text("Confirm New Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    if (newPass.isNotEmpty() && newPass.length < 12) Text("Need at least 12 characters (${newPass.length}/12)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    else if (confirmPass.isNotEmpty() && newPass != confirmPass) Text("Passwords do not match", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(enabled = valid, onClick = { val c = newPass.toCharArray(); newPass = ""; confirmPass = ""; showChangePasswordDialog = false; onChangeVaultPassword(c) }) { Text("Update Password") }
            },
            dismissButton = { TextButton(onClick = { showChangePasswordDialog = false }) { Text("Cancel") } }
        )
    }

    // Properly scrollable, categorized Settings Dialog (fixes overflow/scroll bug!)
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("CrypDrive Settings", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .widthIn(min = 380.dp, max = 460.dp)
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Account", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(accountDisplayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                val sub = buildString {
                                    if (telegramAccountName.isNotBlank()) append("Telegram: $telegramAccountName")
                                    if (telegramUsername.isNotBlank()) {
                                        if (isNotEmpty()) append(" • ")
                                        append("@$telegramUsername")
                                    }
                                    if (isEmpty()) append("Linked Telegram account")
                                }
                                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { showSettingsDialog = false; showEditAccountDialog = true }) { Text("Edit") }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Startup & Window", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("Require password on startup", style = MaterialTheme.typography.bodyMedium)
                            val isWinOs = System.getProperty("os.name").orEmpty().lowercase().contains("win")
                            Text(
                                text = when {
                                    !isWinOs -> "Password required on Linux/macOS (DPAPI auto-open is Windows-only)"
                                    hasDpapiKey -> "Off = opens automatically with Windows DPAPI"
                                    else -> "Save Windows key on next unlock to enable auto-open"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = requirePasswordOnOpen, onCheckedChange = onToggleRequirePasswordOnOpen)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("Minimize to System Tray on close", style = MaterialTheme.typography.bodyMedium)
                            Text("Off = clicking X closes CrypDrive immediately", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = minimizeToTrayOnClose, onCheckedChange = onToggleMinimizeToTrayOnClose)
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Devices & Data", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = { showSettingsDialog = false; onLinkMobileDevice() }, modifier = Modifier.fillMaxWidth()) { Text("Link Another Device (QR Code)") }
                    OutlinedButton(onClick = { showSettingsDialog = false; showStorageDialog = true }, modifier = Modifier.fillMaxWidth()) { Text("Storage Dashboard") }
                    OutlinedButton(onClick = { showSettingsDialog = false; onExportAllFiles() }, modifier = Modifier.fillMaxWidth()) { Text("Export All Files…") }
                    OutlinedButton(onClick = { showSettingsDialog = false; onClearLocalCache() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Clear Local Cache (${formatDesktopBytes(localCacheBytes)})")
                    }
                    OutlinedButton(onClick = { showSettingsDialog = false; onOpenDataFolder() }, modifier = Modifier.fillMaxWidth()) { Text("Open Local Data Folder") }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Sync & Integrity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = { showSettingsDialog = false; onSyncChannel() }, modifier = Modifier.fillMaxWidth()) { Text("Sync from Telegram Channel") }
                    OutlinedButton(onClick = { showSettingsDialog = false; onVerifyIntegrity() }, modifier = Modifier.fillMaxWidth()) { Text("Verify Local Index Integrity") }
                    OutlinedButton(onClick = { showSettingsDialog = false; onRebuildIndex() }, modifier = Modifier.fillMaxWidth()) { Text("Rebuild Index from Telegram") }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Security & Account", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = { showSettingsDialog = false; showChangePasswordDialog = true }, modifier = Modifier.fillMaxWidth()) { Text("Change Vault Password") }
                    OutlinedButton(onClick = { showSettingsDialog = false; showShortcutsDialog = true }, modifier = Modifier.fillMaxWidth()) { Text("Keyboard Shortcuts") }
                    OutlinedButton(onClick = { showSettingsDialog = false; onCheckForUpdates() }, modifier = Modifier.fillMaxWidth()) { Text("Check for Updates (v1.0.0)") }
                    OutlinedButton(onClick = { showSettingsDialog = false; showAboutDialog = true }, modifier = Modifier.fillMaxWidth()) { Text("About & How to Use CrypDrive") }
                    Button(onClick = { showSettingsDialog = false; onLockNow() }, modifier = Modifier.fillMaxWidth()) { Text("Lock Vault Now") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; confirmSignOut = true },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Sign Out / Switch Account", color = MaterialTheme.colorScheme.error) }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        "CrypDrive v1.0.0 • Unofficial Telegram API client (not affiliated with Telegram). Playback engine: libVLC (LGPLv2.1+) & vlcj (GPLv3). Light mode.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { Button(onClick = { showSettingsDialog = false }) { Text("Close") } }
        )
    }

    if (showEditAccountDialog) {
        DesktopEditAccountDialog(
            currentDisplayName = accountDisplayName,
            telegramName = telegramAccountName,
            telegramUsername = telegramUsername,
            hasCustomName = hasCustomAccountName,
            onSave = { newName ->
                showEditAccountDialog = false
                onUpdateCustomAccountName(newName)
            },
            onReset = {
                showEditAccountDialog = false
                onUpdateCustomAccountName(null)
            },
            onDismiss = { showEditAccountDialog = false }
        )
    }

    if (showAboutDialog) {
        DesktopAboutDialog(
            onOpenGitHub = { onOpenExternalUrl("https://github.com/abhaytaknet") },
            onDismiss = { showAboutDialog = false }
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign Out & Switch Account?") },
            text = { Text("This logs out of Telegram on this PC and clears local cache & saved keys so another account can sign in cleanly. Your encrypted files stay safe inside your Telegram channel.") },
            confirmButton = {
                Button(colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), onClick = { confirmSignOut = false; onSignOut() }) { Text("Sign Out") }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } }
        )
    }
}

private fun copyToClipboard(text: String) {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
}

private fun collectExcludedFolderIds(rootId: String, folders: List<Nodes>): Set<String> {
    val result = mutableSetOf(rootId)
    val childrenByParent = folders.groupBy { it.parent_id }
    val queue = ArrayDeque<String>()
    queue.add(rootId)
    while (queue.isNotEmpty()) {
        val cur = queue.removeFirst()
        for (child in childrenByParent[cur].orEmpty()) {
            if (result.add(child.id)) queue.add(child.id)
        }
    }
    return result
}

private fun isStreamableMedia(node: Nodes): Boolean {
    if (node.type != "file") return false
    val m = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return m.startsWith("video/") || m.startsWith("audio/") ||
        ext in setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp", "mp3", "wav", "flac", "aac", "ogg", "m4a", "opus")
}

private fun formatShortDate(epochMillis: Long): String =
    runCatching { java.text.SimpleDateFormat("dd MMM yyyy").format(Date(epochMillis)) }.getOrDefault("")

private fun trashDaysLeftLabel(node: Nodes): String? {
    val trashedAt = node.trashed_at ?: return null
    val expiresAt = trashedAt + DriveSessionController.TRASH_RETENTION_MILLIS
    val days = ((expiresAt - System.currentTimeMillis()) / (24L * 60L * 60L * 1000L)).coerceAtLeast(0L)
    return "${days}d left"
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: CrypIcon,
    selected: Boolean,
    badgeCount: Int? = null,
    onClick: () -> Unit
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(bg, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DesktopVectorIcon(icon = icon, tint = fg, size = 17.dp)
        Text(
            label,
            color = fg,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (badgeCount != null && badgeCount > 0) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
            ) {
                Text(
                    badgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = fg,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun DesktopNodeListRow(
    node: Nodes,
    locationLabel: String?,
    isSelected: Boolean,
    onGetFolderSummary: (String) -> Pair<Int, Long>,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onDownloadFolder: () -> Unit,
    onDuplicate: () -> Unit,
    onStream: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onCopyName: () -> Unit,
    onCopyPath: () -> Unit,
    onToggleStar: () -> Unit,
    onShowLocation: (() -> Unit)? = null,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val rowBg = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent
    val folderMeta = remember(node.id, node.modified) { if (node.type == "folder") onGetFolderSummary(node.id) else null }
    val trashBadge = remember(node.id, node.trashed_at) { trashDaysLeftLabel(node) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(rowBg, RoundedCornerShape(8.dp))
            .pointerInput(node.id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            event.changes.forEach { it.consume() }
                            menuExpanded = true
                        }
                    }
                }
            }
            .clickable(onClick = onOpen)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = isSelected, onCheckedChange = { onToggleSelect() }, modifier = Modifier.size(34.dp))
        Spacer(Modifier.width(6.dp))
        NodeTypeIconTile(node = node, tileSize = 34.dp, iconSize = 18.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                node.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (node.type == "folder") FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (trashBadge != null) {
                Text("Expires in $trashBadge", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (locationLabel != null) {
            Text(
                text = locationLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(136.dp).padding(end = 8.dp)
            )
        }
        Text(
            text = formatShortDate(node.modified),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp)
        )
        IconButton(onClick = onToggleStar, modifier = Modifier.size(34.dp)) {
            Text(if (node.starred == 1L) "★" else "☆", color = if (node.starred == 1L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = if (folderMeta != null) {
                if (folderMeta.first == 0) "Empty" else "${folderMeta.first} • ${formatDesktopBytes(folderMeta.second)}"
            } else formatDesktopBytes(node.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp)
        )
        Box {
            IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(34.dp)) { Text("⋯", fontWeight = FontWeight.Bold) }
            NodeActionsDropdown(menuExpanded, node, { menuExpanded = false }, onOpen, onPreview, onDownload, onDownloadFolder, onDuplicate, onStream, onRename, onMove, onCopyName, onCopyPath, onToggleStar, onShowLocation, onInfo, onTrash, onRestore, onDeleteForever)
        }
    }
}

@Composable
private fun DesktopNodeGridCard(
    node: Nodes,
    isSelected: Boolean,
    onGetFolderSummary: (String) -> Pair<Int, Long>,
    onToggleSelect: () -> Unit,
    onLoadThumbnail: suspend (Nodes) -> ImageBitmap?,
    onOpen: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onDownloadFolder: () -> Unit,
    onDuplicate: () -> Unit,
    onStream: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onCopyName: () -> Unit,
    onCopyPath: () -> Unit,
    onToggleStar: () -> Unit,
    onShowLocation: (() -> Unit)? = null,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val folderMeta = remember(node.id, node.modified) { if (node.type == "folder") onGetFolderSummary(node.id) else null }
    val thumb by produceState<ImageBitmap?>(initialValue = null, node.id) {
        if (node.type == "file" && isImagePreviewable(node)) {
            value = withContext(Dispatchers.IO) { runCatching { onLoadThumbnail(node) }.getOrNull() }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(node.id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            event.changes.forEach { it.consume() }
                            menuExpanded = true
                        }
                    }
                }
            }
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = isSelected, onCheckedChange = { onToggleSelect() }, modifier = Modifier.size(28.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleStar, modifier = Modifier.size(26.dp)) {
                        Text(if (node.starred == 1L) "★" else "☆", color = if (node.starred == 1L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(26.dp)) { Text("⋯", fontWeight = FontWeight.Bold) }
                        NodeActionsDropdown(menuExpanded, node, { menuExpanded = false }, onOpen, onPreview, onDownload, onDownloadFolder, onDuplicate, onStream, onRename, onMove, onCopyName, onCopyPath, onToggleStar, onShowLocation, onInfo, onTrash, onRestore, onDeleteForever)
                    }
                }
            }
            val loadedThumb = thumb
            if (loadedThumb != null) {
                Image(bitmap = loadedThumb, contentDescription = node.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(8.dp)))
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    NodeTypeIconTile(node = node, tileSize = 52.dp, iconSize = 28.dp)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(node.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = if (folderMeta != null) {
                        if (folderMeta.first == 0) "Empty folder" else "${folderMeta.first} item(s) • ${formatDesktopBytes(folderMeta.second)}"
                    } else formatDesktopBytes(node.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun NodeActionsDropdown(
    expanded: Boolean,
    node: Nodes,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onDownloadFolder: () -> Unit,
    onDuplicate: () -> Unit,
    onStream: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onCopyName: () -> Unit,
    onCopyPath: () -> Unit,
    onToggleStar: () -> Unit,
    onShowLocation: (() -> Unit)? = null,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (node.trashed_at != null) {
            DropdownMenuItem(text = { Text("Restore") }, onClick = { onDismiss(); onRestore() })
            DropdownMenuItem(text = { Text("Delete permanently…") }, onClick = { onDismiss(); onDeleteForever() })
        } else {
            if (node.type == "folder") {
                DropdownMenuItem(text = { Text("Open") }, onClick = { onDismiss(); onOpen() })
                DropdownMenuItem(text = { Text("Download folder…") }, onClick = { onDismiss(); onDownloadFolder() })
            } else {
                if (isImagePreviewable(node) || isTextPreviewable(node)) {
                    DropdownMenuItem(text = { Text("Preview") }, onClick = { onDismiss(); onPreview() })
                }
                if (isStreamableMedia(node)) {
                    DropdownMenuItem(text = { Text("Stream / Play") }, onClick = { onDismiss(); onStream() })
                }
                DropdownMenuItem(text = { Text("Download…") }, onClick = { onDismiss(); onDownload() })
                DropdownMenuItem(text = { Text("Make a copy") }, onClick = { onDismiss(); onDuplicate() })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Rename (F2)") }, onClick = { onDismiss(); onRename() })
            DropdownMenuItem(text = { Text("Move to folder…") }, onClick = { onDismiss(); onMove() })
            DropdownMenuItem(text = { Text(if (node.starred == 1L) "Remove Star" else "Add Star") }, onClick = { onDismiss(); onToggleStar() })
            if (onShowLocation != null) {
                DropdownMenuItem(text = { Text("Show file location") }, onClick = { onDismiss(); onShowLocation() })
            }
            DropdownMenuItem(text = { Text("Copy name") }, onClick = { onDismiss(); onCopyName() })
            DropdownMenuItem(text = { Text("Copy path") }, onClick = { onDismiss(); onCopyPath() })
            DropdownMenuItem(text = { Text("File info") }, onClick = { onDismiss(); onInfo() })
            DropdownMenuItem(text = { Text("Move to Trash") }, onClick = { onDismiss(); onTrash() })
        }
    }
}

@Composable
private fun DesktopTransferList(
    uploads: List<Transfers>,
    downloads: List<DownloadTransferItem>,
    uploadSpeedBytesPerSec: Long,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRevealInExplorer: (String) -> Unit
) {
    if (uploads.isEmpty() && downloads.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No uploads or downloads yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (downloads.isNotEmpty()) {
            item { Text("Downloads (${downloads.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(downloads, key = { "dl_${it.id}" }) { d ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${d.state} • ${formatDesktopBytes(d.doneBytes)} / ${formatDesktopBytes(d.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (d.state == "done" && !d.destinationPath.isNullOrBlank()) {
                                OutlinedButton(onClick = { onRevealInExplorer(d.destinationPath!!) }) { Text("Show in Explorer") }
                            }
                        }
                        val progress = if (d.totalBytes > 0L) (d.doneBytes.toFloat() / d.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        if (!d.error.isNullOrBlank()) Text(d.error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (uploads.isNotEmpty()) {
            item { Text("Uploads (${uploads.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(uploads, key = { "ul_${it.id}" }) { t ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t.target_name ?: t.source, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val retryLabel = t.retry_at?.takeIf { t.state == "waiting" }?.let { retryAt ->
                                    val secs = ((retryAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                                    " • retry in ${secs}s"
                                }.orEmpty()
                                val etaLabel = if (t.state == "uploading" && uploadSpeedBytesPerSec > 0L && t.total_bytes > t.done_bytes) {
                                    val secs = (t.total_bytes - t.done_bytes) / uploadSpeedBytesPerSec
                                    " • ~${formatEta(secs)} left"
                                } else ""
                                Text(
                                    text = "${t.state}$retryLabel$etaLabel • ${formatDesktopBytes(t.done_bytes)} / ${formatDesktopBytes(t.total_bytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (t.state == "uploading" || t.state == "queued" || t.state == "waiting") {
                                    OutlinedButton(onClick = { onPause(t.id) }) { Text("Pause") }
                                }
                                if (t.state == "paused") {
                                    Button(onClick = { onResume(t.id) }) { Text("Resume") }
                                }
                                if (t.state == "failed" || t.state == "waiting") {
                                    OutlinedButton(onClick = { onRetry(t.id) }) { Text("Retry") }
                                }
                                if (t.state != "done") {
                                    TextButton(onClick = { onCancel(t.id) }) { Text("Cancel", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                        val progress = if (t.total_bytes > 0L) (t.done_bytes.toFloat() / t.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        val err = t.error
                        if (!err.isNullOrBlank()) Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

private fun formatEta(seconds: Long): String {
    if (seconds < 60L) return "${seconds}s"
    val mins = seconds / 60L
    val secs = seconds % 60L
    if (mins < 60L) return "${mins}m ${secs}s"
    return "${mins / 60L}h ${mins % 60L}m"
}

private fun formatDesktopBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}

@Composable
private fun DesktopDetailsPanel(
    selectedNodes: List<Nodes>,
    stats: com.pdrive.shared.session.StorageDashboardStats?,
    onLoadThumbnail: suspend (Nodes) -> ImageBitmap?,
    onGetNodePath: (String) -> String,
    onGetChunkCount: (String) -> Int,
    onGetFolderSummary: (String) -> Pair<Int, Long>,
    onOpen: (Nodes) -> Unit,
    onDownload: (Nodes) -> Unit,
    onShowLocation: (Nodes) -> Unit,
    onRename: (Nodes) -> Unit,
    onMove: (Nodes) -> Unit,
    onToggleStar: (Nodes) -> Unit,
    onTrash: (Nodes) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(296.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    selectedNodes.size == 1 -> "Details"
                    selectedNodes.size > 1 -> "${selectedNodes.size} selected"
                    else -> "My Drive Details"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                DesktopVectorIcon(CrypIcon.CLOSE, MaterialTheme.colorScheme.onSurfaceVariant, size = 14.dp)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (selectedNodes.size == 1) {
            val node = selectedNodes.first()
            val location = remember(node.id, node.parent_id) { onGetNodePath(node.id) }
            val folderSummary = remember(node.id, node.modified) { if (node.type == "folder") onGetFolderSummary(node.id) else null }
            val chunks = remember(node.id) { if (node.type == "file") onGetChunkCount(node.id) else 0 }
            val thumb by produceState<ImageBitmap?>(initialValue = null, node.id) {
                if (node.type == "file" && isImagePreviewable(node)) {
                    value = withContext(Dispatchers.IO) { runCatching { onLoadThumbnail(node) }.getOrNull() }
                }
            }
            val loadedThumb = thumb
            if (loadedThumb != null) {
                Image(bitmap = loadedThumb, contentDescription = node.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(10.dp)))
            } else {
                Box(
                    Modifier.fillMaxWidth().height(104.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    NodeTypeIconTile(node = node, tileSize = 56.dp, iconSize = 30.dp)
                }
            }
            Text(node.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)

            if (node.trashed_at == null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onOpen(node) }, modifier = Modifier.weight(1f)) { Text(if (node.type == "folder") "Open" else "Open") }
                    if (node.type == "file") {
                        OutlinedButton(onClick = { onDownload(node) }, modifier = Modifier.weight(1f)) { Text("Download") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { onToggleStar(node) }) { Text(if (node.starred == 1L) "★ Starred" else "☆ Star") }
                    TextButton(onClick = { onRename(node) }) { Text("Rename") }
                    TextButton(onClick = { onMove(node) }) { Text("Move") }
                }
                OutlinedButton(onClick = { onShowLocation(node) }, modifier = Modifier.fillMaxWidth()) {
                    DesktopVectorIcon(CrypIcon.FOLDER_OPEN, MaterialTheme.colorScheme.primary, size = 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Go to folder")
                }
                TextButton(onClick = { onTrash(node) }) { Text("Move to Trash", color = MaterialTheme.colorScheme.error) }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DetailRow("Type", node.mime ?: node.type.replaceFirstChar { it.uppercase() })
            DetailRow("Location", location)
            DetailRow(
                "Size",
                if (folderSummary != null) "${folderSummary.first} file(s) • ${formatDesktopBytes(folderSummary.second)}" else formatDesktopBytes(node.size)
            )
            if (node.type == "file") DetailRow("Encryption", "$chunks chunk(s) • AES-256-GCM")
            DetailRow("Modified", DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(node.modified)))
            DetailRow("Created", DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(node.created)))
        } else if (selectedNodes.size > 1) {
            val totalBytes = selectedNodes.filter { it.type == "file" }.sumOf { it.size }
            Text("Total size: ${formatDesktopBytes(totalBytes)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("Use the bulk action bar at the top to Download, Star, Move, or Trash these items together.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("Select a file or folder (checkbox) to inspect its details, location, and encryption metadata.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (stats != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DetailRow("Cloud Used", formatDesktopBytes(stats.totalUsedBytes))
                DetailRow("Files", "${stats.fileCount}")
                DetailRow("Folders", "${stats.folderCount}")
                DetailRow("Photos", "${stats.photoCount}")
                DetailRow("Videos", "${stats.videoCount}")
                DetailRow("Trash", "${stats.trashedCount} item(s) (${formatDesktopBytes(stats.trashBytes)})")
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun DesktopEditAccountDialog(
    currentDisplayName: String,
    telegramName: String,
    telegramUsername: String,
    hasCustomName: Boolean,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    var nameInput by remember { mutableStateOf(currentDisplayName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("CrypDrive Account Name", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 360.dp)) {
                Text(
                    text = "No separate CrypDrive account is created — by default, your linked Telegram name is shown here. You can customize how it appears in CrypDrive anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (telegramName.isNotBlank() || telegramUsername.isNotBlank()) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                        Text(
                            text = "Linked Telegram: ${telegramName.ifBlank { "Telegram User" }}" +
                                if (telegramUsername.isNotBlank()) " (@$telegramUsername)" else "",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.fillMaxWidth().padding(10.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = nameInput.isNotBlank(), onClick = { onSave(nameInput.trim()) }) { Text("Save Name") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (hasCustomName && telegramName.isNotBlank()) {
                    TextButton(onClick = onReset) { Text("Use Telegram Name") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun DesktopAboutDialog(
    onOpenGitHub: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DesktopBrandAssets.windowIconBitmap?.let { logo ->
                    Image(bitmap = logo, contentDescription = "CrypDrive", modifier = Modifier.size(40.dp))
                }
                Column {
                    Text("About CrypDrive", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("v1.0.0 • End-to-End Encrypted Personal Cloud Drive", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .widthIn(min = 440.dp, max = 560.dp)
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Developer credit card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Developed by Abhay Taknet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("@abhaytaknet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = onOpenGitHub, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                                Text("GitHub: github.com/abhaytaknet")
                            }
                        }
                    }
                }

                Text("How to Use CrypDrive", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("1. Connect your own Telegram API keys once (click 'Open my.telegram.org' and return to CrypDrive to auto-fill).", style = MaterialTheme.typography.bodySmall)
                    Text("2. Log in with your Telegram account — CrypDrive automatically uses your Telegram name as your account name (rename anytime from the sidebar).", style = MaterialTheme.typography.bodySmall)
                    Text("3. Protect your vault with Windows Key (auto-open) or a custom 12+ character password, and save your one-time Paper Recovery Code safely.", style = MaterialTheme.typography.bodySmall)
                    Text("4. Upload via '+ New / Upload', Ctrl+U, Ctrl+V paste, or drag-and-drop files & folders straight from Windows Explorer.", style = MaterialTheme.typography.bodySmall)
                    Text("5. Single-click any movie or audio file to play it right inside CrypDrive Player (with dual-audio, subtitles, speed, and fullscreen). Click 'Link Device (QR)' to pair Windows, Linux, or Android.", style = MaterialTheme.typography.bodySmall)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("How It Works & Privacy", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(
                    "CrypDrive has no custom cloud server. Every file is split into chunks and encrypted locally with AES-256-GCM (PDRV v1) before being sent to your own private Telegram channel. Your local index is encrypted with SQLCipher, and Windows auto-unlock wraps your master key using Windows DPAPI (CurrentUser). Uploaded files are not permanently duplicated inside CrypDrive's folder; temporary upload chunks are deleted immediately after upload.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Key Features", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("• Encrypted File & Folder Uploads (drag-and-drop, Ctrl+V, Pause/Resume/ETA)", style = MaterialTheme.typography.bodySmall)
                    Text("• Google Drive-style Search, Global Type & Date Filters, Details Panel (i)", style = MaterialTheme.typography.bodySmall)
                    Text("• Built-in CrypDrive Player (stream movies/music, dual-audio, .srt subtitles, loop, fullscreen)", style = MaterialTheme.typography.bodySmall)
                    Text("• Inline Image & Text Preview, Make a Copy, Move (+ new folder), Bulk Actions", style = MaterialTheme.typography.bodySmall)
                    Text("• Trash with 30-day recovery, Storage Dashboard, Export All Files, Clear Local Cache", style = MaterialTheme.typography.bodySmall)
                    Text("• PC → Android QR Pairing over encrypted local Wi-Fi (ECDH P-256 + SAS verification)", style = MaterialTheme.typography.bodySmall)
                    Text("• Automatic 60-second Sync, Local Index Integrity Check & Full Telegram Rebuild", style = MaterialTheme.typography.bodySmall)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    "CrypDrive v1.0.0 is an unofficial client using the Telegram API (not affiliated with Telegram). Open-source components: libVLC (LGPLv2.1+), vlcj (GPLv3), TDLight Java, Bouncy Castle, ZXing, SQLDelight, SQLCipher, Compose Multiplatform.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Close") } }
    )
}
