package com.bilidown.app.data

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    fun defaultQuality(): String = sp.getString("quality", "best") ?: "best"
    fun setDefaultQuality(id: String) = sp.edit().putString("quality", id).apply()

    fun preferH264(): Boolean = sp.getBoolean("h264", true)
    fun setPreferH264(v: Boolean) = sp.edit().putBoolean("h264", v).apply()

    fun wifiOnly(): Boolean = sp.getBoolean("wifi_only", false)
    fun setWifiOnly(v: Boolean) = sp.edit().putBoolean("wifi_only", v).apply()

    fun writeSubs(): Boolean = sp.getBoolean("write_subs", false)
    fun setWriteSubs(v: Boolean) = sp.edit().putBoolean("write_subs", v).apply()

    fun cookieHeader(): String = sp.getString("cookie_header", "") ?: ""
    fun setCookieHeader(v: String) = sp.edit().putString("cookie_header", v.trim()).apply()

    fun lastLink(): String = sp.getString("last_link", "") ?: ""
    fun setLastLink(v: String) = sp.edit().putString("last_link", v.trim()).apply()

    fun cookieUid(): String? = cookieHeader()
        .split(";")
        .map { it.trim() }
        .firstOrNull { it.startsWith("DedeUserID=") }
        ?.substringAfter("=")
        ?.takeIf { it.isNotBlank() }
}
