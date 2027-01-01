package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.inspector.WindowInspector
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.core.view.allViews
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.ai.*
import com.example.data.*
import com.example.domain.MentorStyle
import com.example.domain.MultimodalSourceType
import com.example.domain.SocraticState
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.theme.QiFeiTheme
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class AiProvidersAndWebBridgeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = AiProviderStore(app, awsCodex = AwsCodexConfig("", "", "")) { aes }
    private val openAi = AiProviderStore.templates.first { it.type == AiProviderType.OPENAI_COMPATIBLE }
    private val gemini = AiProviderStore.templates.first { it.type == AiProviderType.GEMINI_API }
    private val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }
    private val credential = "fixture-credential-only"
    private val requests = mutableListOf<Request>()
    private var reply = """{"passed":true,"feedback":"判断正确"}"""
    private val client = AiApiClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val quoted = JSONObject.quote(reply)
        val json = if (request.url.encodedPath.endsWith("chat/completions"))
            """{"choices":[{"message":{"content":$quoted}}]}"""
        else """{"candidates":[{"content":{"parts":[{"text":$quoted}]}}]}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(json.toResponseBody()).build()
    }.build())
    private val service = SocraticAiService(store, client)

    @Test
    fun awsIsReadOnlyAndDefaultForInsightOnlyUntilAnotherEngineIsConfigured() = runBlocking {
        val url = "https://ai.example.invalid/qifei-logs"
        val aws = AwsCodexConfig("$url/logs/", "", "  $credential  ")
        val preset = requireNotNull(aws.profile)
        assertEquals("$url/ai/v1", preset.baseUrl)
        assertEquals("aws-codex", preset.id)
        assertEquals("AWS 自建 AI（Codex）", preset.name)
        assertEquals("gpt-6.3-astra", preset.model)
        assertEquals(preset, AwsCodexConfig("", "$url/sync/backup", credential).profile)
        assertNull(AwsCodexConfig("", "", credential).profile)
        assertNull(AwsCodexConfig("$url/logs", "", " ").profile)
        assertFalse(credential in aws.toString() || credential in preset.toString())
        val providers = AiProviderStore(app, awsCodex = aws) { aes }
        providers.load()
        assertEquals(AiProviderType.FIREBASE_DEFAULT, providers.active.value.type)
        assertEquals(preset, defaultInsightProfile(providers.profiles.value, providers.active.value))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { providers.save(preset.copy(baseUrl = "https://elsewhere.invalid"), "test-key") }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { providers.delete(preset.id) } }
        providers.activate(preset.id)
        val ai = SocraticAiService(providers, client)
        assertTrue(ai.testActiveProviderConnection().first)
        val request = requests.single()
        assertEquals("$url/ai/v1/chat/completions", request.url.toString())
        assertTrue(request.withAiCredentials().header("Authorization") == "Bearer $credential")
        assertFalse(credential in request.toString())
        assertFalse(ai.testConnection(preset.copy(baseUrl = "https://elsewhere.invalid"), "").first)
        assertEquals(1, requests.size)
        providers.save(web)
        providers.activate(web.id)
        assertEquals(web.id, defaultInsightProfile(providers.profiles.value, providers.active.value).id)
        providers.restoreDefault()
        assertEquals(AiProviderType.FIREBASE_DEFAULT,
            defaultInsightProfile(providers.profiles.value, providers.active.value).type)
    }

    @Test
    fun insightUsesAwsByDefaultAndOverridesDoNotChangeTheActiveProviderOrLeakCredentials() = runBlocking {
        val aws = AwsCodexConfig("", "https://example.invalid/qifei-logs/sync/backup", " $credential ")
        val providers = AiProviderStore(app, awsCodex = aws) { aes }
        val ai = SocraticAiService(providers, client)
        reply = """```json
            {"diagnosis":"按计划运动","suggestions":[{"title":"定下周计划","followUpPrompt":"安排三次运动"}]}
            ```"""
        val result = ai.runPersonalInsight("分析运动", AiTask.INSIGHT_ANALYSIS)
        assertEquals("按计划运动", result.diagnosis)
        assertEquals("安排三次运动", result.suggestions.first().followUpPrompt)
        val request = requests.single()
        assertEquals("https://example.invalid/qifei-logs/ai/v1/chat/completions", request.url.toString())
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        val body = JSONObject(buffer.readUtf8())
        assertEquals("gpt-6.3-astra", body.getString("model"))
        assertTrue("分析运动" in body.toString() && "actionPayload" in body.toString())
        assertFalse(credential in body.toString() || credential in request.toString() || credential in result.toString())
        assertTrue(request.withAiCredentials().header("Authorization") == "Bearer $credential")
        providers.save(gemini, "demo-gemini-key")
        providers.activate(gemini.id)
        ai.runPersonalInsight("制定运动计划", AiTask.ACTION_PLAN, aws.profile)
        assertEquals(request.url, requests.last().url)
        assertEquals(gemini.id, providers.active.value.id)
        ai.runPersonalInsight("制定运动计划", AiTask.ACTION_PLAN)
        assertTrue(requests.last().withAiCredentials().header("x-goog-api-key") == "demo-gemini-key")
        reply = """{"diagnosis":"答复","suggestions":[{"title":"清单",
            "actionPayload":{"checklist":["\u0066ixture-credential-only"]}}]}"""
        val failure = assertThrows(AiApiException::class.java) {
            runBlocking { ai.runPersonalInsight("请给清单", AiTask.ACTION_PLAN, aws.profile) }
        }
        assertFalse(credential in failure.toString())
        assertFalse(credential in AppDiagnosticLogger.get(app).exportText())
    }

    @Test
    fun thinkingSwitchOpensSettingsForBuiltinAndRemembersMenuChoice() = runComposeUiTest {
        var opened = false
        setContent {
            QiFeiTheme {
                ThinkingAiSwitch(store.profiles.collectAsStateWithLifecycle().value,
                    store.active.collectAsStateWithLifecycle().value, enabled = true,
                    activate = store::activate, onSettings = { opened = true }, onError = { fail(it) })
            }
        }
        onNodeWithTag("thinking_ai_switch").performClick()
        assertTrue(opened)
        opened = false
        val work = web.copy(webAccountLabel = "工作号")
        runBlocking { store.save(work) }
        onNodeWithTag("thinking_ai_switch").performClick()
        onNodeWithText("${work.name} · 工作号").performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.id == work.id }
        val restarted = AiProviderStore(app) { aes }
        runBlocking { restarted.load() }
        assertEquals(work.id, restarted.active.value.id)
        onNodeWithTag("thinking_ai_switch").assertTextContains("工作号", substring = true).performClick()
        onNodeWithText("管理 AI 与账号设置…").performClick()
        assertTrue(opened)
    }

    @Test
    fun geminiOffersAccountSlotsAndBrowserSelection() = runComposeUiTest {
        app.installTestBrowser("com.microsoft.emmx", "Edge")
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithText("Gemini").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.name == "Gemini 网页版" }
        onNodeWithText("账号与浏览器记忆").assertExists()
        onNodeWithText("账号 1 (u/1)").performScrollTo()
        onNodeWithText("自动检测").assertIsSelected()
        onNodeWithText("Edge").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.preferredBrowserPackage == "com.microsoft.emmx" }
        onNodeWithText("账号 1 (u/1)").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webAccountHint == "1" }
        val restarted = AiProviderStore(app) { aes }
        runBlocking { restarted.load() }
        assertEquals("1", restarted.active.value.webAccountHint)
        assertEquals("com.microsoft.emmx", restarted.active.value.preferredBrowserPackage)
        onNodeWithText("打开并验证登录态").performScrollTo().performClick()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals("https://gemini.google.com/u/1/app", intent.dataString)
        assertEquals("com.microsoft.emmx", intent.`package`)
        onNodeWithText("或指定 Google 订阅邮箱").performScrollTo().performTextInput("pro@gmail.com")
        onNodeWithText("保存账号设置").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webAccountHint == "pro@gmail.com" }
        onNodeWithText("测试复制与回复解析").performScrollTo().performClick()
        assertEquals("https://gemini.google.com/app?authuser=pro%40gmail.com", shadowOf(app).nextStartedActivity.dataString)
        onNodeWithText("打开账号选择页（核对订阅号）").performScrollTo().performClick()
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals("com.microsoft.emmx", chooser.`package`)
        assertEquals("https://gemini.google.com/app", chooser.data!!.getQueryParameter("continue"))
    }

    @Test
    fun editingSavedWebAccountImmediatelyPersistsOnlyTheBrowser() = runComposeUiTest {
        app.installTestBrowser("com.android.chrome", "Chrome")
        app.installTestBrowser("com.microsoft.emmx", "Edge")
        val saved = AiProviderStore.templates.single { it.id == "gemini-web" }
            .copy(webAccountHint = "1", preferredBrowserPackage = "com.android.chrome").validated()
        runBlocking { store.save(saved) }
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithContentDescription("编辑Gemini 网页版").performScrollTo().performClick()
        onNodeWithTag("ai_address").performScrollTo().performTextReplacement("https://gemini.google.com/app/draft")
        onNodeWithText("或指定 Google 订阅邮箱").performScrollTo().performTextInput("draft@gmail.com")
        onNodeWithText("指定浏览器（记住选择）").performScrollTo()
        onNodeWithText("Edge").performScrollTo().assertIsDisplayed().performClick()
        waitUntil(timeoutMillis = 5000) {
            onAllNodes(hasText("Edge") and isSelected() and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }

        val restarted = AiProviderStore(app) { aes }
        runBlocking { restarted.load() }
        assertEquals(saved.copy(preferredBrowserPackage = "com.microsoft.emmx"),
            restarted.profiles.value.single { it.id == saved.id })
        assertEquals(AiProviderType.FIREBASE_DEFAULT, restarted.active.value.type)
        onNodeWithTag("ai_address").assertTextContains("https://gemini.google.com/app/draft")
        onNodeWithText("或指定 Google 订阅邮箱").assertTextContains("draft@gmail.com")
    }

    @Test
    fun editingEmailKeepsLeadingDigitWhileTypingAndTestingDraft() = runComposeUiTest {
        val first = AiProviderStore.templates.single { it.id == "gemini-web" }
        runBlocking { store.save(first); store.activate(first.id) }
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithContentDescription("编辑Gemini 网页版").performScrollTo().performClick()
        val email = onNodeWithText("或指定 Google 订阅邮箱").performScrollTo()
        email.performTextInput("1")
        email.assertTextContains("1")
        email.performTextInput("23@gmail.com")
        onNodeWithText("打开测试").performScrollTo().performClick()
        assertEquals("https://gemini.google.com/app?authuser=123%40gmail.com", shadowOf(app).nextStartedActivity.dataString)
        onNodeWithText("取消").performClick()
        assertEquals("", store.active.value.webAccountHint)
    }

    @Test
    fun nonGoogleAccountNoteStaysOutOfTheLaunchUrl() = runComposeUiTest {
        runBlocking { store.save(web); store.activate(web.id) }
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithText("账号 1 (u/1)").assertDoesNotExist()
        onNodeWithText("账号备注（如 Plus 主号 / 工作号）").performScrollTo().performTextInput("Plus 主号")
        onNodeWithText("保存账号设置").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webAccountHint == "Plus 主号" }
        onNodeWithText("打开并验证登录态").performScrollTo().performClick()
        assertEquals("https://chatgpt.com/", shadowOf(app).nextStartedActivity.dataString)
    }

    @Test
    fun addingAnotherAccountLeavesTheFirstIntactAndShortcutRecallsLastChoice() = runComposeUiTest {
        app.installTestBrowser("com.microsoft.emmx", "Edge")
        val first = AiProviderStore.templates.single { it.id == "gemini-web" }.copy(webAccountHint = "0")
        runBlocking { store.save(first); store.activate(first.id) }
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithText("+ 添加同站点新账号").performScrollTo().performClick()
        onNodeWithText("账号 2 (u/2)").performScrollTo().performClick()
        onNodeWithText("Edge").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        onNodeWithText("账号别名（可选）").performScrollTo().performTextInput("工作号")
        assertEquals(2, store.profiles.value.size)
        onNodeWithText("保存").performClick()
        waitUntil(timeoutMillis = 5000) { store.profiles.value.size == 3 }
        val second = store.profiles.value.single { it.webAccountLabel == "工作号" }
        assertEquals("2", second.webAccountHint)
        assertEquals("com.microsoft.emmx", second.preferredBrowserPackage)
        assertEquals("", store.active.value.preferredBrowserPackage)
        assertEquals("0", store.active.value.webAccountHint)
        onNodeWithTag("ai_select_${second.id}").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.id == second.id }
        onNodeWithText("ChatGPT / Codex").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.name == web.name }
        onNodeWithText("Gemini").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.name == first.name }
        assertEquals(second.id, store.active.value.id)
    }

    @Test
    fun sheetAndWorkspaceOpenSelectedAccountAndAllowTemporarySwitch() = runComposeUiTest {
        app.installTestBrowser("com.microsoft.emmx", "Edge")
        val profile = AiProviderStore.templates.single { it.id == "gemini-web" }
            .copy(webAccountHint = "1", preferredBrowserPackage = "com.microsoft.emmx")
        val request = WebAiRequest(profile, AiTask.REVIEW, "检查", null, {}, {})
        setContent { QiFeiTheme { WebAiBridgeSheet(request) } }
        onNodeWithText("Gemini 网页版 · 账号 1 (u/1) · Edge").assertExists()
        onNodeWithText("复制提示词并打开网页 AI").performScrollTo().performClick()
        val launched = shadowOf(app).nextStartedActivity
        assertEquals("com.microsoft.emmx", launched.`package`)
        assertEquals("https://gemini.google.com/u/1/app", launched.dataString)
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", "刚复制的回复"))
        onNodeWithText("换个 Google 账号打开").performScrollTo().performClick()
        assertEquals("刚复制的回复", clipboard.primaryClip!!.getItemAt(0).text.toString())
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals("accounts.google.com", chooser.data!!.host)
        assertEquals("com.microsoft.emmx", chooser.`package`)
        onNodeWithText("切换到内置工作台").performScrollTo().performClick()
        onNodeWithText("复制提示词并打开网页 AI").performScrollTo().performClick()
        val view = runOnIdle {
            WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }.filterIsInstance<WebView>().single()
        }
        runOnIdle { assertEquals(launched.dataString, shadowOf(view).lastLoadedUrl) }
        onNodeWithText("切换 Google 账号").performClick()
        runOnIdle { assertEquals(chooser.dataString, shadowOf(view).lastLoadedUrl) }
        onNodeWithText("浏览器打开").performClick()
        assertEquals(launched.dataString, shadowOf(app).nextStartedActivity.dataString)
    }

    @Test
    fun workspaceBlocksExternalSchemesAndInsecureFormPostsAndOffersBrowserFallback() = runComposeUiTest {
        val profile = web.copy(webOpenMode = WebAiOpenMode.IN_APP_WORKSPACE)
        val request = WebAiRequest(profile, AiTask.REVIEW, "检查", null, {}, {})
        setContent { QiFeiTheme { WebAiBridgeSheet(request) } }
        onNodeWithText("复制提示词并打开网页 AI").performScrollTo().performClick()
        runOnIdle {
            val view = WindowInspector.getGlobalWindowViews().asSequence()
                .flatMap { it.allViews }.filterIsInstance<WebView>().single()
            assertEquals(web.webUrl, shadowOf(view).lastLoadedUrl)
            assertTrue(view.settings.javaScriptEnabled && view.settings.domStorageEnabled)
            assertFalse(view.settings.allowFileAccess || view.settings.allowContentAccess)
            for (url in listOf("intent://external", "http://example.org", "https://chatgpt.com/login")) {
                val navigation = object : WebResourceRequest {
                    override fun getUrl() = Uri.parse(url)
                    override fun getMethod() = "POST"
                    override fun isForMainFrame() = true
                    override fun isRedirect() = false
                    override fun hasGesture() = true
                    override fun getRequestHeaders() = emptyMap<String, String>()
                }
                val client = view.webViewClient
                val blocked = !url.startsWith("https://")
                assertEquals(blocked, client.shouldOverrideUrlLoading(view, navigation))
                // WebView 不会为表单 POST 调用 shouldOverrideUrlLoading。
                assertEquals(blocked, client.shouldInterceptRequest(view, navigation) != null)
            }
        }
        onNodeWithText("已拦截非 HTTPS", substring = true).assertExists()
        onNodeWithText("浏览器打开").performClick()
        assertEquals(web.webUrl, shadowOf(app).nextStartedActivity.dataString)
        onNodeWithText("关闭").performClick()
        onNodeWithText("粘贴网页 AI 回复并继续").assertExists()
    }

    @Test
    fun draftUsesSelectedWorkspaceForLoginAndParsingWithoutActivatingIt() = runComposeUiTest {
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithText("+ 添加自定义 AI").performScrollTo().performClick()
        onNodeWithText("选择类型或套用预设").performScrollTo().performClick()
        onNodeWithText(web.name).performScrollTo().performClick()
        onNodeWithText("内置工作台").performScrollTo().performClick()
        onNodeWithText("打开测试").performScrollTo().performClick()
        assertNull(shadowOf(app).nextStartedActivity)
        android.webkit.CookieManager.getInstance().setCookie(web.webUrl, "session=example")
        onNodeWithText("已完成登录，记住状态").performClick()
        onNodeWithText("关闭").performClick()
        onNodeWithText("工作台已保存 Cookie", substring = true).assertExists()
        onNodeWithText("清除内置工作台登录态").performScrollTo().performClick()
        onNodeWithText("确认清除").performClick()
        onNodeWithText("工作台暂无 Cookie", substring = true).assertExists()
        onNodeWithText("测试复制与回复解析").performScrollTo().performClick()
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", """{"passed":false,"feedback":"连接测试通过"}"""))
        onNodeWithText("粘贴并继续").performClick()
        onNodeWithText("回复与测试题不符", substring = true).assertIsDisplayed()
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", """{"passed":true,"feedback":"连接测试通过"}"""))
        onNodeWithText("粘贴并继续").performClick()
        onNodeWithText("✅ 网页 AI 全流程测试通过").assertExists()
        assertEquals(AiProviderType.FIREBASE_DEFAULT, store.active.value.type)
        assertEquals(1, store.profiles.value.size)
    }

    @Test
    fun webShortcutsReuseProfilesAndTestTheSelectedSiteWithoutApiCredentials() = runComposeUiTest {
        val tester = WebAiConnectivityTester(OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("chatgpt.com", chain.request().url.host)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("ok".toResponseBody()).build()
        }.build())
        val ai = SocraticAiService(store, client, tester)
        setContent { QiFeiTheme { AiSettingsPanel(store, ai) {} } }
        onNodeWithText("网页订阅复用", substring = true).assertExists()
        onNodeWithText("API 直连", substring = true).assertExists()
        onNodeWithText("ChatGPT / Codex").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.name == web.name }
        onNodeWithText("复用浏览器登录态", substring = true).assertExists()
        onNodeWithText("测试连通性").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("HTTP 200", substring = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("毫秒", substring = true).assertIsDisplayed()
        onNodeWithText("测试复制与回复解析").performScrollTo().performClick()
        assertEquals("chatgpt.com", shadowOf(app).nextStartedActivity.data?.host)
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        assertEquals("""请只回复 JSON：{"passed":true,"feedback":"连接测试通过"}""",
            clipboard.primaryClip!!.getItemAt(0).text.toString())
        onNodeWithText("粘贴并校验").performScrollTo().performClick()
        onNodeWithText("仍是提示词", substring = true).assertExists()
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", """{"passed":true,"feedback":"连接测试通过"}"""))
        onNodeWithText("粘贴并校验").performScrollTo().performClick()
        onNodeWithText("✅ 网页 AI 全流程测试通过").assertExists()
        onNodeWithText("内置工作台").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webOpenMode == WebAiOpenMode.IN_APP_WORKSPACE }
        onNodeWithText("打开并验证登录态").performScrollTo().performClick()
        onNodeWithText("已完成登录，记住状态").performClick()
        onNodeWithText("关闭").performClick()
        onNodeWithText("Gemini").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.name == "Gemini 网页版" }
        onNodeWithText("ChatGPT / Codex").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webOpenMode == WebAiOpenMode.IN_APP_WORKSPACE }
        assertEquals(3, store.profiles.value.size)
    }

    @Test
    fun sheetSwitchesIntoWorkspaceAndSubmitsWithoutLeavingTheTask() = runComposeUiTest {
        var received = ""
        val request = WebAiRequest(web, AiTask.REVIEW, "请判断", null, {
            received = WebAiResponseParser.parse(AiTask.REVIEW, it).getString("feedback")
        }, {})
        setContent { QiFeiTheme { WebAiBridgeSheet(request) } }
        onNodeWithText("切换到内置工作台").performScrollTo().performClick()
        onNodeWithText("复制提示词并打开网页 AI").performScrollTo().performClick()
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        assertEquals(request.prompt, clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertNull(shadowOf(app).nextStartedActivity)
        onNodeWithText("复制提示词").performClick()
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", """{"passed":true,"feedback":"收到了"}"""))
        onNodeWithText("粘贴并继续").performClick()
        waitUntil(timeoutMillis = 5000) { received == "收到了" }
        onNodeWithText("切换到浏览器").performScrollTo().performClick()
        onNodeWithText("切换到内置工作台").assertExists()
    }

    @Test
    fun encryptedProfilesRouteRealServiceMethodsWithoutAddingCredentialsToFullBackup() = runBlocking {
        store.save(openAi, credential)
        store.save(gemini, "gemini-$credential")
        store.activate(openAi.id)
        store.save(openAi.copy(model = "gpt-5.3-codex"))
        val restarted = AiProviderStore(app) { aes }
        val ai = SocraticAiService(restarted, client)
        val result = ai.testActiveProviderConnection()
        assertTrue(result.first && "毫秒" in result.second)
        val request = requests.single()
        assertEquals("Bearer $credential", request.withAiCredentials().header("Authorization"))
        val payload = JSONObject(Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8())
        assertEquals("gpt-5.3-codex", payload.getString("model"))
        assertEquals("json_object", payload.getJSONObject("response_format").getString("type"))
        reply = """{"sincere":true,"feedback":"已找到比较对象","frustrationDetected":false,"hintText":"先固定哪个变量？"}"""
        val hint = ai.assessEffortAndGenerateHint("如何比较？", "实验", "我想先比较两种材料的反应速度",
            "怎样控制条件", SocraticState.HINT_L1, MentorStyle.PEER_COMPANION, null)
        assertEquals("先固定哪个变量？", hint.hintText)
        restarted.activate(gemini.id)
        reply = """{"clearEnough":false,"probeQuestion":"温度改变了什么？"}"""
        assertFalse(ai.evaluateFeynmanArticulation("实验", "温度", "改变温度会影响反应速度",
            MentorStyle.STRICT_MASTER, byteArrayOf(1, 2)).clearEnough)
        val direct = requests.last()
        assertNull(direct.url.query)
        assertEquals("gemini-$credential", direct.withAiCredentials().header("x-goog-api-key"))
        assertTrue("audio" in Buffer().also { requireNotNull(direct.body).writeTo(it) }.readUtf8())
        reply = """{"title":"实验","questionPrompt":"哪一项改变了？","clueL1":"温度？","clueL2":"观察冰块","clueL3":"对照 ___"}"""
        val picture = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        assertEquals("实验", ai.ingestMultimodalImage(picture, "条件").title)
        assertTrue("image" in Buffer().also { requireNotNull(requests.last().body).writeTo(it) }.readUtf8())
        assertEquals("实验", ai.ingestMultimodalSource(MultimodalSourceType.TEXT_CLIPBOARD, "实验条件", "").title)
        reply = """{"verified":true,"extractedAmountYuan":12,"withinBudget":true,"verdictMessage":"在预算内"}"""
        assertEquals(12.0, ai.verifySpendingReceiptImage(picture, 50, false).extractedAmountYuan, 0.0)
        reply = """{"passed":false,"feedback":"请说明对照组"}"""
        assertFalse(ai.gradeDelayedReview("实验", "如何比较？", "温度", "观察反应速度").passed)
        val repo = LocalGuestQiFeiRepository(app)
        repo.ensureUserProfileInitialized("游客").getOrThrow()
        val backups = DataBackupSyncManager(app, repo, JournalAndGoalStore(app), LocalPrivacySandbox(app))
        val exported = backups.exportBackupJson(backups.snapshot())
        assertFalse(credential in File(app.filesDir, "qifei_private_sandbox/ai_keys.enc").readBytes().decodeToString())
        assertFalse(credential in exported || "apiKey" in exported)
        restarted.delete(gemini.id)
        assertEquals(AiProviderType.FIREBASE_DEFAULT, restarted.active.value.type)
    }

    @Test
    fun jsonMarkdownAndPlainRepliesKeepTheRequestedLevelAndRespectExplicitRejections() {
        val json = """{"sincere":true,"feedback":"方向合理","frustrationDetected":false,"hintText":"先固定哪个量？"}"""
        val level = SocraticState.HINT_L1
        for (raw in listOf(json, "```json\n$json\n```", "先固定哪个量？")) {
            val parsed = WebAiResponseParser.parse(AiTask.HINT, raw, targetHintLevel = level)
            assertEquals("先固定哪个量？", service.parseEffort(parsed, level).hintText)
        }
        val split = WebAiResponseParser.parse(AiTask.HINT, "L1：集合 {1,2} 有几个元素？\nL2：多一层\nL3：填 ___",
            targetHintLevel = level)
        assertEquals("集合 {1,2} 有几个元素？", split.getString("hintText"))
        assertFalse("多一层" in split.toString())
        for (bad in listOf("L2：提前给出类比", "sincere: 0", "{\"sincere\":", "答案是 42", "")) {
            assertThrows(IllegalArgumentException::class.java) {
                service.parseEffort(WebAiResponseParser.parse(AiTask.HINT, bad, targetHintLevel = level), level)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebAiResponseParser.parse(AiTask.HINT, json, targetHintLevel = SocraticState.LOCKED)
        }
        for (rejection in listOf("不通过：请补充论证", "未通过审核，请补充", "sincere=false", "sincere: false")) {
            val denied = service.parseEffort(WebAiResponseParser.parse(AiTask.HINT, "$rejection\nhintText: 隐藏线索"), level)
            assertFalse(denied.sincere)
            assertFalse("隐藏线索" in denied.feedback)
            assertTrue(denied.hintText.isEmpty())
        }
        val text = "保持温度不变，才能比较两种材料。"
        val polished = service.parseFeynman(WebAiResponseParser.parse(AiTask.FEYNMAN, text, "什么是对照组？"))
        assertEquals(text, polished.polishedArticulation)
        assertFalse(service.parseFeynman(WebAiResponseParser.parse(AiTask.FEYNMAN, "未通过：请解释变量")).clearEnough)
        assertFalse(WebAiResponseParser.parse(AiTask.REVIEW, "判定：未通过\n简评：缺少对照组").getBoolean("passed"))
    }

    @Test
    fun notesSettingsOpenAiConfiguration() = runComposeUiTest {
        var opened = false
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, {}, {}, { _, _ -> }, {},
                    onAiSettings = { opened = true })
            }
        }
        onNodeWithTag("archive_settings").performClick()
        onNodeWithText("AI 引擎设置").performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test
    fun panelCanTestDraftSaveSwitchEditAndDeleteWithoutActivatingOnTest() = runComposeUiTest {
        setContent { QiFeiTheme { AiSettingsPanel(store, service) {} } }
        onNodeWithText("+ 添加自定义 AI").performScrollTo().performClick()
        onNodeWithTag("ai_key").performScrollTo().performTextInput(credential)
        onNodeWithText("测试连接").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("连接成功", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(AiProviderType.FIREBASE_DEFAULT, store.active.value.type)
        assertEquals(1, store.profiles.value.size)
        assertEquals("Bearer $credential", requests.single().withAiCredentials().header("Authorization"))
        onNodeWithText("选择类型或套用预设").performScrollTo().performClick()
        onNodeWithText(web.name).performScrollTo().performClick()
        onNodeWithTag("ai_key").assertDoesNotExist()
        onNodeWithText("打开测试").performScrollTo().performClick()
        assertEquals("chatgpt.com", shadowOf(app).nextStartedActivity.data?.host)
        onNodeWithText("保存").performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("+ 添加自定义 AI").fetchSemanticsNodes().isNotEmpty() }
        val saved = store.profiles.value.last()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.resolveApiKey(openAi.copy(id = saved.id), "") }
        }
        onNodeWithTag("ai_select_${saved.id}").performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.id == saved.id }
        onNodeWithContentDescription("编辑${saved.name}").performClick()
        onNodeWithTag("ai_address").performTextReplacement("https://assistant.example.org/chat")
        onNodeWithText("保存").performClick()
        waitUntil(timeoutMillis = 5000) { store.active.value.webUrl.endsWith("/chat") }
        onNodeWithContentDescription("删除${saved.name}").performClick()
        onNodeWithText("确认删除").performClick()
        waitUntil(timeoutMillis = 5000) { store.profiles.value.size == 1 }
        assertEquals(AiProviderType.FIREBASE_DEFAULT, store.active.value.type)
    }

    @Test
    fun sheetCopiesOnlyPromptOpensSelectedBrowserAndReadsRepliesOnClick() = runComposeUiTest {
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        val prompt = "仅反问，不直接给出答案。"
        var received = ""
        var cancelled = false
        val request = WebAiRequest(web, AiTask.HINT, prompt, null, {
            require(it != prompt) { "请复制回复" }
            received = it
        }, { cancelled = true })
        setContent { QiFeiTheme { WebAiBridgeSheet(request) } }
        clipboard.setPrimaryClip(ClipData.newPlainText("旧剪贴板", credential))
        onNodeWithText("粘贴网页 AI 回复并继续").assertIsNotEnabled()
        onNodeWithText("复制提示词并打开网页 AI").performScrollTo().performClick()
        assertEquals(prompt, clipboard.primaryClip!!.getItemAt(0).text.toString())
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(web.webUrl, intent.dataString)
        val submit = onNodeWithText("粘贴网页 AI 回复并继续")
        submit.performClick()
        onNodeWithText("请复制回复").assertExists()
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", "先固定哪个量？"))
        assertEquals("", received)
        submit.performClick()
        assertEquals("先固定哪个量？", received)
        onNodeWithTag("web_ai_reply").performTextInput("先改变哪个量？")
        submit.performClick()
        assertEquals("先改变哪个量？", received)
        onNodeWithText("取消").performClick()
        assertTrue(cancelled)
    }
}
