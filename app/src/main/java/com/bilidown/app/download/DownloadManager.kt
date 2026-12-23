package com.bilidown.app.download

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import androidx.core.content.ContextCompat
import com.bilidown.app.cloud.CloudApi
import com.bilidown.app.data.DownloadTask
import com.bilidown.app.data.FormatInfo
import com.bilidown.app.data.HistoryItem
import com.bilidown.app.data.HistoryStore
import com.bilidown.app.data.Prefs
import com.bilidown.app.data.Quality
import com.bilidown.app.data.QualityProbe
import com.bilidown.app.data.TaskState
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object DownloadManager {

    sealed interface EngineState {
        data object Initializing : EngineState
        data object Ready : EngineState
        data class Error(val message: String) : EngineState
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()
    private val _engine = MutableStateFlow<EngineState>(EngineState.Initializing)
    val engine: StateFlow<EngineState> = _engine.asStateFlow()

    private val canceled: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = Any()
    private lateinit var app: Context
    private var engineStarted = false
    private var loopRunning = false

    private val mediaExts = setOf("mp4", "mkv", "webm", "m4a", "mp3", "flv")
    private val speedRegex = Regex("at\\s+([\\d.]+\\s*[KMGT]?i?B/s)")
    private val mergeRegex = Regex("Merging formats into \"(.+?)\"")
    private val extractRegex = Regex("\\[ExtractAudio\\] Destination: (.+)")
    private val alreadyRegex = Regex("\\[download\\] (.+?) has already been downloaded")
    private val destRegex = Regex("\\[download\\] Destination: (.+)")

    fun init(context: Context) {
        app = context.applicationContext
        startEngineIfNeeded()
    }

    private fun startEngineIfNeeded() {
        val shouldStart = synchronized(lock) {
            if (engineStarted) false else {
                engineStarted = true
                true
            }
        }
        if (!shouldStart) return
        _engine.value = EngineState.Initializing
        scope.launch {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                _engine.value = EngineState.Ready
            } catch (t: Throwable) {
                _engine.value = EngineState.Error(t.message ?: "下载引擎初始化失败")
            }
        }
    }

    fun retryEngine() {
        synchronized(lock) { engineStarted = false }
        startEngineIfNeeded()
        startProcessing()
    }

    fun hasWork(): Boolean = _tasks.value.any { it.state == TaskState.QUEUED || it.state == TaskState.RUNNING }

    fun enqueue(task: DownloadTask) {
        _tasks.update { listOf(task) + it }
        startProcessing()
        startService()
    }

    fun retry(taskId: String) {
        canceled.remove(taskId)
        update(taskId) {
            it.copy(
                state = TaskState.QUEUED,
                progress = 0f,
                eta = -1,
                speed = null,
                statusLine = null,
                error = null,
                outputPath = null,
                outputSize = 0,
                startedAt = 0
            )
        }
        startProcessing()
        startService()
    }

    fun cancel(taskId: String) {
        canceled.add(taskId)
        val t = _tasks.value.firstOrNull { it.id == taskId } ?: return
        when (t.state) {
            TaskState.RUNNING -> {
                if (t.cloud) {
                    update(taskId) { it.copy(statusLine = "正在取消…") }
                    scope.launch { CloudApi.deleteJob(taskId) }
                } else {
                    try {
                        YoutubeDL.getInstance().destroyProcessById(taskId)
                    } catch (_: Throwable) {
                    }
                    update(taskId) { it.copy(statusLine = "正在取消…") }
                }
            }
            TaskState.QUEUED -> {
                update(taskId) { it.copy(state = TaskState.CANCELED) }
                if (t.cloud) scope.launch { CloudApi.deleteJob(taskId) }
            }
            else -> {
            }
        }
    }

    fun remove(taskId: String) {
        canceled.add(taskId)
        val t = _tasks.value.firstOrNull { it.id == taskId }
        if (t?.state == TaskState.RUNNING) {
            if (t.cloud) {
                scope.launch { CloudApi.deleteJob(taskId) }
            } else {
                try {
                    YoutubeDL.getInstance().destroyProcessById(taskId)
                } catch (_: Throwable) {
                }
            }
        } else if (t?.cloud == true && t.state == TaskState.QUEUED) {
            scope.launch { CloudApi.deleteJob(taskId) }
        }
        _tasks.update { list -> list.filterNot { it.id == taskId } }
    }

    private fun update(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun startService() {
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        } catch (_: Throwable) {
        }
    }

    fun startProcessing() {
        val start = synchronized(lock) {
            if (loopRunning) false else {
                loopRunning = true
                true
            }
        }
        if (!start) return
        scope.launch {
            try {
                while (isActive) {
                    val e = _engine.value
                    if (e !is EngineState.Ready) {
                        // 云下载任务不依赖本地 yt-dlp 引擎，可以先行处理
                        val cloudNext = _tasks.value
                            .filter { it.cloud && it.state == TaskState.QUEUED && it.id !in canceled }
                            .minByOrNull { it.createdAt }
                        if (cloudNext != null) {
                            runTask(cloudNext)
                            continue
                        }
                        if (e is EngineState.Error) {
                            _tasks.update { list ->
                                list.map {
                                    if (!it.cloud && it.state == TaskState.QUEUED && it.id !in canceled) {
                                        it.copy(
                                            state = TaskState.FAILED,
                                            error = "下载引擎初始化失败：${e.message}"
                                        )
                                    } else it
                                }
                            }
                            break
                        }
                        delay(250)
                        continue
                    }
                    val next = _tasks.value
                        .filter { it.state == TaskState.QUEUED && it.id !in canceled }
                        .minByOrNull { it.createdAt } ?: break
                    runTask(next)
                }
            } finally {
                val again = synchronized(lock) {
                    loopRunning = false
                    _tasks.value.any { it.state == TaskState.QUEUED && it.id !in canceled } &&
                        _engine.value is EngineState.Ready
                }
                if (again) startProcessing()
            }
        }
    }

    private suspend fun runTask(task: DownloadTask) {
        if (task.id in canceled) return
        update(task.id) {
            it.copy(
                state = TaskState.RUNNING,
                progress = 0f,
                eta = -1,
                speed = null,
                error = null,
                statusLine = null,
                startedAt = System.currentTimeMillis()
            )
        }
        try {
            if (Prefs.wifiOnly() && !isOnWifi()) {
                while (!isOnWifi()) {
                    if (task.id in canceled) {
                        update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null) }
                        return
                    }
                    update(task.id) { it.copy(statusLine = "等待 Wi-Fi 连接…") }
                    delay(800)
                }
            }

            if (task.cloud) {
                runCloudTask(task)
                return
            }

            val dir = downloadDir()
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("无法创建下载目录：${dir.absolutePath}")
            }

            val request = YoutubeDLRequest(task.url)
            // 文件名带分辨率/音频标记，避免不同清晰度共用一个文件名时
            // yt-dlp 看到旧文件已存在而直接跳过（导致换清晰度后文件大小不变）
            val nameTemplate = if (task.quality == Quality.AUDIO) {
                "%(title).48s [%(id)s] [audio].%(ext)s"
            } else {
                "%(title).48s [%(id)s] [%(resolution)s].%(ext)s"
            }
            request.addOption("-o", File(dir, nameTemplate).absolutePath)
            request.addOption("--force-overwrites")
            request.addOption("--newline")
            request.addOption("--no-mtime")
            request.addOption("--merge-output-format", "mp4")
            request.addOption("--no-cache-dir")
            request.addOption("--retries", "5")
            request.addOption("--fragment-retries", "5")

            if (task.quality == Quality.AUDIO) {
                request.addOption("-f", "ba/b")
                request.addOption("-x")
                request.addOption("--audio-format", "m4a")
                request.addOption("--audio-quality", "0")
            } else {
                request.addOption("-f", task.quality.format)
                request.addOption("-S", if (Prefs.preferH264()) "res,vcodec:h264,acodec:aac" else "res")
                if (Prefs.writeSubs()) {
                    request.addOption("--write-subs")
                    request.addOption("--sub-langs", "zh-Hans,zh-CN,zh,ai-zh")
                    request.addOption("--convert-subs", "srt")
                }
            }
            writeCookieFile()?.let { request.addOption("--cookies", it.absolutePath) }

            val startedAt = System.currentTimeMillis()
            var lastUi = 0L
            var lastProgress = 0f

            val response = YoutubeDL.getInstance().execute(request, task.id) { progress, eta, line ->
                val now = System.currentTimeMillis()
                val l = line ?: ""
                val speed = speedRegex.find(l)?.groupValues?.get(1)
                val raw = if (progress.isNaN() || progress < 0f) lastProgress else progress
                if (raw > lastProgress) lastProgress = raw.coerceAtMost(100f)
                if (now - lastUi > 300 || lastProgress >= 100f) {
                    lastUi = now
                    val status = l.trim().takeIf {
                        it.contains("Merging", true) ||
                            it.contains("ExtractAudio", true) ||
                            it.contains("[download] Destination", true)
                    }
                    update(task.id) {
                        it.copy(
                            progress = lastProgress,
                            eta = eta,
                            speed = speed ?: it.speed,
                            statusLine = status ?: it.statusLine
                        )
                    }
                }
            }

            if (task.id in canceled) {
                update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
                return
            }

            val outFile = findOutput(response.out, dir, startedAt)
                ?: throw IllegalStateException("下载完成但未找到输出文件")
            val size = outFile.length()
            update(task.id) {
                it.copy(
                    state = TaskState.DONE,
                    progress = 100f,
                    eta = 0,
                    speed = null,
                    statusLine = null,
                    outputPath = outFile.absolutePath,
                    outputSize = size
                )
            }
            val mime = if (task.quality == Quality.AUDIO) "audio/mp4" else "video/mp4"
            try {
                MediaScannerConnection.scanFile(app, arrayOf(outFile.absolutePath), arrayOf(mime), null)
            } catch (_: Throwable) {
            }
            HistoryStore.add(
                HistoryItem(
                    id = task.id,
                    title = outFile.nameWithoutExtension,
                    bvid = task.bvid,
                    quality = task.quality.label,
                    path = outFile.absolutePath,
                    size = size,
                    time = System.currentTimeMillis(),
                    cover = task.cover
                )
            )
        } catch (e: YoutubeDL.CanceledException) {
            update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
        } catch (e: CancellationException) {
            update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
            throw e
        } catch (t: Throwable) {
            if (task.id in canceled) {
                update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
            } else {
                update(task.id) {
                    it.copy(
                        state = TaskState.FAILED,
                        statusLine = null,
                        speed = null,
                        error = friendlyError(t)
                    )
                }
            }
        } finally {
            canceled.remove(task.id)
        }
    }

    private suspend fun runCloudTask(task: DownloadTask) {
        try {
            var job = CloudApi.createJob(task.id, task.url, task.quality.id, task.title)
            var pollFailures = 0
            while (true) {
                if (task.id in canceled) {
                    CloudApi.deleteJob(task.id)
                    update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
                    return
                }
                when (job.state) {
                    "done" -> break
                    "error", "canceled" -> throw IllegalStateException(job.error ?: "云端下载失败")
                    else -> {
                        update(task.id) {
                            it.copy(
                                state = TaskState.RUNNING,
                                progress = job.progress.toFloat().coerceIn(0f, 95f),
                                statusLine = job.phase.ifBlank { "云端处理中…" },
                                speed = null,
                                eta = -1
                            )
                        }
                        delay(1200)
                        if (task.id in canceled) continue
                        try {
                            job = CloudApi.getJob(task.id)
                            pollFailures = 0
                        } catch (e: Exception) {
                            if (task.id in canceled) continue
                            pollFailures++
                            if (pollFailures >= 5) throw e
                        }
                    }
                }
            }
            val dir = downloadDir()
            if (!dir.exists() && !dir.mkdirs()) {
                throw IllegalStateException("无法创建下载目录：${dir.absolutePath}")
            }
            update(task.id) {
                it.copy(state = TaskState.RUNNING, progress = 95f, statusLine = "从云端取回手机", speed = null)
            }
            val file = CloudApi.downloadFile(
                job = job,
                destDir = dir,
                onProgress = { done, total ->
                    val p = if (total > 0) 95f + (done * 5f / total) else 95f
                    update(task.id) {
                        it.copy(progress = p.coerceIn(95f, 100f), statusLine = "从云端取回手机")
                    }
                },
                canceled = { task.id in canceled }
            )
            if (task.id in canceled) {
                file.delete()
                CloudApi.deleteJob(task.id)
                update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
                return
            }
            val size = file.length()
            update(task.id) {
                it.copy(
                    state = TaskState.DONE,
                    progress = 100f,
                    eta = 0,
                    speed = null,
                    statusLine = null,
                    outputPath = file.absolutePath,
                    outputSize = size
                )
            }
            val mime = if (task.quality == Quality.AUDIO) "audio/mp4" else "video/mp4"
            try {
                MediaScannerConnection.scanFile(app, arrayOf(file.absolutePath), arrayOf(mime), null)
            } catch (_: Throwable) {
            }
            HistoryStore.add(
                HistoryItem(
                    id = task.id,
                    title = file.nameWithoutExtension,
                    bvid = task.bvid,
                    quality = "云·${task.quality.label}",
                    path = file.absolutePath,
                    size = size,
                    time = System.currentTimeMillis(),
                    cover = task.cover
                )
            )
            CloudApi.deleteJob(task.id)
        } catch (e: InterruptedException) {
            CloudApi.deleteJob(task.id)
            update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
        } catch (e: CancellationException) {
            CloudApi.deleteJob(task.id)
            throw e
        } catch (t: Throwable) {
            if (task.id in canceled) {
                update(task.id) { it.copy(state = TaskState.CANCELED, statusLine = null, speed = null) }
            } else {
                throw t
            }
        }
    }

    private fun findOutput(out: String, dir: File, startedAt: Long): File? {
        for (p in listOf(mergeRegex, extractRegex, alreadyRegex, destRegex)) {
            val m = p.findAll(out).lastOrNull() ?: continue
            val f = File(m.groupValues[1].trim().trim('"'))
            if (f.exists() && f.length() > 0) return f
        }
        return dir.listFiles()
            ?.filter {
                it.isFile && !it.name.endsWith(".part") &&
                    it.extension.lowercase() in mediaExts &&
                    it.lastModified() >= startedAt - 3000
            }
            ?.maxByOrNull { it.lastModified() }
    }

    private fun friendlyError(t: Throwable): String {
        val raw = (t.message ?: t.javaClass.simpleName).trim()
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val err = lines.lastOrNull { it.startsWith("ERROR:") } ?: lines.lastOrNull() ?: raw
        return err.removePrefix("ERROR:").trim().take(300)
    }

    private fun isOnWifi(): Boolean {
        return try {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Throwable) {
            true
        }
    }

    private fun writeCookieFile(): File? {
        val header = Prefs.cookieHeader().trim()
        if (header.isEmpty()) return null
        val pairs = header.split(";")
            .map { it.trim() }
            .filter { it.contains("=") }
            .mapNotNull {
                val i = it.indexOf('=')
                val k = it.substring(0, i).trim()
                val v = it.substring(i + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) k to v else null
            }
        if (pairs.isEmpty()) return null
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        pairs.forEach { (k, v) ->
            sb.append(".bilibili.com\tTRUE\t/\tTRUE\t2147483647\t").append(k).append('\t').append(v).append('\n')
        }
        val f = File(app.filesDir, "bili_cookies.txt")
        f.writeText(sb.toString())
        return f
    }

    @Suppress("DEPRECATION")
    fun downloadDir(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "BiliDown")

    suspend fun probeFormats(url: String): QualityProbe = withContext(Dispatchers.IO) {
        val request = YoutubeDLRequest(url)
        writeCookieFile()?.let { request.addOption("--cookies", it.absolutePath) }
        request.addOption("--no-warnings")
        val info = YoutubeDL.getInstance().getInfo(request)
        val formats = info.formats.orEmpty()
            .filter { it.height > 0 && (it.vcodec ?: "none") != "none" }
            .map {
                FormatInfo(
                    height = it.height,
                    formatId = it.formatId ?: "",
                    vcodec = (it.vcodec ?: "").substringBefore('.'),
                    note = (it.formatNote ?: "").trim(),
                    tbr = it.tbr
                )
            }
            .distinctBy { it.formatId.ifBlank { "${it.height}-${it.vcodec}-${it.tbr}" } }
            .sortedWith(compareByDescending<FormatInfo> { it.height }.thenByDescending { it.tbr })
        val bestAudio = info.formats.orEmpty()
            .filter { (it.vcodec ?: "none") == "none" && (it.acodec ?: "none") != "none" }
            .maxByOrNull { it.abr }
        QualityProbe(
            formats = formats,
            audio = bestAudio?.let { "${it.ext ?: "m4a"} · ${it.abr}k" }
        )
    }

    suspend fun currentYtdlpVersion(): String? = withContext(Dispatchers.IO) {
        try {
            val req = YoutubeDLRequest("https://www.bilibili.com")
            req.addOption("--version")
            val resp = YoutubeDL.getInstance().execute(req)
            resp.out.trim().lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }
}
