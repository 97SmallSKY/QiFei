package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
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
    private val store = AiProviderStore(app) { aes }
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
        assertEquals("Bearer $credential", request.header("Authorization"))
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
        assertEquals("gemini-$credential", direct.header("x-goog-api-key"))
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
        assertEquals("Bearer $credential", requests.single().header("Authorization"))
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
