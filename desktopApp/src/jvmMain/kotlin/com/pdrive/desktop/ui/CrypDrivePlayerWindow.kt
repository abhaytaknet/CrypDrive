package com.pdrive.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.NativeLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class CrypDrivePlayerSession(
    val streamUri: URI,
    val title: String,
    val isAudioOnly: Boolean,
    val sessionId: Long = System.currentTimeMillis()
)

private data class TrackOption(val id: Int, val label: String)

private val PlayerDarkScheme = darkColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    background = Color(0xFF060911),
    surface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFF1E293B),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF334155),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8)
)

/**
 * Pure Jetpack Compose Desktop video/audio player powered by libVLC direct-to-Skia rendering
 * (`CallbackVideoSurface` -> `RV32` BGRA -> `org.jetbrains.skia.Bitmap`, following the proven
 * `rjuszczyk/ComposeVideoPlayer` pattern, with a clean `uosc`-inspired CrypDrive Blue UI).
 *
 * Eliminates every Swing Look-and-Feel bug (white buttons, invisible labels, heavyweight AWT
 * Canvas z-order/black-screen issues) while keeping dual-audio, subtitles, speed, aspect ratio,
 * loop, fullscreen auto-hide, and full keyboard control.
 */
object CrypDrivePlayerWindow {

    private val cleanupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "crypdrive-player-cleanup").apply { isDaemon = true }
    }

    data class LibVlcLocation(val libDir: File, val pluginDir: File, val libraryName: String)

    fun findLibVlcLocation(): LibVlcLocation? {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val appDir = runCatching {
            File(CrypDrivePlayerWindow::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull()

        if (os.contains("win")) {
            val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
            val candidates = listOfNotNull(
                appDir?.let { File(it, "libvlc") },
                appDir,
                localAppData.takeIf { it.isNotBlank() }?.let { File(it, "CrypDriveData\\libvlc") },
                File("C:\\Program Files\\VideoLAN\\VLC"),
                File("C:\\Program Files (x86)\\VideoLAN\\VLC"),
                localAppData.takeIf { it.isNotBlank() }?.let { File(it, "Programs\\VideoLAN\\VLC") }
            )
            return candidates.firstOrNull { dir ->
                File(dir, "libvlc.dll").isFile && File(dir, "libvlccore.dll").isFile && File(dir, "plugins").isDirectory
            }?.let { LibVlcLocation(it, File(it, "plugins"), "libvlc") }
        }

        // Linux (Ubuntu / Kali / Debian / Mint)
        val home = System.getProperty("user.home").orEmpty()
        val libCandidates = listOfNotNull(
            appDir?.let { File(it, "libvlc") },
            home.takeIf { it.isNotBlank() }?.let { File(it, ".local/share/crypdrive/libvlc") },
            File("/usr/lib/x86_64-linux-gnu"),
            File("/usr/lib/aarch64-linux-gnu"),
            File("/usr/lib64"),
            File("/usr/lib")
        )
        for (dir in libCandidates) {
            val hasSo = File(dir, "libvlc.so").isFile || File(dir, "libvlc.so.5").isFile
            if (!hasSo) continue
            val pluginDir = listOf(
                File(dir, "vlc/plugins"),
                File(dir, "plugins"),
                File("/usr/lib/x86_64-linux-gnu/vlc/plugins"),
                File("/usr/lib/aarch64-linux-gnu/vlc/plugins"),
                File("/usr/lib/vlc/plugins")
            ).firstOrNull { it.isDirectory } ?: continue
            return LibVlcLocation(dir, pluginDir, "vlc")
        }
        return null
    }

    fun isLibVlcAvailable(): Boolean = findLibVlcLocation() != null

    internal fun releaseAsync(player: EmbeddedMediaPlayer?, factory: MediaPlayerFactory?) {
        if (player == null && factory == null) return
        cleanupExecutor.execute {
            runCatching { player?.controls()?.stop() }
            runCatching { player?.release() }
            runCatching { factory?.release() }
        }
    }
}

@Composable
fun CrypDriveComposePlayerWindow(
    session: CrypDrivePlayerSession,
    onClose: () -> Unit
) {
    val windowState = rememberWindowState(
        size = if (session.isAudioOnly) DpSize(780.dp, 460.dp) else DpSize(1200.dp, 720.dp)
    )
    var isFullscreen by remember(session.sessionId) { mutableStateOf(false) }

    Window(
        state = windowState,
        onCloseRequest = onClose,
        title = "${session.title} — CrypDrive Player",
        icon = DesktopBrandAssets.windowIconPainter
    ) {
        LaunchedEffect(isFullscreen) {
            windowState.placement = if (isFullscreen) WindowPlacement.Fullscreen else WindowPlacement.Floating
        }

        MaterialTheme(colorScheme = PlayerDarkScheme) {
            CrypDrivePlayerContent(
                session = session,
                hostWindow = window,
                isFullscreen = isFullscreen,
                onToggleFullscreen = { isFullscreen = !isFullscreen },
                onExitFullscreen = { isFullscreen = false },
                onClose = onClose
            )
        }
    }
}

@Composable
private fun CrypDrivePlayerContent(
    session: CrypDrivePlayerSession,
    hostWindow: java.awt.Frame,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onExitFullscreen: () -> Unit,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()

    var currentFrame by remember(session.sessionId) { mutableStateOf<ImageBitmap?>(null) }
    var isPlaying by remember(session.sessionId) { mutableStateOf(false) }
    var hasStartedPlayback by remember(session.sessionId) { mutableStateOf(false) }
    var errorMessage by remember(session.sessionId) { mutableStateOf<String?>(null) }
    var currentTimeMs by remember(session.sessionId) { mutableLongStateOf(0L) }
    var totalTimeMs by remember(session.sessionId) { mutableLongStateOf(0L) }
    var isSeeking by remember(session.sessionId) { mutableStateOf(false) }
    var seekFraction by remember(session.sessionId) { mutableFloatStateOf(0f) }
    var volume by remember(session.sessionId) { mutableIntStateOf(85) }
    var isMuted by remember(session.sessionId) { mutableStateOf(false) }
    var playbackRate by remember(session.sessionId) { mutableFloatStateOf(1.0f) }
    var isLooping by remember(session.sessionId) { mutableStateOf(false) }
    var aspectMode by remember(session.sessionId) { mutableStateOf("Fit") } // Fit, Fill, 16:9, 4:3
    var audioTracks by remember(session.sessionId) { mutableStateOf<List<TrackOption>>(emptyList()) }
    var activeAudioTrackId by remember(session.sessionId) { mutableIntStateOf(-1) }
    var subTracks by remember(session.sessionId) { mutableStateOf<List<TrackOption>>(emptyList()) }
    var activeSubTrackId by remember(session.sessionId) { mutableIntStateOf(-1) }

    var showAudioMenu by remember(session.sessionId) { mutableStateOf(false) }
    var showSubMenu by remember(session.sessionId) { mutableStateOf(false) }
    var showSpeedMenu by remember(session.sessionId) { mutableStateOf(false) }
    var showAspectMenu by remember(session.sessionId) { mutableStateOf(false) }

    var controlsVisible by remember(session.sessionId) { mutableStateOf(true) }
    var lastActivityMs by remember(session.sessionId) { mutableLongStateOf(System.currentTimeMillis()) }

    var playerRef by remember(session.sessionId) { mutableStateOf<EmbeddedMediaPlayer?>(null) }
    var factoryRef by remember(session.sessionId) { mutableStateOf<MediaPlayerFactory?>(null) }

    fun markActivity() {
        controlsVisible = true
        lastActivityMs = System.currentTimeMillis()
    }

    fun refreshTrackLists(player: EmbeddedMediaPlayer?) {
        if (player == null) return
        val aList = runCatching { player.audio().trackDescriptions() }.getOrNull().orEmpty()
            .mapIndexed { idx, d ->
                val raw = d.description().orEmpty().trim()
                val label = if (raw.isBlank()) "Track ${idx + 1}" else raw
                TrackOption(d.id(), label)
            }
        val sList = runCatching { player.subpictures().trackDescriptions() }.getOrNull().orEmpty()
            .mapIndexed { idx, d ->
                val raw = d.description().orEmpty().trim()
                val label = if (raw.isBlank()) "Subtitle ${idx + 1}" else raw
                TrackOption(d.id(), label)
            }
        if (aList.isNotEmpty()) {
            audioTracks = aList
            activeAudioTrackId = runCatching { player.audio().track() }.getOrDefault(-1)
        }
        if (sList.isNotEmpty()) {
            subTracks = sList
            activeSubTrackId = runCatching { player.subpictures().track() }.getOrDefault(-1)
        }
    }

    // Initialize libVLC + RV32 direct-to-Skia CallbackVideoSurface
    DisposableEffect(session.sessionId) {
        val libLoc = CrypDrivePlayerWindow.findLibVlcLocation()
        if (libLoc == null) {
            val isWin = System.getProperty("os.name").orEmpty().lowercase().contains("win")
            errorMessage = if (isWin) {
                "Playback engine (libVLC) was not found on this PC."
            } else {
                "Playback engine (libvlc5) not found. Run: sudo apt install vlc"
            }
            return@DisposableEffect onDispose { }
        }

        val frameLock = Any()
        var frameW = 0
        var frameH = 0
        var byteBuffers = arrayOf(ByteArray(0), ByteArray(0))
        var skiaBitmaps = arrayOf(Bitmap(), Bitmap())
        var writeIdx = 0
        val publishPending = AtomicBoolean(false)
        val latestBitmap = AtomicReference<ImageBitmap?>(null)
        val disposed = AtomicBoolean(false)

        var localFactory: MediaPlayerFactory? = null
        var localPlayer: EmbeddedMediaPlayer? = null

        runCatching {
            NativeLibrary.addSearchPath(libLoc.libraryName, libLoc.libDir.absolutePath)
            System.setProperty("jna.library.path", libLoc.libDir.absolutePath)
            val pluginDir = libLoc.pluginDir.absolutePath

            val factory = MediaPlayerFactory(
                "--no-video-title-show",
                "--no-osd",
                "--quiet",
                "--network-caching=1500",
                "--file-caching=1000",
                "--plugin-path=$pluginDir"
            )
            localFactory = factory
            val player = factory.mediaPlayers().newEmbeddedMediaPlayer()
            localPlayer = player

            if (!session.isAudioOnly) {
                val formatCallback = object : BufferFormatCallbackAdapter() {
                    override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                        val w = sourceWidth.coerceAtLeast(1)
                        val h = sourceHeight.coerceAtLeast(1)
                        synchronized(frameLock) {
                            frameW = w
                            frameH = h
                            val byteSize = w * h * 4
                            byteBuffers = arrayOf(ByteArray(byteSize), ByteArray(byteSize))
                            skiaBitmaps = arrayOf(Bitmap(), Bitmap())
                            writeIdx = 0
                        }
                        return RV32BufferFormat(w, h)
                    }
                }

                val renderCallback = RenderCallback { _, nativeBuffers, bufferFormat ->
                    if (disposed.get()) return@RenderCallback
                    val src: ByteBuffer = nativeBuffers.firstOrNull() ?: return@RenderCallback
                    val w = bufferFormat.width
                    val h = bufferFormat.height
                    val pitch = bufferFormat.pitches.firstOrNull() ?: (w * 4)
                    val rowBytes = w * 4
                    val totalBytes = rowBytes * h

                    val rendered: ImageBitmap = synchronized(frameLock) {
                        if (frameW != w || frameH != h || byteBuffers[0].size != totalBytes) {
                            return@RenderCallback
                        }
                        val dst = byteBuffers[writeIdx]
                        val dup = src.duplicate()
                        dup.rewind()
                        if (pitch == rowBytes) {
                            dup.get(dst, 0, totalBytes)
                        } else {
                            for (row in 0 until h) {
                                dup.position(row * pitch)
                                dup.get(dst, row * rowBytes, rowBytes)
                            }
                        }
                        val bmp = skiaBitmaps[writeIdx]
                        // OPAQUE is critical: libVLC RV32 leaves the padding alpha byte as 0x00!
                        val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                        bmp.installPixels(info, dst, rowBytes)
                        writeIdx = 1 - writeIdx
                        bmp.asComposeImageBitmap()
                    }
                    latestBitmap.set(rendered)
                    if (publishPending.compareAndSet(false, true)) {
                        javax.swing.SwingUtilities.invokeLater {
                            publishPending.set(false)
                            if (!disposed.get()) {
                                currentFrame = latestBitmap.get()
                                hasStartedPlayback = true
                            }
                        }
                    }
                }

                val callbackSurface = factory.videoSurfaces().newVideoSurface(
                    formatCallback,
                    renderCallback,
                    true
                )
                player.videoSurface().set(callbackSurface)
            }

            player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun playing(mediaPlayer: MediaPlayer) {
                    javax.swing.SwingUtilities.invokeLater {
                        if (!disposed.get()) {
                            isPlaying = true
                            hasStartedPlayback = true
                            runCatching { player.audio().setVolume(volume) }
                            refreshTrackLists(player)
                        }
                    }
                }
                override fun paused(mediaPlayer: MediaPlayer) {
                    javax.swing.SwingUtilities.invokeLater { if (!disposed.get()) isPlaying = false }
                }
                override fun stopped(mediaPlayer: MediaPlayer) {
                    javax.swing.SwingUtilities.invokeLater { if (!disposed.get()) isPlaying = false }
                }
                override fun finished(mediaPlayer: MediaPlayer) {
                    javax.swing.SwingUtilities.invokeLater {
                        if (!disposed.get()) {
                            if (isLooping) {
                                player.media().play(session.streamUri.toString())
                            } else {
                                isPlaying = false
                            }
                        }
                    }
                }
                override fun error(mediaPlayer: MediaPlayer) {
                    javax.swing.SwingUtilities.invokeLater {
                        if (!disposed.get()) errorMessage = "Unable to play this media stream."
                    }
                }
            })

            factoryRef = factory
            playerRef = player
            player.media().play(session.streamUri.toString())
        }.onFailure { err ->
            errorMessage = "Playback failed to start: ${err.message}"
        }

        onDispose {
            disposed.set(true)
            CrypDrivePlayerWindow.releaseAsync(localPlayer, localFactory)
            playerRef = null
            factoryRef = null
        }
    }

    // Periodic progress & track polling (never blocks EDT)
    LaunchedEffect(playerRef, session.sessionId) {
        val player = playerRef ?: return@LaunchedEffect
        while (true) {
            delay(350L)
            val len = runCatching { player.status().length() }.getOrDefault(0L)
            val cur = runCatching { player.status().time() }.getOrDefault(0L)
            totalTimeMs = len
            currentTimeMs = cur
            if (!isSeeking && len > 0L) {
                seekFraction = (cur.toFloat() / len.toFloat()).coerceIn(0f, 1f)
            }
            if (audioTracks.isEmpty() && cur > 400L) {
                refreshTrackLists(player)
            }
        }
    }

    // Auto-hide controls in fullscreen after 3s idle
    LaunchedEffect(isFullscreen, isPlaying, lastActivityMs, showAudioMenu, showSubMenu, showSpeedMenu, showAspectMenu) {
        val menuOpen = showAudioMenu || showSubMenu || showSpeedMenu || showAspectMenu
        if (!isFullscreen || session.isAudioOnly || !isPlaying || isSeeking || menuOpen) {
            controlsVisible = true
            return@LaunchedEffect
        }
        delay(3_000L)
        if (System.currentTimeMillis() - lastActivityMs >= 2_900L) {
            controlsVisible = false
        }
    }

    val lastClickMs = remember { mutableLongStateOf(0L) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF060911))
            .pointerInput(session.sessionId) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.type == PointerEventType.Move || ev.type == PointerEventType.Press) {
                            markActivity()
                        }
                    }
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    markActivity()
                    val p = playerRef
                    when (ev.key) {
                        Key.Spacebar -> { p?.controls()?.pause(); true }
                        Key.DirectionLeft -> { p?.controls()?.skipTime(if (ev.isShiftPressed) -60_000L else -10_000L); true }
                        Key.DirectionRight -> { p?.controls()?.skipTime(if (ev.isShiftPressed) 60_000L else 10_000L); true }
                        Key.DirectionUp -> {
                            val v = (volume + 5).coerceAtMost(100)
                            volume = v; isMuted = false
                            p?.audio()?.setMute(false); p?.audio()?.setVolume(v); true
                        }
                        Key.DirectionDown -> {
                            val v = (volume - 5).coerceAtLeast(0)
                            volume = v
                            p?.audio()?.setVolume(v); true
                        }
                        Key.M -> {
                            val m = !isMuted
                            isMuted = m; p?.audio()?.setMute(m); true
                        }
                        Key.F -> { if (!session.isAudioOnly) onToggleFullscreen(); true }
                        Key.Escape -> { if (isFullscreen) { onExitFullscreen(); true } else false }
                        else -> false
                    }
                } else false
            }
    ) {
        // Video surface / Audio backdrop
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    val now = System.currentTimeMillis()
                    if (now - lastClickMs.longValue < 320L && !session.isAudioOnly) {
                        onToggleFullscreen()
                        lastClickMs.longValue = 0L
                    } else {
                        lastClickMs.longValue = now
                        markActivity()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val frame = currentFrame
            when {
                errorMessage != null -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(errorMessage!!, color = Color(0xFFF87171), style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = onClose) { Text("Close Player") }
                }
                session.isAudioOnly -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(32.dp)
                ) {
                    DesktopBrandAssets.windowIconBitmap?.let { logo ->
                        Image(bitmap = logo, contentDescription = "CrypDrive", modifier = Modifier.size(96.dp))
                    }
                    Text(session.title, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("CrypDrive Encrypted Audio Stream", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)
                }
                frame != null -> {
                    val mod = when (aspectMode) {
                        "16:9" -> Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        "4:3" -> Modifier.fillMaxHeight().aspectRatio(4f / 3f)
                        else -> Modifier.fillMaxSize()
                    }
                    val scale = if (aspectMode == "Fill") ContentScale.Crop else ContentScale.Fit
                    Image(
                        bitmap = frame,
                        contentDescription = session.title,
                        contentScale = scale,
                        modifier = mod
                    )
                }
                else -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DesktopBrandAssets.windowIconBitmap?.let { logo ->
                        Image(bitmap = logo, contentDescription = "CrypDrive", modifier = Modifier.size(64.dp))
                    }
                    CircularProgressIndicator(color = Color(0xFF3B82F6))
                    Text("Buffering encrypted stream…", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)
                }
            }

            // Center Paused indicator
            if (!session.isAudioOnly && hasStartedPlayback && !isPlaying && errorMessage == null) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF2563EB).copy(alpha = 0.88f),
                    modifier = Modifier
                        .size(74.dp)
                        .clickable { playerRef?.controls()?.pause(); markActivity() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("▶", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }

        // Top translucent bar in fullscreen (shows CrypDrive logo + title + close)
        if (controlsVisible && (isFullscreen || !session.isAudioOnly)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xB8060911))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DesktopBrandAssets.windowIconBitmap?.let { logo ->
                    Image(bitmap = logo, contentDescription = "CrypDrive", modifier = Modifier.size(22.dp))
                }
                Text(
                    session.title,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isFullscreen) {
                    OutlinedButton(
                        onClick = onExitFullscreen,
                        border = BorderStroke(1.dp, Color(0xFF334155)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp)
                    ) { Text("Exit Fullscreen", color = Color.White, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }

        // Bottom CrypDrive Blue Material 3 control dock
        if (controlsVisible) {
            Surface(
                color = Color(0xEB0F172A),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Seek bar row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            formatPlayerDuration(if (isSeeking && totalTimeMs > 0L) (totalTimeMs * seekFraction).toLong() else currentTimeMs),
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.width(62.dp)
                        )
                        Slider(
                            value = seekFraction,
                            onValueChange = { f -> isSeeking = true; seekFraction = f },
                            onValueChangeFinished = {
                                playerRef?.controls()?.setPosition(seekFraction)
                                isSeeking = false
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF60A5FA),
                                activeTrackColor = Color(0xFF2563EB),
                                inactiveTrackColor = Color(0xFF334155)
                            ),
                            modifier = Modifier.weight(1f).height(26.dp)
                        )
                        Text(
                            formatPlayerDuration(totalTimeMs),
                            color = Color(0xFF94A3B8),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.width(62.dp)
                        )
                    }

                    // Controls row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Left playback & volume controls
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = { playerRef?.controls()?.pause(); markActivity() },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.height(36.dp)
                            ) {
                                Text(if (isPlaying) "Pause" else "Play", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                            }
                            PlayerPillButton("−10s") { playerRef?.controls()?.skipTime(-10_000L) }
                            PlayerPillButton("+10s") { playerRef?.controls()?.skipTime(10_000L) }
                            Spacer(Modifier.width(4.dp))
                            PlayerPillButton(if (isMuted || volume == 0) "Muted" else "Sound", highlighted = isMuted) {
                                val next = !isMuted
                                isMuted = next
                                playerRef?.audio()?.setMute(next)
                            }
                            Slider(
                                value = if (isMuted) 0f else volume / 100f,
                                onValueChange = { frac ->
                                    val v = (frac * 100f).toInt().coerceIn(0, 100)
                                    volume = v
                                    if (v > 0 && isMuted) {
                                        isMuted = false
                                        playerRef?.audio()?.setMute(false)
                                    }
                                    playerRef?.audio()?.setVolume(v)
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color(0xFF3B82F6),
                                    inactiveTrackColor = Color(0xFF334155)
                                ),
                                modifier = Modifier.width(100.dp).height(24.dp)
                            )
                            Text(
                                "${if (isMuted) 0 else volume}%",
                                color = Color(0xFF94A3B8),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.width(34.dp)
                            )
                        }

                        // Right clearly labeled track & view menus
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!session.isAudioOnly) {
                                Box {
                                    PlayerPillButton("Audio ▾", highlighted = audioTracks.size > 1) {
                                        refreshTrackLists(playerRef)
                                        showAudioMenu = true
                                    }
                                    DropdownMenu(expanded = showAudioMenu, onDismissRequest = { showAudioMenu = false }) {
                                        if (audioTracks.isEmpty()) {
                                            DropdownMenuItem(text = { Text("No alternate audio tracks yet") }, onClick = { showAudioMenu = false })
                                        } else {
                                            audioTracks.forEach { t ->
                                                val active = t.id == activeAudioTrackId
                                                DropdownMenuItem(
                                                    text = { Text((if (active) "✓  " else "     ") + t.label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) },
                                                    onClick = {
                                                        showAudioMenu = false
                                                        activeAudioTrackId = t.id
                                                        playerRef?.audio()?.setTrack(t.id)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                Box {
                                    PlayerPillButton("Subtitles ▾") {
                                        refreshTrackLists(playerRef)
                                        showSubMenu = true
                                    }
                                    DropdownMenu(expanded = showSubMenu, onDismissRequest = { showSubMenu = false }) {
                                        subTracks.forEach { t ->
                                            val active = t.id == activeSubTrackId
                                            DropdownMenuItem(
                                                text = { Text((if (active) "✓  " else "     ") + t.label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) },
                                                onClick = {
                                                    showSubMenu = false
                                                    activeSubTrackId = t.id
                                                    playerRef?.subpictures()?.setTrack(t.id)
                                                }
                                            )
                                        }
                                        if (subTracks.isNotEmpty()) HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("+ Load external .srt / .ass file…") },
                                            onClick = {
                                                showSubMenu = false
                                                scope.launch(Dispatchers.IO) {
                                                    val chosen = DesktopDragAndDrop.pickFilesForUpload(hostWindow).firstOrNull()
                                                    if (chosen != null) {
                                                        runCatching { playerRef?.subpictures()?.setSubTitleFile(chosen) }
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }

                                Box {
                                    PlayerPillButton("$aspectMode ▾") { showAspectMenu = true }
                                    DropdownMenu(expanded = showAspectMenu, onDismissRequest = { showAspectMenu = false }) {
                                        listOf("Fit", "Fill", "16:9", "4:3").forEach { mode ->
                                            DropdownMenuItem(
                                                text = { Text((if (aspectMode == mode) "✓  " else "     ") + mode) },
                                                onClick = { showAspectMenu = false; aspectMode = mode }
                                            )
                                        }
                                    }
                                }
                            }

                            Box {
                                val rateLabel = if (playbackRate == 1.0f) "1×" else "${playbackRate}×"
                                PlayerPillButton("$rateLabel ▾") { showSpeedMenu = true }
                                DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { r ->
                                        val lbl = if (r == 1.0f) "1× (Normal)" else "${r}×"
                                        DropdownMenuItem(
                                            text = { Text((if (playbackRate == r) "✓  " else "     ") + lbl) },
                                            onClick = {
                                                showSpeedMenu = false
                                                playbackRate = r
                                                playerRef?.controls()?.setRate(r)
                                            }
                                        )
                                    }
                                }
                            }

                            PlayerPillButton("Loop", highlighted = isLooping) { isLooping = !isLooping }

                            if (!session.isAudioOnly) {
                                PlayerPillButton(if (isFullscreen) "Exit" else "Fullscreen") { onToggleFullscreen() }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerPillButton(
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (highlighted) Color(0xFF2563EB) else Color(0xFF1E293B),
        border = BorderStroke(1.dp, if (highlighted) Color(0xFF60A5FA) else Color(0xFF334155)),
        modifier = Modifier.height(34.dp).clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 11.dp)) {
            Text(
                label,
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1
            )
        }
    }
}

private fun formatPlayerDuration(millis: Long): String {
    val totalSec = (millis / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0L) "%d:%02d:%02d".format(hrs, mins, secs) else "%02d:%02d".format(mins, secs)
}
