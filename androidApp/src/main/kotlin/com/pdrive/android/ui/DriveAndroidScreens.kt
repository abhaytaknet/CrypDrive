package com.pdrive.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.android.R
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.session.DriveSection
import com.pdrive.shared.session.DriveUiState
import com.pdrive.shared.session.SortOrder
import java.text.DateFormat
import java.util.Date

val PDriveDarkColors = darkColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8)
)

val PDriveLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE2E8F0),
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569)
)

@Composable
fun VaultLockScreen(
    canUseBiometric: Boolean,
    errorMessage: String?,
    onBiometricUnlock: () -> Unit,
    onPasswordUnlock: (CharArray) -> Unit
) {
    var password by remember { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(16.dp))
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Filled.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.unlock_biometric))
                }
                Spacer(Modifier.height(16.dp))
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.password_label)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = {
                    val chars = password.toCharArray()
                    password = ""
                    onPasswordUnlock(chars)
                },
                enabled = password.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.unlock_password))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveMainScreen(
    state: DriveUiState,
    onSelectSection: (DriveSection) -> Unit,
    onOpenFolder: (String?) -> Unit,
    onSearchChange: (String) -> Unit,
    onSortChange: (SortOrder) -> Unit,
    onToggleGrid: () -> Unit,
    onToggleTheme: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onPickUploadFiles: () -> Unit,
    onDownloadNode: (Nodes) -> Unit,
    onRenameNode: (Nodes, String) -> Unit,
    onMoveNodeToRoot: (Nodes) -> Unit,
    onToggleStar: (Nodes) -> Unit,
    onTrashNode: (Nodes) -> Unit,
    onRestoreNode: (Nodes) -> Unit,
    onDeleteForever: (Nodes) -> Unit,
    onRebuildIndex: () -> Unit,
    onSyncChannel: () -> Unit,
    onLockNow: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    var showAddSheet by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var selectedNodeForSheet by remember { mutableStateOf<Nodes?>(null) }
    var renameTarget by remember { mutableStateOf<Nodes?>(null) }
    var infoTarget by remember { mutableStateOf<Nodes?>(null) }

    Scaffold(
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text(stringResource(R.string.search_hint)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onToggleGrid,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (state.isGridView) Icons.Filled.ViewList else Icons.Filled.GridView,
                            contentDescription = "Toggle view"
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showSortMenu = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sort_name)) },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.NAME_ASC) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sort_modified)) },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.MODIFIED_DESC) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sort_size)) },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.SIZE_DESC) }
                            )
                        }
                    }
                    IconButton(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title))
                    }
                }

                if (state.section == DriveSection.FILES && state.breadcrumbs.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.breadcrumbs.forEachIndexed { idx, crumb ->
                            if (idx > 0) {
                                Text(" / ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(
                                onClick = { onOpenFolder(crumb.nodeId) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Text(crumb.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                if (state.section == DriveSection.HOME || state.section == DriveSection.RECENT ||
                    state.section == DriveSection.STARRED || state.section == DriveSection.TRASH
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = state.section == DriveSection.RECENT,
                            onClick = { onSelectSection(DriveSection.RECENT) },
                            label = { Text(stringResource(R.string.section_recent)) }
                        )
                        FilterChip(
                            selected = state.section == DriveSection.STARRED,
                            onClick = { onSelectSection(DriveSection.STARRED) },
                            label = { Text(stringResource(R.string.section_starred)) }
                        )
                        FilterChip(
                            selected = state.section == DriveSection.TRASH,
                            onClick = { onSelectSection(DriveSection.TRASH) },
                            label = { Text(stringResource(R.string.section_trash)) }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddSheet = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add")
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = state.section == DriveSection.HOME || state.section == DriveSection.RECENT ||
                        state.section == DriveSection.STARRED || state.section == DriveSection.TRASH,
                    onClick = { onSelectSection(DriveSection.HOME) },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_home)) }
                )
                NavigationBarItem(
                    selected = state.section == DriveSection.PHOTOS,
                    onClick = { onSelectSection(DriveSection.PHOTOS) },
                    icon = { Icon(Icons.Filled.PhotoLibrary, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_photos)) }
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
                    icon = { Icon(Icons.Filled.SwapVert, contentDescription = null) },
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
                TransferListPane(transfers = state.transfers)
            } else if (state.items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.empty_folder),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (state.isGridView) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.items, key = { it.id }) { node ->
                        NodeGridCard(
                            node = node,
                            onClick = {
                                if (node.type == "folder") onOpenFolder(node.id) else selectedNodeForSheet = node
                            },
                            onMoreClick = { selectedNodeForSheet = node }
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    items(state.items, key = { it.id }) { node ->
                        NodeListRow(
                            node = node,
                            onClick = {
                                if (node.type == "folder") onOpenFolder(node.id) else selectedNodeForSheet = node
                            },
                            onMoreClick = { selectedNodeForSheet = node }
                        )
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        ModalBottomSheet(onDismissRequest = { showAddSheet = false }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                SheetActionRow(Icons.Filled.CreateNewFolder, stringResource(R.string.action_new_folder)) {
                    showAddSheet = false
                    showNewFolderDialog = true
                }
                SheetActionRow(Icons.Filled.UploadFile, stringResource(R.string.action_upload_files)) {
                    showAddSheet = false
                    onPickUploadFiles()
                }
            }
        }
    }

    val activeNode = selectedNodeForSheet
    if (activeNode != null) {
        ModalBottomSheet(onDismissRequest = { selectedNodeForSheet = null }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(
                    text = activeNode.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                HorizontalDivider()
                if (activeNode.trashed_at != null) {
                    SheetActionRow(Icons.Filled.RestoreFromTrash, stringResource(R.string.action_restore)) {
                        selectedNodeForSheet = null
                        onRestoreNode(activeNode)
                    }
                    SheetActionRow(Icons.Filled.DeleteForever, stringResource(R.string.action_delete_forever)) {
                        selectedNodeForSheet = null
                        onDeleteForever(activeNode)
                    }
                } else {
                    if (activeNode.type == "folder") {
                        SheetActionRow(Icons.Filled.FolderOpen, stringResource(R.string.action_open)) {
                            selectedNodeForSheet = null
                            onOpenFolder(activeNode.id)
                        }
                    } else {
                        SheetActionRow(Icons.Filled.Download, stringResource(R.string.action_download)) {
                            selectedNodeForSheet = null
                            onDownloadNode(activeNode)
                        }
                    }
                    SheetActionRow(Icons.Filled.DriveFileRenameOutline, stringResource(R.string.action_rename)) {
                        selectedNodeForSheet = null
                        renameTarget = activeNode
                    }
                    if (activeNode.parent_id != null) {
                        SheetActionRow(Icons.Filled.DriveFileMove, stringResource(R.string.action_move)) {
                            selectedNodeForSheet = null
                            onMoveNodeToRoot(activeNode)
                        }
                    }
                    SheetActionRow(
                        icon = if (activeNode.starred == 1L) Icons.Filled.Star else Icons.Filled.StarOutline,
                        label = if (activeNode.starred == 1L) stringResource(R.string.action_unstar) else stringResource(R.string.action_star)
                    ) {
                        selectedNodeForSheet = null
                        onToggleStar(activeNode)
                    }
                    SheetActionRow(Icons.Filled.Info, stringResource(R.string.action_info)) {
                        selectedNodeForSheet = null
                        infoTarget = activeNode
                    }
                    SheetActionRow(Icons.Filled.Delete, stringResource(R.string.action_trash)) {
                        selectedNodeForSheet = null
                        onTrashNode(activeNode)
                    }
                }
            }
        }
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
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = folderName.isNotBlank(),
                    onClick = {
                        val name = folderName.trim()
                        showNewFolderDialog = false
                        onCreateFolder(name)
                    }
                ) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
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
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val clean = newName.trim()
                        renameTarget = null
                        onRenameNode(renaming, clean)
                    }
                ) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    val info = infoTarget
    if (info != null) {
        AlertDialog(
            onDismissRequest = { infoTarget = null },
            title = { Text(info.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Type: ${info.type}")
                    Text("Size: ${formatBytes(info.size)}")
                    if (!info.mime.isNullOrBlank()) Text("MIME: ${info.mime}")
                    Text("Modified: ${DateFormat.getDateTimeInstance().format(Date(info.modified))}")
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTarget = null }) {
                    Text(stringResource(R.string.action_confirm))
                }
            }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text(stringResource(R.string.settings_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.setting_dark_theme))
                        Switch(checked = state.isDarkTheme, onCheckedChange = { onToggleTheme() })
                    }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onSyncChannel() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Sync from Telegram") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onRebuildIndex() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_rebuild_index)) }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onOpenBatterySettings() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_battery_opt)) }
                    Button(
                        onClick = { showSettingsDialog = false; onLockNow() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.setting_lock_now)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun NodeListRow(node: Nodes, onClick: () -> Unit, onMoreClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (node.type == "folder") Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
            contentDescription = null,
            tint = if (node.type == "folder") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (node.type == "folder") "Folder" else formatBytes(node.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (node.starred == 1L) {
            Icon(Icons.Filled.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = onMoreClick, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More")
        }
    }
}

@Composable
private fun NodeGridCard(node: Nodes, onClick: () -> Unit, onMoreClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (node.type == "folder") Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = if (node.type == "folder") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp)
                )
                IconButton(onClick = onMoreClick, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (node.type == "folder") "Folder" else formatBytes(node.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TransferListPane(transfers: List<Transfers>) {
    if (transfers.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.empty_transfers),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(transfers, key = { it.id }) { t ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t.target_name ?: t.source, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = "${t.state} • ${formatBytes(t.done_bytes)} / ${formatBytes(t.total_bytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val progress = if (t.total_bytes > 0L) (t.done_bytes.toFloat() / t.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    val errorText = t.error
                    if (!errorText.isNullOrBlank()) {
                        Text(errorText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null)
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
