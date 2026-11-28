package com.pocoloco.jukebox

import android.content.Context
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Modo nuvem: os convidados usam a página no GitHub Pages, que conversa com o
 * Firebase Realtime Database. Este celular:
 *  - lê os pedidos em festas/<código>/cmds, executa e responde em festas/<código>/results
 *  - publica a fila em festas/<código>/state
 */
object CloudSync {
    const val DB = "https://jukebox1pocoloco-default-rtdb.firebaseio.com"
    const val PAGES = "https://zeusbrzrkr.github.io/jukebox/"
    private const val TAG = "CloudSync"
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    private val http = YouTubeApi.http

    @Volatile var status: String = "desligado"
        private set
    @Volatile private var generation = 0
    @Volatile private var dirty = true
    private var listenerAdded = false

    fun guestUrl(code: String) = "$PAGES?festa=$code"
    fun adminUrl(code: String) = "$PAGES?festa=$code&admin=1"

    fun newCode(): String {
        val chars = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // sem 0/O, 1/I/L
        val r = SecureRandom()
        return (1..6).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    @Synchronized
    fun start(context: Context) {
        val prefs = Prefs(context)
        JukeboxApi.init(context)
        val gen = ++generation
        if (!prefs.cloudEnabled) { status = "desligado"; return }
        if (!listenerAdded) {
            QueueManager.listeners.add { dirty = true }
            CastBridge.statusListeners.add { dirty = true }
            listenerAdded = true
        }
        val code = prefs.partyCode
        dirty = true
        Thread({ loop(gen, code) }, "cloud-sync").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() { generation++; status = "desligado" }

    /** Apaga os dados de uma festa antiga (ao trocar o código). */
    fun deleteParty(code: String) {
        Thread {
            runCatching { req("DELETE", "festas/$code", null) }
        }.start()
    }

    private fun loop(gen: Int, code: String) {
        var lastPublish = 0L
        var failures = 0
        status = "conectando…"
        while (gen == generation) {
            try {
                // 1) pedidos novos
                val cmds = req("GET", "festas/$code/cmds", null)
                if (cmds != null && cmds != "null") {
                    val o = JSONObject(cmds)
                    val keys = o.keys().asSequence().sorted().toList() // chaves do Firebase já são cronológicas
                    for (k in keys) {
                        val c = o.optJSONObject(k) ?: continue
                        req("DELETE", "festas/$code/cmds/$k", null)
                        handleCommand(code, k, c)
                    }
                }
                // 2) publica a fila quando mudar (e a cada 20s, como sinal de vida)
                val now = System.currentTimeMillis()
                if (dirty || now - lastPublish > 20_000) {
                    dirty = false
                    val state = QueueManager.toJson().put("updatedAt", JSONObject().put(".sv", "timestamp"))
                    req("PUT", "festas/$code/state", state.toString())
                    lastPublish = now
                }
                failures = 0
                status = "online · código $code"
                Thread.sleep(900)
            } catch (e: Exception) {
                failures++
                status = "sem conexão com a nuvem (${e.message}) — tentando de novo"
                Log.w(TAG, "loop", e)
                Thread.sleep((1500L * failures).coerceAtMost(15_000L))
            }
        }
    }

    private fun handleCommand(code: String, key: String, c: JSONObject) {
        val path = c.optString("path")
        if (!path.startsWith("/api/")) return
        val params = HashMap<String, String>()
        c.optJSONObject("params")?.let { p -> p.keys().forEach { params[it] = p.optString(it) } }
        val r = JukeboxApi.handle(path, params)
        val result = JSONObject()
            .put("code", r.code)
            .put("body", r.body)
            .put("at", JSONObject().put(".sv", "timestamp"))
        runCatching { req("PUT", "festas/$code/results/$key", result.toString()) }
            .onFailure { Log.w(TAG, "resposta", it) }
    }

    /** Chamada REST ao Firebase. Retorna o corpo (texto) ou lança erro. */
    private fun req(method: String, path: String, body: String?): String? {
        val b = Request.Builder().url("$DB/$path.json")
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "PUT" -> b.put((body ?: "null").toRequestBody(JSON_TYPE))
        }
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string()
            if (!r.isSuccessful) throw IllegalStateException("Firebase HTTP ${r.code} ${text?.take(120)}")
            return text
        }
    }
}
