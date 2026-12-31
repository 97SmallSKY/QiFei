package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.QiFeiDataSource
import com.example.data.dailyLedgerId
import com.example.data.ledgerDay
import com.example.domain.BackgroundPolicy
import com.example.domain.DanmakuLevel
import com.example.domain.DelayedReviewItem
import com.example.domain.DifficultyTrack
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.ReviewStatus
import com.example.domain.RuleScoreEngine
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ReleaseWorkflowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private val model = lazy { QiFeiViewModel(context, "游客", repo) }

    @Before
    fun start() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun stop() {
        if (model.isInitialized()) model.value.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun rotationKeepsPendingWorkButChangingIdentityDiscardsTheOldGuestModel() = runBlocking {
        val store = SessionStore()
        val factory = QiFeiViewModel.factory(context, "游客", ownerId = null)
        store.select("guest_local")
        val first = ViewModelProvider(store, factory)[QiFeiViewModel::class.java]
        store.select("guest_local")
        assertSame(first, ViewModelProvider(store, factory)[QiFeiViewModel::class.java])
        store.select("new-account")
        assertFalse(first.viewModelScope.isActive)
        val frame = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        first.onLocalSelfieCaptured(frame)
        // 取消后的完成回调由图片写入线程执行，等回调结束再核对图片。
        withTimeout(5000) { while (!frame.isRecycled) delay(10) }
        assertTrue(frame.isRecycled)
        store.select("guest_local")
        val reopened = ViewModelProvider(store, factory)[QiFeiViewModel::class.java]
        assertNotSame(first, reopened)
        store.select(null)
        assertFalse(reopened.viewModelScope.isActive)
    }

    @Test
    fun queuedClicksStartOneSessionAndOneAssessmentAndReleaseBothAfterTimeout() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var attempts = 0
        val writes = mutableListOf<String>()
        val offline = object : QiFeiDataSource by repo {
            override suspend fun createSession(session: SocraticSession): Result<String> {
                attempts++
                awaitCancellation()
            }
            override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> {
                writes.add(fields.getValue("state") as String)
                awaitCancellation()
            }
        }
        val vm = QiFeiViewModel(context, null, offline)
        try {
            repeat(2) {
                vm.startSocraticSession("算法", "如何证明边界？", DifficultyTrack.REGULAR)
                vm.requestNextSocraticHint(SocraticSession(id = "topic"), "把条件拆开验证后我发现边界值被计算了两次", "", null)
            }
            testScheduler.runCurrent()
            assertTrue(vm.feedback.value.aiBusy)
            assertEquals(1, attempts)
            assertEquals(listOf("ASSESSING_EFFORT"), writes)
            testScheduler.advanceTimeBy(25_000L)
            assertFalse(vm.feedback.value.aiBusy)
            assertEquals(listOf("ASSESSING_EFFORT", "LOCKED"), writes)
            vm.startSocraticSession("算法", "重试", DifficultyTrack.BASELINE)
            testScheduler.runCurrent()
            assertEquals(2, attempts)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun returningToThinkingSilentlyRepairsOnlyAbandonedAssessments() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val before = (0..2).map { level ->
            val id = repo.createSession(SocraticSession(state = "ASSESSING_EFFORT",
                promptTitle = "已有标题$level", draftText = "保留 **我的推导**", stuckPoint = "仍有疑问",
                hintL1 = if (level > 0) "原反问" else "", hintL2 = if (level == 2) "原类比" else "",
                hintL3 = "原有留白", feynmanDraft = "旧复述", failCountAtLevel = 1)).getOrThrow()
            repo.observeSessions().first().single { it.id == id }
        }
        val vm = model.value
        vm.recoverSocraticSessions(before)
        val saved = withTimeout(5000) {
            repo.observeSessions().first { list -> list.none { it.state == "ASSESSING_EFFORT" } }
        }
        before.forEachIndexed { level, original ->
            val recovered = saved.single { it.id == original.id }
            assertEquals(original.copy(state = listOf("LOCKED", "HINT_L1", "HINT_L2")[level],
                updatedAt = recovered.updatedAt), recovered)
        }
        assertNull(vm.feedback.value.bannerMessage)
        assertNull(vm.feedback.value.errorMessage)
    }

    @Test
    fun recoveryUsesOnlyPreviouslyDeliveredHintsAndKeepsTheDraft() = runBlocking {
        val vm = model.value
        for (level in 0..2) {
            val id = repo.createSession(SocraticSession(
                state = SocraticState.ASSESSING_EFFORT.name,
                draftText = "验证边界",
                hintL1 = if (level >= 1) "先验证哪个假设？" else "",
                hintL2 = if (level == 2) "先试一个最小例子。" else ""
            )).getOrThrow()
            val interrupted = repo.observeSessions().first().single { it.id == id }
            vm.resumeAssessment(interrupted)
            val recovered = withTimeout(5000) {
                repo.observeSessions().first { list -> list.single { it.id == id }.state != interrupted.state }
            }.single { it.id == id }
            val expected = listOf(SocraticState.LOCKED, SocraticState.HINT_L1, SocraticState.HINT_L2)[level]
            assertEquals(interrupted.copy(state = expected.name, updatedAt = recovered.updatedAt), recovered)
        }
    }

    @Test
    fun rejectedAttemptDoesNotCancelAnExistingAssessment() = runBlocking {
        val vm = model.value
        val id = repo.createSession(SocraticSession(state = SocraticState.ASSESSING_EFFORT.name)).getOrThrow()
        vm.requestNextSocraticHint(SocraticSession(id = id), "先按顺序归纳出每一步的假设和结论再逐一验证", "", null)
        withTimeout(5000) { vm.feedback.first { !it.aiBusy && it.errorMessage != null } }
        assertEquals(SocraticState.ASSESSING_EFFORT, repo.observeSessions().first().single().resolvedState())
    }

    @Test
    fun unavailableReviewsAndEmptyAudioNeverStartInference() = runBlocking {
        val vm = model.value
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        for (item in listOf(
            DelayedReviewItem(status = ReviewStatus.WAITING.name, unlockEpochMs = Long.MAX_VALUE),
            DelayedReviewItem(status = ReviewStatus.PASSED.name),
            DelayedReviewItem(status = ReviewStatus.FAILED.name)
        )) {
            vm.submitDelayedReviewResponse(item, "先比较两个假设")
            assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("未解锁"))
            assertFalse(vm.feedback.value.aiBusy)
            vm.clearMessages()
        }
        vm.submitFeynmanArticulation(SocraticSession(state = SocraticState.FEYNMAN_POLISH.name), "", byteArrayOf())
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("录制"))
        assertTrue(repo.observeLedger().first().isEmpty())
    }

    @Test
    fun simultaneousActivationsCompeteForTheLastSlot() = runBlocking {
        val vm = model.value
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        repeat(2) { repo.createHabit(HabitRule(title = "练习$it", status = HabitStatus.BENCH_POOL.name)).getOrThrow() }
        val candidates = repo.observeHabits().first().filter { it.resolvedStatus() == HabitStatus.BENCH_POOL }
        candidates.forEach { vm.setHabitStatus(it, HabitStatus.ACTIVE) }
        withTimeout(5000) { vm.feedback.first { it.errorMessage.orEmpty().contains("最多") } }
        assertEquals(3, repo.observeHabits().first().count { it.resolvedStatus() == HabitStatus.ACTIVE })
    }

    @Test
    fun dailyStreakCountsOnceAfterReopeningAndStillRecordsEveryScore() = runBlocking {
        val today = ledgerDay()
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val profile = requireNotNull(repo.observeProfile().first())
        repeat(5) {
            LocalGuestQiFeiRepository(context).applyRuleScoreChange(
                profile, 5, "完成", "", LedgerSourceModule.SOCRATIC, updateStreak = true
            ).getOrThrow()
        }
        val saved = repo.loadSnapshotForMigration()
        assertEquals(105, saved.profile?.ruleScore)
        assertEquals(1, saved.profile?.streakDays)
        assertEquals(profile.emberCount, saved.profile?.emberCount)
        assertEquals(5, saved.ledger.size)
        assertEquals(1, saved.ledger.count { it.id.startsWith(dailyLedgerId(today)) })
    }

    @Test
    fun missedDaysConsumeOnlyAvailableEmbersAndLocalMidnightStartsAnotherDay() {
        val beijing = TimeZone.getTimeZone("Asia/Shanghai")
        val midnight = 16L * 3_600_000L
        assertEquals(ledgerDay(midnight - 1, beijing) + 1, ledgerDay(midnight, beijing))
        val kept = RuleScoreEngine.updateStreakAndEmbers(4, 1, true, missedDays = 1)
        assertEquals(5, kept.streakDays)
        assertEquals(1, kept.emberCount)
        assertTrue(kept.emberConsumed)
        val reset = RuleScoreEngine.updateStreakAndEmbers(4, 1, true, missedDays = 2)
        assertEquals(1, reset.streakDays)
        assertEquals(0, reset.emberCount)
    }

    @Test
    fun scoreOverridesStaleBackgroundAndWarningsAtTheStorageBoundary() {
        val dark = UserProfile(ruleScore = 44).toCreateMap("user")
        assertEquals(ThemeState.DAMP_DARK.name, dark["themeState"])
        assertEquals(DanmakuLevel.MOCKERY_LEVEL_2.name, dark["danmakuLevel"])
        assertEquals(BackgroundPolicy.FRONT_CAMERA_SNAP.name, dark["backgroundPolicy"])
        val light = UserProfile(ruleScore = 60, themeState = ThemeState.DAMP_DARK.name,
            backgroundPolicy = BackgroundPolicy.FRONT_CAMERA_LIVE.name).toCreateMap("user")
        assertEquals(ThemeState.SCHOLAR_PAPER.name, light["themeState"])
        assertEquals(BackgroundPolicy.NONE.name, light["backgroundPolicy"])
    }
}

class ReleaseScriptTest {
    @Test fun awsPreviewShowsBothTargetsWithoutEditingTheVersionOrContactingTheHost() {
        val gradle = java.io.File("build.gradle.kts")
        val before = gradle.readText()
        val output = ProcessBuilder("../scripts/release_apk.sh", "--dry-run", "--version", "1.7.1",
            "--sync-aws", "--aws-host", "preview.invalid").redirectErrorStream(true).start()
        val preview = output.inputStream.bufferedReader().readText()
        assertEquals(preview, 0, output.waitFor())
        assertTrue(preview.contains("preview.invalid:/opt/qifei-log-collector/updates/"))
        assertTrue(preview.contains("https://43.163.106.82/qifei-logs/updates/QiFei-v1.7.1-debug.apk"))
        assertTrue(preview.contains("latest.json.bak"))
        assertTrue(preview.contains("github.com/97SmallSKY/QiFei/releases/download/"))
        assertEquals(before, gradle.readText())
    }
}
