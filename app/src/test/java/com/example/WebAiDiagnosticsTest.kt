package com.example

import com.example.ai.*
import com.example.data.SocraticAiService
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebAiDiagnosticsTest {
    private val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }

    @Test
    fun serviceProbesWebDraftWithoutKeyOrCookiesAndReportsLatency() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals("chatgpt.com", request.url.host)
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertTrue("Android" in request.header("User-Agent").orEmpty())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("ok".toResponseBody()).build()
        }.build()
        val service = SocraticAiService(null, AiApiClient(), WebAiConnectivityTester(client))
        val (ok, text) = service.testConnection(web, "do-not-send")
        assertTrue(ok)
        assertTrue("HTTP 200" in text && "毫秒" in text && "浏览器登录态" in text)
    }

    @Test
    fun challengeIsReachableButNeedsHumanVerificationAndGenericForbiddenIsDifferent() = runBlocking {
        for (code in listOf(403, 429, 503, 302, 500)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("HTTP").body("Cloudflare Turnstile".toResponseBody()).build()
            }.build()
            val result = WebAiConnectivityTester(client).probe(web.webUrl)
            assertEquals(code, result.statusCode)
            assertEquals(code != 500, result.reachable)
            assertEquals(code != 302 && code != 500, result.needsBrowserVerification)
            if (result.needsBrowserVerification) assertTrue("安全校验" in result.summary)
            assertTrue(result.latencyMs >= 0)
        }
    }

    @Test
    fun failuresExplainWhatToCheckWithoutLeakingRequestDetails() = runBlocking {
        for ((error, reason) in listOf(SocketTimeoutException() to "超时", UnknownHostException() to "域名",
                IOException("private") to "网络")) {
            val client = OkHttpClient.Builder().addInterceptor { throw error }.build()
            val result = WebAiConnectivityTester(client).probe(web.webUrl)
            assertFalse(result.reachable)
            assertNull(result.statusCode)
            assertTrue(reason in result.summary && "private" !in result.summary)
        }
    }
}
