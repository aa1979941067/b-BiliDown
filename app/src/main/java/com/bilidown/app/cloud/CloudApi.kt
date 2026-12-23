package com.bilidown.app.cloud

import com.bilidown.app.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for the BiliDown cloud download service (self-hosted).
 * [BuildConfig.CLOUD_BASE] / [BuildConfig.CLOUD_TOKEN] come from local.properties
 * (cloud.base / cloud.token) so no server address or token is stored in the repo.
 */
object CloudApi {
    private val BASE: String = BuildConfig.CLOUD_BASE.trim().trimEnd('/')
    private val TOKEN: String = BuildConfig.CLOUD_TOKEN.trim()

    /** Whether this build has a cloud server configured. */
    fun isConfigured(): Boolean = BASE.isNotBlank() && TOKEN.isNotBlank()

    data class CloudAccount(val mid: Long, val uname: String, val isVip: Boolean, val vipLabel: String)

    data class CloudQuota(
        val limit: Long,
        val used: Long,
        val remaining: Long,
        val date: String,
        val account: CloudAccount?,
        val cookieInvalid: Boolean
    )

    data class CloudJob(
        val id: String,
        val state: String,
        val phase: String,
        val progress: Int,
        val filename: String?,
        val size: Long,
        val error: String?,
        val width: Int,
        val height: Int
    )

    data class AppUpdate(
        val versionCode: Int,
        val versionName: String,
        val size: Long,
        val sha256: String,
        val notes: String
    )

    class CloudException(message: String) : IOException(message)

    private fun open(path: String, method: String, body: JSONObject? = null, readTimeout: Int = 30000): HttpURLConnection {
        if (!isConfigured()) throw CloudException("云下载服务未配置（local.properties 需设置 cloud.base 与 cloud.token）")
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = readTimeout
        c.setRequestProperty("X-Cloud-Token", TOKEN)
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "BiliDown-Android/1.1")
        if (body != null) {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
        }
        return c
    }

    private fun requestJson(path: String, method: String, body: JSONObject? = null, readTimeout: Int = 30000): JSONObject {
        val c = open(path, method, body, readTimeout)
        try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                JSONObject()
            }
            if (code !in 200..299) {
                throw CloudException(json.optString("error").ifBlank { "云端服务异常（HTTP $code）" })
            }
            if (!json.optBoolean("ok", false)) {
                throw CloudException(json.optString("error").ifBlank { "云端服务返回错误" })
            }
            return json
        } finally {
            c.disconnect()
        }
    }

    private fun parseAccount(o: JSONObject?): CloudAccount? {
        if (o == null || o.isNull("mid")) return null
        val mid = o.optLong("mid", 0)
        if (mid <= 0) return null
        return CloudAccount(
            mid = mid,
            uname = o.optString("uname"),
            isVip = o.optBoolean("isVip", false),
            vipLabel = o.optString("vipLabel").ifBlank { if (o.optBoolean("isVip", false)) "大会员" else "普通账号" }
        )
    }

    private fun parseJob(j: JSONObject): CloudJob = CloudJob(
        id = j.optString("id"),
        state = j.optString("state"),
        phase = j.optString("phase"),
        progress = j.optInt("progress", 0),
        filename = j.optString("filename").takeIf { it.isNotBlank() && !j.isNull("filename") },
        size = j.optLong("size", 0),
        error = j.optString("error").takeIf { it.isNotBlank() },
        width = j.optInt("width", 0),
        height = j.optInt("height", 0)
    )

    fun ping(): Boolean {
        requestJson("/api/cloud/ping", "GET", readTimeout = 10000)
        return true
    }

    /** Latest app build published on the cloud server. */
    fun appVersion(): AppUpdate {
        val j = requestJson("/api/app/version", "GET", readTimeout = 15000)
        return AppUpdate(
            versionCode = j.optInt("versionCode", 0),
            versionName = j.optString("versionName"),
            size = j.optLong("size", 0),
            sha256 = j.optString("sha256"),
            notes = j.optString("notes")
        )
    }

    /** Download the latest APK to [dest] (verifies sha256 when the server provides one). */
    fun downloadApk(dest: File, version: AppUpdate, onProgress: (Long, Long) -> Unit, canceled: () -> Boolean): File {
        val part = File(dest.parentFile, dest.name + ".part")
        dest.parentFile?.mkdirs()
        if (part.exists()) part.delete()
        val c = open("/api/app/apk", "GET", null, readTimeout = 180000)
        try {
            val code = c.responseCode
            if (code !in 200..299) {
                val err = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                var msg = ""
                try {
                    msg = JSONObject(err).optString("error")
                } catch (_: Exception) {
                }
                throw CloudException(msg.ifBlank { "下载更新失败（HTTP $code）" })
            }
            val total = c.contentLengthLong.takeIf { it > 0 } ?: version.size
            var done = 0L
            var lastMs = 0L
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            c.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (canceled()) throw InterruptedException("已取消")
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastMs >= 200) {
                            lastMs = now
                            onProgress(done, total)
                        }
                    }
                }
            }
            onProgress(done, total)
            if (version.sha256.isNotBlank()) {
                val got = digest.digest().joinToString("") { "%02x".format(it) }
                if (!got.equals(version.sha256, ignoreCase = true)) {
                    part.delete()
                    throw CloudException("安装包校验失败，请重试")
                }
            }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            return dest
        } finally {
            c.disconnect()
        }
    }

    fun quota(): CloudQuota {
        val j = requestJson("/api/cloud/quota", "GET")
        return CloudQuota(
            limit = j.optLong("limit", 50L * 1024 * 1024),
            used = j.optLong("used", 0),
            remaining = j.optLong("remaining", 0),
            date = j.optString("date"),
            account = parseAccount(j.optJSONObject("account")),
            cookieInvalid = j.optBoolean("cookieInvalid", false)
        )
    }

    fun uploadCookie(cookie: String): CloudAccount {
        val body = JSONObject().put("cookie", cookie)
        val j = requestJson("/api/cloud/cookie", "POST", body, readTimeout = 60000)
        return parseAccount(j.optJSONObject("account"))
            ?: throw CloudException("上传成功但云端未返回账号信息")
    }

    fun createJob(id: String, url: String, qualityId: String, title: String): CloudJob {
        val body = JSONObject()
            .put("id", id)
            .put("url", url)
            .put("quality", qualityId)
            .put("title", title.take(150))
        val j = requestJson("/api/cloud/jobs", "POST", body, readTimeout = 30000)
        return parseJob(j.optJSONObject("job") ?: JSONObject())
    }

    fun getJob(id: String): CloudJob {
        val j = requestJson("/api/cloud/jobs/$id", "GET", readTimeout = 20000)
        return parseJob(j.optJSONObject("job") ?: JSONObject())
    }

    fun deleteJob(id: String) {
        try {
            requestJson("/api/cloud/jobs/$id", "DELETE", readTimeout = 15000)
        } catch (_: Throwable) {
        }
    }

    private fun sanitizeName(raw: String): String {
        var n = raw.substringAfterLast('/').substringAfterLast('\\')
        n = n.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), " ").trim()
        n = n.replace(Regex("\\s+"), " ")
        if (n.length > 90) {
            val dot = n.lastIndexOf('.')
            n = if (dot > 0) n.substring(0, 80).trim() + n.substring(dot) else n.substring(0, 90)
        }
        return n.ifBlank { "video.mp4" }
    }

    /**
     * Download the finished cloud file to [destDir].
     * Throws InterruptedException when [canceled] returns true.
     */
    fun downloadFile(
        job: CloudJob,
        destDir: File,
        onProgress: (Long, Long) -> Unit,
        canceled: () -> Boolean
    ): File {
        val name = sanitizeName(job.filename.takeIf { !it.isNullOrBlank() } ?: "video.mp4")
        if (!destDir.exists()) destDir.mkdirs()
        val target = File(destDir, name)
        val part = File(destDir, name + ".part")
        if (part.exists()) part.delete()
        val c = open("/api/cloud/file/${job.id}", "GET", null, readTimeout = 120000)
        try {
            val code = c.responseCode
            if (code !in 200..299) {
                val err = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                var msg = ""
                try {
                    msg = JSONObject(err).optString("error")
                } catch (_: Exception) {
                }
                throw CloudException(msg.ifBlank { "从云端取回文件失败（HTTP $code）" })
            }
            val total = c.contentLengthLong.takeIf { it > 0 } ?: job.size
            var done = 0L
            var lastMs = 0L
            c.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (canceled()) throw InterruptedException("已取消")
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastMs >= 250) {
                            lastMs = now
                            onProgress(done, total)
                        }
                    }
                }
            }
            if (canceled()) throw InterruptedException("已取消")
            onProgress(done, total)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        } finally {
            c.disconnect()
        }
    }
}
