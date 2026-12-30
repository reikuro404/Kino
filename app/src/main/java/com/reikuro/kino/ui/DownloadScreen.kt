package com.reikuro.kino.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DownloadScreen(
    settings: KinoSettings,
    downloadManager: VideoDownloadManager,
    onPreviewStream: (url: String, title: String, headers: Map<String, String>) -> Unit,
    onPlayLocalUri: (uri: String, title: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YtVideo>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var qualityTarget by remember { mutableStateOf<YtVideo?>(null) }
    var formats by remember { mutableStateOf<List<YtFormat>>(emptyList()) }
    var loadingFormats by remember { mutableStateOf(false) }
    var formatsError by remember { mutableStateOf<String?>(null) }

    val jobs by downloadManager.jobs.collectAsState()

    // Live debounced YouTube search + direct YouTube URL detection
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            results = emptyList()
            errorMsg = null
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
                durationText = "",
                thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            )
            return@LaunchedEffect
        }
        if (trimmed.length < 2) return@LaunchedEffect
        delay(450)
        searching = true
        errorMsg = null
        try {
            results = YouTubeClient.search(trimmed)
            if (results.isEmpty()) errorMsg = "No videos found."
        } catch (e: Throwable) {
            errorMsg = e.message ?: "Search failed"
        } finally {
            searching = false
        }
    }

    // Load available qualities when a video is picked for download
    LaunchedEffect(qualityTarget) {
        val target = qualityTarget ?: return@LaunchedEffect
        loadingFormats = true
        formatsError = null
        formats = emptyList()
        try {
            formats = YouTubeClient.getFormats(target.id)
        } catch (e: Throwable) {
            formatsError = e.message ?: "Could not fetch qualities"
        } finally {
            loadingFormats = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Live YouTube search or paste URL…", color = Color(0xFF71717A)) },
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

        if (searching) {
            LinearProgressIndicator(
                color = Color(0xFF22D3EE),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            )
        }
        if (errorMsg != null) {
            Text(errorMsg!!, color = Color(0xFFEF4444), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (jobs.isNotEmpty()) {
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
                items(jobs, key = { it.key }) { job ->
                    JobCard(
                        job = job,
                        onPlay = { uri -> onPlayLocalUri(uri, "${job.video.title} [${job.qualityLabel}]") }
                    )
                }
            }

            if (results.isNotEmpty()) {
                item {
                    Text(
                        "Results · Tap to live preview, or ↓ for quality picker",
                        color = Color(0xFFA1A1AA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
                items(results, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    runCatching {
                                        val list = YouTubeClient.getFormats(item.id)
                                        val preview = list.firstOrNull { it.isMuxed } ?: list.firstOrNull()
                                        if (preview != null) {
                                            onPreviewStream(preview.videoUrl, item.title, mapOf("User-Agent" to preview.userAgent))
                                        }
                                    }.onFailure { errorMsg = "Preview failed: ${it.message}" }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(116.dp)
                                .height(66.dp)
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
                            Spacer(Modifier.height(3.dp))
                            Text(item.channel, color = Color(0xFFA1A1AA), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { qualityTarget = item }) {
                            Icon(Icons.Default.Download, contentDescription = "Choose Quality", tint = Color(0xFF22D3EE))
                        }
                    }
                }
            }
        }
    }

    if (qualityTarget != null) {
        val target = qualityTarget!!
        AlertDialog(
            onDismissRequest = { qualityTarget = null },
            containerColor = Color(0xFF181822),
            title = { Text("Select Quality", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(target.title, color = Color(0xFFA1A1AA), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    if (loadingFormats) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color(0xFF22D3EE))
                            Text("Fetching available resolutions…", color = Color.White, fontSize = 13.sp)
                        }
                    } else if (formatsError != null) {
                        Text(formatsError!!, color = Color(0xFFEF4444), fontSize = 13.sp)
                    } else {
                        formats.forEach { fmt ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF222230))
                                    .clickable {
                                        downloadManager.enqueue(target, fmt, settings)
                                        qualityTarget = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${fmt.qualityLabel} MP4",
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
                    }
                }
            },
            confirmButton = { TextButton(onClick = { qualityTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun JobCard(job: VideoDownloadJob, onPlay: (String) -> Unit) {
    val statusText = when (job.status) {
        DlStatus.QUEUED -> "Queued…"
        DlStatus.DOWNLOADING -> "Downloading ${(job.progress * 100).toInt()}%"
        DlStatus.MUXING -> "Muxing HD audio + video…"
        DlStatus.SAVING -> "Saving to Movies/Kino…"
        DlStatus.DONE -> "Saved to library"
        DlStatus.ERROR -> "Failed: ${job.error}"
    }
    val statusColor = when (job.status) {
        DlStatus.DONE -> Color(0xFF22C55E)
        DlStatus.ERROR -> Color(0xFFEF4444)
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
            if (job.status == DlStatus.DOWNLOADING || job.status == DlStatus.MUXING) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { job.progress }, color = Color(0xFF22D3EE), modifier = Modifier.fillMaxWidth())
            }
        }
        if (job.status == DlStatus.DONE) {
            Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(28.dp))
        }
    }
}
