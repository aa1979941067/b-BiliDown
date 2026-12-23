package com.bilidown.app.download

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.bilidown.app.App
import com.bilidown.app.MainActivity
import com.bilidown.app.R
import com.bilidown.app.data.TaskState
import com.bilidown.app.util.formatEta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        App.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = buildBaseNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        DownloadManager.startProcessing()

        if (watcher == null || watcher?.isActive != true) {
            watcher = scope.launch {
                while (isActive) {
                    updateNotification()
                    if (!DownloadManager.hasWork()) {
                        delay(1200)
                        if (!DownloadManager.hasWork()) break
                    }
                    delay(500)
                }
                releaseWakeLock()
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                try {
                    NotificationManagerCompat.from(this@DownloadService).cancel(NOTIF_ID)
                } catch (_: Throwable) {
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseWakeLock()
        watcher?.cancel()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BiliDown:download").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildBaseNotification(): Notification {
        return NotificationCompat.Builder(this, App.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("B站下载器")
            .setContentText("准备下载…")
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification() {
        val tasks = DownloadManager.tasks.value
        val active = tasks.firstOrNull { it.state == TaskState.RUNNING }
            ?: tasks.firstOrNull { it.state == TaskState.QUEUED }
            ?: return
        val count = tasks.count { it.state == TaskState.RUNNING || it.state == TaskState.QUEUED }
        val title = active.title.take(28)
        val status = active.statusLine
        val text = when {
            active.cloud -> "${active.progress.toInt()}% · ${active.statusLine ?: "云端处理中"}" +
                (if (count > 1) " · 队列 $count" else "")
            active.state == TaskState.QUEUED -> "排队中 · 共 $count 个任务"
            status != null && status.contains("Merging", true) -> "正在合并音视频…"
            status != null && status.contains("ExtractAudio", true) -> "正在提取音频…"
            status != null && status.contains("Wi-Fi", true) -> "等待 Wi-Fi 连接…"
            else -> "${active.progress.toInt()}% · 剩余 ${formatEta(active.eta)}" +
                (active.speed?.let { " · $it" } ?: "") +
                (if (count > 1) " · 队列 $count" else "")
        }
        val builder = NotificationCompat.Builder(this, App.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (active.state == TaskState.RUNNING) {
            builder.setProgress(100, active.progress.toInt().coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, builder.build())
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val NOTIF_ID = 1001
    }
}
