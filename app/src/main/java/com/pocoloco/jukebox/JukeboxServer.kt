package com.pocoloco.jukebox

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response

/** Site local que os clientes abrem pelo QR code (porta 8080). */
class JukeboxServer(context: Context, port: Int) : NanoHTTPD(port) {

    private val appContext = context.applicationContext

    init { JukeboxApi.init(appContext) }

    private val logo: ByteArray by lazy { appContext.assets.open("web/logo.png").use { it.readBytes() } }

    private val indexHtml: String by lazy {
        appContext.assets.open("web/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val p: Map<String, String> = session.parameters.mapValues { it.value.firstOrNull() ?: "" }

        return when {
            uri == "/" || uri == "/admin" ->
                NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", indexHtml)

            uri == "/logo.png" -> NanoHTTPD.newFixedLengthResponse(
                Response.Status.OK, "image/png", java.io.ByteArrayInputStream(logo), logo.size.toLong()
            ).apply { addHeader("Cache-Control", "max-age=86400") }

            else -> {
                val r = JukeboxApi.handle(uri, p)
                val status = when (r.code) {
                    200 -> Response.Status.OK
                    401 -> Response.Status.UNAUTHORIZED
                    404 -> Response.Status.NOT_FOUND
                    500 -> Response.Status.INTERNAL_ERROR
                    else -> Response.Status.BAD_REQUEST
                }
                NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", r.body.toString()).apply {
                    addHeader("Cache-Control", "no-store")
                }
            }
        }
    }
}
