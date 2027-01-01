package com.example

import android.graphics.Bitmap
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiApiClient
import com.example.ai.AiApiException
import com.example.ai.AiProfileConfig
import com.example.ai.AiProviderType
import com.example.ai.withAiCredentials
import com.example.data.AppDiagnosticLogger
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AiApiClientTest {
    private val openAi = AiProfileConfig("open", "Codex", AiProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://chat.example.invalid/v1", model = "gpt-5.3-codex")
    private val gemini = AiProfileConfig("gemini", "Gemini", AiProviderType.GEMINI_API,
        baseUrl = "https://proxy.example.invalid/google/", model = "gemini-2.5-flash")
    private val credential = "private-test-credential"
    private val instruction = "请返回 JSON"
    private val prompt = "仅供测试的私人草稿"

    private fun Request.payload(): JSONObject {
        assertEquals("POST", method)
        assertNull(url.query)
        assertFalse(credential in url.toString())
        val json = Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()
        assertFalse(credential in json)
        return JSONObject(json)
    }

    private fun Request.response(data: String, code: Int = 200): Response = Response.Builder()
        .request(this).code(code).message("test").protocol(Protocol.HTTP_1_1)
        .body(data.toResponseBody()).build()

    private fun chatEnvelope(content: String) = JSONObject().put("choices", JSONArray()
        .put(JSONObject().put("message", JSONObject().put("content", content)))).toString()

    @Test
    fun chatCompletionsUsesTheConfiguredPathModelAndJsonForTextAndVision() = runBlocking {
        var calls = 0
        val client = AiApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals(TimeUnit.SECONDS.toNanos(120), chain.call().timeout().timeoutNanos())
            assertEquals(30_000, chain.connectTimeoutMillis())
            assertEquals(30_000, chain.writeTimeoutMillis())
            assertEquals(120_000, chain.readTimeoutMillis())
            val request = chain.request()
            assertEquals("https://chat.example.invalid/v1/chat/completions", request.url.toString())
            assertFalse(credential in request.toString())
            assertEquals("Bearer $credential", request.withAiCredentials().header("Authorization"))
            assertNull(request.withAiCredentials().header("x-goog-api-key"))
            val payload = request.payload()
            assertEquals(openAi.model, payload.getString("model"))
            assertEquals("json_object", payload.getJSONObject("response_format").getString("type"))
            val messages = payload.getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals(instruction, messages.getJSONObject(0).getString("content"))
            val user = messages.getJSONObject(1)
            assertEquals("user", user.getString("role"))
            if (calls++ == 0) {
                assertEquals(prompt, user.getString("content"))
            } else {
                val parts = user.getJSONArray("content")
                assertEquals(prompt, parts.getJSONObject(0).getString("text"))
                assertEquals("image_url", parts.getJSONObject(1).getString("type"))
                val url = parts.getJSONObject(1).getJSONObject("image_url").getString("url")
                assertTrue(url.startsWith("data:image/jpeg;base64,"))
                assertTrue(Base64.decode(url.substringAfter(','), Base64.DEFAULT).isNotEmpty())
            }
            request.response(chatEnvelope("""{"passed":true,"feedback":"短评"}"""))
        }.build())
        assertTrue(client.generate(openAi, credential, instruction, prompt).getBoolean("passed"))
        val image = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        assertEquals("短评", client.generate(openAi, credential, instruction, prompt, image).getString("feedback"))
        val failure = assertThrows(AiApiException::class.java) {
            runBlocking { client.generate(openAi, credential, instruction, prompt, audio = byteArrayOf(1)) }
        }
        assertTrue("改用文字" in failure.message.orEmpty())
        assertTrue("Gemini" in failure.message.orEmpty())
        assertEquals(2, calls)
    }

    @Test
    fun geminiSendsInlineMediaWithKeyInHeaderOnlyAndReadsOnlyAnswerParts() = runBlocking {
        val audio = byteArrayOf(0, 1, 2, 3, -1)
        val client = AiApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://proxy.example.invalid/google/v1beta/models/gemini-2.5-flash:generateContent",
                request.url.toString())
            assertFalse(credential in request.toString())
            assertEquals(credential, request.withAiCredentials().header("x-goog-api-key"))
            assertNull(request.withAiCredentials().header("Authorization"))
            val payload = request.payload()
            assertEquals("application/json", payload.getJSONObject("generationConfig").getString("responseMimeType"))
            assertEquals(instruction, payload.getJSONObject("systemInstruction").getJSONArray("parts")
                .getJSONObject(0).getString("text"))
            val parts = payload.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            assertEquals(prompt, parts.getJSONObject(0).getString("text"))
            val jpeg = parts.getJSONObject(1).getJSONObject("inline_data")
            assertEquals("image/jpeg", jpeg.getString("mime_type"))
            assertTrue(Base64.decode(jpeg.getString("data"), Base64.DEFAULT).isNotEmpty())
            val recording = parts.getJSONObject(2).getJSONObject("inline_data")
            assertEquals("audio/mp4", recording.getString("mime_type"))
            assertArrayEquals(audio, Base64.decode(recording.getString("data"), Base64.DEFAULT))
            request.response("""{"candidates":[{"content":{"parts":[
                {"thought":true,"text":"只保留最终回复"},
                {"text":"{\"feedback\":"},{"text":"\"收到\"}"}
            ]}}]}""")
        }.build())
        val image = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val answer = client.generate(gemini, credential, instruction, prompt, image, audio)
        assertEquals("收到", answer.getString("feedback"))
    }

    @Test
    fun redirectErrorsAndEchoedCredentialsNeverReachAppStateOrDiagnostics() = runBlocking {
        val logger = AppDiagnosticLogger.get(ApplicationProvider.getApplicationContext())
        val sensitive = "$credential $prompt"
        var calls = 0
        val client = AiApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (calls++) {
                0 -> request.response(sensitive, 307).newBuilder()
                    .header("Location", "https://elsewhere.example.invalid").build()
                1 -> request.response(sensitive, 401)
                2 -> throw IOException(sensitive)
                3 -> throw SocketTimeoutException(sensitive)
                4 -> request.response(sensitive)
                else -> request.response(chatEnvelope("""{"feedback":"\u0070rivate-test-credential"}"""))
            }
        }.build())
        val reasons = listOf("重定向", "401", "网络", "超时", "JSON", "泄露")
        for ((index, reason) in reasons.withIndex()) {
            val failure = assertThrows(AiApiException::class.java) {
                runBlocking { client.generate(if (index == 0) gemini else openAi, credential, instruction, prompt) }
            }
            assertTrue(reason in failure.message.orEmpty())
            for (cause in generateSequence<Throwable>(failure) { it.cause }) {
                assertFalse(credential in cause.toString())
                assertFalse(prompt in cause.toString())
            }
        }
        assertEquals(reasons.size, calls)
        val log = logger.exportText()
        assertTrue("\"tag\":\"AI\"" in log)
        assertFalse(credential in log)
        assertFalse(prompt in log)
        assertFalse("example.invalid" in log)
    }

    @Test
    fun cancellationStopsTheApiCall() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val client = AiApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(chain.call())
            release.await(5, TimeUnit.SECONDS)
            throw IOException("interrupted")
        }.build())
        val job = launch { client.generate(gemini, credential, instruction, prompt) }
        try {
            val call = withTimeout(5000) { entered.await() }
            job.cancel()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
            job.join()
        }
        assertTrue(job.isCancelled)
    }
}
