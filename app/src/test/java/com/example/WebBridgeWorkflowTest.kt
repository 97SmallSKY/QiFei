package com.example

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiProviderStore
import com.example.ai.AiProviderType
import com.example.ai.AiTask
import com.example.ai.WebAiRequest
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.QiFeiDataSource
import com.example.data.ScoreAction
import com.example.data.SessionCompletion
import com.example.domain.LedgerSourceModule
import com.example.domain.MultimodalClue
import com.example.domain.DifficultyTrack
import com.example.domain.MultimodalSourceType
import com.example.domain.ReviewStatus
import com.example.domain.SocraticState
import com.example.domain.SocraticSession
import com.example.domain.UserProfile
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import java.io.IOException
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

    private suspend fun pending(task: AiTask, model: QiFeiViewModel = vm): WebAiRequest {
        val request = withTimeout(5000) { model.aiService.webBridge.request.filterNotNull().first() }
        assertEquals(task, request.task)
        assertEquals(store.active.value, request.profile)
        assertTrue(model.feedback.value.aiBusy)
        return request
    }

    private suspend fun awaitFinish(model: QiFeiViewModel = vm) {
        withTimeout(5000) { model.feedback.first { !it.aiBusy } }
        assertNull(model.aiService.webBridge.request.value)
    }

    @Test
    fun killedHintRestoresOnlyTheRequestedLevelAndNeverResendsOrOverwritesDrafts() = runBlocking {
        val id = repo.createSession(SocraticSession(promptTitle = "如何求和？", hintL1 = "考虑首尾",
            state = "HINT_L1", draftText = draft, stuckPoint = stuck)).getOrThrow()
        vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
        val request = pending(AiTask.HINT)
        val local = LocalPrivacySandbox(context)
        val saved = requireNotNull(local.pendingWebReply())
        assertEquals(id, saved.sessionId)
        assertEquals(SocraticState.HINT_L2, saved.targetHintLevel)
        assertEquals(request.prompt, saved.prompt)
        assertEquals(request.profile.id, saved.profileId)
        assertFalse(saved.prompt.contains("web-test-credential"))
        assertNull(LocalPrivacySandbox(context, "different").pendingWebReply())
        vm.recoverSocraticSessions(repo.observeSessions().first())
        assertSame(request, vm.aiService.webBridge.request.value)
        vm.viewModelScope.cancel()
        repo.updateSession(id, mapOf("draftText" to "切网页之后补写的推导")).getOrThrow()
        val interrupted = repo.observeSessions().first().single()
        assertEquals("ASSESSING_EFFORT", interrupted.state)
        val reopened = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            reopened.recoverSocraticSessions(emptyList())
            assertEquals(saved, local.pendingWebReply())
            assertNull(reopened.pendingWebSessionId.value)
            reopened.recoverSocraticSessions(listOf(interrupted))
            assertEquals(id, reopened.pendingWebSessionId.value)
            assertNull(reopened.aiService.webBridge.request.value)
            reopened.resumeWebReply(interrupted)
            val resumed = withTimeout(5000) { reopened.aiService.webBridge.request.filterNotNull().first() }
            assertEquals(request.prompt, resumed.prompt)
            assertTrue(resumed.restored)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { resumed.submit("提示：web-test-credential") }
            }
            assertNotNull(local.pendingWebReply())
            resumed.submit("L1：不应覆盖\nL2：像折纸那样对折\nL3：不应提前展示")
            withTimeout(5000) { reopened.feedback.first { !it.aiBusy } }
            val after = repo.observeSessions().first().single()
            assertEquals(interrupted.copy(state = "HINT_L2", hintL2 = "像折纸那样对折", updatedAt = after.updatedAt), after)
            assertNull(local.pendingWebReply())
        } finally {
            reopened.viewModelScope.cancel()
        }
    }

    @Test
    fun anotherDeviceCanRecoverTheAssessmentWithoutLosingThePendingSecondHint() = runBlocking {
        val id = repo.createSession(SocraticSession(promptTitle = "如何求和？", state = "HINT_L1",
            hintL1 = "先看首尾", draftText = draft, stuckPoint = stuck)).getOrThrow()
        vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
        val original = pending(AiTask.HINT)
        val saved = requireNotNull(vm.privacySandbox.pendingWebReply())
        assertEquals(SocraticState.HINT_L2, saved.targetHintLevel)
        vm.viewModelScope.cancel()

        val second = QiFeiViewModel(context, null, repo, aiStore = store,
            privacySandbox = LocalPrivacySandbox(context, "second_device"))
        val previous = try {
            assertNull(second.privacySandbox.pendingWebReply())
            val interrupted = repo.observeSessions().first().single()
            assertEquals("ASSESSING_EFFORT", interrupted.state)
            second.recoverSocraticSessions(listOf(interrupted))
            withTimeout(5000) { repo.observeSessions().first { it.single().state == "HINT_L1" }.single() }
        } finally {
            second.viewModelScope.cancel()
        }
        val first = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            first.recoverSocraticSessions(listOf(previous))
            assertEquals(id, first.pendingWebSessionId.value)
            assertEquals(saved, first.privacySandbox.pendingWebReply())
            assertEquals(previous, repo.observeSessions().first().single())
            repo.updateSession(id, mapOf("draftText" to "另一台设备补写的草稿", "stuckPoint" to "新卡点")).getOrThrow()
            val latest = repo.observeSessions().first().single()
            first.resumeWebReply(previous)
            val restored = pending(AiTask.HINT, first)
            assertTrue(restored.restored)
            assertEquals(original.prompt, restored.prompt)
            val assessing = repo.observeSessions().first().single()
            assertEquals(latest.copy(state = "ASSESSING_EFFORT", updatedAt = assessing.updatedAt), assessing)
            restored.submit("L1：旧提示不能覆盖\nL2：想象把纸对折\nL3：不能提前展示")
            awaitFinish(first)
            val result = repo.observeSessions().first().single()
            assertEquals(latest.copy(state = "HINT_L2", hintL2 = "想象把纸对折", updatedAt = result.updatedAt), result)
            assertNull(first.privacySandbox.pendingWebReply())
            assertNull(first.pendingWebSessionId.value)
        } finally {
            first.viewModelScope.cancel()
        }
    }

    @Test
    fun expiredWebHintUnblocksTheSessionAndExplicitCancelRemovesTheContext() = runBlocking {
        repo.createSession(SocraticSession(promptTitle = "如何求和？")).getOrThrow()
        vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
        pending(AiTask.HINT).cancel()
        awaitFinish()
        assertNull(vm.privacySandbox.pendingWebReply())
        vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
        pending(AiTask.HINT)
        val saved = requireNotNull(vm.privacySandbox.pendingWebReply())
        vm.viewModelScope.cancel()
        val reopened = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            reopened.recoverSocraticSessions(repo.observeSessions().first(), saved.savedAtMs + 86_400_000)
            val recovered = withTimeout(5000) { repo.observeSessions().first { it.single().state == "LOCKED" }.single() }
            assertEquals(draft, recovered.draftText)
            assertNull(reopened.privacySandbox.pendingWebReply())
            assertNull(reopened.pendingWebSessionId.value)
        } finally {
            reopened.viewModelScope.cancel()
        }
    }

    @Test
    fun savedReplyCanStillBePastedWhenTheOriginalBrowserProfileIsGone() = runBlocking {
        val id = repo.createSession(SocraticSession(promptTitle = "求和")).getOrThrow()
        vm.requestNextSocraticHint(repo.observeSessions().first().single(), draft, stuck, null)
        val original = pending(AiTask.HINT)
        vm.viewModelScope.cancel()
        store.delete(original.profile.id)
        val reopened = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            val interrupted = repo.observeSessions().first().single()
            reopened.recoverSocraticSessions(listOf(interrupted))
            reopened.resumeWebReply(interrupted)
            val restored = withTimeout(5000) { reopened.aiService.webBridge.request.filterNotNull().first() }
            assertTrue(restored.restored)
            assertEquals(original.prompt, restored.prompt)
            restored.submit("L1：首尾配对后每组和是多少？")
            withTimeout(5000) { reopened.feedback.first { !it.aiBusy } }
            val saved = repo.observeSessions().first().single { it.id == id }
            assertEquals("HINT_L1", saved.state)
            assertEquals(draft, saved.draftText)
            assertNull(reopened.privacySandbox.pendingWebReply())
        } finally {
            reopened.viewModelScope.cancel()
        }
    }

    @Test
    fun restoredRetellingSurvivesFailedCardSaveAndCanBePastedAgainAfterRestart() = runBlocking {
        val id = repo.createSession(SocraticSession(promptTitle = "题目", state = "FEYNMAN_POLISH",
            draftText = "原草稿", stuckPoint = stuck, hintL1 = "首尾配对")).getOrThrow()
        vm.privacySandbox.saveSessionFocusSeconds(id, 380)
        vm.submitFeynmanArticulation(repo.observeSessions().first().single(), draft)
        pending(AiTask.FEYNMAN)
        val saved = requireNotNull(vm.privacySandbox.pendingWebReply())
        vm.viewModelScope.cancel()
        val before = repo.loadSnapshotForMigration()
        val session = before.sessions.single()
        val reply = "顿悟：倒排再相加\n润色：重复的中间项也被算过两遍。\n明日问题：改变步长呢？"
        val offline = object : QiFeiDataSource by repo {
            override suspend fun applyRuleScoreChange(
                currentProfile: UserProfile, delta: Int, reason: String, evidenceSummary: String,
                sourceModule: LedgerSourceModule, provisional: Boolean, addedThinkMinutes: Int,
                addedEpiphanies: Int, updateStreak: Boolean, succeededStreak: Boolean,
                spawnPhysicalDebtOnViolation: Boolean, action: ScoreAction?
            ): Result<Boolean> {
                assertTrue(action is SessionCompletion)
                return Result.failure(IOException("写入失败"))
            }
        }
        val failed = QiFeiViewModel(context, null, offline, aiStore = store)
        try {
            failed.profileState.first { it is DataState.Success && it.data != null }
            failed.recoverSocraticSessions(before.sessions)
            failed.resumeWebReply(session)
            pending(AiTask.FEYNMAN, failed).submit(reply)
            awaitFinish(failed)
            assertTrue(failed.feedback.value.errorMessage.orEmpty().contains("结晶未能保存"))
            assertEquals(before, repo.loadSnapshotForMigration())
            assertEquals(380, failed.privacySandbox.getSessionFocusSeconds(id))
            assertEquals(saved, failed.privacySandbox.pendingWebReply())
            assertEquals(id, failed.pendingWebSessionId.value)
        } finally {
            failed.viewModelScope.cancel()
        }
        val retry = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            retry.profileState.first { it is DataState.Success && it.data != null }
            retry.recoverSocraticSessions(repo.observeSessions().first())
            assertEquals(id, retry.pendingWebSessionId.value)
            retry.resumeWebReply(session)
            pending(AiTask.FEYNMAN, retry).submit(reply)
            awaitFinish(retry)
            val result = repo.loadSnapshotForMigration()
            assertEquals("COMPLETED", result.sessions.single().state)
            assertEquals("重复的中间项也被算过两遍。", result.cards.single().finalArticulation)
            assertEquals(5, result.ledger.single().delta)
            assertNull(retry.privacySandbox.pendingWebReply())
            assertNull(retry.pendingWebSessionId.value)
        } finally {
            retry.viewModelScope.cancel()
        }
    }

    @Test
    fun killedRetellingUsesSavedWritingAndTimeAndOnlyAwardsOneCard() = runBlocking {
        val id = repo.createSession(SocraticSession(promptTitle = "题目", state = "FEYNMAN_POLISH",
            draftText = "旧草稿", stuckPoint = stuck, hintL1 = "提示")).getOrThrow()
        vm.privacySandbox.saveSessionFocusSeconds(id, 380)
        vm.submitFeynmanArticulation(repo.observeSessions().first().single(), draft)
        pending(AiTask.FEYNMAN)
        assertEquals(AiTask.FEYNMAN, vm.privacySandbox.pendingWebReply()?.task)
        vm.viewModelScope.cancel()
        val reopened = QiFeiViewModel(context, null, repo, aiStore = store)
        try {
            reopened.profileState.first { it is DataState.Success && it.data != null }
            val session = repo.observeSessions().first().single()
            assertEquals(draft, session.feynmanDraft)
            reopened.recoverSocraticSessions(listOf(session))
            reopened.resumeWebReply(session)
            val resumed = withTimeout(5000) { reopened.aiService.webBridge.request.filterNotNull().first() }
            resumed.submit("顿悟：倒排再相加\n润色：重复的中间项也被算过两遍。\n明日问题：改变步长呢？")
            withTimeout(5000) { reopened.feedback.first { !it.aiBusy } }
            val saved = repo.loadSnapshotForMigration()
            assertEquals(7, saved.sessions.single().durationMinutes)
            assertEquals("COMPLETED", saved.sessions.single().state)
            assertEquals("旧草稿", saved.sessions.single().draftText)
            assertEquals(1, saved.cards.size)
            assertEquals(5, saved.ledger.single().delta)
            assertEquals(0, reopened.privacySandbox.getSessionFocusSeconds(id))
            assertNull(reopened.privacySandbox.pendingWebReply())
        } finally {
            reopened.viewModelScope.cancel()
        }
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
