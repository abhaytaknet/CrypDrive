package com.pdrive.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.pdrive.shared.security.WindowsDpapiVaultLocker
import com.pdrive.desktop.ui.DesktopDarkColors
import com.pdrive.desktop.ui.DesktopDragAndDrop
import com.pdrive.desktop.ui.DesktopLightColors
import com.pdrive.desktop.ui.DesktopTrayIcon
import com.pdrive.desktop.ui.DesktopVaultLockScreen
import com.pdrive.desktop.ui.DriveDesktopWorkspace
import com.pdrive.shared.config.LocalPropertiesLoader
import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.zeroize
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.restore.VaultRestoreService
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.storage.AuthState
import com.pdrive.shared.storage.StorageChannel
import com.pdrive.shared.storage.TdLightTelegramGateway
import com.pdrive.shared.transfer.TransferEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom

fun main() = application {
    val gateway = remember { TdLightTelegramGateway() }
    val dpapiLocker = remember { WindowsDpapiVaultLocker(WindowsDpapiVaultLocker.defaultStorageFile()) }
    val scope = rememberCoroutineScope()

    var isWindowVisible by remember { mutableStateOf(true) }
    var activeController by remember { mutableStateOf<DriveSessionController?>(null) }
    var activeHeader by remember { mutableStateOf<VaultHeader?>(null) }
    var lockError by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isDragHovering by remember { mutableStateOf(false) }
    var hasDpapiKey by remember { mutableStateOf(dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()) }

    val windowState = rememberWindowState(size = DpSize(1180.dp, 760.dp))

    // Windows System Tray integration (Blueprint Phase 5)
    Tray(
        icon = DesktopTrayIcon,
        tooltip = "Personal Cloud Drive",
        onAction = { isWindowVisible = true },
        menu = {
            Item("Open Personal Cloud Drive", onClick = { isWindowVisible = true })
            if (activeController != null) {
                Item("Sync from Telegram", onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching { activeController?.syncChannel() }
                            .onSuccess { count -> statusBanner = "Synced $count new journal entries." }
                            .onFailure { err -> statusBanner = "Sync failed: ${err.message}" }
                    }
                })
                Item("Lock Vault", onClick = { activeController?.lockVault() })
            }
            Separator()
            Item("Quit", onClick = {
                scope.launch {
                    activeController?.lockVault()
                    runCatching { gateway.close() }
                    exitApplication()
                }
            })
        }
    )

    if (isWindowVisible) {
        Window(
            state = windowState,
            onCloseRequest = {
                // Minimize to system tray when vault is active; exit directly during initial setup
                if (activeController != null) {
                    isWindowVisible = false
                } else {
                    scope.launch {
                        runCatching { gateway.close() }
                        exitApplication()
                    }
                }
            },
            title = "Personal Cloud Drive"
        ) {
            // Install native Windows Explorer drag-and-drop onto the window
            DisposableEffect(window, activeController) {
                DesktopDragAndDrop.installFileDropTarget(
                    component = window,
                    onDragHoverChange = { hovering -> isDragHovering = hovering },
                    onFilesDropped = { droppedFiles ->
                        val ctrl = activeController ?: return@installFileDropTarget
                        if (ctrl.state.value.isLocked) {
                            statusBanner = "Unlock the vault before dropping files."
                            return@installFileDropTarget
                        }
                        scope.launch(Dispatchers.IO) {
                            var queued = 0
                            for (file in droppedFiles) {
                                val mime = runCatching { Files.probeContentType(file.toPath()) }.getOrNull()
                                ctrl.enqueueFileUpload(file = file, mime = mime)
                                queued++
                            }
                            statusBanner = "Queued $queued dropped file(s) for encrypted upload."
                            while (ctrl.processNextUpload() != null) {
                                // Drain queue serially (1 upload at a time per Blueprint)
                            }
                            statusBanner = "Finished uploading $queued dropped file(s)."
                        }
                    }
                )
                onDispose { window.dropTarget = null }
            }

            val uiState = activeController?.state?.collectAsState()?.value
            val isDark = uiState?.isDarkTheme ?: true

            MaterialTheme(colorScheme = if (isDark) DesktopDarkColors else DesktopLightColors) {
                val controller = activeController
                if (controller == null) {
                    DesktopOnboardingScreen(
                        gateway = gateway,
                        dpapiLocker = dpapiLocker,
                        onVaultReady = { createdController, header, savedDpapi ->
                            activeHeader = header
                            activeController = createdController
                            hasDpapiKey = savedDpapi
                            statusBanner = "Vault unlocked and ready."
                        }
                    )
                } else if (uiState != null && uiState.isLocked) {
                    DesktopVaultLockScreen(
                        canUseDpapi = hasDpapiKey,
                        errorMessage = lockError,
                        onDpapiUnlock = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { dpapiLocker.unprotectMasterKey() }
                                    .onSuccess { key ->
                                        withContext(Dispatchers.Main) {
                                            lockError = null
                                            controller.unlockWithKey(key)
                                        }
                                    }
                                    .onFailure {
                                        withContext(Dispatchers.Main) {
                                            lockError = "DPAPI unlock failed. Please enter your vault password."
                                        }
                                    }
                            }
                        },
                        onPasswordUnlock = { pwChars, rememberDevice ->
                            val header = activeHeader
                            if (header == null) {
                                pwChars.zeroize()
                                lockError = "Vault header missing."
                                return@DesktopVaultLockScreen
                            }
                            scope.launch(Dispatchers.Default) {
                                val result = runCatching {
                                    VaultKeyManager.unlockWithPassword(header, pwChars)
                                }.also {
                                    pwChars.zeroize()
                                }
                                result.onSuccess { key ->
                                    if (rememberDevice && dpapiLocker.isAvailable()) {
                                        runCatching { dpapiLocker.protectMasterKey(key) }
                                        hasDpapiKey = dpapiLocker.hasStoredKey()
                                    }
                                    withContext(Dispatchers.Main) {
                                        lockError = null
                                        controller.unlockWithKey(key)
                                    }
                                }.onFailure {
                                    withContext(Dispatchers.Main) {
                                        lockError = "Wrong vault password."
                                    }
                                }
                            }
                        }
                    )
                } else if (uiState != null) {
                    DriveDesktopWorkspace(
                        state = uiState,
                        isDragHovering = isDragHovering,
                        hasDpapiKey = hasDpapiKey,
                        statusBanner = statusBanner,
                        onSelectSection = { controller.selectSection(it) },
                        onOpenFolder = { controller.openFolder(it) },
                        onSearchChange = { controller.setSearchQuery(it) },
                        onSortChange = { controller.setSortOrder(it) },
                        onToggleGrid = { controller.toggleGridView() },
                        onToggleTheme = { controller.toggleTheme() },
                        onCreateFolder = { name ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.createFolder(name) }
                                    .onSuccess { statusBanner = "Created folder '$name'." }
                                    .onFailure { statusBanner = "Create folder failed: ${it.message}" }
                            }
                        },
                        onPickUploadFiles = {
                            val chosen = DesktopDragAndDrop.pickFilesForUpload(window)
                            if (chosen.isNotEmpty()) {
                                scope.launch(Dispatchers.IO) {
                                    for (f in chosen) {
                                        val mime = runCatching { Files.probeContentType(f.toPath()) }.getOrNull()
                                        controller.enqueueFileUpload(file = f, mime = mime)
                                    }
                                    statusBanner = "Queued ${chosen.size} file(s) for encrypted upload."
                                    while (controller.processNextUpload() != null) {
                                        // Drain queue serially
                                    }
                                    statusBanner = "Upload batch complete."
                                }
                            }
                        },
                        onDownloadNode = { node ->
                            val destination = DesktopDragAndDrop.pickSaveLocation(window, node.name)
                            if (destination != null) {
                                scope.launch(Dispatchers.IO) {
                                    statusBanner = "Downloading & decrypting ${node.name}..."
                                    runCatching { controller.downloadFile(node.id, destination) }
                                        .onSuccess { statusBanner = "Saved verified file to ${it.absolutePath}" }
                                        .onFailure { statusBanner = "Download failed: ${it.message}" }
                                }
                            }
                        },
                        onRenameNode = { node, newName ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.renameNode(node.id, newName) }
                                    .onSuccess { statusBanner = "Renamed to '$newName'." }
                            }
                        },
                        onMoveNodeToRoot = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.moveNode(node.id, null) }
                                    .onSuccess { statusBanner = "Moved '${node.name}' to My Drive." }
                            }
                        },
                        onToggleStar = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.setStarred(node.id, node.starred == 0L) }
                            }
                        },
                        onTrashNode = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.moveToTrash(node.id) }
                                    .onSuccess { statusBanner = "Moved '${node.name}' to Trash." }
                            }
                        },
                        onRestoreNode = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.restoreFromTrash(node.id) }
                                    .onSuccess { statusBanner = "Restored '${node.name}'." }
                            }
                        },
                        onDeleteForever = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.permanentlyDeleteNode(node.id) }
                                    .onSuccess { statusBanner = "Permanently deleted '${node.name}'." }
                            }
                        },
                        onPurgeExpiredTrash = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.purgeExpiredTrash() }
                                    .onSuccess { count -> statusBanner = "Purged $count expired item(s) from Trash." }
                            }
                        },
                        onProcessQueueNow = {
                            scope.launch(Dispatchers.IO) {
                                while (controller.processNextUpload() != null) {
                                    // Drain serially
                                }
                                statusBanner = "Transfer queue processed."
                            }
                        },
                        onSyncChannel = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.syncChannel() }
                                    .onSuccess { n -> statusBanner = "Synced $n new journal entry(ies)." }
                                    .onFailure { e -> statusBanner = "Sync error: ${e.message}" }
                            }
                        },
                        onRebuildIndex = {
                            scope.launch(Dispatchers.IO) {
                                statusBanner = "Rebuilding index from Telegram..."
                                runCatching { controller.rebuildIndex() }
                                    .onSuccess { stats ->
                                        statusBanner = "Rebuilt index: ${stats.replayedJournalEntries} journal entries replayed."
                                    }
                                    .onFailure { e -> statusBanner = "Rebuild failed: ${e.message}" }
                            }
                        },
                        onClearDpapiKey = {
                            dpapiLocker.clearStoredKey()
                            hasDpapiKey = false
                            statusBanner = "Cleared remembered Windows DPAPI key."
                        },
                        onLockNow = { controller.lockVault() }
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopOnboardingScreen(
    gateway: TdLightTelegramGateway,
    dpapiLocker: WindowsDpapiVaultLocker,
    onVaultReady: (DriveSessionController, VaultHeader, Boolean) -> Unit
) {
    val authState by gateway.authState.collectAsState()
    val scope = rememberCoroutineScope()

    val loadedCreds = remember { LocalPropertiesLoader.loadCredentials() }
    var apiIdText by remember { mutableStateOf(loadedCreds?.apiId?.toString().orEmpty()) }
    var apiHashText by remember { mutableStateOf(loadedCreds?.apiHash.orEmpty()) }
    var phoneText by remember { mutableStateOf("") }
    var codeText by remember { mutableStateOf("") }
    var twoFaText by remember { mutableStateOf("") }
    var channelTitle by remember { mutableStateOf("Personal Cloud Vault") }
    var vaultPassword by remember { mutableStateOf("") }
    var recoveryCodeInput by remember { mutableStateOf("") }
    var useRecoveryCode by remember { mutableStateOf(false) }
    var rememberDevice by remember { mutableStateOf(true) }
    var generatedRecoveryCode by remember { mutableStateOf<String?>(null) }
    var activeChannel by remember { mutableStateOf<StorageChannel?>(null) }
    var statusLog by remember { mutableStateOf("Sign in to Telegram to open or create your encrypted vault.") }
    var busy by remember { mutableStateOf(false) }

    val baseDir = remember {
        val localAppData = System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
        File(localAppData, "PersonalCloudDrive").also { it.mkdirs() }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Personal Cloud Drive",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Unofficial client using the Telegram API (not affiliated with Telegram). " +
                            "End-to-end encrypted before upload.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Auth State: ${authState::class.simpleName}", fontWeight = FontWeight.SemiBold)
                            Text(statusLog, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (generatedRecoveryCode != null) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Save Your Paper Recovery Code!", fontWeight = FontWeight.Bold)
                                Text(generatedRecoveryCode!!, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    when (val state = authState) {
                        AuthState.Disconnected, AuthState.Closed -> {
                            OutlinedTextField(
                                value = apiIdText,
                                onValueChange = { apiIdText = it },
                                label = { Text("Telegram api_id") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = apiHashText,
                                onValueChange = { apiHashText = it },
                                label = { Text("Telegram api_hash") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    val creds = TelegramApiCredentials(apiIdText.trim().toIntOrNull() ?: 0, apiHashText.trim())
                                    if (!creds.isValid) {
                                        statusLog = "Please enter a valid api_id and api_hash."
                                        return@Button
                                    }
                                    busy = true
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            val keyFile = File(baseDir, "tdlib_local.key")
                                            val dbKey = if (keyFile.isFile && keyFile.length() == 32L) {
                                                keyFile.readBytes()
                                            } else {
                                                ByteArray(32).also {
                                                    SecureRandom().nextBytes(it)
                                                    keyFile.writeBytes(it)
                                                }
                                            }
                                            val paths = StoragePaths(
                                                tdlibDatabaseDir = File(baseDir, "tdlib-db").absolutePath,
                                                tdlibFilesDir = File(baseDir, "tdlib-files").absolutePath,
                                                indexDbPath = File(baseDir, "index.db").absolutePath,
                                                tempDir = File(baseDir, "tmp").absolutePath
                                            )
                                            gateway.start(creds, paths, dbKey)
                                        }.onFailure { statusLog = "Start failed: ${it.message}" }
                                        busy = false
                                    }
                                }
                            ) { Text("Connect to Telegram") }
                        }

                        AuthState.WaitingPhoneNumber -> {
                            OutlinedTextField(
                                value = phoneText,
                                onValueChange = { phoneText = it },
                                label = { Text("Phone (+91...)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    busy = true
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { gateway.submitPhoneNumber(phoneText) }
                                            .onFailure { statusLog = "Phone error: ${it.message}" }
                                        busy = false
                                    }
                                }
                            ) { Text("Send Code") }
                        }

                        is AuthState.WaitingCode -> {
                            OutlinedTextField(
                                value = codeText,
                                onValueChange = { codeText = it },
                                label = { Text("Telegram Login Code") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    busy = true
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { gateway.submitAuthCode(codeText) }
                                            .onFailure { statusLog = "Code error: ${it.message}" }
                                        busy = false
                                    }
                                }
                            ) { Text("Verify Code") }
                        }

                        is AuthState.WaitingPassword -> {
                            OutlinedTextField(
                                value = twoFaText,
                                onValueChange = { twoFaText = it },
                                label = { Text("Telegram 2FA Password (${state.passwordHint})") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    busy = true
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { gateway.submitTwoFactorPassword(twoFaText) }
                                            .onFailure { statusLog = "2FA error: ${it.message}" }
                                        busy = false
                                    }
                                }
                            ) { Text("Verify 2FA") }
                        }

                        AuthState.Ready -> {
                            OutlinedTextField(
                                value = channelTitle,
                                onValueChange = { channelTitle = it },
                                label = { Text("Private Storage Channel Title") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = useRecoveryCode, onCheckedChange = { useRecoveryCode = it })
                                Text("Restore existing vault with Paper Recovery Code", style = MaterialTheme.typography.bodySmall)
                            }
                            if (useRecoveryCode) {
                                OutlinedTextField(
                                    value = recoveryCodeInput,
                                    onValueChange = { recoveryCodeInput = it },
                                    label = { Text("Paper Recovery Code (XXXX-XXXX-...)") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                OutlinedTextField(
                                    value = vaultPassword,
                                    onValueChange = { vaultPassword = it },
                                    label = { Text("Vault Password (12+ characters)") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (dpapiLocker.isAvailable()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = rememberDevice, onCheckedChange = { rememberDevice = it })
                                    Text("Remember this Windows device (DPAPI)", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Button(
                                enabled = !busy && (if (useRecoveryCode) recoveryCodeInput.isNotBlank() else vaultPassword.length >= 12),
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                onClick = {
                                    busy = true
                                    val pwChars = vaultPassword.toCharArray()
                                    val recCode = recoveryCodeInput.trim()
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            val channel = activeChannel
                                                ?: gateway.findPrivateStorageChannel(channelTitle.trim())
                                                ?: gateway.createPrivateStorageChannel(channelTitle.trim())
                                            activeChannel = channel
                                            val tmpDir = File(baseDir, "tmp").also { it.mkdirs() }
                                            val indexDbPath = File(baseDir, "index.db").absolutePath

                                            val driverFactory = EncryptedDatabaseDriverFactory()
                                            val existingHeader = runCatching {
                                                VaultRestoreService.fetchLatestVaultHeader(gateway, channel.chatId, tmpDir)
                                            }.getOrNull()

                                            val (header, masterKey, indexRepo) = if (existingHeader != null) {
                                                val restored = if (useRecoveryCode) {
                                                    VaultRestoreService.restoreWithRecoveryCode(
                                                        gateway = gateway,
                                                        chatId = channel.chatId,
                                                        recoveryCodeText = recCode,
                                                        indexDbPath = indexDbPath,
                                                        tempDir = tmpDir,
                                                        driverFactory = driverFactory
                                                    )
                                                } else {
                                                    VaultRestoreService.restoreWithPassword(
                                                        gateway = gateway,
                                                        chatId = channel.chatId,
                                                        password = pwChars,
                                                        indexDbPath = indexDbPath,
                                                        tempDir = tmpDir,
                                                        driverFactory = driverFactory
                                                    )
                                                }
                                                Triple(restored.header, restored.masterKey, restored.index)
                                            } else {
                                                val created = VaultKeyManager.createVault(pwChars)
                                                VaultRestoreService.publishPinnedVaultHeader(
                                                    gateway, channel.chatId, created.header, tmpDir
                                                )
                                                generatedRecoveryCode = created.recoveryCode.toDisplayString()
                                                val indexKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
                                                val driver = driverFactory.createDriver(indexDbPath, indexKeyHex)
                                                Triple(created.header, created.masterKey, DriveIndexRepository(DriveDatabase(driver)))
                                            }

                                            var savedDpapi = false
                                            if (rememberDevice && dpapiLocker.isAvailable()) {
                                                runCatching { dpapiLocker.protectMasterKey(masterKey) }
                                                savedDpapi = dpapiLocker.hasStoredKey()
                                            }

                                            val engine = TransferEngine(
                                                gateway = gateway,
                                                index = indexRepo,
                                                masterKey = masterKey,
                                                vaultId = header.vaultId,
                                                chatId = channel.chatId,
                                                tempDir = tmpDir
                                            )
                                            val controller = DriveSessionController(
                                                gateway = gateway,
                                                index = indexRepo,
                                                engine = engine,
                                                header = header,
                                                masterKey = masterKey,
                                                chatId = channel.chatId,
                                                tempDir = tmpDir
                                            )
                                            withContext(Dispatchers.Main) {
                                                onVaultReady(controller, header, savedDpapi)
                                            }
                                        }.onFailure {
                                            statusLog = "Vault setup failed: ${it.message}"
                                        }
                                        pwChars.zeroize()
                                        busy = false
                                    }
                                }
                            ) { Text(if (useRecoveryCode) "Restore Vault" else "Open / Create Encrypted Vault") }
                        }

                        is AuthState.Error -> {
                            Text(state.message, color = MaterialTheme.colorScheme.error)
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    busy = true
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { gateway.close() }
                                        busy = false
                                    }
                                }
                            ) { Text("Try Again") }
                        }
                        AuthState.WaitingTdlibParameters, AuthState.LoggingOut -> CircularProgressIndicator()
                    }
                }
            }
        }
    }
}
