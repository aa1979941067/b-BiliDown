package com.bilidown.app.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bilidown.app.cloud.CloudApi
import com.bilidown.app.data.BiliApi
import com.bilidown.app.data.BiliVideo
import com.bilidown.app.data.DownloadTask
import com.bilidown.app.data.Prefs
import com.bilidown.app.data.Quality
import com.bilidown.app.data.TaskState
import com.bilidown.app.download.DownloadManager
import com.bilidown.app.util.FileIntents
import com.bilidown.app.util.formatCount
import com.bilidown.app.util.formatDuration
import com.bilidown.app.util.formatEta
import com.bilidown.app.util.formatSize
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    sharedText: String?,
    onSharedConsumed: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val tasks by DownloadManager.tasks.collectAsStateWithLifecycle()
    val engine by DownloadManager.engine.collectAsStateWithLifecycle()

    var input by rememberSaveable { mutableStateOf("") }
    var parsing by remember { mutableStateOf(false) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var video by remember { mutableStateOf<BiliVideo?>(null) }
    var selectedPages by remember { mutableStateOf(setOf<Int>()) }
    var qualityId by rememberSaveable { mutableStateOf(Prefs.defaultQuality()) }

    val parseText: (String) -> Unit = { raw ->
        val text = raw.trim()
        if (text.isEmpty()) {
            parseError = "请先粘贴 B 站视频链接"
        } else {
            parsing = true
            parseError = null
            video = null
            selectedPages = emptySet()
            scope.launch {
                try {
                    val v = BiliApi.parse(text)
                    video = v
                    val def = v.selectedPage?.takeIf { p -> v.pages.any { it.index == p } }
                        ?: v.pages.first().index
                    selectedPages = setOf(def)
                    Prefs.setLastLink(text)
                } catch (e: Exception) {
                    parseError = e.message ?: "解析失败，请检查链接"
                    video = null
                } finally {
                    parsing = false
                }
            }
        }
    }

    LaunchedEffect(sharedText) {
        if (!sharedText.isNullOrBlank()) {
            input = sharedText.trim()
            onSharedConsumed()
            parseText(sharedText)
        }
    }

    val sortedTasks = remember(tasks) {
        tasks.sortedBy {
            when (it.state) {
                TaskState.RUNNING -> 0
                TaskState.QUEUED -> 1
                else -> 2
            }
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("B站下载器", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "设置")
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                InputCard(
                    input = input,
                    onInputChange = { input = it },
                    parsing = parsing,
                    onParse = { parseText(input) },
                    onPaste = {
                        val t = clipboard.getText()?.text
                        if (t.isNullOrBlank()) {
                            Toast.makeText(context, "剪贴板没有内容", Toast.LENGTH_SHORT).show()
                        } else {
                            input = t
                            parseText(t)
                        }
                    }
                )
            }

            val eng = engine
            if (eng is DownloadManager.EngineState.Error) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "下载引擎初始化失败",
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    eng.message,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { DownloadManager.retryEngine() }) {
                                Text("重试")
                            }
                        }
                    }
                }
            }

            parseError?.let { msg ->
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                msg,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            if (parsing) {
                item {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }
            }

            val v = video
            if (v != null) {
                item { VideoInfoCard(v) }

                if (v.pages.size > 1) {
                    item {
                        PagesCard(
                            video = v,
                            selected = selectedPages,
                            bangumi = v.isBangumi,
                            onSelectedChange = { selectedPages = it }
                        )
                    }
                }

                item {
                    QualityCard(
                        qualityId = qualityId,
                        onSelect = {
                            qualityId = it
                            Prefs.setDefaultQuality(it)
                        }
                    )
                }

                item {
                    Button(
                        onClick = {
                            val q = Quality.fromId(qualityId)
                            val list = buildDownloadTasks(v, selectedPages, q, cloud = false)
                            list.forEach { DownloadManager.enqueue(it) }
                            scope.launch {
                                snackbarHostState.showSnackbar("已加入下载队列（${list.size} 个）")
                            }
                        },
                        enabled = selectedPages.isNotEmpty(),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("添加到下载队列（${selectedPages.size} 个）", fontWeight = FontWeight.SemiBold)
                    }
                }

                if (CloudApi.isConfigured()) {
                item {
                    Column {
                        OutlinedButton(
                            onClick = {
                                val q = Quality.fromId(qualityId)
                                val list = buildDownloadTasks(v, selectedPages, q, cloud = true)
                                list.forEach { DownloadManager.enqueue(it) }
                                scope.launch {
                                    snackbarHostState.showSnackbar("已提交云下载（${list.size} 个）· 每日 50MB 额度")
                                }
                            },
                            enabled = selectedPages.isNotEmpty(),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("云下载（VPS 代下，每日 50MB）", fontWeight = FontWeight.Medium)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "云端用保存的 B 站大会员账号下载后再传回手机；番剧/国创暂不支持云下载。在「设置 → 云下载」查看额度、绑定账号。",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("下载队列", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    val active = tasks.count { it.state == TaskState.RUNNING || it.state == TaskState.QUEUED }
                    if (active > 0) {
                        Spacer(Modifier.width(8.dp))
                        Text("$active 个任务进行中", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (tasks.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "还没有下载任务，粘贴链接开始吧",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                items(sortedTasks, key = { it.id }) { task ->
                    TaskCard(
                        task = task,
                        onCancel = { DownloadManager.cancel(task.id) },
                        onRetry = { DownloadManager.retry(task.id) },
                        onRemove = { DownloadManager.remove(task.id) },
                        onOpen = {
                            val path = task.outputPath
                            val ok = path != null &&
                                FileIntents.open(context, path, task.quality == Quality.AUDIO)
                            if (!ok) {
                                Toast.makeText(context, "打开失败，文件可能已被移动或删除", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InputCard(
    input: String,
    onInputChange: (String) -> Unit,
    parsing: Boolean,
    onParse: () -> Unit,
    onPaste: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("粘贴视频链接", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = { Text("粘贴 B 站链接、BV 号或分享文本", fontSize = 13.sp) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onPaste,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("粘贴并解析")
                }
                Button(
                    onClick = onParse,
                    enabled = !parsing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (parsing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("解析中")
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("解析视频")
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoInfoCard(v: BiliVideo) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(12.dp)) {
            CoverImage(
                url = v.cover,
                modifier = Modifier
                    .width(132.dp)
                    .height(84.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    v.title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    "UP主：${v.owner}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${formatCount(v.view)} 播放 · ${formatDuration(v.duration)}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PagesCard(
    video: BiliVideo,
    selected: Set<Int>,
    bangumi: Boolean,
    onSelectedChange: (Set<Int>) -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("分P 选择", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    val all = video.pages.map { it.index }.toSet()
                    onSelectedChange(
                        if (selected.size == video.pages.size) setOf(video.pages.first().index) else all
                    )
                }) {
                    Text(
                        if (selected.size == video.pages.size) {
                            if (bangumi) "只选第 1 集" else "只选第 1 P"
                        } else {
                            "全选"
                        }
                    )
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(video.pages, key = { it.index }) { p ->
                    val sel = p.index in selected
                    FilterChip(
                        selected = sel,
                        onClick = {
                            onSelectedChange(
                                if (sel) selected - p.index else selected + p.index
                            )
                        },
                        label = {
                            Text(
                                if (bangumi) p.title.take(12) else "P${p.index} ${p.title.take(10)}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = if (sel) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (bangumi) {
                    "已选 ${selected.size} / ${video.pages.size} 集"
                } else {
                    "已选 ${selected.size} / ${video.pages.size} P"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QualityCard(
    qualityId: String,
    onSelect: (String) -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("下载清晰度", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Quality.entries.forEach { q ->
                    val sel = qualityId == q.id
                    FilterChip(
                        selected = sel,
                        onClick = { onSelect(q.id) },
                        label = { Text(q.label) },
                        leadingIcon = if (sel) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "未登录最高 480P；1080P 高码率/60帧、4K/8K 及番剧高画质需登录大会员（以 B 站实际提供为准）",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun buildDownloadTasks(
    v: BiliVideo,
    indexes: Set<Int>,
    quality: Quality,
    cloud: Boolean
): List<DownloadTask> {
    val multi = v.pages.size > 1
    val out = ArrayList<DownloadTask>()
    indexes.sorted().forEach { idx ->
        val page = v.pages.firstOrNull { it.index == idx } ?: return@forEach
        val url = when {
            page.epId > 0 -> "https://www.bilibili.com/bangumi/play/ep${page.epId}"
            multi -> "https://www.bilibili.com/video/${v.bvid}?p=$idx"
            else -> "https://www.bilibili.com/video/${v.bvid}"
        }
        val title = when {
            v.isBangumi -> "${v.title} · ${page.title}"
            multi -> "${v.title} · P$idx ${page.title}"
            else -> v.title
        }
        out.add(
            DownloadTask(
                id = UUID.randomUUID().toString(),
                url = url,
                bvid = v.bvid,
                title = title,
                uploader = v.owner,
                cover = v.cover,
                quality = quality,
                cloud = cloud
            )
        )
    }
    return out
}

@Composable
private fun TaskCard(
    task: DownloadTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CoverImage(
                url = task.cover,
                modifier = Modifier
                    .width(84.dp)
                    .height(56.dp),
                corner = 10.dp
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    task.title,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                when (task.state) {
                    TaskState.RUNNING -> {
                        LinearProgressIndicator(
                            progress = { (task.progress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Spacer(Modifier.height(5.dp))
                        val st = task.statusLine
                        val text = when {
                            st?.contains("取消", true) == true -> "正在取消…"
                            task.cloud -> "${task.progress.toInt()}% · ${st ?: "云端处理中"}"
                            st?.contains("Merging", true) == true -> "正在合并音视频…"
                            st?.contains("ExtractAudio", true) == true -> "正在提取音频…"
                            st?.contains("Wi-Fi", true) == true -> "等待 Wi-Fi 连接…"
                            else -> "${task.progress.toInt()}% · 剩余 ${formatEta(task.eta)}" +
                                (task.speed?.let { " · $it" } ?: "")
                        }
                        Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    TaskState.QUEUED -> Text(
                        "排队中…",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TaskState.DONE -> Text(
                        "已完成 · ${formatSize(task.outputSize)}",
                        fontSize = 12.sp,
                        color = Color(0xFF1BA35A)
                    )
                    TaskState.FAILED -> Text(
                        task.error ?: "下载失败",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    TaskState.CANCELED -> Text(
                        "已取消",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            when (task.state) {
                TaskState.RUNNING, TaskState.QUEUED -> {
                    IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "取消",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                TaskState.DONE -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onOpen,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) { Text("打开", fontSize = 13.sp) }
                        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "移除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                TaskState.FAILED, TaskState.CANCELED -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = onRetry,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) { Text("重试", fontSize = 13.sp) }
                        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "移除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
