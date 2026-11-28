package com.pocoloco.jukebox

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

class ApiResult(val code: Int, val body: JSONObject)

/**
 * Lógica dos pedidos (busca, adicionar, comandos do dono).
 * Usada tanto pelo site local (porta 8080) quanto pelo modo nuvem (Firebase).
 */
object JukeboxApi {
    @Volatile var lastError: String = "nenhum"

    private lateinit var prefs: Prefs
    private lateinit var yt: YouTubeApi

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = Prefs(context.applicationContext)
        yt = YouTubeApi { prefs.apiKey }
    }

    /** Hash da senha usado pelo modo nuvem (a senha em si nunca vai para a internet). */
    fun passwordHash(pw: String, code: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest("$pw:$code".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private fun ok(o: JSONObject) = ApiResult(200, o)
    private fun err(code: Int, msg: String) = ApiResult(code, JSONObject().put("error", msg))

    fun handle(path: String, p: Map<String, String>): ApiResult = try {
        when {
            path == "/api/state" -> ok(QueueManager.toJson())

            path == "/api/diag" -> ok(diagnose())

            path == "/api/search" -> {
                val arr = JSONArray()
                yt.search(p["q"].orEmpty().take(120)).forEach { arr.put(it.toJson()) }
                ok(JSONObject().put("results", arr))
            }

            path == "/api/add" -> {
                val id = p["videoId"].orEmpty()
                if (!Regex("[A-Za-z0-9_-]{11}").matches(id)) throw UserMessageException("Vídeo inválido.")
                val v = yt.video(id) ?: throw UserMessageException("Vídeo não encontrado.")
                if (!v.embeddable) throw UserMessageException("Esse vídeo só toca dentro do YouTube. Escolha outra versão.")
                val pos = QueueManager.add(QueueManager.newTrack(v, p["name"].orEmpty()))
                ok(QueueManager.toJson().put("position", pos))
            }

            path.startsWith("/api/admin/") -> admin(path.removePrefix("/api/admin/"), p)

            else -> err(404, "Página não encontrada.")
        }
    } catch (e: QuotaException) {
        err(400, "As buscas de hoje acabaram. Cole o link do vídeo do YouTube aqui na busca.")
    } catch (e: UserMessageException) {
        err(400, e.message ?: "Erro.")
    } catch (e: Exception) {
        Log.e("JukeboxApi", "Erro em $path", e)
        lastError = "v$APP_VERSION em $path: " + Log.getStackTraceString(e).take(1500)
        err(500, "Erro: ${e.message}")
    }

    private fun admin(cmd: String, p: Map<String, String>): ApiResult {
        val okPw = p["pw"] == prefs.adminPassword ||
            (p["pwh"] != null && p["pwh"] == passwordHash(prefs.adminPassword, prefs.partyCode))
        if (!okPw) return err(401, "Senha incorreta.")
        val id = p["id"]?.toLongOrNull() ?: -1L
        when (cmd) {
            "check" -> {}
            "skip" -> QueueManager.skip()
            "prev" -> QueueManager.previous()
            "seek" -> QueueManager.seek(p["t"]?.toDoubleOrNull() ?: 0.0)
            "back10" -> QueueManager.seekBy(-10.0)
            "fwd10" -> QueueManager.seekBy(+10.0)
            "pause" -> QueueManager.setPaused(true)
            "resume" -> QueueManager.setPaused(false)
            "remove" -> QueueManager.remove(id)
            "up" -> QueueManager.move(id, -1)
            "down" -> QueueManager.move(id, +1)
            "top" -> QueueManager.move(id, -1000)
            "moveTo" -> QueueManager.moveTo(id, p["pos"]?.toIntOrNull() ?: 0)
            "clear" -> QueueManager.clear()
            else -> return err(404, "Comando desconhecido.")
        }
        return ok(QueueManager.toJson())
    }

    private fun diagnose(): JSONObject {
        val o = JSONObject()
        o.put("versao", APP_VERSION)
        o.put("tvConectada", CastBridge.isConnected())
        o.put("modo", if (CastBridge.tvMode) "YouTube oficial" else "tela do bar")
        o.put("youtubeTv", LoungeController.status)
        o.put("anunciosPulados", LoungeController.adsSkipped)
        o.put("nuvem", CloudSync.status)
        o.put("ultimoErro", lastError)
        o.put("chaveConfigurada", prefs.apiKey.isNotBlank())
        o.put("chaveComecaComAIza", prefs.apiKey.startsWith("AIza"))
        val t0 = System.currentTimeMillis()
        try {
            val addrs = java.net.InetAddress.getAllByName("www.googleapis.com").map { it.hostAddress }
            o.put("dns", "ok (${System.currentTimeMillis() - t0} ms): ${addrs.take(4)}")
        } catch (e: Exception) {
            o.put("dns", "FALHOU (${System.currentTimeMillis() - t0} ms): $e")
        }
        val t1 = System.currentTimeMillis()
        try {
            val v = yt.video("dQw4w9WgXcQ")
            o.put("youtube", "ok (${System.currentTimeMillis() - t1} ms): ${v?.title}")
            o.put("dnsUsado", YouTubeApi.lastDnsSource)
        } catch (e: Exception) {
            o.put("youtube", "FALHOU (${System.currentTimeMillis() - t1} ms): ${e.message}")
        }
        return o
    }
}
