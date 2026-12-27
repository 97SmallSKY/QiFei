package com.example

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiProviderStore
import com.example.ai.AiProviderType
import com.example.ai.AiTask
import com.example.ai.WebAiRequest
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.QiFeiDataSource
import com.example.domain.MultimodalClue
import com.example.domain.DifficultyTrack
import com.example.domain.MultimodalSourceType
import com.example.domain.ReviewStatus
import com.example.domain.SocraticState
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
@OptIn(ExperimentalCoroutinesApi::class)
class WebBridgeWorkflowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = AiProviderStore(context) { key }
    private val vm by lazy { QiFeiViewModel(context, "游客", repo, aiStore = store) }
    private val draft = "我试过把首尾两项组成一组，但中间只剩一项时似乎会重复计数。"
    private val stuck = "怎样处理奇数项？"

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking {
            val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }
            store.save(AiProviderStore.templates.first { it.type == AiProviderType.GEMINI_API }, "web-test-credential")
            store.save(web)
            store.activate(web.id)
            withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        }
    }

    @After
    fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun pending(task: AiTask): WebAiRequest {
        val request = withTimeout(5000) { vm.aiService.webBridge.request.filterNotNull().first() }
        assertEquals(task, request.task)
        assertEquals(store.active.value, request.profile)
        assertTrue(vm.feedback.value.aiBusy)
        return request
    }

    private suspend fun awaitFinish() {
        withTimeout(5000) { vm.feedback.first { !it.aiBusy } }
        assertNull(vm.aiService.webBridge.request.value)
    }

    @Test
    fun localEffortGateCancellationAndRejectedAttemptsKeepTheSessionLocked() = runBlocking {
        vm.startSocraticSession("数学", "如何求和？", DifficultyTrack.REGULAR)
        val locked = withTimeout(5000) { repo.observeSessions().first { it.isNotEmpty() }.single() }
        vm.requestNextSocraticHint(locked, "不会", "", null)
        assertNotNull(vm.feedback.value.errorMessage)
        assertFalse(vm.feedback.value.aiBusy)
        vm.clearMessages()
        vm.submitFeynmanArticulation(locked, draft)
        assertNull(vm.aiService.webBridge.request.value)

        vm.requestNextSocraticHint(locked, draft, stuck, null)
        val first = pending(AiTask.HINT)
        assertEquals(SocraticState.ASSESSING_EFFORT, repo.observeSessions().first().single().resolvedState())
        first.cancel()
        awaitFinish()
        val restored = repo.observeSessions().first().single()
        assertEquals(SocraticState.LOCKED, restored.resolvedState())
        assertEquals(draft, restored.draftText)
        assertEquals(0, restored.failCountAtLevel)
        assertTrue(restored.hintL1.isEmpty())

        repeat(3) {
            vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
            pending(AiTask.HINT).submit(
                """{"sincere":false,"frustrationDetected":false,"feedback":"请试算一组具体数字","hintText":"不能展示"}"""
            )
            awaitFinish()
        }
        val after = repo.loadSnapshotForMigration()
        val session = after.sessions.single()
        assertEquals(SocraticState.LOCKED, session.resolvedState())
        assertTrue(session.hintL1.isEmpty())
        assertEquals(3, session.failCountAtLevel)
        assertTrue(session.circuitBreakerTripped)
        assertNotNull(vm.feedback.value.circuitBreakerDialog)
        assertTrue(after.cards.isEmpty() && after.ledger.isEmpty())
    }

    @Test
    fun importedClueAdvancesOneLevelAtATimeAndFeynmanAwardsFiveOnlyAfterApproval() = runBlocking {
        val source = "等差数列从首项加到末项时，可以检查首尾组合。"
        vm.ingestMultimodal(MultimodalSourceType.TEXT_CLIPBOARD, source, "")
        val ingest = pending(AiTask.INGEST)
        assertTrue(source in ingest.prompt)
        ingest.submit("""
            主题：等差数列求和
            问题：首尾相加有什么规律？
            L1：哪两项可以组成一组？
            L2：想象同学们从队伍两端依次结伴。
            L3：每组的和乘以 ___，再处理落单的一项。
        """.trimIndent())
        awaitFinish()
        val clue = repo.observeClues().first().single()
        assertEquals(source, clue.rawSource)
        vm.startSocraticSession("数学", clue.questionPrompt, DifficultyTrack.REGULAR, clue.id)
        val locked = withTimeout(5000) { repo.observeSessions().first { it.isNotEmpty() }.single() }
        vm.requestNextSocraticHint(locked, draft, stuck, clue)
        val first = pending(AiTask.HINT)
        assertFalse(clue.clueL1 in first.prompt)
        assertFalse(clue.clueL2 in first.prompt || clue.clueL3 in first.prompt)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.submit(first.prompt) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.submit("答案是 42") } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { first.submit("误粘贴 web-test-credential") }
        }
        assertSame(first, vm.aiService.webBridge.request.value)
        first.submit("L1：能否换个顺序排列？\nL2：提前展示的类比\nL3：提前展示的骨架 ___")
        awaitFinish()
        val levelOne = repo.observeSessions().first().single()
        assertEquals(SocraticState.HINT_L1, levelOne.resolvedState())
        assertEquals("能否换个顺序排列？", levelOne.hintL1)
        assertTrue(levelOne.hintL2.isEmpty() && levelOne.hintL3.isEmpty())
        assertFalse("提前展示" in vm.feedback.value.bannerMessage.orEmpty())

        vm.requestNextSocraticHint(levelOne, draft, stuck, clue)
        val second = pending(AiTask.HINT)
        assertFalse(clue.clueL2 in second.prompt)
        assertFalse(clue.clueL3 in second.prompt)
        second.submit("""{"sincere":true,"frustrationDetected":false,"feedback":"继续比较","hintText":"试着让两排同学相向而立。"}""")
        awaitFinish()
        val levelTwo = repo.observeSessions().first().single()
        assertEquals(SocraticState.HINT_L2, levelTwo.resolvedState())
        assertEquals("试着让两排同学相向而立。", levelTwo.hintL2)
        assertTrue(levelTwo.hintL3.isEmpty())

        vm.requestNextSocraticHint(levelTwo, draft, stuck, clue)
        val third = pending(AiTask.HINT)
        assertFalse(clue.clueL3 in third.prompt)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { third.submit("没有留白的推理") } }
        val before = System.currentTimeMillis()
        third.submit(clue.clueL3)
        awaitFinish()
        val levelThree = repo.observeSessions().first().single()
        assertEquals(SocraticState.HINT_L3, levelThree.resolvedState())
        assertEquals(clue.clueL3, levelThree.hintL3)
        assertTrue(levelThree.unripeFruit)
        assertTrue(levelThree.nextReforgeEpochMs - 3 * 86_400_000L in before..System.currentTimeMillis())

        vm.enterFeynmanPolish(levelThree, draft, stuck)
        val polishing = withTimeout(5000) {
            repo.observeSessions().first { it.single().resolvedState() == SocraticState.FEYNMAN_POLISH }.single()
        }
        vm.submitFeynmanArticulation(polishing, draft)
        pending(AiTask.FEYNMAN).submit("追问：中间那项要计算几次？")
        awaitFinish()
        val waiting = repo.loadSnapshotForMigration()
        assertTrue(waiting.cards.isEmpty() && waiting.ledger.isEmpty())
        assertEquals("中间那项要计算几次？", waiting.sessions.single().feynmanProbe)
        val explanation = "把数列倒排后相加，每个位置都得到相同的和，再除以二。"
        vm.submitFeynmanArticulation(waiting.sessions.single(), explanation)
        pending(AiTask.FEYNMAN).submit("顿悟：倒排再相加\n润色：$explanation\n明日问题：非等差数列呢？")
        awaitFinish()

        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        val profile = requireNotNull(saved.profile)
        assertEquals(SocraticState.COMPLETED, saved.sessions.single().resolvedState())
        assertEquals(explanation, saved.cards.single().finalArticulation)
        assertEquals(levelThree.nextReforgeEpochMs, saved.cards.single().nextReforgeEpochMs)
        assertTrue(saved.cards.single().unripeFruit)
        assertEquals(5, saved.ledger.single().delta)
        assertEquals(85, profile.ruleScore)
        assertEquals(1, profile.totalEpiphanies)
    }

    @Test
    fun humanCanTakeMoreThanNinetyFiveSecondsButOfflineStorageCannotHoldTheSheetOpen() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var saving = false
        val offline = object : QiFeiDataSource by repo {
            override suspend fun createClue(clue: MultimodalClue): Result<String> {
                saving = true
                awaitCancellation()
            }
        }
        val model = QiFeiViewModel(context, null, offline, aiStore = store)
        try {
            model.ingestMultimodal(MultimodalSourceType.TEXT_CLIPBOARD, "对照实验", "")
            testScheduler.advanceTimeBy(120_000L)
            val request = requireNotNull(model.aiService.webBridge.request.value)
            request.submit("""
                主题：对照实验
                问题：如何判断温度的影响？
                L1：改变了什么？
                L2：比较室温和冰箱中的冰块
                L3：只改变 ___
            """.trimIndent())
            testScheduler.runCurrent()
            assertTrue(saving)
            assertNull(model.aiService.webBridge.request.value)
            testScheduler.advanceTimeBy(15_001L)
            assertFalse(model.feedback.value.aiBusy)
            assertTrue("超时" in model.feedback.value.errorMessage.orEmpty())
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun delayedReviewSettlesOnlyAfterAnExplicitVerdict() = runBlocking {
        vm.createDelayedReviewCheckIn("数列", "倒排后为什么还要除以二？", "同一数列相加两次")
        val review = withTimeout(5000) { repo.observeReviews().first { it.isNotEmpty() }.single() }
        val response = "每一项都出现了两次"
        vm.submitDelayedReviewResponse(review, response)
        val grading = pending(AiTask.REVIEW)
        assertTrue(response in grading.prompt)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { grading.submit("写得还行") } }
        assertSame(grading, vm.aiService.webBridge.request.value)
        val provisional = repo.loadSnapshotForMigration()
        assertEquals(ReviewStatus.READY, provisional.reviews.single().resolvedStatus())
        assertTrue(provisional.ledger.single().provisional)
        grading.submit("""{"passed":true,"feedback":"说清楚了重复计数"}""")
        awaitFinish()
        val result = repo.loadSnapshotForMigration()
        assertEquals(ReviewStatus.PASSED, result.reviews.single().resolvedStatus())
        assertEquals(response, result.reviews.single().userResponse)
        assertEquals("说清楚了重复计数", result.reviews.single().aiFeedback)
        assertEquals(86, result.profile!!.ruleScore)
        assertEquals(2, result.ledger.size)
    }
}
