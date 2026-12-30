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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class DlStatus { QUEUED, DOWNLOADING, PAUSED, MUXING, SAVING, DONE, ERROR }

data class VideoDownloadJob(
    val key: String,
    val video: YtVideo,
    val qualityLabel: String,
    val isAudioOnly: Boolean = false,
    val status: DlStatus = DlStatus.QUEUED,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val error: String? = null,
    val savedUri: Uri? = null,
    val format: YtFormat? = null,
)

class VideoDownloadManager(
    private val context: Context,
    private val onLibraryUpdated: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(2) // 2 concurrent downloads to avoid googlevideo per-IP 403 rate limits
    private val _jobs = MutableStateFlow<List<VideoDownloadJob>>(emptyList())
    val jobs: StateFlow<List<VideoDownloadJob>> = _jobs.asStateFlow()

    private val activeTasks = ConcurrentHashMap<String, Job>()
    private val pausedFlags = ConcurrentHashMap<String, Boolean>()
    private val completedChunks = ConcurrentHashMap<String, MutableSet<Int>>()
    private val activeCalls = ConcurrentHashMap<String, MutableSet<okhttp3.Call>>()

    private fun cacheDir() = File(context.cacheDir, "kino-dl").apply { mkdirs() }

    private fun tempFiles(job: VideoDownloadJob, format: YtFormat): Triple<File, File, File> {
        val dir = cacheDir()
        val ext = if (format.isAudioOnly) "m4a" else "mp4"
        return Triple(
            File(dir, "${job.video.id}_${format.itag}_v.$ext"),
            File(dir, "${job.video.id}_${format.itag}_a.m4a"),
            File(dir, "${job.video.id}_${format.itag}_out.mp4"),
        )
    }

    fun enqueue(video: YtVideo, format: YtFormat, settings: KinoSettings) {
        val key = "${video.id}:${format.qualityLabel}"
        val existing = _jobs.value.find { it.key == key }
        if (existing != null && existing.status != DlStatus.ERROR && existing.status != DlStatus.PAUSED) return

        val totalEst = (if (format.contentLength > 0) format.contentLength else clenFromUrl(format.videoUrl)) +
            (if (format.audioUrl != null) (if (format.audioContentLength > 0) format.audioContentLength else clenFromUrl(format.audioUrl)) else 0L)

        val job = existing?.copy(status = DlStatus.QUEUED, error = null, speedBytesPerSec = 0L, format = format)
            ?: VideoDownloadJob(
                key = key,
                video = video,
                qualityLabel = format.qualityLabel,
                isAudioOnly = format.isAudioOnly,
                totalBytes = totalEst,
                format = format,
            )

        pausedFlags.remove(key)
        _jobs.value = listOf(job) + _jobs.value.filterNot { it.key == key }
        launchJob(job, format, settings)
    }

    private fun launchJob(job: VideoDownloadJob, format: YtFormat, settings: KinoSettings) {
        activeTasks[job.key]?.cancel()
        val task = scope.launch {
            semaphore.withPermit {
                if (pausedFlags[job.key] == true) return@withPermit
                runJob(job, format, settings)
            }
        }
        activeTasks[job.key] = task
    }

    fun pause(key: String) {
        pausedFlags[key] = true
        activeCalls[key]?.forEach { runCatching { it.cancel() } }
        activeTasks.remove(key)?.cancel()
        patch(key) { if (it.status == DlStatus.DOWNLOADING || it.status == DlStatus.QUEUED) it.copy(status = DlStatus.PAUSED, speedBytesPerSec = 0L) else it }
    }

    fun resume(key: String, settings: KinoSettings) {
        val job = _jobs.value.find { it.key == key } ?: return
        pausedFlags.remove(key)
        val fmt = job.format
        if (fmt != null) {
            patch(key) { it.copy(status = DlStatus.QUEUED, error = null, speedBytesPerSec = 0L) }
            launchJob(job, fmt, settings)
        } else {
            val h = job.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 720
            cancel(key)
            enqueueBatch(listOf(job.video), job.isAudioOnly, h, settings)
        }
    }

    fun cancel(key: String) {
        pausedFlags[key] = true
        activeCalls.remove(key)?.forEach { runCatching { it.cancel() } }
        activeTasks.remove(key)?.cancel()
        val job = _jobs.value.find { it.key == key }
        if (job?.format != null) {
            val (v, a, m) = tempFiles(job, job.format)
            v.delete(); a.delete(); m.delete()
        }
        completedChunks.remove("${key}:v")
        completedChunks.remove("${key}:a")
        pausedFlags.remove(key)
        _jobs.value = _jobs.value.filterNot { it.key == key }
    }

    fun pauseAll() {
        _jobs.value.filter { it.status == DlStatus.DOWNLOADING || it.status == DlStatus.QUEUED }.forEach { pause(it.key) }
    }

    fun resumeAll(settings: KinoSettings) {
        _jobs.value.filter { it.status == DlStatus.PAUSED || it.status == DlStatus.ERROR }.forEach { resume(it.key, settings) }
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
            pausedFlags.remove(key)
            _jobs.value = listOf(job) + _jobs.value.filterNot { it.key == key }
            val task = scope.launch {
                semaphore.withPermit {
                    if (pausedFlags[job.key] == true) return@withPermit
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
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (pausedFlags[job.key] != true) {
                            patch(job.key) { it.copy(status = DlStatus.ERROR, speedBytesPerSec = 0L, error = e.message?.take(160) ?: "Failed") }
                        }
                    }
                }
            }
            activeTasks[key] = task
        }
    }

    fun retry(job: VideoDownloadJob, settings: KinoSettings) {
        resume(job.key, settings)
    }

    fun clearFinished() {
        _jobs.value = _jobs.value.filter { it.status != DlStatus.DONE && it.status != DlStatus.ERROR }
    }

    private fun patch(key: String, fn: (VideoDownloadJob) -> VideoDownloadJob) {
        _jobs.value = _jobs.value.map { if (it.key == key) fn(it) else it }
    }

    private suspend fun runJob(job: VideoDownloadJob, format: YtFormat, settings: KinoSettings) {
        val (videoTmp, audioTmp, muxedTmp) = tempFiles(job, format)
        activeCalls[job.key] = Collections.newSetFromMap(ConcurrentHashMap())

        try {
            val client = DataSourceFactoryProvider.buildOkHttp(settings.torEnabled, settings.torHost, settings.torPort)
            patch(job.key) { it.copy(status = DlStatus.DOWNLOADING, error = null) }

            val targetHeight = format.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 720
            var activeFormat = format

            try {
                downloadBoth(job, activeFormat, client, videoTmp, audioTmp)
            } catch (ce: CancellationException) {
                throw ce
            } catch (primaryErr: Throwable) {
                if (pausedFlags[job.key] == true) return
                // Refresh format URLs once (fresh visitorData + VISIONOS stream) before mirror fallback
                val refreshed = runCatching {
                    YouTubeClient.getFormats(job.video.id).firstOrNull {
                        it.isAudioOnly == activeFormat.isAudioOnly && it.qualityLabel == activeFormat.qualityLabel
                    }
                }.getOrNull()
                if (refreshed != null && refreshed.videoUrl != activeFormat.videoUrl) {
                    activeFormat = refreshed
                    completedChunks.remove("${job.key}:v")
                    completedChunks.remove("${job.key}:a")
                    runCatching { downloadBoth(job, activeFormat, client, videoTmp, audioTmp) }
                        .onFailure {
                            val mirrorFmt = fetchMirrorFormat(client, job.video.id, activeFormat.isAudioOnly, targetHeight)
                            if (mirrorFmt != null) {
                                activeFormat = mirrorFmt
                                completedChunks.remove("${job.key}:v")
                                completedChunks.remove("${job.key}:a")
                                downloadBoth(job, activeFormat, client, videoTmp, audioTmp)
                            } else {
                                throw RuntimeException("${activeFormat.clientName}: ${it.message}", it)
                            }
                        }
                } else {
                    val mirrorFmt = fetchMirrorFormat(client, job.video.id, activeFormat.isAudioOnly, targetHeight)
                    if (mirrorFmt != null) {
                        activeFormat = mirrorFmt
                        completedChunks.remove("${job.key}:v")
                        completedChunks.remove("${job.key}:a")
                        downloadBoth(job, activeFormat, client, videoTmp, audioTmp)
                    } else {
                        throw RuntimeException("${activeFormat.clientName}: ${primaryErr.message}", primaryErr)
                    }
                }
            }

            if (pausedFlags[job.key] == true) return

            val finalFile: File = if (activeFormat.audioUrl != null) {
                patch(job.key) { it.copy(status = DlStatus.MUXING, progress = 0.97f, speedBytesPerSec = 0L) }
                muxMp4(videoTmp, audioTmp, muxedTmp)
                muxedTmp
            } else {
                videoTmp
            }

            patch(job.key) { it.copy(status = DlStatus.SAVING, progress = 0.99f, speedBytesPerSec = 0L) }
            val savedUri = if (activeFormat.isAudioOnly) {
                saveAudioToLibrary(finalFile, "${sanitize(job.video.title)}.m4a")
            } else {
                saveVideoToGallery(finalFile, "${sanitize(job.video.title)} [${activeFormat.qualityLabel}].mp4")
            }
            patch(job.key) { it.copy(status = DlStatus.DONE, progress = 1f, speedBytesPerSec = 0L, savedUri = savedUri) }
            videoTmp.delete(); audioTmp.delete(); muxedTmp.delete()
            completedChunks.remove("${job.key}:v")
            completedChunks.remove("${job.key}:a")
            onLibraryUpdated()
        } catch (ce: CancellationException) {
            if (pausedFlags[job.key] == true) {
                patch(job.key) { it.copy(status = DlStatus.PAUSED, speedBytesPerSec = 0L) }
            }
        } catch (e: Throwable) {
            if (pausedFlags[job.key] == true) {
                patch(job.key) { it.copy(status = DlStatus.PAUSED, speedBytesPerSec = 0L) }
            } else {
                patch(job.key) { it.copy(status = DlStatus.ERROR, speedBytesPerSec = 0L, error = e.message?.take(160) ?: "Download failed") }
            }
        } finally {
            activeCalls.remove(job.key)
            activeTasks.remove(job.key)
        }
    }

    private suspend fun downloadBoth(job: VideoDownloadJob, format: YtFormat, client: OkHttpClient, videoTmp: File, audioTmp: File) = coroutineScope {
        val hasAudio = format.audioUrl != null
        val vidTotal = (if (format.contentLength > 0) format.contentLength else clenFromUrl(format.videoUrl)).coerceAtLeast(1L)
        val audTotal = if (hasAudio) (if (format.audioContentLength > 0) format.audioContentLength else clenFromUrl(format.audioUrl!!)).coerceAtLeast(1L) else 0L
        val combinedTotal = (vidTotal + audTotal).coerceAtLeast(1L)

        val vidBytes = AtomicLong(0L)
        val audBytes = AtomicLong(0L)
        val lastEmitTime = AtomicLong(System.currentTimeMillis())
        val lastEmitBytes = AtomicLong(0L)

        patch(job.key) { it.copy(totalBytes = combinedTotal) }

        fun report() {
            val now = System.currentTimeMillis()
            val prevT = lastEmitTime.get()
            if (now - prevT >= 200 && lastEmitTime.compareAndSet(prevT, now)) {
                val curBytes = vidBytes.get() + audBytes.get()
                val prevB = lastEmitBytes.getAndSet(curBytes)
                val dtSec = ((now - prevT) / 1000.0).coerceAtLeast(0.1)
                val speed = ((curBytes - prevB).coerceAtLeast(0L) / dtSec).toLong()
                val p = (curBytes.toFloat() / combinedTotal).coerceIn(0f, 0.96f)
                patch(job.key) { it.copy(progress = p, downloadedBytes = curBytes, totalBytes = combinedTotal, speedBytesPerSec = speed) }
            }
        }

        downloadFileParallel(job.key, "v", client, format.videoUrl, format.userAgent, format.contentLength, videoTmp) { bytes ->
            vidBytes.set(bytes)
            report()
        }
        if (hasAudio) {
            downloadFileParallel(job.key, "a", client, format.audioUrl!!, format.audioUserAgent ?: format.userAgent, format.audioContentLength, audioTmp) { bytes ->
                audBytes.set(bytes)
                report()
            }
        }
        patch(job.key) { it.copy(progress = 0.96f, downloadedBytes = combinedTotal, totalBytes = combinedTotal) }
    }

    /**
     * Multi-connection parallel byte-range downloader (IDM-style) writing directly to RandomAccessFile.
     * Tracks completed 2 MB chunks so Pause/Resume picks up right where it left off.
     */
    private suspend fun downloadFileParallel(
        jobKey: String,
        trackTag: String,
        client: OkHttpClient,
        url: String,
        userAgent: String,
        knownSize: Long,
        dest: File,
        onBytes: (Long) -> Unit,
    ) {
        val total = if (knownSize > 0) knownSize else clenFromUrl(url)
        val isGooglevideo = url.contains("googlevideo.com")
        val chunkSize = 2L * 1024 * 1024
        val parallelWorkers = 3

        if (!isGooglevideo || total <= chunkSize) {
            downloadFileSingle(jobKey, client, url, userAgent, total, dest, onBytes)
            return
        }

        val chunkKey = "$jobKey:$trackTag"
        val doneSet = completedChunks.getOrPut(chunkKey) { Collections.newSetFromMap(ConcurrentHashMap()) }
        if (!dest.exists() || dest.length() != total) {
            doneSet.clear()
            dest.delete()
            RandomAccessFile(dest, "rw").use { it.setLength(total) }
        }

        val sep = if (url.contains("?")) "&" else "?"
        val chunkCount = ((total + chunkSize - 1) / chunkSize).toInt()
        val alreadyDoneBytes = doneSet.sumOf { idx ->
            val s = idx * chunkSize
            val e = minOf(total - 1, s + chunkSize - 1)
            (e - s + 1)
        }
        val nextIdx = AtomicInteger(0)
        val totalBytes = AtomicLong(alreadyDoneBytes)
        val failed = AtomicInteger(0)
        var firstErr: Throwable? = null
        onBytes(alreadyDoneBytes)

        try {
            coroutineScope {
                val workers = (0 until minOf(parallelWorkers, chunkCount)).map {
                    async(Dispatchers.IO) {
                        val buf = ByteArray(65536) // 64 KB buffer
                        while (failed.get() == 0 && pausedFlags[jobKey] != true) {
                            val idx = nextIdx.getAndIncrement()
                            if (idx >= chunkCount) break
                            if (doneSet.contains(idx)) continue
                            val start = idx * chunkSize
                            val end = minOf(total - 1, start + chunkSize - 1)
                            val chunkUrl = if (url.contains("range=")) url else "${url}${sep}range=$start-$end"

                            var ok = false
                            var lastEx: Throwable? = null
                            for (attempt in 0..1) {
                                if (pausedFlags[jobKey] == true) throw CancellationException("Paused")
                                try {
                                    val req = Request.Builder()
                                        .url(chunkUrl)
                                        .header("User-Agent", userAgent)
                                        .header("Origin", "https://www.youtube.com")
                                        .header("Referer", "https://www.youtube.com/")
                                        .build()
                                    val call = client.newCall(req)
                                    activeCalls[jobKey]?.add(call)
                                    try {
                                        call.execute().use { resp ->
                                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                            val body = resp.body ?: error("Empty chunk")
                                            var pos = start
                                            var writtenThisAttempt = 0L
                                            RandomAccessFile(dest, "rw").use { raf ->
                                                raf.seek(start)
                                                body.byteStream().use { input ->
                                                    while (true) {
                                                        if (pausedFlags[jobKey] == true) throw CancellationException("Paused")
                                                        val n = input.read(buf)
                                                        if (n <= 0) break
                                                        raf.write(buf, 0, n)
                                                        pos += n
                                                        writtenThisAttempt += n
                                                        onBytes(totalBytes.addAndGet(n.toLong()))
                                                    }
                                                }
                                            }
                                            if (pos - start < (end - start + 1)) {
                                                totalBytes.addAndGet(-writtenThisAttempt)
                                                error("Short chunk at $idx")
                                            }
                                        }
                                    } finally {
                                        activeCalls[jobKey]?.remove(call)
                                    }
                                    doneSet.add(idx)
                                    ok = true
                                    break
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Throwable) {
                                    lastEx = e
                                }
                            }
                            if (!ok) {
                                failed.set(1)
                                if (firstErr == null) firstErr = lastEx
                                break
                            }
                        }
                    }
                }
                workers.awaitAll()
            }
            if (pausedFlags[jobKey] == true) throw CancellationException("Paused")
            if (failed.get() != 0) throw (firstErr ?: error("Parallel download failed"))
            if (!dest.exists() || dest.length() < 4096) error("Downloaded file is empty")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            if (pausedFlags[jobKey] == true) throw CancellationException("Paused")
            doneSet.clear()
            downloadFileSingle(jobKey, client, url, userAgent, total, dest, onBytes)
        }
    }

    private fun downloadFileSingle(
        jobKey: String,
        client: OkHttpClient,
        url: String,
        userAgent: String,
        knownSize: Long,
        dest: File,
        onBytes: (Long) -> Unit,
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
        val call = client.newCall(req)
        activeCalls[jobKey]?.add(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("Empty stream")
                var readSum = 0L
                val buf = ByteArray(65536)
                FileOutputStream(dest).use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            if (pausedFlags[jobKey] == true) throw CancellationException("Paused")
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readSum += n
                            onBytes(readSum)
                        }
                    }
                }
            }
        } finally {
            activeCalls[jobKey]?.remove(call)
        }
        if (!dest.exists() || dest.length() < 4096) error("Downloaded file is empty")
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
                            itag = 140, qualityLabel = "Audio M4A", mimeType = "audio/mp4",
                            videoUrl = bestAudioUrl, audioUrl = null, audioUserAgent = null,
                            userAgent = "Mozilla/5.0", contentLength = 0L, isMuxed = true, isAudioOnly = true, clientName = "Invidious",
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
                                qualityLabel = label, mimeType = "video/mp4",
                                videoUrl = full, audioUrl = null, audioUserAgent = null,
                                userAgent = "Mozilla/5.0", contentLength = 0L, isMuxed = true, clientName = "Invidious",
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
                                    itag = 140, qualityLabel = "Audio M4A", mimeType = "audio/mp4",
                                    videoUrl = u, audioUrl = null, audioUserAgent = null,
                                    userAgent = "Mozilla/5.0", contentLength = f.optLong("contentLength", 0L),
                                    isMuxed = true, isAudioOnly = true, clientName = "Piped",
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
                                    itag = 18, qualityLabel = label, mimeType = "video/mp4",
                                    videoUrl = u, audioUrl = null, audioUserAgent = null,
                                    userAgent = "Mozilla/5.0", contentLength = f.optLong("contentLength", 0L),
                                    isMuxed = true, clientName = "Piped",
                                )
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return null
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
