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
import com.reikuro.kino.download.DlStatus
import com.reikuro.kino.download.VideoDownloadJob
import com.reikuro.kino.download.VideoDownloadManager

@Composable
fun DownloadsQueueScreen(
    settings: KinoSettings,
    downloadManager: VideoDownloadManager,
    onPlayLocalUri: (uri: String, title: String) -> Unit,
) {
    val jobs by downloadManager.jobs.collectAsState()
    val activeJobs = jobs.filter { it.status == DlStatus.DOWNLOADING || it.status == DlStatus.QUEUED }
    val pausedOrErr = jobs.filter { it.status == DlStatus.PAUSED || it.status == DlStatus.ERROR }
    val totalSpeed = jobs.sumOf { if (it.status == DlStatus.DOWNLOADING) it.speedBytesPerSec else 0L }

    Column(Modifier.fillMaxSize()) {
        // Summary + global controls bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF14141C))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    if (activeJobs.isNotEmpty()) "${activeJobs.size} active · ${formatSpeed(totalSpeed)}"
                    else "${jobs.size} total downloads",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    "6× parallel chunking · Pause & Resume ready",
                    color = Color(0xFF22D3EE),
                    fontSize = 11.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (activeJobs.isNotEmpty()) {
                    IconButton(onClick = { downloadManager.pauseAll() }) {
                        Icon(Icons.Default.PauseCircle, "Pause All", tint = Color(0xFF22D3EE))
                    }
                }
                if (pausedOrErr.isNotEmpty()) {
                    IconButton(onClick = { downloadManager.resumeAll(settings) }) {
                        Icon(Icons.Default.PlayCircle, "Resume All", tint = Color(0xFF22C55E))
                    }
                }
                if (jobs.any { it.status == DlStatus.DONE || it.status == DlStatus.ERROR }) {
                    IconButton(onClick = { downloadManager.clearFinished() }) {
                        Icon(Icons.Default.DeleteSweep, "Clear Done", tint = Color(0xFFA1A1AA))
                    }
                }
            }
        }

        if (jobs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Icon(Icons.Default.DownloadDone, null, tint = Color(0xFF52525B), modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("No downloads yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Search in the Download tab to add videos or audio.", color = Color(0xFFA1A1AA), fontSize = 13.sp)
                }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(jobs, key = { it.key }) { job ->
                    FullJobCard(
                        job = job,
                        onPause = { downloadManager.pause(job.key) },
                        onResume = { downloadManager.resume(job.key, settings) },
                        onCancel = { downloadManager.cancel(job.key) },
                        onPlay = { uri -> onPlayLocalUri(uri, "${job.video.title} [${job.qualityLabel}]") },
                    )
                }
            }
        }
    }
}

@Composable
private fun FullJobCard(
    job: VideoDownloadJob,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onPlay: (String) -> Unit,
) {
    val pct = (job.progress * 100).toInt().coerceIn(0, 100)
    val etaText = if (job.status == DlStatus.DOWNLOADING && job.speedBytesPerSec > 0 && job.totalBytes > job.downloadedBytes) {
        val sec = (job.totalBytes - job.downloadedBytes) / job.speedBytesPerSec
        " · ${formatMs(sec * 1000)} left"
    } else ""

    val sizeText = if (job.totalBytes > 0) {
        "${formatBytes(job.downloadedBytes)} / ${formatBytes(job.totalBytes)}"
    } else ""

    val subtitle = when (job.status) {
        DlStatus.QUEUED -> "Queued… $sizeText"
        DlStatus.DOWNLOADING -> "$pct% · $sizeText · ${formatSpeed(job.speedBytesPerSec)}$etaText"
        DlStatus.PAUSED -> "Paused at $pct% · $sizeText"
        DlStatus.MUXING -> "Merging HD audio + video…"
        DlStatus.SAVING -> if (job.isAudioOnly) "Saving to Music/Kino…" else "Saving to Movies/Kino…"
        DlStatus.DONE -> "Complete · ${if (job.totalBytes > 0) formatBytes(job.totalBytes) else "Saved"}"
        DlStatus.ERROR -> "Failed: ${job.error}"
    }

    val accent = when (job.status) {
        DlStatus.DONE -> Color(0xFF22C55E)
        DlStatus.ERROR -> Color(0xFFEF4444)
        DlStatus.PAUSED -> Color(0xFFF59E0B)
        else -> Color(0xFF22D3EE)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF14141C))
            .clickable(enabled = job.savedUri != null) { job.savedUri?.let { onPlay(it.toString()) } }
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = job.video.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(84.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF181822))
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(job.video.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    "${job.qualityLabel}${if (job.isAudioOnly) " M4A" else " MP4"} · ${job.video.channel}",
                    color = Color(0xFFA1A1AA),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { job.progress.coerceIn(0f, 1f) },
            color = accent,
            trackColor = Color(0xFF27272A),
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp))
        )
        Spacer(Modifier.height(6.dp))

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(subtitle, color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                when (job.status) {
                    DlStatus.DOWNLOADING, DlStatus.QUEUED -> {
                        IconButton(onClick = onPause, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Pause, "Pause", tint = Color(0xFFF59E0B), modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Close, "Cancel", tint = Color(0xFFEF4444), modifier = Modifier.size(20.dp))
                        }
                    }
                    DlStatus.PAUSED -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.PlayArrow, "Resume", tint = Color(0xFF22C55E), modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Close, "Cancel", tint = Color(0xFFEF4444), modifier = Modifier.size(20.dp))
                        }
                    }
                    DlStatus.ERROR -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Refresh, "Retry", tint = Color(0xFF22D3EE), modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Delete, "Remove", tint = Color(0xFFA1A1AA), modifier = Modifier.size(20.dp))
                        }
                    }
                    DlStatus.DONE -> {
                        IconButton(onClick = { job.savedUri?.let { onPlay(it.toString()) } }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.PlayCircle, "Play", tint = Color(0xFF22C55E), modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Close, "Dismiss", tint = Color(0xFFA1A1AA), modifier = Modifier.size(18.dp))
                        }
                    }
                    else -> {}
                }
            }
        }
    }
}

private fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0) return "0 KB/s"
    val kb = bytesPerSec / 1024.0
    return if (kb >= 1024) String.format(java.util.Locale.US, "%.1f MB/s", kb / 1024.0)
    else String.format(java.util.Locale.US, "%.0f KB/s", kb)
}
