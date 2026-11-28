package com.pocoloco.jukebox

import android.content.Context

const val APP_VERSION = "2.0"
const val YOUTUBE_RECEIVER_ID = "233637DE"

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("jukebox", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    var receiverAppId: String
        get() = sp.getString("receiverAppId", "B438C1D1") ?: "B438C1D1"
        set(v) = sp.edit().putString("receiverAppId", v.trim().uppercase()).apply()

    var adminPassword: String
        get() = sp.getString("adminPassword", "1234") ?: "1234"
        set(v) = sp.edit().putString("adminPassword", v.trim()).apply()

    /** true = controla o app oficial do YouTube na TV; false = tela própria do bar. */
    var youtubeTvMode: Boolean
        get() = sp.getBoolean("youtubeTvMode", true)
        set(v) = sp.edit().putBoolean("youtubeTvMode", v).apply()

    var barName: String
        get() = sp.getString("barName", "1 Poço Loco") ?: "1 Poço Loco"
        set(v) = sp.edit().putString("barName", v.trim()).apply()
}
