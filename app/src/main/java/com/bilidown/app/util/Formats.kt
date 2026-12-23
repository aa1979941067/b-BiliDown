package com.bilidown.app.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatDuration(sec: Int): String {
    if (sec <= 0) return "0:00"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(n: Long): String = when {
    n >= 100_000_000L -> "%.1f亿".format(Locale.CHINA, n / 100_000_000.0)
    n >= 10_000L -> "%.1f万".format(Locale.CHINA, n / 10_000.0)
    else -> n.toString()
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(Locale.US, bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(Locale.US, bytes / 1048576.0)
    bytes >= 1024L -> "%.0f KB".format(Locale.US, bytes / 1024.0)
    else -> "$bytes B"
}

fun formatEta(eta: Long): String = if (eta < 0) "--:--" else "%d:%02d".format(eta / 60, eta % 60)

fun formatTime(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
