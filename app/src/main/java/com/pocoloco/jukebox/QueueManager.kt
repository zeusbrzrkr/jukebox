package com.pocoloco.jukebox

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

data class Track(
    val id: Long,
    val videoId: String,
    val title: String,
    val channel: String,
    val thumb: String,
    val durationSec: Int,
    val addedBy: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("videoId", videoId)
        .put("title", title)
        .put("channel", channel)
        .put("thumb", thumb)
        .put("duration", durationSec)
        .put("addedBy", addedBy)
}

/** Fila de músicas. Todos os métodos públicos são thread-safe. */
object QueueManager {
    private val nextId = AtomicLong(1)
    private val queue = mutableListOf<Track>()
    private val history = mutableListOf<Track>()

    // Progresso informado pelo Chromecast
    @Volatile private var posSec = 0.0
    @Volatile private var durSec = 0.0
    @Volatile private var posAt = 0L

    @Volatile var current: Track? = null
        private set
    @Volatile var paused = false
        private set

    var barName: String = ""

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun newTrack(v: VideoInfo, addedBy: String) = Track(
        nextId.getAndIncrement(), v.videoId, v.title, v.channel, v.thumb, v.durationSec,
        addedBy.trim().take(24).ifBlank { "Alguém" },
    )

    /** Retorna a posição na fila (0 = tocando agora). */
    @Synchronized
    fun add(t: Track): Int {
        queue.add(t)
        if (current == null && CastBridge.isConnected()) {
            playNextLocked()
            return 0
        }
        changed()
        return queue.size
    }

    @Synchronized fun skip() = playNextLocked()

    /** Como num player: se já passou de 5s, volta ao início; senão volta para a música anterior. */
    @Synchronized
    fun previous() {
        val c = current
        if (c != null && currentPosition() > 5) { seek(0.0); return }
        val prev = history.removeLastOrNull()
        if (prev == null) { if (c != null) seek(0.0); return }
        if (c != null) queue.add(0, c)
        current = prev
        paused = false
        resetProgress()
        CastBridge.play(prev)
        changed()
    }

    @Synchronized
    fun seek(sec: Double) {
        if (current == null) return
        val t = if (durSec > 0) sec.coerceIn(0.0, durSec - 1) else sec.coerceAtLeast(0.0)
        posSec = t; posAt = System.currentTimeMillis()
        CastBridge.seek(t)
        changed()
    }

    @Synchronized fun seekBy(delta: Double) = seek(currentPosition() + delta)

    fun onProgress(videoId: String, pos: Double, dur: Double) {
        if (current?.videoId != videoId) return
        posSec = pos; durSec = dur; posAt = System.currentTimeMillis()
    }

    private fun currentPosition(): Double =
        if (paused || posAt == 0L) posSec else posSec + (System.currentTimeMillis() - posAt) / 1000.0

    private fun resetProgress() { posSec = 0.0; durSec = (current?.durationSec ?: 0).toDouble(); posAt = 0L }

    @Synchronized
    fun setPaused(p: Boolean) {
        if (current == null) return
        posSec = currentPosition(); posAt = System.currentTimeMillis()
        paused = p
        if (p) CastBridge.pause() else CastBridge.resume()
        changed()
    }

    @Synchronized
    fun remove(id: Long) {
        queue.removeAll { it.id == id }
        changed()
    }

    @Synchronized
    fun move(id: Long, delta: Int) {
        val i = queue.indexOfFirst { it.id == id }
        if (i < 0) return
        val j = (i + delta).coerceIn(0, queue.size - 1)
        if (i == j) return
        val t = queue.removeAt(i)
        queue.add(j, t)
        changed()
    }

    /** Coloca a música na posição [pos] (0 = próxima a tocar). */
    @Synchronized
    fun moveTo(id: Long, pos: Int) {
        val i = queue.indexOfFirst { it.id == id }
        if (i < 0) return
        val t = queue.removeAt(i)
        queue.add(pos.coerceIn(0, queue.size), t)
        changed()
    }

    @Synchronized
    fun clear() {
        queue.clear()
        changed()
    }

    // ---- Eventos vindos do Chromecast ----

    @Synchronized
    fun onReceiverReady(playingVideoId: String) {
        val c = current
        when {
            c != null && c.videoId != playingVideoId -> CastBridge.play(c)
            c == null && queue.isNotEmpty() -> { playNextLocked(); return }
        }
        changed()
    }

    @Synchronized
    fun onReceiverEnded(videoId: String) {
        if (current?.videoId == videoId) playNextLocked()
    }

    @Synchronized
    fun onReceiverError(videoId: String) {
        // Vídeo bloqueado para reprodução fora do YouTube, removido etc. Pula.
        if (current?.videoId == videoId) playNextLocked()
    }

    private fun playNextLocked() {
        current?.let { history.add(it); if (history.size > 50) history.removeAt(0) }
        current = if (queue.isEmpty()) null else queue.removeAt(0)
        paused = false
        resetProgress()
        val c = current
        if (c != null) CastBridge.play(c) else CastBridge.stop()
        changed()
    }

    private fun changed() {
        CastBridge.sendInfo(current, queue.take(5), barName)
        listeners.forEach { runCatching { it() } }
    }

    @Synchronized
    fun queueSize() = queue.size

    @Synchronized
    fun toJson(): JSONObject {
        val arr = JSONArray()
        queue.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("barName", barName)
            .put("version", APP_VERSION)
            .put("connected", CastBridge.isConnected())
            .put("paused", paused)
            .put("current", current?.toJson() ?: JSONObject.NULL)
            .put("position", currentPosition())
            .put("length", if (durSec > 0) durSec else (current?.durationSec ?: 0).toDouble())
            .put("hasPrevious", history.isNotEmpty())
            .put("queue", arr)
    }
}
