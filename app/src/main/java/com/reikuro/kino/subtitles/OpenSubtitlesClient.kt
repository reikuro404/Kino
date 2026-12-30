package com.reikuro.kino.subtitles

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.net.URLEncoder

data class SubtitleResult(
    val id: String,
    val fileName: String,
    val language: String,
    val downloadUrl: String,
    val format: String,
)

object OpenSubtitlesClient {
    private val http = OkHttpClient()

    /**
     * Searches the public OpenSubtitles legacy REST endpoint (no API key required for basic search).
     */
    suspend fun search(query: String, lang: String = "eng"): List<SubtitleResult> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://rest.opensubtitles.org/search/query-$q/sublanguageid-$lang"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TemporaryUserAgent")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            val body = resp.body?.string() ?: return@withContext emptyList()
            val arr = JSONArray(body)
            val out = mutableListOf<SubtitleResult>()
            for (i in 0 until minOf(arr.length(), 20)) {
                val o = arr.getJSONObject(i)
                val dl = o.optString("SubDownloadLink").replace(".gz", "")
                if (dl.isBlank()) continue
                out += SubtitleResult(
                    id = o.optString("IDSubtitleFile"),
                    fileName = o.optString("SubFileName", "subtitle.srt"),
                    language = o.optString("LanguageName", lang),
                    downloadUrl = dl,
                    format = o.optString("SubFormat", "srt"),
                )
            }
            out
        }
    }

    suspend fun downloadToCache(context: Context, sub: SubtitleResult): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val ext = sub.format.ifBlank { "srt" }
        val outFile = File(dir, "${sub.id}.$ext")
        val req = Request.Builder()
            .url(sub.downloadUrl)
            .header("User-Agent", "TemporaryUserAgent")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: error("Empty subtitle")
            outFile.writeBytes(bytes)
        }
        Uri.fromFile(outFile)
    }
}
