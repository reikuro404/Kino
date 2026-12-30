package com.reikuro.kino.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.reikuro.kino.data.KinoSettings
import com.reikuro.kino.player.AudioEffectsManager
import com.reikuro.kino.subtitles.OpenSubtitlesClient
import com.reikuro.kino.subtitles.SubtitleResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    player: ExoPlayer,
    title: String,
    uriString: String,
    settings: KinoSettings,
    effects: AudioEffectsManager,
    isInPip: Boolean,
    bgPlayActive: Boolean,
    onToggleBgPlay: () -> Unit,
    onEnterPip: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val config = LocalConfiguration.current
    val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val scope = rememberCoroutineScope()

    var showControls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var speed by remember { mutableFloatStateOf(1f) }
    var fastHold by remember { mutableStateOf(false) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var hudText by remember { mutableStateOf<String?>(null) }
    var brightness by remember { mutableFloatStateOf(0.5f) }
    var boostPercent by remember { mutableIntStateOf(effects.boostPercent) }

    var showTracksSheet by remember { mutableStateOf(false) }
    var showEqSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showSubSearch by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf(player.currentTracks) }

    // Intercept Android system Back gesture/button so it closes and stops playback cleanly
    BackHandler {
        if (locked) {
            locked = false
        } else {
            onBack()
        }
    }

    // Allow sensor rotation while in player, restore when leaving
    DisposableEffect(Unit) {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Keep screen on while playing
    DisposableEffect(isPlaying) {
        if (isPlaying) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { effects.attach(audioSessionId) }
        }
        player.addListener(listener)
        if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            effects.attach(player.audioSessionId)
        }
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(showControls, isPlaying) {
        if (showControls && isPlaying) {
            delay(3500)
            showControls = false
        }
    }
    LaunchedEffect(hudText) {
        if (hudText != null) {
            delay(850)
            hudText = null
        }
    }

    val subPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { subUri: Uri? ->
        if (subUri != null) attachSubtitle(player, subUri, "Local Subtitle")
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!bgPlayActive) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        this.player = player
                        this.resizeMode = resizeMode
                    }
                },
                update = { pv ->
                    if (pv.player !== player) pv.player = player
                    if (pv.resizeMode != resizeMode) pv.resizeMode = resizeMode
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Headphones, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(64.dp))
                Spacer(Modifier.height(10.dp))
                Text("Background Play Active", color = Color.White, fontWeight = FontWeight.Bold)
                Text("Safe to minimize — tap headphones to return to video", color = Color(0xFFA1A1AA), fontSize = 12.sp)
            }
        }

        // Smooth gesture layer
        if (!isInPip) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(locked, settings.doubleTapSeekSec) {
                        detectTapGestures(
                            onTap = { showControls = !showControls },
                            onDoubleTap = { offset ->
                                if (locked) return@detectTapGestures
                                val deltaMs = settings.doubleTapSeekSec * 1000L
                                val dur = player.duration.coerceAtLeast(0L)
                                if (offset.x < size.width / 2f) {
                                    player.seekTo((player.currentPosition - deltaMs).coerceAtLeast(0L))
                                    hudText = "-${settings.doubleTapSeekSec}s"
                                } else {
                                    val max = if (dur > 0) dur else Long.MAX_VALUE
                                    player.seekTo((player.currentPosition + deltaMs).coerceAtMost(max))
                                    hudText = "+${settings.doubleTapSeekSec}s"
                                }
                            },
                            onLongPress = {
                                if (locked) return@detectTapGestures
                                fastHold = true
                                player.playbackParameters = PlaybackParameters(2.0f)
                                hudText = "2.0x Speed"
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (fastHold) {
                                    fastHold = false
                                    player.playbackParameters = PlaybackParameters(speed)
                                    hudText = null
                                }
                            }
                        )
                    }
                    .pointerInput(locked) {
                        var mode = 0 // 1 = seek, 2 = brightness, 3 = volume
                        var seekTarget = 0L
                        var dur = 0L
                        var volAccum = 0f
                        var maxVol = 15
                        detectDragGestures(
                            onDragStart = {
                                if (locked) { mode = 0; return@detectDragGestures }
                                mode = 0
                                seekTarget = player.currentPosition.coerceAtLeast(0L)
                                dur = player.duration.coerceAtLeast(1L)
                                maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                volAccum = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                            },
                            onDragEnd = {
                                if (mode == 1) player.seekTo(seekTarget)
                                mode = 0
                            },
                            onDrag = { change, dragAmount ->
                                if (locked) return@detectDragGestures
                                change.consume()
                                if (mode == 0) {
                                    if (abs(dragAmount.x) > 8f || abs(dragAmount.y) > 8f) {
                                        mode = if (abs(dragAmount.x) > abs(dragAmount.y)) 1
                                        else if (change.position.x < size.width / 2f) 2 else 3
                                    } else return@detectDragGestures
                                }
                                when (mode) {
                                    1 -> {
                                        val delta = (dragAmount.x / size.width) * 90_000L
                                        seekTarget = (seekTarget + delta.toLong()).coerceIn(0L, dur)
                                        hudText = "${formatMs(seekTarget)} / ${formatMs(dur)}"
                                    }
                                    2 -> {
                                        brightness = (brightness - dragAmount.y / (size.height * 0.8f)).coerceIn(0.02f, 1f)
                                        activity?.window?.let { w ->
                                            w.attributes = w.attributes.apply { screenBrightness = brightness }
                                        }
                                        hudText = "Brightness ${(brightness * 100).roundToInt()}%"
                                    }
                                    3 -> {
                                        volAccum = (volAccum - (dragAmount.y / (size.height * 0.65f)) * maxVol).coerceIn(0f, maxVol.toFloat())
                                        val next = volAccum.roundToInt()
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                        hudText = "Volume ${(next * 100 / maxVol)}%"
                                    }
                                }
                            }
                        )
                    }
            )
        }

        if (hudText != null && !isInPip) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xCC111118), RoundedCornerShape(14.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(hudText!!, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }

        AnimatedVisibility(
            visible = showControls && !isInPip,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(Modifier.fillMaxSize().background(Color(0x55000000))) {
                if (locked) {
                    IconButton(
                        onClick = { locked = false },
                        modifier = Modifier.align(Alignment.CenterStart).padding(16.dp).background(Color(0xAA000000), RoundedCornerShape(50))
                    ) {
                        Icon(Icons.Default.Lock, "Unlock", tint = Color(0xFF22D3EE))
                    }
                } else {
                    // Top bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Close", tint = Color.White) }
                        Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            onToggleBgPlay()
                            hudText = if (!bgPlayActive) "Background Play ON" else "Background Play OFF"
                        }) {
                            Icon(Icons.Default.Headphones, "BG Play", tint = if (bgPlayActive) Color(0xFF22D3EE) else Color.White)
                        }
                        IconButton(onClick = onEnterPip) { Icon(Icons.Default.PictureInPictureAlt, "PiP", tint = Color.White) }
                        IconButton(onClick = { showTracksSheet = true }) { Icon(Icons.Default.Subtitles, "Tracks", tint = Color.White) }
                        IconButton(onClick = { showEqSheet = true }) { Icon(Icons.Default.Equalizer, "EQ & Boost", tint = Color.White) }
                    }

                    // Center controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { player.seekTo((player.currentPosition - settings.doubleTapSeekSec * 1000L).coerceAtLeast(0L)) }) {
                            Icon(Icons.Default.Replay10, null, tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                        IconButton(
                            onClick = { if (player.isPlaying) player.pause() else player.play() },
                            modifier = Modifier.size(64.dp).background(Color(0x66000000), RoundedCornerShape(50))
                        ) {
                            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                        IconButton(onClick = { player.seekTo(player.currentPosition + settings.doubleTapSeekSec * 1000L) }) {
                            Icon(Icons.Default.Forward10, null, tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                    }

                    // Isolated Bottom seek bar + actions (prevents full PlayerScreen recomposition every tick)
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        SmoothSeekBar(player = player)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { locked = true }) { Icon(Icons.Default.LockOpen, "Lock", tint = Color.White) }
                            TextButton(onClick = { showSpeedSheet = true }) {
                                Text("${speed}x", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            IconButton(onClick = {
                                val nextOrientation = if (isLandscape) {
                                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                } else {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                }
                                activity?.requestedOrientation = nextOrientation
                                hudText = if (isLandscape) "Portrait" else "Landscape"
                            }) {
                                Icon(Icons.Default.ScreenRotation, "Rotate Screen", tint = Color.White)
                            }
                            IconButton(onClick = {
                                resizeMode = when (resizeMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                                hudText = when (resizeMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
                                    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Stretch"
                                    else -> "Fit"
                                }
                            }) {
                                Icon(Icons.Default.AspectRatio, "Aspect Ratio", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSpeedSheet) {
        AlertDialog(
            onDismissRequest = { showSpeedSheet = false },
            containerColor = Color(0xFF181822),
            title = { Text("Playback Speed", color = Color.White) },
            text = {
                Column {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f).forEach { r ->
                        TextButton(onClick = {
                            speed = r
                            player.playbackParameters = PlaybackParameters(r)
                            showSpeedSheet = false
                        }) {
                            Text("${r}x", color = if (speed == r) Color(0xFF22D3EE) else Color.White)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSpeedSheet = false }) { Text("Close") } }
        )
    }

    if (showEqSheet) {
        AlertDialog(
            onDismissRequest = { showEqSheet = false },
            containerColor = Color(0xFF181822),
            title = { Text("Volume Boost & Equalizer", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Volume Boost: $boostPercent%", color = Color.White, fontWeight = FontWeight.Bold)
                    Slider(
                        value = boostPercent.toFloat(),
                        onValueChange = {
                            boostPercent = it.roundToInt()
                            effects.setVolumeBoost(boostPercent)
                        },
                        valueRange = 100f..200f
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Flat", "Bass Boost", "Cinema", "Voice").forEach { p ->
                            OutlinedButton(onClick = { effects.applyPreset(p) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                                Text(p, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showEqSheet = false }) { Text("Done") } }
        )
    }

    if (showTracksSheet) {
        AlertDialog(
            onDismissRequest = { showTracksSheet = false },
            containerColor = Color(0xFF181822),
            title = { Text("Audio & Subtitles", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showTracksSheet = false; subPicker.launch(arrayOf("*/*")) }) { Text("Load .SRT/.ASS") }
                        OutlinedButton(onClick = { showTracksSheet = false; showSubSearch = true }) { Text("Search Online") }
                    }
                    tracks.groups.forEach { group ->
                        if (group.type == C.TRACK_TYPE_AUDIO || group.type == C.TRACK_TYPE_TEXT) {
                            val prefix = if (group.type == C.TRACK_TYPE_AUDIO) "Audio" else "Sub"
                            for (i in 0 until group.length) {
                                val fmt = group.getTrackFormat(i)
                                val selected = group.isTrackSelected(i)
                                TextButton(onClick = {
                                    player.trackSelectionParameters = player.trackSelectionParameters
                                        .buildUpon()
                                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                        .build()
                                    showTracksSheet = false
                                }) {
                                    Text(
                                        "$prefix: ${fmt.label ?: fmt.language ?: "Track ${i + 1}"} ${if (selected) "✓" else ""}",
                                        color = if (selected) Color(0xFF22D3EE) else Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTracksSheet = false }) { Text("Close") } }
        )
    }

    if (showSubSearch) {
        var q by remember { mutableStateOf(title) }
        var results by remember { mutableStateOf<List<SubtitleResult>>(emptyList()) }
        var busy by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showSubSearch = false },
            containerColor = Color(0xFF181822),
            title = { Text("OpenSubtitles Search", color = Color.White) },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            busy = true
                            scope.launch {
                                results = runCatching { OpenSubtitlesClient.search(q) }.getOrDefault(emptyList())
                                busy = false
                            }
                        }) { Icon(Icons.Default.Search, null, tint = Color(0xFF22D3EE)) }
                    }
                    if (busy) CircularProgressIndicator(Modifier.padding(12.dp))
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        items(results) { sub ->
                            TextButton(onClick = {
                                scope.launch {
                                    val cached = runCatching { OpenSubtitlesClient.downloadToCache(context, sub) }.getOrNull()
                                    if (cached != null) attachSubtitle(player, cached, sub.fileName)
                                    showSubSearch = false
                                }
                            }) {
                                Text("${sub.fileName} (${sub.language})", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSubSearch = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun SmoothSeekBar(player: ExoPlayer) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var draggingFrac by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(player) {
        while (true) {
            if (draggingFrac == null) {
                position = player.currentPosition.coerceAtLeast(0L)
                duration = player.duration.coerceAtLeast(0L)
            }
            delay(350)
        }
    }

    val frac = draggingFrac ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val shownPos = if (draggingFrac != null && duration > 0) (draggingFrac!! * duration).toLong() else position

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(formatMs(shownPos), color = Color.White, fontSize = 12.sp)
        Slider(
            value = frac,
            onValueChange = { f -> draggingFrac = f },
            onValueChangeFinished = {
                val target = draggingFrac
                draggingFrac = null
                if (target != null && duration > 0) {
                    val seekMs = (target * duration).toLong()
                    position = seekMs
                    player.seekTo(seekMs)
                }
            },
            colors = SliderDefaults.colors(thumbColor = Color(0xFF22D3EE), activeTrackColor = Color(0xFF22D3EE)),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
        )
        Text(formatMs(duration), color = Color.White, fontSize = 12.sp)
    }
}

@OptIn(UnstableApi::class)
private fun attachSubtitle(player: ExoPlayer, subUri: Uri, label: String) {
    val cur = player.currentMediaItem ?: return
    val mime = when {
        subUri.toString().endsWith(".ass", true) || subUri.toString().endsWith(".ssa", true) -> MimeTypes.TEXT_SSA
        subUri.toString().endsWith(".vtt", true) -> MimeTypes.TEXT_VTT
        else -> MimeTypes.APPLICATION_SUBRIP
    }
    val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
        .setMimeType(mime)
        .setLabel(label)
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
    val pos = player.currentPosition
    val updated = cur.buildUpon()
        .setSubtitleConfigurations(listOf(subConfig))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(cur.mediaMetadata.title).build())
        .build()
    player.setMediaItem(updated, pos)
    player.prepare()
    player.play()
}
