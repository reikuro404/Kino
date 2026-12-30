package com.reikuro.kino.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.reikuro.kino.data.KinoSettings
import com.reikuro.kino.download.VideoDownloadManager
import com.reikuro.kino.library.VideoFolder
import com.reikuro.kino.library.VideoItem
import kotlinx.coroutines.CoroutineScope
import java.util.Locale

enum class SortBy { DATE, NAME, SIZE, DURATION }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    videos: List<VideoItem>,
    folders: List<VideoFolder>,
    scanning: Boolean,
    hasPermission: Boolean,
    settings: KinoSettings,
    downloadManager: VideoDownloadManager,
    appScope: CoroutineScope,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onPlayVideo: (VideoItem) -> Unit,
    onPlayStream: (uri: String, title: String, headers: Map<String, String>) -> Unit,
    onUpdateSettings: ((KinoSettings) -> KinoSettings) -> Unit,
    onRenameVideo: (VideoItem, String) -> Unit,
    onDeleteVideos: (List<VideoItem>) -> Unit,
    getSavedPos: (String) -> Long,
) {
    var tab by remember { mutableIntStateOf(0) } // 0 = Folders, 1 = All Videos, 2 = Search, 3 = Queue
    var selectedFolder by remember { mutableStateOf<VideoFolder?>(null) }
    var search by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf(SortBy.DATE) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showStreamDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showTermsViewer by remember { mutableStateOf(false) }
    var manualTutorialStep by remember { mutableStateOf<Int?>(null) }

    var menuVideo by remember { mutableStateOf<VideoItem?>(null) }
    var renameTarget by remember { mutableStateOf<VideoItem?>(null) }
    var infoTarget by remember { mutableStateOf<VideoItem?>(null) }
    var deleteConfirmList by remember { mutableStateOf<List<VideoItem>?>(null) }
    var selectedVideoIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val context = LocalContext.current

    BackHandler(enabled = selectedFolder != null || selectedVideoIds.isNotEmpty()) {
        if (selectedVideoIds.isNotEmpty()) selectedVideoIds = emptySet()
        else selectedFolder = null
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            onPlayStream(uri.toString(), uri.lastPathSegment ?: "Local Video", emptyMap())
        }
    }

    val filteredVideos = remember(videos, selectedFolder, search, sortBy) {
        val base = selectedFolder?.videos ?: videos
        val q = search.trim().lowercase()
        val queried = if (q.isEmpty()) base else base.filter {
            it.title.lowercase().contains(q) || it.folderName.lowercase().contains(q)
        }
        when (sortBy) {
            SortBy.DATE -> queried.sortedByDescending { it.dateAddedSec }
            SortBy.NAME -> queried.sortedBy { it.title.lowercase() }
            SortBy.SIZE -> queried.sortedByDescending { it.sizeBytes }
            SortBy.DURATION -> queried.sortedByDescending { it.durationMs }
        }
    }

    Scaffold(
        containerColor = Color(0xFF0A0A0F),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0A0A0F),
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
                navigationIcon = {
                    if (selectedFolder != null) {
                        IconButton(onClick = { selectedFolder = null }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = selectedFolder?.name ?: "Kino",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 20.sp,
                        )
                        if (settings.torEnabled) {
                            Text("Tor SOCKS5 Active (${settings.torHost}:${settings.torPort})", color = Color(0xFF22D3EE), fontSize = 11.sp)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { filePicker.launch(arrayOf("video/*", "*/*")) }) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Open File")
                    }
                    IconButton(onClick = { showStreamDialog = true }) {
                        Icon(Icons.Default.Public, contentDescription = "Network / Tor Stream")
                    }
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.Default.Sort, contentDescription = "Sort")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            SortBy.entries.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text(s.name.lowercase().replaceFirstChar { it.uppercase() }) },
                                    trailingIcon = { if (sortBy == s) Icon(Icons.Default.Check, null) },
                                    onClick = { sortBy = s; showSortMenu = false }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search videos or folders…", color = Color(0xFF71717A)) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = Color(0xFF71717A)) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Default.Clear, null, tint = Color(0xFF71717A))
                        }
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

            if (selectedFolder == null) {
                val dlJobs by downloadManager.jobs.collectAsState()
                val activeDlCount = dlJobs.count { it.status == com.reikuro.kino.download.DlStatus.DOWNLOADING || it.status == com.reikuro.kino.download.DlStatus.QUEUED }
                TabRow(
                    selectedTabIndex = tab,
                    containerColor = Color(0xFF0A0A0F),
                    contentColor = Color(0xFF22D3EE),
                ) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Folders", maxLines = 1) })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("All", maxLines = 1) })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Search", maxLines = 1) })
                    Tab(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        text = { Text(if (activeDlCount > 0) "Queue ($activeDlCount)" else "Queue", maxLines = 1) }
                    )
                }
            }

            if (tab == 2 && selectedFolder == null) {
                DownloadScreen(
                    settings = settings,
                    downloadManager = downloadManager,
                    appScope = appScope,
                    onPreviewStream = onPlayStream,
                    onPlayLocalUri = { uri, title -> onPlayStream(uri, title, emptyMap()) },
                )
            } else if (tab == 3 && selectedFolder == null) {
                DownloadsQueueScreen(
                    settings = settings,
                    downloadManager = downloadManager,
                    onPlayLocalUri = { uri, title -> onPlayStream(uri, title, emptyMap()) },
                )
            } else if (!hasPermission) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(Icons.Default.VideoLibrary, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(56.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("Storage permission needed to list local videos", color = Color.White, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = onRequestPermission) { Text("Grant Permission") }
                    }
                }
            } else if (scanning && videos.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(0xFF22D3EE))
                }
            } else if (selectedFolder == null && tab == 0 && search.isBlank()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(folders, key = { it.name }) { folder ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedFolder = folder }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1A1A26)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Folder, null, tint = Color(0xFF22D3EE), modifier = Modifier.size(30.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(folder.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${folder.videos.size} videos · ${formatBytes(folder.totalSize)}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = Color(0xFF52525B))
                        }
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 8.dp, bottom = if (selectedVideoIds.isNotEmpty()) 80.dp else 16.dp)
                    ) {
                        items(filteredVideos, key = { it.id }) { v ->
                            val isSel = selectedVideoIds.contains(v.id)
                            VideoRow(
                                video = v,
                                savedPosMs = getSavedPos(v.uri.toString()),
                                isSelected = isSel,
                                selectMode = selectedVideoIds.isNotEmpty(),
                                onClick = {
                                    if (selectedVideoIds.isNotEmpty()) {
                                        selectedVideoIds = if (isSel) selectedVideoIds - v.id else selectedVideoIds + v.id
                                    } else {
                                        onPlayVideo(v)
                                    }
                                },
                                onLongClick = {
                                    selectedVideoIds = if (isSel) selectedVideoIds - v.id else selectedVideoIds + v.id
                                },
                                onMoreClick = { menuVideo = v }
                            )
                        }
                    }

                    if (selectedVideoIds.isNotEmpty()) {
                        val chosen = filteredVideos.filter { selectedVideoIds.contains(it.id) }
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
                            Text("${chosen.size} selected", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(onClick = {
                                    selectedVideoIds = if (selectedVideoIds.size == filteredVideos.size) emptySet()
                                    else filteredVideos.map { it.id }.toSet()
                                }) { Icon(Icons.Default.SelectAll, "Select All", tint = Color(0xFF22D3EE)) }
                                IconButton(onClick = {
                                    val uris = ArrayList(chosen.map { it.uri })
                                    val share = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "video/*"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share videos"))
                                }) { Icon(Icons.Default.Share, "Share", tint = Color.White) }
                                IconButton(onClick = { deleteConfirmList = chosen }) {
                                    Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFEF4444))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showStreamDialog) {
        NetworkStreamDialog(
            settings = settings,
            onDismiss = { showStreamDialog = false },
            onPlay = { url, title, headers ->
                showStreamDialog = false
                onPlayStream(url, title, headers)
            }
        )
    }

    if (menuVideo != null) {
        val v = menuVideo!!
        AlertDialog(
            onDismissRequest = { menuVideo = null },
            containerColor = Color(0xFF181822),
            title = { Text(v.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { menuVideo = null; renameTarget = v }) {
                        Icon(Icons.Default.Edit, null, tint = Color(0xFF22D3EE)); Spacer(Modifier.width(10.dp))
                        Text("Rename", color = Color.White)
                    }
                    TextButton(onClick = {
                        menuVideo = null
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "video/*"
                            putExtra(Intent.EXTRA_STREAM, v.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(share, "Share video"))
                    }) {
                        Icon(Icons.Default.Share, null, tint = Color(0xFF22D3EE)); Spacer(Modifier.width(10.dp))
                        Text("Share", color = Color.White)
                    }
                    TextButton(onClick = { menuVideo = null; infoTarget = v }) {
                        Icon(Icons.Default.Info, null, tint = Color(0xFF22D3EE)); Spacer(Modifier.width(10.dp))
                        Text("Properties / Info", color = Color.White)
                    }
                    TextButton(onClick = { menuVideo = null; deleteConfirmList = listOf(v) }) {
                        Icon(Icons.Default.Delete, null, tint = Color(0xFFEF4444)); Spacer(Modifier.width(10.dp))
                        Text("Delete", color = Color(0xFFEF4444))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menuVideo = null }) { Text("Close") } }
        )
    }

    if (renameTarget != null) {
        val v = renameTarget!!
        var newName by remember(v.id) { mutableStateOf(v.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = Color(0xFF181822),
            title = { Text("Rename Video", color = Color.White) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(enabled = newName.isNotBlank(), onClick = {
                    onRenameVideo(v, newName)
                    renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    if (infoTarget != null) {
        val v = infoTarget!!
        AlertDialog(
            onDismissRequest = { infoTarget = null },
            containerColor = Color(0xFF181822),
            title = { Text("Video Properties", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("File: ${v.displayName}", color = Color.White, fontSize = 13.sp)
                    Text("Folder: ${v.folderPath}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                    Text("Resolution: ${if (v.width > 0) "${v.width} × ${v.height}" else "Unknown"}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                    Text("Size: ${formatBytes(v.sizeBytes)}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                    Text("Duration: ${formatMs(v.durationMs)}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                    Text("Type: ${v.mimeType}", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { infoTarget = null }) { Text("Close") } }
        )
    }

    if (deleteConfirmList != null) {
        val list = deleteConfirmList!!
        AlertDialog(
            onDismissRequest = { deleteConfirmList = null },
            containerColor = Color(0xFF181822),
            title = { Text("Delete ${list.size} ${if (list.size == 1) "video" else "videos"}?", color = Color.White) },
            text = { Text("This will permanently remove the selected file(s) from your device.", color = Color(0xFFA1A1AA)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                    onClick = {
                        onDeleteVideos(list)
                        deleteConfirmList = null
                        selectedVideoIds = emptySet()
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmList = null }) { Text("Cancel") } }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            settings = settings,
            onDismiss = { showSettingsDialog = false },
            onUpdate = onUpdateSettings,
            onRescan = { showSettingsDialog = false; onRefresh() },
            onReplayTutorial = { showSettingsDialog = false; manualTutorialStep = 0 },
            onViewTerms = { showSettingsDialog = false; showTermsViewer = true },
        )
    }

    if (!settings.termsAccepted || showTermsViewer) {
        TermsDialog(
            canDismiss = settings.termsAccepted,
            onAccept = {
                onUpdateSettings { it.copy(termsAccepted = true) }
                if (!settings.tutorialDone) manualTutorialStep = 0
            },
            onDismiss = { showTermsViewer = false },
        )
    } else if (!settings.tutorialDone || manualTutorialStep != null) {
        val step = manualTutorialStep ?: 0
        TutorialOverlay(
            step = step,
            onStepChange = { manualTutorialStep = it },
            onFinish = {
                manualTutorialStep = null
                onUpdateSettings { it.copy(tutorialDone = true) }
            },
            onSwitchTab = { targetTab -> selectedFolder = null; tab = targetTab }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoRow(
    video: VideoItem,
    savedPosMs: Long,
    isSelected: Boolean,
    selectMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val context = LocalContext.current
    val watchFrac = if (video.durationMs > 0 && savedPosMs > 1000) {
        (savedPosMs.toFloat() / video.durationMs).coerceIn(0f, 1f)
    } else 0f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) Color(0x2222D3EE) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectMode) {
            Checkbox(checked = isSelected, onCheckedChange = { onClick() })
        }
        Box(
            modifier = Modifier
                .width(118.dp)
                .height(68.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF181820))
        ) {
            Icon(
                Icons.Default.Movie,
                contentDescription = null,
                tint = Color(0xFF3F3F46),
                modifier = Modifier.align(Alignment.Center).size(26.dp)
            )
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(video.uri)
                    .decoderFactory(VideoFrameDecoder.Factory())
                    .videoFrameMillis(1500)
                    .crossfade(false)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Text(
                text = formatMs(video.durationMs),
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
            if (watchFrac > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(watchFrac)
                        .height(3.dp)
                        .background(Color(0xFF22D3EE))
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(video.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${if (video.height > 0) "${video.height}p · " else ""}${formatBytes(video.sizeBytes)}",
                color = Color(0xFFA1A1AA),
                fontSize = 12.sp
            )
        }
        if (!selectMode) {
            IconButton(onClick = onMoreClick) {
                Icon(Icons.Default.MoreVert, "More", tint = Color(0xFFA1A1AA))
            }
        }
    }
}

@Composable
private fun NetworkStreamDialog(
    settings: KinoSettings,
    onDismiss: () -> Unit,
    onPlay: (url: String, title: String, headers: Map<String, String>) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var userAgent by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF181822),
        titleContentColor = Color.White,
        title = { Text("Play Network / Tor Stream") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Supports HTTP/HTTPS, HLS (.m3u8), DASH (.mpd), RTSP, WebDAV, and .onion links (routed via Tor SOCKS5 ${settings.torHost}:${settings.torPort} when Orbot/Tor is running).",
                    color = Color(0xFFA1A1AA),
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Stream URL (http://, https://, .onion)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = userAgent,
                    onValueChange = { userAgent = it },
                    label = { Text("Optional User-Agent") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = referer,
                    onValueChange = { referer = it },
                    label = { Text("Optional Referer") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = url.isNotBlank(),
                onClick = {
                    val headers = buildMap {
                        if (userAgent.isNotBlank()) put("User-Agent", userAgent.trim())
                        if (referer.isNotBlank()) put("Referer", referer.trim())
                    }
                    onPlay(url.trim(), url.trim().substringAfterLast('/').ifBlank { "Network Stream" }, headers)
                }
            ) { Text("Play") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SettingsDialog(
    settings: KinoSettings,
    onDismiss: () -> Unit,
    onUpdate: ((KinoSettings) -> KinoSettings) -> Unit,
    onRescan: () -> Unit,
    onReplayTutorial: () -> Unit,
    onViewTerms: () -> Unit,
) {
    var host by remember(settings.torHost) { mutableStateOf(settings.torHost) }
    var port by remember(settings.torPort) { mutableStateOf(settings.torPort.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF181822),
        titleContentColor = Color.White,
        title = { Text("Kino Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Always route streams via Tor", color = Color.White, fontSize = 14.sp)
                    Switch(checked = settings.torEnabled, onCheckedChange = { v -> onUpdate { it.copy(torEnabled = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Auto-Tor for .onion links", color = Color.White, fontSize = 14.sp)
                    Switch(checked = settings.torAutoOnion, onCheckedChange = { v -> onUpdate { it.copy(torAutoOnion = v) } })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it; onUpdate { s -> s.copy(torHost = it) } },
                        label = { Text("SOCKS5 Host") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = {
                            port = it
                            it.toIntOrNull()?.let { p -> onUpdate { s -> s.copy(torPort = p) } }
                        },
                        label = { Text("Port") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Resume playback", color = Color.White, fontSize = 14.sp)
                    Switch(checked = settings.resumePlayback, onCheckedChange = { v -> onUpdate { it.copy(resumePlayback = v) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Background play", color = Color.White, fontSize = 14.sp)
                    Switch(checked = settings.backgroundPlay, onCheckedChange = { v -> onUpdate { it.copy(backgroundPlay = v) } })
                }
                TextButton(onClick = onRescan) { Text("Rescan Video Library") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onReplayTutorial) { Text("Replay Tutorial") }
                    TextButton(onClick = onViewTerms) { Text("Terms & Privacy") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

fun formatMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0)
    else String.format(Locale.US, "%.1f MB", mb)
}
