package com.bilidown.app.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bilidown.app.cloud.CloudApi
import com.bilidown.app.data.BiliApi
import com.bilidown.app.data.Prefs
import com.bilidown.app.data.Quality
import com.bilidown.app.download.DownloadManager
import com.bilidown.app.update.AppUpdater
import com.bilidown.app.util.formatSize
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val appCtx = context.applicationContext
    val scope = rememberCoroutineScope()
    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.2.0"
        } catch (_: Exception) {
            "1.2.0"
        }
    }
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val engine by DownloadManager.engine.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    var qualityId by remember { mutableStateOf(Prefs.defaultQuality()) }
    var preferH264 by remember { mutableStateOf(Prefs.preferH264()) }
    var wifiOnly by remember { mutableStateOf(Prefs.wifiOnly()) }
    var writeSubs by remember { mutableStateOf(Prefs.writeSubs()) }
    var cookie by remember { mutableStateOf(Prefs.cookieHeader()) }
    var showLogin by remember { mutableStateOf(false) }
    var showCookieEdit by remember { mutableStateOf(false) }
    var ytdlpVersion by remember { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var checkingLogin by remember { mutableStateOf(false) }
    var loginCheck by remember { mutableStateOf<String?>(null) }
    var probeLink by remember { mutableStateOf(Prefs.lastLink()) }
    var probing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<String?>(null) }
    var cloudQuota by remember { mutableStateOf<CloudApi.CloudQuota?>(null) }
    var cloudLoading by remember { mutableStateOf(false) }
    var cloudUploading by remember { mutableStateOf(false) }
    var cloudMsg by remember { mutableStateOf<String?>(null) }

    val refreshCloud: () -> Unit = {
        cloudLoading = true
        scope.launch {
            try {
                cloudQuota = withContext(Dispatchers.IO) { CloudApi.quota() }
                cloudMsg = null
            } catch (e: Exception) {
                cloudMsg = "云下载服务不可用：${e.message?.take(100) ?: "网络错误"}"
            } finally {
                cloudLoading = false
            }
        }
    }

    val uid = remember(cookie) {
        cookie.split(";").map { it.trim() }.firstOrNull { it.startsWith("DedeUserID=") }?.substringAfter("=")
    }

    LaunchedEffect(engine) {
        if (engine is DownloadManager.EngineState.Ready) {
            ytdlpVersion = DownloadManager.currentYtdlpVersion()
        }
    }

    LaunchedEffect(Unit) { refreshCloud() }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { SectionTitle("下载", Modifier.padding(start = 18.dp, end = 16.dp, top = 4.dp)) }
            item {
                SettingsCard(
                    title = "默认画质",
                    subtitle = "解析视频后默认选中的清晰度",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Quality.entries.forEach { q ->
                            val sel = qualityId == q.id
                            FilterChip(
                                selected = sel,
                                onClick = {
                                    qualityId = q.id
                                    Prefs.setDefaultQuality(q.id)
                                },
                                label = { Text(q.label) },
                                leadingIcon = if (sel) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null
                            )
                        }
                    }
                }
            }
            item {
                SettingsCard(
                    title = "下载选项",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    SwitchRow(
                        title = "优先 H.264 编码",
                        subtitle = "兼容性更好，部分设备播放更流畅",
                        checked = preferH264,
                        onCheckedChange = {
                            preferH264 = it
                            Prefs.setPreferH264(it)
                        }
                    )
                    SwitchRow(
                        title = "仅 Wi-Fi 下载",
                        subtitle = "使用移动网络时任务会暂停等待 Wi-Fi",
                        checked = wifiOnly,
                        onCheckedChange = {
                            wifiOnly = it
                            Prefs.setWifiOnly(it)
                        }
                    )
                    SwitchRow(
                        title = "同时下载字幕（如有）",
                        subtitle = "把 B 站 CC 字幕保存为 SRT 文件（视频本身需有字幕）",
                        checked = writeSubs,
                        onCheckedChange = {
                            writeSubs = it
                            Prefs.setWriteSubs(it)
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "保存位置：Download/BiliDown（在手机「文件管理 → 下载」中可见）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item { SectionTitle("哔哩哔哩账号（可选）", Modifier.padding(start = 18.dp, end = 16.dp, top = 6.dp)) }
            item {
                SettingsCard(
                    title = if (cookie.isBlank()) "未登录" else "已保存登录信息" + (uid?.let { "（UID $it）" } ?: ""),
                    subtitle = "未登录最高 480P；登录并开通大会员后可解锁更高清晰度（以 B 站实际提供为准）。Cookie 只保存在本机，不会上传。",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showLogin = true }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Rounded.Person, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("登录 B 站")
                        }
                        OutlinedButton(onClick = { showCookieEdit = true }, shape = RoundedCornerShape(12.dp)) {
                            Text("手动粘贴 Cookie")
                        }
                    }
                    if (cookie.isNotBlank()) {
                        TextButton(onClick = {
                            cookie = ""
                            Prefs.setCookieHeader("")
                            loginCheck = null
                            scope.launch { snackbar.showSnackbar("已清除登录信息") }
                        }) {
                            Text("清除登录信息", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            item { SectionTitle("账号与画质检测", Modifier.padding(start = 18.dp, end = 16.dp, top = 6.dp)) }
            item {
                SettingsCard(
                    title = "登录状态检测",
                    subtitle = "用已保存的 Cookie 查询 B 站接口，确认登录是否真正生效",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            loginCheck ?: if (cookie.isBlank()) "尚未保存登录信息" else "点右侧按钮查询当前账号",
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = if (loginCheck?.startsWith("已登录") == true) {
                                Color(0xFF1BA35A)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = !checkingLogin && cookie.isNotBlank(),
                            onClick = {
                                checkingLogin = true
                                loginCheck = null
                                scope.launch {
                                    try {
                                        val info = BiliApi.checkLogin()
                                        loginCheck = if (info.isLogin) {
                                            "已登录：${info.uname}（UID ${info.uid}）\n会员状态：${info.vipLabel}"
                                        } else {
                                            "未登录或 Cookie 已失效，请重新登录"
                                        }
                                    } catch (e: Exception) {
                                        loginCheck = "检测失败：${e.message?.take(80) ?: "网络错误"}"
                                    } finally {
                                        checkingLogin = false
                                    }
                                }
                            }
                        ) { Text(if (checkingLogin) "检测中…" else "检测") }
                    }
                }
            }
            item {
                SettingsCard(
                    title = "可用清晰度检测",
                    subtitle = "把视频链接交给 yt-dlp 看一眼，列出当前账号实际能拿到的清晰度（不会下载）",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    OutlinedTextField(
                        value = probeLink,
                        onValueChange = { probeLink = it },
                        placeholder = { Text("粘贴视频链接 / BV 号 / 番剧链接", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            enabled = !probing && probeLink.isNotBlank() &&
                                engine is DownloadManager.EngineState.Ready,
                            onClick = {
                                probing = true
                                probeResult = null
                                scope.launch {
                                    try {
                                        val v = BiliApi.parse(probeLink.trim())
                                        val page = v.pages.firstOrNull { it.index == (v.selectedPage ?: 1) }
                                            ?: v.pages.first()
                                        val probeUrl = when {
                                            page.epId > 0 -> "https://www.bilibili.com/bangumi/play/ep${page.epId}"
                                            v.pages.size > 1 -> "https://www.bilibili.com/video/${v.bvid}?p=${page.index}"
                                            else -> "https://www.bilibili.com/video/${v.bvid}"
                                        }
                                        val probe = DownloadManager.probeFormats(probeUrl)
                                        val sb = StringBuilder()
                                        sb.append(v.title)
                                        if (v.pages.size > 1) sb.append(" · ${page.title}")
                                        sb.append("\n")
                                        val groups = probe.formats.groupBy { it.height }
                                        if (groups.isEmpty()) {
                                            sb.append("没有检测到可用的视频格式")
                                        } else {
                                            sb.append("当前最高：${groups.keys.max()}P\n")
                                            groups.entries.sortedByDescending { it.key }.forEach { (h, list) ->
                                                val detail = list.joinToString("；") { f ->
                                                    val parts = mutableListOf<String>()
                                                    if (f.vcodec.isNotBlank()) parts.add(f.vcodec)
                                                    if (f.tbr > 0) parts.add("${f.tbr}k")
                                                    if (f.note.isNotBlank()) parts.add(f.note)
                                                    if (f.formatId.isNotBlank()) parts.add("#${f.formatId}")
                                                    parts.joinToString(" ")
                                                }
                                                sb.append("• ${h}P：$detail\n")
                                            }
                                        }
                                        probe.audio?.let { sb.append("音频：$it\n") }
                                        if (cookie.isBlank()) sb.append("（当前未登录）")
                                        probeResult = sb.toString().trim()
                                    } catch (e: Exception) {
                                        probeResult = "检测失败：${(e.message ?: "网络错误").take(160)}"
                                    } finally {
                                        probing = false
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (probing) "检测中…" else "检测清晰度") }
                        if (probing) {
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "正在启动内核，请稍候…",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    probeResult?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                }
            }

            if (CloudApi.isConfigured()) {
            item { SectionTitle("云下载", Modifier.padding(start = 18.dp, end = 16.dp, top = 6.dp)) }
            item {
                SettingsCard(
                    title = "云下载（VPS 代下）",
                    subtitle = "服务器用保存的 B 站大会员账号把视频下好，App 再从服务器取回手机。每天每个账号 50MB 额度（0 点重置），云端文件最多保留 24 小时；番剧/国创受 B 站地区限制暂不支持。",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    val q = cloudQuota
                    if (q != null) {
                        val accText = when {
                            q.cookieInvalid -> "云端 B 站登录信息已失效，请从上方的登录重新上传"
                            q.account != null -> "云端账号：${q.account.uname}（${q.account.vipLabel}）"
                            else -> "云端还没有绑定 B 站账号（当前以游客身份下载，清晰度受限）"
                        }
                        Text(
                            accText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (q.cookieInvalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text("今日剩余：${formatSize(q.remaining)} / ${formatSize(q.limit)}", fontSize = 13.sp)
                    } else {
                        Text(
                            if (cloudLoading) "正在查询云端状态…" else "尚未查询云端状态",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    cloudMsg?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = refreshCloud,
                            enabled = !cloudLoading,
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (cloudLoading) "查询中…" else "刷新额度") }
                        Button(
                            enabled = !cloudUploading,
                            onClick = {
                                val c = Prefs.cookieHeader()
                                if (c.isBlank()) {
                                    Toast.makeText(context, "请先在上方「登录 B 站」或粘贴 Cookie", Toast.LENGTH_SHORT).show()
                                } else {
                                    cloudUploading = true
                                    cloudMsg = null
                                    scope.launch {
                                        try {
                                            val acc = withContext(Dispatchers.IO) { CloudApi.uploadCookie(c) }
                                            cloudMsg = "已绑定云端账号：${acc.uname}（${acc.vipLabel}）"
                                            cloudQuota = withContext(Dispatchers.IO) { CloudApi.quota() }
                                        } catch (e: Exception) {
                                            cloudMsg = e.message?.take(120) ?: "上传失败"
                                        } finally {
                                            cloudUploading = false
                                        }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(if (cloudUploading) "上传中…" else "上传本机登录信息") }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "「上传本机登录信息」会把上面登录 B 站保存的 Cookie 存到服务器，用于云端下载；不传则只在本机下载。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            }

            item { SectionTitle("引擎与版本", Modifier.padding(start = 18.dp, end = 16.dp, top = 6.dp)) }
            item {
                SettingsCard(
                    title = "下载引擎",
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    val eng = engine
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("yt-dlp + ffmpeg（内置）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            val engineText = when (eng) {
                                is DownloadManager.EngineState.Initializing -> "初始化中…（首次启动需要解压运行环境）"
                                is DownloadManager.EngineState.Ready -> "已就绪"
                                is DownloadManager.EngineState.Error -> "异常：${eng.message.take(80)}"
                            }
                            Text(
                                engineText,
                                fontSize = 12.sp,
                                color = when (eng) {
                                    is DownloadManager.EngineState.Ready -> Color(0xFF1BA35A)
                                    is DownloadManager.EngineState.Error -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (eng is DownloadManager.EngineState.Error) {
                            TextButton(onClick = { DownloadManager.retryEngine() }) { Text("重试") }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("yt-dlp 内核", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            val verText = when {
                                updating -> "正在更新…"
                                ytdlpVersion != null -> "版本 ${ytdlpVersion}"
                                eng is DownloadManager.EngineState.Ready -> "读取中…"
                                else -> "等待引擎就绪"
                            }
                            Text(verText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(
                            enabled = !updating && eng is DownloadManager.EngineState.Ready,
                            onClick = {
                                updating = true
                                updateMsg = null
                                scope.launch {
                                    try {
                                        val status = withContext(Dispatchers.IO) {
                                            YoutubeDL.getInstance()
                                                .updateYoutubeDL(appCtx, YoutubeDL.UpdateChannel.STABLE)
                                        }
                                        updateMsg = if (status == YoutubeDL.UpdateStatus.DONE) {
                                            "已更新到最新版本"
                                        } else {
                                            "已经是最新版本"
                                        }
                                        ytdlpVersion = DownloadManager.currentYtdlpVersion()
                                    } catch (e: Exception) {
                                        val msg = e.message?.lineSequence()?.firstOrNull()?.take(100)
                                        updateMsg = "更新失败：${msg ?: "网络错误"}"
                                    } finally {
                                        updating = false
                                    }
                                }
                            }
                        ) { Text(if (updating) "更新中…" else "检查更新") }
                    }
                    updateMsg?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "更新需要访问 GitHub，网络不好时可能失败；B 站接口变化时可尝试更新内核。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item { SectionTitle("关于", Modifier.padding(start = 18.dp, end = 16.dp, top = 6.dp)) }
            item {
                SettingsCard(
                    title = "B站下载器 v$versionName",
                    subtitle = "基于 yt-dlp + ffmpeg（youtubedl-android 0.18.1）\n仅供个人学习与离线观看，请勿传播下载内容或用于商业用途。",
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("应用更新", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            val (statusText, statusColor) = when (val st = updateState) {
                                is AppUpdater.State.Checking -> "正在检查…" to MaterialTheme.colorScheme.onSurfaceVariant
                                is AppUpdater.State.UpToDate -> "已是最新版本" to MaterialTheme.colorScheme.onSurfaceVariant
                                is AppUpdater.State.Available ->
                                    "发现新版本 v${st.version.versionName}（${formatSize(st.version.size)}）" to MaterialTheme.colorScheme.primary
                                is AppUpdater.State.Downloading -> "正在下载 ${st.percent}%" to MaterialTheme.colorScheme.onSurfaceVariant
                                is AppUpdater.State.Ready -> "已下载，点击「安装」" to Color(0xFF1BA35A)
                                is AppUpdater.State.Failed -> "更新失败：${st.message}" to MaterialTheme.colorScheme.error
                                else -> "启动时自动检查更新" to MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(statusText, fontSize = 12.sp, color = statusColor)
                            val notes = (updateState as? AppUpdater.State.Available)?.version?.notes
                            if (!notes.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    notes,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        when (val st = updateState) {
                            is AppUpdater.State.Available -> Button(
                                onClick = { scope.launch { AppUpdater.download(appCtx) } }
                            ) { Text("下载更新") }
                            is AppUpdater.State.Ready -> Button(
                                onClick = {
                                    val ok = AppUpdater.install(appCtx, st.file)
                                    if (!ok) scope.launch { snackbar.showSnackbar("请在系统设置里允许「安装未知应用」，再回来点一次「安装」") }
                                }
                            ) { Text("安装") }
                            is AppUpdater.State.Downloading -> TextButton(enabled = false, onClick = {}) { Text("下载中…") }
                            is AppUpdater.State.Checking -> TextButton(enabled = false, onClick = {}) { Text("检查中…") }
                            else -> TextButton(onClick = { scope.launch { AppUpdater.checkManually() } }) { Text("检查更新") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "新版本安装包放在服务器上；App 每次启动会静默检查一次，有新版本时在这里显示「下载更新」，下载完点「安装」由系统安装器确认。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showLogin) {
        LoginWebViewDialog(
            onDismiss = { showLogin = false },
            onCookie = { header ->
                cookie = header
                Prefs.setCookieHeader(header)
                loginCheck = null
                showLogin = false
                scope.launch { snackbar.showSnackbar("登录信息已保存") }
            }
        )
    }
    if (showCookieEdit) {
        CookieEditDialog(
            initial = cookie,
            onDismiss = { showCookieEdit = false },
            onSave = { value ->
                cookie = value
                Prefs.setCookieHeader(value)
                loginCheck = null
                showCookieEdit = false
                scope.launch { snackbar.showSnackbar(if (value.isBlank()) "已清除 Cookie" else "Cookie 已保存") }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
    )
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (subtitle != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebViewDialog(
    onDismiss: () -> Unit,
    onCookie: (String) -> Unit
) {
    val context = LocalContext.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭")
                    }
                    Text(
                        "登录哔哩哔哩",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        val cm = CookieManager.getInstance()
                        cm.flush()
                        val merged = mergeCookieHeaders(
                            cm.getCookie("https://www.bilibili.com"),
                            cm.getCookie("https://passport.bilibili.com"),
                            cm.getCookie("https://bilibili.com")
                        )
                        if (!merged.contains("SESSDATA=")) {
                            Toast.makeText(context, "还没有检测到登录，请先完成登录", Toast.LENGTH_SHORT).show()
                        } else {
                            onCookie(merged)
                        }
                    }) { Text("完成") }
                }
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.userAgentString = settings.userAgentString.replace("; wv", "")
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = WebViewClient()
                            webChromeClient = WebChromeClient()
                            loadUrl("https://passport.bilibili.com/login")
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.destroy() }
                )
            }
        }
    }
}

@Composable
private fun CookieEditDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴 Cookie") },
        text = {
            Column {
                Text(
                    "复制 bilibili.com 的 Cookie（需包含 SESSDATA，例如 SESSDATA=...; bili_jct=...）",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("SESSDATA=...; bili_jct=...", fontSize = 12.sp) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun mergeCookieHeaders(vararg headers: String?): String {
    val map = LinkedHashMap<String, String>()
    headers.filterNotNull().forEach { h ->
        h.split(";").forEach { part ->
            val p = part.trim()
            val i = p.indexOf('=')
            if (i > 0) {
                map[p.substring(0, i).trim()] = p.substring(i + 1).trim()
            }
        }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}
