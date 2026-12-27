package com.example.data

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal val Context.diagnosticPreferences by preferencesDataStore("qifei_diagnostics")
private val uploadClient by lazy {
    // 上报请求包含凭据和日志，不允许跟随重定向或自动重发。
    qifeiHttpClient.newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
}

internal data class DiagnosticSettings(
    val autoUploadEnabled: Boolean,
    val endpointOverride: String,
    val tokenOverride: String,
    val uploadIntervalMinutes: Int,
    val installId: String,
    val lastUploadedSeq: Long,
    val lastSuccessMs: Long,
    val status: String
) {
    val endpoint get() = endpointOverride.ifBlank { BuildConfig.QIFEI_LOG_ENDPOINT }
    val token get() = tokenOverride.ifBlank { BuildConfig.QIFEI_LOG_TOKEN }
}

internal data class UploadResult(val success: Boolean, val message: String)

internal class DiagnosticLogUploader(
    context: Context,
    private val logger: AppDiagnosticLogger = AppDiagnosticLogger.get(context),
    private val client: Call.Factory = uploadClient
) {
    companion object {
        val intervals = listOf(1, 5, 15, 30)
        // 面板和定时任务共享一把锁，后到的请求读取成功提交后的序号。
        private val uploadLock = Mutex()
        private val enabled = booleanPreferencesKey("autoUploadEnabled")
        private val endpoint = stringPreferencesKey("endpointOverride")
        private val token = stringPreferencesKey("tokenOverride")
        private val minutes = intPreferencesKey("uploadIntervalMinutes")
        private val install = stringPreferencesKey("installId")
        private val uploaded = longPreferencesKey("lastUploadedSeq")
        private val lastSuccess = longPreferencesKey("lastSuccessMs")
        private val status = stringPreferencesKey("status")
    }

    private val store = context.applicationContext.diagnosticPreferences
    val settings = store.data.onStart {
        store.edit { if (it[install] == null) it[install] = UUID.randomUUID().toString().replace("-", "").take(16) }
    }.map { prefs ->
        DiagnosticSettings(
            prefs[enabled] ?: BuildConfig.QIFEI_LOG_ENDPOINT.isNotBlank(),
            prefs[endpoint].orEmpty(), prefs[token].orEmpty(), prefs[minutes] ?: 5,
            prefs[install].orEmpty(), prefs[uploaded] ?: 0L, prefs[lastSuccess] ?: 0L,
            prefs[status] ?: "尚未上报"
        )
    }

    suspend fun setEnabled(value: Boolean) {
        store.edit { it[enabled] = value }
    }

    suspend fun setInterval(value: Int) {
        require(value in intervals)
        store.edit { it[minutes] = value }
    }

    suspend fun setServer(address: String, bearer: String) {
        store.edit {
            it[endpoint] = address.trim()
            it[token] = bearer.trim()
        }
    }

    @OptIn(FlowPreview::class)
    suspend fun monitor() {
        settings.map { it.autoUploadEnabled to it.uploadIntervalMinutes }.distinctUntilChanged()
            .collectLatest { (automatic, interval) ->
                if (!automatic) return@collectLatest
                coroutineScope {
                    launch {
                        logger.errors.debounce(15_000L).collect { uploadPendingNow() }
                    }
                    while (true) {
                        delay(interval * 60_000L)
                        uploadPendingNow()
                    }
                }
            }
    }

    suspend fun uploadPendingNow(forceAll: Boolean = false): UploadResult = withContext(Dispatchers.IO) {
        uploadLock.withLock {
            val config = settings.first()
            val entries = logger.readRecent(Int.MAX_VALUE).filter { forceAll || it.seq > config.lastUploadedSeq }
            if (entries.isEmpty()) return@withLock UploadResult(true, "没有待上报的新日志")
            val result = send(config, entries)
            // 若用户在等待响应时旋转屏幕或收起面板，已确认的批次仍须保存进度。
            withContext(NonCancellable) {
                store.edit {
                    it[status] = result.message
                    if (result.success) {
                        it[uploaded] = entries.last().seq
                        it[lastSuccess] = System.currentTimeMillis()
                    }
                }
            }
            result
        }
    }

    private fun send(config: DiagnosticSettings, entries: List<DiagnosticEntry>): UploadResult {
        val url = config.endpoint.toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            return UploadResult(false, "请填写有效的 HTTPS 服务器地址")
        }
        if (config.token.isBlank() || config.token.any { it !in '!'..'~' }) {
            return UploadResult(false, "请填写有效的上报 Token")
        }
        val payload = JSONObject()
            .put("installId", config.installId)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("device", "Android ${Build.VERSION.RELEASE} (${Build.MODEL})")
            .put("entries", JSONArray(entries.map { it.json() }))
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${config.token}")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> UploadResult(true, "已上报 ${entries.size} 条日志到服务器")
                    response.code == 401 || response.code == 403 ->
                        UploadResult(false, "上报被拒绝（HTTP ${response.code}），请检查 Token")
                    else -> UploadResult(false, "上报失败（HTTP ${response.code}）")
                }
            }
        } catch (_: SocketTimeoutException) {
            UploadResult(false, "上报超时，请稍后重试")
        } catch (_: UnknownHostException) {
            UploadResult(false, "无法解析服务器地址，请检查地址和网络")
        } catch (_: SSLException) {
            UploadResult(false, "无法建立安全连接，请检查服务器证书")
        } catch (_: IOException) {
            UploadResult(false, "无法连接服务器，请检查网络")
        }
    }
}
