package com.pdrive.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.android.R
import com.pdrive.shared.crypto.RecoveryCode
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.session.DownloadTransferItem
import com.pdrive.shared.session.DriveSection
import com.pdrive.shared.session.DriveUiState
import com.pdrive.shared.session.FileTypeFilter
import com.pdrive.shared.session.ModifiedFilter
import com.pdrive.shared.session.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val PDriveDarkColors = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8),
    outlineVariant = Color(0xFF334155)
)

val PDriveLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9),
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    outlineVariant = Color(0xFFE2E8F0)
)

@Composable
fun AndroidRecoveryCodeScreen(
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

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Save Your Paper Recovery Code",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Shown ONCE. If you forget your vault password, this code is the ONLY way to recover your files. Write it down safely offline.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(
                    text = displayString,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(16.dp)
                )
            }
            Text(
                text = "Confirm by entering group #${checkIndices[0]} and group #${checkIndices[1]}:",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedTextField(
                value = firstInput,
                onValueChange = { firstInput = it; verifyError = null },
                label = { Text("Group #${checkIndices[0]}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = secondInput,
                onValueChange = { secondInput = it; verifyError = null },
                label = { Text("Group #${checkIndices[1]}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
                Text("I wrote down this recovery code safely.", style = MaterialTheme.typography.bodySmall)
            }
            if (!verifyError.isNullOrBlank()) {
                Text(verifyError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                enabled = acknowledged && firstInput.isNotBlank() && secondInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = {
                    val ok = recoveryCode.verifyGroups(
                        mapOf(checkIndices[0] to firstInput.trim(), checkIndices[1] to secondInput.trim())
                    )
                    if (ok) onVerified() else verifyError = "Entered groups do not match."
                }
            ) {
                Text("Confirm & Open Drive")
            }
        }
    }
}

@Composable
fun VaultLockScreen(
    canUseBiometric: Boolean,
    errorMessage: String?,
    onBiometricUnlock: () -> Unit,
    onPasswordUnlock: (CharArray) -> Unit,
    onRecoveryUnlock: (String) -> Unit,
    onSignOut: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var recoveryInput by remember { mutableStateOf("") }
    var useRecovery by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.crypdrive_logo),
                contentDescription = "CrypDrive logo",
                modifier = Modifier.size(76.dp).clip(RoundedCornerShape(18.dp))
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.vault_locked_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.vault_locked_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(Modifier.height(24.dp))
            if (canUseBiometric) {
                Button(
                    onClick = onBiometricUnlock,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.unlock_biometric))
                }
                Spacer(Modifier.height(16.dp))
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = useRecovery, onCheckedChange = { useRecovery = it })
                Text("Use Paper Recovery Code instead", style = MaterialTheme.typography.bodySmall)
            }

            if (useRecovery) {
                OutlinedTextField(
                    value = recoveryInput,
                    onValueChange = { recoveryInput = it },
                    label = { Text("Paper Recovery Code") },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = {
                    if (useRecovery) {
                        val rec = recoveryInput.trim()
                        recoveryInput = ""
                        onRecoveryUnlock(rec)
                    } else {
                        val chars = password.toCharArray()
                        password = ""
                        onPasswordUnlock(chars)
                    }
                },
                enabled = if (useRecovery) recoveryInput.isNotBlank() else password.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(if (useRecovery) "Unlock with Recovery Code" else stringResource(R.string.unlock_password))
            }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { confirmSignOut = true }) {
                Text("Switch Account / Reset Session", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Reset Local Session?") },
            text = { Text("Clears local session credentials and biometric wrap. Encrypted files remain in your Telegram channel.") },
            confirmButton = {
                TextButton(onClick = { confirmSignOut = false; onSignOut() }) {
                    Text("Sign Out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveMainScreen(
    state: DriveUiState,
    cameraBackupEnabled: Boolean,
    canNavigateBack: Boolean,
    canNavigateForward: Boolean,
    accountDisplayName: String,
    telegramAccountName: String,
    telegramUsername: String,
    hasCustomAccountName: Boolean,
    localCacheBytes: Long,
    onUpdateCustomAccountName: (String?) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onCheckForUpdates: () -> Unit,
    onLinkOtherDevice: () -> Unit,
    onClearLocalCache: () -> Unit,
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
    onToggleTheme: () -> Unit,
    onToggleCameraBackup: (Boolean) -> Unit,
    onCreateFolder: (String) -> Unit,
    onPickUploadFiles: () -> Unit,
    onPickUploadFolder: () -> Unit,
    onDownloadNode: (Nodes) -> Unit,
    onExportAllFiles: () -> Unit,
    onDuplicateNode: (Nodes) -> Unit,
    onStreamNode: (Nodes) -> Unit,
    onLoadPreviewBytes: suspend (Nodes) -> ByteArray,
    onGetNodePath: (String) -> String,
    onGetChunkCount: (String) -> Int,
    onGetFolderSummary: (String) -> Pair<Int, Long>,
    onRenameNode: (Nodes, String) -> Unit,
    onMoveNodes: (List<Nodes>, String?) -> Unit,
    onSetNodesStarred: (List<Nodes>, Boolean) -> Unit,
    onTrashNodes: (List<Nodes>) -> Unit,
    onRestoreNodes: (List<Nodes>) -> Unit,
    onDeleteNodesForever: (List<Nodes>) -> Unit,
    onEmptyTrash: () -> Unit,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onPauseAllTransfers: () -> Unit,
    onResumeAllTransfers: () -> Unit,
    onRetryTransfer: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onCancelTransfer: (String) -> Unit,
    onClearCompletedTransfers: () -> Unit,
    onChangeVaultPassword: (CharArray) -> Unit,
    onVerifyIntegrity: () -> Unit,
    onRebuildIndex: () -> Unit,
    onSyncChannel: () -> Unit,
    onSignOut: () -> Unit,
    onLockNow: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var showAddSheet by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showModifiedMenu by remember { mutableStateOf(false) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var showEditAccountDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }
    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var deleteConfirmTargets by remember { mutableStateOf<List<Nodes>?>(null) }
    var moveTargets by remember { mutableStateOf<List<Nodes>?>(null) }
    var selectedNodeForSheet by remember { mutableStateOf<Nodes?>(null) }
    var renameTarget by remember { mutableStateOf<Nodes?>(null) }
    var infoTarget by remember { mutableStateOf<Nodes?>(null) }
    var previewTarget by remember { mutableStateOf<Nodes?>(null) }
    val selectedIds = remember { mutableStateListOf<String>() }

    LaunchedEffect(state.section, state.currentFolderId) {
        selectedIds.clear()
    }
    val selectedNodes = remember(state.items, selectedIds.toList()) {
        state.items.filter { it.id in selectedIds }
    }

    val activeTransferCount = remember(state.transfers) {
        state.transfers.count {
            it.state == "uploading" || it.state == "queued" || it.state == "waiting" || it.state == "paused"
        }
    }
    val trashCount = state.storageStats?.trashedCount ?: 0

    val sectionTitle = when {
        state.searchQuery.isNotBlank() -> "Search Results"
        state.section == DriveSection.HOME && state.fileTypeFilter != FileTypeFilter.ALL -> state.fileTypeFilter.label
        state.section == DriveSection.HOME -> "Home"
        state.section == DriveSection.FILES && state.fileTypeFilter != FileTypeFilter.ALL -> state.fileTypeFilter.label
        state.section == DriveSection.FILES -> state.breadcrumbs.lastOrNull()?.label ?: "My Drive"
        state.section == DriveSection.RECENT -> "Recent"
        state.section == DriveSection.STARRED -> "Starred"
        state.section == DriveSection.TRASH -> "Trash"
        state.section == DriveSection.TRANSFERS -> "Transfers"
        state.section == DriveSection.PHOTOS -> "Photos"
        state.section == DriveSection.VIDEOS -> "Videos"
        else -> "CrypDrive"
    }

    val handleNodeTap: (Nodes) -> Unit = { node ->
        if (selectedIds.isNotEmpty() || node.trashed_at != null) {
            if (node.id in selectedIds) selectedIds.remove(node.id) else selectedIds.add(node.id)
        } else if (node.type == "folder") {
            onOpenFolder(node.id)
        } else if (isAndroidStreamableMedia(node)) {
            onStreamNode(node)
        } else if (isAndroidImageOrText(node)) {
            previewTarget = node
        } else {
            selectedNodeForSheet = node
        }
    }

    val initialLetter = accountDisplayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "C"

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.widthIn(max = 310.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp)
                ) {
                    // Brand + Linked Account Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.crypdrive_logo),
                            contentDescription = "CrypDrive",
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                        )
                        Column(Modifier.weight(1f)) {
                            Text("CrypDrive", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                text = accountDisplayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    NavigationDrawerItem(
                        label = { Text("Home") },
                        icon = { Icon(Icons.Filled.Home, null) },
                        selected = state.section == DriveSection.HOME,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.HOME) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("My Drive") },
                        icon = { Icon(Icons.Filled.Folder, null) },
                        selected = state.section == DriveSection.FILES,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.FILES) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Recent") },
                        icon = { Icon(Icons.Filled.Schedule, null) },
                        selected = state.section == DriveSection.RECENT,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.RECENT) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Starred") },
                        icon = { Icon(Icons.Filled.Star, null) },
                        selected = state.section == DriveSection.STARRED,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.STARRED) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Trash") },
                        icon = { Icon(Icons.Filled.Delete, null) },
                        badge = if (trashCount > 0) ({ Text(trashCount.toString()) }) else null,
                        selected = state.section == DriveSection.TRASH,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.TRASH) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Transfers") },
                        icon = { Icon(Icons.Filled.SwapVert, null) },
                        badge = if (activeTransferCount > 0) ({ Text(activeTransferCount.toString()) }) else null,
                        selected = state.section == DriveSection.TRANSFERS,
                        onClick = { scope.launch { drawerState.close() }; onSelectSection(DriveSection.TRANSFERS) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    NavigationDrawerItem(
                        label = { Text("Link Another Device (QR)") },
                        icon = { Icon(Icons.Filled.QrCode2, null) },
                        selected = false,
                        onClick = { scope.launch { drawerState.close() }; onLinkOtherDevice() },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Sync from Telegram") },
                        icon = { Icon(Icons.Filled.Sync, null) },
                        selected = false,
                        onClick = { scope.launch { drawerState.close() }; onSyncChannel() },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("Settings") },
                        icon = { Icon(Icons.Filled.Settings, null) },
                        selected = false,
                        onClick = { scope.launch { drawerState.close() }; showSettingsDialog = true },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                    NavigationDrawerItem(
                        label = { Text("About CrypDrive") },
                        icon = { Icon(Icons.Filled.Info, null) },
                        selected = false,
                        onClick = { scope.launch { drawerState.close() }; showAboutDialog = true },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    // Storage summary card inside drawer (just like Google Drive Android)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { scope.launch { drawerState.close() }; showStorageDialog = true }
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Filled.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Encrypted Storage", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        }
                        LinearProgressIndicator(
                            progress = { if (state.storageUsedBytes > 0L) 0.15f else 0f },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp))
                        )
                        Text(
                            text = "${formatBytes(state.storageUsedBytes)} used • Unlimited Telegram Vault",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (selectedNodes.isNotEmpty()) {
                        // Contextual Selection Bar (Google Drive Android style)
                        val selectedBytes = remember(selectedNodes) { selectedNodes.filter { it.type == "file" }.sumOf { it.size } }
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = RoundedCornerShape(26.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { selectedIds.clear() }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear selection", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "${selectedNodes.size} selected",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = formatBytes(selectedBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                                IconButton(onClick = {
                                    selectedIds.clear()
                                    selectedIds.addAll(state.items.map { it.id })
                                }) {
                                    Icon(Icons.Filled.SelectAll, contentDescription = "Select all", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                if (state.section == DriveSection.TRASH) {
                                    IconButton(onClick = { onRestoreNodes(selectedNodes); selectedIds.clear() }) {
                                        Icon(Icons.Filled.RestoreFromTrash, contentDescription = "Restore", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    IconButton(onClick = { deleteConfirmTargets = selectedNodes }) {
                                        Icon(Icons.Filled.DeleteForever, contentDescription = "Delete forever", tint = MaterialTheme.colorScheme.error)
                                    }
                                } else {
                                    IconButton(onClick = { onSetNodesStarred(selectedNodes, true); selectedIds.clear() }) {
                                        Icon(Icons.Filled.Star, contentDescription = "Star", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    IconButton(onClick = { moveTargets = selectedNodes }) {
                                        Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = "Move", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    IconButton(onClick = { onTrashNodes(selectedNodes); selectedIds.clear() }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Trash", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    } else {
                        // Official Google Drive Android rounded Search Pill Bar
                        Surface(
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(26.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            tonalElevation = 2.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Filled.Menu, contentDescription = "Open menu")
                                }
                                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (state.searchQuery.isEmpty()) {
                                        Text(
                                            text = "Search in CrypDrive",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = state.searchQuery,
                                        onValueChange = onSearchChange,
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (state.searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { onSearchChange("") }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                    }
                                }
                                // Telegram Account Avatar Pill
                                Box(
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .clickable { showAccountDialog = true },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = initialLetter,
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    // Breadcrumbs only on My Drive (FILES) when inside a folder or history exists
                    if (state.section == DriveSection.FILES && (state.breadcrumbs.size > 1 || canNavigateBack || canNavigateForward)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onNavigateBack, enabled = canNavigateBack, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = onNavigateForward, enabled = canNavigateForward, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(18.dp))
                            }
                            state.breadcrumbs.forEachIndexed { idx, crumb ->
                                if (idx > 0) {
                                    Text(" › ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(
                                    onClick = { onOpenFolder(crumb.nodeId) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text(
                                        crumb.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (idx == state.breadcrumbs.lastIndex) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }

                    // Single sleek Header + Sort + Grid toggle row
                    if (state.section != DriveSection.TRANSFERS) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, start = 4.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = sectionTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (state.section == DriveSection.TRASH && state.items.isNotEmpty()) {
                                    TextButton(
                                        onClick = { confirmEmptyTrash = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text("Empty", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box {
                                    TextButton(
                                        onClick = { showSortMenu = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        val sortLabel = when (state.sortOrder) {
                                            SortOrder.NAME_ASC -> "Name"
                                            SortOrder.MODIFIED_DESC -> "Modified"
                                            SortOrder.SIZE_DESC -> "Size"
                                            SortOrder.TYPE_ASC -> "Type"
                                        }
                                        Text(
                                            sortLabel + if (state.sortReversed) " ↓" else " ↑",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.sort_name)) }, onClick = { showSortMenu = false; onSortChange(SortOrder.NAME_ASC) })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.sort_modified)) }, onClick = { showSortMenu = false; onSortChange(SortOrder.MODIFIED_DESC) })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.sort_size)) }, onClick = { showSortMenu = false; onSortChange(SortOrder.SIZE_DESC) })
                                        DropdownMenuItem(text = { Text("File type") }, onClick = { showSortMenu = false; onSortChange(SortOrder.TYPE_ASC) })
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text(if (state.sortReversed) "Order: Reversed ↓" else "Order: Default ↑") },
                                            onClick = { showSortMenu = false; onToggleSortDirection() }
                                        )
                                    }
                                }
                                IconButton(onClick = onToggleGrid, modifier = Modifier.size(40.dp)) {
                                    Icon(
                                        imageVector = if (state.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                                        contentDescription = "Toggle list or grid"
                                    )
                                }
                            }
                        }

                        // ONE single clean horizontal filter strip: Type chips + Modified date chip!
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FileTypeFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = state.fileTypeFilter == filter,
                                    onClick = { onFilterChange(filter) },
                                    label = { Text(filter.label, style = MaterialTheme.typography.labelMedium) }
                                )
                            }
                            Box {
                                FilterChip(
                                    selected = state.modifiedFilter != ModifiedFilter.ANY_TIME,
                                    onClick = { showModifiedMenu = true },
                                    label = { Text("${state.modifiedFilter.label} ▾", style = MaterialTheme.typography.labelMedium) }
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
                    } else {
                        // Simple clean title when on Transfers tab
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Transfers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (state.uploadSpeedBytesPerSec > 0L) {
                                Text(
                                    "${formatBytes(state.uploadSpeedBytesPerSec)}/s",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Slim live upload status card when uploading/queued/paused outside Transfers tab
                    if (state.section != DriveSection.TRANSFERS) {
                        val activeTransfer = state.transfers.firstOrNull {
                            it.state == "uploading" || it.state == "queued" || it.state == "paused" || it.state == "waiting"
                        }
                        if (activeTransfer != null) {
                            val progress = if (activeTransfer.total_bytes > 0L) {
                                (activeTransfer.done_bytes.toFloat() / activeTransfer.total_bytes.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                                    .clickable { onSelectSection(DriveSection.TRANSFERS) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                            ) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = (activeTransfer.target_name ?: activeTransfer.source) +
                                                    if (activeTransferCount > 1) " (+${activeTransferCount - 1})" else "",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${activeTransfer.state} • ${formatBytes(activeTransfer.done_bytes)} / ${formatBytes(activeTransfer.total_bytes)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (activeTransfer.state == "paused") {
                                            TextButton(onClick = { onResumeTransfer(activeTransfer.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Resume") }
                                        } else {
                                            TextButton(onClick = { onPauseTransfer(activeTransfer.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Pause") }
                                        }
                                    }
                                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)))
                                }
                            }
                        }
                    }
                }
            },
            floatingActionButton = {
                if (state.section != DriveSection.TRANSFERS && state.section != DriveSection.TRASH) {
                    FloatingActionButton(
                        onClick = { showAddSheet = true },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "New or Upload")
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = state.section == DriveSection.HOME || state.section == DriveSection.RECENT,
                        onClick = { onSelectSection(DriveSection.HOME) },
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_home)) }
                    )
                    NavigationBarItem(
                        selected = state.section == DriveSection.STARRED,
                        onClick = { onSelectSection(DriveSection.STARRED) },
                        icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                        label = { Text(stringResource(R.string.section_starred)) }
                    )
                    NavigationBarItem(
                        selected = state.section == DriveSection.FILES,
                        onClick = { onSelectSection(DriveSection.FILES) },
                        icon = { Icon(Icons.Filled.Folder, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_files)) }
                    )
                    NavigationBarItem(
                        selected = state.section == DriveSection.TRANSFERS,
                        onClick = { onSelectSection(DriveSection.TRANSFERS) },
                        icon = {
                            if (activeTransferCount > 0) {
                                BadgedBox(badge = { Badge { Text(activeTransferCount.toString()) } }) {
                                    Icon(Icons.Filled.SwapVert, contentDescription = null)
                                }
                            } else {
                                Icon(Icons.Filled.SwapVert, contentDescription = null)
                            }
                        },
                        label = { Text(stringResource(R.string.nav_transfers)) }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (state.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter))
                }

                if (state.section == DriveSection.TRANSFERS) {
                    TransferListPane(
                        transfers = state.transfers,
                        downloads = state.downloads,
                        uploadSpeedBytesPerSec = state.uploadSpeedBytesPerSec,
                        onPause = onPauseTransfer,
                        onResume = onResumeTransfer,
                        onPauseAll = onPauseAllTransfers,
                        onResumeAll = onResumeAllTransfers,
                        onRetry = onRetryTransfer,
                        onRetryAllFailed = onRetryAllFailed,
                        onCancel = onCancelTransfer,
                        onClearCompleted = onClearCompletedTransfers
                    )
                } else if (state.items.isEmpty()) {
                    val emptyMsg = when {
                        state.searchQuery.isNotBlank() -> "No files match '${state.searchQuery}'"
                        state.fileTypeFilter != FileTypeFilter.ALL -> "No ${state.fileTypeFilter.label.lowercase()} found in your Drive"
                        state.modifiedFilter != ModifiedFilter.ANY_TIME -> "No files modified in ${state.modifiedFilter.label.lowercase()}"
                        state.section == DriveSection.STARRED -> "No starred files yet"
                        state.section == DriveSection.TRASH -> "Trash is empty"
                        state.section == DriveSection.RECENT -> "No recent files yet"
                        else -> stringResource(R.string.empty_folder)
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = when (state.section) {
                                    DriveSection.TRASH -> Icons.Filled.DeleteOutline
                                    DriveSection.STARRED -> Icons.Filled.StarOutline
                                    else -> Icons.Filled.CloudQueue
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(56.dp)
                            )
                            Text(emptyMsg, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                            if (state.section == DriveSection.HOME || state.section == DriveSection.FILES) {
                                if (state.fileTypeFilter != FileTypeFilter.ALL || state.modifiedFilter != ModifiedFilter.ANY_TIME) {
                                    OutlinedButton(onClick = {
                                        onFilterChange(FileTypeFilter.ALL)
                                        onModifiedFilterChange(ModifiedFilter.ANY_TIME)
                                    }) { Text("Clear Filters") }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = onPickUploadFiles) { Text(stringResource(R.string.action_upload_files)) }
                                        OutlinedButton(onClick = onPickUploadFolder) { Text("Upload folder") }
                                    }
                                }
                            }
                        }
                    }
                } else if (state.isGridView) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 158.dp),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 92.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.items, key = { it.id }) { node ->
                            val isSelected = node.id in selectedIds
                            val folderSummary = remember(node.id, state.storageUsedBytes) {
                                if (node.type == "folder") onGetFolderSummary(node.id) else null
                            }
                            NodeGridCard(
                                node = node,
                                folderSummary = folderSummary,
                                isSelected = isSelected,
                                onToggleSelect = {
                                    if (isSelected) selectedIds.remove(node.id) else selectedIds.add(node.id)
                                },
                                onClick = { handleNodeTap(node) },
                                onMoreClick = { selectedNodeForSheet = node }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(top = 4.dp, bottom = 92.dp)
                    ) {
                        items(state.items, key = { it.id }) { node ->
                            val isSelected = node.id in selectedIds
                            val folderSummary = remember(node.id, state.storageUsedBytes) {
                                if (node.type == "folder") onGetFolderSummary(node.id) else null
                            }
                            NodeListRow(
                                node = node,
                                folderSummary = folderSummary,
                                isSelected = isSelected,
                                onToggleSelect = {
                                    if (isSelected) selectedIds.remove(node.id) else selectedIds.add(node.id)
                                },
                                onClick = { handleNodeTap(node) },
                                onMoreClick = { selectedNodeForSheet = node }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 72.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                    }
                }
            }
        }
    }

    // Add / Upload Bottom Sheet
    if (showAddSheet) {
        ModalBottomSheet(onDismissRequest = { showAddSheet = false }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 28.dp)) {
                Text(
                    text = "Create New",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                HorizontalDivider()
                SheetActionRow(Icons.Filled.CreateNewFolder, stringResource(R.string.action_new_folder)) {
                    showAddSheet = false
                    showNewFolderDialog = true
                }
                SheetActionRow(Icons.Filled.UploadFile, stringResource(R.string.action_upload_files)) {
                    showAddSheet = false
                    onPickUploadFiles()
                }
                SheetActionRow(Icons.Filled.DriveFolderUpload, "Upload folder") {
                    showAddSheet = false
                    onPickUploadFolder()
                }
            }
        }
    }

    // File / Folder Actions Bottom Sheet
    val activeNode = selectedNodeForSheet
    if (activeNode != null) {
        ModalBottomSheet(onDismissRequest = { selectedNodeForSheet = null }) {
            val badge = remember(activeNode.id, activeNode.mime, activeNode.name, activeNode.type) {
                resolveAndroidFileBadge(activeNode)
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FileBadgeIcon(badge = badge, sizeDp = 40)
                    Column(Modifier.weight(1f)) {
                        Text(activeNode.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = if (activeNode.type == "folder") "Folder" else "${formatBytes(activeNode.size)} • ${formatShortDateAndroid(activeNode.modified)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider()
                if (activeNode.trashed_at != null) {
                    SheetActionRow(Icons.Filled.RestoreFromTrash, stringResource(R.string.action_restore)) {
                        selectedNodeForSheet = null
                        onRestoreNodes(listOf(activeNode))
                    }
                    SheetActionRow(Icons.Filled.DeleteForever, stringResource(R.string.action_delete_forever)) {
                        selectedNodeForSheet = null
                        deleteConfirmTargets = listOf(activeNode)
                    }
                } else {
                    if (activeNode.type == "folder") {
                        SheetActionRow(Icons.Filled.FolderOpen, stringResource(R.string.action_open)) {
                            selectedNodeForSheet = null
                            onOpenFolder(activeNode.id)
                        }
                    } else {
                        if (isAndroidStreamableMedia(activeNode)) {
                            SheetActionRow(Icons.Filled.PlayArrow, "Play in CrypDrive Player") {
                                selectedNodeForSheet = null
                                onStreamNode(activeNode)
                            }
                        }
                        if (isAndroidImageOrText(activeNode)) {
                            SheetActionRow(Icons.Filled.Visibility, "Preview") {
                                selectedNodeForSheet = null
                                previewTarget = activeNode
                            }
                        }
                        SheetActionRow(Icons.Filled.Download, stringResource(R.string.action_download)) {
                            selectedNodeForSheet = null
                            onDownloadNode(activeNode)
                        }
                        SheetActionRow(Icons.Filled.ContentCopy, "Make a copy") {
                            selectedNodeForSheet = null
                            onDuplicateNode(activeNode)
                        }
                    }
                    SheetActionRow(Icons.Filled.DriveFileRenameOutline, stringResource(R.string.action_rename)) {
                        selectedNodeForSheet = null
                        renameTarget = activeNode
                    }
                    SheetActionRow(Icons.AutoMirrored.Filled.DriveFileMove, stringResource(R.string.action_move)) {
                        selectedNodeForSheet = null
                        moveTargets = listOf(activeNode)
                    }
                    if (activeNode.parent_id != null || state.section != DriveSection.FILES) {
                        SheetActionRow(Icons.Filled.FolderOpen, "Show file location") {
                            selectedNodeForSheet = null
                            onOpenFolder(activeNode.parent_id)
                        }
                    }
                    SheetActionRow(
                        icon = if (activeNode.starred == 1L) Icons.Filled.Star else Icons.Filled.StarOutline,
                        label = if (activeNode.starred == 1L) stringResource(R.string.action_unstar) else stringResource(R.string.action_star)
                    ) {
                        selectedNodeForSheet = null
                        onSetNodesStarred(listOf(activeNode), activeNode.starred == 0L)
                    }
                    SheetActionRow(Icons.Filled.Info, stringResource(R.string.action_info)) {
                        selectedNodeForSheet = null
                        infoTarget = activeNode
                    }
                    SheetActionRow(Icons.Filled.ContentCopy, "Copy Name") {
                        copyTextAndroid(context, "CrypDrive Name", activeNode.name)
                        selectedNodeForSheet = null
                    }
                    SheetActionRow(Icons.Filled.Link, "Copy Path") {
                        copyTextAndroid(context, "CrypDrive Path", "${onGetNodePath(activeNode.id)} / ${activeNode.name}")
                        selectedNodeForSheet = null
                    }
                    SheetActionRow(Icons.Filled.Delete, stringResource(R.string.action_trash)) {
                        selectedNodeForSheet = null
                        onTrashNodes(listOf(activeNode))
                    }
                }
            }
        }
    }

    // Account Sheet (Google Drive avatar popup)
    if (showAccountDialog) {
        AlertDialog(
            onDismissRequest = { showAccountDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(initialLetter, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(accountDisplayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = buildString {
                            if (telegramAccountName.isNotBlank()) append("Telegram: $telegramAccountName")
                            if (telegramUsername.isNotBlank()) {
                                if (isNotEmpty()) append(" • ")
                                append("@$telegramUsername")
                            }
                            if (isEmpty()) append("Linked Telegram account")
                        }
                        Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showAccountDialog = false; showEditAccountDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Edit, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Edit Display Name")
                    }
                    OutlinedButton(onClick = { showAccountDialog = false; onLinkOtherDevice() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.QrCode2, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Link Another Device (QR)")
                    }
                    OutlinedButton(onClick = { showAccountDialog = false; showStorageDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Cloud, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Storage (${formatBytes(state.storageUsedBytes)})")
                    }
                    OutlinedButton(onClick = { showAccountDialog = false; showSettingsDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Settings, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Settings")
                    }
                    OutlinedButton(onClick = { showAccountDialog = false; showAboutDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Info, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("About CrypDrive")
                    }
                    HorizontalDivider()
                    Button(onClick = { showAccountDialog = false; onLockNow() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Lock, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Lock Vault Now")
                    }
                    TextButton(onClick = { showAccountDialog = false; confirmSignOut = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Sign Out / Switch Account", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAccountDialog = false }) { Text("Close") } }
        )
    }

    if (showEditAccountDialog) {
        var nameInput by remember { mutableStateOf(accountDisplayName) }
        AlertDialog(
            onDismissRequest = { showEditAccountDialog = false },
            title = { Text("CrypDrive Account Name", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "No separate CrypDrive account is created — by default, your linked Telegram name is shown. Rename it anytime below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (telegramAccountName.isNotBlank() || telegramUsername.isNotBlank()) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                            Text(
                                text = "Linked Telegram: ${telegramAccountName.ifBlank { "Telegram User" }}" +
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
                Button(enabled = nameInput.isNotBlank(), onClick = { showEditAccountDialog = false; onUpdateCustomAccountName(nameInput.trim()) }) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hasCustomAccountName && telegramAccountName.isNotBlank()) {
                        TextButton(onClick = { showEditAccountDialog = false; onUpdateCustomAccountName(null) }) { Text("Use Telegram Name") }
                    }
                    TextButton(onClick = { showEditAccountDialog = false }) { Text("Cancel") }
                }
            }
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(
                        painter = painterResource(R.drawable.crypdrive_logo),
                        contentDescription = "CrypDrive",
                        modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                    )
                    Column {
                        Text("About CrypDrive", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("v1.0.0 • Android", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Developed by Abhay Taknet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text("@abhaytaknet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            Button(
                                onClick = { onOpenExternalUrl("https://github.com/abhaytaknet") },
                                modifier = Modifier.padding(top = 4.dp)
                            ) { Text("GitHub: github.com/abhaytaknet") }
                        }
                    }

                    Text("How to Use", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("• Connect your own Telegram API keys once (or scan a QR code from Windows, Linux, or another phone).", style = MaterialTheme.typography.bodySmall)
                    Text("• Upload files or entire folders via '+'. Uploads encrypt locally on your phone (AES-256-GCM) before going to Telegram.", style = MaterialTheme.typography.bodySmall)
                    Text("• Single-tap any movie or audio file to play inside CrypDrive Player (dual-audio, subtitles, speed, rotate fullscreen).", style = MaterialTheme.typography.bodySmall)
                    Text("• Tap 'Link Another Device (QR)' to pair Windows, Linux, or another phone over encrypted local Wi-Fi.", style = MaterialTheme.typography.bodySmall)

                    HorizontalDivider()
                    Text("Privacy & Open Source", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "No custom cloud server. Every file is encrypted with AES-256-GCM (PDRV v1) and stored in your private Telegram channel. Local index uses SQLCipher + Android Keystore biometric wrap.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Unofficial client using the Telegram API (not affiliated with Telegram). Uses Media3/ExoPlayer, TDLib, SQLCipher, BouncyCastle, CameraX, ZXing, Jetpack Compose.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { Button(onClick = { showAboutDialog = false }) { Text("Close") } }
        )
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text(stringResource(R.string.action_new_folder)) },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = folderName.isNotBlank(),
                    onClick = { val name = folderName.trim(); showNewFolderDialog = false; onCreateFolder(name) }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    val renaming = renameTarget
    if (renaming != null) {
        var newName by remember(renaming.id) { mutableStateOf(renaming.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.action_rename)) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = { val clean = newName.trim(); renameTarget = null; onRenameNode(renaming, clean) }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    val info = infoTarget
    if (info != null) {
        val pathLabel = remember(info.id) { onGetNodePath(info.id) }
        val chunkCount = remember(info.id) { if (info.type == "file") onGetChunkCount(info.id) else 0 }
        val folderSum = remember(info.id) { if (info.type == "folder") onGetFolderSummary(info.id) else null }
        AlertDialog(
            onDismissRequest = { infoTarget = null },
            title = { Text(info.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Type: ${info.type}")
                    Text("Location: $pathLabel")
                    if (folderSum != null) {
                        Text("Contains: ${folderSum.first} file(s) • ${formatBytes(folderSum.second)}")
                    } else {
                        Text("Size: ${formatBytes(info.size)} (${info.size} bytes)")
                        Text("Encrypted chunks: $chunkCount (PDRV v1 AES-256-GCM)")
                    }
                    if (!info.mime.isNullOrBlank()) Text("MIME: ${info.mime}")
                    Text("Starred: ${if (info.starred == 1L) "Yes" else "No"}")
                    Text("Created: ${DateFormat.getDateTimeInstance().format(Date(info.created))}")
                    Text("Modified: ${DateFormat.getDateTimeInstance().format(Date(info.modified))}")
                }
            },
            confirmButton = {
                Button(onClick = { infoTarget = null }) { Text("OK") }
            }
        )
    }

    val preview = previewTarget
    if (preview != null) {
        val previewable = remember(state.items) { state.items.filter { isAndroidImageOrText(it) } }
        val idx = previewable.indexOfFirst { it.id == preview.id }
        val prevNode = if (idx > 0) previewable[idx - 1] else null
        val nextNode = if (idx >= 0 && idx < previewable.lastIndex) previewable[idx + 1] else null
        AndroidFilePreviewDialog(
            node = preview,
            onLoadBytes = onLoadPreviewBytes,
            onDownload = { onDownloadNode(preview) },
            onPrevious = prevNode?.let { p -> { previewTarget = p } },
            onNext = nextNode?.let { n -> { previewTarget = n } },
            onDismiss = { previewTarget = null }
        )
    }

    val stats = state.storageStats
    if (showStorageDialog && stats != null) {
        val total = stats.totalUsedBytes.coerceAtLeast(1L)
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            title = { Text("Storage Dashboard") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(formatBytes(stats.totalUsedBytes), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("${stats.fileCount} files • ${stats.folderCount} folders • Trash: ${formatBytes(stats.trashBytes)}", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    stats.byCategoryBytes.entries.sortedByDescending { it.value }.forEach { (cat, bytes) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(cat.label, style = MaterialTheme.typography.bodySmall)
                                Text(formatBytes(bytes), style = MaterialTheme.typography.labelSmall)
                            }
                            LinearProgressIndicator(progress = { (bytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { showStorageDialog = false }) { Text("Close") } }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Account", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(accountDisplayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                if (telegramAccountName.isNotBlank() || telegramUsername.isNotBlank()) {
                                    Text(
                                        text = telegramAccountName + if (telegramUsername.isNotBlank()) " (@$telegramUsername)" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            TextButton(onClick = { showSettingsDialog = false; showEditAccountDialog = true }) { Text("Edit") }
                        }
                    }
                    HorizontalDivider()
                    Text("Appearance & Backup", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.setting_dark_theme))
                        Switch(checked = state.isDarkTheme, onCheckedChange = { onToggleTheme() })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Camera Backup (Wi-Fi)")
                        Switch(checked = cameraBackupEnabled, onCheckedChange = onToggleCameraBackup)
                    }
                    HorizontalDivider()
                    Text("Devices & Data", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onLinkOtherDevice() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Link Another Device (QR)") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; showStorageDialog = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Storage Dashboard (${formatBytes(state.storageUsedBytes)})") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onExportAllFiles() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Export All Files…") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onClearLocalCache() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Clear Local Cache (${formatBytes(localCacheBytes)})") }
                    HorizontalDivider()
                    Text("Security & Sync", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onSyncChannel() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Sync from Telegram") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onVerifyIntegrity() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Verify Local Index Integrity") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onRebuildIndex() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_rebuild_index)) }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; showChangePasswordDialog = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Change Vault Password") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onOpenBatterySettings() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_battery_opt)) }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onCheckForUpdates() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Check for Updates (v1.0.0)") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; showAboutDialog = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("About & How to Use CrypDrive") }
                    HorizontalDivider()
                    Button(
                        onClick = { showSettingsDialog = false; onLockNow() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_lock_now)) }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; confirmSignOut = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Sign Out / Switch Account", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { showSettingsDialog = false }) { Text("Close") } }
        )
    }

    // Move Dialog with inline "+ Add" new folder creation!
    val movingList = moveTargets
    if (!movingList.isNullOrEmpty()) {
        val excluded = remember(movingList, state.availableFolders) {
            movingList.flatMap { collectExcludedAndroidFolderIds(it.id, state.availableFolders) }.toSet()
        }
        val choices = state.availableFolders.filter { it.id !in excluded }
        val canMoveToRoot = movingList.any { it.parent_id != null }
        var newSubName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { moveTargets = null },
            title = { Text(if (movingList.size == 1) "Move '${movingList.first().name}' to…" else "Move ${movingList.size} items to…") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (canMoveToRoot) {
                        OutlinedButton(
                            onClick = { moveTargets = null; onMoveNodes(movingList, null); selectedIds.clear() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.my_drive)) }
                    }
                    for (folder in choices) {
                        OutlinedButton(
                            onClick = { moveTargets = null; onMoveNodes(movingList, folder.id); selectedIds.clear() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Create new folder:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            confirmButton = {
                TextButton(onClick = { moveTargets = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    val deletingList = deleteConfirmTargets
    if (!deletingList.isNullOrEmpty()) {
        AlertDialog(
            onDismissRequest = { deleteConfirmTargets = null },
            title = { Text(if (deletingList.size == 1) "Delete permanently?" else "Delete ${deletingList.size} items permanently?") },
            text = { Text("Selected items (and any files inside deleted folders) will be permanently deleted from Telegram. This cannot be undone.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = { deleteConfirmTargets = null; onDeleteNodesForever(deletingList); selectedIds.clear() }
                ) { Text(stringResource(R.string.action_delete_forever)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTargets = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (confirmEmptyTrash) {
        AlertDialog(
            onDismissRequest = { confirmEmptyTrash = false },
            title = { Text("Empty Trash?") },
            text = { Text("Permanently delete all ${state.items.size} item(s) in Trash from Telegram?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = { confirmEmptyTrash = false; onEmptyTrash() }
                ) { Text("Empty Trash") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmptyTrash = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (showChangePasswordDialog) {
        var newPass by remember { mutableStateOf("") }
        var confirmPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showChangePasswordDialog = false },
            title = { Text("Change Vault Password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newPass,
                        onValueChange = { newPass = it },
                        label = { Text("New Password (12+ chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPass,
                        onValueChange = { confirmPass = it },
                        label = { Text("Confirm Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newPass.length >= 12 && newPass == confirmPass,
                    onClick = {
                        val chars = newPass.toCharArray()
                        newPass = ""
                        confirmPass = ""
                        showChangePasswordDialog = false
                        onChangeVaultPassword(chars)
                    }
                ) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showChangePasswordDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign Out & Reset?") },
            text = { Text("Logs out of Telegram on this device and clears local session config.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = { confirmSignOut = false; onSignOut() }
                ) { Text("Sign Out") }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

private data class AndroidFileBadge(val icon: ImageVector, val fg: Color, val bg: Color)

private fun resolveAndroidFileBadge(node: Nodes): AndroidFileBadge {
    if (node.type == "folder") {
        return AndroidFileBadge(Icons.Filled.Folder, Color(0xFF2563EB), Color(0xFFDBEAFE))
    }
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic") ->
            AndroidFileBadge(Icons.Filled.Image, Color(0xFF16A34A), Color(0xFFDCFCE7))
        mime.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp", "ts", "flv") ->
            AndroidFileBadge(Icons.Filled.Movie, Color(0xFF9333EA), Color(0xFFF3E8FF))
        mime.startsWith("audio/") || ext in setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma") ->
            AndroidFileBadge(Icons.Filled.AudioFile, Color(0xFFD97706), Color(0xFFFEF3C7))
        mime == "application/pdf" || ext == "pdf" ->
            AndroidFileBadge(Icons.Filled.PictureAsPdf, Color(0xFFDC2626), Color(0xFFFEE2E2))
        ext in setOf("doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "csv", "ppt", "pptx", "json", "xml") || mime.startsWith("text/") ->
            AndroidFileBadge(Icons.Filled.Description, Color(0xFF0284C7), Color(0xFFE0F2FE))
        ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") ->
            AndroidFileBadge(Icons.Filled.FolderZip, Color(0xFFEA580C), Color(0xFFFFEDD5))
        else -> AndroidFileBadge(Icons.AutoMirrored.Filled.InsertDriveFile, Color(0xFF475569), Color(0xFFE2E8F0))
    }
}

@Composable
private fun FileBadgeIcon(badge: AndroidFileBadge, sizeDp: Int = 42) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(badge.bg),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = badge.icon,
            contentDescription = null,
            tint = badge.fg,
            modifier = Modifier.size((sizeDp * 0.56f).dp)
        )
    }
}

private fun collectExcludedAndroidFolderIds(rootId: String, folders: List<Nodes>): Set<String> {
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

@Composable
private fun NodeListRow(
    node: Nodes,
    folderSummary: Pair<Int, Long>?,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val badge = remember(node.id, node.mime, node.name, node.type) { resolveAndroidFileBadge(node) }
    val trashBadge = trashDaysLeftLabel(node.trashed_at)
    val subtitle = when {
        node.type == "folder" && folderSummary != null -> {
            val (cnt, bytes) = folderSummary
            if (cnt == 0) "Empty folder" else "$cnt file${if (cnt == 1) "" else "s"} • ${formatBytes(bytes)}"
        }
        node.type == "folder" -> "Folder"
        else -> "${formatShortDateAndroid(node.modified)} • ${formatBytes(node.size)}"
    } + if (trashBadge != null) " • $trashBadge" else ""

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleSelect),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Check, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(22.dp))
                }
            } else {
                FileBadgeIcon(badge = badge, sizeDp = 42)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (trashBadge != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (node.starred == 1L) {
            Icon(
                Icons.Filled.Star,
                contentDescription = "Starred",
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(18.dp).padding(end = 2.dp)
            )
        }
        IconButton(onClick = onMoreClick, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
        }
    }
}

@Composable
private fun NodeGridCard(
    node: Nodes,
    folderSummary: Pair<Int, Long>?,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val badge = remember(node.id, node.mime, node.name, node.type) { resolveAndroidFileBadge(node) }
    val trashBadge = trashDaysLeftLabel(node.trashed_at)
    val subtitle = when {
        node.type == "folder" && folderSummary != null -> {
            val (cnt, bytes) = folderSummary
            if (cnt == 0) "Empty folder" else "$cnt • ${formatBytes(bytes)}"
        }
        node.type == "folder" -> "Folder"
        else -> formatBytes(node.size)
    } + if (trashBadge != null) " • $trashBadge" else ""

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggleSelect),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    } else {
                        FileBadgeIcon(badge = badge, sizeDp = 40)
                    }
                }
                IconButton(onClick = onMoreClick, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More actions", modifier = Modifier.size(20.dp))
                }
            }
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 38.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (trashBadge != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (node.starred == 1L) {
                    Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

private fun formatShortDateAndroid(epochMillis: Long): String =
    runCatching { SimpleDateFormat("dd MMM", Locale.getDefault()).format(Date(epochMillis)) }.getOrDefault("")

private fun trashDaysLeftLabel(trashedAtMillis: Long?): String? {
    if (trashedAtMillis == null) return null
    val retentionMs = 30L * 24L * 60L * 60L * 1000L
    val remainingMs = (trashedAtMillis + retentionMs) - System.currentTimeMillis()
    val days = (remainingMs / (24L * 60L * 60L * 1000L)).coerceAtLeast(0L)
    return "${days}d left"
}

private fun copyTextAndroid(context: Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }
}

private fun isAndroidImageOrText(node: Nodes): Boolean {
    if (node.type != "file") return false
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return mime.startsWith("image/") || mime.startsWith("text/") || mime == "application/json" ||
        ext in setOf("jpg", "jpeg", "png", "webp", "gif", "txt", "md", "json", "csv", "log", "xml")
}

@Composable
private fun AndroidFilePreviewDialog(
    node: Nodes,
    onLoadBytes: suspend (Nodes) -> ByteArray,
    onDownload: () -> Unit,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var loading by remember(node.id) { mutableStateOf(true) }
    var errMsg by remember(node.id) { mutableStateOf<String?>(null) }
    var imgBmp by remember(node.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var txt by remember(node.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(node.id) {
        loading = true
        imgBmp = null
        txt = null
        errMsg = null
        runCatching {
            val bytes = withContext(Dispatchers.IO) { onLoadBytes(node) }
            val mime = node.mime?.lowercase().orEmpty()
            val ext = node.name.substringAfterLast('.', "").lowercase()
            if (mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif")) {
                imgBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else {
                txt = String(bytes, StandardCharsets.UTF_8)
            }
        }.onFailure { errMsg = it.message ?: "Preview failed" }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Box(Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 380.dp), contentAlignment = Alignment.Center) {
                when {
                    loading -> CircularProgressIndicator()
                    errMsg != null -> Text(errMsg!!, color = MaterialTheme.colorScheme.error)
                    imgBmp != null -> Image(bitmap = imgBmp!!.asImageBitmap(), contentDescription = node.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
                    txt != null -> Text(txt!!, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
                    else -> Text("Preview unavailable.")
                }
            }
        },
        confirmButton = { Button(onClick = onDownload) { Text(stringResource(R.string.action_download)) } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onPrevious != null) TextButton(onClick = onPrevious) { Text("← Prev") }
                if (onNext != null) TextButton(onClick = onNext) { Text("Next →") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

@Composable
private fun TransferListPane(
    transfers: List<Transfers>,
    downloads: List<DownloadTransferItem>,
    uploadSpeedBytesPerSec: Long,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetry: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onCancel: (String) -> Unit,
    onClearCompleted: () -> Unit
) {
    if (transfers.isEmpty() && downloads.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.SwapVert, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                Text(stringResource(R.string.empty_transfers), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    val hasActive = transfers.any { it.state == "uploading" || it.state == "queued" || it.state == "waiting" }
    val hasPaused = transfers.any { it.state == "paused" }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasActive) OutlinedButton(onClick = onPauseAll) { Text("Pause All") }
            if (hasPaused) OutlinedButton(onClick = onResumeAll) { Text("Resume All") }
            if (transfers.any { it.state == "failed" }) OutlinedButton(onClick = onRetryAllFailed) { Text("Retry Failed") }
            if (transfers.any { it.state == "done" } || downloads.any { it.state != "downloading" }) {
                TextButton(onClick = onClearCompleted) { Text("Clear Done") }
            }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (downloads.isNotEmpty()) {
                item { Text("Downloads (${downloads.size})", fontWeight = FontWeight.Bold) }
                items(downloads, key = { "dl_${it.id}" }) { d ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${d.state} • ${formatBytes(d.doneBytes)} / ${formatBytes(d.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val prog = if (d.totalBytes > 0L) (d.doneBytes.toFloat() / d.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth())
                            if (!d.error.isNullOrBlank()) Text(d.error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            if (transfers.isNotEmpty()) {
                item { Text("Uploads (${transfers.size})", fontWeight = FontWeight.Bold) }
                items(transfers, key = { "ul_${it.id}" }) { t ->
                    val etaText = if (t.state == "uploading" && uploadSpeedBytesPerSec > 0L && t.total_bytes > t.done_bytes) {
                        val secs = ((t.total_bytes - t.done_bytes) / uploadSpeedBytesPerSec).coerceAtLeast(1L)
                        " • ETA ${formatEta(secs)}"
                    } else ""
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(t.target_name ?: t.source, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${t.state} • ${formatBytes(t.done_bytes)} / ${formatBytes(t.total_bytes)}$etaText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val progress = if (t.total_bytes > 0L) (t.done_bytes.toFloat() / t.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            val errorText = t.error
                            if (!errorText.isNullOrBlank()) {
                                Text(errorText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (t.state != "done") {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (t.state == "uploading" || t.state == "queued" || t.state == "waiting") {
                                        OutlinedButton(onClick = { onPause(t.id) }) { Text("Pause") }
                                    }
                                    if (t.state == "paused") {
                                        Button(onClick = { onResume(t.id) }) { Text("Resume") }
                                    }
                                    if (t.state == "failed" || t.state == "waiting") {
                                        OutlinedButton(onClick = { onRetry(t.id) }) { Text("Retry") }
                                    }
                                    TextButton(onClick = { onCancel(t.id) }) {
                                        Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatEta(seconds: Long): String = when {
    seconds < 60L -> "${seconds}s"
    seconds < 3600L -> "${seconds / 60L}m ${seconds % 60L}s"
    else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m"
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
