package com.pocoloco.jukebox

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class QuotaException : Exception("Limite diário de buscas atingido")
class UserMessageException(message: String) : Exception(message)

data class VideoInfo(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumb: String,
    val durationSec: Int,
    val embeddable: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("channel", channel)
        .put("thumb", thumb)
        .put("duration", durationSec)
}

/**
 * YouTube Data API v3.
 * Custo de cota: busca = ~101 unidades (search + videos), link colado = 1 unidade.
 * Cota grátis: 10.000 unidades/dia => ~100 buscas novas por dia. Buscas repetidas vêm do cache.
 */
class YouTubeApi(private val keyProvider: () -> String) {

    private val searchCache = object : LinkedHashMap<String, List<VideoInfo>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<VideoInfo>>?) = size > 300
    }
    private val videoCache = ConcurrentHashMap<String, VideoInfo>()

    fun search(query: String): List<VideoInfo> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()

        // Link do YouTube colado na busca: custa só 1 unidade.
        extractVideoId(q)?.let { id -> return listOfNotNull(video(id)) }

        val key = q.lowercase()
        synchronized(searchCache) { searchCache[key] }?.let { return it }

        val res = get(
            "search", mapOf(
                "part" to "snippet",
                "type" to "video",
                "videoEmbeddable" to "true",
                "maxResults" to "12",
                "regionCode" to "BR",
                "relevanceLanguage" to "pt",
                "q" to q,
            )
        )
        val items = res.optJSONArray("items")
        val ids = mutableListOf<String>()
        if (items != null) {
            for (i in 0 until items.length()) {
                val id = items.getJSONObject(i).optJSONObject("id")?.optString("videoId").orEmpty()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        val infos = videos(ids).filter { it.embeddable }
        synchronized(searchCache) { searchCache[key] = infos }
        return infos
    }

    fun video(id: String): VideoInfo? = videoCache[id] ?: videos(listOf(id)).firstOrNull()

    private fun videos(ids: List<String>): List<VideoInfo> {
        if (ids.isEmpty()) return emptyList()
        val res = get("videos", mapOf("part" to "snippet,contentDetails,status", "id" to ids.joinToString(",")))
        val items = res.optJSONArray("items") ?: return emptyList()
        val byId = HashMap<String, VideoInfo>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val sn = item.optJSONObject("snippet") ?: continue
            val thumbs = sn.optJSONObject("thumbnails")
            val thumb = thumbs?.optJSONObject("medium")?.optString("url")
                ?: thumbs?.optJSONObject("default")?.optString("url") ?: ""
            val info = VideoInfo(
                videoId = item.optString("id"),
                title = sn.optString("title"),
                channel = sn.optString("channelTitle"),
                thumb = thumb,
                durationSec = parseDuration(item.optJSONObject("contentDetails")?.optString("duration").orEmpty()),
                embeddable = item.optJSONObject("status")?.optBoolean("embeddable", true) ?: true,
            )
            byId[info.videoId] = info
            videoCache[info.videoId] = info
        }
        return ids.mapNotNull { byId[it] }
    }

    private fun get(endpoint: String, params: Map<String, String>): JSONObject {
        val key = keyProvider()
        if (key.isBlank()) throw UserMessageException("A busca ainda não foi configurada. Peça para o bar colocar a chave da API no app.")
        val qs = (params + ("key" to key)).entries.joinToString("&") {
            "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val conn = URL("https://www.googleapis.com/youtube/v3/$endpoint?$qs").openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 403 && body.contains("quota", ignoreCase = true)) throw QuotaException()
            if (code !in 200..299) throw IOException("YouTube API respondeu $code: ${body.take(300)}")
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private val durRe = Regex("P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?")
        private val idRe = Regex("(?:[?&]v=|youtu\\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})")

        fun parseDuration(iso: String): Int {
            val m = durRe.matchEntire(iso) ?: return 0
            fun g(i: Int) = m.groupValues[i].toIntOrNull() ?: 0
            return g(1) * 86400 + g(2) * 3600 + g(3) * 60 + g(4)
        }

        fun extractVideoId(input: String): String? {
            if (!input.contains("youtu")) return null
            return idRe.find(input)?.groupValues?.get(1)
        }
    }
}
