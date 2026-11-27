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

    @Synchronized
    fun setPaused(p: Boolean) {
        if (current == null) return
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
        current = if (queue.isEmpty()) null else queue.removeAt(0)
        paused = false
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
            .put("connected", CastBridge.isConnected())
            .put("paused", paused)
            .put("current", current?.toJson() ?: JSONObject.NULL)
            .put("queue", arr)
    }
}
