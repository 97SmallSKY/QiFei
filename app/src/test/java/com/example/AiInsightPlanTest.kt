package com.example

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.ai.*
import com.example.data.*
import com.example.domain.*
import com.example.ui.screens.AiInsightPlanDialog
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class AiInsightPlanTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val providers = AiProviderStore(context) { key }
    private val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }
    private val vm by lazy { QiFeiViewModel(context, "游客", repo, aiStore = providers,
        privacySandbox = LocalPrivacySandbox(context, java.util.UUID.randomUUID().toString())) }
    private val response = """{"diagnosis":"运动次数不足","highlights":["按时起床"],"risks":["周末容易忘记"],
        "planSteps":["周三约同伴"],"suggestions":[
        {"id":"add","title":"每周游泳","summary":"先试一周","followUpPrompt":"请安排游泳时间",
         "actionType":"ADD_HABIT","actionPayload":{"habitName":"游泳","periodType":"WEEKLY","timesPerPeriod":2,"rewardPoints":4,"penaltyPoints":2}},
        {"id":"adjust","title":"调整早睡","actionType":"ADJUST_HABIT","actionPayload":{"habitName":"原早睡","sleepCutoff":"22:45","penaltyPoints":6}},
        {"id":"goal","title":"新增目标","actionType":"ADD_GOAL","actionPayload":{"goalTitle":"横渡湖泊","goalDescription":"分阶段练习"}},
        {"id":"memo","title":"泳包清单","actionType":"ADD_MEMO","actionPayload":{"memoTitle":"出门前","checklist":["泳镜","泳帽"]}},
        {"id":"bad","title":"分数越界","actionType":"ADD_HABIT","actionPayload":{"habitName":"异常","rewardPoints":999}}
    ]}"""

    @org.robolectric.annotation.Config(qualifiers = "w320dp-h480dp-mdpi")
    @Test
    fun editedPromptUsesSelectedEngineAndRangeAndReportsCanBeCopiedSavedOrDeleted() = runComposeUiTest {
        val other = AiProviderStore.templates.single { it.id == "gemini-web" }
        runBlocking { providers.save(other) }
        setContent { QiFeiTheme { AiInsightPlanDialog(vm) {} } }
        waitUntil(timeoutMillis = 5000) { onAllNodes(hasTestTag("insight_token_HABITS") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("最近 30 天").assertIsSelected()
        onNodeWithText("全部记录").assertIsDisplayed().performClick().assertIsSelected()
        onNodeWithTag("insight_engine").performClick()
        onNodeWithText(other.name).performClick()
        assertEquals(web.id, providers.active.value.id)
        val editor = onNodeWithTag("insight_prompt")
        val question = "最近哪天早睡？\n{{睡眠记录}}"
        editor.performTextReplacement("第一版")
        editor.performTextReplacement(question)
        waitUntil(timeoutMillis = 5000) { vm.aiInsightPrompt.value == question }
        onNodeWithText("发送").assertIsDisplayed().performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiService.webBridge.request.value != null }
        val request = requireNotNull(vm.aiService.webBridge.request.value)
        assertEquals(other.id, request.profile.id)
        assertTrue("最近哪天早睡？" in request.prompt && "【睡眠记录 · 全部记录】" in request.prompt)
        assertFalse("【习惯记录" in request.prompt)
        runBlocking { request.submit(response) }
        waitUntil(timeoutMillis = 5000) { vm.aiInsightState.value.turns.size == 1 && !vm.aiInsightState.value.loading }
        val reports = onNodeWithTag("insight_reports")
        reports.performScrollToNode(hasText("复制报告"))
        onNodeWithText("复制报告").performClick()
        val report = vm.aiInsightState.value.turns.single().reply.report()
        assertEquals(report, context.getSystemService(android.content.ClipboardManager::class.java).readWebReply())
        onNodeWithText("存为便签").performClick()
        waitUntil(timeoutMillis = 5000) { vm.journal.records.value.quickMemos.size == 1 && !vm.aiInsightState.value.loading }
        assertEquals(report, vm.journal.records.value.quickMemos.single().content)
        onNodeWithText("恢复默认").performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiInsightPrompt.value == DEFAULT_INSIGHT_PROMPT }
        onNodeWithText("历史").performClick()
        onNodeWithContentDescription("删除对话").performClick()
        onNodeWithText("确认删除").performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiInsightState.value.entry == null && vm.aiInsightHistory.value.isEmpty() }
        assertEquals(report, vm.journal.records.value.quickMemos.single().content)
    }

    @Test
    fun typingLeavesTheLatestEditInBackupAndDiscardedCredentialsNeverEnterHistory() = runBlocking {
        val credential = "api-test-only-credential"
        providers.save(AiProviderStore.templates.first { it.type == AiProviderType.OPENAI_COMPATIBLE }, credential)
        val prompt = "复盘最近运动和早睡的关系。{{习惯记录}} {{睡眠记录}}"
        repeat(25) {
            val jobs = (1..prompt.length).map { vm.saveAiInsightPrompt(prompt.take(it)) }
            jobs.forEach { it.join() }
            assertEquals(prompt, vm.backup.snapshot().aiInsightPrompt)
        }
        vm.saveAiInsightPrompt("误粘贴 $credential").join()
        assertEquals(prompt, vm.backup.snapshot().aiInsightPrompt)
        val send = vm.sendAiInsightMessage("综合复盘", prompt, profileIdOverride = web.id)
        val request = withTimeout(5000) { vm.aiService.webBridge.request.filterNotNull().first() }
        val failure = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { request.submit("""{"diagnosis":"请复查","suggestions":[{"title":"检查配置","summary":"$credential"}]}""") }
        }
        assertFalse(credential in failure.toString())
        request.cancel()
        send.join()
        assertTrue(vm.privacySandbox.aiInsightHistory.first().isEmpty())
        assertFalse(credential in vm.aiInsightState.value.toString())
        assertFalse(credential in vm.backup.exportBackupJson(vm.backup.snapshot()))
    }

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        providers.save(web)
        providers.activate(web.id)
        repo.ensureUserProfileInitialized("游客").getOrThrow()
        val sleep = repo.observeHabits().first().first { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        repo.updateHabit(sleep.id, mapOf("title" to "原早睡")).getOrThrow()
        vm.privacySandbox.appendHabitCheckIn(sleep.id, 12345)
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        Unit
    }

    @After
    fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun tappingACardSendsImmediatelyAndTheSeparateApplyButtonRequiresConfirmation() = runComposeUiTest {
        val before = runBlocking { repo.loadSnapshotForMigration() }
        setContent { QiFeiTheme { AiInsightPlanDialog(vm) {} } }
        onNodeWithText("AI 复盘与计划").assertIsDisplayed()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("insight_prompt").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("最近 7 天").performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodes(hasTestTag("insight_token_HABITS") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("insight_token_HABITS").performClick()
        onNodeWithText("原早睡", substring = true).assertExists()
        onNodeWithText("从提示词移除").performClick()
        onNodeWithTag("insight_token_HABITS").assertIsNotSelected().performClick()
        onNodeWithText("插入到提示词").performClick()
        onNodeWithTag("insight_token_HABITS").assertIsSelected()
        onNodeWithTag("insight_card_overview").performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiService.webBridge.request.value != null }
        val first = requireNotNull(vm.aiService.webBridge.request.value)
        assertEquals(AiTask.INSIGHT_ANALYSIS, first.task)
        assertTrue("最近 7 天" in first.prompt && "原早睡" in first.prompt)
        runBlocking { first.submit(response) }
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("insight_apply_add").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("insight_apply_add").performClick()
        onNodeWithText("每周 2 次", substring = true).assertExists()
        assertEquals(before, runBlocking { repo.loadSnapshotForMigration() })
        onNodeWithText("取消").performClick()
        assertNull(vm.aiService.webBridge.request.value)
        assertEquals(before, runBlocking { repo.loadSnapshotForMigration() })
        onNodeWithTag("insight_apply_add").performClick()
        onNodeWithText("确认应用").performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiInsightState.value.entry?.appliedSuggestionIds?.contains("add") == true &&
            !vm.aiInsightState.value.loading }
        assertEquals(1, runBlocking { repo.observeHabits().first().count { it.title == "游泳" } })
        onNodeWithText("已应用").assertExists()
        onNodeWithTag("insight_card_add").performClick()
        waitUntil(timeoutMillis = 5000) { vm.aiService.webBridge.request.value != null }
        val second = requireNotNull(vm.aiService.webBridge.request.value)
        assertEquals(AiTask.ACTION_PLAN, second.task)
        assertTrue("请安排游泳时间" in second.prompt && "原早睡" in second.prompt)
        runBlocking { second.submit("建议安排在周三。") }
        waitUntil(timeoutMillis = 5000) { vm.aiInsightState.value.turns.size == 2 && !vm.aiInsightState.value.loading }
        onNodeWithText("历史").performClick()
        onNodeWithText("新建对话").performClick()
        onNodeWithTag("insight_card_overview").assertExists()
        onNodeWithText("历史").performClick()
        onNodeWithTag("insight_history_list").performScrollToIndex(0)
        onNode(hasText("综合复盘并给建议") and hasAnyAncestor(hasTestTag("insight_history_list"))).performClick()
        assertEquals(2, vm.aiInsightState.value.turns.size)
    }

    @Test
    fun webConversationSavesReportsButOnlyConfirmedActionsChangeUserRecords() = runBlocking {
        val old = repo.loadSnapshotForMigration()
        val template = "复盘 {{习惯记录}}"
        vm.saveAiInsightPrompt(template).join()
        assertEquals(template, vm.privacySandbox.aiInsightPrompt.first())
        val send = vm.sendAiInsightMessage("看习惯", template, InsightTimeRange.LAST_7_DAYS, AiTask.INSIGHT_ANALYSIS, web.id)
        val request = withTimeout(5000) { vm.aiService.webBridge.request.filterNotNull().first() }
        assertEquals(AiTask.INSIGHT_ANALYSIS, request.task)
        assertTrue("原早睡" in request.prompt && "最近 7 天" in request.prompt)
        assertFalse("{{习惯记录}}" in request.prompt)
        assertFalse("【睡眠记录" in request.prompt)
        request.submit(response)
        send.join()
        val entry = vm.privacySandbox.aiInsightHistory.first().single()
        assertEquals(1, entry.turns.size)
        assertEquals("看习惯", entry.turns.first().displayLabel)
        assertFalse("原早睡" in entry.turns.first().displayLabel)
        assertEquals(old, repo.loadSnapshotForMigration())
        assertEquals(JournalSnapshot(), vm.journal.load())
        val cards = vm.aiInsightState.value.suggestions
        assertEquals(AiSuggestionActionType.ADVICE_ONLY, cards.last().actionType)
        for (card in cards) {
            vm.applyAiSuggestion(card).join()
            vm.applyAiSuggestion(card).join()
        }
        val changed = repo.loadSnapshotForMigration()
        val swim = changed.habits.single { it.title == "游泳" }
        assertEquals(4, swim.rewardPoints)
        assertEquals("每周 2 次", HabitCadence.fromHabit(swim).formatSummary())
        assertTrue(changed.habits.count { it.resolvedStatus() == HabitStatus.ACTIVE } <= 3)
        assertEquals(old.habits.size + 1, changed.habits.size)
        val adjusted = changed.habits.single { it.title == "原早睡" }
        val previous = old.habits.single { it.id == adjusted.id }
        assertEquals(previous.copy(sleepCutoffHour = 22, sleepCutoffMinute = 45, penaltyPoints = 6,
            updatedAt = adjusted.updatedAt), adjusted)
        assertEquals(listOf(12345L), vm.privacySandbox.observeHabitCheckInHistory(adjusted.id).first())
        assertEquals(old.copy(habits = changed.habits), changed)
        assertEquals("横渡湖泊", vm.journal.records.value.longTermGoals.single().title)
        assertEquals("- [ ] 泳镜\n- [ ] 泳帽", vm.journal.records.value.quickMemos.single().content)
        val saved = vm.privacySandbox.aiInsightHistory.first().single()
        assertEquals(setOf("add", "adjust", "goal", "memo"), saved.appliedSuggestionIds)
        vm.loadAiInsightHistory(null)
        vm.loadAiInsightHistory(saved)
        assertEquals(saved, vm.aiInsightState.value.entry)
        val follow = vm.sendAiInsightMessage("细化计划", "明天做什么？", InsightTimeRange.ALL, AiTask.ACTION_PLAN, web.id)
        val next = withTimeout(5000) { vm.aiService.webBridge.request.filterNotNull().first() }
        assertTrue("运动次数不足" in next.prompt && "明天做什么" in next.prompt)
        next.submit("先准备泳衣。")
        follow.join()
        assertEquals(2, vm.privacySandbox.aiInsightHistory.first().single().turns.size)
        vm.deleteAiInsightHistory(saved.id).join()
        assertTrue(vm.privacySandbox.aiInsightHistory.first().isEmpty())
        assertNull(vm.aiInsightState.value.entry)
        vm.resetAiInsightPrompt().join()
        assertNull(vm.privacySandbox.aiInsightPrompt.first())
    }
}
