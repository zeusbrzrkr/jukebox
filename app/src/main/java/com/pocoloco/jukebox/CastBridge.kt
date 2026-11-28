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
    const val YT_NS = "urn:x-cast:com.google.youtube.mdx"

    /** Modo "YouTube oficial": a TV roda o app do YouTube e controlamos via Lounge. */
    @Volatile var tvMode = false
    @Volatile private var screenRequests = 0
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
        tvMode = Prefs(context).youtubeTvMode
        val sm = CastContext.getSharedInstance(context.applicationContext).sessionManager
        sm.addSessionManagerListener(sessionListener, CastSession::class.java)
        sm.currentCastSession?.let { bind(it) }
    }

    fun isConnected(): Boolean = connected && (!tvMode || LoungeController.isReady())

    private fun bind(s: CastSession) {
        session = s
        connected = true
        if (tvMode) {
            try {
                s.setMessageReceivedCallbacks(YT_NS, Cast.MessageReceivedCallback { _, _, msg -> onYtMessage(msg) })
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao registrar canal do YouTube", e)
            }
            screenRequests = 0
            requestScreenId()
        } else {
            try {
                s.setMessageReceivedCallbacks(NS, Cast.MessageReceivedCallback { _, _, msg -> onMessage(msg) })
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao registrar canal", e)
            }
            send(JSONObject().put("type", "hello"))
        }
        statusListeners.forEach { runCatching { it() } }
    }

    private fun unbind() {
        session = null
        connected = false
        if (tvMode) LoungeController.disconnect()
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

    /** Pede ao app do YouTube na TV o "screenId", necessário para controlá-lo. Tenta algumas vezes. */
    private fun requestScreenId() {
        main.post {
            val s = session ?: return@post
            if (LoungeController.isReady() || screenRequests >= 6) return@post
            screenRequests++
            runCatching { s.sendMessage(YT_NS, JSONObject().put("type", "getMdxSessionStatus").toString()) }
            main.postDelayed({ requestScreenId() }, 3000)
        }
    }

    private fun onYtMessage(msg: String) {
        val o = runCatching { JSONObject(msg) }.getOrNull() ?: return
        if (o.optString("type") == "mdxSessionStatus") {
            val id = o.optJSONObject("data")?.optString("screenId").orEmpty()
            if (id.isNotEmpty()) LoungeController.connect(id)
        }
    }

    private fun send(o: JSONObject) {
        if (tvMode) return
        main.post {
            val s = session ?: return@post
            try {
                s.sendMessage(NS, o.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao enviar", e)
            }
        }
    }

    fun play(t: Track) = if (tvMode) LoungeController.play(t.videoId) else send(
        JSONObject().put("type", "play").put("videoId", t.videoId)
            .put("title", t.title).put("channel", t.channel).put("addedBy", t.addedBy)
    )

    fun stop() = if (tvMode) LoungeController.stop() else send(JSONObject().put("type", "stop"))
    fun pause() = if (tvMode) LoungeController.pause() else send(JSONObject().put("type", "pause"))
    fun resume() = if (tvMode) LoungeController.resume() else send(JSONObject().put("type", "resume"))
    fun seek(sec: Double) = if (tvMode) LoungeController.seek(sec) else send(JSONObject().put("type", "seek").put("t", sec))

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
