package com.example

import android.app.AppOpsManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppUsageSummary
import com.example.data.DailySleepInsight
import com.example.data.EarlySleepAuditReport
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.domain.CalibrationAction
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.ExerciseType
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.RuleScoreEngine
import com.example.domain.ScoreLedgerEntry
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.ui.screens.ContractsAndPetScreen
import com.example.ui.screens.physicalDebtStatus
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Calendar
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class Wave3ContractsAndPetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = LocalGuestQiFeiRepository(context)
    private val viewModel = lazy { QiFeiViewModel(context, "游客", repository) }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        if (viewModel.isInitialized()) viewModel.value.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun emptyLedgerShowsCurrentScoreAndMarginUsesPersonalThreshold() {
        assertEquals(listOf(72), RuleScoreEngine.buildScoreTimeline(emptyList(), 72))
        assertEquals(12, RuleScoreEngine.safetyMargin(72))
        assertEquals(0, RuleScoreEngine.safetyMargin(72, 72))
        assertEquals(-8, RuleScoreEngine.safetyMargin(72, 80))
    }

    @Test
    fun timelineKeepsLatestSettlementsInOrderIncludingRepeatedScores() {
        val ledger = listOf(88, 81, 81, 90, 76).map { ScoreLedgerEntry(scoreAfter = it) }
        assertEquals(listOf(76, 90, 81, 81, 88), RuleScoreEngine.buildScoreTimeline(ledger, 88))
        assertEquals(listOf(81, 81, 88), RuleScoreEngine.buildScoreTimeline(ledger, 88, maxPoints = 3))
        assertEquals(listOf(88), RuleScoreEngine.buildScoreTimeline(ledger, 88, maxPoints = 1))
        assertEquals(listOf(81, 88, 93), RuleScoreEngine.buildScoreTimeline(ledger, 93, maxPoints = 3))
        val longer = (26 downTo 1).map { ScoreLedgerEntry(scoreAfter = it) }
        assertEquals((13..26).toList(), RuleScoreEngine.buildScoreTimeline(longer, 26))
    }

    private suspend fun addManualHabit(): HabitRule {
        val id = repository.createHabit(HabitRule(title = "吃药", moduleType = "DEEP_THINKING", domain = "日常自律", unit = "次/天")).getOrThrow()
        return repository.observeHabits().first().single { it.id == id }
    }

    private suspend fun readyViewModel(): QiFeiViewModel {
        val vm = viewModel.value
        withTimeout(5_000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        return vm
    }

    private suspend fun QiFeiViewModel.awaitBanner(): String = withTimeout(5_000) {
        val message = feedback.first { it.bannerMessage != null || it.errorMessage != null }
        clearMessages()
        requireNotNull(message.bannerMessage) { message.errorMessage.orEmpty() }
    }

    @Test
    fun doubleTapCreditsOnceClearsLocalSnapAndSuggestsRatchetOnDayFourteen() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.applyRuleScoreChange(
            requireNotNull(repository.observeProfile().first()), -25, "准备低分档案", "",
            LedgerSourceModule.MANUAL_PLEDGE
        ).getOrThrow()
        val habitId = repository.createHabit(
            HabitRule(
                title = "每日背词", moduleType = HabitModuleType.DEEP_THINKING.name,
                targetValue = 20, unit = "词", rewardPoints = 7, recentSuccesses = 11, recentFailures = 2
            )
        ).getOrThrow()
        val habit = repository.observeHabits().first().single { it.id == habitId }
        assertEquals(CalibrationAction.NONE, GoalCalibrationEngine.evaluateHabit(habit).action)
        val vm = readyViewModel()
        vm.privacySandbox.saveSnapBitmap(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        assertTrue(vm.privacySandbox.hasSnap())
        vm.recordHabitSuccess(habit)
        vm.recordHabitSuccess(habit)
        val feedback = withTimeout(5_000) {
            vm.feedback.first { it.bannerMessage != null && it.calibrationDialog != null }
        }
        val (updated, diagnosis) = requireNotNull(feedback.calibrationDialog)
        assertEquals(12, updated.recentSuccesses)
        assertEquals(CalibrationAction.SUGGEST_RATCHET_UP, diagnosis.action)
        assertEquals(24, diagnosis.cutScaleTarget)
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        val profile = requireNotNull(saved.profile)
        assertEquals(62, profile.ruleScore)
        assertEquals(ThemeState.SCHOLAR_PAPER, profile.resolvedThemeState())
        assertEquals(1, profile.streakDays)
        assertEquals(12, saved.habits.single { it.id == habitId }.recentSuccesses)
        assertEquals(2, saved.ledger.size)
        val credit = saved.ledger.first()
        assertEquals(7, credit.delta)
        assertEquals(LedgerSourceModule.SOCRATIC, credit.resolvedSourceModule())
        assertFalse(vm.privacySandbox.hasSnap())
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        assertEquals(today, LocalPrivacySandbox(context).getHabitSuccessDate(habitId))
        vm.clearMessages()
        vm.applyCalibrationCutScale(updated, 24)
        assertTrue(vm.awaitBanner().contains("棘轮爬坡"))
        val raised = repository.observeHabits().first().single { it.id == habitId }
        assertEquals(24, raised.targetValue)
        assertEquals(0, raised.recentSuccesses + raised.recentFailures)
        assertEquals(1, raised.calibrationStep)
    }

    @Test
    fun yesterdayDoesNotBlockTodayAndEachActiveHabitHasItsOwnDate() = runBlocking {
        val vm = readyViewModel()
        val thinking = addManualHabit()
        val habits = repository.observeHabits().first()
        val sleep = habits.single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        vm.privacySandbox.markHabitSuccessToday(thinking.id, "2000-01-01")
        vm.recordHabitSuccess(thinking)
        vm.awaitBanner()
        enableFreshSleepAudit(vm)
        vm.runEarlySleepBacktrack(sleep)
        vm.awaitBanner()
        val saved = repository.loadSnapshotForMigration()
        assertEquals(listOf(LedgerSourceModule.EARLY_SLEEP, LedgerSourceModule.SOCRATIC),
            saved.ledger.map { it.resolvedSourceModule() })
        assertEquals(90, saved.profile?.ruleScore)
        assertEquals(2, saved.habits.count { it.recentSuccesses == 1 })
    }

    private suspend fun enableFreshSleepAudit(vm: QiFeiViewModel) {
        vm.privacySandbox.setLastSleepAuditDate("2000-01-01")
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED
        )
    }

    @Test
    fun earlySleepCheckInAndAuditCannotBothRewardTheSameDay() = runBlocking {
        val vm = readyViewModel()
        val sleep = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        enableFreshSleepAudit(vm)
        vm.recordHabitSuccess(sleep)
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("不能手动打卡"))
        vm.clearMessages()
        vm.runEarlySleepBacktrack(sleep)
        vm.awaitBanner()
        vm.runEarlySleepBacktrack(sleep)
        assertTrue(vm.awaitBanner().contains("仅刷新报告"))
        val saved = repository.loadSnapshotForMigration()
        assertEquals(1, saved.habits.single { it.id == sleep.id }.recentSuccesses)
        assertEquals(85, saved.profile?.ruleScore)
        assertEquals(1, saved.ledger.size)
    }

    @Test
    fun sleepAuditFirstAlsoPreventsAnExtraManualRewardAfterReopening() = runBlocking {
        val vm = readyViewModel()
        val sleep = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        enableFreshSleepAudit(vm)
        vm.runEarlySleepBacktrack(sleep)
        vm.awaitBanner()
        assertEquals(85, repository.observeProfile().first()?.ruleScore)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        assertEquals(today, vm.privacySandbox.getHabitSuccessDate(sleep.id))
        vm.viewModelScope.cancel()
        val reopened = LocalGuestQiFeiRepository(context)
        val next = QiFeiViewModel(context, "游客", reopened)
        try {
            withTimeout(5_000) { next.profileState.first { it is DataState.Success && it.data != null } }
            next.recordHabitSuccess(reopened.observeHabits().first().single { it.id == sleep.id })
            assertTrue(next.feedback.value.errorMessage.orEmpty().contains("不能手动打卡"))
            assertEquals(85, reopened.observeProfile().first()?.ruleScore)
            assertEquals(1, reopened.observeLedger().first().size)
        } finally {
            next.viewModelScope.cancel()
        }
    }

    @Test
    fun ratchetRequiresStrictlyMoreThanEightyFivePercent() {
        val exact = HabitRule(recentSuccesses = 17, recentFailures = 3)
        assertEquals(CalibrationAction.NONE, GoalCalibrationEngine.evaluateHabit(exact).action)
        assertEquals(CalibrationAction.SUGGEST_RATCHET_UP,
            GoalCalibrationEngine.evaluateHabit(exact.copy(recentSuccesses = 18)).action)
    }

    @Test
    fun fourthNewContractGoesToBenchEvenBeforeTheScreenObservesHabits() = runBlocking {
        val vm = readyViewModel()
        repository.createHabit(HabitRule(title = "第三项")).getOrThrow()
        vm.createHabitRule("第四项", "运动", HabitModuleType.PHYSICAL_DEBT, "深蹲", 20, "次", 5, 23, 30)
        assertTrue(vm.awaitBanner().contains("候补池"))
        val saved = repository.observeHabits().first()
        assertEquals(3, saved.count { it.resolvedStatus() == HabitStatus.ACTIVE })
        assertEquals(HabitStatus.BENCH_POOL, saved.single { it.title == "第四项" }.resolvedStatus())
        assertEquals(3, saved.single { it.title == "第四项" }.rewardPoints)
    }

    @Test
    fun editPersistsEveryEditableFieldAndDeletionLeavesOtherContractsIntact() = runBlocking {
        val vm = readyViewModel()
        val original = repository.observeHabits().first()
        val sleep = original.single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        vm.editHabitRule(sleep, " 早些休息 ", " 少看屏幕 ", 7, " 分钟 ", 9, 22, 45)
        vm.awaitBanner()
        val edited = LocalGuestQiFeiRepository(context).loadSnapshotForMigration().habits.single { it.id == sleep.id }
        assertEquals(sleep.copy(
            title = "早些休息", targetDesc = "少看屏幕", targetValue = 7, unit = "分钟",
            penaltyPoints = 9, sleepCutoffHour = 22, sleepCutoffMinute = 45, updatedAt = edited.updatedAt
        ), edited)
        vm.deleteHabitRule(edited.id)
        vm.awaitBanner()
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        assertEquals(original - sleep, saved.habits)
        assertTrue(saved.ledger.isEmpty())
    }

    @Test
    fun invalidEditsAndInactiveCheckInsCannotChangeTheContractOrScore() = runBlocking {
        val vm = readyViewModel()
        val id = repository.createHabit(HabitRule(title = "候补", status = HabitStatus.BENCH_POOL.name)).getOrThrow()
        val original = repository.loadSnapshotForMigration()
        val habit = original.habits.single { it.id == id }
        vm.editHabitRule(habit, "新名称", "测试目标", 100001, "次", 5, 23, 30)
        withTimeout(5_000) { vm.feedback.first { it.errorMessage != null } }
        vm.clearMessages()
        vm.recordHabitSuccess(habit)
        withTimeout(5_000) { vm.feedback.first { it.errorMessage != null } }
        assertEquals(original, repository.loadSnapshotForMigration())
    }

    @Test
    fun sixHourReviewWaitsWhileImmediateReviewIsReadyAndEachCreditsHalf() = runBlocking {
        val vm = readyViewModel()
        val start = System.currentTimeMillis()
        vm.createDelayedReviewCheckIn("回忆", "如何复述？", "线索", delayHours = 6)
        vm.awaitBanner()
        val end = System.currentTimeMillis()
        vm.createDelayedReviewCheckIn("自测", "现在能说清吗？", "解释", fullPoints = 8)
        vm.awaitBanner()
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        val delayed = saved.reviews.single { it.topic == "回忆" }
        assertEquals(ReviewStatus.WAITING, delayed.resolvedStatus())
        assertTrue(delayed.unlockEpochMs - 6 * 3_600_000L in start..end)
        assertEquals(3, delayed.provisionalPoints)
        val immediate = saved.reviews.single { it.topic == "自测" }
        assertEquals(ReviewStatus.READY, immediate.resolvedStatus())
        assertTrue(immediate.unlockEpochMs <= System.currentTimeMillis())
        assertEquals(listOf(4, 3), saved.ledger.map { it.delta })
        assertTrue(saved.ledger.all { it.provisional })
    }

    @Test
    fun debtShowsTheSameOverdueRateAndRoundingUsedForRepayment() {
        val due = 1_000L
        val debt = PhysicalDebt(baseAmount = 21, dueEpochMs = due)
        assertEquals(21, debt.totalRequired(due))
        assertEquals(0, debt.effectiveInterestPercent(due))
        assertEquals(1, debt.overdueDays(due + 1))
        assertEquals(10, debt.effectiveInterestPercent(due + 1))
        assertEquals(24, debt.totalRequired(due + 1))
        val late = due + 3 * 86_400_000L
        assertEquals(3, debt.overdueDays(late))
        assertEquals(30, debt.effectiveInterestPercent(late))
        assertEquals(28, debt.totalRequired(late))
        assertEquals(200, debt.copy(interestPercent = 190).effectiveInterestPercent(late))
    }

    @Test
    fun allExercisesHaveFortyEightHoursAndPlankTimeAccumulatesInSeconds() = runBlocking {
        val vm = readyViewModel()
        val start = System.currentTimeMillis()
        for (type in ExerciseType.entries) {
            vm.createPhysicalDebt(type, 30)
            vm.awaitBanner()
        }
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        assertEquals(ExerciseType.entries.toSet(), saved.debts.map { it.resolvedExerciseType() }.toSet())
        assertTrue(saved.debts.all { it.dueEpochMs - 48 * 3_600_000L in start..System.currentTimeMillis() })
        assertTrue(saved.ledger.isEmpty())
        val plank = saved.debts.single { it.resolvedExerciseType() == ExerciseType.PLANK_SECONDS }
        vm.logPhysicalDebtProgress(plank, 12)
        vm.awaitBanner()
        val partial = repository.observeDebts().first().single { it.id == plank.id }
        assertEquals(12, partial.completedAmount)
        vm.logPhysicalDebtProgress(partial, 18)
        vm.awaitBanner()
        val redeemed = repository.loadSnapshotForMigration()
        assertEquals(30, redeemed.debts.single { it.id == plank.id }.completedAmount)
        assertEquals(DebtStatus.REDEEMED, redeemed.debts.single { it.id == plank.id }.resolvedStatus())
        assertEquals(5, redeemed.ledger.single().delta)
    }

    @Test
    fun thirdEpiphanyCountsImmediatelyAndCannotLevelUpTwice() = runBlocking {
        val vm = readyViewModel()
        val profile = requireNotNull(repository.observeProfile().first())
        repository.applyRuleScoreChange(
            profile, 15, "达成升级条件", "", LedgerSourceModule.SOCRATIC, addedEpiphanies = 3
        ).getOrThrow()
        val promoted = requireNotNull(repository.observeProfile().first())
        assertEquals(2, promoted.petLevel)
        assertEquals(3, promoted.totalEpiphanies)
        vm.recordHabitSuccess(addManualHabit())
        vm.awaitBanner()
        assertEquals(2, repository.observeProfile().first()?.petLevel)
        assertEquals(1, RuleScoreEngine.updatePet(profile, 94, false, 3).petLevel)
    }

    @Composable
    private fun Contracts(
        profile: UserProfile = UserProfile(),
        habits: List<HabitRule> = emptyList(),
        ledger: List<ScoreLedgerEntry> = emptyList(),
        reviews: List<DelayedReviewItem> = emptyList(),
        debts: List<PhysicalDebt> = emptyList(),
        sleepReport: EarlySleepAuditReport? = null,
        onAiInsight: () -> Unit = {},
        onSubmit: (DelayedReviewItem, String, Boolean) -> Unit = { _, _, _ -> }
    ) {
        val vm = viewModel.value
        val feedback by vm.feedback.collectAsState()
        QiFeiTheme(profile.resolvedThemeState()) {
            ContractsAndPetScreen(
                profile = profile, habits = habits, ledger = ledger, reviews = reviews, debts = debts,
                onAiInsight = onAiInsight,
                lastSleepAudit = sleepReport, lastReceiptAudit = null,
                goalClock = sleepReport?.windowEndMs ?: System.currentTimeMillis(),
                calibrationDialog = feedback.calibrationDialog, aiBusy = false,
                onRunEarlySleepAudit = vm::runEarlySleepBacktrack,
                onRecordHabitSuccess = vm::recordHabitSuccess,
                onRecordHonestSlip = vm::recordHonestSlip,
                onCreateHabit = vm::createHabitRule, onEditHabit = vm::editHabitRule,
                onDeleteHabit = vm::deleteHabitRule, onSetHabitStatus = vm::setHabitStatus,
                onCheckHabitCalibration = vm::checkHabitCalibration,
                onAuditSpendingUri = vm::auditSpendingReceiptUri,
                onCreateDebt = vm::createPhysicalDebt, onLogDebtProgress = vm::logPhysicalDebtProgress,
                onCreateDelayedReview = { topic, question, concept, hours ->
                    vm.createDelayedReviewCheckIn(topic, question, concept, delayHours = hours)
                },
                onSubmitReviewAnswer = onSubmit, onApplyCutScale = vm::applyCalibrationCutScale,
                onApplyShiftBaseline = vm::applyCalibrationShiftBaseline, onDismissCalibration = vm::dismissCalibrationDialog
            )
        }
    }

    @Test
    fun sleepAuditShowsTheEstimatedTimeBeforeTheLateAndPreSleepApps() = runComposeUiTest {
        val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 6, 30) }.timeInMillis
        var sleep by mutableStateOf(DailySleepInsight("2026-12-28", "23:30", "00:45", 75, true, 1200,
            listOf(AppUsageSummary("video", "抖音", 20, 0)), "22:00–23:30",
            listOf(AppUsageSummary("chat", "微信", 35, 0)), "旧版摘要", morning))
        setContent {
            Contracts(sleepReport = EarlySleepAuditReport(true, "23:30 – 06:30", sleep.lateActiveSeconds,
                0, null, sleep.violated, sleep.briefSummary, morning, insight = sleep))
        }
        onNodeWithTag("contracts_list").performScrollToKey("tools")
        onNodeWithTag("tool_SLEEP").performClick()
        val positions = listOf("预计入睡 00:45（晚睡 1 小时 15 分钟）", "熄灯后 · 抖音（20分钟）",
            "睡前 1.5 小时 · 22:00–23:30\n微信（35分钟）").map {
            onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot().top
        }
        assertTrue(positions.zipWithNext().all { (first, second) -> first < second })
        sleep = sleep.copy(violated = false, lastActiveTimeLabel = "22:50", delayMinutes = 0,
            lateActiveSeconds = 0, lateApps = emptyList())
        onNodeWithText("预计入睡 22:50（按时达标）").assertExists()
    }

    @Test
    fun waterlinePetAndActiveContractRenderAndOnlyCheckInAwardsPoints() = runBlocking {
        val vm = readyViewModel()
        val habit = addManualHabit()
        val profile = UserProfile(ruleScore = 87, punishmentThreshold = 70, totalEpiphanies = 2)
        val points = listOf(87, 62, 80).map { ScoreLedgerEntry(id = "score-$it", scoreAfter = it) }
        runComposeUiTest {
            setContent { Contracts(profile = profile, habits = listOf(habit), ledger = points) }
            onNodeWithTag("moling_pet_card").assertExists()
            onNodeWithText("墨灵 · 陪你学习").assertExists()
            onNodeWithText("升级进度 2 / 3").assertExists()
            onNodeWithText("安抚").performClick()
            onNodeWithText("灯芯亮了一点", substring = true).assertExists()
            onNodeWithText("安抚").performClick()
            onNodeWithText("先歇一小会儿", substring = true).assertExists()
            val list = onNodeWithTag("contracts_list")
            list.performScrollToKey("waterline")
            onNodeWithText("自律分 87").assertExists()
            onNodeWithTag("rule_score_waterline_chart").assertExists()
            onNodeWithText("高于安全线 +17 分").assertExists()
            onNodeWithText("虚线 · 安全线 70 分").assertExists()
            list.performScrollToKey("habit_${habit.id}")
            onNodeWithTag("habit_menu_${habit.id}").performClick()
            onNodeWithText("今天没做到 (-5)").assertIsEnabled()
            onNodeWithText("编辑").performClick()
            onNodeWithText("取消").performClick()
            onNodeWithText("完成打卡 (+5)").performClick()
        }
        vm.awaitBanner()
        val saved = repository.loadSnapshotForMigration()
        assertEquals(5, saved.ledger.single().delta)
        assertEquals(85, saved.profile?.ruleScore)
    }

    @Test
    fun thresholdAndRunawayLetterFollowTheProfileIncludingOneOfTwoRecoverySteps() = runComposeUiTest {
        var profile by mutableStateOf(UserProfile(
            ruleScore = 56, punishmentThreshold = 65, themeState = ThemeState.DAMP_DARK.name, petHealth = 56
        ))
        setContent { Contracts(profile = profile) }
        onNodeWithText("墨灵 · 状态低迷").assertExists()
        onNodeWithText("恢复还差 +9 分").assertExists()
        profile = profile.copy(petRunaway = true, petRecoveryStreak = 1, petNote = "给我留一盏灯")
        onNodeWithText("墨灵 · 离家出走").assertExists()
        onNodeWithText("安抚").assertDoesNotExist()
        onNodeWithText("给我留一盏灯").assertExists()
        onNodeWithText("寻回进度 1 / 2").assertExists()
        profile = UserProfile(ruleScore = 95, petHealth = 95, punishmentThreshold = 95)
        onNodeWithText("墨灵 · 离家出走").assertDoesNotExist()
        onNodeWithText("墨灵 · 精神饱满").assertExists()
        onNodeWithText("正好达到安全线").assertExists()
    }

    @Test
    fun calibrationBadgesOpenBothDialogsAndBenchContractsHaveNoScoringButtons() = runComposeUiTest {
        val struggling = HabitRule(id = "small", title = "练习", recentFailures = 3, targetValue = 20)
        val steady = HabitRule(id = "steady", title = "听力", recentSuccesses = 13, recentFailures = 1, targetValue = 10)
        val bench = HabitRule(id = "later", title = "候补练习", status = HabitStatus.BENCH_POOL.name)
        setContent { Contracts(habits = listOf(struggling, steady, bench)) }
        val list = onNodeWithTag("contracts_list")
        list.performScrollToKey("habit_small")
        onNodeWithTag("calibrate_habit_small").performClick()
        onNodeWithText("目标减压诊断：练习").assertExists()
        onNodeWithText("降低目标 → 8 次").assertExists()
        onNodeWithText("暂不调整").performClick()
        list.performScrollToKey("habit_steady")
        onNodeWithText("近期完成率 93%").assertExists()
        onNodeWithTag("calibrate_habit_steady").performClick()
        onNodeWithText("提高目标建议：听力").assertExists()
        onNodeWithText("提高目标 → 12 次").assertExists()
        onNodeWithText("暂不调整").performClick()
        list.performScrollToKey("inactive")
        onNodeWithTag("inactive_habits").performClick()
        list.performScrollToKey("habit_later")
        onNodeWithText("候补练习").assertExists()
        onNodeWithTag("habit_success_button_later").assertDoesNotExist()
        onNodeWithTag("honest_slip_button_later").assertDoesNotExist()
    }

    @Test
    fun editorValidatesInputAndDeleteRequiresConfirmation() = runBlocking {
        val vm = readyViewModel()
        val habit = repository.observeHabits().first().first()
        runComposeUiTest {
            setContent { Contracts(habits = listOf(habit)) }
            onNodeWithTag("contracts_list").performScrollToKey("habit_${habit.id}")
            onNodeWithTag("habit_menu_${habit.id}").performClick()
            onNodeWithTag("edit_habit_${habit.id}").performClick()
            onNodeWithTag("habit_title_input").performTextReplacement("关灯休息")
            onNodeWithTag("habit_penalty_input").performTextReplacement("51")
            onNodeWithText("保存修改").assertIsNotEnabled()
            onNodeWithTag("habit_penalty_input").performTextReplacement("8")
            onNodeWithTag("habit_reward_input").performTextReplacement("4")
            onNodeWithText("保存修改").performClick()
            onNodeWithTag("habit_menu_${habit.id}").performClick()
            onNodeWithTag("delete_habit_${habit.id}").performClick()
            onNodeWithText("取消").performClick()
        }
        vm.awaitBanner()
        val edited = repository.observeHabits().first().single { it.id == habit.id }
        assertEquals("关灯休息", edited.title)
        assertEquals(8, edited.penaltyPoints)
        assertEquals(4, edited.rewardPoints)
        runComposeUiTest {
            setContent { Contracts(habits = listOf(edited)) }
            onNodeWithTag("contracts_list").performScrollToKey("habit_${habit.id}")
            onNodeWithTag("habit_menu_${habit.id}").performClick()
            onNodeWithTag("delete_habit_${habit.id}").performClick()
            onNodeWithText("确认删除").performClick()
        }
        vm.awaitBanner()
        assertFalse(repository.observeHabits().first().any { it.id == habit.id })
    }

    @Test
    fun intervalChipsCreateASixHourReviewInsteadOfChangingItsScore() = runBlocking {
        val vm = readyViewModel()
        val start = System.currentTimeMillis()
        runComposeUiTest {
            setContent { Contracts() }
            onNodeWithTag("contracts_list").performScrollToKey("tools")
            onNodeWithTag("tool_REVIEW").performClick()
            onNodeWithTag("add_delayed_review_button").performClick()
            onNodeWithText("立即自测").assertIsSelected()
            onNodeWithText("2 小时后").assertExists()
            onNodeWithText("24 小时后").assertExists()
            onNodeWithText("6 小时后").performScrollTo().performClick().assertIsSelected()
            onNodeWithTag("review_topic_input").performTextReplacement("概率")
            onNodeWithTag("review_question_input").performTextReplacement("怎样理解独立事件？")
            onNodeWithText("记入 50% 暂定分").performClick()
        }
        vm.awaitBanner()
        val item = repository.observeReviews().first().single()
        assertEquals(ReviewStatus.WAITING, item.resolvedStatus())
        assertTrue(item.unlockEpochMs - 6 * 3_600_000L in start..System.currentTimeMillis())
        assertEquals(3, item.provisionalPoints)
    }

    @Test
    fun earlyAndDueQuizzesForwardTheRealThirtySecondTimeoutFlag() = runComposeUiTest {
        var item by mutableStateOf(DelayedReviewItem(
            id = "timed", topic = "光学", promptQuestion = "什么是折射？",
            status = ReviewStatus.WAITING.name, unlockEpochMs = System.currentTimeMillis() + 7_080_000L
        ))
        val submissions = mutableListOf<Boolean>()
        setContent { Contracts(reviews = listOf(item), onSubmit = { _, _, timedOut -> submissions.add(timedOut) }) }
        onNodeWithTag("contracts_list").performScrollToKey("tools")
        onNodeWithTag("tool_REVIEW").performClick()
        onNodeWithText("记忆巩固中 · 距解锁 1 小时 58 分").assertExists()
        onNodeWithText("提前自测").performClick()
        onNodeWithTag("review_answer_input").performTextReplacement("我先回忆一下传播路径")
        onNodeWithText("提交核验转正").performClick()
        assertEquals(listOf(false), submissions)
        item = item.copy(unlockEpochMs = System.currentTimeMillis() + 1_000L)
        onNodeWithText("提前自测").assertExists()
        // 先等实际解锁时间到达，再让 Compose 执行下一次倒计时刷新。
        waitUntil(timeoutMillis = 5_000) { System.currentTimeMillis() >= item.unlockEpochMs }
        mainClock.advanceTimeBy(1100)
        assertTrue(System.currentTimeMillis() >= item.unlockEpochMs)
        onNodeWithTag("start_review_timed").assertTextContains("30 秒抽查").performClick()
        onNodeWithText("30 秒微抽查 · 剩余", substring = true).assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
        mainClock.advanceTimeBy(1100)
        onNodeWithText("30 秒微抽查 · 已超时").assertExists()
        onNodeWithTag("review_answer_input").performTextReplacement("光进入另一种介质时传播方向改变")
        onNodeWithText("提交核验转正").performClick()
        assertEquals(listOf(false, true), submissions)
    }

    @Test
    fun exerciseToolsOfferAnInsightEntry() = runComposeUiTest {
        var opened = false
        setContent { Contracts(onAiInsight = { opened = true }) }
        onNodeWithTag("contracts_list").performScrollToKey("tools")
        onNodeWithText("AI 复盘").performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test
    fun compactExerciseDeadlineUsesOriginDateAndOmitsYearForRecentRecords() {
        fun at(year: Int, month: Int, day: Int, hour: Int = 0) =
            Calendar.getInstance().apply { clear(); set(year, month - 1, day, hour, 0) }.timeInMillis
        val now = at(2027, 1, 1, 6)
        assertEquals("12/30 已逾期1天", physicalDebtStatus(PhysicalDebt(dueEpochMs = at(2027, 1, 1)), now))
        val grace = PhysicalDebt(dueEpochMs = at(2027, 1, 2, 12))
        assertEquals("12/31 30小时免息", physicalDebtStatus(grace, now))
        val created = com.google.firebase.Timestamp(Date(at(2027, 1, 1)))
        val short = grace.copy(createdAt = created, dueEpochMs = now + 44 * 60_000 + 1)
        assertEquals("1/1 45分钟免息", physicalDebtStatus(short, now))
        assertEquals("1/1 未设期限", physicalDebtStatus(short.copy(dueEpochMs = 0), at(2027, 12, 31)))
        assertEquals("2027/1/1 未设期限", physicalDebtStatus(short.copy(dueEpochMs = 0), at(2028, 1, 2)))
        assertEquals("未设期限", physicalDebtStatus(PhysicalDebt(), now))
    }

    @Test
    fun plankStopwatchExcludesPausedTimeAndSavesOnlyMeasuredSeconds() = runBlocking {
        val vm = readyViewModel()
        vm.createPhysicalDebt(ExerciseType.PLANK_SECONDS, 60)
        vm.awaitBanner()
        val plank = repository.observeDebts().first().single()
        runComposeUiTest {
            setContent { Contracts(debts = listOf(plank)) }
            onNodeWithTag("contracts_list").performScrollToKey("tools")
            onNodeWithTag("tool_EXERCISE").performClick()
            onNodeWithTag("tool_list").performScrollToKey("debt_${plank.id}")
            onNodeWithText("48小时免息", substring = true).assertExists()
            onNodeWithText("开始计时").performClick()
            onNodeWithText("暂停计时").assertExists()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(7))
            mainClock.advanceTimeBy(1100)
            onNodeWithTag("plank_time_${plank.id}").assertTextContains("本轮计时 7 秒", substring = true)
            onNodeWithText("暂停计时").performClick()
            onNodeWithTag("plank_time_${plank.id}").assertTextContains("本轮计时 7 秒", substring = true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(40))
            onNodeWithText("继续计时").performClick()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
            onNodeWithText("暂停计时").performClick()
            onNodeWithText("记入 12 秒").performClick()
        }
        vm.awaitBanner()
        val saved = repository.loadSnapshotForMigration()
        assertEquals(12, saved.debts.single().completedAmount)
        assertTrue(saved.ledger.isEmpty())
    }

    @Test
    fun overdueAmountsAndManualExerciseChoicesUseTheCorrectUnits() = runBlocking {
        val vm = readyViewModel()
        val overdue = PhysicalDebt(
            id = "late", exerciseType = ExerciseType.PUSHUPS.name, baseAmount = 21,
            completedAmount = 5, dueEpochMs = System.currentTimeMillis() - 3 * 86_400_000L
        )
        runComposeUiTest {
            setContent { Contracts(debts = listOf(overdue)) }
            val list = onNodeWithTag("contracts_list")
            list.performScrollToKey("tools")
            onNodeWithTag("tool_EXERCISE").performClick()
            onNodeWithTag("tool_list").performScrollToKey("debt_late")
            onNodeWithText("已逾期3天", substring = true).assertExists()
            onNodeWithText("原债 21 次 · 有效复利 +30% · 追加 7 次").assertExists()
            onNodeWithText("5 / 28 次").assertExists()
            onNodeWithTag("tool_list").performScrollToKey("debt_pool")
            onNodeWithText("新增运动补打卡").performClick()
            onNodeWithText("深蹲").assertIsSelected()
            onNodeWithText("平板支撑").performScrollTo().performClick().assertIsSelected()
            onNodeWithTag("debt_amount_input").performTextReplacement("45")
            onNodeWithText("确认添加").performClick()
        }
        vm.awaitBanner()
        val created = repository.observeDebts().first().single()
        assertEquals(ExerciseType.PLANK_SECONDS, created.resolvedExerciseType())
        assertEquals(45, created.baseAmount)
    }
}
