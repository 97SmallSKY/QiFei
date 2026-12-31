package com.example.update

import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent
import com.example.data.qifeiHttpClient
import java.io.IOException
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request

private const val GITHUB_LATEST = "https://api.github.com/repos/97SmallSKY/QiFei/releases/latest"

private fun HttpUrl.sameOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

// GitHub 的安装包会重定向到文件服务器。每次跳转都检查协议，跨源后不再携带凭据。
private val httpsRedirects = Interceptor { chain ->
    var request = chain.request()
    var response = chain.proceed(request)
    var redirects = 0
    while (response.isRedirect) {
        val location = response.header("Location")
        response.close()
        val next = location?.let(request.url::resolve)
        if (next == null || !next.isHttps || ++redirects > 10) throw IOException("无效的更新跳转")
        request = request.newBuilder().url(next).apply {
            if (!request.url.sameOrigin(next)) removeHeader("Authorization")
        }.build()
        response = chain.proceed(request)
    }
    response
}

internal class UpdateClient(client: OkHttpClient = qifeiHttpClient) {
    private val http = client.newBuilder().followRedirects(false).apply {
        interceptors().add(0, httpsRedirects)
    }.build()

    private fun request(url: HttpUrl, token: String, origin: HttpUrl?): Request {
        val builder = Request.Builder().url(url)
        val host = url.host.trimEnd('.')
        val github = listOf("github.com", "githubusercontent.com", "github.io", "githubassets.com")
            .any { host == it || host.endsWith(".$it") }
        if (origin != null && origin.sameOrigin(url) && !github && token.isNotBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    private fun fetch(request: Request): String = http.newCall(request).execute().use { response ->
        val body = response.body
        if (!response.isSuccessful || body == null) throw IOException("无法读取版本信息")
        // 避免把误填的 APK 下载地址当作 JSON 整包读入内存。
        if (body.source().request(1024 * 1024L + 1)) throw IOException("版本信息过大")
        body.string()
    }

    fun check(settings: AppUpdateSettings): RemoteReleaseInfo {
        val mode = settings.sourceMode
        val hosted = if (mode != UpdateSourceMode.GITHUB && settings.effectiveFeedUrl.isNotBlank()) {
            AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_CHECK_SELF)
            try {
                val url = httpsUrl(settings.effectiveFeedUrl) ?: throw IOException("请使用 HTTPS 更新地址")
                if (settings.customToken.any { it !in '!'..'~' }) throw IOException("无效的更新令牌")
                val json = fetch(request(url, settings.customToken, url))
                parseSelfHostedFeed(json) ?: throw IOException("无效的版本信息")
            } catch (failure: IOException) {
                if (mode == UpdateSourceMode.SELF_HOSTED) throw failure
                AppDiagnosticLogger.warn(DiagnosticEvent.UPDATE_FALLBACK, failure)
                null
            }
        } else null
        if (mode == UpdateSourceMode.SELF_HOSTED) return hosted ?: throw IOException("请填写自建服务器更新地址")
        AppDiagnosticLogger.info(DiagnosticEvent.UPDATE_CHECK_GITHUB)
        val github = try {
            val json = fetch(Request.Builder().url(GITHUB_LATEST).build())
            parseGitHubRelease(json) ?: throw IOException("GitHub 没有可用的安装包")
        } catch (failure: IOException) {
            return hosted ?: throw failure
        }
        return if (hosted != null && compareSemanticVersions(hosted.versionName, github.versionName) >= 0) hosted else github
    }

    fun newApkCall(settings: AppUpdateSettings, release: RemoteReleaseInfo): Call {
        val origin = if (release.sourceLabel == SELF_HOSTED_LABEL) settings.effectiveFeedUrl.toHttpUrl() else null
        val call = http.newCall(request(release.apkUrl.toHttpUrl(), settings.customToken, origin))
        // 大文件不沿用网页请求的 25 秒总时限，连接和读取仍有超时。
        call.timeout().clearTimeout()
        return call
    }
}
