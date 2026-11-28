package com.pocoloco.jukebox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Mantém o site da fila e a conexão com o Chromecast funcionando
 * com o app minimizado ou com a tela apagada.
 */
class JukeboxService : Service() {

    companion object {
        const val PORT = 8080
        private const val CHANNEL = "jukebox"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "com.pocoloco.jukebox.STOP"

        @Volatile var server: JukeboxServer? = null
            private set
        @Volatile var startError: String? = null
            private set
        @Volatile var running = false
            private set

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, JukeboxService::class.java))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val updateListener: () -> Unit = { updateNotification() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)

        QueueManager.barName = Prefs(this).barName
        CastBridge.init(this)

        if (server == null) {
            try {
                server = JukeboxServer(this, PORT).also { it.start(5000, false) }
                startError = null
            } catch (e: Exception) {
                Log.e("JukeboxService", "Falha ao abrir porta", e)
                startError = "Não consegui abrir a porta $PORT: ${e.message}"
            }
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jukebox::server").apply {
            setReferenceCounted(false); acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Jukebox::wifi").apply {
            setReferenceCounted(false); acquire()
        }

        CloudSync.start(this)

        QueueManager.listeners.add(updateListener)
        CastBridge.statusListeners.add(updateListener)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        CloudSync.stop()
        QueueManager.listeners.remove(updateListener)
        CastBridge.statusListeners.remove(updateListener)
        runCatching { server?.stop() }
        server = null
        runCatching { wakeLock?.release() }
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Jukebox ativo", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): android.app.Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, JukeboxService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val c = QueueManager.current
        val title = if (CastBridge.isConnected()) "Jukebox ativo · TV conectada" else "Jukebox ativo · TV desconectada"
        val text = (if (c != null) "▶ ${c.title}" else "Nada tocando") + " · fila: ${QueueManager.queueSize()}"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Desligar jukebox", stop)
            .build()
    }

    private fun updateNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        }
    }
}
