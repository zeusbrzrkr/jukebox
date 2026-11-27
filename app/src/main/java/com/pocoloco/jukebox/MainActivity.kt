package com.pocoloco.jukebox

import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory

class MainActivity : AppCompatActivity() {

    companion object {
        const val PORT = 8080
        private var server: JukeboxServer? = null
    }

    private lateinit var prefs: Prefs
    private lateinit var castStatus: TextView
    private lateinit var nowPlaying: TextView
    private lateinit var btnPause: Button

    private val refreshListener: () -> Unit = { runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        prefs = Prefs(this)
        QueueManager.barName = prefs.barName
        castStatus = findViewById(R.id.castStatus)
        nowPlaying = findViewById(R.id.nowPlaying)
        btnPause = findViewById(R.id.btnPause)

        CastButtonFactory.setUpMediaRouteButton(applicationContext, findViewById<MediaRouteButton>(R.id.castButton))
        CastBridge.init(this)

        startServer()
        setupQr()
        setupSettings()

        btnPause.setOnClickListener { QueueManager.setPaused(!QueueManager.paused) }
        findViewById<Button>(R.id.btnSkip).setOnClickListener { QueueManager.skip() }

        QueueManager.listeners.add(refreshListener)
        CastBridge.statusListeners.add(refreshListener)
        refresh()
    }

    override fun onDestroy() {
        QueueManager.listeners.remove(refreshListener)
        CastBridge.statusListeners.remove(refreshListener)
        super.onDestroy()
    }

    private fun startServer() {
        if (server != null) return
        try {
            server = JukeboxServer(this, PORT).also { it.start(5000, false) }
        } catch (e: Exception) {
            Toast.makeText(this, "Não consegui abrir a porta $PORT: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun setupQr() {
        val ip = Util.localIp()
        val urlView = findViewById<TextView>(R.id.joinUrl)
        if (ip == null) {
            urlView.text = "Conecte este aparelho ao Wi-Fi do bar e reabra o app."
            return
        }
        val url = "http://$ip:$PORT"
        urlView.text = "$url\nPainel do dono: $url/admin"
        CastBridge.joinUrl = url
        findViewById<ImageView>(R.id.qr).setImageBitmap(Util.qrBitmap(url, 600))
        CastBridge.qrDataUrl = Util.toDataUrl(Util.qrBitmap(url, 240))
    }

    private fun setupSettings() {
        val barName = findViewById<EditText>(R.id.barName)
        val apiKey = findViewById<EditText>(R.id.apiKey)
        val receiverId = findViewById<EditText>(R.id.receiverId)
        val adminPw = findViewById<EditText>(R.id.adminPw)
        barName.setText(prefs.barName)
        apiKey.setText(prefs.apiKey)
        receiverId.setText(prefs.receiverAppId)
        adminPw.setText(prefs.adminPassword)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val idChanged = receiverId.text.toString().trim().uppercase() != prefs.receiverAppId
            prefs.barName = barName.text.toString()
            prefs.apiKey = apiKey.text.toString()
            prefs.receiverAppId = receiverId.text.toString()
            prefs.adminPassword = adminPw.text.toString().ifBlank { "1234" }
            QueueManager.barName = prefs.barName
            val msg = if (idChanged) "Salvo! Feche o app totalmente e abra de novo para usar o novo ID do Cast."
            else "Salvo!"
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    private fun refresh() {
        castStatus.text = if (CastBridge.isConnected()) "Chromecast: conectado ✅" else "Chromecast: desconectado (toque no ícone ➜)"
        val c = QueueManager.current
        val n = QueueManager.queueSize()
        nowPlaying.text = buildString {
            append(if (c != null) "▶ ${c.title}\n   pedida por ${c.addedBy}" else "Nada tocando.")
            append("\n\nNa fila: $n música(s)")
        }
        btnPause.text = if (QueueManager.paused) "Continuar" else "Pausar"

        val hint = findViewById<TextView>(R.id.hint)
        hint.text = when {
            prefs.receiverAppId.isBlank() -> "⚠ Falta o ID do app receptor do Cast. Veja o passo 4 do guia."
            prefs.apiKey.isBlank() -> "⚠ Falta a chave da API do YouTube. Sem ela os clientes não conseguem adicionar músicas."
            else -> "Mantenha este aparelho carregando, com o app aberto e no mesmo Wi-Fi dos clientes."
        }
    }
}
