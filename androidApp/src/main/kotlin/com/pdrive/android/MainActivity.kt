package com.pdrive.android

import com.pdrive.shared.storage.DriveCache
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import app.cash.sqldelight.db.SqlDriver
import com.pdrive.android.media.AndroidCameraBackupWorker
import com.pdrive.android.media.EncryptedMediaDataSource
import com.pdrive.android.security.AndroidAppConfigStore
import com.pdrive.android.security.AndroidKeystoreVaultLocker
import com.pdrive.android.security.AndroidSessionConfig
import com.pdrive.android.security.AutoLockObserver
import com.pdrive.android.transfer.BatteryOptimizationHelper
import com.pdrive.android.transfer.TransferRuntimeRegistry
import com.pdrive.android.transfer.TransferWorker
import com.pdrive.android.ui.AndroidLinkDeviceDialog
import com.pdrive.android.ui.AndroidMandatoryUpdateScreen
import com.pdrive.android.ui.AndroidQrScannerDialog
import com.pdrive.android.ui.AndroidRecoveryCodeScreen
import com.pdrive.android.ui.CrypDriveAndroidPlayerDialog
import com.pdrive.android.ui.DriveMainScreen
import com.pdrive.android.ui.MyTelegramWebViewDialog
import com.pdrive.android.ui.PDriveDarkColors
import com.pdrive.android.ui.PDriveLightColors
import com.pdrive.android.ui.VaultLockScreen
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
import com.pdrive.shared.pairing.DevicePairingProtocol
import com.pdrive.shared.pairing.LanPairingClient
import com.pdrive.shared.pairing.LanPairingDescriptor
import com.pdrive.shared.restore.VaultRestoreService
import com.pdrive.shared.session.DriveSessionController
import com.pdrive.shared.storage.AndroidTdlibGateway
import com.pdrive.shared.storage.AuthState
import com.pdrive.shared.storage.StorageChannel
import com.pdrive.shared.transfer.TransferEngine
import com.pdrive.shared.update.AvailableUpdate
import com.pdrive.shared.update.GitHubUpdateConfig
import com.pdrive.shared.update.GitHubUpdateManager
import com.pdrive.shared.update.UpdateCheckResult
import com.pdrive.shared.update.UpdatePlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json

class MainActivity : FragmentActivity() {

    private val gateway = AndroidTdlibGateway()
    private lateinit var vaultLocker: AndroidKeystoreVaultLocker
    private lateinit var configStore: AndroidAppConfigStore
    private var autoLockObserver: AutoLockObserver? = null

    private val sessionConfig = mutableStateOf(AndroidSessionConfig())
    private val activeController = mutableStateOf<DriveSessionController?>(null)
    private var activeDriver: SqlDriver? = null
    private val activeHeader = mutableStateOf<VaultHeader?>(null)
    private val activeChatId = mutableStateOf<Long?>(null)
    private val pendingRecoveryCode = mutableStateOf<RecoveryCode?>(null)
    private val pendingRecoveryController = mutableStateOf<DriveSessionController?>(null)
    private val playingMediaNode = mutableStateOf<Nodes?>(null)
    private val lockError = mutableStateOf<String?>(null)
    private val pendingSharedUris = mutableStateListOf<Uri>()
    private val showQrScanner = mutableStateOf(false)
    private val showLinkDeviceDialog = mutableStateOf(false)
    private val localCacheBytes = mutableLongStateOf(0L)
    private val requiredUpdate = mutableStateOf<AvailableUpdate?>(null)
    private val hasCameraPermission = mutableStateOf(false)
    private val pendingLanPairing = mutableStateOf<LanPairingDescriptor?>(null)
    private val navHistory = mutableStateOf(listOf<String?>(null))
    private val navIndex = mutableIntStateOf(0)

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission.value = granted
    }

    private val pickDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            requestNotificationPermissionIfNeeded()
            enqueueContentUris(uris)
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            requestNotificationPermissionIfNeeded()
            enqueueDocumentTreeUpload(treeUri)
        }
    }

    private val exportAllLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            exportAllFilesToTree(treeUri)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Upload continues even if user declines notifications */ }

    private val cameraBackupPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            if (Build.VERSION.SDK_INT >= 34 && grants[Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED] == true &&
                (grants[Manifest.permission.READ_MEDIA_IMAGES] != true || grants[Manifest.permission.READ_MEDIA_VIDEO] != true)) {
                Toast.makeText(this, "Only accessible camera photos and videos will be backed up.", Toast.LENGTH_LONG).show()
            }
            enableCameraBackupInternal(true)
        } else {
            Toast.makeText(this, "Media permission required for Camera Backup.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Blueprint security rule: prevent screenshots and recent-apps thumbnail leaks
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        vaultLocker = AndroidKeystoreVaultLocker(this)
        configStore = AndroidAppConfigStore(this)
        val loadedConfig = configStore.load()
        sessionConfig.value = loadedConfig
        activeHeader.value = loadedConfig.vaultHeader()
        activeChatId.value = loadedConfig.channelChatId
        localCacheBytes.longValue = DriveCache.size(filesDir)

        // Auto-reconnect TDLib on relaunch when encrypted session config exists
        loadedConfig.credentials()?.let { creds ->
            lifecycleScope.launch(Dispatchers.IO) {
                val (updated, dbKey) = configStore.getOrCreateTdlibDbKey(loadedConfig)
                try {
                    val paths = StoragePaths(
                        tdlibDatabaseDir = File(filesDir, "tdlib-db").absolutePath,
                        tdlibFilesDir = File(filesDir, "tdlib-files").absolutePath,
                        indexDbPath = "pdrive_index.db",
                        tempDir = File(filesDir, "tmp").absolutePath
                    )
                    gateway.start(creds, paths, dbKey)
                    withContext(Dispatchers.Main) { sessionConfig.value = updated }
                } catch (_: Exception) {
                    // User can still unlock offline or reset session from lock screen
                } finally {
                    dbKey.zeroize()
                }
            }
        }

        autoLockObserver = AutoLockObserver(
            timeoutMillis = DriveSessionController.DEFAULT_AUTO_LOCK_MILLIS,
            onBackgrounded = { activeController.value?.onAppBackgrounded() },
            onForegrounded = {
                val locked = activeController.value?.onAppForegrounded() == true
                if (locked) {
                    playingMediaNode.value = null
                    showLinkDeviceDialog.value = false
                }
            },
            onTimeout = {
                val ctrl = activeController.value
                if (ctrl != null && !ctrl.state.value.isLocked) {
                    ctrl.pauseAllTransfers()
                    TransferWorker.cancelActiveDrain(applicationContext)
                    runCatching { androidx.work.WorkManager.getInstance(applicationContext).cancelUniqueWork("pdrive_camera_backup") }
                    TransferRuntimeRegistry.detach(ctrl)
                    playingMediaNode.value = null
                    showLinkDeviceDialog.value = false
                    ctrl.lockVault()
                }
            }
        ).also { it.attach() }

        handleShareIntent(intent)

        setContent {
            val controller = activeController.value
            val uiState = controller?.state?.collectAsState()?.value
            val authState by gateway.authState.collectAsState()
            val isDark = uiState?.isDarkTheme ?: true
            val recCode = pendingRecoveryCode.value
            val recController = pendingRecoveryController.value
            val savedHeader = activeHeader.value
            val savedChatId = activeChatId.value

            // Auto-sync from Telegram whenever the vault is unlocked and TDLib connects + fetch linked Telegram account name
            LaunchedEffect(Unit) {
                val res = withContext(Dispatchers.IO) {
                    GitHubUpdateManager.checkForUpdates(UpdatePlatform.ANDROID)
                }
                if (res is UpdateCheckResult.UpdateRequired) {
                    enterMandatoryUpdateMode(res.update)
                }
            }

            // Re-check for mandatory updates whenever app resumes from background
            val rootLifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(rootLifecycleOwner) {
                val obs = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME && requiredUpdate.value == null) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            val res = GitHubUpdateManager.checkForUpdates(UpdatePlatform.ANDROID)
                            if (res is UpdateCheckResult.UpdateRequired) {
                                withContext(Dispatchers.Main) { enterMandatoryUpdateMode(res.update) }
                            }
                        }
                    }
                }
                rootLifecycleOwner.lifecycle.addObserver(obs)
                onDispose { rootLifecycleOwner.lifecycle.removeObserver(obs) }
            }

            val currentMandatoryUpdate = requiredUpdate.value
            LaunchedEffect(controller, uiState?.isLocked, authState, currentMandatoryUpdate) {
                if (currentMandatoryUpdate != null) return@LaunchedEffect
                if (authState == AuthState.Ready) {
                    withContext(Dispatchers.IO) {
                        gateway.getCurrentUser()?.let { me ->
                            val newName = me.fullName
                            val newUser = me.username.orEmpty()
                            if (newName != sessionConfig.value.telegramDisplayName || newUser != sessionConfig.value.telegramUsername) {
                                val updated = sessionConfig.value.copy(
                                    telegramDisplayName = newName,
                                    telegramUsername = newUser
                                )
                                configStore.save(updated)
                                withContext(Dispatchers.Main) { sessionConfig.value = updated }
                            }
                        }
                    }
                }
                val ctrl = controller ?: return@LaunchedEffect
                if (uiState?.isLocked != false || authState != AuthState.Ready) return@LaunchedEffect
                withContext(Dispatchers.IO) {
                    runCatching { ctrl.syncChannel() }
                    if (ctrl.listTransfers().any { it.state == "queued" || it.state == "waiting" }) {
                        TransferWorker.enqueueDrain(applicationContext)
                    }
                }
            }

            MaterialTheme(colorScheme = if (isDark) PDriveDarkColors else PDriveLightColors) {
                val mandatoryUpdate = requiredUpdate.value
                if (mandatoryUpdate != null) {
                    AndroidMandatoryUpdateScreen(update = mandatoryUpdate)
                } else if (recCode != null && recController != null) {
                    AndroidRecoveryCodeScreen(
                        recoveryCode = recCode,
                        onVerified = {
                            recCode.close()
                            pendingRecoveryCode.value = null
                            activeController.value = recController
                            pendingRecoveryController.value = null
                            TransferRuntimeRegistry.attach(recController)
                            flushPendingSharedUris()
                        }
                    )
                } else if (controller == null && savedHeader != null && savedChatId != null) {
                    val canBiometric = vaultLocker.isBiometricHardwareReady() && vaultLocker.hasWrappedKey()
                    VaultLockScreen(
                        canUseBiometric = canBiometric,
                        errorMessage = lockError.value,
                        onBiometricUnlock = {
                            vaultLocker.unlockWithBiometric(
                                activity = this@MainActivity,
                                onUnlocked = { key ->
                                    lifecycleScope.launch(Dispatchers.IO) {
                                        runCatching {
                                            openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuild = false)
                                        }.onSuccess {
                                            withContext(Dispatchers.Main) {
                                                lockError.value = null
                                                flushPendingSharedUris()
                                            }
                                        }.onFailure { err ->
                                            key.close()
                                            withContext(Dispatchers.Main) {
                                                lockError.value = "Failed to open index: ${err.message}"
                                            }
                                        }
                                    }
                                },
                                onInvalidated = { lockError.value = getString(R.string.biometric_invalidated) },
                                onError = { msg -> lockError.value = msg }
                            )
                        },
                        onPasswordUnlock = { passwordChars ->
                            lifecycleScope.launch(Dispatchers.Default) {
                                val unlocked = runCatching {
                                    VaultKeyManager.unlockWithPassword(savedHeader, passwordChars)
                                }.also { passwordChars.zeroize() }
                                unlocked.onSuccess { key ->
                                    runCatching {
                                        openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuild = false)
                                    }.onSuccess {
                                        withContext(Dispatchers.Main) {
                                            lockError.value = null
                                            if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                                vaultLocker.enrollAndWrapKey(this@MainActivity, key, {}, {})
                                            }
                                            flushPendingSharedUris()
                                        }
                                    }.onFailure { err ->
                                        key.close()
                                        withContext(Dispatchers.Main) { lockError.value = "Failed to open index: ${err.message}" }
                                    }
                                }.onFailure {
                                    withContext(Dispatchers.Main) { lockError.value = "Wrong vault password" }
                                }
                            }
                        },
                        onRecoveryUnlock = { recText ->
                            lifecycleScope.launch(Dispatchers.Default) {
                                val unlocked = runCatching {
                                    RecoveryCode.parse(recText).use { parsed ->
                                        VaultKeyManager.unlockWithRecoveryCode(savedHeader, parsed)
                                    }
                                }
                                unlocked.onSuccess { key ->
                                    runCatching {
                                        openControllerForUnlockedKey(savedHeader, savedChatId, key, rebuild = false)
                                    }.onSuccess {
                                        withContext(Dispatchers.Main) {
                                            lockError.value = null
                                            flushPendingSharedUris()
                                        }
                                    }.onFailure { err ->
                                        key.close()
                                        withContext(Dispatchers.Main) { lockError.value = "Failed to open index: ${err.message}" }
                                    }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) { lockError.value = err.message ?: "Invalid recovery code" }
                                }
                            }
                        },
                        onSignOut = { performSignOut() }
                    )
                } else if (controller == null) {
                    AndroidOnboardingAndVaultSetupScreen(
                        gateway = gateway,
                        appFilesDir = filesDir,
                        configStore = configStore,
                        initialConfig = sessionConfig.value,
                        onConfigUpdated = { sessionConfig.value = it },
                        onDriverOpened = { driver ->
                            runCatching { activeDriver?.close() }
                            activeDriver = driver
                        },
                        onVaultCreated = { createdController, header, chatId, recoveryCode ->
                            activeHeader.value = header
                            activeChatId.value = chatId
                            pendingRecoveryController.value = createdController
                            pendingRecoveryCode.value = recoveryCode
                        },
                        onVaultReady = { createdController, header, chatId ->
                            activeHeader.value = header
                            activeChatId.value = chatId
                            activeController.value = createdController
                            TransferRuntimeRegistry.attach(createdController)
                            flushPendingSharedUris()
                        }
                    )
                } else if (uiState != null && uiState.isLocked) {
                    val canBiometric = vaultLocker.isBiometricHardwareReady() && vaultLocker.hasWrappedKey()
                    VaultLockScreen(
                        canUseBiometric = canBiometric,
                        errorMessage = lockError.value,
                        onBiometricUnlock = {
                            vaultLocker.unlockWithBiometric(
                                activity = this@MainActivity,
                                onUnlocked = { key ->
                                    lockError.value = null
                                    controller.unlockWithKey(key)
                                    flushPendingSharedUris()
                                },
                                onInvalidated = { lockError.value = getString(R.string.biometric_invalidated) },
                                onError = { msg -> lockError.value = msg }
                            )
                        },
                        onPasswordUnlock = { passwordChars ->
                            val header = activeHeader.value
                            if (header == null) {
                                passwordChars.zeroize()
                                lockError.value = "Vault header unavailable"
                                return@VaultLockScreen
                            }
                            lifecycleScope.launch(Dispatchers.Default) {
                                val unlocked = runCatching {
                                    VaultKeyManager.unlockWithPassword(header, passwordChars)
                                }.also { passwordChars.zeroize() }
                                withContext(Dispatchers.Main) {
                                    unlocked.onSuccess { key ->
                                        lockError.value = null
                                        controller.unlockWithKey(key)
                                        if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                            vaultLocker.enrollAndWrapKey(this@MainActivity, key, {}, {})
                                        }
                                        flushPendingSharedUris()
                                    }.onFailure {
                                        lockError.value = "Wrong vault password"
                                    }
                                }
                            }
                        },
                        onRecoveryUnlock = { recText ->
                            val header = activeHeader.value ?: return@VaultLockScreen
                            lifecycleScope.launch(Dispatchers.Default) {
                                val unlocked = runCatching {
                                    RecoveryCode.parse(recText).use { parsed ->
                                        VaultKeyManager.unlockWithRecoveryCode(header, parsed)
                                    }
                                }
                                withContext(Dispatchers.Main) {
                                    unlocked.onSuccess { key ->
                                        lockError.value = null
                                        controller.unlockWithKey(key)
                                        flushPendingSharedUris()
                                    }.onFailure { err ->
                                        lockError.value = err.message ?: "Invalid recovery code"
                                    }
                                }
                            }
                        },
                        onSignOut = { performSignOut() }
                    )
                } else if (uiState != null) {
                    DriveMainScreen(
                        state = uiState,
                        cameraBackupEnabled = sessionConfig.value.cameraBackupEnabled,
                        canNavigateBack = navIndex.intValue > 0,
                        canNavigateForward = navIndex.intValue < navHistory.value.lastIndex,
                        accountDisplayName = sessionConfig.value.effectiveAccountName(),
                        telegramAccountName = sessionConfig.value.telegramDisplayName,
                        telegramUsername = sessionConfig.value.telegramUsername,
                        hasCustomAccountName = sessionConfig.value.customDisplayName.isNotBlank(),
                        localCacheBytes = localCacheBytes.longValue,
                        onUpdateCustomAccountName = { custom ->
                            val updated = sessionConfig.value.copy(customDisplayName = custom?.trim().orEmpty())
                            configStore.save(updated)
                            sessionConfig.value = updated
                            val msg = if (updated.customDisplayName.isBlank()) {
                                "Account name reset to Telegram name."
                            } else {
                                "Account name updated."
                            }
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        },
                        onOpenExternalUrl = { url ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                .onFailure { Toast.makeText(this@MainActivity, "Could not open link.", Toast.LENGTH_SHORT).show() }
                        },
                        onCheckForUpdates = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                when (val res = GitHubUpdateManager.checkForUpdates(UpdatePlatform.ANDROID)) {
                                    is UpdateCheckResult.UpdateRequired -> withContext(Dispatchers.Main) {
                                        enterMandatoryUpdateMode(res.update)
                                    }
                                    UpdateCheckResult.UpToDate -> withContext(Dispatchers.Main) {
                                        Toast.makeText(this@MainActivity, "Up to date (v${GitHubUpdateConfig.CURRENT_VERSION}).", Toast.LENGTH_SHORT).show()
                                    }
                                    is UpdateCheckResult.Unavailable -> withContext(Dispatchers.Main) {
                                        Toast.makeText(this@MainActivity, "Update check unavailable: ${res.reason}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        },
                        onLinkOtherDevice = { showLinkDeviceDialog.value = true },
                        onClearLocalCache = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val cleared = DriveCache.clear(filesDir)
                                val remaining = DriveCache.size(filesDir)
                                withContext(Dispatchers.Main) {
                                    localCacheBytes.longValue = remaining
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Cleared %.1f MB of local cache. Cloud files stay safe in Telegram.".format(cleared / (1024.0 * 1024.0)),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        onSelectSection = { controller.selectSection(it) },
                        onOpenFolder = { targetId ->
                            val curId = controller.state.value.currentFolderId
                            if (targetId != curId || controller.state.value.section != com.pdrive.shared.session.DriveSection.FILES) {
                                val trimmed = navHistory.value.take(navIndex.intValue + 1)
                                navHistory.value = trimmed + targetId
                                navIndex.intValue = navHistory.value.lastIndex
                            }
                            controller.openFolder(targetId)
                        },
                        onNavigateBack = {
                            if (navIndex.intValue > 0) {
                                navIndex.intValue--
                                controller.openFolder(navHistory.value[navIndex.intValue])
                            }
                        },
                        onNavigateForward = {
                            if (navIndex.intValue < navHistory.value.lastIndex) {
                                navIndex.intValue++
                                controller.openFolder(navHistory.value[navIndex.intValue])
                            }
                        },
                        onSearchChange = { controller.setSearchQuery(it) },
                        onFilterChange = { controller.setFileTypeFilter(it) },
                        onModifiedFilterChange = { controller.setModifiedFilter(it) },
                        onSortChange = { controller.setSortOrder(it) },
                        onToggleSortDirection = { controller.toggleSortDirection() },
                        onToggleGrid = { controller.toggleGridView() },
                        onToggleTheme = { controller.toggleTheme() },
                        onToggleCameraBackup = { enable ->
                            if (enable) requestCameraBackupPermissionsAndEnable() else enableCameraBackupInternal(false)
                        },
                        onCreateFolder = { name ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.createFolder(name) } }
                        },
                        onPickUploadFiles = { pickDocumentsLauncher.launch(arrayOf("*/*")) },
                        onPickUploadFolder = { pickFolderLauncher.launch(null) },
                        onDownloadNode = { node -> downloadNodeToPublicDownloads(controller, node) },
                        onExportAllFiles = { exportAllLauncher.launch(null) },
                        onDuplicateNode = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.duplicateFile(node.id) }
                                    .onSuccess {
                                        TransferWorker.enqueueDrain(applicationContext)
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(this@MainActivity, "Copying '${node.name}'...", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                            }
                        },
                        onStreamNode = { node -> playingMediaNode.value = node },
                        onLoadPreviewBytes = { node -> controller.downloadFileBytes(node.id, maxBytes = 6L * 1024L * 1024L) },
                        onGetNodePath = { nodeId -> controller.getNodePathLabel(nodeId) },
                        onGetChunkCount = { nodeId -> controller.getLatestVersion(nodeId)?.chunk_count?.toInt() ?: 0 },
                        onGetFolderSummary = { folderId -> controller.folderSizeSummary(folderId) },
                        onRenameNode = { node, newName ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.renameNode(node.id, newName) } }
                        },
                        onMoveNodes = { nodes, newParentId ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val res = controller.bulkMove(nodes.map { it.id }, newParentId)
                                withContext(Dispatchers.Main) {
                                    val msg = if (res.failedNames.isEmpty()) {
                                        "Moved ${res.movedCount} item(s)."
                                    } else {
                                        "Moved ${res.movedCount} of ${nodes.size} item(s). Failed: ${res.failedNames.take(2).joinToString(", ")}"
                                    }
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onSetNodesStarred = { nodes, starred ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.bulkSetStarred(nodes.map { it.id }, starred) } }
                        },
                        onTrashNodes = { nodes ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.bulkTrash(nodes.map { it.id }) } }
                        },
                        onRestoreNodes = { nodes ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.bulkRestore(nodes.map { it.id }) } }
                        },
                        onDeleteNodesForever = { nodes ->
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.bulkPermanentlyDelete(nodes.map { it.id }) } }
                        },
                        onEmptyTrash = {
                            lifecycleScope.launch(Dispatchers.IO) { runCatching { controller.emptyTrash() } }
                        },
                        onPauseTransfer = { id ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val wasUploading = controller.getTransfer(id)?.state == "uploading"
                                controller.pauseTransfer(id)
                                if (wasUploading) {
                                    TransferWorker.cancelActiveDrain(applicationContext)
                                    delay(200L)
                                    if (controller.listTransfers().any { it.state == "queued" || it.state == "waiting" }) {
                                        TransferWorker.enqueueDrain(applicationContext)
                                    }
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(this@MainActivity, "Upload paused.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onResumeTransfer = { id ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                controller.resumeTransfer(id)
                                TransferWorker.enqueueDrain(applicationContext)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(this@MainActivity, "Upload resumed.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onPauseAllTransfers = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                controller.pauseAllTransfers()
                                TransferWorker.cancelActiveDrain(applicationContext)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(this@MainActivity, "All uploads paused.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onResumeAllTransfers = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                controller.resumeAllTransfers()
                                TransferWorker.enqueueDrain(applicationContext)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(this@MainActivity, "All paused uploads resumed.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onRetryTransfer = { id ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                controller.retryTransfer(id)
                                TransferWorker.enqueueDrain(applicationContext)
                            }
                        },
                        onRetryAllFailed = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                controller.retryAllFailedTransfers()
                                TransferWorker.enqueueDrain(applicationContext)
                            }
                        },
                        onCancelTransfer = { id ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val wasUploading = controller.getTransfer(id)?.state == "uploading"
                                if (wasUploading) TransferWorker.cancelActiveDrain(applicationContext)
                                val source = controller.getTransfer(id)?.source
                                controller.cancelTransfer(id)
                                if (source != null && controller.getTransfer(id) == null) {
                                    TransferWorker.removeStagedFile(applicationContext, source)
                                }
                                if (wasUploading && controller.listTransfers().any { it.state == "queued" || it.state == "waiting" }) {
                                    TransferWorker.enqueueDrain(applicationContext)
                                }
                            }
                        },
                        onClearCompletedTransfers = {
                            lifecycleScope.launch(Dispatchers.IO) { controller.clearCompletedTransfers() }
                        },
                        onChangeVaultPassword = { newPw ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val res = runCatching { controller.changeVaultPassword(newPw) }.also { newPw.zeroize() }
                                res.onSuccess { rotated ->
                                    val updated = sessionConfig.value.copy(
                                        vaultHeaderJson = configStore.encodeVaultHeader(rotated)
                                    )
                                    val savedLocally = configStore.save(updated)
                                    withContext(Dispatchers.Main) {
                                        sessionConfig.value = updated
                                        activeHeader.value = rotated
                                        val msg = if (savedLocally) {
                                            "Vault password updated."
                                        } else {
                                            "Password updated online, but local save failed. Unlock with your new password next time."
                                        }
                                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                    }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(this@MainActivity, "Failed: ${err.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onVerifyIntegrity = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val (files, chunks, issues) = controller.verifyIndexIntegrity()
                                withContext(Dispatchers.Main) {
                                    val msg = if (issues.isEmpty()) {
                                        "Integrity OK: $files files, $chunks encrypted chunk refs verified."
                                    } else {
                                        "Found ${issues.size} issue(s): ${issues.take(2).joinToString("; ")}. Try Rebuild Index."
                                    }
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onRebuildIndex = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.rebuildIndex() }
                                    .onSuccess { stats ->
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(this@MainActivity, "Rebuilt index: ${stats.replayedJournalEntries} entries.", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .onFailure { err ->
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(this@MainActivity, "Rebuild failed: ${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                            }
                        },
                        onSyncChannel = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.syncChannel() }
                                    .onSuccess { count ->
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(this@MainActivity, "Synced $count new entry(ies).", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .onFailure { err ->
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(this@MainActivity, "Sync failed: ${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                            }
                        },
                        onSignOut = { performSignOut() },
                        onLockNow = {
                            playingMediaNode.value = null
                            controller.lockVault()
                        },
                        onOpenBatterySettings = { BatteryOptimizationHelper.openBatterySettings(this@MainActivity) }
                    )

                    val mediaNode = playingMediaNode.value
                    if (mediaNode != null) {
                        CrypDriveAndroidPlayerDialog(
                            controller = controller,
                            node = mediaNode,
                            onDownload = { downloadNodeToPublicDownloads(controller, mediaNode) },
                            onDismiss = {
                                playingMediaNode.value = null
                                localCacheBytes.longValue = DriveCache.size(filesDir)
                            }
                        )
                    }

                    val credsForQr = sessionConfig.value.credentials()
                    val headerForQr = activeHeader.value
                    val chatIdForQr = activeChatId.value
                    if (showLinkDeviceDialog.value && credsForQr != null && headerForQr != null && chatIdForQr != null) {
                        AndroidLinkDeviceDialog(
                            credentials = credsForQr,
                            channelChatId = chatIdForQr,
                            channelTitle = sessionConfig.value.channelTitle,
                            vaultHeaderJson = configStore.encodeVaultHeader(headerForQr),
                            masterKeyProvider = { controller.copyMasterKey() },
                            onDismiss = { showLinkDeviceDialog.value = false }
                        )
                    }
                }
                if (showQrScanner.value) {
                    hasCameraPermission.value = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                    AndroidQrScannerDialog(
                        hasCameraPermission = hasCameraPermission.value,
                        onRequestCameraPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                        onQrDecoded = { raw ->
                            showQrScanner.value = false
                            handleDecodedPairingQr(raw)
                        },
                        onDismiss = { showQrScanner.value = false }
                    )
                }
            }
        }
    }

    private fun handleDecodedPairingQr(raw: String) {
        val payload = runCatching { DevicePairingProtocol.decodeQrPayload(raw) }
            .onFailure { err ->
                Toast.makeText(this, err.message ?: "Invalid pairing QR code.", Toast.LENGTH_LONG).show()
            }.getOrNull() ?: return

        pendingLanPairing.value = payload.lan
        val updated = sessionConfig.value.copy(
            apiId = payload.apiId,
            apiHash = payload.apiHash,
            channelChatId = payload.channelChatId,
            channelTitle = payload.channelTitle
        )
        configStore.save(updated)
        sessionConfig.value = updated

        lifecycleScope.launch(Dispatchers.IO) {
            val (cfgWithKey, dbKey) = configStore.getOrCreateTdlibDbKey(updated)
            try {
                configStore.save(cfgWithKey)
                withContext(Dispatchers.Main) { sessionConfig.value = cfgWithKey }
                val paths = StoragePaths(
                    tdlibDatabaseDir = File(filesDir, "tdlib-db").absolutePath,
                    tdlibFilesDir = File(filesDir, "tdlib-files").absolutePath,
                    indexDbPath = "pdrive_index.db",
                    tempDir = File(filesDir, "tmp").absolutePath
                )
                gateway.start(TelegramApiCredentials(payload.apiId, payload.apiHash), paths, dbKey)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "Paired successfully! Complete Telegram login to finish linking.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "QR connect failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                dbKey.zeroize()
            }
        }
    }

    private suspend fun openControllerForUnlockedKey(
        header: VaultHeader,
        chatId: Long,
        masterKey: VaultMasterKey,
        rebuild: Boolean
    ): DriveSessionController {
        val tmpDir = File(filesDir, "tmp").also { it.mkdirs() }
        val indexDbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, header.vaultId)
        val driver = EncryptedDatabaseDriverFactory(applicationContext)
            .createDriver("pdrive_index.db", indexDbKeyHex)
        val index = DriveIndexRepository(DriveDatabase(driver))
        if (rebuild || index.countNodes() == 0L) {
            VaultRestoreService.rebuildIndex(gateway, chatId, masterKey, header.vaultId, index, tmpDir)
        }
        val engine = TransferEngine(gateway, index, masterKey, header.vaultId, chatId, tmpDir)
        val controller = DriveSessionController(gateway, index, engine, header, masterKey, chatId, tmpDir)
        controller.resetStuckUploadingTransfers()
        withContext(Dispatchers.Main) {
            runCatching { activeDriver?.close() }
            activeDriver = driver
            activeHeader.value = header
            activeChatId.value = chatId
            activeController.value = controller
            navHistory.value = listOf(null)
            navIndex.intValue = 0
            TransferRuntimeRegistry.attach(controller)
        }
        return controller
    }

    private fun enterMandatoryUpdateMode(update: AvailableUpdate) {
        // Cleanly stop all background transfers, workers, player, and pairing so nothing
        // competes with or stalls behind the mandatory update screen. Paused uploads keep progress!
        activeController.value?.let { ctrl ->
            runCatching { ctrl.pauseAllTransfers() }
            TransferRuntimeRegistry.detach(ctrl)
        }
        runCatching { TransferWorker.cancelActiveDrain(applicationContext) }
        runCatching { androidx.work.WorkManager.getInstance(applicationContext).cancelUniqueWork("pdrive_camera_backup") }
        playingMediaNode.value = null
        showLinkDeviceDialog.value = false
        showQrScanner.value = false
        requiredUpdate.value = update
    }

    private fun performSignOut() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { TransferWorker.cancelActiveDrain(applicationContext) }
            runCatching { androidx.work.WorkManager.getInstance(applicationContext).cancelUniqueWork("pdrive_camera_backup") }
            activeController.value?.let {
                TransferRuntimeRegistry.detach(it)
                it.lockVault()
            }
            runCatching { activeDriver?.close() }
            activeDriver = null
            val remoteLogoutOk = withTimeoutOrNull(3_000L) {
                runCatching { gateway.logout() }.isSuccess
            } == true
            val closeOk = withTimeoutOrNull(1_500L) {
                runCatching { gateway.close() }.isSuccess
            } == true
            vaultLocker.clearWrappedKey()
            configStore.clear()
            val leftoverItems = mutableListOf<String>()
            listOf(
                "tdlib-db", "tdlib-files", "thumb_cache", "upload_staging", "camera_backup_staging", "tmp"
            ).forEach { name ->
                val f = File(filesDir, name)
                if (f.exists()) {
                    val deleted = runCatching { f.deleteRecursively() }.getOrDefault(false)
                    if (!deleted && f.exists()) leftoverItems.add(name)
                }
            }
            listOf(
                "pdrive_index.db", "pdrive_index.db-wal", "pdrive_index.db-shm", "pdrive_index.db-journal"
            ).forEach { dbName ->
                val dbFile = getDatabasePath(dbName)
                if (dbFile.exists() && !deleteDatabase(dbName) && dbFile.exists()) {
                    leftoverItems.add(dbName)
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
            withContext(Dispatchers.Main) {
                playingMediaNode.value = null
                showLinkDeviceDialog.value = false
                pendingRecoveryCode.value?.close()
                pendingRecoveryCode.value = null
                pendingRecoveryController.value = null
                activeController.value = null
                activeHeader.value = null
                activeChatId.value = null
                pendingLanPairing.value = null
                navHistory.value = listOf(null)
                navIndex.intValue = 0
                sessionConfig.value = AndroidSessionConfig()
                lockError.value = null
                Toast.makeText(this@MainActivity, signOutMsg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestCameraBackupPermissionsAndEnable() {
        val perms = if (Build.VERSION.SDK_INT >= 34) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            enableCameraBackupInternal(true)
        } else {
            cameraBackupPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun enableCameraBackupInternal(enable: Boolean) {
        val updated = sessionConfig.value.copy(cameraBackupEnabled = enable)
        configStore.save(updated)
        sessionConfig.value = updated
        if (enable) {
            AndroidCameraBackupWorker.schedulePeriodicBackup(applicationContext, wifiOnly = true)
            Toast.makeText(this, "Camera Backup scheduled (Wi-Fi only).", Toast.LENGTH_SHORT).show()
        } else {
            androidx.work.WorkManager.getInstance(applicationContext).cancelUniqueWork("pdrive_camera_backup")
            Toast.makeText(this, "Camera Backup disabled.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        flushPendingSharedUris()
    }

    override fun onDestroy() {
        autoLockObserver?.detach()
        activeController.value?.let {
            TransferRuntimeRegistry.detach(it)
            it.lockVault()
        }
        pendingRecoveryCode.value?.close()
        runCatching { activeDriver?.close() }
        super.onDestroy()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) pendingSharedUris.add(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) pendingSharedUris.addAll(uris)
            }
        }
    }

    private fun flushPendingSharedUris() {
        val controller = activeController.value ?: return
        if (controller.state.value.isLocked || pendingSharedUris.isEmpty()) return
        val batch = pendingSharedUris.toList()
        pendingSharedUris.clear()
        enqueueContentUris(batch)
    }

    private fun enqueueContentUris(uris: List<Uri>) {
        val controller = activeController.value ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val stagingDir = File(filesDir, "upload_staging").also { it.mkdirs() }
            var queued = 0
            for (uri in uris) {
                val displayName = resolveDisplayName(uri) ?: "shared_${System.currentTimeMillis()}"
                val stagedFile = com.pdrive.shared.security.PathSanitizer.safeChildFile(
                    stagingDir,
                    "${System.currentTimeMillis()}_$displayName"
                )
                val copied = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        stagedFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    stagedFile.isFile
                }.getOrDefault(false)

                if (copied) {
                    val mime = contentResolver.getType(uri)
                    controller.enqueueFileUpload(file = stagedFile, mime = mime)
                    queued++
                }
            }
            if (queued > 0) {
                TransferWorker.enqueueDrain(applicationContext)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.share_queued_message, queued),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun enqueueDocumentTreeUpload(treeUri: Uri) {
        val controller = activeController.value ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val stagingDir = File(filesDir, "upload_staging").also { it.mkdirs() }
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootName = queryDocDisplayName(treeUri, rootDocId) ?: "Uploaded Folder"
            var queuedFiles = 0
            var createdFolders = 0

            suspend fun walkTree(docId: String, driveParentId: String?, folderName: String) {
                val createdFolderId = controller.createFolder(folderName, driveParentId)
                createdFolders++
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                contentResolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val entries = mutableListOf<Triple<String, String, String>>()
                    while (cursor.moveToNext()) {
                        entries.add(
                            Triple(
                                cursor.getString(idCol),
                                cursor.getString(nameCol) ?: "item",
                                cursor.getString(mimeCol) ?: "application/octet-stream"
                            )
                        )
                    }
                    for ((childId, childName, childMime) in entries) {
                        if (childMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            walkTree(childId, createdFolderId, childName)
                        } else {
                            val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            val staged = com.pdrive.shared.security.PathSanitizer.safeChildFile(
                                stagingDir,
                                "${System.currentTimeMillis()}_$childName"
                            )
                            val copied = runCatching {
                                contentResolver.openInputStream(childUri)?.use { input ->
                                    staged.outputStream().use { out -> input.copyTo(out) }
                                }
                                staged.isFile
                            }.getOrDefault(false)
                            if (copied) {
                                controller.enqueueFileUpload(staged, parentId = createdFolderId, mime = childMime)
                                queuedFiles++
                            }
                        }
                    }
                }
            }

            runCatching {
                walkTree(rootDocId, controller.state.value.currentFolderId, rootName)
            }.onSuccess {
                if (queuedFiles > 0) TransferWorker.enqueueDrain(applicationContext)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "Queued $queuedFiles file(s) across $createdFolders folder(s).",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Folder upload failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportAllFilesToTree(treeUri: Uri) {
        val controller = activeController.value ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val exportRootId = DocumentsContract.getTreeDocumentId(treeUri)
            val tmpDir = File(filesDir, "export_tmp").also { it.mkdirs() }
            var exportedFiles = 0
            var createdFolders = 0

            suspend fun exportLevel(driveParentId: String?, docParentId: String) {
                val docParentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docParentId)
                for (child in controller.listChildren(driveParentId)) {
                    if (child.type == "folder") {
                        val subUri = DocumentsContract.createDocument(
                            contentResolver,
                            docParentUri,
                            DocumentsContract.Document.MIME_TYPE_DIR,
                            child.name
                        ) ?: continue
                        createdFolders++
                        exportLevel(child.id, DocumentsContract.getDocumentId(subUri))
                    } else {
                        val tmpFile = com.pdrive.shared.security.PathSanitizer.safeChildFile(
                            tmpDir,
                            "${System.currentTimeMillis()}_${child.name}"
                        )
                        try {
                            controller.downloadFile(child.id, tmpFile)
                            val mime = child.mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                            val outUri = DocumentsContract.createDocument(contentResolver, docParentUri, mime, child.name)
                                ?: continue
                            contentResolver.openOutputStream(outUri)?.use { out ->
                                tmpFile.inputStream().use { inp -> inp.copyTo(out) }
                            }
                            exportedFiles++
                        } finally {
                            tmpFile.delete()
                        }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "Exporting all files from CrypDrive...", Toast.LENGTH_SHORT).show()
            }
            runCatching { exportLevel(null, exportRootId) }
                .onSuccess {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@MainActivity,
                            "Exported $exportedFiles file(s) across $createdFolders folder(s).",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .onFailure { err ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
        }
    }

    private fun queryDocDisplayName(treeUri: Uri, docId: String): String? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private var pendingLegacyDownload: Pair<DriveSessionController, Nodes>? = null
    private val legacyDownloadPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingLegacyDownload
        pendingLegacyDownload = null
        if (granted && request != null && activeController.value === request.first && !request.first.state.value.isLocked) {
            downloadNodeToPublicDownloads(request.first, request.second)
        } else if (!granted) {
            Toast.makeText(this, "Storage permission is required to save to Downloads.", Toast.LENGTH_LONG).show()
        }
    }

    private fun downloadNodeToPublicDownloads(controller: DriveSessionController, node: Nodes) {
        if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingLegacyDownload = controller to node
            legacyDownloadPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        requestNotificationPermissionIfNeeded()
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "Downloading '${node.name}' to Downloads/CrypDrive…", Toast.LENGTH_SHORT).show()
            }
            val tmpDir = File(cacheDir, "download_tmp").also { it.mkdirs() }
            val safeName = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(node.name)
            val tmpPlain = com.pdrive.shared.security.PathSanitizer.safeChildFile(tmpDir, "${System.currentTimeMillis()}_$safeName")
            try {
                controller.downloadFile(node.id, tmpPlain)
                val mime = node.mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                val (displayPath, savedUri) = saveToPublicDownloads(tmpPlain, safeName, mime)
                postDownloadCompleteNotification(safeName, displayPath, savedUri, mime)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Saved to $displayPath", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                tmpPlain.delete()
            }
        }
    }

    private fun postDownloadCompleteNotification(fileName: String, displayPath: String, contentUri: Uri?, mime: String) {
        val channelId = "crypdrive_downloads"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(channelId) == null) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Downloads", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Downloaded: $fileName")
            .setContentText("Saved to $displayPath")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Saved to $displayPath"))
            .setAutoCancel(true)
        if (contentUri != null) {
            val openIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pending = android.app.PendingIntent.getActivity(
                this,
                fileName.hashCode(),
                openIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.setContentIntent(pending)
        }
        runCatching { manager.notify(fileName.hashCode() and 0x7FFFFFFF, builder.build()) }
    }

    @Composable
    private fun AndroidOnboardingAndVaultSetupScreen(
        gateway: AndroidTdlibGateway,
        appFilesDir: File,
        configStore: AndroidAppConfigStore,
        initialConfig: AndroidSessionConfig,
        onConfigUpdated: (AndroidSessionConfig) -> Unit,
        onDriverOpened: (SqlDriver) -> Unit,
        onVaultCreated: (DriveSessionController, VaultHeader, Long, RecoveryCode) -> Unit,
        onVaultReady: (DriveSessionController, VaultHeader, Long) -> Unit
    ) {
        val authState by gateway.authState.collectAsState()
        val scope = rememberCoroutineScope()
        val lifecycleOwner = LocalLifecycleOwner.current
        val biometricReady = remember { vaultLocker.isBiometricHardwareReady() }

        var apiIdText by remember { mutableStateOf(initialConfig.apiId.takeIf { it > 0 }?.toString().orEmpty()) }
        var apiHashText by remember { mutableStateOf(initialConfig.apiHash) }
        var phoneText by remember { mutableStateOf("") }
        var codeText by remember { mutableStateOf("") }
        var twoFaText by remember { mutableStateOf("") }
        var channelTitle by remember { mutableStateOf(initialConfig.channelTitle.ifBlank { "Personal Cloud Vault" }) }
        var vaultPassword by remember { mutableStateOf("") }
        var recoveryCodeInput by remember { mutableStateOf("") }
        // 0 = Device Key Only (Biometric, No Password), 1 = Custom Password, 2 = Recovery Code
        var vaultSetupMode by remember { mutableIntStateOf(if (biometricReady) 0 else 1) }
        var activeChannel by remember { mutableStateOf<StorageChannel?>(null) }
        var statusLog by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var checkingExistingVault by remember { mutableStateOf(false) }
        var detectedExistingVault by remember { mutableStateOf<VaultHeader?>(null) }
        var detectedChannel by remember { mutableStateOf<StorageChannel?>(null) }
        var lanSasCode by remember { mutableStateOf<String?>(null) }
        var lanPairingBusy by remember { mutableStateOf(false) }
        var showWebViewHelper by remember { mutableStateOf(false) }
        val activeLan = pendingLanPairing.value

        // Automatically detect an existing CrypDrive vault as soon as Telegram login completes
        LaunchedEffect(authState) {
            if (authState == AuthState.Ready && detectedExistingVault == null && !checkingExistingVault) {
                checkingExistingVault = true
                withContext(Dispatchers.IO) {
                    runCatching {
                        val cleanTitle = channelTitle.trim().ifBlank { "Personal Cloud Vault" }
                        val ch = initialConfig.channelChatId?.let { gateway.getPrivateStorageChannel(it) }
                            ?: gateway.findPrivateStorageChannel(cleanTitle)
                        if (ch != null) {
                            val tmpDir = File(appFilesDir, "tmp").also { it.mkdirs() }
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

        fun readAndApplyApiFromClipboard(overwriteExisting: Boolean): String? {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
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

        // Auto-detect copied Telegram API keys when user switches back from their browser
        DisposableEffect(lifecycleOwner, authState) {
            if (authState != AuthState.Disconnected && authState != AuthState.Closed) {
                return@DisposableEffect onDispose { }
            }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && (apiIdText.isBlank() || apiHashText.isBlank())) {
                    readAndApplyApiFromClipboard(overwriteExisting = false)?.let { msg ->
                        statusLog = msg
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        if (showWebViewHelper) {
            MyTelegramWebViewDialog(
                onCredentialsCaptured = { id, hash ->
                    apiIdText = id.toString()
                    apiHashText = hash
                    showWebViewHelper = false
                    statusLog = "Captured your api_id and api_hash! Tap 'Connect to Telegram'."
                },
                onDismiss = { showWebViewHelper = false }
            )
        }

        LaunchedEffect(initialConfig.apiId, initialConfig.apiHash, initialConfig.channelTitle) {
            if (initialConfig.apiId > 0 && apiIdText.isBlank()) apiIdText = initialConfig.apiId.toString()
            if (initialConfig.apiHash.isNotBlank() && apiHashText.isBlank()) apiHashText = initialConfig.apiHash
            if (initialConfig.channelTitle.isNotBlank()) channelTitle = initialConfig.channelTitle
        }

        suspend fun setLog(msg: String) = withContext(Dispatchers.Main) { statusLog = msg }
        suspend fun setBusy(flag: Boolean) = withContext(Dispatchers.Main) { busy = flag }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 22.dp, vertical = 20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Clean, minimal header (no wall of text!)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(R.drawable.crypdrive_logo),
                        contentDescription = "CrypDrive logo",
                        modifier = Modifier.size(60.dp)
                    )
                    Text(
                        text = "CrypDrive",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Private encrypted cloud backed by your Telegram",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Show compact inline notice ONLY when there is an active message/error
                if (statusLog.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusLog,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                when (val state = authState) {
                    AuthState.Disconnected, AuthState.Closed -> {
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            onClick = {
                                hasCameraPermission.value = ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasCameraPermission.value) {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                                showQrScanner.value = true
                            }
                        ) { Text("Scan QR Code to Link Device") }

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
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Connect Your Telegram API (1 min)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("1. Tap Open below & sign in at my.telegram.org.", style = MaterialTheme.typography.bodySmall)
                                Text("2. Open API tools & copy api_id + api_hash.", style = MaterialTheme.typography.bodySmall)
                                Text("3. Return here — fields auto-fill automatically.", style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(4.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        modifier = Modifier.weight(1f),
                                        onClick = { showWebViewHelper = true }
                                    ) { Text("In-App") }
                                    OutlinedButton(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            runCatching {
                                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps")))
                                                statusLog = "Copy your keys from my.telegram.org and come back."
                                            }.onFailure { err ->
                                                statusLog = "Could not open browser: ${err.message}"
                                            }
                                        }
                                    ) { Text("Browser") }
                                    OutlinedButton(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            statusLog = readAndApplyApiFromClipboard(overwriteExisting = true)
                                                ?: "Copy api_id & api_hash from my.telegram.org first."
                                        }
                                    ) { Text("Paste") }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = apiIdText,
                            onValueChange = { apiIdText = it },
                            label = { Text("api_id") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = apiHashText,
                            onValueChange = { apiHashText = it },
                            label = { Text("api_hash") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            onClick = {
                                val creds = TelegramApiCredentials(apiIdText.trim().toIntOrNull() ?: 0, apiHashText.trim())
                                if (!creds.isValid) {
                                    statusLog = "Enter a valid api_id and 32-char api_hash."
                                    return@Button
                                }
                                busy = true
                                statusLog = "Connecting to Telegram…"
                                scope.launch(Dispatchers.IO) {
                                    val (cfgWithKey, dbKey) = configStore.getOrCreateTdlibDbKey(
                                        initialConfig.copy(apiId = creds.apiId, apiHash = creds.apiHash)
                                    )
                                    try {
                                        configStore.save(cfgWithKey)
                                        withContext(Dispatchers.Main) { onConfigUpdated(cfgWithKey) }
                                        val paths = StoragePaths(
                                            tdlibDatabaseDir = File(appFilesDir, "tdlib-db").absolutePath,
                                            tdlibFilesDir = File(appFilesDir, "tdlib-files").absolutePath,
                                            indexDbPath = "pdrive_index.db",
                                            tempDir = File(appFilesDir, "tmp").absolutePath
                                        )
                                        gateway.start(creds, paths, dbKey)
                                    } catch (e: Exception) {
                                        setLog("Connection failed: ${e.message}")
                                    } finally {
                                        dbKey.zeroize()
                                        setBusy(false)
                                    }
                                }
                            }
                        ) { Text("Continue") }

                        Text(
                            text = "Keys stay on your device only • Unofficial Telegram client",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp)
                        )
                    }

                    AuthState.WaitingPhoneNumber -> {
                        OutlinedTextField(
                            value = phoneText,
                            onValueChange = { phoneText = it },
                            label = { Text("Phone (+91...)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitPhoneNumber(phoneText) }
                                        .onFailure { setLog("Phone error: ${it.message}") }
                                    setBusy(false)
                                }
                            }
                        ) { Text("Send Code") }
                    }

                    is AuthState.WaitingCode -> {
                        OutlinedTextField(
                            value = codeText,
                            onValueChange = { codeText = it },
                            label = { Text("Login Code") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitAuthCode(codeText) }
                                        .onFailure { setLog("Code error: ${it.message}") }
                                    setBusy(false)
                                }
                            }
                        ) { Text("Verify Code") }
                    }

                    is AuthState.WaitingPassword -> {
                        OutlinedTextField(
                            value = twoFaText,
                            onValueChange = { twoFaText = it },
                            label = { Text("Telegram 2FA Password (${state.passwordHint})") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.submitTwoFactorPassword(twoFaText) }
                                        .onFailure { setLog("2FA error: ${it.message}") }
                                    setBusy(false)
                                }
                            }
                        ) { Text("Verify 2FA") }
                    }

                    AuthState.Ready -> {
                        if (activeLan != null) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("One-Tap Unlock from Computer (Same Wi-Fi)", fontWeight = FontWeight.Bold)
                                    val sas = lanSasCode
                                    if (sas != null) {
                                        Text(
                                            text = "Match code on PC: ${sas.chunked(3).joinToString(" ")}",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text("Click 'Approve' on your computer to transfer the encrypted vault key.", style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        Text(
                                            "Your computer offered encrypted Wi-Fi pairing. Confirm the 6-digit code on both screens to unlock without typing your vault password.",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Button(
                                            enabled = !lanPairingBusy,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                lanPairingBusy = true
                                                statusLog = "Contacting your computer on Wi-Fi..."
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
                                                        val chatId = initialConfig.channelChatId
                                                            ?: gateway.findPrivateStorageChannel(channelTitle.trim())?.chatId
                                                            ?: error("Could not locate paired storage channel.")
                                                        val updatedCfg = initialConfig.copy(
                                                            channelChatId = chatId,
                                                            channelTitle = channelTitle.trim(),
                                                            vaultHeaderJson = payload.vaultHeaderJson
                                                        )
                                                        configStore.save(updatedCfg)
                                                        val controller = openControllerForUnlockedKey(
                                                            header = header,
                                                            chatId = chatId,
                                                            masterKey = masterKey,
                                                            rebuild = false
                                                        )
                                                        withContext(Dispatchers.Main) {
                                                            pendingLanPairing.value = null
                                                            lanSasCode = null
                                                            onConfigUpdated(updatedCfg)
                                                            if (vaultLocker.isBiometricHardwareReady()) {
                                                                vaultLocker.enrollAndWrapKey(this@MainActivity, masterKey, {}, {})
                                                            }
                                                            onVaultReady(controller, header, chatId)
                                                        }
                                                    } catch (e: Exception) {
                                                        setLog("Wi-Fi unlock failed: ${e.message}. You can enter your Vault Password below instead.")
                                                        withContext(Dispatchers.Main) {
                                                            lanSasCode = null
                                                            pendingLanPairing.value = null
                                                        }
                                                    } finally {
                                                        withContext(Dispatchers.Main) { lanPairingBusy = false }
                                                    }
                                                }
                                            }
                                        ) { Text("Request Approval from Computer") }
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
                            // Streamlined existing/paired vault unlock — NO redundant channel/mode clutter!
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
                                OutlinedTextField(
                                    value = recoveryCodeInput,
                                    onValueChange = { recoveryCodeInput = it },
                                    label = { Text("Recovery Code") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                OutlinedTextField(
                                    value = vaultPassword,
                                    onValueChange = { vaultPassword = it },
                                    label = { Text("Vault Password") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            TextButton(
                                onClick = { vaultSetupMode = if (vaultSetupMode == 2) 1 else 2 },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(if (vaultSetupMode == 2) "Use Vault Password instead" else "Forgot password? Use Recovery Code")
                            }
                        } else {
                            // Brand-new vault setup (clean & minimal)
                            Text("Create Your Encrypted Vault", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (biometricReady) {
                                    FilterChip(
                                        selected = vaultSetupMode == 0,
                                        onClick = { vaultSetupMode = 0 },
                                        label = { Text("Fingerprint (Easy)") }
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
                                    "Opens with your fingerprint — no password to remember.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                OutlinedTextField(
                                    value = vaultPassword,
                                    onValueChange = { vaultPassword = it },
                                    label = { Text("Vault Password (12+ chars)") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        Button(
                            enabled = !busy && !checkingExistingVault && when (vaultSetupMode) {
                                0 -> biometricReady
                                1 -> if (detectedExistingVault != null || activeLan != null) vaultPassword.isNotBlank() else vaultPassword.length >= 12
                                else -> recoveryCodeInput.isNotBlank()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            onClick = {
                                busy = true
                                val selectedMode = vaultSetupMode
                                val pwChars = vaultPassword.toCharArray()
                                val recCode = recoveryCodeInput.trim()
                                val cleanTitle = channelTitle.trim()
                                scope.launch(Dispatchers.IO) {
                                    var randomPassBytes: ByteArray? = null
                                    var generatedPwChars: CharArray? = null
                                    var handedOffToBiometric = false
                                    try {
                                        val channel = activeChannel
                                            ?: initialConfig.channelChatId?.let { gateway.getPrivateStorageChannel(it) }
                                            ?: gateway.findPrivateStorageChannel(cleanTitle)
                                            ?: gateway.createPrivateStorageChannel(cleanTitle)
                                        withContext(Dispatchers.Main) { activeChannel = channel }
                                        val tmpDir = File(appFilesDir, "tmp").also { it.mkdirs() }

                                        // Throws on TDLib/network errors so we never overwrite an existing vault
                                        val existingHeader = VaultRestoreService.fetchLatestVaultHeaderOrNull(
                                            gateway, channel.chatId, tmpDir
                                        )
                                        if (existingHeader != null) {
                                            if (selectedMode == 0) {
                                                setLog("An existing encrypted vault was found in this Telegram channel. Choose 'Custom Password' or 'Recovery Code' to unlock it (never overwritten).")
                                                return@launch
                                            }
                                            val masterKey = if (selectedMode == 2) {
                                                RecoveryCode.parse(recCode).use { parsed ->
                                                    VaultKeyManager.unlockWithRecoveryCode(existingHeader, parsed)
                                                }
                                            } else {
                                                VaultKeyManager.unlockWithPassword(existingHeader, pwChars)
                                            }
                                            val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, existingHeader.vaultId)
                                            val driver = EncryptedDatabaseDriverFactory(applicationContext)
                                                .createDriver("pdrive_index.db", dbKeyHex)
                                            val index = DriveIndexRepository(DriveDatabase(driver))
                                            if (index.countNodes() == 0L) {
                                                VaultRestoreService.rebuildIndex(gateway, channel.chatId, masterKey, existingHeader.vaultId, index, tmpDir)
                                            }
                                            val updatedCfg = initialConfig.copy(
                                                apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                channelChatId = channel.chatId,
                                                channelTitle = channel.title,
                                                vaultHeaderJson = configStore.encodeVaultHeader(existingHeader)
                                            )
                                            configStore.save(updatedCfg)
                                            val engine = TransferEngine(gateway, index, masterKey, existingHeader.vaultId, channel.chatId, tmpDir)
                                            val controller = DriveSessionController(gateway, index, engine, existingHeader, masterKey, channel.chatId, tmpDir)
                                            controller.resetStuckUploadingTransfers()
                                            withContext(Dispatchers.Main) {
                                                onConfigUpdated(updatedCfg)
                                                onDriverOpened(driver)
                                                if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                                    vaultLocker.enrollAndWrapKey(this@MainActivity, masterKey, {}, {})
                                                }
                                                onVaultReady(controller, existingHeader, channel.chatId)
                                            }
                                        } else {
                                            if (selectedMode == 2) {
                                                setLog("No existing vault header found in '$cleanTitle'. Choose 'Device Key' or 'Custom Password' to create a new vault.")
                                                return@launch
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
                                            if (selectedMode == 0) {
                                                // Enroll biometric key wrap FIRST so cancelling leaves no orphan header in Telegram
                                                handedOffToBiometric = true
                                                setLog("Confirm fingerprint/biometric to secure your Device Key...")
                                                withContext(Dispatchers.Main) {
                                                    vaultLocker.enrollAndWrapKey(
                                                        activity = this@MainActivity,
                                                        masterKey = created.masterKey,
                                                        onSuccess = {
                                                            scope.launch(Dispatchers.IO) {
                                                                try {
                                                                    VaultRestoreService.publishPinnedVaultHeader(gateway, channel.chatId, created.header, tmpDir)
                                                                    val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
                                                                    val driver = EncryptedDatabaseDriverFactory(applicationContext)
                                                                        .createDriver("pdrive_index.db", dbKeyHex)
                                                                    val index = DriveIndexRepository(DriveDatabase(driver))
                                                                    val updatedCfg = initialConfig.copy(
                                                                        apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                                        apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                                        channelChatId = channel.chatId,
                                                                        channelTitle = channel.title,
                                                                        vaultHeaderJson = configStore.encodeVaultHeader(created.header)
                                                                    )
                                                                    configStore.save(updatedCfg)
                                                                    val engine = TransferEngine(gateway, index, created.masterKey, created.header.vaultId, channel.chatId, tmpDir)
                                                                    val controller = DriveSessionController(gateway, index, engine, created.header, created.masterKey, channel.chatId, tmpDir)
                                                                    withContext(Dispatchers.Main) {
                                                                        onConfigUpdated(updatedCfg)
                                                                        onDriverOpened(driver)
                                                                        onVaultCreated(controller, created.header, channel.chatId, created.recoveryCode)
                                                                    }
                                                                } catch (e: Exception) {
                                                                    created.masterKey.close()
                                                                    created.recoveryCode.close()
                                                                    setLog("Vault setup failed: ${e.message}")
                                                                } finally {
                                                                    setBusy(false)
                                                                }
                                                            }
                                                        },
                                                        onError = { err ->
                                                            created.masterKey.close()
                                                            created.recoveryCode.close()
                                                            statusLog = "Biometric enrollment required for Device Key mode: $err. Retry or pick Custom Password."
                                                            busy = false
                                                        }
                                                    )
                                                }
                                                return@launch
                                            }

                                            VaultRestoreService.publishPinnedVaultHeader(gateway, channel.chatId, created.header, tmpDir)
                                            val dbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(created.masterKey, created.header.vaultId)
                                            val driver = EncryptedDatabaseDriverFactory(applicationContext)
                                                .createDriver("pdrive_index.db", dbKeyHex)
                                            val index = DriveIndexRepository(DriveDatabase(driver))
                                            val updatedCfg = initialConfig.copy(
                                                apiId = apiIdText.trim().toIntOrNull() ?: initialConfig.apiId,
                                                apiHash = apiHashText.trim().ifBlank { initialConfig.apiHash },
                                                channelChatId = channel.chatId,
                                                channelTitle = channel.title,
                                                vaultHeaderJson = configStore.encodeVaultHeader(created.header)
                                            )
                                            configStore.save(updatedCfg)
                                            val engine = TransferEngine(gateway, index, created.masterKey, created.header.vaultId, channel.chatId, tmpDir)
                                            val controller = DriveSessionController(gateway, index, engine, created.header, created.masterKey, channel.chatId, tmpDir)
                                            withContext(Dispatchers.Main) {
                                                onConfigUpdated(updatedCfg)
                                                onDriverOpened(driver)
                                                if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                                    vaultLocker.enrollAndWrapKey(this@MainActivity, created.masterKey, {}, {})
                                                }
                                                onVaultCreated(controller, created.header, channel.chatId, created.recoveryCode)
                                            }
                                        }
                                    } catch (e: Exception) {
                                        setLog("Vault open failed: ${e.message}")
                                    } finally {
                                        pwChars.zeroize()
                                        randomPassBytes?.zeroize()
                                        generatedPwChars?.zeroize()
                                        if (!handedOffToBiometric) {
                                            setBusy(false)
                                        }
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
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching { gateway.close() }
                                    setBusy(false)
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
