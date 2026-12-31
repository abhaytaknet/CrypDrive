package com.pdrive.android.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.pdrive.android.R
import com.pdrive.android.media.EncryptedMediaDataSource
import com.pdrive.shared.index.db.Nodes
import com.pdrive.shared.session.DriveSessionController
import kotlinx.coroutines.delay

private data class PlayerTrackOption(
    val id: String,
    val label: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val selected: Boolean
)

private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp", "ts", "flv")
private val AUDIO_EXTS = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma")

fun isAndroidStreamableMedia(node: Nodes): Boolean {
    if (node.type != "file") return false
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return mime.startsWith("video/") || mime.startsWith("audio/") || ext in VIDEO_EXTS || ext in AUDIO_EXTS
}

fun isAndroidAudioOnly(node: Nodes): Boolean {
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return mime.startsWith("audio/") || ext in AUDIO_EXTS
}

/**
 * Full-screen dark cinema CrypDrive Player for Android powered by Jetpack Media3 / ExoPlayer.
 * Streams encrypted PDRV v1 media on the fly with zero plaintext disk writes.
 *
 * Features: Play/Pause, -10s / +10s seek, live SeekBar, Audio Track switcher (dual-audio MKVs),
 * Subtitle track switcher + external .srt/.ass/.vtt picker, Playback Speed (0.5x–2.0x),
 * Aspect/Resize Mode (Fit / Fill / Zoom), Loop toggle, and Landscape Fullscreen toggle.
 */
@OptIn(UnstableApi::class)
@Composable
fun CrypDriveAndroidPlayerDialog(
    controller: DriveSessionController,
    node: Nodes,
    onDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isAudioOnly = remember(node.id) { isAndroidAudioOnly(node) }
    val streamSource = remember(controller) { controller.createMediaStreamSource() }
    val bufferingStatus by (streamSource?.bufferingStatus?.collectAsState() ?: remember { mutableStateOf<String?>(null) })

    val resolvedMimeType = remember(node.id, node.mime, node.name) {
        val ext = node.name.substringAfterLast('.', "").lowercase()
        when (ext) {
            "mkv" -> MimeTypes.VIDEO_MATROSKA
            "mp4", "m4v" -> MimeTypes.VIDEO_MP4
            "webm" -> MimeTypes.VIDEO_WEBM
            "mp3" -> MimeTypes.AUDIO_MPEG
            "m4a", "aac" -> MimeTypes.AUDIO_MP4
            "flac" -> MimeTypes.AUDIO_FLAC
            "ogg", "opus" -> MimeTypes.AUDIO_OGG
            "wav" -> MimeTypes.AUDIO_WAV
            else -> node.mime?.takeIf { it.isNotBlank() }
        }
    }

    val player = remember(streamSource, node.id) {
        streamSource?.let { src ->
            ExoPlayer.Builder(context).build().apply {
                val factory = EncryptedMediaDataSource.Factory(src)
                val mediaItem = MediaItem.Builder()
                    .setUri(Uri.parse("pdrive://media/${node.id}"))
                    .apply { if (resolvedMimeType != null) setMimeType(resolvedMimeType) }
                    .build()
                val mediaSource = ProgressiveMediaSource.Factory(factory).createMediaSource(mediaItem)
                setMediaSource(mediaSource)
                prepare()
                playWhenReady = true
            }
        }
    }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var userSeeking by remember { mutableStateOf(false) }
    var seekDraftMs by remember { mutableLongStateOf(0L) }
    var playbackError by remember { mutableStateOf<String?>(null) }

    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteractionNonce by remember { mutableIntStateOf(0) }
    var isLandscape by remember { mutableStateOf(false) }
    var loopEnabled by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }

    var audioTracks by remember { mutableStateOf<List<PlayerTrackOption>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<PlayerTrackOption>>(emptyList()) }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showSubtitleMenu by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var externalSubUri by remember { mutableStateOf<Uri?>(null) }

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && player != null && streamSource != null) {
            externalSubUri = uri
            val curPos = player.currentPosition
            val wasPlaying = player.playWhenReady
            val factory = EncryptedMediaDataSource.Factory(streamSource)
            val baseMedia = ProgressiveMediaSource.Factory(factory)
                .createMediaSource(MediaItem.fromUri(Uri.parse("pdrive://media/${node.id}")))
            val mimeType = when (uri.toString().substringAfterLast('.', "").lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val subConfig = MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(mimeType)
                .setLanguage("und")
                .setLabel("External subtitle")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            val subSource = SingleSampleMediaSource.Factory(DefaultDataSource.Factory(context))
                .createMediaSource(subConfig, C.TIME_UNSET)
            player.setMediaSource(MergingMediaSource(baseMedia, subSource))
            player.seekTo(curPos)
            player.prepare()
            player.playWhenReady = wasPlaying
            controlsVisible = true
            lastInteractionNonce++
        }
    }

    fun refreshTracks(tracks: Tracks) {
        val aud = mutableListOf<PlayerTrackOption>()
        val sub = mutableListOf<PlayerTrackOption>()
        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = group.getTrackFormat(i)
                        val parts = listOfNotNull(
                            fmt.label?.takeIf { it.isNotBlank() },
                            fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase(),
                            if (fmt.channelCount > 0) "${fmt.channelCount}ch" else null
                        )
                        val label = if (parts.isNotEmpty()) parts.joinToString(" • ") else "Audio Track ${aud.size + 1}"
                        aud.add(PlayerTrackOption("a_${gIdx}_$i", label, group, i, group.isTrackSelected(i)))
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = group.getTrackFormat(i)
                        val parts = listOfNotNull(
                            fmt.label?.takeIf { it.isNotBlank() },
                            fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase()
                        )
                        val label = if (parts.isNotEmpty()) parts.joinToString(" • ") else "Subtitle ${sub.size + 1}"
                        sub.add(PlayerTrackOption("s_${gIdx}_$i", label, group, i, group.isTrackSelected(i)))
                    }
                }
            }
        }
        audioTracks = aud
        subtitleTracks = sub
    }

    DisposableEffect(player) {
        val prevOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = player?.duration?.coerceAtLeast(0L) ?: 0L
                    playbackError = null
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                playbackError = error.localizedMessage ?: "Playback failed (${error.errorCodeName})"
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
            player?.release()
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (activity != null && isLandscape) {
                activity.requestedOrientation = prevOrientation
            }
        }
    }

    // Keep position & duration synced smoothly
    LaunchedEffect(player) {
        while (player != null) {
            if (!userSeeking) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                val d = player.duration
                if (d > 0L) durationMs = d
            }
            delay(350L)
        }
    }

    // Auto-hide controls after 3.5s while playing video
    LaunchedEffect(controlsVisible, isPlaying, lastInteractionNonce, isAudioOnly) {
        if (!isAudioOnly && controlsVisible && isPlaying && !showAudioMenu && !showSubtitleMenu && !showSpeedMenu) {
            delay(3_500L)
            controlsVisible = false
        }
    }

    val accentBlue = Color(0xFF2563EB)
    val darkBg = Color(0xFF060911)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(darkBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    controlsVisible = !controlsVisible
                    lastInteractionNonce++
                }
        ) {
            if (player == null) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Vault is locked.", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Button(onClick = onDismiss) { Text("Close") }
                }
            } else {
                // Video surface (hidden under sleek backdrop for audio-only files)
                if (!isAudioOnly) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                this.player = player
                                useController = false
                                this.resizeMode = resizeMode
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                        },
                        update = { view ->
                            view.resizeMode = resizeMode
                        }
                    )
                } else {
                    // Sleek CrypDrive Audio Player backdrop
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xFF0B1530), Color(0xFF060911), Color(0xFF0A1228))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.padding(32.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(28.dp))
                                    .background(accentBlue.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.crypdrive_logo),
                                    contentDescription = "CrypDrive",
                                    modifier = Modifier.size(72.dp)
                                )
                            }
                            Text(
                                text = node.name,
                                color = Color.White,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Encrypted Audio • CrypDrive Player",
                                color = Color(0xFF93C5FD),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                // Buffering spinner + live Telegram chunk download progress
                if (isBuffering && playbackError == null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = accentBlue,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = bufferingStatus ?: "Loading encrypted stream…",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                // Playback error banner
                val err = playbackError
                if (err != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2937).copy(alpha = 0.95f)),
                        modifier = Modifier.align(Alignment.Center).padding(24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Could not play media", color = Color(0xFFFCA5A5), fontWeight = FontWeight.Bold)
                            Text(
                                text = err + "\nNote: 10-bit HEVC or AC3/DTS MKVs may need an external player (like VLC) after downloading.",
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onDownload) {
                                    Text("Download to Downloads/CrypDrive", color = Color.White)
                                }
                                Button(
                                    onClick = onDismiss,
                                    colors = ButtonDefaults.buttonColors(containerColor = accentBlue)
                                ) { Text("Close") }
                            }
                        }
                    }
                }

                // Top Header Bar
                AnimatedVisibility(
                    visible = controlsVisible || isAudioOnly || playbackError != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)
                                )
                            )
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = "Close player", tint = Color.White)
                        }
                        Image(
                            painter = painterResource(R.drawable.crypdrive_logo),
                            contentDescription = "CrypDrive",
                            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp))
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = node.name,
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "CrypDrive Player",
                                color = Color(0xFF93C5FD),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        IconButton(onClick = onDownload) {
                            Icon(Icons.Filled.Download, contentDescription = "Download", tint = Color.White)
                        }
                    }
                }

                // Center Transport Controls
                AnimatedVisibility(
                    visible = (controlsVisible || isAudioOnly) && playbackError == null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(28.dp)
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                                lastInteractionNonce++
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = Color.Black.copy(alpha = 0.55f),
                                contentColor = Color.White
                            ),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(Icons.Filled.Replay10, contentDescription = "Back 10s", modifier = Modifier.size(28.dp))
                        }

                        IconButton(
                            onClick = {
                                if (player.isPlaying) player.pause() else player.play()
                                lastInteractionNonce++
                            },
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(accentBlue)
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(38.dp)
                            )
                        }

                        FilledTonalIconButton(
                            onClick = {
                                val target = player.currentPosition + 10_000L
                                val cap = if (durationMs > 0L) durationMs else target
                                player.seekTo(target.coerceAtMost(cap))
                                lastInteractionNonce++
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = Color.Black.copy(alpha = 0.55f),
                                contentColor = Color.White
                            ),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s", modifier = Modifier.size(28.dp))
                        }
                    }
                }

                // Bottom Seek Bar & Track Controls
                AnimatedVisibility(
                    visible = controlsVisible || isAudioOnly,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))
                                )
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sliderPos = if (userSeeking) seekDraftMs else positionMs
                        val maxDur = durationMs.coerceAtLeast(1L)
                        Slider(
                            value = (sliderPos.toFloat() / maxDur.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { frac ->
                                userSeeking = true
                                seekDraftMs = (frac * maxDur).toLong()
                                lastInteractionNonce++
                            },
                            onValueChangeFinished = {
                                player.seekTo(seekDraftMs)
                                positionMs = seekDraftMs
                                userSeeking = false
                                lastInteractionNonce++
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = accentBlue,
                                activeTrackColor = accentBlue,
                                inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                            )
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatPlayerTime(sliderPos),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                            Text(
                                text = if (durationMs > 0L) formatPlayerTime(durationMs) else "--:--",
                                color = Color.White.copy(alpha = 0.78f),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }

                        // Action chips row: Audio, Subtitles, Speed, Resize, Loop, Rotate
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Audio track selector
                            Box {
                                PlayerControlChip(
                                    icon = Icons.Filled.Audiotrack,
                                    label = if (audioTracks.size > 1) "Audio (${audioTracks.size})" else "Audio",
                                    accent = accentBlue,
                                    highlighted = audioTracks.size > 1
                                ) {
                                    showAudioMenu = true
                                    lastInteractionNonce++
                                }
                                DropdownMenu(expanded = showAudioMenu, onDismissRequest = { showAudioMenu = false }) {
                                    if (audioTracks.isEmpty()) {
                                        DropdownMenuItem(text = { Text("Default audio") }, onClick = { showAudioMenu = false })
                                    } else {
                                        audioTracks.forEach { track ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = (if (track.selected) "✓ " else "   ") + track.label,
                                                        fontWeight = if (track.selected) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                },
                                                onClick = {
                                                    showAudioMenu = false
                                                    track.group?.let { grp ->
                                                        player.trackSelectionParameters = player.trackSelectionParameters
                                                            .buildUpon()
                                                            .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, track.trackIndex))
                                                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                                            .build()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            // Subtitle track selector + external .srt picker
                            if (!isAudioOnly) {
                                Box {
                                    PlayerControlChip(
                                        icon = Icons.Filled.Subtitles,
                                        label = if (externalSubUri != null) "Sub (Ext)" else "Subtitles",
                                        accent = accentBlue,
                                        highlighted = subtitleTracks.any { it.selected } || externalSubUri != null
                                    ) {
                                        showSubtitleMenu = true
                                        lastInteractionNonce++
                                    }
                                    DropdownMenu(expanded = showSubtitleMenu, onDismissRequest = { showSubtitleMenu = false }) {
                                        DropdownMenuItem(
                                            text = { Text("Disable Subtitles") },
                                            onClick = {
                                                showSubtitleMenu = false
                                                player.trackSelectionParameters = player.trackSelectionParameters
                                                    .buildUpon()
                                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                                    .build()
                                            }
                                        )
                                        subtitleTracks.forEach { track ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text((if (track.selected) "✓ " else "   ") + track.label)
                                                },
                                                onClick = {
                                                    showSubtitleMenu = false
                                                    track.group?.let { grp ->
                                                        player.trackSelectionParameters = player.trackSelectionParameters
                                                            .buildUpon()
                                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                            .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, track.trackIndex))
                                                            .build()
                                                    }
                                                }
                                            )
                                        }
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("+ Load external .srt / .vtt / .ass") },
                                            onClick = {
                                                showSubtitleMenu = false
                                                subtitlePicker.launch(arrayOf("*/*"))
                                            }
                                        )
                                    }
                                }
                            }

                            // Speed selector
                            Box {
                                PlayerControlChip(
                                    icon = Icons.Filled.Speed,
                                    label = "${formatSpeed(speed)}×",
                                    accent = accentBlue,
                                    highlighted = speed != 1f
                                ) {
                                    showSpeedMenu = true
                                    lastInteractionNonce++
                                }
                                DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { s ->
                                        DropdownMenuItem(
                                            text = { Text((if (s == speed) "✓ " else "   ") + "${formatSpeed(s)}×") },
                                            onClick = {
                                                speed = s
                                                player.playbackParameters = PlaybackParameters(s)
                                                showSpeedMenu = false
                                            }
                                        )
                                    }
                                }
                            }

                            // Resize / aspect mode
                            if (!isAudioOnly) {
                                val modeLabel = when (resizeMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
                                    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
                                    else -> "Fit"
                                }
                                PlayerControlChip(
                                    icon = Icons.Filled.AspectRatio,
                                    label = modeLabel,
                                    accent = accentBlue,
                                    highlighted = resizeMode != AspectRatioFrameLayout.RESIZE_MODE_FIT
                                ) {
                                    resizeMode = when (resizeMode) {
                                        AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    }
                                    lastInteractionNonce++
                                }
                            }

                            // Loop toggle
                            PlayerControlChip(
                                icon = Icons.Filled.Repeat,
                                label = "Loop",
                                accent = accentBlue,
                                highlighted = loopEnabled
                            ) {
                                loopEnabled = !loopEnabled
                                player.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                                lastInteractionNonce++
                            }

                            // Landscape / Fullscreen orientation toggle
                            if (!isAudioOnly && activity != null) {
                                PlayerControlChip(
                                    icon = if (isLandscape) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                    label = if (isLandscape) "Portrait" else "Rotate",
                                    accent = accentBlue,
                                    highlighted = isLandscape
                                ) {
                                    isLandscape = !isLandscape
                                    activity.requestedOrientation = if (isLandscape) {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                    }
                                    lastInteractionNonce++
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerControlChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Color,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (highlighted) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.14f),
        border = if (highlighted) androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.8f)) else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(16.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
        }
    }
}

private fun formatPlayerTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()
