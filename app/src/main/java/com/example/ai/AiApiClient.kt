package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent.CUSTOM_AI_END
import com.example.data.DiagnosticEvent.CUSTOM_AI_FAILED
import com.example.data.DiagnosticEvent.CUSTOM_AI_START
import com.example.data.DiagnosticEvent.INVALID_RESPONSE
import com.example.data.qifeiHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class AiApiException(message: String) : IOException(message)

// OkHttp 4 的 Request.toString() 会输出请求头。凭据只在发送网络请求时写入请求头。
private class AiCredential(val header: String, val value: String)

internal fun Request.withAiCredentials(): Request {
    val auth = requireNotNull(tag(AiCredential::class.java))
    return newBuilder().header(auth.header, auth.value).build()
}

class AiApiClient(client: OkHttpClient = qifeiHttpClient) {
    private val http = client.newBuilder()
        .callTimeout(120, TimeUnit.SECONDS)
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            chain.proceed(request.withAiCredentials()).newBuilder().request(request).build()
        }
        .build()

    suspend fun generate(
        profile: AiProfileConfig,
        apiKey: String,
        instruction: String,
        prompt: String,
        image: Bitmap? = null,
        audio: ByteArray? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val recording = audio?.takeIf { it.isNotEmpty() }
        val jpeg = image?.let {
            val bytes = ByteArrayOutputStream()
            if (!it.compress(Bitmap.CompressFormat.JPEG, 90, bytes)) throw AiApiException("图片编码失败，请重新选图。")
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        }
        val url = profile.baseUrl.toHttpUrl().newBuilder()
        val request = Request.Builder()
        val payload = JSONObject()
        when (profile.type) {
            AiProviderType.OPENAI_COMPATIBLE -> {
                if (recording != null) {
                    throw AiApiException("OpenAI 兼容接口不支持本机录音格式，请改用文字或切换到内置 AI、Gemini API。")
                }
                url.addPathSegments("chat/completions")
                request.tag(AiCredential::class.java, AiCredential("Authorization", "Bearer $apiKey"))
                val content: Any = if (jpeg == null) prompt else JSONArray()
                    .put(JSONObject().put("type", "text").put("text", prompt))
                    .put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpeg")))
                payload.put("model", profile.model)
                    .put("response_format", JSONObject().put("type", "json_object"))
                    .put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", instruction))
                        .put(JSONObject().put("role", "user").put("content", content)))
            }
            AiProviderType.GEMINI_API -> {
                url.addPathSegments("v1beta/models").addPathSegment("${profile.model}:generateContent")
                request.tag(AiCredential::class.java, AiCredential("x-goog-api-key", apiKey))
                val parts = JSONArray().put(JSONObject().put("text", prompt))
                fun inlineData(mime: String, data: String) {
                    parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", data)))
                }
                if (jpeg != null) inlineData("image/jpeg", jpeg)
                if (recording != null) inlineData("audio/mp4", Base64.encodeToString(recording, Base64.NO_WRAP))
                val system = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction)))
                payload.put("systemInstruction", system)
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }
            else -> error("请选择 API 引擎。")
        }

        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val call = http.newCall(request.url(url.build()).post(body).build())
        AppDiagnosticLogger.info(CUSTOM_AI_START)
        suspendCancellableCoroutine { pending ->
            pending.invokeOnCancellation { call.cancel() }
            try {
                val envelope = call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val reason = when (response.code) {
                            in 300..399 -> "已阻止重定向，请填写最终的 HTTPS 接口地址。"
                            401, 403 -> "请检查 API 密钥和模型访问权限。"
                            400, 404, 422 -> "请检查接口地址、模型名称和模型支持的输入及 JSON 输出格式。"
                            429 -> "请求过多或额度不足，请检查用量后重试。"
                            else -> "请检查服务状态，稍后重试。"
                        }
                        throw AiApiException("AI 请求失败（HTTP ${response.code}）。$reason")
                    }
                    val result = response.body ?: throw AiApiException("AI 返回空响应，请重试。")
                    if (result.source().request(1024 * 1024L + 1)) {
                        throw AiApiException("AI 回复超过 1 MiB，请缩短问题后重试。")
                    }
                    JSONObject(result.string())
                }
                val raw = if (profile.type == AiProviderType.OPENAI_COMPATIBLE) {
                    envelope.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                } else {
                    val parts = envelope.getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts")
                    buildString {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            if (!part.optBoolean("thought")) append(part.optString("text"))
                        }
                    }
                }
                val answer = JSONObject(WebAiResponseParser.stripJsonCodeFences(raw))
                if (answer.containsApiKey(apiKey)) {
                    throw AiApiException("服务在回复中泄露了密钥，已丢弃回复。请更换密钥并检查接口。")
                }
                AppDiagnosticLogger.info(CUSTOM_AI_END)
                pending.resume(answer)
            } catch (_: JSONException) {
                AppDiagnosticLogger.error(INVALID_RESPONSE)
                pending.resumeWithException(AiApiException("AI 未返回有效的 JSON，请检查模型是否支持结构化回复。"))
            } catch (failure: IOException) {
                if (!pending.isActive) return@suspendCancellableCoroutine
                AppDiagnosticLogger.error(CUSTOM_AI_FAILED)
                pending.resumeWithException(when (failure) {
                    is AiApiException -> failure
                    is InterruptedIOException -> AiApiException("AI 请求超时，请稍后重试。")
                    else -> AiApiException("无法连接 AI 服务，请检查接口地址和网络。")
                })
            }
        }
    }
}
