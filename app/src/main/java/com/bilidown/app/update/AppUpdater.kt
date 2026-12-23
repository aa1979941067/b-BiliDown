package com.bilidown.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.bilidown.app.BuildConfig
import com.bilidown.app.cloud.CloudApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * In-app update: the APK is hosted on the cloud server (/api/app/version + /api/app/apk).
 * The app checks silently on start; Android still requires the user to confirm the install.
 */
object AppUpdater {
    sealed class State {
        object Idle : State()
        object Checking : State()
        object UpToDate : State()
        data class Available(val version: CloudApi.AppUpdate) : State()
        data class Downloading(val percent: Int) : State()
        data class Ready(val version: CloudApi.AppUpdate, val file: File) : State()
        data class Failed(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    fun apkFile(context: Context): File = File(File(context.cacheDir, "update"), "BiliDown-update.apk")

    /** Called once at app start: failures are ignored silently, only a newer version is surfaced. */
    suspend fun checkSilently(context: Context) {
        if (!CloudApi.isConfigured()) return
        val cur = _state.value
        if (cur is State.Downloading || cur is State.Ready || cur is State.Available) return
        try {
            val latest = withContext(Dispatchers.IO) { CloudApi.appVersion() }
            applyLatest(latest)
        } catch (_: Throwable) {
        }
    }

    suspend fun checkManually() {
        if (!CloudApi.isConfigured()) {
            _state.value = State.Failed("未配置云下载服务")
            return
        }
        _state.value = State.Checking
        try {
            val latest = withContext(Dispatchers.IO) { CloudApi.appVersion() }
            applyLatest(latest)
        } catch (e: Throwable) {
            _state.value = State.Failed(e.message?.lineSequence()?.firstOrNull()?.take(80) ?: "网络错误")
        }
    }

    private fun applyLatest(latest: CloudApi.AppUpdate) {
        _state.value = if (latest.versionCode > BuildConfig.VERSION_CODE) {
            State.Available(latest)
        } else {
            State.UpToDate
        }
    }

    /** Download the pending update into the cache dir; on success the state becomes [State.Ready]. */
    suspend fun download(context: Context) {
        val version = (_state.value as? State.Available)?.version ?: return
        val dest = apkFile(context)
        _state.value = State.Downloading(0)
        try {
            val file = withContext(Dispatchers.IO) {
                CloudApi.downloadApk(dest, version, { done, total ->
                    val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
                    _state.value = State.Downloading(pct)
                }, { false })
            }
            _state.value = State.Ready(version, file)
        } catch (e: Throwable) {
            _state.value = State.Failed(e.message?.lineSequence()?.firstOrNull()?.take(80) ?: "下载失败")
        }
    }

    /**
     * Launch the system installer for the downloaded APK.
     * Returns true when the installer was launched; false when the user must first allow
     * "install unknown apps" (the corresponding settings screen is opened in that case).
     */
    fun install(context: Context, file: File): Boolean {
        if (!file.isFile) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}
