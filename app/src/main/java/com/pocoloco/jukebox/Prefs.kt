package com.pocoloco.jukebox

import android.content.Context

const val APP_VERSION = "1.7"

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

    var barName: String
        get() = sp.getString("barName", "1 Poço Loco") ?: "1 Poço Loco"
        set(v) = sp.edit().putString("barName", v.trim()).apply()
}
