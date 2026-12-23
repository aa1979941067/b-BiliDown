package com.bilidown.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.bilidown.app.data.HistoryStore
import com.bilidown.app.data.Prefs
import com.bilidown.app.download.DownloadManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        HistoryStore.init(this)
        ensureChannel(this)
        DownloadManager.init(this)
    }

    companion object {
        const val CHANNEL_ID = "download"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "下载通知",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "显示下载进度"
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }
    }
}
