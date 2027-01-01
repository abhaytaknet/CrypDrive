package com.pdrive.desktop

import com.pdrive.shared.storage.DriveCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.cash.sqldelight.db.SqlDriver
import com.pdrive.desktop.ui.CrypDriveComposePlayerWindow
import com.pdrive.desktop.ui.CrypDrivePlayerSession
import com.pdrive.desktop.ui.CrypDrivePlayerWindow
import com.pdrive.desktop.ui.DesktopBrandAssets
import com.pdrive.desktop.ui.DesktopDragAndDrop
import com.pdrive.desktop.ui.DesktopLightColors
import com.pdrive.desktop.ui.DesktopMandatoryUpdateScreen
import com.pdrive.desktop.ui.DesktopRecoveryCodeScreen
import com.pdrive.desktop.ui.DesktopVaultLockScreen
import com.pdrive.desktop.ui.DriveDesktopWorkspace
import com.pdrive.desktop.ui.LinkMobileDeviceDialog
import com.pdrive.shared.config.LocalPropertiesLoader
import com.pdrive.shared.config.StoragePaths
import com.pdrive.shared.config.TelegramApiClipboardParser
import com.pdrive.shared.config.TelegramApiCredentials
import com.pdrive.shared.crypto.CryptoPrimitives
import com.pdrive.shared.crypto.RecoveryCode
import com.pdrive.shared.crypto.VaultHeader
import com.pdrive.shared.crypto.VaultKeyManager
import com.pdrive.shared.crypto.VaultMasterKey
import com.pdrive.shared.crypto.zeroize
import com.pdrive.shared.index.DriveIndexRepository
import com.pdrive.shared.index.EncryptedDatabaseDriverFactory
import com.pdrive.shared.index.db.DriveDatabase
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.media.LocalLoopbackMediaServer
import com.pdrive.shared.pairing.DevicePairingProtocol
import com.pdrive.shared.pairing.LanPairingClient
import com.pdrive.shared.pairing.LanPairingDescriptor
import com.pdrive.shared.restore.VaultRestoreService
import kotlinx.serialization.json.Json
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.pdrive.shared.security.WindowsDpapiVaultLocker
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.storage.AuthState
import com.pdrive.shared.storage.StorageChannel
import com.pdrive.shared.storage.TdLightTelegramGateway
import com.pdrive.shared.transfer.TransferEngine
import com.pdrive.shared.transfer.TransferOutcome
import com.pdrive.shared.update.AvailableUpdate
import com.pdrive.shared.update.GitHubUpdateConfig
import com.pdrive.shared.update.GitHubUpdateManager
import com.pdrive.shared.update.UpdateCheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.awt.RenderingHints
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.system.exitProcess

fun main() = application {
    val baseDir = remember { resolveAndMigrateCrypDriveDataDir() }
    val tmpDir = remember(baseDir) { File(baseDir, "tmp").also { it.mkdirs() } }
    val thumbDir = remember(baseDir) { File(baseDir, "thumb_cache").also { it.mkdirs() } }
    val indexDbFile = remember(baseDir) { File(baseDir, "index.db") }

    val gateway = remember { TdLightTelegramGateway() }
    val dpapiLocker = remember(baseDir) { WindowsDpapiVaultLocker(File(baseDir, "vault_dpapi.bin")) }
    val configStore = remember(baseDir) { DesktopSessionConfigStore(baseDir) }
    val scope = rememberCoroutineScope()

    val initialLoad = remember { configStore.loadWithStatus() }
    var sessionConfig by remember {
        mutableStateOf(
            when (initialLoad) {
                is ConfigLoadResult.Loaded -> initialLoad.config
                else -> DesktopSessionConfig()
            }
        )
    }
    var configLoadError by remember {
        mutableStateOf((initialLoad as? ConfigLoadResult.Error)?.message)
    }
    var isWindowVisible by remember { mutableStateOf(true) }
    var activeController by remember { mutableStateOf<DriveSessionController?>(null) }
    var activeDriver by remember { mutableStateOf<SqlDriver?>(null) }
    var activeMediaServer by remember { mutableStateOf<LocalLoopbackMediaServer?>(null) }
    var activeHeader by remember { mutableStateOf<VaultHeader?>(sessionConfig.vaultHeader()) }
    var activeChatId by remember { mutableStateOf<Long?>(sessionConfig.channelChatId) }
    var pendingRecoveryCode by remember { mutableStateOf<RecoveryCode?>(null) }
    var pendingRecoveryController by remember { mutableStateOf<DriveSessionController?>(null) }
    var lockError by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showLinkMobileDialog by remember { mutableStateOf(false) }
    var isDragHovering by remember { mutableStateOf(false) }
    var hasDpapiKey by remember { mutableStateOf(dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()) }
    var isAutoUnlocking by remember {
        mutableStateOf(
            initialLoad is ConfigLoadResult.Loaded &&
                initialLoad.config.vaultHeader() != null &&
                initialLoad.config.channelChatId != null &&
                hasDpapiKey &&
                !initialLoad.config.requirePasswordOnOpen
        )
    }
    var startupDone by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    var activeDrainJob by remember { mutableStateOf<Job?>(null) }
    var activePlayerSession by remember { mutableStateOf<CrypDrivePlayerSession?>(null) }
    var localCacheBytes by remember { mutableStateOf(DriveCache.size(baseDir)) }
    var requiredUpdate by remember { mutableStateOf<AvailableUpdate?>(null) }

    // Folder navigation history stack (Back / Forward)
    var navHistory by remember { mutableStateOf(listOf<String?>(null)) }
    var navIndex by remember { mutableIntStateOf(0) }

    val authState by gateway.authState.collectAsState()
    val windowState = rememberWindowState(size = DpSize(1280.dp, 800.dp))

    suspend fun setBanner(msg: String?) {
        withContext(Dispatchers.Main) { statusBanner = msg }
    }

    fun stopMediaServer() {
        activePlayerSession = null
        runCatching { activeMediaServer?.close() }
        activeMediaServer = null
    }

    fun closeActiveDb() {
        runCatching { activeDriver?.close() }
        activeDriver = null
    }

    fun cancelActiveDrain() {
        activeDrainJob?.cancel()
        activeDrainJob = null
    }

    fun performExit() {
        if (isExiting) return
        isExiting = true
        // Hide window instantaneously so user sees zero close lag!
        isWindowVisible = false
        scope.launch(Dispatchers.IO) {
            runCatching {
                cancelActiveDrain()
                stopMediaServer()
                activeController?.lockVault()
                closeActiveDb()
                pendingRecoveryCode?.close()
                withTimeoutOrNull(1_500L) {
                    gateway.close()
                }
            }
            withContext(Dispatchers.Main) { exitApplication() }
            // Guarantee lingering TDLight/Swing daemon threads never keep CrypDrive alive
            exitProcess(0)
        }
    }

    suspend fun openControllerForUnlockedKey(
        header: VaultHeader,
        chatId: Long,
        masterKey: VaultMasterKey,
        rebuildFromTelegram: Boolean
    ): DriveSessionController {
        val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, header.vaultId)
        val driver = EncryptedDatabaseDriverFactory().createDriver(indexDbFile.absolutePath, dbKeyHex)
        val indexRepo = DriveIndexRepository(DriveDatabase(driver))
        if (rebuildFromTelegram) {
            VaultRestoreService.rebuildIndex(
                gateway = gateway,
                chatId = chatId,
                masterKey = masterKey,
                vaultId = header.vaultId,
                index = indexRepo,
                tempDir = tmpDir
            )
        }
        val engine = TransferEngine(
            gateway = gateway,
            index = indexRepo,
            masterKey = masterKey,
            vaultId = header.vaultId,
            chatId = chatId,
            tempDir = tmpDir
        )
        val controller = DriveSessionController(
            gateway = gateway,
            index = indexRepo,
            engine = engine,
            header = header,
            masterKey = masterKey,
            chatId = chatId,
            tempDir = tmpDir
        )
        // Reset any transfer left stuck in "uploading" from a crash/force-close
        controller.resetStuckUploadingTransfers()
        withContext(Dispatchers.Main) {
            closeActiveDb()
            activeDriver = driver
            activeHeader = header
            activeChatId = chatId
            activeController = controller
            navHistory = listOf(null)
            navIndex = 0
        }
        return controller
    }

    fun triggerQueueDrain(controller: DriveSessionController) {
        if (activeDrainJob?.isActive == true) return
        activeDrainJob = scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val outcome = controller.processNextUpload() ?: break
                    when (outcome) {
                        is TransferOutcome.Completed -> {
                            // Use controller.getNode() so thumbnails generate even if user switched folders!
                            runCatching {
                                val node = controller.getNode(outcome.nodeId)
                                val transfer = controller.getTransfer(outcome.transferId)
                                val srcPath = transfer?.source?.let(::File)
                                if (node != null && srcPath != null && srcPath.isFile && node.mime?.startsWith("image/") == true) {
                                    val version = controller.getLatestVersion(node.id)
                                    val thumbSvc = controller.createThumbnailService(thumbDir)
                                    if (version != null && thumbSvc != null) {
                                        createJpegThumbnailBytes(srcPath)?.let { thumbBytes ->
                                            thumbSvc.encryptAndCacheThumbnail(node.id, version.id, thumbBytes)
                                        }
                                    }
                                }
                            }
                        }
                        is TransferOutcome.WaitingFlood -> {
                            setBanner("Telegram rate limit: waiting ${outcome.retryAfterSeconds}s before auto-retry.")
                            break
                        }
                        is TransferOutcome.Failed -> {
                            setBanner("Upload failed: ${outcome.reason}")
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Paused or exited cleanly; confirmed chunks preserved in DB
            } finally {
                withContext(Dispatchers.Main) { activeDrainJob = null }
            }
        }
    }

    fun enterMandatoryUpdateMode(update: AvailableUpdate) {
        // Pause active uploads cleanly (progress saved in DB), stop drains, player, loopback server,
        // and LAN pairing listener so nothing runs or freezes behind the mandatory update screen.
        activeController?.let { runCatching { it.pauseAllTransfers() } }
        cancelActiveDrain()
        stopMediaServer()
        showLinkMobileDialog = false
        isWindowVisible = true
        requiredUpdate = update
    }

    fun performSignOut() {
        showLinkMobileDialog = false
        scope.launch(Dispatchers.IO) {
            cancelActiveDrain()
            stopMediaServer()
            activeController?.lockVault()
            closeActiveDb()
            val remoteLogoutOk = withTimeoutOrNull(3_000L) {
                runCatching { gateway.logout() }.isSuccess
            } == true
            val closeOk = withTimeoutOrNull(1_500L) {
                runCatching { gateway.close() }.isSuccess
            } == true
            dpapiLocker.clearStoredKey()
            val configCleared = configStore.clear()
            // Clear local account DBs & staging folders so switching accounts leaves no plaintext copies
            val leftoverItems = mutableListOf<String>()
            if (!configCleared) leftoverItems.add("session/keyring")
            listOf("tdlib-db", "tdlib-files", "thumb_cache", "tmp", "index.db", "index.db-wal", "index.db-shm").forEach { name ->
                val f = File(baseDir, name)
                if (f.exists()) {
                    val deleted = runCatching { f.deleteRecursively() }.getOrDefault(false)
                    if (!deleted && f.exists()) leftoverItems.add(name)
                }
            }
            val signOutMsg = when {
                remoteLogoutOk && closeOk && leftoverItems.isEmpty() ->
                    "Signed out cleanly. Your encrypted files remain safe in Telegram."
                else -> buildString {
                    append("Signed out locally.")
                    if (!remoteLogoutOk) append(" Remote Telegram logout was not confirmed.")
                    if (leftoverItems.isNotEmpty()) append(" Could not remove: ${leftoverItems.take(3).joinToString(", ")}.")
                }
            }
            pendingRecoveryCode?.close()
            withContext(Dispatchers.Main) {
                pendingRecoveryCode = null
                pendingRecoveryController = null
                activeController = null
                activeHeader = null
                activeChatId = null
                sessionConfig = DesktopSessionConfig()
                configLoadError = null
                hasDpapiKey = false
                lockError = null
                statusBanner = signOutMsg
                isAutoUnlocking = false
                navHistory = listOf(null)
                navIndex = 0
            }
        }
    }

    // 1. On startup: check GitHub Releases for mandatory updates + auto-unlock DPAPI + auto-connect TDLib
    LaunchedEffect(Unit) {
        if (!startupDone) {
            startupDone = true
            // Immediate mandatory update check (non-blocking if offline/repo not live yet)
            launch(Dispatchers.IO) {
                val res = GitHubUpdateManager.checkForUpdates(GitHubUpdateManager.detectDesktopPlatform())
                if (res is UpdateCheckResult.UpdateRequired) {
                    withContext(Dispatchers.Main) { enterMandatoryUpdateMode(res.update) }
                }
            }
            val cfg = sessionConfig
            val header = cfg.vaultHeader()
            val chatId = cfg.channelChatId

            // Auto-open Drive workspace immediately without asking for password!
            if (header != null && chatId != null && hasDpapiKey && !cfg.requirePasswordOnOpen) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val key = dpapiLocker.unprotectMasterKey()
                        openControllerForUnlockedKey(
                            header = header,
                            chatId = chatId,
                            masterKey = key,
                            rebuildFromTelegram = !indexDbFile.isFile
                        )
                    }.onFailure { err ->
                        withContext(Dispatchers.Main) {
                            lockError = "Auto-unlock failed (${err.message}). Please enter your vault password."
                        }
                    }
                }
            }
            isAutoUnlocking = false

            // Auto-connect TDLib in background
            val creds = cfg.credentials()
            if (creds != null) {
                launch(Dispatchers.IO) {
                    val (updatedCfg, dbKey) = try {
                        configStore.getOrCreateTdlibDbKey(cfg)
                    } catch (e: Exception) {
                        setBanner(e.message ?: "Session save failed")
                        return@launch
                    }
                    try {
                        val paths = StoragePaths(
                            tdlibDatabaseDir = File(baseDir, "tdlib-db").absolutePath,
                            tdlibFilesDir = File(baseDir, "tdlib-files").absolutePath,
                            indexDbPath = indexDbFile.absolutePath,
                            tempDir = tmpDir.absolutePath
                        )
                        gateway.start(creds, paths, dbKey)
                        withContext(Dispatchers.Main) { sessionConfig = updatedCfg }
                    } catch (e: Exception) {
                        setBanner("Auto-connect failed: ${e.message}")
                    } finally {
                        dbKey.zeroize()
                    }
                }
            }
        }
    }

    // 2. Auto-sync once TDLib finishes connecting while unlocked + resume any queued uploads + fetch Telegram account name
    val activeUiState = activeController?.state?.collectAsState()?.value
    LaunchedEffect(activeController, activeUiState?.isLocked, authState, requiredUpdate) {
        if (requiredUpdate != null) return@LaunchedEffect
        if (authState == AuthState.Ready) {
            withContext(Dispatchers.IO) {
                gateway.getCurrentUser()?.let { me ->
                    val newName = me.fullName
                    val newUser = me.username.orEmpty()
                    if (newName != sessionConfig.telegramDisplayName || newUser != sessionConfig.telegramUsername) {
                        val updated = sessionConfig.copy(
                            telegramDisplayName = newName,
                            telegramUsername = newUser
                        )
                        configStore.save(updated)
                        withContext(Dispatchers.Main) { sessionConfig = updated }
                    }
                }
            }
        }
        val ctrl = activeController ?: return@LaunchedEffect
        if (activeUiState?.isLocked != false || authState != AuthState.Ready) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching { ctrl.syncChannel() }
                .onSuccess { count ->
                    if (count > 0) setBanner("Synced $count new journal entry(ies) from Telegram.")
                }
            withContext(Dispatchers.Main) { triggerQueueDrain(ctrl) }
        }
    }

    // 3. Periodic background sync (every 60s when unlocked & connected)
    LaunchedEffect(activeController, activeUiState?.isLocked, authState, sessionConfig.autoSyncIntervalSeconds, requiredUpdate) {
        if (requiredUpdate != null) return@LaunchedEffect
        val ctrl = activeController ?: return@LaunchedEffect
        val intervalSec = sessionConfig.autoSyncIntervalSeconds
        if (intervalSec <= 0 || activeUiState?.isLocked != false || authState != AuthState.Ready) return@LaunchedEffect
        while (true) {
            delay(intervalSec * 1000L)
            withContext(Dispatchers.IO) {
                runCatching { ctrl.syncChannel() }
                    .onSuccess { count ->
                        if (count > 0) setBanner("Auto-synced $count new item(s) from Telegram.")
                    }
            }
        }
    }

    // 4. Automatic flood-wait retry scheduler
    LaunchedEffect(activeController, activeUiState?.isLocked, activeUiState?.transfers, authState, requiredUpdate) {
        if (requiredUpdate != null) return@LaunchedEffect
        val ctrl = activeController ?: return@LaunchedEffect
        if (activeUiState?.isLocked != false || authState != AuthState.Ready) return@LaunchedEffect
        val nextRetryAt = ctrl.nextWaitingRetryAtMillis() ?: return@LaunchedEffect
        val waitMillis = (nextRetryAt - System.currentTimeMillis()).coerceAtLeast(250L)
        delay(waitMillis)
        triggerQueueDrain(ctrl)
    }

    // 5. Auto-dismiss informational banners after 4s so they don't clutter the workspace
    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        val keepOpen = listOf("fail", "error", "rate limit", "issue", "cannot").any { msg.contains(it, ignoreCase = true) }
        if (!keepOpen) {
            delay(4_000L)
            if (statusBanner == msg) statusBanner = null
        }
    }

    // 6. Periodic mandatory update check (every 30 minutes)
    LaunchedEffect(Unit) {
        while (true) {
            delay(30L * 60L * 1000L)
            val res = withContext(Dispatchers.IO) {
                GitHubUpdateManager.checkForUpdates(GitHubUpdateManager.detectDesktopPlatform())
            }
            if (res is UpdateCheckResult.UpdateRequired) {
                enterMandatoryUpdateMode(res.update)
            }
        }
    }

    // Windows System Tray
    Tray(
        icon = DesktopBrandAssets.trayIconPainter,
        tooltip = "CrypDrive",
        onAction = { isWindowVisible = true },
        menu = {
            Item("Open CrypDrive", onClick = { isWindowVisible = true })
            if (activeController != null) {
                Item("Sync from Telegram", onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching { activeController?.syncChannel() }
                            .onSuccess { count -> setBanner("Synced $count new journal entries.") }
                            .onFailure { err -> setBanner("Sync failed: ${err.message}") }
                    }
                })
                Item("Pause All Uploads", onClick = {
                    activeController?.pauseAllTransfers()
                    cancelActiveDrain()
                })
                Item("Lock Vault", onClick = {
                    showLinkMobileDialog = false
                    cancelActiveDrain()
                    stopMediaServer()
                    activeController?.lockVault()
                })
            }
            Separator()
            Item("Quit CrypDrive", onClick = { performExit() })
        }
    )

    if (isWindowVisible) {
        Window(
            state = windowState,
            onCloseRequest = {
                if (sessionConfig.minimizeToTrayOnClose && activeController != null) {
                    isWindowVisible = false
                } else {
                    performExit()
                }
            },
            title = "CrypDrive",
            icon = DesktopBrandAssets.windowIconPainter
        ) {
            DisposableEffect(window, activeController) {
                val detach = DesktopDragAndDrop.installFileDropTarget(
                    component = window,
                    onDragHoverChange = { hovering -> isDragHovering = hovering },
                    onEntriesDropped = { droppedEntries ->
                        val ctrl = activeController ?: return@installFileDropTarget
                        if (ctrl.state.value.isLocked) {
                            statusBanner = "Unlock the vault before dropping files."
                            return@installFileDropTarget
                        }
                        scope.launch(Dispatchers.IO) {
                            var queuedFiles = 0
                            var createdFolders = 0
                            for (entry in droppedEntries) {
                                if (entry.isDirectory) {
                                    runCatching {
                                        ctrl.enqueueFolderUpload(entry) { file ->
                                            runCatching { Files.probeContentType(file.toPath()) }.getOrNull()
                                        }
                                    }.onSuccess { (folders, files) ->
                                        createdFolders += folders
                                        queuedFiles += files
                                    }.onFailure { err ->
                                        setBanner("Folder drop failed: ${err.message}")
                                    }
                                } else if (entry.isFile) {
                                    val mime = runCatching { Files.probeContentType(entry.toPath()) }.getOrNull()
                                    runCatching { ctrl.enqueueFileUpload(file = entry, mime = mime) }
                                        .onSuccess { queuedFiles++ }
                                        .onFailure { err -> setBanner("Upload failed on ${entry.name}: ${err.message}") }
                                }
                            }
                            if (queuedFiles > 0 || createdFolders > 0) {
                                setBanner("Queued $queuedFiles file(s) and $createdFolders folder(s) for encrypted upload.")
                                withContext(Dispatchers.Main) { triggerQueueDrain(ctrl) }
                            }
                        }
                    }
                )
                onDispose { detach() }
            }

            // Light Mode ONLY on Windows!
            MaterialTheme(colorScheme = DesktopLightColors) {
                val pendingMandatoryUpdate = requiredUpdate
                if (pendingMandatoryUpdate != null) {
                    DesktopMandatoryUpdateScreen(
                        update = pendingMandatoryUpdate,
                        onInstallLaunchedExit = { performExit() }
                    )
                    return@MaterialTheme
                }
                val uiState = activeController?.state?.collectAsState()?.value
                val authLabel = authState::class.simpleName
                val controller = activeController
                val recCodeToShow = pendingRecoveryCode
                val recController = pendingRecoveryController
                val savedHeader = activeHeader
                val savedChatId = activeChatId

                if (configLoadError != null && controller == null) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Card(
                                modifier = Modifier.widthIn(max = 480.dp).padding(24.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("Saved Session Error", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    Text("Could not decrypt your saved session config: $configLoadError", style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = {
                                            when (val retry = configStore.loadWithStatus()) {
                                                is ConfigLoadResult.Loaded -> {
                                                    sessionConfig = retry.config
                                                    activeHeader = retry.config.vaultHeader()
                                                    activeChatId = retry.config.channelChatId
                                                    configLoadError = null
                                                }
                                                is ConfigLoadResult.Error -> configLoadError = retry.message
                                                ConfigLoadResult.Missing -> configLoadError = null
                                            }
                                        }) { Text("Retry") }
                                        OutlinedButton(onClick = { performSignOut() }) {
                                            Text("Reset Local Session", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (isAutoUnlocking) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                DesktopBrandAssets.windowIconBitmap?.let { logo ->
                                    Image(bitmap = logo, contentDescription = "CrypDrive logo", modifier = Modifier.size(64.dp))
                                }
                                Text("Opening CrypDrive…", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                CircularProgressIndicator()
                            }
                        }
                    }
                } else if (recCodeToShow != null && recController != null) {
                    DesktopRecoveryCodeScreen(
                        recoveryCode = recCodeToShow,
                        onVerified = {
                            recCodeToShow.close()
                            pendingRecoveryCode = null
                            activeController = recController
                            pendingRecoveryController = null
                            statusBanner = "Vault created and recovery code verified."
                        }
                    )
                } else if (controller == null && savedHeader != null && savedChatId != null) {
                    DesktopVaultLockScreen(
                        canUseDpapi = hasDpapiKey,
                        authStatusLabel = authLabel,
                        errorMessage = lockError,
                        onDpapiUnlock = {
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    val key = dpapiLocker.unprotectMasterKey()
                                    openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuildFromTelegram = !indexDbFile.isFile)
                                }.onSuccess {
                                    withContext(Dispatchers.Main) { lockError = null }
                                    setBanner("Vault unlocked.")
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) { lockError = "Windows unlock failed (${err.message}). Enter your vault password." }
                                }
                            }
                        },
                        onPasswordUnlock = { pwChars, rememberDevice ->
                            scope.launch(Dispatchers.Default) {
                                val result = runCatching { VaultKeyManager.unlockWithPassword(savedHeader, pwChars) }.also { pwChars.zeroize() }
                                result.onSuccess { key ->
                                    if (rememberDevice && dpapiLocker.isAvailable()) {
                                        runCatching { dpapiLocker.protectMasterKey(key) }
                                        val updated = sessionConfig.copy(requirePasswordOnOpen = false)
                                        configStore.save(updated)
                                        withContext(Dispatchers.Main) { sessionConfig = updated }
                                    }
                                    runCatching { openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuildFromTelegram = !indexDbFile.isFile) }
                                        .onSuccess {
                                            withContext(Dispatchers.Main) {
                                                hasDpapiKey = dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()
                                                lockError = null
                                            }
                                            setBanner("Vault unlocked.")
                                        }
                                        .onFailure { err ->
                                            key.close()
                                            withContext(Dispatchers.Main) { lockError = "Failed to open local index: ${err.message}" }
                                        }
                                }.onFailure {
                                    withContext(Dispatchers.Main) { lockError = "Wrong vault password." }
                                }
                            }
                        },
                        onRecoveryUnlock = { recText, rememberDevice ->
                            scope.launch(Dispatchers.Default) {
                                val result = runCatching {
                                    RecoveryCode.parse(recText).use { parsed -> VaultKeyManager.unlockWithRecoveryCode(savedHeader, parsed) }
                                }
                                result.onSuccess { key ->
                                    if (rememberDevice && dpapiLocker.isAvailable()) {
                                        runCatching { dpapiLocker.protectMasterKey(key) }
                                        val updated = sessionConfig.copy(requirePasswordOnOpen = false)
                                        configStore.save(updated)
                                        withContext(Dispatchers.Main) { sessionConfig = updated }
                                    }
                                    runCatching { openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuildFromTelegram = !indexDbFile.isFile) }
                                        .onSuccess {
                                            withContext(Dispatchers.Main) {
                                                hasDpapiKey = dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()
                                                lockError = null
                                            }
                                            setBanner("Vault unlocked with recovery code.")
                                        }
                                        .onFailure { err ->
                                            key.close()
                                            withContext(Dispatchers.Main) { lockError = "Failed to open local index: ${err.message}" }
                                        }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) { lockError = err.message ?: "Invalid recovery code." }
                                }
                            }
                        },
                        onSignOut = { performSignOut() }
                    )
                } else if (controller == null) {
                    DesktopOnboardingScreen(
                        hostWindow = window,
                        baseDir = baseDir,
                        indexDbFile = indexDbFile,
                        gateway = gateway,
                        configStore = configStore,
                        initialConfig = sessionConfig,
                        dpapiLocker = dpapiLocker,
                        onConfigUpdated = { updated -> sessionConfig = updated },
                        onVaultCreated = { createdController, header, chatId, recoveryCode, savedDpapi ->
                            activeHeader = header
                            activeChatId = chatId
                            hasDpapiKey = savedDpapi
                            pendingRecoveryController = createdController
                            pendingRecoveryCode = recoveryCode
                        },
                        onVaultReady = { createdController, header, chatId, savedDpapi ->
                            activeHeader = header
                            activeChatId = chatId
                            activeController = createdController
                            hasDpapiKey = savedDpapi
                            statusBanner = "CrypDrive ready! Future launches will open automatically."
                        },
                        onDriverOpened = { driver ->
                            closeActiveDb()
                            activeDriver = driver
                        }
                    )
                } else if (uiState != null && uiState.isLocked) {
                    DesktopVaultLockScreen(
                        canUseDpapi = hasDpapiKey,
                        authStatusLabel = authLabel,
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
                                        withContext(Dispatchers.Main) { lockError = "Windows unlock failed. Enter your vault password." }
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
                                val result = runCatching { VaultKeyManager.unlockWithPassword(header, pwChars) }.also { pwChars.zeroize() }
                                result.onSuccess { key ->
                                    if (rememberDevice && dpapiLocker.isAvailable()) {
                                        runCatching { dpapiLocker.protectMasterKey(key) }
                                    }
                                    withContext(Dispatchers.Main) {
                                        hasDpapiKey = dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()
                                        lockError = null
                                        controller.unlockWithKey(key)
                                    }
                                }.onFailure {
                                    withContext(Dispatchers.Main) { lockError = "Wrong vault password." }
                                }
                            }
                        },
                        onRecoveryUnlock = { recText, rememberDevice ->
                            val header = activeHeader
                            if (header == null) {
                                lockError = "Vault header missing."
                                return@DesktopVaultLockScreen
                            }
                            scope.launch(Dispatchers.Default) {
                                val result = runCatching {
                                    RecoveryCode.parse(recText).use { parsed -> VaultKeyManager.unlockWithRecoveryCode(header, parsed) }
                                }
                                result.onSuccess { key ->
                                    if (rememberDevice && dpapiLocker.isAvailable()) {
                                        runCatching { dpapiLocker.protectMasterKey(key) }
                                    }
                                    withContext(Dispatchers.Main) {
                                        hasDpapiKey = dpapiLocker.isAvailable() && dpapiLocker.hasStoredKey()
                                        lockError = null
                                        controller.unlockWithKey(key)
                                    }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) { lockError = err.message ?: "Invalid recovery code." }
                                }
                            }
                        },
                        onSignOut = { performSignOut() }
                    )
                } else if (uiState != null) {
                    DriveDesktopWorkspace(
                        state = uiState,
                        isDragHovering = isDragHovering,
                        hasDpapiKey = hasDpapiKey,
                        requirePasswordOnOpen = sessionConfig.requirePasswordOnOpen,
                        minimizeToTrayOnClose = sessionConfig.minimizeToTrayOnClose,
                        canNavigateBack = navIndex > 0,
                        canNavigateForward = navIndex < navHistory.lastIndex,
                        authStatusLabel = authLabel,
                        accountDisplayName = sessionConfig.effectiveAccountName(),
                        telegramAccountName = sessionConfig.telegramDisplayName,
                        telegramUsername = sessionConfig.telegramUsername,
                        hasCustomAccountName = sessionConfig.customDisplayName.isNotBlank(),
                        onUpdateCustomAccountName = { custom ->
                            val updated = sessionConfig.copy(customDisplayName = custom?.trim().orEmpty())
                            configStore.save(updated)
                            sessionConfig = updated
                            statusBanner = if (updated.customDisplayName.isBlank()) {
                                "Account name reset to Telegram name."
                            } else {
                                "Account name updated to '${updated.customDisplayName}'."
                            }
                        },
                        onOpenExternalUrl = { url ->
                            runCatching {
                                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                                    Desktop.getDesktop().browse(java.net.URI(url))
                                }
                            }
                        },
                        onCheckForUpdates = {
                            scope.launch(Dispatchers.IO) {
                                setBanner("Checking GitHub Releases for updates...")
                                when (val res = GitHubUpdateManager.checkForUpdates(GitHubUpdateManager.detectDesktopPlatform())) {
                                    is UpdateCheckResult.UpdateRequired -> withContext(Dispatchers.Main) {
                                        enterMandatoryUpdateMode(res.update)
                                    }
                                    UpdateCheckResult.UpToDate -> setBanner("You are on the latest version (v${GitHubUpdateConfig.CURRENT_VERSION}).")
                                    is UpdateCheckResult.Unavailable -> setBanner("Update check unavailable: ${res.reason}")
                                }
                            }
                        },
                        statusBanner = statusBanner,
                        onDismissBanner = { statusBanner = null },
                        onSelectSection = { controller.selectSection(it) },
                        onOpenFolder = { targetId ->
                            val curId = controller.state.value.currentFolderId
                            if (targetId != curId || controller.state.value.section != com.pdrive.shared.session.DriveSection.FILES) {
                                val trimmed = navHistory.take(navIndex + 1)
                                navHistory = trimmed + targetId
                                navIndex = navHistory.lastIndex
                            }
                            controller.openFolder(targetId)
                        },
                        onNavigateBack = {
                            if (navIndex > 0) {
                                navIndex--
                                controller.openFolder(navHistory[navIndex])
                            }
                        },
                        onNavigateForward = {
                            if (navIndex < navHistory.lastIndex) {
                                navIndex++
                                controller.openFolder(navHistory[navIndex])
                            }
                        },
                        onSearchChange = { controller.setSearchQuery(it) },
                        onFilterChange = { controller.setFileTypeFilter(it) },
                        onModifiedFilterChange = { controller.setModifiedFilter(it) },
                        onSortChange = { controller.setSortOrder(it) },
                        onToggleSortDirection = { controller.toggleSortDirection() },
                        onToggleGrid = { controller.toggleGridView() },
                        onToggleRequirePasswordOnOpen = { require ->
                            val updated = sessionConfig.copy(requirePasswordOnOpen = require)
                            configStore.save(updated)
                            sessionConfig = updated
                            statusBanner = if (require) "CrypDrive will ask for your password on startup." else "CrypDrive will open automatically with Windows DPAPI."
                        },
                        onToggleMinimizeToTrayOnClose = { minimize ->
                            val updated = sessionConfig.copy(minimizeToTrayOnClose = minimize)
                            configStore.save(updated)
                            sessionConfig = updated
                            statusBanner = if (minimize) "Closing window will minimize to System Tray." else "Closing window will exit CrypDrive immediately."
                        },
                        onCreateFolder = { name ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.createFolder(name) }
                                    .onSuccess { setBanner("Created folder '$name'.") }
                                    .onFailure { setBanner("Create folder failed: ${it.message}") }
                            }
                        },
                        onPickUploadFiles = {
                            scope.launch(Dispatchers.IO) {
                                val chosen = DesktopDragAndDrop.pickFilesForUpload(window)
                                if (chosen.isNotEmpty()) {
                                    var queued = 0
                                    for (f in chosen) {
                                        val mime = runCatching { Files.probeContentType(f.toPath()) }.getOrNull()
                                        runCatching { controller.enqueueFileUpload(file = f, mime = mime) }
                                            .onSuccess { queued++ }
                                            .onFailure { err -> setBanner("Upload failed on ${f.name}: ${err.message}") }
                                    }
                                    if (queued > 0) {
                                        setBanner("Queued $queued file(s) for encrypted upload.")
                                        withContext(Dispatchers.Main) { triggerQueueDrain(controller) }
                                    }
                                }
                            }
                        },
                        onPickUploadFolder = {
                            scope.launch(Dispatchers.IO) {
                                val folder = DesktopDragAndDrop.pickFolderForUpload(window)
                                if (folder != null) {
                                    runCatching {
                                        controller.enqueueFolderUpload(folder) { f -> runCatching { Files.probeContentType(f.toPath()) }.getOrNull() }
                                    }.onSuccess { (folders, files) ->
                                        setBanner("Queued $files file(s) across $folders folder(s).")
                                        withContext(Dispatchers.Main) { triggerQueueDrain(controller) }
                                    }.onFailure { err -> setBanner("Folder upload failed: ${err.message}") }
                                }
                            }
                        },
                        onPasteFromClipboard = {
                            val entries = DesktopDragAndDrop.readClipboardFiles()
                            if (entries.isEmpty()) {
                                statusBanner = "No files found in clipboard. Copy files in Explorer first."
                            } else {
                                scope.launch(Dispatchers.IO) {
                                    var queuedFiles = 0
                                    var createdFolders = 0
                                    for (entry in entries) {
                                        if (entry.isDirectory) {
                                            runCatching {
                                                controller.enqueueFolderUpload(entry) { f -> runCatching { Files.probeContentType(f.toPath()) }.getOrNull() }
                                            }.onSuccess { (fCount, fileCount) -> createdFolders += fCount; queuedFiles += fileCount }
                                        } else if (entry.isFile) {
                                            val mime = runCatching { Files.probeContentType(entry.toPath()) }.getOrNull()
                                            controller.enqueueFileUpload(file = entry, mime = mime)
                                            queuedFiles++
                                        }
                                    }
                                    setBanner("Pasted $queuedFiles file(s) and $createdFolders folder(s) for encrypted upload.")
                                    withContext(Dispatchers.Main) { triggerQueueDrain(controller) }
                                }
                            }
                        },
                        onDownloadNode = { node ->
                            scope.launch(Dispatchers.IO) {
                                val destination = DesktopDragAndDrop.pickSaveLocation(window, node.name)
                                if (destination != null) {
                                    setBanner("Downloading & decrypting ${node.name}...")
                                    runCatching { controller.downloadFile(node.id, destination) }
                                        .onSuccess {
                                            withContext(Dispatchers.Main) { localCacheBytes = DriveCache.size(baseDir) }
                                            setBanner("Saved verified file to ${it.absolutePath}")
                                        }
                                        .onFailure { setBanner("Download failed: ${it.message}") }
                                }
                            }
                        },
                        onDownloadFolder = { folder ->
                            scope.launch(Dispatchers.IO) {
                                val destRoot = DesktopDragAndDrop.pickFolder(window, "Choose destination folder")
                                if (destRoot != null) {
                                    setBanner("Downloading folder '${folder.name}'...")
                                    runCatching { controller.downloadFolder(folder.id, destRoot) }
                                        .onSuccess { (folders, files) ->
                                            withContext(Dispatchers.Main) { localCacheBytes = DriveCache.size(baseDir) }
                                            setBanner("Downloaded $files file(s) in $folders folder(s).")
                                        }
                                        .onFailure { setBanner("Folder download failed: ${it.message}") }
                                }
                            }
                        },
                        onDownloadSelected = { nodes ->
                            scope.launch(Dispatchers.IO) {
                                val destRoot = DesktopDragAndDrop.pickFolder(window, "Choose folder for selected downloads")
                                if (destRoot != null) {
                                    var files = 0
                                    var folders = 0
                                    for (node in nodes) {
                                        runCatching {
                                            if (node.type == "folder") {
                                                val (fCnt, fileCnt) = controller.downloadFolder(node.id, destRoot)
                                                folders += fCnt; files += fileCnt
                                            } else {
                                                val target = com.pdrive.shared.security.PathSanitizer.safeChildFile(destRoot, node.name)
                                                controller.downloadFile(node.id, target)
                                                files++
                                            }
                                        }.onFailure { err -> setBanner("Download error on ${node.name}: ${err.message}") }
                                    }
                                    withContext(Dispatchers.Main) { localCacheBytes = DriveCache.size(baseDir) }
                                    setBanner("Downloaded $files file(s)" + if (folders > 0) " across $folders folder(s)." else ".")
                                }
                            }
                        },
                        onExportAllFiles = {
                            scope.launch(Dispatchers.IO) {
                                val destRoot = DesktopDragAndDrop.pickFolder(window, "Choose folder to export entire CrypDrive")
                                if (destRoot != null) {
                                    setBanner("Exporting all files from CrypDrive...")
                                    runCatching { controller.exportAllFiles(destRoot) }
                                        .onSuccess { (folders, files) ->
                                            withContext(Dispatchers.Main) { localCacheBytes = DriveCache.size(baseDir) }
                                            setBanner("Exported $files file(s) across $folders folder(s) to ${destRoot.absolutePath}")
                                        }
                                        .onFailure { setBanner("Export failed: ${it.message}") }
                                }
                            }
                        },
                        onDuplicateNode = { node ->
                            scope.launch(Dispatchers.IO) {
                                setBanner("Creating copy of '${node.name}'...")
                                runCatching { controller.duplicateFile(node.id) }
                                    .onSuccess {
                                        withContext(Dispatchers.Main) { triggerQueueDrain(controller) }
                                        setBanner("Queued encrypted copy of '${node.name}'.")
                                    }
                                    .onFailure { setBanner("Copy failed: ${it.message}") }
                            }
                        },
                        onStreamNode = { node ->
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    val server = activeMediaServer ?: run {
                                        val source = controller.createMediaStreamSource() ?: error("Vault is locked")
                                        LocalLoopbackMediaServer(source).also {
                                            it.start()
                                            withContext(Dispatchers.Main) { activeMediaServer = it }
                                        }
                                    }
                                    val uri = server.createStreamUri(node.id)
                                    val ext = node.name.substringAfterLast('.', "").lowercase()
                                    val isAudioOnly = node.mime?.lowercase()?.startsWith("audio/") == true ||
                                        ext in setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus")
                                    if (CrypDrivePlayerWindow.isLibVlcAvailable()) {
                                        withContext(Dispatchers.Main) {
                                            activePlayerSession = CrypDrivePlayerSession(
                                                streamUri = uri,
                                                title = node.name,
                                                isAudioOnly = isAudioOnly
                                            )
                                        }
                                        setBanner("Playing '${node.name}' in CrypDrive Player.")
                                    } else {
                                        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                                            Desktop.getDesktop().browse(uri)
                                        }
                                        setBanner("Embedded player engine not found on this PC — opened stream in browser.")
                                    }
                                }.onFailure { err -> setBanner("Playback failed: ${err.message}") }
                            }
                        },
                        onLoadPreviewBytes = { node -> controller.downloadFileBytes(node.id, maxBytes = 8L * 1024L * 1024L) },
                        onLoadThumbnail = { node -> loadEncryptedThumbnailBitmap(controller, thumbDir, node) },
                        onGetNodePath = { nodeId -> controller.getNodePathLabel(nodeId) },
                        onGetChunkCount = { nodeId -> controller.getLatestVersion(nodeId)?.chunk_count?.toInt() ?: 0 },
                        onGetFolderSummary = { folderId -> controller.folderSizeSummary(folderId) },
                        onRenameNode = { node, newName ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.renameNode(node.id, newName) }
                                    .onSuccess { setBanner("Renamed to '$newName'.") }
                                    .onFailure { setBanner("Rename failed: ${it.message}") }
                            }
                        },
                        onMoveNodes = { nodes, newParentId ->
                            scope.launch(Dispatchers.IO) {
                                val res = controller.bulkMove(nodes.map { it.id }, newParentId)
                                val destLabel = if (newParentId == null) "My Drive" else uiState.availableFolders.firstOrNull { it.id == newParentId }?.name ?: "folder"
                                if (res.failedNames.isEmpty()) {
                                    setBanner("Moved ${res.movedCount} item(s) to '$destLabel'.")
                                } else {
                                    setBanner("Moved ${res.movedCount} of ${nodes.size} item(s). Failed: ${res.failedNames.take(3).joinToString(", ")}")
                                }
                            }
                        },
                        onSetNodesStarred = { nodes, starred ->
                            scope.launch(Dispatchers.IO) { runCatching { controller.bulkSetStarred(nodes.map { it.id }, starred) } }
                        },
                        onTrashNodes = { nodes ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.bulkTrash(nodes.map { it.id }) }
                                    .onSuccess { setBanner("Moved ${nodes.size} item(s) to Trash.") }
                            }
                        },
                        onRestoreNodes = { nodes ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.bulkRestore(nodes.map { it.id }) }
                                    .onSuccess { setBanner("Restored ${nodes.size} item(s).") }
                            }
                        },
                        onDeleteNodesForever = { nodes ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.bulkPermanentlyDelete(nodes.map { it.id }) }
                                    .onSuccess { setBanner("Permanently deleted ${nodes.size} item(s).") }
                                    .onFailure { setBanner("Delete failed: ${it.message}") }
                            }
                        },
                        onPurgeExpiredTrash = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.purgeExpiredTrash() }
                                    .onSuccess { count -> setBanner("Purged $count expired item(s) from Trash.") }
                                    .onFailure { setBanner("Purge failed: ${it.message}") }
                            }
                        },
                        onEmptyTrash = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.emptyTrash() }
                                    .onSuccess { count -> setBanner("Emptied $count item(s) from Trash.") }
                                    .onFailure { setBanner("Empty Trash failed: ${it.message}") }
                            }
                        },
                        onProcessQueueNow = { triggerQueueDrain(controller) },
                        onPauseTransfer = { transferId ->
                            val wasUploading = controller.getTransfer(transferId)?.state == "uploading"
                            controller.pauseTransfer(transferId)
                            if (wasUploading) {
                                cancelActiveDrain()
                                scope.launch {
                                    delay(150L)
                                    triggerQueueDrain(controller)
                                }
                            }
                            statusBanner = "Upload paused."
                        },
                        onResumeTransfer = { transferId ->
                            controller.resumeTransfer(transferId)
                            statusBanner = "Upload resumed."
                            triggerQueueDrain(controller)
                        },
                        onPauseAllTransfers = {
                            controller.pauseAllTransfers()
                            cancelActiveDrain()
                            statusBanner = "All uploads paused."
                        },
                        onResumeAllTransfers = {
                            controller.resumeAllTransfers()
                            statusBanner = "All paused uploads resumed."
                            triggerQueueDrain(controller)
                        },
                        onRetryTransfer = { transferId ->
                            controller.retryTransfer(transferId)
                            triggerQueueDrain(controller)
                        },
                        onRetryAllFailed = {
                            controller.retryAllFailedTransfers()
                            triggerQueueDrain(controller)
                        },
                        onCancelTransfer = { transferId ->
                            val wasUploading = controller.getTransfer(transferId)?.state == "uploading"
                            if (wasUploading) cancelActiveDrain()
                            scope.launch(Dispatchers.IO) {
                                controller.cancelTransfer(transferId)
                                withContext(Dispatchers.Main) {
                                    statusBanner = "Transfer cancelled."
                                    if (wasUploading) triggerQueueDrain(controller)
                                }
                            }
                        },
                        onClearCompletedTransfers = {
                            controller.clearCompletedTransfers()
                            statusBanner = "Cleared completed transfers."
                        },
                        onRevealInExplorer = { path -> DesktopDragAndDrop.revealInExplorer(path) },
                        localCacheBytes = localCacheBytes,
                        onClearLocalCache = {
                            scope.launch(Dispatchers.IO) {
                                val cleared = DriveCache.clear(baseDir)
                                val remaining = DriveCache.size(baseDir)
                                withContext(Dispatchers.Main) { localCacheBytes = remaining }
                                setBanner("Cleared ${formatCacheMb(cleared)} of local cached files. Your cloud files remain safe in Telegram.")
                            }
                        },
                        onOpenDataFolder = {
                            runCatching {
                                if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(baseDir)
                            }
                        },
                        onVerifyIntegrity = {
                            scope.launch(Dispatchers.IO) {
                                val (files, chunks, issues) = controller.verifyIndexIntegrity()
                                if (issues.isEmpty()) {
                                    setBanner("Integrity OK: $files files, $chunks encrypted chunk refs verified.")
                                } else {
                                    setBanner("Found ${issues.size} issue(s): ${issues.take(2).joinToString("; ")}. Try 'Rebuild Index'.")
                                }
                            }
                        },
                        onSyncChannel = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { controller.syncChannel() }
                                    .onSuccess { n -> setBanner("Synced $n new journal entry(ies).") }
                                    .onFailure { e -> setBanner("Sync error: ${e.message}") }
                            }
                        },
                        onRebuildIndex = {
                            scope.launch(Dispatchers.IO) {
                                setBanner("Rebuilding index from Telegram...")
                                runCatching { controller.rebuildIndex() }
                                    .onSuccess { stats -> setBanner("Rebuilt index: ${stats.replayedJournalEntries} journal entries replayed.") }
                                    .onFailure { e -> setBanner("Rebuild failed: ${e.message}") }
                            }
                        },
                        onChangeVaultPassword = { newPw ->
                            scope.launch(Dispatchers.IO) {
                                val res = runCatching { controller.changeVaultPassword(newPw) }.also { newPw.zeroize() }
                                res.onSuccess { rotated ->
                                    val updated = sessionConfig.copy(vaultHeaderJson = configStore.encodeVaultHeader(rotated))
                                    val savedLocally = configStore.save(updated)
                                    withContext(Dispatchers.Main) { activeHeader = rotated; sessionConfig = updated }
                                    if (savedLocally) {
                                        setBanner("Vault password updated and new header pinned.")
                                    } else {
                                        setBanner("Password updated online, but local config save failed. Check disk/keyring and unlock with your new password next time.")
                                    }
                                }.onFailure { err -> setBanner("Password change failed: ${err.message}") }
                            }
                        },
                        onLinkMobileDevice = { showLinkMobileDialog = true },
                        onSignOut = { performSignOut() },
                        onLockNow = {
                            showLinkMobileDialog = false
                            cancelActiveDrain()
                            stopMediaServer()
                            controller.lockVault()
                        }
                    )

                    val credsForQr = sessionConfig.credentials()
                    val headerForQr = activeHeader
                    val chatIdForQr = activeChatId
                    if (showLinkMobileDialog && credsForQr != null && headerForQr != null && chatIdForQr != null) {
                        LinkMobileDeviceDialog(
                            credentials = credsForQr,
                            channelChatId = chatIdForQr,
                            channelTitle = sessionConfig.channelTitle,
                            vaultHeaderJson = configStore.encodeVaultHeader(headerForQr),
                            masterKeyProvider = { controller.copyMasterKey() },
                            onDismiss = { showLinkMobileDialog = false }
                        )
                    }
                }
            }
        }
    }
    val playerSession = activePlayerSession
    if (playerSession != null) {
        CrypDriveComposePlayerWindow(
            session = playerSession,
            onClose = { activePlayerSession = null }
        )
    }
}

private fun formatCacheMb(bytes: Long): String = "%.2f MB".format(bytes / (1024.0 * 1024.0))

private fun resolveAndMigrateCrypDriveDataDir(): File {
    val osName = System.getProperty("os.name").orEmpty().lowercase()
    if (!osName.contains("win")) {
        val xdgDataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        val base = xdgDataHome?.let(::File) ?: File(System.getProperty("user.home"), ".local/share")
        return File(base, "crypdrive").also { it.mkdirs() }
    }
    val localAppData = System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
    val newDir = File(localAppData, "CrypDriveData").also { it.mkdirs() }
    val legacyDir = File(localAppData, "PersonalCloudDrive")

    val alreadyHasData = File(newDir, "index.db").isFile ||
        File(newDir, "tdlib-db").isDirectory ||
        File(newDir, "vault_dpapi.bin").isFile ||
        File(newDir, "session_config.dpapi").isFile

    if (!alreadyHasData && legacyDir.isDirectory) {
        val dataItems = listOf("tdlib-db", "tdlib-files", "thumb_cache", "index.db", "tdlib_local.key", "vault_dpapi.bin", "session_config.dpapi")
        for (name in dataItems) {
            val src = File(legacyDir, name)
            val dst = File(newDir, name)
            if (src.exists() && !dst.exists()) {
                runCatching { src.copyRecursively(dst, overwrite = false) }
            }
        }
    }
    return newDir
}

private fun createJpegThumbnailBytes(imageFile: File, maxDim: Int = 256): ByteArray? {
    val src = ImageIO.read(imageFile) ?: return null
    val scale = minOf(maxDim.toDouble() / src.width, maxDim.toDouble() / src.height, 1.0)
    val w = (src.width * scale).toInt().coerceAtLeast(1)
    val h = (src.height * scale).toInt().coerceAtLeast(1)
    val resized = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = resized.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, w, h, null)
    } finally {
        g.dispose()
    }
    return ByteArrayOutputStream().use { out ->
        if (ImageIO.write(resized, "jpg", out)) out.toByteArray() else null
    }
}

private fun loadEncryptedThumbnailBitmap(
    controller: DriveSessionController,
    thumbDir: File,
    node: Nodes
): ImageBitmap? {
    val version = controller.getLatestVersion(node.id) ?: return null
    val svc = controller.createThumbnailService(thumbDir) ?: return null
    val bytes = svc.loadDecryptedThumbnail(node.id, version.id) ?: return null
    return runCatching {
        org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

@Composable
private fun DesktopOnboardingScreen(
    hostWindow: java.awt.Window,
    baseDir: File,
    indexDbFile: File,
    gateway: TdLightTelegramGateway,
    configStore: DesktopSessionConfigStore,
    initialConfig: DesktopSessionConfig,
    dpapiLocker: WindowsDpapiVaultLocker,
    onConfigUpdated: (DesktopSessionConfig) -> Unit,
    onVaultCreated: (DriveSessionController, VaultHeader, Long, RecoveryCode, Boolean) -> Unit,
    onVaultReady: (DriveSessionController, VaultHeader, Long, Boolean) -> Unit,
    onDriverOpened: (SqlDriver) -> Unit
) {
    val authState by gateway.authState.collectAsState()
    val scope = rememberCoroutineScope()
    val dpapiAvailable = remember { dpapiLocker.isAvailable() }

    val loadedCreds = remember { initialConfig.credentials() ?: LocalPropertiesLoader.loadCredentials() }
    var apiIdText by remember { mutableStateOf(loadedCreds?.apiId?.toString().orEmpty()) }
    var apiHashText by remember { mutableStateOf(loadedCreds?.apiHash.orEmpty()) }
    var phoneText by remember { mutableStateOf("") }
    var codeText by remember { mutableStateOf("") }
    var twoFaText by remember { mutableStateOf("") }
    var channelTitle by remember { mutableStateOf(initialConfig.channelTitle.ifBlank { "Personal Cloud Vault" }) }
    var vaultPassword by remember { mutableStateOf("") }
    var recoveryCodeInput by remember { mutableStateOf("") }
    // 0 = Windows Key Only (No Password), 1 = Custom Vault Password, 2 = Restore via Recovery Code
    var vaultSetupMode by remember { mutableIntStateOf(if (dpapiAvailable) 0 else 1) }
    var rememberDevice by remember { mutableStateOf(true) }
    var activeChannel by remember { mutableStateOf<StorageChannel?>(null) }
    var statusLog by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showPairFromDeviceDialog by remember { mutableStateOf(false) }
    var pendingLanPairing by remember { mutableStateOf<LanPairingDescriptor?>(null) }
    var pairedChannelChatId by remember { mutableStateOf<Long?>(initialConfig.channelChatId) }
    var lanSasCode by remember { mutableStateOf<String?>(null) }
    var lanPairingBusy by remember { mutableStateOf(false) }
    var checkingExistingVault by remember { mutableStateOf(false) }
    var detectedExistingVault by remember { mutableStateOf<VaultHeader?>(null) }
    var detectedChannel by remember { mutableStateOf<StorageChannel?>(null) }

    // Automatically detect an existing CrypDrive vault as soon as Telegram login completes
    LaunchedEffect(authState) {
        if (authState == AuthState.Ready && detectedExistingVault == null && !checkingExistingVault) {
            checkingExistingVault = true
            withContext(Dispatchers.IO) {
                runCatching {
                    val cleanTitle = channelTitle.trim().ifBlank { "Personal Cloud Vault" }
                    val ch = pairedChannelChatId?.let { gateway.getPrivateStorageChannel(it) }
                        ?: initialConfig.channelChatId?.let { gateway.getPrivateStorageChannel(it) }
                        ?: gateway.findPrivateStorageChannel(cleanTitle)
                    if (ch != null) {
                        val tmpDir = File(baseDir, "tmp").also { it.mkdirs() }
                        val hdr = VaultRestoreService.fetchLatestVaultHeaderOrNull(gateway, ch.chatId, tmpDir)
                        if (hdr != null) {
                            withContext(Dispatchers.Main) {
                                detectedChannel = ch
                                activeChannel = ch
                                detectedExistingVault = hdr
                                vaultSetupMode = 1
                            }
                        }
                    }
                }
            }
            checkingExistingVault = false
        }
    }

    suspend fun setLog(msg: String) = withContext(Dispatchers.Main) { statusLog = msg }
    suspend fun setBusy(flag: Boolean) = withContext(Dispatchers.Main) { busy = flag }

    fun applyDecodedPairingPayload(raw: String) {
        val payload = runCatching { DevicePairingProtocol.decodeQrPayload(raw) }
            .onFailure { err -> statusLog = err.message ?: "Invalid pairing Setup Code." }
            .getOrNull() ?: return
        apiIdText = payload.apiId.toString()
        apiHashText = payload.apiHash
        channelTitle = payload.channelTitle
        pairedChannelChatId = payload.channelChatId
        pendingLanPairing = payload.lan
        showPairFromDeviceDialog = false
        busy = true
        statusLog = "Paired! Connecting to Telegram..."
        scope.launch(Dispatchers.IO) {
            val (cfgWithKey, dbKey) = try {
                configStore.getOrCreateTdlibDbKey(
                    initialConfig.copy(
                        apiId = payload.apiId,
                        apiHash = payload.apiHash,
                        channelChatId = payload.channelChatId,
                        channelTitle = payload.channelTitle
                    )
                )
            } catch (e: Exception) {
                setLog(e.message ?: "Session save failed")
                setBusy(false)
                return@launch
            }
            try {
                configStore.save(cfgWithKey)
                withContext(Dispatchers.Main) { onConfigUpdated(cfgWithKey) }
                val paths = StoragePaths(
                    tdlibDatabaseDir = File(baseDir, "tdlib-db").absolutePath,
                    tdlibFilesDir = File(baseDir, "tdlib-files").absolutePath,
                    indexDbPath = indexDbFile.absolutePath,
                    tempDir = File(baseDir, "tmp").absolutePath
                )
                gateway.start(TelegramApiCredentials(payload.apiId, payload.apiHash), paths, dbKey)
            } catch (e: Exception) {
                setLog("Pairing connect failed: ${e.message}")
            } finally {
                dbKey.zeroize()
                setBusy(false)
            }
        }
    }

    fun readAndApplyApiFromClipboard(overwriteExisting: Boolean): String? {
        val clipText = runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard
                .getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
        }.getOrNull().orEmpty()
        if (clipText.isBlank()) return null
        val parsed = TelegramApiClipboardParser.parse(clipText)
        val parsedId = parsed.apiId
        val parsedHash = parsed.apiHash
        var filledId = false
        var filledHash = false
        if (parsedId != null && (overwriteExisting || apiIdText.isBlank())) {
            apiIdText = parsedId.toString()
            filledId = true
        }
        if (!parsedHash.isNullOrBlank() && (overwriteExisting || apiHashText.isBlank())) {
            apiHashText = parsedHash
            filledHash = true
        }
        return when {
            filledId && filledHash -> "Auto-filled api_id and api_hash from clipboard!"
            filledHash -> "Auto-filled api_hash from clipboard. Now copy/enter api_id."
            filledId -> "Auto-filled api_id from clipboard. Now copy/enter 32-char api_hash."
            else -> null
        }
    }

    // Automatically detect copied API keys when user returns from my.telegram.org in their browser
    DisposableEffect(hostWindow, authState) {
        if (authState != AuthState.Disconnected && authState != AuthState.Closed) {
            return@DisposableEffect onDispose { }
        }
        val listener = object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent?) {
                if (apiIdText.isBlank() || apiHashText.isBlank()) {
                    readAndApplyApiFromClipboard(overwriteExisting = false)?.let { msg ->
                        statusLog = msg
                    }
                }
            }
            override fun windowLostFocus(e: WindowEvent?) = Unit
        }
        hostWindow.addWindowFocusListener(listener)
        onDispose { hostWindow.removeWindowFocusListener(listener) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(28.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DesktopBrandAssets.windowIconBitmap?.let { logo ->
                            Image(bitmap = logo, contentDescription = "CrypDrive logo", modifier = Modifier.size(56.dp))
                        }
                        Text("CrypDrive", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            text = "Private encrypted cloud backed by your Telegram",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (statusLog.isNotBlank()) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Text(statusLog, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp))
                        }
                    }

                    when (val state = authState) {
                        AuthState.Disconnected, AuthState.Closed -> {
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = { showPairFromDeviceDialog = true }
                            ) { Text("Link from Another Device (QR / Code)") }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HorizontalDivider(Modifier.weight(1f))
                                Text("OR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                HorizontalDivider(Modifier.weight(1f))
                            }
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("Connect Your Telegram API (1 min)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text("1. Click Open my.telegram.org & sign in with Telegram.", style = MaterialTheme.typography.bodySmall)
                                    Text("2. Open API tools & copy api_id + api_hash.", style = MaterialTheme.typography.bodySmall)
                                    Text("3. Return here — fields auto-fill automatically.", style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(4.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                runCatching {
                                                    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                                                        Desktop.getDesktop().browse(java.net.URI("https://my.telegram.org/apps"))
                                                        statusLog = "Opened my.telegram.org/apps. Log in, copy your keys, and switch back here!"
                                                    }
                                                }.onFailure { err ->
                                                    statusLog = "Could not open browser: ${err.message}. Visit https://my.telegram.org/apps"
                                                }
                                            }
                                        ) { Text("Open my.telegram.org") }
                                        OutlinedButton(
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                statusLog = readAndApplyApiFromClipboard(overwriteExisting = true)
                                                    ?: "No api_id or 32-char api_hash found in clipboard. Copy from my.telegram.org first."
                                            }
                                        ) { Text("Paste & Auto-Fill") }
                                    }
                                }
                            }
                            OutlinedTextField(value = apiIdText, onValueChange = { apiIdText = it }, label = { Text("Telegram api_id") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = apiHashText, onValueChange = { apiHashText = it }, label = { Text("Telegram api_hash") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                onClick = {
                                    val creds = TelegramApiCredentials(apiIdText.trim().toIntOrNull() ?: 0, apiHashText.trim())
                                    if (!creds.isValid) { statusLog = "Please enter a valid api_id and api_hash."; return@Button }
                                    busy = true
                                    statusLog = "Connecting to Telegram..."
                                    scope.launch(Dispatchers.IO) {
                                        val (cfgWithKey, dbKey) = try {
                                            configStore.getOrCreateTdlibDbKey(initialConfig.copy(apiId = creds.apiId, apiHash = creds.apiHash))
                                        } catch (e: Exception) {
                                            setLog(e.message ?: "Session save failed")
                                            setBusy(false)
                                            return@launch
                                        }
                                        try {
                                            configStore.save(cfgWithKey)
                                            withContext(Dispatchers.Main) { onConfigUpdated(cfgWithKey) }
                                            val paths = StoragePaths(
                                                tdlibDatabaseDir = File(baseDir, "tdlib-db").absolutePath,
                                                tdlibFilesDir = File(baseDir, "tdlib-files").absolutePath,
                                                indexDbPath = indexDbFile.absolutePath,
                                                tempDir = File(baseDir, "tmp").absolutePath
                                            )
                                            gateway.start(creds, paths, dbKey)
                                        } catch (e: Exception) { setLog("Start failed: ${e.message}") } finally {
                                            dbKey.zeroize()
                                            setBusy(false)
                                        }
                                    }
                                }
                            ) { Text("Connect to Telegram") }
                        }

                        AuthState.WaitingPhoneNumber -> {
                            OutlinedTextField(value = phoneText, onValueChange = { phoneText = it }, label = { Text("Phone (+91...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp), onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitPhoneNumber(phoneText) }.onSuccess { setLog("Login code requested.") }.onFailure { setLog("Phone error: ${it.message}") }
                                    setBusy(false)
                                }
                            }) { Text("Send Code") }
                        }

                        is AuthState.WaitingCode -> {
                            OutlinedTextField(value = codeText, onValueChange = { codeText = it }, label = { Text("Telegram Login Code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp), onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitAuthCode(codeText) }.onSuccess { setLog("Verifying code...") }.onFailure { setLog("Code error: ${it.message}") }
                                    setBusy(false)
                                }
                            }) { Text("Verify Code") }
                        }

                        is AuthState.WaitingPassword -> {
                            OutlinedTextField(value = twoFaText, onValueChange = { twoFaText = it }, label = { Text("Telegram 2FA Password (${state.passwordHint})") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp), onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitTwoFactorPassword(twoFaText) }.onSuccess { setLog("Verifying 2FA password...") }.onFailure { setLog("2FA error: ${it.message}") }
                                    setBusy(false)
                                }
                            }) { Text("Verify 2FA") }
                        }

                        AuthState.Ready -> {
                            val activeLan = pendingLanPairing
                            if (activeLan != null) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("One-Tap Unlock from Host Device (Same Wi-Fi)", fontWeight = FontWeight.Bold)
                                        val sas = lanSasCode
                                        if (sas != null) {
                                            Text(
                                                text = "Match code on host device: ${sas.chunked(3).joinToString(" ")}",
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text("Tap 'Approve' on the other device to transfer the encrypted vault key.", style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            Text(
                                                "Your other device offered encrypted Wi-Fi pairing. Confirm the 6-digit code on both screens to unlock without typing your vault password.",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            Button(
                                                enabled = !lanPairingBusy,
                                                modifier = Modifier.fillMaxWidth(),
                                                onClick = {
                                                    lanPairingBusy = true
                                                    statusLog = "Contacting host device on Wi-Fi..."
                                                    scope.launch(Dispatchers.IO) {
                                                        try {
                                                            val session = LanPairingClient.requestPairing(activeLan)
                                                            withContext(Dispatchers.Main) { lanSasCode = session.sasCode }
                                                            val payload = LanPairingClient.waitForApproval(session)
                                                            val json = Json { ignoreUnknownKeys = true }
                                                            val header = json.decodeFromString<VaultHeader>(payload.vaultHeaderJson)
                                                            val rawMaster = Base64.getDecoder().decode(payload.masterKeyBase64)
                                                            val masterKey = try {
                                                                VaultMasterKey(rawMaster)
                                                            } finally {
                                                                rawMaster.zeroize()
                                                            }
                                                            val chatId = pairedChannelChatId
                                                                ?: initialConfig.channelChatId
                                                                ?: gateway.findPrivateStorageChannel(channelTitle.trim())?.chatId
                                                                ?: error("Could not locate paired storage channel.")
                                                            val tmpDir = File(baseDir, "tmp").also { it.mkdirs() }
                                                            val driverFactory = EncryptedDatabaseDriverFactory()
                                                            val indexKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, header.vaultId)
                                                            val driver = driverFactory.createDriver(indexDbFile.absolutePath, indexKeyHex)
                                                            val indexRepo = DriveIndexRepository(DriveDatabase(driver))
                                                            if (indexRepo.countNodes() == 0L) {
                                                                VaultRestoreService.rebuildIndex(gateway, chatId, masterKey, header.vaultId, indexRepo, tmpDir)
                                                            }
                                                            var savedDpapi = false
                                                            if (dpapiLocker.isAvailable()) {
                                                                runCatching { dpapiLocker.protectMasterKey(masterKey) }
                                                                savedDpapi = dpapiLocker.hasStoredKey()
                                                            }
                                                            val updatedCfg = initialConfig.copy(
                                                                apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                                apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                                channelChatId = chatId,
                                                                channelTitle = channelTitle.trim(),
                                                                vaultHeaderJson = payload.vaultHeaderJson,
                                                                requirePasswordOnOpen = !savedDpapi
                                                            )
                                                            configStore.save(updatedCfg)
                                                            val engine = TransferEngine(gateway, indexRepo, masterKey, header.vaultId, chatId, tmpDir)
                                                            val controller = DriveSessionController(gateway, indexRepo, engine, header, masterKey, chatId, tmpDir)
                                                            withContext(Dispatchers.Main) {
                                                                pendingLanPairing = null
                                                                lanSasCode = null
                                                                onConfigUpdated(updatedCfg)
                                                                onDriverOpened(driver)
                                                                onVaultReady(controller, header, chatId, savedDpapi)
                                                            }
                                                        } catch (e: Exception) {
                                                            setLog("Wi-Fi unlock failed: ${e.message}. You can enter your Vault Password below instead.")
                                                            withContext(Dispatchers.Main) {
                                                                lanSasCode = null
                                                                pendingLanPairing = null
                                                            }
                                                        } finally {
                                                            withContext(Dispatchers.Main) { lanPairingBusy = false }
                                                        }
                                                    }
                                                }
                                            ) { Text("Request Approval from Host Device") }
                                        }
                                    }
                                }
                            }
                            if (checkingExistingVault) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Checking for your existing vault…", style = MaterialTheme.typography.bodySmall)
                                }
                            } else if (detectedExistingVault != null || activeLan != null) {
                                Text(
                                    text = if (detectedChannel != null) "Vault Found: ${detectedChannel!!.title}" else "Unlock Your CrypDrive Vault",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (activeLan != null) "Approve on your host device or enter your vault password." else "Enter your vault password to open your files.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (vaultSetupMode == 2) {
                                    OutlinedTextField(value = recoveryCodeInput, onValueChange = { recoveryCodeInput = it }, label = { Text("Recovery Code") }, modifier = Modifier.fillMaxWidth())
                                } else {
                                    OutlinedTextField(value = vaultPassword, onValueChange = { vaultPassword = it }, label = { Text("Vault Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                                }
                                TextButton(
                                    onClick = { vaultSetupMode = if (vaultSetupMode == 2) 1 else 2 },
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text(if (vaultSetupMode == 2) "Use Vault Password instead" else "Forgot password? Use Recovery Code")
                                }
                            } else {
                                Text("Create Your Encrypted Vault", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (dpapiAvailable) {
                                        FilterChip(
                                            selected = vaultSetupMode == 0,
                                            onClick = { vaultSetupMode = 0 },
                                            label = { Text("Windows Key (Easy)") }
                                        )
                                    }
                                    FilterChip(
                                        selected = vaultSetupMode == 1,
                                        onClick = { vaultSetupMode = 1 },
                                        label = { Text("Password") }
                                    )
                                }
                                if (vaultSetupMode == 0) {
                                    Text(
                                        "Opens automatically on this PC — no password to remember.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    OutlinedTextField(value = vaultPassword, onValueChange = { vaultPassword = it }, label = { Text("Vault Password (12+ chars)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                                }
                            }

                            if (dpapiAvailable && vaultSetupMode != 0) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = rememberDevice, onCheckedChange = { rememberDevice = it })
                                    Text("Remember this PC (open automatically next time)", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Button(
                                enabled = !busy && !checkingExistingVault && when (vaultSetupMode) {
                                    0 -> dpapiAvailable
                                    1 -> if (detectedExistingVault != null || activeLan != null) vaultPassword.isNotBlank() else vaultPassword.length >= 12
                                    else -> recoveryCodeInput.isNotBlank()
                                },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                onClick = {
                                    busy = true
                                    statusLog = "Opening storage channel & checking vault header..."
                                    val selectedMode = vaultSetupMode
                                    val shouldRemember = if (selectedMode == 0) true else rememberDevice
                                    val pwChars = vaultPassword.toCharArray()
                                    val recCode = recoveryCodeInput.trim()
                                    val cleanTitle = channelTitle.trim()
                                    scope.launch(Dispatchers.IO) {
                                        var randomPassBytes: ByteArray? = null
                                        var generatedPwChars: CharArray? = null
                                        try {
                                            val channel = activeChannel
                                                ?: pairedChannelChatId?.let { gateway.getPrivateStorageChannel(it) }
                                                ?: initialConfig.channelChatId?.let { gateway.getPrivateStorageChannel(it) }
                                                ?: gateway.findPrivateStorageChannel(cleanTitle)
                                                ?: gateway.createPrivateStorageChannel(cleanTitle)
                                            withContext(Dispatchers.Main) { activeChannel = channel }

                                            val tmpDir = File(baseDir, "tmp").also { it.mkdirs() }
                                            val driverFactory = EncryptedDatabaseDriverFactory()
                                            val existingHeader = VaultRestoreService.fetchLatestVaultHeaderOrNull(gateway, channel.chatId, tmpDir)

                                            if (existingHeader != null) {
                                                if (selectedMode == 0) {
                                                    setLog("An existing encrypted vault was found in this Telegram channel. Choose 'Custom Password' or 'Recovery Code' to unlock it (never overwritten).")
                                                    return@launch
                                                }
                                                val masterKey = if (selectedMode == 2) {
                                                    RecoveryCode.parse(recCode).use { parsed -> VaultKeyManager.unlockWithRecoveryCode(existingHeader, parsed) }
                                                } else {
                                                    VaultKeyManager.unlockWithPassword(existingHeader, pwChars)
                                                }
                                                val indexKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, existingHeader.vaultId)
                                                val driver = driverFactory.createDriver(indexDbFile.absolutePath, indexKeyHex)
                                                val indexRepo = DriveIndexRepository(DriveDatabase(driver))
                                                if (indexRepo.countNodes() == 0L) {
                                                    VaultRestoreService.rebuildIndex(gateway, channel.chatId, masterKey, existingHeader.vaultId, indexRepo, tmpDir)
                                                }

                                                var savedDpapi = false
                                                if (shouldRemember && dpapiLocker.isAvailable()) {
                                                    runCatching { dpapiLocker.protectMasterKey(masterKey) }
                                                    savedDpapi = dpapiLocker.hasStoredKey()
                                                }
                                                val updatedCfg = initialConfig.copy(
                                                    apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                    apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                    channelChatId = channel.chatId,
                                                    channelTitle = channel.title,
                                                    vaultHeaderJson = configStore.encodeVaultHeader(existingHeader),
                                                    requirePasswordOnOpen = !shouldRemember
                                                )
                                                configStore.save(updatedCfg)

                                                val engine = TransferEngine(gateway, indexRepo, masterKey, existingHeader.vaultId, channel.chatId, tmpDir)
                                                val controller = DriveSessionController(gateway, indexRepo, engine, existingHeader, masterKey, channel.chatId, tmpDir)
                                                withContext(Dispatchers.Main) {
                                                    onConfigUpdated(updatedCfg)
                                                    onDriverOpened(driver)
                                                    onVaultReady(controller, existingHeader, channel.chatId, savedDpapi)
                                                }
                                            } else {
                                                if (selectedMode == 2) {
                                                    setLog("No existing vault header found in '$cleanTitle'. Choose 'Windows Key' or 'Custom Password' to create a new vault.")
                                                    return@launch
                                                }
                                                if (indexDbFile.isFile) {
                                                    val backup = File(baseDir, "index.db.bak.${System.currentTimeMillis()}")
                                                    indexDbFile.renameTo(backup)
                                                }
                                                val createPwChars = if (selectedMode == 0) {
                                                    randomPassBytes = CryptoPrimitives.randomBytes(32)
                                                    Base64.getUrlEncoder().withoutPadding().encodeToString(randomPassBytes).toCharArray().also {
                                                        generatedPwChars = it
                                                    }
                                                } else {
                                                    pwChars
                                                }
                                                val created = VaultKeyManager.createVault(createPwChars)
                                                VaultRestoreService.publishPinnedVaultHeader(gateway, channel.chatId, created.header, tmpDir)
                                                val indexKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
                                                val driver = driverFactory.createDriver(indexDbFile.absolutePath, indexKeyHex)
                                                val indexRepo = DriveIndexRepository(DriveDatabase(driver))

                                                var savedDpapi = false
                                                if (shouldRemember && dpapiLocker.isAvailable()) {
                                                    runCatching { dpapiLocker.protectMasterKey(created.masterKey) }
                                                    savedDpapi = dpapiLocker.hasStoredKey()
                                                }
                                                val updatedCfg = initialConfig.copy(
                                                    apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                    apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                    channelChatId = channel.chatId,
                                                    channelTitle = channel.title,
                                                    vaultHeaderJson = configStore.encodeVaultHeader(created.header),
                                                    requirePasswordOnOpen = !shouldRemember
                                                )
                                                configStore.save(updatedCfg)

                                                val engine = TransferEngine(gateway, indexRepo, created.masterKey, created.header.vaultId, channel.chatId, tmpDir)
                                                val controller = DriveSessionController(gateway, indexRepo, engine, created.header, created.masterKey, channel.chatId, tmpDir)
                                                withContext(Dispatchers.Main) {
                                                    onConfigUpdated(updatedCfg)
                                                    onDriverOpened(driver)
                                                    onVaultCreated(controller, created.header, channel.chatId, created.recoveryCode, savedDpapi)
                                                }
                                            }
                                        } catch (e: Exception) {
                                            setLog("Vault setup failed: ${e.message}")
                                        } finally {
                                            pwChars.zeroize()
                                            randomPassBytes?.zeroize()
                                            generatedPwChars?.zeroize()
                                            setBusy(false)
                                        }
                                    }
                                }
                            ) {
                                Text(
                                    when {
                                        detectedExistingVault != null || activeLan != null -> "Unlock Vault"
                                        vaultSetupMode == 0 -> "Create Vault"
                                        vaultSetupMode == 2 -> "Restore Vault"
                                        else -> "Create Encrypted Vault"
                                    }
                                )
                            }
                        }

                        is AuthState.Error -> {
                            Text(state.message, color = MaterialTheme.colorScheme.error)
                            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp), onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    withTimeoutOrNull(1_500L) { runCatching { gateway.close() } }
                                    setBusy(false)
                                }
                            }) { Text("Try Again") }
                        }
                        AuthState.WaitingTdlibParameters, AuthState.LoggingOut -> CircularProgressIndicator()
                    }
                }
            }
        }
    }

    if (showPairFromDeviceDialog) {
        var pastedCode by remember { mutableStateOf("") }
        var decodeError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showPairFromDeviceDialog = false },
            title = { Text("Pair from Another Device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 380.dp, max = 460.dp)) {
                    Text(
                        "On your already logged-in CrypDrive (Windows, Linux, or Android), open 'Link Another Device (QR)' and copy the Setup Code — or select a screenshot of its QR code.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pastedCode,
                        onValueChange = { pastedCode = it; decodeError = null },
                        label = { Text("Paste Setup Code (pdrive-pair:1:...)") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                val chosen = DesktopDragAndDrop.pickFilesForUpload(hostWindow as? java.awt.Frame).firstOrNull() ?: return@launch
                                val decoded = runCatching { decodeQrImageFile(chosen) }.getOrNull()
                                withContext(Dispatchers.Main) {
                                    if (!decoded.isNullOrBlank()) {
                                        pastedCode = decoded
                                        decodeError = null
                                    } else {
                                        decodeError = "Could not find a valid QR code in '${chosen.name}'."
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Load QR Code Image File…") }
                    if (!decodeError.isNullOrBlank()) {
                        Text(decodeError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = pastedCode.isNotBlank(),
                    onClick = { applyDecodedPairingPayload(pastedCode.trim()) }
                ) { Text("Connect & Pair") }
            },
            dismissButton = {
                TextButton(onClick = { showPairFromDeviceDialog = false }) { Text("Cancel") }
            }
        )
    }
}

private fun decodeQrImageFile(file: File): String? {
    val img = ImageIO.read(file) ?: return null
    val pixels = IntArray(img.width * img.height)
    img.getRGB(0, 0, img.width, img.height, pixels, 0, img.width)
    val source = RGBLuminanceSource(img.width, img.height, pixels)
    val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }
    return try {
        reader.decode(BinaryBitmap(HybridBinarizer(source))).text
    } finally {
        reader.reset()
    }
}
