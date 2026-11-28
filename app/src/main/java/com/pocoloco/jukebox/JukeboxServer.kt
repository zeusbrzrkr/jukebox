package com.pocoloco.jukebox

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject

/** Site local que os clientes abrem pelo QR code (porta 8080). */
class JukeboxServer(context: Context, port: Int) : NanoHTTPD(port) {

    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)
    private val yt = YouTubeApi { prefs.apiKey }
    companion object {
        @Volatile var lastError: String = "nenhum"
    }

    private val logo: ByteArray by lazy { appContext.assets.open("web/logo.png").use { it.readBytes() } }

    private val indexHtml: String by lazy {
        appContext.assets.open("web/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val p: Map<String, String> = session.parameters.mapValues { it.value.firstOrNull() ?: "" }

        return try {
            when {
                uri == "/" || uri == "/admin" -> html(indexHtml)

                uri == "/logo.png" -> NanoHTTPD.newFixedLengthResponse(
                    Response.Status.OK, "image/png", java.io.ByteArrayInputStream(logo), logo.size.toLong()
                ).apply { addHeader("Cache-Control", "max-age=86400") }

                uri == "/api/state" -> json(QueueManager.toJson())

                uri == "/api/diag" -> json(diagnose())

                uri == "/api/search" -> {
                    val arr = JSONArray()
                    yt.search(p["q"].orEmpty().take(120)).forEach { arr.put(it.toJson()) }
                    json(JSONObject().put("results", arr))
                }

                uri == "/api/add" -> {
                    val id = p["videoId"].orEmpty()
                    if (!Regex("[A-Za-z0-9_-]{11}").matches(id)) throw UserMessageException("Vídeo inválido.")
                    val v = yt.video(id) ?: throw UserMessageException("Vídeo não encontrado.")
                    if (!v.embeddable) throw UserMessageException("Esse vídeo só toca dentro do YouTube. Escolha outra versão.")
                    val pos = QueueManager.add(QueueManager.newTrack(v, p["name"].orEmpty()))
                    json(QueueManager.toJson().put("position", pos))
                }

                uri.startsWith("/api/admin/") -> {
                    if (p["pw"] != prefs.adminPassword) {
                        return error(Response.Status.UNAUTHORIZED, "Senha incorreta.")
                    }
                    val id = p["id"]?.toLongOrNull() ?: -1L
                    when (uri.removePrefix("/api/admin/")) {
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
                        else -> return error(Response.Status.NOT_FOUND, "Comando desconhecido.")
                    }
                    json(QueueManager.toJson())
                }

                else -> error(Response.Status.NOT_FOUND, "Página não encontrada.")
            }
        } catch (e: QuotaException) {
            error(Response.Status.BAD_REQUEST, "As buscas de hoje acabaram. Cole o link do vídeo do YouTube aqui na busca.")
        } catch (e: UserMessageException) {
            error(Response.Status.BAD_REQUEST, e.message ?: "Erro.")
        } catch (e: Exception) {
            Log.e("JukeboxServer", "Erro em $uri", e)
            lastError = "v$APP_VERSION em $uri: " + Log.getStackTraceString(e).take(1500)
            error(Response.Status.INTERNAL_ERROR, "Erro: ${e.message}")
        }
    }

    /** Abra http://IP:8080/api/diag para ver o que está falhando. */
    private fun diagnose(): JSONObject {
        val o = JSONObject()
        o.put("versao", APP_VERSION)
        o.put("tvConectada", CastBridge.isConnected())
        o.put("modo", if (CastBridge.tvMode) "YouTube oficial" else "tela do bar")
        o.put("youtubeTv", LoungeController.status)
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

    private fun html(s: String): Response =
        NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", s)

    private fun json(o: JSONObject): Response =
        NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", o.toString()).apply {
            addHeader("Cache-Control", "no-store")
        }

    private fun error(status: Response.Status, msg: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", JSONObject().put("error", msg).toString())
}
