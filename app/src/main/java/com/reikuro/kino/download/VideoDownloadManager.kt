package com.reikuro.kino.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.reikuro.kino.data.KinoSettings
import com.reikuro.kino.player.DataSourceFactoryProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

enum class DlStatus { QUEUED, DOWNLOADING, MUXING, SAVING, DONE, ERROR }

data class VideoDownloadJob(
    val key: String,
    val video: YtVideo,
    val qualityLabel: String,
    val isAudioOnly: Boolean = false,
    val status: DlStatus = DlStatus.QUEUED,
    val progress: Float = 0f,
    val error: String? = null,
    val savedUri: Uri? = null,
    val format: YtFormat? = null,
)

class VideoDownloadManager(
    private val context: Context,
    private val onLibraryUpdated: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(3) // 3 concurrent downloads
    private val _jobs = MutableStateFlow<List<VideoDownloadJob>>(emptyList())
    val jobs: StateFlow<List<VideoDownloadJob>> = _jobs.asStateFlow()

    fun enqueue(video: YtVideo, format: YtFormat, settings: KinoSettings) {
        val key = "${video.id}:${format.qualityLabel}"
        val existing = _jobs.value.find { it.key == key && it.status != DlStatus.ERROR }
        if (existing != null) return

        val job = VideoDownloadJob(
            key = key,
            video = video,
            qualityLabel = format.qualityLabel,
            isAudioOnly = format.isAudioOnly,
            format = format,
        )
        _jobs.value = listOf(job) + _jobs.value.filterNot { it.key == key }

        scope.launch {
            semaphore.withPermit {
                runJob(job, format, settings)
            }
        }
    }

    fun enqueueBatch(videos: List<YtVideo>, preferAudio: Boolean, preferredHeight: Int, settings: KinoSettings) {
        videos.forEach { video ->
            val key = "${video.id}:${if (preferAudio) "Audio" else "${preferredHeight}p"}"
            if (_jobs.value.any { it.key == key && it.status != DlStatus.ERROR }) return@forEach
            val job = VideoDownloadJob(
                key = key,
                video = video,
                qualityLabel = if (preferAudio) "Audio M4A" else "${preferredHeight}p",
                isAudioOnly = preferAudio,
            )
            _jobs.value = listOf(job) + _jobs.value.filterNot { it.key == key }
            scope.launch {
                semaphore.withPermit {
                    try {
                        val formats = YouTubeClient.getFormats(video.id)
                        val picked = if (preferAudio) {
                            formats.firstOrNull { it.isAudioOnly }
                        } else {
                            formats.filter { !it.isAudioOnly }.minByOrNull {
                                val h = it.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 360
                                kotlin.math.abs(h - preferredHeight)
                            } ?: formats.firstOrNull()
                        } ?: error("No matching format")
                        patch(job.key) { it.copy(qualityLabel = picked.qualityLabel, format = picked) }
                        runJob(job.copy(qualityLabel = picked.qualityLabel), picked, settings)
                    } catch (e: Throwable) {
                        patch(job.key) { it.copy(status = DlStatus.ERROR, error = e.message?.take(160) ?: "Failed") }
                    }
                }
            }
        }
    }

    fun retry(job: VideoDownloadJob, settings: KinoSettings) {
        val fmt = job.format
        if (fmt != null) {
            _jobs.value = _jobs.value.filterNot { it.key == job.key }
            enqueue(job.video, fmt, settings)
        } else {
            _jobs.value = _jobs.value.filterNot { it.key == job.key }
            val h = job.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 720
            enqueueBatch(listOf(job.video), job.isAudioOnly, h, settings)
        }
    }

    fun clearFinished() {
        _jobs.value = _jobs.value.filter { it.status != DlStatus.DONE && it.status != DlStatus.ERROR }
    }

    private fun patch(key: String, fn: (VideoDownloadJob) -> VideoDownloadJob) {
        _jobs.value = _jobs.value.map { if (it.key == key) fn(it) else it }
    }

    private fun runJob(job: VideoDownloadJob, format: YtFormat, settings: KinoSettings) {
        val cacheDir = File(context.cacheDir, "kino-dl").apply { mkdirs() }
        val ext = if (format.isAudioOnly) "m4a" else "mp4"
        val videoTmp = File(cacheDir, "${job.video.id}_${format.itag}_v.$ext")
        val audioTmp = File(cacheDir, "${job.video.id}_${format.itag}_a.m4a")
        val muxedTmp = File(cacheDir, "${job.video.id}_${format.itag}_out.mp4")

        try {
            val client = DataSourceFactoryProvider.buildOkHttp(settings.torEnabled, settings.torHost, settings.torPort)
            patch(job.key) { it.copy(status = DlStatus.DOWNLOADING, progress = 0f, error = null) }

            val targetHeight = format.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 720
            var activeFormat = format

            try {
                downloadBoth(job, activeFormat, client, videoTmp, audioTmp)
            } catch (primaryErr: Throwable) {
                // If direct YouTube URL returned 403, fall back to Invidious (?local=true) / Piped mirrors
                val mirrorFmt = fetchMirrorFormat(client, job.video.id, activeFormat.isAudioOnly, targetHeight)
                if (mirrorFmt != null) {
                    activeFormat = mirrorFmt
                    downloadBoth(job, activeFormat, client, videoTmp, audioTmp)
                } else {
                    throw RuntimeException("${activeFormat.clientName}: ${primaryErr.message}", primaryErr)
                }
            }

            val finalFile: File = if (activeFormat.audioUrl != null) {
                patch(job.key) { it.copy(status = DlStatus.MUXING, progress = 0.96f) }
                muxMp4(videoTmp, audioTmp, muxedTmp)
                muxedTmp
            } else {
                videoTmp
            }

            patch(job.key) { it.copy(status = DlStatus.SAVING, progress = 0.99f) }
            val savedUri = if (activeFormat.isAudioOnly) {
                saveAudioToLibrary(finalFile, "${sanitize(job.video.title)}.m4a")
            } else {
                saveVideoToGallery(finalFile, "${sanitize(job.video.title)} [${activeFormat.qualityLabel}].mp4")
            }
            patch(job.key) { it.copy(status = DlStatus.DONE, progress = 1f, savedUri = savedUri) }
            onLibraryUpdated()
        } catch (e: Throwable) {
            patch(job.key) { it.copy(status = DlStatus.ERROR, error = e.message?.take(160) ?: "Download failed") }
        } finally {
            videoTmp.delete()
            audioTmp.delete()
            muxedTmp.delete()
        }
    }

    private fun downloadBoth(job: VideoDownloadJob, format: YtFormat, client: OkHttpClient, videoTmp: File, audioTmp: File) {
        downloadFile(client, format.videoUrl, format.userAgent, format.contentLength, videoTmp) { p ->
            val weight = if (format.audioUrl != null) 0.8f else 1.0f
            patch(job.key) { it.copy(progress = p * weight) }
        }
        if (format.audioUrl != null) {
            downloadFile(client, format.audioUrl, format.audioUserAgent ?: format.userAgent, format.audioContentLength, audioTmp) { p ->
                patch(job.key) { it.copy(progress = 0.8f + p * 0.15f) }
            }
        }
    }

    private fun fetchMirrorFormat(client: OkHttpClient, videoId: String, audioOnly: Boolean, targetHeight: Int): YtFormat? {
        val invidious = listOf(
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://yewtu.be",
            "https://invidious.f5.si",
            "https://invidious.tiekoetter.com",
            "https://iv.melmac.space",
        ).shuffled()

        // Try Invidious (?local=true) first, then Piped
        for (base in invidious) {
            try {
                val req = Request.Builder().url("$base/api/v1/videos/$videoId?local=true").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val root = org.json.JSONObject(resp.body?.string() ?: "{}")
                    val adaptive = root.optJSONArray("adaptiveFormats") ?: org.json.JSONArray()
                    val muxed = root.optJSONArray("formatStreams") ?: org.json.JSONArray()

                    var bestAudioUrl: String? = null
                    var bestAudioBr = -1
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.optJSONObject(i) ?: continue
                        val t = f.optString("type")
                        val u = f.optString("url")
                        if (u.isNotBlank() && t.startsWith("audio/mp4")) {
                            val br = f.optString("bitrate", "0").toIntOrNull() ?: 0
                            if (br > bestAudioBr) {
                                bestAudioBr = br
                                bestAudioUrl = if (u.startsWith("http")) u else "$base$u"
                            }
                        }
                    }

                    if (audioOnly && bestAudioUrl != null) {
                        return YtFormat(
                            itag = 140,
                            qualityLabel = "Audio M4A",
                            mimeType = "audio/mp4",
                            videoUrl = bestAudioUrl,
                            audioUrl = null,
                            audioUserAgent = null,
                            userAgent = "Mozilla/5.0",
                            contentLength = 0L,
                            isMuxed = true,
                            isAudioOnly = true,
                        )
                    }

                    for (i in 0 until muxed.length()) {
                        val f = muxed.optJSONObject(i) ?: continue
                        val u = f.optString("url")
                        if (u.isNotBlank()) {
                            val full = if (u.startsWith("http")) u else "$base$u"
                            val label = f.optString("qualityLabel").ifBlank { "360p" }
                            return YtFormat(
                                itag = f.optString("itag", "18").toIntOrNull() ?: 18,
                                qualityLabel = label,
                                mimeType = "video/mp4",
                                videoUrl = full,
                                audioUrl = null,
                                audioUserAgent = null,
                                userAgent = "Mozilla/5.0",
                                contentLength = 0L,
                                isMuxed = true,
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        val piped = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee",
            "https://pipedapi.ducks.party",
            "https://pipedapi.adminforge.de",
            "https://pipedapi.owo.si",
        ).shuffled()

        for (base in piped) {
            try {
                val req = Request.Builder().url("$base/streams/$videoId").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val root = org.json.JSONObject(resp.body?.string() ?: "{}")
                    if (audioOnly) {
                        val auds = root.optJSONArray("audioStreams") ?: org.json.JSONArray()
                        for (i in 0 until auds.length()) {
                            val f = auds.optJSONObject(i) ?: continue
                            val u = f.optString("url")
                            if (u.isNotBlank() && f.optString("mimeType").contains("mp4")) {
                                return YtFormat(
                                    itag = 140,
                                    qualityLabel = "Audio M4A",
                                    mimeType = "audio/mp4",
                                    videoUrl = u,
                                    audioUrl = null,
                                    audioUserAgent = null,
                                    userAgent = "Mozilla/5.0",
                                    contentLength = f.optLong("contentLength", 0L),
                                    isMuxed = true,
                                    isAudioOnly = true,
                                )
                            }
                        }
                    } else {
                        val vids = root.optJSONArray("videoStreams") ?: org.json.JSONArray()
                        for (i in 0 until vids.length()) {
                            val f = vids.optJSONObject(i) ?: continue
                            val u = f.optString("url")
                            if (u.isNotBlank() && !f.optBoolean("videoOnly", true)) {
                                val label = f.optString("quality").ifBlank { "360p" }
                                return YtFormat(
                                    itag = 18,
                                    qualityLabel = label,
                                    mimeType = "video/mp4",
                                    videoUrl = u,
                                    audioUrl = null,
                                    audioUserAgent = null,
                                    userAgent = "Mozilla/5.0",
                                    contentLength = f.optLong("contentLength", 0L),
                                    isMuxed = true,
                                )
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun downloadFile(
        client: OkHttpClient,
        url: String,
        userAgent: String,
        knownSize: Long,
        dest: File,
        onProgress: (Float) -> Unit,
    ) {
        dest.delete()
        val total = if (knownSize > 0) knownSize else clenFromUrl(url)
        val finalUrl = if (total > 0 && url.contains("googlevideo.com") && !url.contains("range=")) {
            val sep = if (url.contains("?")) "&" else "?"
            "${url}${sep}range=0-${total - 1}"
        } else {
            url
        }
        val req = Request.Builder()
            .url(finalUrl)
            .header("User-Agent", userAgent)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Empty stream")
            val len = if (body.contentLength() > 0) body.contentLength() else total
            var readSum = 0L
            val buf = ByteArray(16384)
            FileOutputStream(dest).use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readSum += n
                        if (len > 0) onProgress((readSum.toFloat() / len).coerceIn(0f, 1f))
                    }
                }
            }
        }
        if (!dest.exists() || dest.length() < 4096) error("Downloaded file is empty")
    }

    private fun muxMp4(videoFile: File, audioFile: File, outFile: File) {
        outFile.delete()
        val videoEx = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
        val audioEx = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val vSrc = selectTrack(videoEx, "video/")
            val aSrc = selectTrack(audioEx, "audio/")
            val vOut = if (vSrc >= 0) muxer.addTrack(videoEx.getTrackFormat(vSrc)) else -1
            val aOut = if (aSrc >= 0) muxer.addTrack(audioEx.getTrackFormat(aSrc)) else -1
            muxer.start()
            val buf = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            if (vSrc >= 0 && vOut >= 0) copyTrack(videoEx, muxer, vOut, buf, info)
            if (aSrc >= 0 && aOut >= 0) copyTrack(audioEx, muxer, aOut, buf, info)
            muxer.stop()
        } finally {
            videoEx.release()
            audioEx.release()
            muxer.release()
        }
    }

    private fun selectTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) {
                ex.selectTrack(i)
                return i
            }
        }
        return -1
    }

    private fun copyTrack(ex: MediaExtractor, muxer: MediaMuxer, trackIdx: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        while (true) {
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = ex.sampleTime
            info.flags = ex.sampleFlags
            muxer.writeSampleData(trackIdx, buf, info)
            ex.advance()
        }
    }

    private fun saveVideoToGallery(file: File, fileName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Kino")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create MediaStore video entry")
        context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        return uri
    }

    private fun saveAudioToLibrary(file: File, fileName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Kino")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create MediaStore audio entry")
        context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        return uri
    }

    private fun clenFromUrl(url: String): Long =
        Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "").replace(Regex("\\s+"), " ").trim().take(80).ifBlank { "KinoMedia" }
}
