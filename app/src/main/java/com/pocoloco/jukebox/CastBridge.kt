package com.pocoloco.jukebox

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Conversa com a página receptora que roda no Chromecast. */
object CastBridge {
    const val NS = "urn:x-cast:com.pocoloco.jukebox"
    private const val TAG = "CastBridge"

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var session: CastSession? = null
    // Atualizado só na thread principal; pode ser lido de qualquer thread (site, serviço).
    @Volatile private var connected = false
    private var initialized = false

    @Volatile var joinUrl: String = ""
    @Volatile var qrDataUrl: String = ""

    val statusListeners = CopyOnWriteArrayList<() -> Unit>()

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) {}
        override fun onSessionStarted(s: CastSession, sessionId: String) = bind(s)
        override fun onSessionStartFailed(s: CastSession, error: Int) = unbind()
        override fun onSessionEnding(s: CastSession) {}
        override fun onSessionEnded(s: CastSession, error: Int) = unbind()
        override fun onSessionResuming(s: CastSession, sessionId: String) {}
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = bind(s)
        override fun onSessionResumeFailed(s: CastSession, error: Int) = unbind()
        override fun onSessionSuspended(s: CastSession, reason: Int) {
            connected = false
            statusListeners.forEach { runCatching { it() } }
        }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val sm = CastContext.getSharedInstance(context.applicationContext).sessionManager
        sm.addSessionManagerListener(sessionListener, CastSession::class.java)
        sm.currentCastSession?.let { bind(it) }
    }

    fun isConnected(): Boolean = connected

    private fun bind(s: CastSession) {
        session = s
        connected = true
        try {
            s.setMessageReceivedCallbacks(NS, Cast.MessageReceivedCallback { _, _, msg -> onMessage(msg) })
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao registrar canal", e)
        }
        send(JSONObject().put("type", "hello"))
        statusListeners.forEach { runCatching { it() } }
    }

    private fun unbind() {
        session = null
        connected = false
        statusListeners.forEach { runCatching { it() } }
    }

    private fun onMessage(msg: String) {
        val o = runCatching { JSONObject(msg) }.getOrNull() ?: return
        val videoId = o.optString("videoId", "")
        when (o.optString("type")) {
            "ready" -> QueueManager.onReceiverReady(videoId)
            "ended" -> QueueManager.onReceiverEnded(videoId)
            "error" -> QueueManager.onReceiverError(videoId)
            "progress" -> QueueManager.onProgress(videoId, o.optDouble("t", 0.0), o.optDouble("d", 0.0))
        }
    }

    private fun send(o: JSONObject) {
        main.post {
            val s = session ?: return@post
            try {
                s.sendMessage(NS, o.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao enviar", e)
            }
        }
    }

    fun play(t: Track) = send(
        JSONObject().put("type", "play").put("videoId", t.videoId)
            .put("title", t.title).put("channel", t.channel).put("addedBy", t.addedBy)
    )

    fun stop() = send(JSONObject().put("type", "stop"))
    fun pause() = send(JSONObject().put("type", "pause"))
    fun resume() = send(JSONObject().put("type", "resume"))
    fun seek(sec: Double) = send(JSONObject().put("type", "seek").put("t", sec))

    fun sendInfo(now: Track?, upNext: List<Track>, barName: String) {
        val next = JSONArray()
        upNext.forEach { next.put(JSONObject().put("title", it.title).put("addedBy", it.addedBy)) }
        send(
            JSONObject().put("type", "info")
                .put("barName", barName)
                .put("url", joinUrl)
                .put("qr", qrDataUrl)
                .put("now", now?.toJson() ?: JSONObject.NULL)
                .put("upNext", next)
        )
    }
}
