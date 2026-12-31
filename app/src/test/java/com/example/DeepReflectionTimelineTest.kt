package com.example

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiProviderStore
import com.example.ai.AiProviderType
import com.example.ai.AiTask
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.SocraticAiService
import com.example.data.reflectionGuidanceAppendix
import com.example.domain.MentorStyle
import com.example.domain.ReflectionTimelineHelper
import com.example.domain.SocraticSession
import com.example.domain.SocraticStarterPrompts
import com.example.domain.SocraticState
import com.example.ui.screens.SocraticStudioScreen
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class DeepReflectionTimelineTest {
    private fun localTime(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 25) =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute)
        }.timeInMillis

    @Test
    fun ponderingCountsLocalDatesIncludingTheFirstDay() {
        val start = localTime(2026, 12, 31, 23, 59)
        assertEquals(1, ReflectionTimelineHelper.daysPondering(start, start + 59_999))
        assertEquals(2, ReflectionTimelineHelper.daysPondering(start, localTime(2027, 1, 1, 0, 0)))
        assertEquals(4, ReflectionTimelineHelper.daysPondering(start, localTime(2027, 1, 3)))
        assertEquals(1, ReflectionTimelineHelper.daysPondering(start, localTime(2026, 12, 30)))
        assertEquals(3, ReflectionTimelineHelper.daysPondering(localTime(2024, 2, 28), localTime(2024, 3, 1)))
    }

    @Test
    fun sessionMetaShowsCreationTimeAndOnlySignalsSavingAfterOneMinute() {
        val start = localTime(2026, 12, 27)
        val now = localTime(2026, 12, 29)
        assertEquals("草稿自动保存，可随时改天继续", ReflectionTimelineHelper.formatSessionMeta(null, now, now))
        assertEquals("始于 12月27日 12:25 · 第 1 天", ReflectionTimelineHelper.formatSessionMeta(start, null, start))
        assertEquals("始于 12月27日 12:25 · 第 3 天", ReflectionTimelineHelper.formatSessionMeta(start, start + 59_999, now))
        assertEquals("始于 12月27日 12:25 · 第 3 天 · 已自动保存",
            ReflectionTimelineHelper.formatSessionMeta(start, start + 60_000, now))
    }

    @Test
    fun continuationKeepsExistingTextAndOnlyAppendsCompleteMarkdownBlocks() {
        val now = localTime(2026, 1, 5, 9, 7)
        val heading = "### 1月5日 09:07\n"
        val template = """
            ### 1月5日 09:07 · 反思
            - **我在逃避或害怕什么**：
            - **可能忽略的盲点**：
            - [ ] 明天 15 分钟最小一步：
        """.trimIndent()
        for ((append, expected) in listOf(
            ReflectionTimelineHelper::appendTimestampHeading to heading,
            ReflectionTimelineHelper::appendReflectionTemplate to template
        )) {
            assertEquals(expected, append("", now))
            assertEquals(expected, append(" \n ", now))
            assertEquals("昨天的记录\n\n$expected", append("昨天的记录", now))
            val fits = "字".repeat(4000 - expected.length - 2)
            assertEquals("$fits\n\n$expected", append(fits, now))
            val tooLong = fits + "字"
            assertEquals(tooLong, append(tooLong, now))
        }
    }

    @Test
    fun reflectionIsSecondAndOffersSpecificQuestionsAndStuckPoints() {
        assertEquals(listOf("深度思考", "反思与破局", "算法与系统", "语言与表达", "经济学与决策", "哲思与写作"),
            SocraticStarterPrompts.byDomain.keys.toList())
        val questions = SocraticStarterPrompts.byDomain.getValue("反思与破局")
        assertEquals(3, questions.size)
        assertTrue(questions[0].contains("投简历、准备面试"))
        assertTrue(questions[1].contains("对被拒绝的恐惧"))
        assertTrue(questions[2].contains("明天 15 分钟"))
        assertEquals(listOf("害怕失败/被拒", "总想准备好再动", "不知第一步做什么"),
            ReflectionTimelineHelper.stuckPointSuggestions("反思与破局"))
        assertEquals(listOf("概念边界不清", "反例推不出来", "不知从哪开始"),
            ReflectionTimelineHelper.stuckPointSuggestions("深度思考"))
    }

    @Test
    fun onlyReflectionUsesEmotionalAndActionGuidance() {
        val guidance = reflectionGuidanceAppendix("反思与破局")
        for (term in listOf("不说教", "合理化", "情绪回避", "认知盲点", "真实感受", "明天", "最小一步", "不要求学术推导")) {
            assertTrue(term, term in guidance)
        }
        for (domain in SocraticStarterPrompts.byDomain.keys - "反思与破局") {
            assertEquals("", reflectionGuidanceAppendix(domain))
        }
    }

    private suspend fun webStore(context: Context): AiProviderStore {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = AiProviderStore(context) { key }
        val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }
        store.save(web)
        store.activate(web.id)
        return store
    }

    @Test
    fun explicitDomainGuidesBothHintAndFeynmanRequests() = runBlocking {
        val service = SocraticAiService(webStore(ApplicationProvider.getApplicationContext()))
        val title = "为什么没投简历？"
        val draft = "我在点投递前关掉了页面，因为担心被拒绝。"
        val style = MentorStyle.PEER_COMPANION
        withTimeout(5_000) {
            for (domain in listOf("反思与破局", "深度思考")) {
                for (task in listOf(AiTask.HINT, AiTask.FEYNMAN)) {
                    val pending = launch {
                        if (task == AiTask.HINT) {
                            service.assessEffortAndGenerateHint(title, domain, draft, "", SocraticState.HINT_L1, style, null)
                        } else {
                            service.evaluateFeynmanArticulation(title, "", draft, style, domain = domain)
                        }
                    }
                    val request = service.webBridge.request.filterNotNull().first()
                    assertEquals(task, request.task)
                    assertEquals("$task · $domain", domain == "反思与破局", "明天可验证的最小一步" in request.prompt)
                    request.cancel()
                    pending.join()
                }
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun feynmanSubmissionUsesTheCurrentSessionsDomainInThePrompt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = webStore(context)
        Dispatchers.setMain(Dispatchers.Unconfined)
        val repository = LocalGuestQiFeiRepository(context)
        val vm = QiFeiViewModel(context, "游客", repository, aiStore = store)
        try {
            withTimeout(5_000) {
                vm.profileState.first { it is DataState.Success && it.data != null }
                val draft = "我在点投递前关掉了页面，因为担心被拒绝。"
                val guidanceTerms = listOf("情绪回避", "认知盲点", "明天可验证的最小一步")
                for (domain in listOf("深度思考", "反思与破局", "深度思考")) {
                    val session = SocraticSession(domain = domain, promptTitle = "为什么没投简历？",
                        state = SocraticState.FEYNMAN_POLISH.name)
                    val id = repository.createSession(session).getOrThrow()
                    vm.submitFeynmanArticulation(session.copy(id = id), draft)
                    val request = vm.aiService.webBridge.request.filterNotNull().first()
                    assertEquals(draft, repository.observeSessions().first().single { it.id == id }.feynmanDraft)
                    assertEquals(AiTask.FEYNMAN, request.task)
                    assertTrue(draft in request.prompt)
                    val expected = if (domain == "反思与破局") guidanceTerms else emptyList()
                    assertEquals(domain, expected, guidanceTerms.filter { it in request.prompt })
                    request.cancel()
                    vm.feedback.first { !it.aiBusy }
                }
            }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Composable
    private fun Studio(sessions: List<SocraticSession>, save: (String) -> Unit = {}) {
        QiFeiTheme {
            SocraticStudioScreen(
                profile = null, sessions = sessions, clues = emptyList(), cards = emptyList(),
                aiBusy = false, busyMessage = "", circuitBreakerDialog = null,
                onToggleMentorStyle = {}, onStartSession = { _, _, _, _ -> },
                onSaveDraft = { _, draft, _ -> save(draft) }, onSaveFeynmanDraft = { _, _ -> },
                onRequestHint = { _, _, _, _, _ -> }, onDowngradeBaseline = {},
                onDismissCircuitBreaker = {}, onEnterFeynman = { _, _, _ -> }, onSubmitFeynman = { _, _, _ -> }
            )
        }
    }

    @Test
    fun reflectionChangesTheComposerWithoutStartingASession() = runComposeUiTest {
        setContent { Studio(emptyList()) }
        onNodeWithText("今天想弄懂什么问题？").assertExists()
        onNodeWithTag("domain_menu").performClick()
        onNodeWithText("反思与破局").performClick()
        onNodeWithText("最近卡在哪件事上？").assertExists()
        onNodeWithText("写下一直没做成的事（如投简历、准备面试），或选下方切口").assertExists()
        onNodeWithTag("start_socratic_session_button").assertTextContains("开始自我反思")
        val question = SocraticStarterPrompts.byDomain.getValue("反思与破局").first()
        onNodeWithText(question).performScrollTo().performClick()
        onNodeWithTag("challenge_prompt_input").assertTextContains(question)
    }

    @Test
    fun sessionDatesAndStagesSurviveSwitchingToRetelling() = runComposeUiTest {
        val created = Calendar.getInstance().apply { add(Calendar.DATE, -2) }.time
        val stamp = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(created)
        val reflection = SocraticSession(id = "job", promptTitle = "简历为什么没投？",
            domain = "反思与破局", createdAt = Timestamp(created))
        val retelling = SocraticSession(id = "explain", promptTitle = "怎样检查边界？",
            state = SocraticState.FEYNMAN_POLISH.name, createdAt = Timestamp(Date(localTime(2026, 12, 29))))
        setContent { Studio(listOf(reflection, retelling)) }
        onNodeWithTag("session_created_meta").assertTextContains("反思与破局 · 始于 $stamp · 第 3 天")
        onNodeWithText("写下当时发生了什么，以及你的真实感受…").assertExists()
        onNodeWithTag("socratic_stuck_input").performScrollTo().performClick()
        onNodeWithText("例如：改了三遍简历，点投递前却关掉了页面…").assertExists()
        onNodeWithText("总想准备好再动").assertExists()
        onNodeWithText("不知第一步做什么").assertExists()
        onNodeWithText("害怕失败/被拒").performScrollTo().performClick()
        onNodeWithTag("socratic_stuck_input").assertTextContains("害怕失败/被拒")
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_job").assertTextEquals("简历为什么没投？").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "${stamp.substringBefore(' ')} · 反思与破局 · 探索中"))
        onNodeWithTag("session_explain").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "12月29日 · 深度思考 · 待复述")).performClick()
        onNodeWithTag("feynman_input").assertExists()
        onNodeWithTag("draft_append_menu").assertDoesNotExist()
    }

    @Test
    fun continuationRendersACheckableActionAndSavesItWithTheEarlierDraft() = runComposeUiTest {
        val session = SocraticSession(id = "draft", draftText = "昨天打开过招聘页")
        var saved = ""
        setContent { Studio(listOf(session)) { saved = it } }
        onNodeWithTag("draft_append_menu").performClick()
        onNodeWithTag("draft_insert_timestamp").performClick()
        onNodeWithTag("draft_append_menu").performClick()
        onNodeWithTag("draft_insert_reflection_template").performClick()
        onNodeWithText("我在逃避或害怕什么", substring = true).assertExists()
        onNodeWithText("明天 15 分钟最小一步：").assertExists()
        // 先滚动外层页面，再滚动草稿框内的长文。
        onNodeWithTag("socratic_stuck_input").performScrollTo()
        onNode(isToggleable()).assertIsOff().performScrollTo().assertIsDisplayed().performClick()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNode(isToggleable()).assertIsOn()
        assertTrue(saved, saved.startsWith("昨天打开过招聘页\n\n### "))
        assertEquals(2, saved.split("### ").size - 1)
        assertTrue(saved, saved.endsWith("- [x] 明天 15 分钟最小一步："))
    }
}
