package com.pocoloco.jukebox

import android.util.Log
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Controla o app OFICIAL do YouTube no Chromecast pelo protocolo "Lounge"
 * (o mesmo usado quando o celular vira "controle remoto" da TV).
 * Protocolo não oficial: o Google pode mudar sem aviso.
 */
object LoungeController {
    private const val TAG = "Lounge"
    private const val BASE = "https://www.youtube.com/api/lounge"

    private val exec = Executors.newSingleThreadExecutor()
    private val http = YouTubeApi.http
    private val pollHttp = YouTubeApi.http.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()

    private val deviceId = UUID.randomUUID().toString()

    @Volatile private var screenId: String? = null
    @Volatile private var token: String? = null
    @Volatile private var sid: String? = null
    @Volatile private var gsession: String? = null
    @Volatile private var lastEventId = 0
    @Volatile private var generation = 0
    private val rid = AtomicInteger(2)
    private val ofs = AtomicInteger(0)

    /** Vídeo que a TV diz estar tocando. */
    @Volatile private var tvVideoId = ""
    @Volatile private var lastPlayCmdAt = 0L

    @Volatile var status: String = "desligado"
        private set

    // Anúncios: pula assim que der e deixa sem som enquanto tocam.
    @Volatile private var adActive = false
    @Volatile private var adSeenAt = 0L

    /** Considera o anúncio encerrado se a TV parar de mandar notícias dele por 45s (evita travar a fila). */
    private fun inAd(): Boolean {
        if (adActive && System.currentTimeMillis() - adSeenAt > 45_000) {
            adActive = false
            if (adMuted) async { setMuted(false) }
        }
        return adActive
    }
    @Volatile private var adMuted = false
    @Volatile private var lastSkipAt = 0L
    @Volatile private var volume = "100"
    @Volatile var adsSkipped = 0
        private set

    fun isReady() = sid != null

    // ------------------------------------------------------------------ conexão

    fun connect(newScreenId: String) {
        exec.execute {
            if (newScreenId == screenId && sid != null) return@execute
            screenId = newScreenId
            val gen = ++generation
            try {
                refreshToken()
                bind()
                command("setAutoplayMode", mapOf("autoplayMode" to "DISABLED"), retry = false)
                startPolling(gen)
                CastBridge.statusListeners.forEach { runCatching { it() } }
                QueueManager.onReceiverReady(tvVideoId)
            } catch (e: Exception) {
                status = "falhou ao conectar: ${e.message}"
                Log.e(TAG, "connect", e)
            }
        }
    }

    fun disconnect() {
        generation++
        sid = null; gsession = null; screenId = null
        status = "desligado"
        tvVideoId = ""
        adActive = false
        adMuted = false
    }

    private fun refreshToken() {
        val body = FormBody.Builder().add("screen_ids", screenId!!).build()
        val req = Request.Builder().url("$BASE/pairing/get_lounge_token_batch").post(body).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("token HTTP ${r.code}")
            token = JSONObject(text).getJSONArray("screens").getJSONObject(0).getString("loungeToken")
        }
    }

    private fun bind() {
        sid = null; gsession = null; lastEventId = 0
        rid.set(2); ofs.set(0)
        val url = "$BASE/bc/bind".toHttpUrl().newBuilder()
            .addQueryParameter("RID", "1")
            .addQueryParameter("VER", "8")
            .addQueryParameter("CVER", "1")
            .addQueryParameter("auth_failure_option", "send_error")
            .build()
        val body = FormBody.Builder()
            .add("app", "web")
            .add("mdx-version", "3")
            .add("name", "Jukebox")
            .add("id", deviceId)
            .add("device", "REMOTE_CONTROL")
            .add("capabilities", "que,dsdtr,atp")
            .add("method", "setPlaylist")
            .add("magnaKey", "cloudPairedDevice")
            .add("ui", "false")
            .add("deviceContext", "user_agent=dunno&window_width_points=&window_height_points=&os_name=android&ms=")
            .add("theme", "cl")
            .add("loungeIdToken", token!!)
            .build()
        val req = Request.Builder().url(url).post(body).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401) { refreshToken(); throw IllegalStateException("token expirado, tente de novo") }
            if (!r.isSuccessful) throw IllegalStateException("bind HTTP ${r.code}")
            handleEvents(EventParser().feed(text))
        }
        if (sid == null || gsession == null) throw IllegalStateException("resposta sem SID")
        status = "conectado à TV"
    }

    private fun common(b: HttpUrl.Builder): HttpUrl.Builder = b
        .addQueryParameter("name", "Jukebox")
        .addQueryParameter("id", deviceId)
        .addQueryParameter("device", "REMOTE_CONTROL")
        .addQueryParameter("app", "web")
        .addQueryParameter("loungeIdToken", token ?: "")
        .addQueryParameter("SID", sid ?: "")
        .addQueryParameter("gsessionid", gsession ?: "")
        .addQueryParameter("AID", lastEventId.toString())
        .addQueryParameter("VER", "8")
        .addQueryParameter("v", "2")

    // ------------------------------------------------------------------ eventos

    private fun startPolling(gen: Int) {
        Thread({
            var failures = 0
            while (gen == generation) {
                try {
                    val url = common("$BASE/bc/bind".toHttpUrl().newBuilder())
                        .addQueryParameter("RID", "rpc")
                        .addQueryParameter("CI", "0")
                        .addQueryParameter("TYPE", "xmlhttp")
                        .build()
                    pollHttp.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (r.code in listOf(400, 401, 404, 410)) {
                            Log.w(TAG, "sessão expirou (${r.code}), reconectando")
                            if (r.code == 401) refreshToken()
                            bind()
                            return@use
                        }
                        if (!r.isSuccessful) throw IllegalStateException("poll HTTP ${r.code}")
                        val src = r.body!!.source()
                        val parser = EventParser()
                        while (gen == generation) {
                            val line = src.readUtf8Line() ?: break
                            handleEvents(parser.feed(line + "\n"))
                        }
                    }
                    failures = 0
                } catch (e: Exception) {
                    if (gen != generation) break
                    failures++
                    status = "reconectando (${e.message})"
                    Log.w(TAG, "poll", e)
                    Thread.sleep((2000L * failures).coerceAtMost(15000L))
                    runCatching { if (failures % 3 == 0) { refreshToken(); bind() } }
                }
            }
        }, "lounge-poll").apply { isDaemon = true }.start()
    }

    private fun handleEvents(events: List<JSONArray>) {
        for (ev in events) {
            try {
                lastEventId = maxOf(lastEventId, ev.optInt(0))
                val body = ev.optJSONArray(1) ?: continue
                val name = body.optString(0)
                val data = body.opt(1)
                when (name) {
                    "c" -> sid = body.optString(1)
                    "S" -> gsession = body.optString(1)
                    "nowPlaying" -> onNowPlaying(data as? JSONObject ?: JSONObject())
                    "onStateChange" -> onStateChange(data as? JSONObject ?: JSONObject())
                    "onAdStateChange", "adPlaying" -> onAd(name, data as? JSONObject ?: JSONObject())
                    "onVolumeChanged" -> {
                        val d = data as? JSONObject
                        // Só guarda o volume "real" (fora de anúncio), para restaurar depois.
                        if (d != null && !adMuted) d.optString("volume").takeIf { it.isNotEmpty() }?.let { volume = it }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "evento", e)
            }
        }
    }

    private fun onAd(name: String, d: JSONObject) {
        val ended = name == "onAdStateChange" && d.optString("adState") == "0"
        if (ended) {
            adActive = false
            if (adMuted) async { setMuted(false) }
            return
        }
        adActive = true
        adSeenAt = System.currentTimeMillis()
        if (d.optString("isSkipEnabled") == "true") {
            val now = System.currentTimeMillis()
            if (now - lastSkipAt > 1500) {
                lastSkipAt = now
                adsSkipped++
                async { command("skipAd", retry = false) }
            }
        } else if (!adMuted) {
            async { setMuted(true) }
        }
        // Enquanto o botão "Pular" não libera, tenta de novo daqui a pouco (alguns aparelhos não avisam).
        if (d.optString("isSkipEnabled") != "true") {
            Thread {
                Thread.sleep(5500)
                if (adActive && System.currentTimeMillis() - lastSkipAt > 4000) {
                    lastSkipAt = System.currentTimeMillis()
                    async { runCatching { command("skipAd", retry = false) } }
                }
            }.start()
        }
    }

    private fun setMuted(mute: Boolean) {
        adMuted = mute
        command("setVolume", mapOf("volume" to volume, "muted" to mute.toString()), retry = false)
    }

    private fun onNowPlaying(d: JSONObject) {
        if (inAd()) return
        val vid = d.optString("videoId", "")
        tvVideoId = vid
        val cur = QueueManager.current
        val sincePlay = System.currentTimeMillis() - lastPlayCmdAt
        if (cur != null && sincePlay > 8000 && vid != cur.videoId) {
            // A TV saiu da nossa música (acabou, ou o autoplay do YouTube puxou outra): toca a próxima da fila.
            QueueManager.onReceiverEnded(cur.videoId)
            return
        }
        progress(d)
    }

    private fun onStateChange(d: JSONObject) {
        if (inAd()) return
        val state = d.optString("state")
        val cur = QueueManager.current
        if (state == "0" && cur != null && System.currentTimeMillis() - lastPlayCmdAt > 5000) {
            QueueManager.onReceiverEnded(cur.videoId)
            return
        }
        progress(d)
    }

    private fun progress(d: JSONObject) {
        val t = d.optString("currentTime").toDoubleOrNull() ?: return
        val dur = d.optString("duration").toDoubleOrNull() ?: 0.0
        val id = tvVideoId.ifEmpty { QueueManager.current?.videoId ?: "" }
        QueueManager.onProgress(id, t, dur)
    }

    // ------------------------------------------------------------------ comandos

    fun play(videoId: String) {
        // Marca já (antes da rede) para eventos atrasados da música anterior não pularem outra.
        lastPlayCmdAt = System.currentTimeMillis()
        tvVideoId = videoId
        async { playNow(videoId) }
    }

    private fun playNow(videoId: String) {
        lastPlayCmdAt = System.currentTimeMillis()
        command("setPlaylist", mapOf("videoId" to videoId, "currentTime" to "0", "currentIndex" to "0", "videoIds" to videoId))
    }

    fun pause() = async { command("pause") }
    fun resume() = async { command("play") }
    fun stop() = async { command("pause") }
    fun seek(sec: Double) = async { command("seekTo", mapOf("newTime" to sec.toInt().toString())) }

    private fun async(block: () -> Unit) {
        exec.execute {
            if (sid == null) { status = "TV ainda não conectada"; return@execute }
            try { block() } catch (e: Exception) { status = "comando falhou: ${e.message}"; Log.e(TAG, "cmd", e) }
        }
    }

    private fun command(cmd: String, params: Map<String, String> = emptyMap(), retry: Boolean = true) {
        val url = common("$BASE/bc/bind".toHttpUrl().newBuilder())
            .addQueryParameter("RID", rid.getAndIncrement().toString())
            .build()
        val form = FormBody.Builder()
            .add("count", "1")
            .add("ofs", ofs.getAndIncrement().toString())
            .add("req0__sc", cmd)
        params.forEach { (k, v) -> form.add("req0_$k", v) }
        http.newCall(Request.Builder().url(url).post(form.build()).build()).execute().use { r ->
            if (r.isSuccessful) return
            if (retry && r.code in listOf(400, 401, 404, 410)) {
                if (r.code == 401) refreshToken()
                bind()
                command(cmd, params, retry = false)
                return
            }
            throw IllegalStateException("$cmd HTTP ${r.code}")
        }
    }
}

/**
 * Lê o formato de eventos do Lounge: blocos "<tamanho>\n[[id,[nome,dados]],...]".
 * Extrai cada array JSON completo e devolve os eventos individuais.
 */
class EventParser {
    private val buf = StringBuilder()

    fun feed(text: String): List<JSONArray> {
        buf.append(text)
        val out = mutableListOf<JSONArray>()
        while (true) {
            val start = buf.indexOf("[")
            if (start < 0) { buf.setLength(0); break }
            val end = findEnd(start)
            if (end < 0) { if (start > 0) buf.delete(0, start); break }
            val chunk = buf.substring(start, end + 1)
            buf.delete(0, end + 1)
            val batch = runCatching { JSONArray(chunk) }.getOrNull() ?: continue
            for (i in 0 until batch.length()) batch.optJSONArray(i)?.let { out.add(it) }
        }
        return out
    }

    private fun findEnd(start: Int): Int {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until buf.length) {
            val c = buf[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) return i }
            }
        }
        return -1
    }
}
