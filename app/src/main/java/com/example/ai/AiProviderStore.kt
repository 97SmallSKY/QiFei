package com.example.ai

import android.content.Context
import com.example.BuildConfig
import com.example.data.generateSandboxKey
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class AiProviderType { FIREBASE_DEFAULT, OPENAI_COMPATIBLE, GEMINI_API, WEB_BRIDGE }

enum class WebAiOpenMode { CUSTOM_TABS, IN_APP_WORKSPACE }

const val AWS_CODEX_PROFILE_ID = "aws-codex"

// 内置凭据不写入引擎配置、状态流和备份。只允许构建时指定的 HTTPS 服务使用。
internal class AwsCodexConfig(logEndpoint: String, backupUrl: String, token: String) {
    val apiKey = token.trim()
    val profile = sequenceOf(logEndpoint, backupUrl).mapNotNull { it.trim().toHttpUrlOrNull() }
        .firstOrNull { it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null && apiKey.isNotEmpty() }
        ?.let { url ->
            val root = url.toString().trimEnd('/').removeSuffix("/logs").removeSuffix("/sync/backup")
            AiProfileConfig(AWS_CODEX_PROFILE_ID, "AWS 自建 AI（Codex）", AiProviderType.OPENAI_COMPATIBLE,
                "$root/ai/v1", "gpt-6.3-astra")
        }
}

internal fun defaultInsightProfile(profiles: List<AiProfileConfig>, active: AiProfileConfig): AiProfileConfig {
    if (profiles.any { it.type != AiProviderType.FIREBASE_DEFAULT && it.id != AWS_CODEX_PROFILE_ID }) return active
    return profiles.firstOrNull { it.id == AWS_CODEX_PROFILE_ID } ?: active
}

// 按解码后的字符串检查嵌套建议，避免 JSON 转义掩盖回复中回显的密钥。
internal fun Any.containsApiKey(key: String): Boolean = when (this) {
    is String -> key in this
    is JSONObject -> keys().asSequence().any { key in it || get(it).containsApiKey(key) }
    is JSONArray -> (0 until length()).any { get(it).containsApiKey(key) }
    else -> false
}

// 设置页和思考页只观察公开配置。密钥不进入 Compose 状态流、配置副本或 toString()。
data class AiProfileConfig(
    val id: String,
    val name: String,
    val type: AiProviderType,
    val baseUrl: String = "",
    val model: String = "",
    val webUrl: String = "",
    val webOpenMode: WebAiOpenMode = WebAiOpenMode.CUSTOM_TABS,
    val webAccountHint: String = "",
    val preferredBrowserPackage: String = "",
    val webAccountLabel: String = ""
) {
    fun validated(): AiProfileConfig {
        require(id.isNotBlank() && name.isNotBlank()) { "请填写引擎名称。" }
        if (type == AiProviderType.FIREBASE_DEFAULT) return AiProviderStore.templates.first()
        require(id != AiProviderStore.templates.first().id) { "内置引擎不能修改。" }
        val web = type == AiProviderType.WEB_BRIDGE
        val url = (if (web) webUrl else baseUrl).trim().toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()) {
            "请填写不含账号密码的 HTTPS 地址。"
        }
        if (web) return copy(
            name = name.trim(), baseUrl = "", model = "", webUrl = url.toString(),
            webAccountHint = webAccountHint.trim().take(120),
            preferredBrowserPackage = preferredBrowserPackage.trim().take(160),
            webAccountLabel = webAccountLabel.trim().take(40)
        )
        require(url.query == null && url.fragment == null) { "API 地址不能包含参数或片段，请将密钥单独填写。" }
        require(model.isNotBlank()) { "请填写模型名称。" }
        return copy(name = name.trim(), baseUrl = url.toString().trimEnd('/'), model = model.trim(), webUrl = "")
    }
}

private val googleSlot = Regex("(?:/?u/)?([0-9])")
private val googleAccountPath = Regex("^/u/[0-9]+(?=/|$)")

internal val AiProfileConfig.accountSlot: String?
    get() = googleSlot.matchEntire(webAccountHint.trim())?.groupValues?.get(1)

internal val AiProfileConfig.accountTag: String
    get() = webAccountLabel.ifBlank {
        if (isGoogleAiUrl(webUrl)) accountSlot?.let { "账号 $it (u/$it)" } ?: webAccountHint else webAccountHint
    }

internal val AiProfileConfig.displayName: String
    get() = listOf(name, accountTag).filter { it.isNotBlank() }.joinToString(" · ")

private val HttpUrl.isGoogleSite: Boolean
    get() = isHttps && username.isEmpty() && password.isEmpty() && host.endsWith(".google.com")

fun isGoogleAiUrl(url: String): Boolean = url.toHttpUrlOrNull()?.isGoogleSite == true

// 先清掉旧账号，保留会话路径、语言参数和片段，避免路径和 authuser 指向不同账号。
private fun HttpUrl.googleTarget(slot: String? = null): HttpUrl.Builder {
    val path = encodedPath.replaceFirst(googleAccountPath, "").ifEmpty { "/" }
    val target = newBuilder().removeAllQueryParameters("authuser")
    if (host != "gemini.google.com") {
        if (slot != null) target.setQueryParameter("authuser", slot)
        return target.encodedPath(path)
    }
    val appPath = when {
        path == "/" -> "/app"
        slot == null || path != encodedPath || pathSegments.first() == "app" -> path
        else -> "/app"
    }
    return target.encodedPath(if (slot == null) appPath else "/u/$slot$appPath")
}

fun AiProfileConfig.resolvedWebLaunchUrl(): String {
    if (type != AiProviderType.WEB_BRIDGE || webAccountHint.isBlank()) return webUrl
    val url = webUrl.toHttpUrlOrNull()?.takeIf { it.isGoogleSite } ?: return webUrl
    val hint = webAccountHint.trim()
    val slot = accountSlot
    if (slot == null && ('@' !in hint || hint.any { it.isWhitespace() })) return webUrl
    val target = url.googleTarget(slot)
    if (slot == null) target.setQueryParameter("authuser", hint)
    return target.build().toString()
}

fun buildGoogleAccountChooserUrl(targetUrl: String): String {
    val url = targetUrl.toHttpUrlOrNull()
    require(url != null && url.isGoogleSite) { "请选择不含账号密码的 Google HTTPS 地址。" }
    // 账号选择页会收到完整的 continue 地址，查询参数只保留语言，片段不转发。
    val continueUrl = url.googleTarget().query(null).fragment(null)
    url.queryParameter("hl")?.let { continueUrl.addQueryParameter("hl", it) }
    return "https://accounts.google.com/AccountChooser".toHttpUrl().newBuilder()
        .setQueryParameter("continue", continueUrl.build().toString()).build().toString()
}

class AiProviderStore internal constructor(
    context: Context,
    private val ownerId: String = "guest_local",
    internal val awsCodex: AwsCodexConfig = AwsCodexConfig(
        BuildConfig.QIFEI_LOG_ENDPOINT, BuildConfig.QIFEI_SYNC_BACKUP_URL, BuildConfig.QIFEI_LOG_TOKEN
    ),
    private val encryptionKey: () -> SecretKey = {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(KEY_ALIAS, null) as SecretKey? ?: generateSandboxKey(KEY_ALIAS)
    }
) {
    companion object {
        private const val KEY_ALIAS = "qifei_ai_profiles"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private val lock = Mutex()

        val templates = listOf(
            AiProfileConfig("firebase", "内置默认（Firebase AI）", AiProviderType.FIREBASE_DEFAULT),
            AiProfileConfig("openai", "OpenAI / Codex API", AiProviderType.OPENAI_COMPATIBLE,
                "https://api.openai.com/v1", "gpt-4o-mini"),
            AiProfileConfig("deepseek", "DeepSeek API", AiProviderType.OPENAI_COMPATIBLE,
                "https://api.deepseek.com/v1", "deepseek-chat"),
            AiProfileConfig("gemini", "Google Gemini API", AiProviderType.GEMINI_API,
                "https://generativelanguage.googleapis.com", "gemini-2.5-flash"),
            AiProfileConfig("cli-gateway", "自建 CLI 网关（Codex / Gemini）", AiProviderType.OPENAI_COMPATIBLE,
                "https://ai.example.com/v1", "gemini-2.5-flash"),
            AiProfileConfig("chatgpt-web", "ChatGPT / Codex 网页版", AiProviderType.WEB_BRIDGE, webUrl = "https://chatgpt.com"),
            AiProfileConfig("gemini-web", "Gemini 网页版", AiProviderType.WEB_BRIDGE, webUrl = "https://gemini.google.com"),
            AiProfileConfig("claude-web", "Claude 网页版", AiProviderType.WEB_BRIDGE, webUrl = "https://claude.ai"),
            AiProfileConfig("deepseek-web", "DeepSeek 网页版", AiProviderType.WEB_BRIDGE, webUrl = "https://chat.deepseek.com")
        )
    }

    private val file = File(context.filesDir, "qifei_private_sandbox/ai_keys.enc")
    private val builtin = templates.first()
    private val builtins = listOfNotNull(builtin, awsCodex.profile)
    private val list = MutableStateFlow(builtins)
    private val selected = MutableStateFlow(builtin)
    val profiles = list.asStateFlow()
    val active = selected.asStateFlow()

    @Volatile private var loaded = false

    // 所有账号共用一份密文。切换账号时从磁盘读最新内容，只更新当前账号的记录。
    private suspend fun <T> access(write: Boolean = false, action: (JSONObject, JSONObject) -> T): T =
        withContext(Dispatchers.IO) {
            lock.withLock {
                try {
                    val key by lazy(encryptionKey)
                    val all = if (file.exists()) {
                        val bytes = file.readBytes()
                        check(bytes.size > IV_BYTES + TAG_BITS / 8) { "AI 配置文件不完整，已保留原文件。" }
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
                        JSONObject(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString())
                    } else JSONObject()
                    val account = all.optJSONObject(ownerId) ?: JSONObject()
                    val entries = account.optJSONObject("profiles") ?: JSONObject()
                    val result = action(account, entries)
                    if (write) {
                        all.put(ownerId, account.put("profiles", entries))
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, key)
                        val encrypted = cipher.doFinal(all.toString().encodeToByteArray())
                        file.parentFile?.mkdirs()
                        val temp = File(file.parentFile, "ai_keys.enc.tmp")
                        temp.outputStream().use {
                            it.write(cipher.iv)
                            it.write(encrypted)
                            it.fd.sync()
                        }
                        check(temp.renameTo(file)) { "AI 配置保存失败，已保留原文件。" }
                    }
                    if (write || !loaded) {
                        // 同站点有多个账号时，设置页的站点按钮优先使用最近激活的网页账号。
                        val ids = entries.keys().asSequence().sortedByDescending { entries.getJSONObject(it).optLong("lastWebUse") }
                        val visible = builtins + ids.filterNot { it == AWS_CODEX_PROFILE_ID }.map { id ->
                            val item = entries.getJSONObject(id)
                            AiProfileConfig(id, item.getString("name"), AiProviderType.valueOf(item.getString("type")),
                                item.getString("baseUrl"), item.getString("model"), item.getString("webUrl"),
                                WebAiOpenMode.valueOf(item.optString("webOpenMode", WebAiOpenMode.CUSTOM_TABS.name)),
                                webAccountHint = item.optString("webAccountHint", ""),
                                preferredBrowserPackage = item.optString("preferredBrowserPackage", ""),
                                webAccountLabel = item.optString("webAccountLabel", ""))
                        }
                        list.value = visible
                        selected.value = visible.firstOrNull { it.id == account.optString("active") } ?: builtin
                        loaded = true
                    }
                    result
                } catch (_: GeneralSecurityException) {
                    error("无法加解密 AI 配置，请检查本机安全存储。")
                } catch (_: ProviderException) {
                    error("本机安全存储不可用，请稍后重试。")
                } catch (_: IOException) {
                    error("AI 配置读写失败，请检查本机存储。")
                } catch (_: JSONException) {
                    error("AI 配置文件格式无效，已保留原文件。")
                }
            }
        }

    suspend fun load() {
        if (!loaded) access { _, _ -> Unit }
    }

    private fun AiProfileConfig.checkedKey(input: String, stored: JSONObject?): String {
        val key = input.ifEmpty {
            require(stored != null && stored.getString("type") == type.name && stored.getString("baseUrl") == baseUrl) {
                "新增或更换 API 地址、类型时，请输入对应的密钥。"
            }
            stored.getString("apiKey")
        }
        require(key.isNotEmpty() && key.all { it in '!'..'~' }) { "密钥不能为空或含空格、换行等特殊字符。" }
        require(key !in baseUrl && key !in model && key !in name) { "请勿在地址或名称中填写密钥。" }
        return key
    }

    internal suspend fun resolveApiKey(profile: AiProfileConfig, apiKey: String): String =
        access { _, entries -> profile.checkedKey(apiKey, entries.optJSONObject(profile.id)) }

    // 只检查网页回复中将被使用的字段。剪贴板里的旧密钥不能成为提示、笔记或账本记录。
    internal suspend fun checkWebReply(reply: JSONObject) {
        require(awsCodex.apiKey.isEmpty() || !reply.containsApiKey(awsCodex.apiKey)) {
            "内容包含内置凭据，已停止处理。"
        }
        access { _, entries ->
            for (id in entries.keys()) {
                val key = entries.getJSONObject(id).optString("apiKey")
                require(key.isEmpty() || !reply.containsApiKey(key)) {
                    "回复中包含已保存的 API 密钥，请重新复制网页 AI 的回复。"
                }
            }
        }
    }

    suspend fun save(profile: AiProfileConfig, apiKey: String = "") {
        require(profile.id != AWS_CODEX_PROFILE_ID) { "内置引擎不能修改。" }
        val config = profile.validated()
        if (config.type == AiProviderType.FIREBASE_DEFAULT) return restoreDefault()
        access<Unit>(write = true) { _, entries ->
            val item = JSONObject().put("name", config.name).put("type", config.type.name)
                .put("baseUrl", config.baseUrl).put("model", config.model).put("webUrl", config.webUrl)
                .put("webOpenMode", config.webOpenMode.name)
                .put("webAccountHint", config.webAccountHint)
                .put("preferredBrowserPackage", config.preferredBrowserPackage)
                .put("webAccountLabel", config.webAccountLabel)
            if (config.type == AiProviderType.WEB_BRIDGE) {
                item.put("lastWebUse", entries.optJSONObject(config.id)?.optLong("lastWebUse") ?: 0L)
            } else {
                item.put("apiKey", config.checkedKey(apiKey, entries.optJSONObject(config.id)))
            }
            entries.put(config.id, item)
        }
    }

    suspend fun activate(id: String) {
        access<Unit>(write = true) { account, entries ->
            require(builtins.any { it.id == id } || entries.has(id)) { "请先保存引擎配置。" }
            val profile = entries.optJSONObject(id)
            if (profile?.getString("type") == AiProviderType.WEB_BRIDGE.name) {
                profile.put("lastWebUse", System.currentTimeMillis())
            }
            account.put("active", id)
        }
    }

    suspend fun delete(id: String) {
        require(id != builtin.id && id != AWS_CODEX_PROFILE_ID) { "内置引擎不能删除。" }
        access<Unit>(write = true) { account, entries ->
            entries.remove(id)
            if (account.optString("active") == id) account.remove("active")
        }
    }

    suspend fun restoreDefault() = activate(builtin.id)
}
