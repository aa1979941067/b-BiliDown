package com.bilidown.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object BiliApi {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val bvRegex = Regex("(?i)BV[0-9A-Za-z]{10}")
    private val avRegex = Regex("(?i)av(\\d+)")
    private val shortRegex = Regex("https?://(?:b23\\.tv|bili2233\\.cn|bili22\\.cn|bili33\\.cn)/[A-Za-z0-9]+")
    private val pageRegex = Regex("[?&]p=(\\d+)")

    class BiliException(message: String) : Exception(message)

    suspend fun parse(input: String): BiliVideo = withContext(Dispatchers.IO) {
        var text = input.trim()
        if (text.isEmpty()) throw BiliException("请先粘贴 B 站视频链接")

        shortRegex.find(text)?.value?.let { short ->
            text = resolveShort(short) ?: throw BiliException("短链接解析失败，请稍后再试")
        }

        val epMatch = Regex("bangumi/play/ep(\\d+)").find(text)
        val ssMatch = Regex("bangumi/play/ss(\\d+)").find(text)
        if (epMatch != null || ssMatch != null) {
            return@withContext parseBangumi(
                epId = epMatch?.groupValues?.get(1)?.toLongOrNull(),
                seasonId = ssMatch?.groupValues?.get(1)?.toLongOrNull()
            )
        }

        val selected = pageRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()
        val bv = bvRegex.find(text)?.value?.let { "BV" + it.substring(2) }
        val aid = if (bv == null) avRegex.find(text)?.groupValues?.get(1)?.toLongOrNull() else null
        val query = when {
            bv != null -> "bvid=$bv"
            aid != null -> "aid=$aid"
            else -> throw BiliException("没有识别到 B 站视频链接或 BV 号")
        }

        val root = JSONObject(httpGet("https://api.bilibili.com/x/web-interface/view?$query"))
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("message", "code=$code")
            throw BiliException(if (code == -404) "视频不存在或已被删除" else "B 站接口返回错误：$msg")
        }
        val d = root.getJSONObject("data")

        val pages = mutableListOf<BiliPage>()
        d.optJSONArray("pages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                pages.add(
                    BiliPage(
                        index = o.optInt("page", i + 1),
                        cid = o.optLong("cid"),
                        title = o.optString("part", "P${i + 1}"),
                        duration = o.optInt("duration")
                    )
                )
            }
        }
        if (pages.isEmpty()) {
            pages.add(BiliPage(1, d.optLong("cid"), d.optString("title"), d.optInt("duration")))
        }

        val stat = d.optJSONObject("stat")
        BiliVideo(
            bvid = d.optString("bvid"),
            aid = d.optLong("aid"),
            title = d.optString("title"),
            cover = httpsUrl(d.optString("pic")),
            owner = d.optJSONObject("owner")?.optString("name") ?: "",
            duration = d.optInt("duration"),
            view = stat?.optLong("view") ?: 0L,
            like = stat?.optLong("like") ?: 0L,
            pages = pages,
            selectedPage = selected
        )
    }

    suspend fun checkLogin(): LoginInfo = withContext(Dispatchers.IO) {
        val cookie = Prefs.cookieHeader()
        if (cookie.isBlank()) return@withContext LoginInfo(false, "", 0, false, "")
        try {
            val root = JSONObject(httpGet("https://api.bilibili.com/x/web-interface/nav", cookie))
            val d = root.optJSONObject("data")
            val isLogin = root.optInt("code", -1) == 0 && (d?.optBoolean("isLogin") ?: false)
            if (!isLogin) {
                return@withContext LoginInfo(false, "", 0, false, "")
            }
            val vipStatus = d?.optInt("vipStatus", 0) ?: 0
            val label = d?.optJSONObject("vip_label")?.optString("text").orEmpty()
            LoginInfo(
                isLogin = true,
                uname = d?.optString("uname") ?: "",
                uid = d?.optLong("mid") ?: 0L,
                isVip = vipStatus == 1,
                vipLabel = if (vipStatus == 1) label.ifBlank { "大会员" } else "普通账号（非大会员）"
            )
        } catch (e: Exception) {
            throw BiliException("查询失败：${e.message ?: "网络错误"}")
        }
    }

    private fun parseBangumi(epId: Long?, seasonId: Long?): BiliVideo {
        val query = when {
            epId != null -> "ep_id=$epId"
            seasonId != null -> "season_id=$seasonId"
            else -> throw BiliException("没有识别到番剧链接")
        }
        val root = JSONObject(httpGet("https://api.bilibili.com/pgc/view/web/season?$query"))
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("message", "code=$code")
            throw BiliException(if (code == -404) "剧集不存在或已下架" else "B 站接口返回错误：$msg")
        }
        val r = root.optJSONObject("result") ?: throw BiliException("没有获取到剧集信息")
        val eps = r.optJSONArray("episodes")
        val pages = mutableListOf<BiliPage>()
        var selected = 1
        if (eps != null) {
            for (i in 0 until eps.length()) {
                val o = eps.optJSONObject(i) ?: continue
                val id = o.optLong("ep_id")
                val rawTitle = o.optString("title").trim()
                val longTitle = o.optString("long_title").trim()
                val base = when {
                    rawTitle.isEmpty() -> "第${i + 1}话"
                    rawTitle.all { it.isDigit() } -> "第${rawTitle}话"
                    else -> rawTitle
                }
                val display = if (longTitle.isNotEmpty() && longTitle != base) "$base $longTitle" else base
                pages.add(
                    BiliPage(
                        index = i + 1,
                        cid = o.optLong("cid"),
                        title = display,
                        duration = (o.optLong("duration") / 1000).toInt(),
                        epId = id
                    )
                )
                if (epId != null && id == epId) selected = i + 1
            }
        }
        if (eps == null || pages.isEmpty()) throw BiliException("这个剧集没有可下载的集数")
        val target = eps.optJSONObject(selected - 1)
            ?: eps.optJSONObject(0)
            ?: throw BiliException("没有获取到剧集信息")
        val stat = r.optJSONObject("stat")
        return BiliVideo(
            bvid = target.optString("bvid"),
            aid = target.optLong("aid"),
            title = r.optString("title"),
            cover = httpsUrl(target.optString("cover").ifEmpty { r.optString("cover") }),
            owner = "哔哩哔哩",
            duration = pages[selected - 1].duration,
            view = stat?.optLong("views") ?: stat?.optLong("view") ?: 0L,
            like = stat?.optLong("likes") ?: stat?.optLong("like") ?: 0L,
            pages = pages,
            selectedPage = selected,
            isBangumi = true
        )
    }

    private fun httpsUrl(url: String): String = when {
        url.startsWith("http://") -> "https://" + url.substring(7)
        url.startsWith("//") -> "https:$url"
        else -> url
    }

    private fun resolveShort(shortUrl: String): String? {
        var current = shortUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
            }
            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && !location.isNullOrBlank()) {
                    current = URL(URL(current), location).toString()
                } else {
                    return current
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun httpGet(url: String, cookie: String? = null): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 15000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", "https://www.bilibili.com/")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw BiliException("网络请求失败（HTTP $code）")
            return body
        } finally {
            conn.disconnect()
        }
    }
}
