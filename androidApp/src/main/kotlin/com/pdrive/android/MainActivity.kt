package com.pdrive.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.pdrive.android.security.AndroidKeystoreVaultLocker
import com.pdrive.android.security.AutoLockObserver
import com.pdrive.android.transfer.BatteryOptimizationHelper
import com.pdrive.android.transfer.TransferRuntimeRegistry
import com.pdrive.android.transfer.TransferWorker
import com.pdrive.android.ui.DriveMainScreen
import com.pdrive.android.ui.PDriveDarkColors
import com.pdrive.android.ui.PDriveLightColors
import com.pdrive.android.ui.VaultLockScreen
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
import com.pdrive.shared.storage.AndroidTdlibGateway
import com.pdrive.shared.storage.AuthState
import com.pdrive.shared.storage.StorageChannel
import com.pdrive.shared.transfer.TransferEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom

class MainActivity : FragmentActivity() {

    private val gateway = AndroidTdlibGateway()
    private lateinit var vaultLocker: AndroidKeystoreVaultLocker
    private var autoLockObserver: AutoLockObserver? = null

    private val activeController = mutableStateOf<DriveSessionController?>(null)
    private val activeHeader = mutableStateOf<VaultHeader?>(null)
    private val lockError = mutableStateOf<String?>(null)
    private val pendingSharedUris = mutableStateListOf<Uri>()

    private val pickDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            enqueueContentUris(uris)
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
        autoLockObserver = AutoLockObserver(
            onBackgrounded = { activeController.value?.onAppBackgrounded() },
            onForegrounded = { activeController.value?.onAppForegrounded() }
        ).also { it.attach() }

        handleShareIntent(intent)

        setContent {
            val controller = activeController.value
            val uiState = controller?.state?.collectAsState()?.value
            val isDark = uiState?.isDarkTheme ?: true

            MaterialTheme(colorScheme = if (isDark) PDriveDarkColors else PDriveLightColors) {
                if (controller == null) {
                    AndroidOnboardingAndVaultSetupScreen(
                        gateway = gateway,
                        appFilesDir = filesDir,
                        onVaultReady = { createdController, header ->
                            activeHeader.value = header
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
                                onInvalidated = {
                                    lockError.value = getString(R.string.biometric_invalidated)
                                },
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
                                }.also {
                                    passwordChars.zeroize()
                                }
                                withContext(Dispatchers.Main) {
                                    unlocked.onSuccess { key ->
                                        lockError.value = null
                                        controller.unlockWithKey(key)
                                        if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                            vaultLocker.enrollAndWrapKey(
                                                activity = this@MainActivity,
                                                masterKey = key,
                                                onSuccess = {},
                                                onError = {}
                                            )
                                        }
                                        flushPendingSharedUris()
                                    }.onFailure {
                                        lockError.value = "Wrong vault password"
                                    }
                                }
                            }
                        }
                    )
                } else if (uiState != null) {
                    DriveMainScreen(
                        state = uiState,
                        onSelectSection = { controller.selectSection(it) },
                        onOpenFolder = { controller.openFolder(it) },
                        onSearchChange = { controller.setSearchQuery(it) },
                        onSortChange = { controller.setSortOrder(it) },
                        onToggleGrid = { controller.toggleGridView() },
                        onToggleTheme = { controller.toggleTheme() },
                        onCreateFolder = { name ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.createFolder(name) }
                            }
                        },
                        onPickUploadFiles = {
                            pickDocumentsLauncher.launch(arrayOf("*/*"))
                        },
                        onDownloadNode = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val downloadsDir = File(filesDir, "downloads").also { it.mkdirs() }
                                val target = com.pdrive.shared.security.PathSanitizer.safeChildFile(downloadsDir, node.name)
                                runCatching { controller.downloadFile(node.id, target) }
                                    .onSuccess {
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Downloaded to ${it.name}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                            }
                        },
                        onRenameNode = { node, newName ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.renameNode(node.id, newName) }
                            }
                        },
                        onMoveNodeToRoot = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.moveNode(node.id, null) }
                            }
                        },
                        onToggleStar = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.setStarred(node.id, node.starred == 0L) }
                            }
                        },
                        onTrashNode = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.moveToTrash(node.id) }
                            }
                        },
                        onRestoreNode = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.restoreFromTrash(node.id) }
                            }
                        },
                        onDeleteForever = { node ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.permanentlyDeleteNode(node.id) }
                            }
                        },
                        onRebuildIndex = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.rebuildIndex() }
                            }
                        },
                        onSyncChannel = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { controller.syncChannel() }
                            }
                        },
                        onLockNow = { controller.lockVault() },
                        onOpenBatterySettings = { BatteryOptimizationHelper.openBatterySettings(this@MainActivity) }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        flushPendingSharedUris()
    }

    override fun onDestroy() {
        autoLockObserver?.detach()
        activeController.value?.let { TransferRuntimeRegistry.detach(it) }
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
                val stagedFile = com.pdrive.shared.security.PathSanitizer.safeChildFile(stagingDir, "${System.currentTimeMillis()}_$displayName")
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

    private fun resolveDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    @Composable
    private fun AndroidOnboardingAndVaultSetupScreen(
        gateway: AndroidTdlibGateway,
        appFilesDir: File,
        onVaultReady: (DriveSessionController, VaultHeader) -> Unit
    ) {
        val authState by gateway.authState.collectAsState()
        val scope = rememberCoroutineScope()

        var apiIdText by remember { mutableStateOf("") }
        var apiHashText by remember { mutableStateOf("") }
        var phoneText by remember { mutableStateOf("") }
        var codeText by remember { mutableStateOf("") }
        var twoFaText by remember { mutableStateOf("") }
        var channelTitle by remember { mutableStateOf("Personal Cloud Vault") }
        var vaultPassword by remember { mutableStateOf("") }
        var activeChannel by remember { mutableStateOf<StorageChannel?>(null) }
        var statusLog by remember { mutableStateOf("Sign in to Telegram and unlock or create your encrypted vault.") }
        var busy by remember { mutableStateOf(false) }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Personal Cloud Drive",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Unofficial client using the Telegram API (not affiliated with Telegram).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Status: ${authState::class.simpleName}", fontWeight = FontWeight.SemiBold)
                        Text(statusLog, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                when (val state = authState) {
                    AuthState.Disconnected, AuthState.Closed -> {
                        OutlinedTextField(
                            value = apiIdText,
                            onValueChange = { apiIdText = it },
                            label = { Text("Telegram api_id") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = apiHashText,
                            onValueChange = { apiHashText = it },
                            label = { Text("Telegram api_hash") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                val creds = TelegramApiCredentials(apiIdText.trim().toIntOrNull() ?: 0, apiHashText.trim())
                                if (!creds.isValid) {
                                    statusLog = "Invalid api_id or api_hash."
                                    return@Button
                                }
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        val keyFile = File(appFilesDir, "tdlib_local.key")
                                        val dbKey = if (keyFile.isFile && keyFile.length() == 32L) {
                                            keyFile.readBytes()
                                        } else {
                                            ByteArray(32).also {
                                                SecureRandom().nextBytes(it)
                                                keyFile.writeBytes(it)
                                            }
                                        }
                                        val paths = StoragePaths(
                                            tdlibDatabaseDir = File(appFilesDir, "tdlib-db").absolutePath,
                                            tdlibFilesDir = File(appFilesDir, "tdlib-files").absolutePath,
                                            indexDbPath = "pdrive_index.db",
                                            tempDir = File(appFilesDir, "tmp").absolutePath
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
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
                            label = { Text("Private Storage Channel") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = vaultPassword,
                            onValueChange = { vaultPassword = it },
                            label = { Text("Vault Password (12+ chars)") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = !busy && vaultPassword.length >= 12,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            onClick = {
                                busy = true
                                val pwChars = vaultPassword.toCharArray()
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        val channel = activeChannel
                                            ?: gateway.findPrivateStorageChannel(channelTitle.trim())
                                            ?: gateway.createPrivateStorageChannel(channelTitle.trim())
                                        activeChannel = channel
                                        val tmpDir = File(appFilesDir, "tmp").also { it.mkdirs() }

                                        val existingHeader = runCatching {
                                            VaultRestoreService.fetchLatestVaultHeader(gateway, channel.chatId, tmpDir)
                                        }.getOrNull()
                                        val (header, masterKey) = if (existingHeader != null) {
                                            existingHeader to VaultKeyManager.unlockWithPassword(existingHeader, pwChars)
                                        } else {
                                            val created = VaultKeyManager.createVault(pwChars)
                                            VaultRestoreService.publishPinnedVaultHeader(
                                                gateway, channel.chatId, created.header, tmpDir
                                            )
                                            created.header to created.masterKey
                                        }

                                        val indexDbKeyHex = VaultKeyManager.deriveIndexDbKeyHex(masterKey, header.vaultId)
                                        val driver = EncryptedDatabaseDriverFactory(applicationContext)
                                            .createDriver("pdrive_index.db", indexDbKeyHex)
                                        val index = DriveIndexRepository(DriveDatabase(driver))
                                        val engine = TransferEngine(
                                            gateway = gateway,
                                            index = index,
                                            masterKey = masterKey,
                                            vaultId = header.vaultId,
                                            chatId = channel.chatId,
                                            tempDir = tmpDir
                                        )
                                        if (existingHeader != null) {
                                            VaultRestoreService.rebuildIndex(
                                                gateway = gateway,
                                                chatId = channel.chatId,
                                                masterKey = masterKey,
                                                vaultId = header.vaultId,
                                                index = index,
                                                tempDir = tmpDir
                                            )
                                        }
                                        val controller = DriveSessionController(
                                            gateway = gateway,
                                            index = index,
                                            engine = engine,
                                            header = header,
                                            masterKey = masterKey,
                                            chatId = channel.chatId,
                                            tempDir = tmpDir
                                        )
                                        withContext(Dispatchers.Main) {
                                            if (vaultLocker.isBiometricHardwareReady() && !vaultLocker.hasWrappedKey()) {
                                                vaultLocker.enrollAndWrapKey(
                                                    activity = this@MainActivity,
                                                    masterKey = masterKey,
                                                    onSuccess = {},
                                                    onError = {}
                                                )
                                            }
                                            onVaultReady(controller, header)
                                        }
                                    }.onFailure {
                                        statusLog = "Vault open failed: ${it.message}"
                                    }
                                    pwChars.zeroize()
                                    busy = false
                                }
                            }
                        ) { Text("Open / Create Encrypted Vault") }
                    }

                    is AuthState.Error -> Text(state.message, color = MaterialTheme.colorScheme.error)
                    AuthState.WaitingTdlibParameters, AuthState.LoggingOut -> CircularProgressIndicator()
                }
            }
        }
    }
}
