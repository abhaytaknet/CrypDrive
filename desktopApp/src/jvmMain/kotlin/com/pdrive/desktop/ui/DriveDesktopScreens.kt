package com.pdrive.desktop.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.index.db.Transfers
import com.pdrive.shared.session.DriveSection
import com.pdrive.shared.session.DriveUiState
import com.pdrive.shared.session.SortOrder
import java.text.DateFormat
import java.util.Date

val DesktopDarkColors = darkColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8)
)

val DesktopLightColors = lightColorScheme(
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
fun DesktopVaultLockScreen(
    canUseDpapi: Boolean,
    errorMessage: String?,
    onDpapiUnlock: () -> Unit,
    onPasswordUnlock: (password: CharArray, rememberDevice: Boolean) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var rememberDevice by remember { mutableStateOf(canUseDpapi) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "LOCKED",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Vault Locked",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Unlock Personal Cloud Drive with your vault password or remembered Windows DPAPI key.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (!errorMessage.isNullOrBlank()) {
                        Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    if (canUseDpapi) {
                        Button(
                            onClick = onDpapiUnlock,
                            modifier = Modifier.fillMaxWidth().height(46.dp)
                        ) {
                            Text("Unlock with Windows DPAPI")
                        }
                        HorizontalDivider()
                    }

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Vault Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = rememberDevice, onCheckedChange = { rememberDevice = it })
                        Text("Remember this device (Windows DPAPI)", style = MaterialTheme.typography.bodySmall)
                    }

                    Button(
                        enabled = password.isNotBlank(),
                        onClick = {
                            val chars = password.toCharArray()
                            password = ""
                            onPasswordUnlock(chars, rememberDevice)
                        },
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Text("Unlock Vault")
                    }
                }
            }
        }
    }
}

@Composable
fun DriveDesktopWorkspace(
    state: DriveUiState,
    isDragHovering: Boolean,
    hasDpapiKey: Boolean,
    statusBanner: String?,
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
    onPurgeExpiredTrash: () -> Unit,
    onProcessQueueNow: () -> Unit,
    onSyncChannel: () -> Unit,
    onRebuildIndex: () -> Unit,
    onClearDpapiKey: () -> Unit,
    onLockNow: () -> Unit
) {
    var showNewMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Nodes?>(null) }
    var infoTarget by remember { mutableStateOf<Nodes?>(null) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Row(Modifier.fillMaxSize()) {
            // Left Drive-style sidebar
            Column(
                modifier = Modifier
                    .width(240.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Personal Cloud Drive",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Encrypted Telegram Vault",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(10.dp))

                Box {
                    Button(
                        onClick = { showNewMenu = true },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("+ New", fontWeight = FontWeight.SemiBold)
                    }
                    DropdownMenu(expanded = showNewMenu, onDismissRequest = { showNewMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("New folder") },
                            onClick = { showNewMenu = false; showNewFolderDialog = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Upload files…") },
                            onClick = { showNewMenu = false; onPickUploadFiles() }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                SidebarNavItem("My Drive", state.section == DriveSection.FILES || state.section == DriveSection.HOME) {
                    onSelectSection(DriveSection.FILES)
                }
                SidebarNavItem("Photos", state.section == DriveSection.PHOTOS) {
                    onSelectSection(DriveSection.PHOTOS)
                }
                SidebarNavItem("Recent", state.section == DriveSection.RECENT) {
                    onSelectSection(DriveSection.RECENT)
                }
                SidebarNavItem("Starred", state.section == DriveSection.STARRED) {
                    onSelectSection(DriveSection.STARRED)
                }
                SidebarNavItem("Trash", state.section == DriveSection.TRASH) {
                    onSelectSection(DriveSection.TRASH)
                }
                SidebarNavItem(
                    label = "Transfers (${state.transfers.count { it.state != "done" }})",
                    selected = state.section == DriveSection.TRANSFERS
                ) {
                    onSelectSection(DriveSection.TRANSFERS)
                }

                Spacer(Modifier.weight(1f))

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Encrypted Storage", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Text(formatDesktopBytes(state.storageUsedBytes), style = MaterialTheme.typography.bodyMedium)
                        Text("Private Telegram Channel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text("Settings", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onLockNow,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text("Lock")
                    }
                }
            }

            VerticalDivider()

            // Main content pane
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // Top toolbar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text("Search in Drive") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = onToggleGrid) {
                        Text(if (state.isGridView) "List View" else "Grid View")
                    }
                    Box {
                        OutlinedButton(onClick = { showSortMenu = true }) {
                            Text("Sort")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Name (A-Z)") },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.NAME_ASC) }
                            )
                            DropdownMenuItem(
                                text = { Text("Last modified") },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.MODIFIED_DESC) }
                            )
                            DropdownMenuItem(
                                text = { Text("Size") },
                                onClick = { showSortMenu = false; onSortChange(SortOrder.SIZE_DESC) }
                            )
                        }
                    }
                    OutlinedButton(onClick = onSyncChannel) {
                        Text("Sync")
                    }
                }

                if (state.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                // Breadcrumbs & section bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (state.section == DriveSection.FILES || state.section == DriveSection.HOME) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            state.breadcrumbs.forEachIndexed { idx, crumb ->
                                if (idx > 0) {
                                    Text(" / ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { onOpenFolder(crumb.nodeId) }) {
                                    Text(crumb.label, fontWeight = if (idx == state.breadcrumbs.lastIndex) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                    } else {
                        Text(
                            text = state.section.name.lowercase().replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (state.section == DriveSection.TRASH) {
                        TextButton(onClick = onPurgeExpiredTrash) {
                            Text("Purge 30+ day Trash")
                        }
                    } else if (state.section == DriveSection.TRANSFERS) {
                        Button(onClick = onProcessQueueNow) {
                            Text("Process Queue Now")
                        }
                    }
                }

                if (isDragHovering) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                    ) {
                        Text(
                            text = "Drop files or folders here to encrypt and upload into this folder",
                            modifier = Modifier.padding(14.dp),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (!statusBanner.isNullOrBlank()) {
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                    )
                }

                HorizontalDivider()

                // Body content
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (state.section == DriveSection.TRANSFERS) {
                        DesktopTransferList(state.transfers)
                    } else if (state.items.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "No items here yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Drag and drop files from Windows Explorer or click '+ New' to upload.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else if (state.isGridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 190.dp),
                            contentPadding = PaddingValues(20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(state.items, key = { it.id }) { node ->
                                DesktopNodeGridCard(
                                    node = node,
                                    onOpen = { if (node.type == "folder") onOpenFolder(node.id) else onDownloadNode(node) },
                                    onDownload = { onDownloadNode(node) },
                                    onRename = { renameTarget = node },
                                    onMoveToRoot = { onMoveNodeToRoot(node) },
                                    onToggleStar = { onToggleStar(node) },
                                    onInfo = { infoTarget = node },
                                    onTrash = { onTrashNode(node) },
                                    onRestore = { onRestoreNode(node) },
                                    onDeleteForever = { onDeleteForever(node) }
                                )
                            }
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                            items(state.items, key = { it.id }) { node ->
                                DesktopNodeListRow(
                                    node = node,
                                    onOpen = { if (node.type == "folder") onOpenFolder(node.id) else onDownloadNode(node) },
                                    onDownload = { onDownloadNode(node) },
                                    onRename = { renameTarget = node },
                                    onMoveToRoot = { onMoveNodeToRoot(node) },
                                    onToggleStar = { onToggleStar(node) },
                                    onInfo = { infoTarget = node },
                                    onTrash = { onTrashNode(node) },
                                    onRestore = { onRestoreNode(node) },
                                    onDeleteForever = { onDeleteForever(node) }
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Folder") },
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
                    onClick = {
                        val clean = folderName.trim()
                        showNewFolderDialog = false
                        onCreateFolder(clean)
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            }
        )
    }

    val renaming = renameTarget
    if (renaming != null) {
        var newName by remember(renaming.id) { mutableStateOf(renaming.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename") },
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
                    onClick = {
                        val clean = newName.trim()
                        renameTarget = null
                        onRenameNode(renaming, clean)
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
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
                    Text("Size: ${formatDesktopBytes(info.size)}")
                    if (!info.mime.isNullOrBlank()) Text("MIME: ${info.mime}")
                    Text("Modified: ${DateFormat.getDateTimeInstance().format(Date(info.modified))}")
                }
            },
            confirmButton = {
                Button(onClick = { infoTarget = null }) { Text("OK") }
            }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Dark theme")
                        Switch(checked = state.isDarkTheme, onCheckedChange = { onToggleTheme() })
                    }
                    if (hasDpapiKey) {
                        OutlinedButton(
                            onClick = { showSettingsDialog = false; onClearDpapiKey() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Forget remembered Windows DPAPI key") }
                    }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onSyncChannel() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Sync from Telegram channel") }
                    OutlinedButton(
                        onClick = { showSettingsDialog = false; onRebuildIndex() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Rebuild index from Telegram") }
                    Button(
                        onClick = { showSettingsDialog = false; onLockNow() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Lock Vault Now") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun SidebarNavItem(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(label, color = fg, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun DesktopNodeListRow(
    node: Nodes,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onMoveToRoot: () -> Unit,
    onToggleStar: () -> Unit,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (node.type == "folder") "[DIR]" else "[FILE]",
            style = MaterialTheme.typography.labelMedium,
            color = if (node.type == "folder") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp)
        )
        Text(
            text = node.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (node.starred == 1L) {
            Text("*", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = if (node.type == "folder") "—" else formatDesktopBytes(node.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(90.dp)
        )
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Text("...", fontWeight = FontWeight.Bold)
            }
            NodeActionsDropdown(
                expanded = menuExpanded,
                node = node,
                onDismiss = { menuExpanded = false },
                onOpen = onOpen,
                onDownload = onDownload,
                onRename = onRename,
                onMoveToRoot = onMoveToRoot,
                onToggleStar = onToggleStar,
                onInfo = onInfo,
                onTrash = onTrash,
                onRestore = onRestore,
                onDeleteForever = onDeleteForever
            )
        }
    }
}

@Composable
private fun DesktopNodeGridCard(
    node: Nodes,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onMoveToRoot: () -> Unit,
    onToggleStar: () -> Unit,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (node.type == "folder") "FOLDER" else "FILE",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (node.type == "folder") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold
                )
                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(28.dp)) {
                        Text("...", fontWeight = FontWeight.Bold)
                    }
                    NodeActionsDropdown(
                        expanded = menuExpanded,
                        node = node,
                        onDismiss = { menuExpanded = false },
                        onOpen = onOpen,
                        onDownload = onDownload,
                        onRename = onRename,
                        onMoveToRoot = onMoveToRoot,
                        onToggleStar = onToggleStar,
                        onInfo = onInfo,
                        onTrash = onTrash,
                        onRestore = onRestore,
                        onDeleteForever = onDeleteForever
                    )
                }
            }
            Text(node.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = if (node.type == "folder") "Folder" else formatDesktopBytes(node.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun NodeActionsDropdown(
    expanded: Boolean,
    node: Nodes,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onMoveToRoot: () -> Unit,
    onToggleStar: () -> Unit,
    onInfo: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (node.trashed_at != null) {
            DropdownMenuItem(text = { Text("Restore") }, onClick = { onDismiss(); onRestore() })
            DropdownMenuItem(text = { Text("Delete permanently") }, onClick = { onDismiss(); onDeleteForever() })
        } else {
            if (node.type == "folder") {
                DropdownMenuItem(text = { Text("Open") }, onClick = { onDismiss(); onOpen() })
            } else {
                DropdownMenuItem(text = { Text("Download…") }, onClick = { onDismiss(); onDownload() })
            }
            DropdownMenuItem(text = { Text("Rename") }, onClick = { onDismiss(); onRename() })
            if (node.parent_id != null) {
                DropdownMenuItem(text = { Text("Move to My Drive root") }, onClick = { onDismiss(); onMoveToRoot() })
            }
            DropdownMenuItem(
                text = { Text(if (node.starred == 1L) "Remove Star" else "Add Star") },
                onClick = { onDismiss(); onToggleStar() }
            )
            DropdownMenuItem(text = { Text("File info") }, onClick = { onDismiss(); onInfo() })
            DropdownMenuItem(text = { Text("Move to Trash") }, onClick = { onDismiss(); onTrash() })
        }
    }
}

@Composable
private fun DesktopTransferList(transfers: List<Transfers>) {
    if (transfers.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No transfers queued", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(transfers, key = { it.id }) { t ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t.target_name ?: t.source, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = "${t.state} • ${formatDesktopBytes(t.done_bytes)} / ${formatDesktopBytes(t.total_bytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val progress = if (t.total_bytes > 0L) (t.done_bytes.toFloat() / t.total_bytes.toFloat()).coerceIn(0f, 1f) else 0f
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    val err = t.error
                    if (!err.isNullOrBlank()) {
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

private fun formatDesktopBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
