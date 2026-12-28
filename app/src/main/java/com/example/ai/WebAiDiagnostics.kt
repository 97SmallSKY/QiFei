package com.example.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

data class WebProbeResult(
    val reachable: Boolean,
    val statusCode: Int?,
    val latencyMs: Long,
    val summary: String,
    val needsBrowserVerification: Boolean = false
)

class WebAiConnectivityTester(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun probe(webUrl: String): WebProbeResult = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(webUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .build()
        require(request.url.isHttps) { "请填写 HTTPS 网页地址。" }
        val start = TimeSource.Monotonic.markNow()
        try {
            http.newCall(request).execute().use { response ->
                val code = response.code
                val challenge = code in listOf(403, 429, 503) && (
                    response.header("cf-mitigated") == "challenge" ||
                        response.header("Server").equals("cloudflare", ignoreCase = true) ||
                        response.header("cf-ray") != null ||
                        Regex("cloudflare|turnstile|cf-chl-", RegexOption.IGNORE_CASE)
                            .containsMatchIn(response.peekBody(4096).string())
                    )
                val elapsed = start.elapsedNow().inWholeMilliseconds
                val detail = "HTTP $code · $elapsed 毫秒"
                val summary = when {
                    challenge -> "🟡 网络可达（$detail），站点要求浏览器安全校验，请在浏览器中完成验证。"
                    code in 200..399 -> "✅ 网站可连通（$detail）"
                    else -> "❌ 网站返回错误（$detail），请打开网页检查或稍后重试。"
                }
                WebProbeResult(code in 200..399 || challenge, code, elapsed, summary, challenge)
            }
        } catch (e: IOException) {
            val reason = when (e) {
                is UnknownHostException -> "域名解析失败"
                is InterruptedIOException -> "连接超时"
                else -> "网络连接失败"
            }
            val elapsed = start.elapsedNow().inWholeMilliseconds
            WebProbeResult(false, null, elapsed, "❌ 无法连接目标网站（$reason · $elapsed 毫秒），请检查手机网络或代理设置。")
        }
    }
}
