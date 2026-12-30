package com.reikuro.kino.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reikuro.kino.data.KinoSettings
import com.reikuro.kino.download.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DownloadScreen(
    settings: KinoSettings,
    downloadManager: VideoDownloadManager,
    appScope: CoroutineScope,
    onPreviewStream: (url: String, title: String, headers: Map<String, String>) -> Unit,
    onPlayLocalUri: (uri: String, title: String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YtVideo>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    // Channel / Playlist browsing state
    var activeHeader by remember { mutableStateOf<String?>(null) }
    var channelVideos by remember { mutableStateOf<List<YtVideo>>(emptyList()) }

    // Multi-select state
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDialog by remember { mutableStateOf(false) }

    // Quality picker state
    var qualityTarget by remember { mutableStateOf<YtVideo?>(null) }
    var formats by remember { mutableStateOf<List<YtFormat>>(emptyList()) }
    var loadingFormats by remember { mutableStateOf(false) }
    var formatsError by remember { mutableStateOf<String?>(null) }

    val jobs by downloadManager.jobs.collectAsState()

    val displayedList = if (activeHeader != null) channelVideos else results

    BackHandler(enabled = activeHeader != null || selectedIds.isNotEmpty()) {
        if (selectedIds.isNotEmpty()) selectedIds = emptySet()
        else activeHeader = null
    }

    // Live debounced YouTube search + Playlist / Video URL detection
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            results = emptyList()
            errorMsg = null
            searching = false
            return@LaunchedEffect
        }
        val plMatch = Regex("[?&]list=([A-Za-z0-9_-]+)").find(trimmed)
        if (plMatch != null) {
            val plId = plMatch.groupValues[1]
            searching = true
            errorMsg = null
            runCatching { YouTubeClient.getPlaylistVideos(plId) }
                .onSuccess { (title, vids) ->
                    activeHeader = "Playlist: $title"
                    channelVideos = vids
                    selectedIds = emptySet()
                }
                .onFailure { errorMsg = "Playlist error: ${it.message}" }
            searching = false
            return@LaunchedEffect
        }
        val ytIdMatch = Regex("(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/))([A-Za-z0-9_-]{11})").find(trimmed)
        if (ytIdMatch != null) {
            val id = ytIdMatch.groupValues[1]
            qualityTarget = YtVideo(
                id = id,
                title = "YouTube Video ($id)",
                channel = "YouTube",
                thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            )
            return@LaunchedEffect
        }
        if (trimmed.length < 2) return@LaunchedEffect
        delay(450)
        searching = true
        errorMsg = null
        activeHeader = null
        runCatching { YouTubeClient.search(trimmed) }
            .onSuccess {
                results = it
                selectedIds = emptySet()
                if (it.isEmpty()) errorMsg = "No videos found."
            }
            .onFailure { errorMsg = it.message ?: "Search failed" }
        searching = false
    }

    // Load available qualities when a video is picked
    LaunchedEffect(qualityTarget) {
        val target = qualityTarget ?: return@LaunchedEffect
        loadingFormats = true
        formatsError = null
        formats = emptyList()
        runCatching { YouTubeClient.getFormats(target.id) }
            .onSuccess { formats = it }
            .onFailure { formatsError = it.message ?: "Could not fetch qualities" }
        loadingFormats = false
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (activeHeader != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF14141B))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { activeHeader = null; selectedIds = emptySet() }) {
                        Icon(Icons.Default.ArrowBack, "Back to search", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(activeHeader!!, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${channelVideos.size} videos", color = Color(0xFF22D3EE), fontSize = 11.sp)
                    }
                    TextButton(onClick = {
                        selectedIds = if (selectedIds.size == channelVideos.size) emptySet() else channelVideos.map { it.id }.toSet()
                    }) {
                        Text(if (selectedIds.size == channelVideos.size) "Clear" else "Select All", color = Color(0xFF22D3EE))
                    }
                }
            } else {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Live YouTube search, video or playlist URL…", color = Color(0xFF71717A)) },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = Color(0xFF71717A)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, null, tint = Color(0xFF71717A)) }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF22D3EE),
                        unfocusedBorderColor = Color(0xFF27272A),
                        focusedContainerColor = Color(0xFF14141B),
                        unfocusedContainerColor = Color(0xFF14141B),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (searching) {
                LinearProgressIndicator(
                    color = Color(0xFF22D3EE),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
            }
            if (errorMsg != null) {
                Text(errorMsg!!, color = Color(0xFFEF4444), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = if (selectedIds.isNotEmpty()) 88.dp else 24.dp)
            ) {
                if (jobs.isNotEmpty() && activeHeader == null) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Downloads (${jobs.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            TextButton(onClick = { downloadManager.clearFinished() }) {
                                Text("Clear done", color = Color(0xFF22D3EE))
                            }
                        }
                    }
                    items(jobs.take(5), key = { it.key }) { job ->
                        JobCard(
                            job = job,
                            onPause = { downloadManager.pause(job.key) },
                            onResume = { downloadManager.resume(job.key, settings) },
                            onCancel = { downloadManager.cancel(job.key) },
                            onPlay = { uri -> onPlayLocalUri(uri, "${job.video.title} [${job.qualityLabel}]") },
                            onRetry = { downloadManager.retry(job, settings) }
                        )
                    }
                }

                if (displayedList.isNotEmpty()) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Tap to preview · Hold to multi-select · Tap channel to browse",
                                color = Color(0xFFA1A1AA),
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    items(displayedList, key = { it.id }) { item ->
                        val isSel = selectedIds.contains(item.id)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSel) Color(0x2222D3EE) else Color.Transparent)
                                .combinedClickable(
                                    onClick = {
                                        if (selectedIds.isNotEmpty()) {
                                            selectedIds = if (isSel) selectedIds - item.id else selectedIds + item.id
                                        } else {
                                            appScope.launch {
                                                runCatching {
                                                    val list = YouTubeClient.getFormats(item.id)
                                                    val preview = list.firstOrNull { it.isMuxed && !it.isAudioOnly } ?: list.firstOrNull()
                                                    if (preview != null) {
                                                        onPreviewStream(preview.videoUrl, item.title, mapOf("User-Agent" to preview.userAgent))
                                                    } else {
                                                        errorMsg = "No preview stream available"
                                                    }
                                                }.onFailure { errorMsg = "Preview failed: ${it.message}" }
                                            }
                                        }
                                    },
                                    onLongClick = {
                                        selectedIds = if (isSel) selectedIds - item.id else selectedIds + item.id
                                    }
                                )
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selectedIds.isNotEmpty()) {
                                Checkbox(
                                    checked = isSel,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + item.id else selectedIds - item.id
                                    }
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(112.dp)
                                    .height(64.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF181820))
                            ) {
                                AsyncImage(
                                    model = item.thumbnail,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Preview",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .background(Color(0x88000000), RoundedCornerShape(50))
                                        .padding(4.dp)
                                )
                                if (item.durationText.isNotBlank()) {
                                    Text(
                                        item.durationText,
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                            .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = item.channelId.isNotBlank() || item.channel.isNotBlank()) {
                                            searching = true
                                            errorMsg = null
                                            appScope.launch {
                                                runCatching { YouTubeClient.getChannelVideos(item.channelId, item.channel) }
                                                    .onSuccess { (chName, vids) ->
                                                        activeHeader = chName
                                                        channelVideos = vids
                                                        selectedIds = emptySet()
                                                    }
                                                    .onFailure { errorMsg = "Channel load failed: ${it.message}" }
                                                searching = false
                                            }
                                        }
                                        .padding(vertical = 2.dp)
                                ) {
                                    Text(
                                        item.channel,
                                        color = Color(0xFF22D3EE),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(Icons.Default.ChevronRight, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(14.dp))
                                }
                            }
                            IconButton(onClick = { qualityTarget = item }) {
                                Icon(Icons.Default.Download, contentDescription = "Choose Quality", tint = Color(0xFF22D3EE))
                            }
                        }
                    }
                }
            }
        }

        if (selectedIds.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF181822))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${selectedIds.size} selected", color = Color.White, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selectedIds = emptySet() }) { Text("Cancel") }
                    Button(onClick = { showBatchDialog = true }) { Text("Download") }
                }
            }
        }
    }

    if (showBatchDialog) {
        val chosen = displayedList.filter { selectedIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { showBatchDialog = false },
            containerColor = Color(0xFF181822),
            title = { Text("Download ${chosen.size} items as…", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Triple("1080p Full HD MP4", false, 1080),
                        Triple("720p HD MP4", false, 720),
                        Triple("360p Compact MP4", false, 360),
                        Triple("Audio Only (M4A)", true, 0),
                    ).forEach { (label, isAudio, h) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF222230))
                                .clickable {
                                    downloadManager.enqueueBatch(chosen, isAudio, h, settings)
                                    selectedIds = emptySet()
                                    showBatchDialog = false
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(label, color = Color.White, fontWeight = FontWeight.Bold)
                            Icon(if (isAudio) Icons.Default.MusicNote else Icons.Default.Movie, null, tint = Color(0xFF22D3EE))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showBatchDialog = false }) { Text("Cancel") } }
        )
    }

    if (qualityTarget != null) {
        val target = qualityTarget!!
        val videoFormats = formats.filter { !it.isAudioOnly }
        val audioFormats = formats.filter { it.isAudioOnly }
        AlertDialog(
            onDismissRequest = { qualityTarget = null },
            containerColor = Color(0xFF181822),
            title = { Text("Select Quality or Audio", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(target.title, color = Color(0xFFA1A1AA), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    if (loadingFormats) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color(0xFF22D3EE))
                            Text("Fetching video & audio streams…", color = Color.White, fontSize = 13.sp)
                        }
                    } else if (formatsError != null) {
                        Text(formatsError!!, color = Color(0xFFEF4444), fontSize = 13.sp)
                    } else {
                        if (videoFormats.isNotEmpty()) {
                            Text("VIDEO (MP4)", color = Color(0xFF22D3EE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            videoFormats.forEach { fmt ->
                                FormatOptionRow(fmt = fmt) {
                                    downloadManager.enqueue(target, fmt, settings)
                                    qualityTarget = null
                                }
                            }
                        }
                        if (audioFormats.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("AUDIO ONLY (M4A)", color = Color(0xFF22D3EE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            audioFormats.forEach { fmt ->
                                FormatOptionRow(fmt = fmt) {
                                    downloadManager.enqueue(target, fmt, settings)
                                    qualityTarget = null
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { qualityTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun FormatOptionRow(fmt: YtFormat, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF222230))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (fmt.isAudioOnly) "${fmt.qualityLabel} M4A" else "${fmt.qualityLabel} MP4",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp
        )
        Text(
            if (fmt.contentLength > 0) formatBytes(fmt.contentLength) else if (fmt.isMuxed) "Direct" else "HD Muxed",
            color = Color(0xFF22D3EE),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun JobCard(
    job: VideoDownloadJob,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onPlay: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val statusText = when (job.status) {
        DlStatus.QUEUED -> "Queued…"
        DlStatus.DOWNLOADING -> "${(job.progress * 100).toInt()}% · ${formatBytes(job.downloadedBytes)} / ${formatBytes(job.totalBytes)}"
        DlStatus.PAUSED -> "Paused at ${(job.progress * 100).toInt()}%"
        DlStatus.MUXING -> "Muxing HD audio + video…"
        DlStatus.SAVING -> if (job.isAudioOnly) "Saving to Music/Kino…" else "Saving to Movies/Kino…"
        DlStatus.DONE -> "Saved to library"
        DlStatus.ERROR -> "Failed: ${job.error}"
    }
    val statusColor = when (job.status) {
        DlStatus.DONE -> Color(0xFF22C55E)
        DlStatus.ERROR -> Color(0xFFEF4444)
        DlStatus.PAUSED -> Color(0xFFF59E0B)
        else -> Color(0xFF22D3EE)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF14141B))
            .clickable(enabled = job.savedUri != null) { job.savedUri?.let { onPlay(it.toString()) } }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = job.video.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(56.dp, 42.dp).clip(RoundedCornerShape(6.dp))
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("${job.video.title} [${job.qualityLabel}]", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(statusText, color = statusColor, fontSize = 11.sp, maxLines = 2)
            if (job.status == DlStatus.DOWNLOADING || job.status == DlStatus.PAUSED || job.status == DlStatus.MUXING) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { job.progress }, color = statusColor, modifier = Modifier.fillMaxWidth())
            }
        }
        when (job.status) {
            DlStatus.DOWNLOADING, DlStatus.QUEUED -> {
                IconButton(onClick = onPause) { Icon(Icons.Default.Pause, "Pause", tint = Color(0xFFF59E0B)) }
                IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel", tint = Color(0xFFEF4444)) }
            }
            DlStatus.PAUSED -> {
                IconButton(onClick = onResume) { Icon(Icons.Default.PlayArrow, "Resume", tint = Color(0xFF22C55E)) }
                IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel", tint = Color(0xFFEF4444)) }
            }
            DlStatus.DONE -> Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF22C55E), modifier = Modifier.size(28.dp))
            DlStatus.ERROR -> IconButton(onClick = onRetry) { Icon(Icons.Default.Refresh, "Retry", tint = Color.White) }
            else -> {}
        }
    }
}
