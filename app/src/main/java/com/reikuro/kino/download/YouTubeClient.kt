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
    val audioContentLength: Long = 0L,
    val userAgent: String,
    val contentLength: Long,
    val isMuxed: Boolean,
    val isAudioOnly: Boolean = false,
    val clientName: String = "VISIONOS",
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
        val clientIdHeader: String,
        val userAgent: String,
        val extra: JSONObject = JSONObject(),
    )

    // Exact VISIONOS config from youtubei.js Constants.js — downloads full files in byte ranges without PO tokens.
    private val CLIENTS = listOf(
        ClientProfile(
            name = "VISIONOS",
            version = "1.02",
            clientIdHeader = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            extra = JSONObject()
                .put("deviceMake", "Apple")
                .put("deviceModel", "RealityDevice17,1")
                .put("osName", "visionOS")
                .put("osVersion", "26.5.23O471")
                .put("hl", "en")
                .put("gl", "US"),
        ),
        ClientProfile(
            name = "ANDROID_VR",
            version = "1.65.10",
            clientIdHeader = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            extra = JSONObject().put("androidSdkVersion", 32).put("deviceMake", "Oculus").put("deviceModel", "Quest 3"),
        ),
        ClientProfile(
            name = "IOS",
            version = "20.11.6",
            clientIdHeader = "5",
            userAgent = "com.google.ios.youtube/20.11.6 (iPhone10,4; U; CPU iOS 16_7_7 like Mac OS X)",
            extra = JSONObject().put("deviceModel", "iPhone10,4"),
        ),
        ClientProfile(
            name = "ANDROID",
            version = "20.10.38",
            clientIdHeader = "3",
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
        if (channelId.isNotBlank()) {
            // Try Videos tab first, then Home tab if empty
            for (params in listOf("EgZ2aWRlb3PyBgQKAjoA", null)) {
                val res = runCatching { fetchChannelBrowse(channelId, params, channelNameHint) }.getOrNull()
                if (res != null && res.second.isNotEmpty()) return@withContext res
            }
        }
        // Fallback: search by channel name so channel viewing always works
        if (channelNameHint.isNotBlank()) {
            val searched = runCatching { search(channelNameHint) }.getOrDefault(emptyList())
            val filtered = if (channelId.isNotBlank()) {
                searched.filter { it.channelId == channelId || it.channel.equals(channelNameHint, ignoreCase = true) }
                    .ifEmpty { searched }
            } else {
                searched
            }
            if (filtered.isNotEmpty()) return@withContext channelNameHint to filtered
        }
        error("Could not load videos for ${channelNameHint.ifBlank { channelId }}")
    }

    private fun fetchChannelBrowse(channelId: String, params: String?, channelNameHint: String): Pair<String, List<YtVideo>> {
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")))
            put("browseId", channelId)
            if (params != null) put("params", params)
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
            return title to out.distinctBy { it.id }.take(40)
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
                        val ownerObj = renderer.optJSONObject("ownerText")
                            ?: renderer.optJSONObject("longBylineText")
                            ?: renderer.optJSONObject("shortBylineText")
                        val channel = extractText(ownerObj).ifBlank { fallbackChannel.ifBlank { "YouTube" } }
                        val channelId = extractBrowseId(ownerObj)
                            .ifBlank { extractBrowseId(renderer.optJSONObject("longBylineText")) }
                            .ifBlank {
                                renderer.optJSONObject("channelThumbnailSupportedRenderers")
                                    ?.optJSONObject("channelThumbnailWithLinkRenderer")
                                    ?.optJSONObject("navigationEndpoint")
                                    ?.optJSONObject("browseEndpoint")
                                    ?.optString("browseId")
                                    ?: ""
                            }
                            .ifBlank { fallbackChannelId }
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
                } else if (node.has("lockupViewModel")) {
                    val lv = node.optJSONObject("lockupViewModel")
                    val id = lv?.optString("contentId") ?: ""
                    val type = lv?.optString("contentType") ?: ""
                    if (id.length == 11 && type.contains("VIDEO", ignoreCase = true)) {
                        val title = lv?.optJSONObject("metadata")
                            ?.optJSONObject("lockupMetadataViewModel")
                            ?.optJSONObject("title")
                            ?.optString("content") ?: ""
                        if (title.isNotBlank()) {
                            out += YtVideo(
                                id = id,
                                title = title,
                                channel = fallbackChannel.ifBlank { "YouTube" },
                                channelId = fallbackChannelId,
                                durationText = "",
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

    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var cachedVisitorAt: Long = 0L
    private const val VISITOR_TTL_MS = 15L * 60 * 1000

    private fun fetchVisitorData(videoId: String, forceRefresh: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh && !cachedVisitorData.isNullOrBlank() && now - cachedVisitorAt < VISITOR_TTL_MS) {
            return cachedVisitorData
        }
        val urls = listOf(
            "https://www.youtube.com/watch?v=$videoId",
            "https://www.youtube.com/",
        )
        val regex = Regex("\"VISITOR_DATA\":\"([^\"]+)\"")
        for (u in urls) {
            try {
                val req = Request.Builder()
                    .url(u)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    val found = regex.find(body)?.groupValues?.getOrNull(1)
                    if (!found.isNullOrBlank()) {
                        cachedVisitorData = found
                        cachedVisitorAt = now
                        return found
                    }
                }
            } catch (_: Throwable) {}
        }
        return cachedVisitorData
    }

    suspend fun getFormats(videoId: String): List<YtFormat> = withContext(Dispatchers.IO) {
        var lastError = "No playable formats found"
        // Always try VISIONOS first with a visitorData token (proven to return 200 for full video+audio)
        val visionOs = CLIENTS.first()
        for (refresh in listOf(false, true)) {
            val visitor = fetchVisitorData(videoId, forceRefresh = refresh)
            try {
                val formats = fetchPlayerFormats(videoId, visionOs, visitor)
                if (formats.isNotEmpty()) return@withContext formats
            } catch (e: Throwable) {
                lastError = "${visionOs.name}: ${e.message}"
            }
        }
        // Fallback to remaining clients with visitorData
        val visitor = cachedVisitorData
        for (client in CLIENTS.drop(1)) {
            try {
                val formats = fetchPlayerFormats(videoId, client, visitor)
                if (formats.isNotEmpty()) return@withContext formats
            } catch (e: Throwable) {
                lastError = "${client.name}: ${e.message}"
            }
        }
        error(lastError)
    }

    private fun fetchPlayerFormats(videoId: String, profile: ClientProfile, visitorData: String?): List<YtFormat> {
        val clientObj = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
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
        val reqBuilder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientIdHeader)
            .header("X-YouTube-Client-Version", profile.version)
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        val req = reqBuilder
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
                        clientName = profile.name,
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
                    clientName = profile.name,
                )
            }

            if (bestAudio != null) {
                // Prefer H.264 (avc1) over AV1 (av01) for universal MediaMuxer + hardware decode compatibility
                val mp4Items = mutableListOf<JSONObject>()
                for (i in 0 until adaptiveArr.length()) {
                    val f = adaptiveArr.optJSONObject(i) ?: continue
                    val url = f.optString("url")
                    val mime = f.optString("mimeType")
                    if (url.isNotBlank() && mime.startsWith("video/mp4")) mp4Items += f
                }
                mp4Items.sortBy { if (it.optString("mimeType").contains("avc1")) 0 else 1 }
                val seenLabels = videoList.map { it.qualityLabel }.toMutableSet()
                for (f in mp4Items) {
                    val url = f.optString("url")
                    val mime = f.optString("mimeType")
                    val label = f.optString("qualityLabel").ifBlank { "${f.optInt("height", 0)}p" }
                    if (label == "0p" || !seenLabels.add(label)) continue
                    videoList += YtFormat(
                        itag = f.optInt("itag"),
                        qualityLabel = label,
                        mimeType = mime,
                        videoUrl = url,
                        audioUrl = bestAudio.videoUrl,
                        audioUserAgent = bestAudio.userAgent,
                        audioContentLength = bestAudio.contentLength,
                        userAgent = profile.userAgent,
                        contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L,
                        isMuxed = false,
                        clientName = profile.name,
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
