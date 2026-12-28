package com.example.update

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent
import com.example.data.DiagnosticLogUploader
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call

internal enum class UpdatePhase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, NEEDS_PERMISSION, READY, FAILED }

private const val INSTALL_PERMISSION_HINT = "请为启悱开启「允许安装未知应用」，返回后点「立即安装」"

internal data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: RemoteReleaseInfo? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val message: String = "尚未检查",
    val showDialog: Boolean = false
) {
    val progress get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceAtMost(1f) else null
    val percent get() = progress?.let { (it * 100).toInt() }
}

internal fun canRequestPackageInstalls(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

private fun launchSystemPage(context: Context, intent: Intent, event: DiagnosticEvent): Boolean {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        AppDiagnosticLogger.info(event)
        return true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "手机未提供安装或授权界面", Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "系统限制了应用安装，请检查手机设置", Toast.LENGTH_LONG).show()
    }
    AppDiagnosticLogger.warn(DiagnosticEvent.UPDATE_LAUNCH_FAILED)
    return false
}

internal fun openInstallPermissionSettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
    launchSystemPage(context, intent, DiagnosticEvent.UPDATE_SETTINGS)
}

internal class AppUpdateManager @JvmOverloads constructor(
    application: Application,
    private val client: UpdateClient = UpdateClient()
) : AndroidViewModel(application) {
    private val store = AppUpdateStore(application)
    val settings = store.settings
    private val state = MutableStateFlow(UpdateUiState())
    val uiState = state.asStateFlow()
    private var checkedSource = AppUpdateSettings()
    private var download: Call? = null

    fun setAutoCheck(enabled: Boolean) {
        viewModelScope.launch { store.setAutoCheck(enabled) }
    }

    fun setSourceMode(mode: UpdateSourceMode) {
        viewModelScope.launch {
            store.setSourceMode(mode)
            state.value = UpdateUiState(message = "已切换更新源，请重新检查")
            AppDiagnosticLogger.info(when (mode) {
                UpdateSourceMode.AUTO -> DiagnosticEvent.UPDATE_SOURCE_AUTO
                UpdateSourceMode.SELF_HOSTED -> DiagnosticEvent.UPDATE_SOURCE_SELF
                UpdateSourceMode.GITHUB -> DiagnosticEvent.UPDATE_SOURCE_GITHUB
            })
        }
    }

    fun setServer(address: String, token: String) {
        val url = address.trim()
        val bearer = token.trim()
        if (url.isNotEmpty() && httpsUrl(url) == null) {
            state.value = UpdateUiState(UpdatePhase.FAILED, message = "请填写有效的 HTTPS 更新地址")
            return
        }
        viewModelScope.launch {
            store.setServer(url, bearer)
            state.value = UpdateUiState(message = "已保存更新设置，请重新检查")
            AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_SERVER)
        }
    }

    fun dismissDialog() {
        state.update { it.copy(showDialog = false) }
    }

    fun skipVersion() {
        val release = state.value.release ?: return
        dismissDialog()
        viewModelScope.launch {
            store.setSkippedVersion(release.versionName)
            AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_SKIPPED)
        }
    }

    fun checkOnStartup() {
        if (state.value.phase == UpdatePhase.IDLE) check(automatic = true)
    }

    fun checkNow() = check(automatic = false)

    private fun check(automatic: Boolean) {
        val previous = state.value
        if (previous.phase == UpdatePhase.CHECKING || previous.phase == UpdatePhase.DOWNLOADING) return
        state.value = UpdateUiState(UpdatePhase.CHECKING, message = "正在检查更新…")
        viewModelScope.launch {
            val config = settings.first()
            val now = System.currentTimeMillis()
            if (automatic && !config.canCheckOnStartup(now)) {
                state.value = previous
                return@launch
            }
            store.setLastCheck(now)
            // 下载沿用检查时选定的地址和凭据。复用的日志令牌不写入更新设置。
            checkedSource = if (config.customToken.isBlank() && config.sourceMode != UpdateSourceMode.GITHUB &&
                config.effectiveFeedUrl.isNotBlank()) {
                config.copy(customToken = DiagnosticLogUploader(getApplication()).settings.first().token.trim())
            } else config
            val remote = try {
                withContext(Dispatchers.IO) { client.check(checkedSource) }
            } catch (_: IOException) {
                AppDiagnosticLogger.warn(DiagnosticEvent.UPDATE_CHECK_FAILED)
                val message = if (config.sourceMode == UpdateSourceMode.SELF_HOSTED && config.effectiveFeedUrl.isBlank())
                    "请先填写自建服务器的 HTTPS 更新地址" else "检查失败，请检查网络和更新源后重试"
                state.value = UpdateUiState(UpdatePhase.FAILED, message = message)
                return@launch
            }
            store.setLastRemoteRelease(remote.versionName, remote.publishedAtEpochMs)
            if (isRemoteNewer(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, remote)) {
                AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_AVAILABLE)
                state.value = UpdateUiState(
                    UpdatePhase.AVAILABLE, remote, message = "发现可用更新",
                    showDialog = automatic && config.skippedVersion != remote.versionName
                )
            } else {
                AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_CURRENT)
                state.value = UpdateUiState(message = "当前已是最新版本（${remote.sourceLabel}）")
            }
        }
    }

    fun downloadAndInstall() {
        val current = state.value
        val release = current.release ?: return
        if (current.phase == UpdatePhase.DOWNLOADING) return
        val call = client.newApkCall(checkedSource, release)
        download = call
        state.value = current.copy(phase = UpdatePhase.DOWNLOADING, downloadedBytes = 0, totalBytes = -1)
        AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_DOWNLOADING)
        viewModelScope.launch {
            val valid = try {
                withContext(Dispatchers.IO) { downloadApk(call, release) }
            } catch (_: IOException) {
                if (!call.isCanceled()) {
                    AppDiagnosticLogger.warn(DiagnosticEvent.UPDATE_DOWNLOAD_FAILED)
                    state.value = current.copy(phase = UpdatePhase.FAILED, message = "下载失败，请检查网络和存储空间后重试")
                    return@launch
                }
                false
            } finally {
                download = null
            }
            when {
                call.isCanceled() -> {
                    AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_CANCELLED)
                    state.value = current.copy(phase = UpdatePhase.AVAILABLE, message = "已取消下载")
                }
                !valid -> {
                    AppDiagnosticLogger.warn(DiagnosticEvent.UPDATE_INVALID)
                    state.value = current.copy(phase = UpdatePhase.FAILED, message = "安装包为空或 SHA-256 校验失败，请重新下载")
                }
                else -> {
                    AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_DOWNLOADED)
                    install()
                }
            }
        }
    }

    private fun apkFile(release: RemoteReleaseInfo): File {
        val safeVersion = release.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80)
        return File(getApplication<Application>().cacheDir, "apk_updates/qifei-$safeVersion.apk")
    }

    private fun downloadApk(call: Call, release: RemoteReleaseInfo): Boolean {
        val apk = apkFile(release)
        val directory = requireNotNull(apk.parentFile)
        directory.mkdirs()
        val part = File(directory, "${apk.name}.part")
        try {
            call.execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) throw IOException("下载失败")
                val total = body.contentLength()
                val input = body.byteStream()
                var downloaded = 0L
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (!call.isCanceled()) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        state.update { it.copy(downloadedBytes = downloaded, totalBytes = total) }
                    }
                }
                if (total >= 0 && downloaded != total) throw IOException("安装包下载不完整")
            }
            if (call.isCanceled() || !verifyDownloadedApk(part, release.sha256)) return false
            AppDiagnosticLogger.info(if (release.sha256.isNullOrBlank()) DiagnosticEvent.UPDATE_HASH_ABSENT
                else DiagnosticEvent.UPDATE_HASH_OK)
            if (call.isCanceled()) return false
            if (!part.renameTo(apk)) throw IOException("无法保存安装包")
            directory.listFiles()?.filter { it != apk && (it.extension == "apk" || it.extension == "part") }
                ?.forEach { it.delete() }
            return true
        } finally {
            part.delete()
        }
    }

    fun cancelDownload() {
        download?.cancel()
    }

    override fun onCleared() {
        cancelDownload()
    }

    fun refreshInstallPermission() {
        val current = state.value
        if (current.phase != UpdatePhase.NEEDS_PERMISSION && current.phase != UpdatePhase.READY) return
        state.value = if (canRequestPackageInstalls(getApplication())) {
            current.copy(phase = UpdatePhase.READY, message = "安装包已就绪")
        } else {
            current.copy(phase = UpdatePhase.NEEDS_PERMISSION, message = INSTALL_PERMISSION_HINT)
        }
    }

    fun install() {
        val current = state.value
        val release = current.release ?: return
        val context = getApplication<Application>()
        val apk = apkFile(release)
        if (!apk.isFile) {
            state.value = current.copy(phase = UpdatePhase.FAILED, message = "缓存已清理，请重新下载")
            return
        }
        if (!canRequestPackageInstalls(context)) {
            AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_PERMISSION)
            state.value = current.copy(phase = UpdatePhase.NEEDS_PERMISSION, message = INSTALL_PERMISSION_HINT)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val opened = launchSystemPage(context, intent, DiagnosticEvent.UPDATE_INSTALL)
        state.value = current.copy(phase = UpdatePhase.READY, showDialog = current.showDialog && !opened,
            message = if (opened) "已请求系统安装，安装前请核对应用信息" else "无法打开安装界面，请重试")
    }
}
