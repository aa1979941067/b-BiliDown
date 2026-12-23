package com.bilidown.app.data

enum class Quality(val id: String, val label: String, val format: String) {
    BEST("best", "最高画质", "bv*+ba/b"),

    // 用 width/height 同时限制：竖屏视频（如 1080x1920）的 height 是 1920，
    // 只用 height<=1080 会把竖屏 1080P 过滤掉，只剩 480x852。
    P1080("1080", "1080P", "bv*[width<=1920][height<=1920]+ba/b[width<=1920][height<=1920]"),
    P720("720", "720P", "bv*[width<=1280][height<=1280]+ba/b[width<=1280][height<=1280]"),
    P480("480", "480P", "bv*[width<=852][height<=852]+ba/b[width<=852][height<=852]"),
    P360("360", "360P", "bv*[width<=640][height<=640]+ba/b[width<=640][height<=640]"),
    AUDIO("audio", "仅音频", "ba/b");

    companion object {
        fun fromId(id: String?): Quality = entries.firstOrNull { it.id == id } ?: P1080
    }
}

data class BiliPage(
    val index: Int,
    val cid: Long,
    val title: String,
    val duration: Int,
    val epId: Long = 0
)

data class BiliVideo(
    val bvid: String,
    val aid: Long,
    val title: String,
    val cover: String,
    val owner: String,
    val duration: Int,
    val view: Long,
    val like: Long,
    val pages: List<BiliPage>,
    val selectedPage: Int?,
    val isBangumi: Boolean = false
)

enum class TaskState { QUEUED, RUNNING, DONE, FAILED, CANCELED }

data class DownloadTask(
    val id: String,
    val url: String,
    val bvid: String,
    val title: String,
    val uploader: String,
    val cover: String,
    val quality: Quality,
    val cloud: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val state: TaskState = TaskState.QUEUED,
    val progress: Float = 0f,
    val eta: Long = -1L,
    val speed: String? = null,
    val statusLine: String? = null,
    val error: String? = null,
    val outputPath: String? = null,
    val outputSize: Long = 0L,
    val startedAt: Long = 0L
)

data class HistoryItem(
    val id: String,
    val title: String,
    val bvid: String,
    val quality: String,
    val path: String,
    val size: Long,
    val time: Long,
    val cover: String
)

data class LoginInfo(
    val isLogin: Boolean,
    val uname: String,
    val uid: Long,
    val isVip: Boolean,
    val vipLabel: String
)

data class FormatInfo(
    val height: Int,
    val formatId: String,
    val vcodec: String,
    val note: String,
    val tbr: Int = 0
)

data class QualityProbe(
    val formats: List<FormatInfo>,
    val audio: String?
)
