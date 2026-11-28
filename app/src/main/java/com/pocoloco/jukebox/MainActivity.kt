package com.pocoloco.jukebox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory

class MainActivity : AppCompatActivity() {

    companion object {
        const val PORT = JukeboxService.PORT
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

        askNotificationPermission()
        JukeboxService.start(this)
        askBatteryExemption()
        setupQr()
        setupSettings()

        btnPause.setOnClickListener { QueueManager.setPaused(!QueueManager.paused) }
        findViewById<Button>(R.id.btnSkip).setOnClickListener { QueueManager.skip() }
        findViewById<Button>(R.id.btnPrev).setOnClickListener { QueueManager.previous() }

        QueueManager.listeners.add(refreshListener)
        CastBridge.statusListeners.add(refreshListener)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        // Se o jukebox foi desligado pela notificação, reabrir o app liga de novo.
        if (!JukeboxService.running) JukeboxService.start(this)
        refresh()
    }

    override fun onDestroy() {
        QueueManager.listeners.remove(refreshListener)
        CastBridge.statusListeners.remove(refreshListener)
        super.onDestroy()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** Pede para o Android não "economizar bateria" matando o jukebox em segundo plano. */
    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        }
    }

    private fun setupQr() {
        val urlView = findViewById<TextView>(R.id.joinUrl)
        val qr = findViewById<ImageView>(R.id.qr)
        val ip = Util.localIp()
        val localUrl = ip?.let { "http://$it:$PORT" }
        val url: String
        val text: String
        if (prefs.cloudEnabled) {
            val code = prefs.partyCode
            url = CloudSync.guestUrl(code)
            text = "Código da festa: $code\n$url\nPainel do dono: ${CloudSync.adminUrl(code)}" +
                (localUrl?.let { "\n(Rede local também funciona: $it)" } ?: "")
        } else {
            if (localUrl == null) {
                urlView.text = "Conecte este aparelho ao Wi-Fi do bar e reabra o app."
                qr.setImageBitmap(null)
                return
            }
            url = localUrl
            text = "$url\nPainel do dono: $url/admin"
        }
        urlView.text = text
        CastBridge.joinUrl = url
        qr.setImageBitmap(Util.qrBitmap(url, 600))
        CastBridge.qrDataUrl = Util.toDataUrl(Util.qrBitmap(url, 240))
    }

    private fun setupSettings() {
        val barName = findViewById<EditText>(R.id.barName)
        val apiKey = findViewById<EditText>(R.id.apiKey)
        val receiverId = findViewById<EditText>(R.id.receiverId)
        val adminPw = findViewById<EditText>(R.id.adminPw)
        val cloud = findViewById<android.widget.CheckBox>(R.id.cloudEnabled)
        val codeView = findViewById<TextView>(R.id.partyCode)
        cloud.isChecked = prefs.cloudEnabled
        codeView.text = "Código da festa: ${prefs.partyCode}"
        findViewById<Button>(R.id.btnNewCode).setOnClickListener {
            val old = prefs.partyCode
            prefs.partyCode = CloudSync.newCode()
            CloudSync.deleteParty(old)
            codeView.text = "Código da festa: ${prefs.partyCode}"
            CloudSync.start(this)
            setupQr()
            Toast.makeText(this, "Novo código: ${prefs.partyCode}. O QR antigo parou de funcionar.", Toast.LENGTH_LONG).show()
        }
        val modeYoutube = findViewById<android.widget.RadioButton>(R.id.modeYoutube)
        val modeBar = findViewById<android.widget.RadioButton>(R.id.modeBar)
        if (prefs.youtubeTvMode) modeYoutube.isChecked = true else modeBar.isChecked = true
        barName.setText(prefs.barName)
        apiKey.setText(prefs.apiKey)
        receiverId.setText(prefs.receiverAppId)
        adminPw.setText(prefs.adminPassword)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val idChanged = receiverId.text.toString().trim().uppercase() != prefs.receiverAppId ||
                modeYoutube.isChecked != prefs.youtubeTvMode
            prefs.youtubeTvMode = modeYoutube.isChecked
            prefs.cloudEnabled = cloud.isChecked
            CloudSync.start(this)
            setupQr()
            prefs.barName = barName.text.toString()
            prefs.apiKey = apiKey.text.toString()
            prefs.receiverAppId = receiverId.text.toString()
            prefs.adminPassword = adminPw.text.toString().ifBlank { "1234" }
            QueueManager.barName = prefs.barName
            val msg = if (idChanged) "Salvo! Toque em \"Desligar jukebox\" na notificação, feche o app e abra de novo para trocar o modo da TV."
            else "Salvo!"
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    private fun refresh() {
        castStatus.text = (if (CastBridge.isConnected()) "Chromecast: conectado ✅" else "Chromecast: desconectado (toque no ícone ➜)") +
            "\nVersão $APP_VERSION"
        val c = QueueManager.current
        val n = QueueManager.queueSize()
        nowPlaying.text = buildString {
            append(if (c != null) "▶ ${c.title}\n   pedida por ${c.addedBy}" else "Nada tocando.")
            append("\n\nNa fila: $n música(s)")
        }
        btnPause.text = if (QueueManager.paused) "Continuar" else "Pausar"

        val hint = findViewById<TextView>(R.id.hint)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        hint.text = when {
            JukeboxService.startError != null -> "⚠ ${JukeboxService.startError}"
            CastBridge.tvMode && !CastBridge.isConnected() ->
                "Modo YouTube oficial: toque no ícone de transmitir e escolha o Chromecast. Dica: para usar sua conta Premium, primeiro transmita qualquer vídeo pelo app do YouTube logado e depois conecte o Jukebox. ${LoungeController.status}"
            !CastBridge.tvMode && prefs.receiverAppId.isBlank() -> "⚠ Falta o ID do app receptor do Cast. Veja o passo 4 do guia."
            prefs.apiKey.isBlank() -> "⚠ Falta a chave da API do YouTube. Sem ela os clientes não conseguem adicionar músicas."
            !pm.isIgnoringBatteryOptimizations(packageName) ->
                "⚠ A economia de bateria pode desligar o jukebox em segundo plano. Libere em Configurações → Apps → Jukebox → Bateria → Sem restrições."
            prefs.cloudEnabled && !CloudSync.status.startsWith("online") -> "Nuvem: ${CloudSync.status}"
            else -> "Pode minimizar o app. Ele continua funcionando enquanto a notificação \"Jukebox ativo\" estiver aparecendo. Deixe o aparelho carregando e no mesmo Wi-Fi dos clientes."
        }
    }
}
