package com.reikuro.kino.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class YtVideo(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String = "",
    val durationText: String = "",
    val thumbnail: String = "",
)

data class YtFormat(
    val itag: Int,
    val qualityLabel: String,
    val mimeType: String,
    val videoUrl: String,
    val audioUrl: String?,
    val audioUserAgent: String?,
    val userAgent: String,
    val contentLength: Long,
    val isMuxed: Boolean,
    val isAudioOnly: Boolean = false,
)

object YouTubeClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private data class ClientProfile(
        val name: String,
        val version: String,
        val userAgent: String,
        val extra: JSONObject = JSONObject(),
    )

    // VISIONOS gives plain googlevideo URLs that download full files in byte ranges without PO tokens.
    private val CLIENTS = listOf(
        ClientProfile(
            name = "VISIONOS",
            version = "0.1",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        ),
        ClientProfile(
            name = "ANDROID_VR",
            version = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            extra = JSONObject().put("androidSdkVersion", 32).put("deviceMake", "Oculus").put("deviceModel", "Quest 3"),
        ),
        ClientProfile(
            name = "IOS",
            version = "20.11.6",
            userAgent = "com.google.ios.youtube/20.11.6 (iPhone10,4; U; CPU iOS 16_7_7 like Mac OS X)",
            extra = JSONObject().put("deviceModel", "iPhone10,4"),
        ),
        ClientProfile(
            name = "ANDROID",
            version = "20.10.38",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            extra = JSONObject().put("androidSdkVersion", 34),
        ),
    )

    suspend fun search(query: String): List<YtVideo> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")))
            put("query", query.trim())
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("YouTube search failed (${resp.code})")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val out = mutableListOf<YtVideo>()
            collectVideos(root, out, fallbackChannel = "", fallbackChannelId = "")
            out.distinctBy { it.id }.take(30)
        }
    }

    suspend fun getChannelVideos(channelId: String, channelNameHint: String = ""): Pair<String, List<YtVideo>> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")))
            put("browseId", channelId)
            put("params", "EgZ2aWRlb3PyBgQKAjoA") // Videos tab
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Channel load failed (${resp.code})")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val title = root.optJSONObject("metadata")
                ?.optJSONObject("channelMetadataRenderer")
                ?.optString("title")
                ?.takeIf { it.isNotBlank() }
                ?: channelNameHint.ifBlank { "Channel" }
            val out = mutableListOf<YtVideo>()
            collectVideos(root, out, fallbackChannel = title, fallbackChannelId = channelId)
            title to out.distinctBy { it.id }.take(40)
        }
    }

    suspend fun getPlaylistVideos(playlistId: String): Pair<String, List<YtVideo>> = withContext(Dispatchers.IO) {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")))
            put("browseId", browseId)
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Playlist load failed (${resp.code})")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val title = root.optJSONObject("metadata")
                ?.optJSONObject("playlistMetadataRenderer")
                ?.optString("title")
                ?.takeIf { it.isNotBlank() }
                ?: "YouTube Playlist"
            val out = mutableListOf<YtVideo>()
            collectVideos(root, out, fallbackChannel = "", fallbackChannelId = "")
            title to out.distinctBy { it.id }.take(60)
        }
    }

    private fun collectVideos(node: Any?, out: MutableList<YtVideo>, fallbackChannel: String, fallbackChannelId: String) {
        when (node) {
            is JSONObject -> {
                val renderer = node.optJSONObject("videoRenderer")
                    ?: node.optJSONObject("gridVideoRenderer")
                    ?: node.optJSONObject("playlistVideoRenderer")
                if (renderer != null) {
                    val id = renderer.optString("videoId")
                    if (id.isNotBlank()) {
                        val title = extractText(renderer.optJSONObject("title"))
                        val ownerObj = renderer.optJSONObject("ownerText") ?: renderer.optJSONObject("shortBylineText")
                        val channel = extractText(ownerObj).ifBlank { fallbackChannel.ifBlank { "YouTube" } }
                        val channelId = extractBrowseId(ownerObj).ifBlank { fallbackChannelId }
                        val dur = extractText(renderer.optJSONObject("lengthText"))
                        if (title.isNotBlank()) {
                            out += YtVideo(
                                id = id,
                                title = title,
                                channel = channel,
                                channelId = channelId,
                                durationText = dur,
                                thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                            )
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    collectVideos(node.opt(keys.next()), out, fallbackChannel, fallbackChannelId)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectVideos(node.opt(i), out, fallbackChannel, fallbackChannelId)
                }
            }
        }
    }

    private fun extractBrowseId(obj: JSONObject?): String {
        val runs = obj?.optJSONArray("runs") ?: return ""
        return runs.optJSONObject(0)
            ?.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId")
            ?: ""
    }

    private fun extractText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text") ?: "")
        }
        return sb.toString()
    }

    suspend fun getFormats(videoId: String): List<YtFormat> = withContext(Dispatchers.IO) {
        var lastError = "No playable formats found"
        for (client in CLIENTS) {
            try {
                val formats = fetchPlayerFormats(videoId, client)
                if (formats.isNotEmpty()) return@withContext formats
            } catch (e: Throwable) {
                lastError = e.message ?: lastError
            }
        }
        error(lastError)
    }

    private fun fetchPlayerFormats(videoId: String, profile: ClientProfile): List<YtFormat> {
        val clientObj = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            val keys = profile.extra.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, profile.extra.get(k))
            }
        }
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", clientObj))
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val status = root.optJSONObject("playabilityStatus")?.optString("status")
            if (status != null && status != "OK") {
                val reason = root.optJSONObject("playabilityStatus")?.optString("reason") ?: status
                error(reason)
            }
            val sd = root.optJSONObject("streamingData") ?: error("No streamingData")
            val muxedArr = sd.optJSONArray("formats") ?: JSONArray()
            val adaptiveArr = sd.optJSONArray("adaptiveFormats") ?: JSONArray()

            // Collect audio-only M4A formats
            val audioList = mutableListOf<Pair<Int, YtFormat>>()
            for (i in 0 until adaptiveArr.length()) {
                val f = adaptiveArr.optJSONObject(i) ?: continue
                val mime = f.optString("mimeType")
                val url = f.optString("url")
                if (url.isNotBlank() && mime.startsWith("audio/mp4")) {
                    val br = f.optInt("bitrate", 0)
                    val kbps = (br / 1000).coerceAtLeast(64)
                    audioList += br to YtFormat(
                        itag = f.optInt("itag"),
                        qualityLabel = "Audio ${kbps}kbps",
                        mimeType = mime,
                        videoUrl = url,
                        audioUrl = null,
                        audioUserAgent = null,
                        userAgent = profile.userAgent,
                        contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L,
                        isMuxed = true,
                        isAudioOnly = true,
                    )
                }
            }
            val sortedAudio = audioList.sortedByDescending { it.first }.map { it.second }
            val bestAudio = sortedAudio.firstOrNull()

            val videoList = mutableListOf<YtFormat>()
            for (i in 0 until muxedArr.length()) {
                val f = muxedArr.optJSONObject(i) ?: continue
                val url = f.optString("url")
                if (url.isBlank()) continue
                val label = f.optString("qualityLabel").ifBlank { "${f.optInt("height", 360)}p" }
                videoList += YtFormat(
                    itag = f.optInt("itag"),
                    qualityLabel = label,
                    mimeType = f.optString("mimeType", "video/mp4"),
                    videoUrl = url,
                    audioUrl = null,
                    audioUserAgent = null,
                    userAgent = profile.userAgent,
                    contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L,
                    isMuxed = true,
                )
            }

            if (bestAudio != null) {
                val seenLabels = videoList.map { it.qualityLabel }.toMutableSet()
                for (i in 0 until adaptiveArr.length()) {
                    val f = adaptiveArr.optJSONObject(i) ?: continue
                    val url = f.optString("url")
                    val mime = f.optString("mimeType")
                    if (url.isBlank() || !mime.startsWith("video/mp4")) continue
                    val label = f.optString("qualityLabel").ifBlank { "${f.optInt("height", 0)}p" }
                    if (label == "0p" || !seenLabels.add(label)) continue
                    videoList += YtFormat(
                        itag = f.optInt("itag"),
                        qualityLabel = label,
                        mimeType = mime,
                        videoUrl = url,
                        audioUrl = bestAudio.videoUrl,
                        audioUserAgent = bestAudio.userAgent,
                        userAgent = profile.userAgent,
                        contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L,
                        isMuxed = false,
                    )
                }
            }

            val sortedVideos = videoList.sortedByDescending {
                it.qualityLabel.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
            }
            return sortedVideos + sortedAudio.take(2)
        }
    }
}
