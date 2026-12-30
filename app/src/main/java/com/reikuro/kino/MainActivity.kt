package com.reikuro.kino

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import coil.Coil
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.reikuro.kino.data.SettingsStore
import com.reikuro.kino.download.VideoDownloadManager
import com.reikuro.kino.library.MediaRepository
import com.reikuro.kino.library.VideoFolder
import com.reikuro.kino.library.VideoItem
import com.reikuro.kino.player.AudioEffectsManager
import com.reikuro.kino.player.DataSourceFactoryProvider
import com.reikuro.kino.ui.LibraryScreen
import com.reikuro.kino.ui.PlayerScreen
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var settingsStore: SettingsStore
    private lateinit var repo: MediaRepository
    private lateinit var downloadManager: VideoDownloadManager
    private val effects = AudioEffectsManager()
    private var player: ExoPlayer? = null

    private var activeUri by mutableStateOf<String?>(null)
    private var activeTitle by mutableStateOf("")
    private var isInPip by mutableStateOf(false)
    private var bgPlayActive by mutableStateOf(false)
    private var videos by mutableStateOf<List<VideoItem>>(emptyList())
    private var folders by mutableStateOf<List<VideoFolder>>(emptyList())
    private var scanning by mutableStateOf(false)
    private var hasPermission by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (granted) scanLibrary()
    }

    private val intentSenderLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        scanLibrary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .components { add(VideoFrameDecoder.Factory()) }
                .crossfade(false)
                .build()
        )
        enableEdgeToEdge()
        settingsStore = SettingsStore(this)
        repo = MediaRepository(this)
        downloadManager = VideoDownloadManager(this) { scanLibrary() }
        hasPermission = checkStoragePermission()
        if (hasPermission) scanLibrary()
        handleIntent(intent)

        setContent {
            val settings by settingsStore.state.collectAsState()
            MaterialTheme(colorScheme = darkColorScheme()) {
                val uri = activeUri
                val p = player
                if (uri != null && p != null) {
                    PlayerScreen(
                        player = p,
                        title = activeTitle,
                        uriString = uri,
                        settings = settings,
                        effects = effects,
                        isInPip = isInPip,
                        bgPlayActive = bgPlayActive,
                        onToggleBgPlay = { bgPlayActive = !bgPlayActive },
                        onEnterPip = { enterPipMode() },
                        onBack = {
                            saveCurrentProgress()
                            bgPlayActive = false
                            p.stop()
                            p.release()
                            player = null
                            activeUri = null
                        }
                    )
                } else {
                    LibraryScreen(
                        videos = videos,
                        folders = folders,
                        scanning = scanning,
                        hasPermission = hasPermission,
                        settings = settings,
                        downloadManager = downloadManager,
                        appScope = lifecycleScope,
                        onRequestPermission = { requestStoragePermission() },
                        onRefresh = { scanLibrary() },
                        onPlayVideo = { v -> playUri(v.uri.toString(), v.title, emptyMap()) },
                        onPlayStream = { u, t, h -> playUri(u, t, h) },
                        onUpdateSettings = { settingsStore.update(it) },
                        onRenameVideo = { video, newName ->
                            lifecycleScope.launch {
                                runCatching {
                                    repo.renameVideo(video, newName)
                                    scanLibrary()
                                }.onFailure { e ->
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is android.app.RecoverableSecurityException) {
                                        val req = androidx.activity.result.IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                                        intentSenderLauncher.launch(req)
                                    }
                                }
                            }
                        },
                        onDeleteVideos = { list ->
                            lifecycleScope.launch {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    val pi = android.provider.MediaStore.createDeleteRequest(contentResolver, list.map { it.uri })
                                    val req = androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build()
                                    intentSenderLauncher.launch(req)
                                } else {
                                    runCatching {
                                        repo.deleteVideosDirect(list)
                                        scanLibrary()
                                    }.onFailure { e ->
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is android.app.RecoverableSecurityException) {
                                            val req = androidx.activity.result.IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                                            intentSenderLauncher.launch(req)
                                        }
                                    }
                                }
                            }
                        },
                        getSavedPos = { uri -> repo.getSavedPosition(uri) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action == Intent.ACTION_VIEW) {
            playUri(data.toString(), data.lastPathSegment ?: "Video", emptyMap())
        }
    }

    private fun playUri(uriString: String, title: String, headers: Map<String, String>) {
        val uri = Uri.parse(uriString)
        val settings = settingsStore.state.value
        val dsFactory = DataSourceFactoryProvider.create(this, settings, uri, headers)

        player?.release()
        val renderers = DefaultRenderersFactory(this).apply {
            setExtensionRendererMode(
                if (settings.preferSoftwareDecoder) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            setEnableDecoderFallback(true)
        }
        val exo = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .build()

        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()

        val startPos = if (settings.resumePlayback) repo.getSavedPosition(uriString) else 0L
        exo.setMediaItem(item, startPos)
        exo.prepare()
        exo.play()

        player = exo
        bgPlayActive = false
        activeUri = uriString
        activeTitle = title
    }

    private fun saveCurrentProgress() {
        val u = activeUri ?: return
        val p = player ?: return
        repo.savePosition(u, p.currentPosition, p.duration)
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPip = isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        saveCurrentProgress()
        val keepPlaying = bgPlayActive || isInPip
        if (!keepPlaying) {
            player?.pause()
        }
    }

    override fun onStop() {
        super.onStop()
        saveCurrentProgress()
        if (!bgPlayActive && !isInPip) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        saveCurrentProgress()
        effects.release()
        player?.release()
        super.onDestroy()
    }

    private fun checkStoragePermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestStoragePermission() {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        permissionLauncher.launch(perm)
    }

    private fun scanLibrary() {
        lifecycleScope.launch {
            scanning = true
            val list = repo.scanVideos()
            videos = list
            folders = repo.groupByFolder(list)
            scanning = false
        }
    }
}
