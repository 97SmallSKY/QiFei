package com.example

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.auth.getCurrentAppSigningSha1
import com.example.auth.googleLoginError
import com.example.data.HabitCheckIn
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.domain.*
import com.example.ui.components.HabitEditorSheet
import com.example.ui.screens.ContractsAndPetScreen
import com.example.ui.screens.TodayDashboardScreen
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuthException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class HabitCadenceAndUndoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private lateinit var vm: QiFeiViewModel

    @Before
    fun start() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun stop() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun open() {
        vm = QiFeiViewModel(context, "游客", repo)
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
    }

    private suspend fun message(): String = withTimeout(5000) {
        val result = vm.feedback.first { it.bannerMessage != null || it.errorMessage != null }
        vm.clearMessages()
        requireNotNull(result.bannerMessage) { result.errorMessage.orEmpty() }
    }

    private fun date(month: Int, day: Int, hour: Int = 0): Long =
        Calendar.getInstance().apply { clear(); set(2026, month - 1, day, hour, 0) }.timeInMillis

    @Test
    fun naturalUnitsRoundTripAndLegacyQuantitiesCountOnce() {
        for ((cadence, unit) in listOf(
            HabitCadence(HabitPeriodType.DAILY, actionUnit = "分钟") to "分钟/天",
            HabitCadence(HabitPeriodType.WEEKLY, timesPerPeriod = 2, actionUnit = "题") to "题/周",
            HabitCadence(HabitPeriodType.MONTHLY, timesPerPeriod = 2) to "次/月",
            HabitCadence(HabitPeriodType.CUSTOM_DAYS, 14) to "次/14天",
            HabitCadence(HabitPeriodType.CUSTOM_DAYS, 30, 2) to "次/30天"
        )) {
            assertEquals(unit, cadence.encodeUnit())
            assertEquals(cadence, HabitCadence.fromHabit(HabitRule(unit = unit, targetValue = cadence.timesPerPeriod)))
        }
        for (unit in listOf("分钟", "次", "题", "词", "次/0天", "次/366天")) {
            assertEquals("每天 1 次", HabitCadence.fromHabit(HabitRule(unit = unit, targetValue = 20)).formatSummary())
        }
        assertEquals(20, HabitCadence(HabitPeriodType.CUSTOM_DAYS, 365, 1, "长".repeat(20)).encodeUnit().length)
    }

    @Test
    fun mondayMonthStartAndCreationDayAnchorUseHalfOpenWindows() {
        val now = date(12, 27, 12)
        val weekly = HabitCadence(HabitPeriodType.WEEKLY, timesPerPeriod = 2)
        assertEquals(date(12, 27) to date(12, 28), HabitCadence(HabitPeriodType.DAILY).currentWindowBounds(now))
        assertEquals(date(12, 21) to date(12, 28), weekly.currentWindowBounds(now))
        val progress = weekly.progressInCurrentPeriod(listOf(date(12, 20), date(12, 21), now + 1), now)
        assertEquals("本周 1/2 次", progress.label)
        assertFalse(progress.completed)
        assertEquals(1, progress.remainingDays)
        val monthly = HabitCadence(HabitPeriodType.MONTHLY)
        assertEquals(date(12, 1) to date(13, 1), monthly.currentWindowBounds(now))
        assertEquals("本月 0/1 次", monthly.progressInCurrentPeriod(listOf(date(11, 30)), now).label)
        val habit = HabitRule(unit = "次/14天", createdAt = Timestamp(Date(date(12, 8, 16))))
        val custom = HabitCadence.fromHabit(habit)
        assertEquals(date(12, 22) to date(13, 5), custom.currentWindowBounds(now))
        val result = custom.progressInCurrentPeriod(listOf(date(12, 21), now), now)
        assertEquals(9, result.remainingDays)
        assertEquals("每 14 天 1/1 次 · 已达标", result.label)
        assertTrue(result.completed)
        val longer = HabitCadence.fromHabit(habit.copy(unit = "次/30天", targetValue = 2))
        assertEquals(date(12, 8) to date(13, 7), longer.currentWindowBounds(now))
        assertTrue(longer.progressInCurrentPeriod(listOf(date(12, 9), now), now).completed)
    }

    @Test
    fun oldDateMigratesWithoutDoubleCountingAndRemovalClearsLock() = runBlocking {
        val local = LocalPrivacySandbox(context, "old")
        local.markHabitSuccessToday("read", "2026-12-26")
        val flow = local.observeHabitCheckInHistory("read")
        assertEquals(listOf(date(12, 26)), flow.first())
        local.appendHabitCheckIn("read", date(12, 27, 11))
        assertEquals(listOf(date(12, 26), date(12, 27, 11)), flow.first())
        repeat(2) { local.removeLastHabitCheckIn("read") }
        assertTrue(flow.first().isEmpty())
        assertNull(local.getHabitSuccessDate("read"))
    }

    @Test
    fun weeklyLimitSurvivesReopeningAndUndoRestoresScoreStreakAndQuota() = runBlocking {
        open()
        val before = repo.loadSnapshotForMigration()
        val habit = before.habits.single { it.title == "深度思考" }
        assertEquals("每周 2 次", HabitCadence.fromHabit(habit).formatSummary())
        repeat(2) { vm.recordHabitSuccess(habit); message() }
        vm.recordHabitSuccess(habit)
        assertEquals("本周期目标已全部完成！", message())
        val history = vm.privacySandbox.observeHabitCheckInHistory(habit.id)
        assertEquals(2, history.first().size)
        vm.viewModelScope.cancel()
        open()
        vm.undoLastHabitAction(habit.id)
        message()
        assertEquals(1, history.first().size)
        assertEquals(85, repo.observeProfile().first()?.ruleScore)
        vm.undoLastHabitAction()
        message()
        val saved = repo.loadSnapshotForMigration()
        assertEquals(before.profile, saved.profile?.copy(updatedAt = before.profile?.updatedAt))
        assertEquals(listOf(-5, -5, 5, 5), saved.ledger.map { it.delta })
        assertEquals("撤销误打卡：深度思考", saved.ledger.first().reason)
        assertTrue(saved.debts.isEmpty())
        assertEquals(0, saved.habits.single { it.id == habit.id }.recentSuccesses)
        assertTrue(history.first().isEmpty())
        assertNull(vm.privacySandbox.getHabitSuccessDate(habit.id))
        vm.recordHabitSuccess(habit)
        message()
        assertEquals(1, history.first().size)
        assertEquals(1, repo.observeProfile().first()?.streakDays)
    }

    @Test
    fun slipUndoRedeemsOnlyItsOwnDebtAndDeletesEncryptedPhotoAtSixty() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), -20, "准备安全线", "",
            LedgerSourceModule.MANUAL_PLEDGE).getOrThrow()
        repo.createDebt(PhysicalDebt(reason = "另一次运动")).getOrThrow()
        open()
        val before = repo.loadSnapshotForMigration()
        val habit = before.habits.first()
        vm.recordHonestSlip(habit)
        message()
        assertEquals(55, repo.observeProfile().first()?.ruleScore)
        val debt = repo.observeDebts().first().first()
        assertEquals(DebtStatus.PENDING, debt.resolvedStatus())
        vm.privacySandbox.saveSnapBitmap(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        val file = File(context.filesDir, "qifei_private_sandbox/damp_snap.enc")
        assertTrue(file.isFile)
        vm.undoLastHabitAction()
        message()
        assertFalse(file.exists())
        val saved = repo.loadSnapshotForMigration()
        assertEquals(before.profile, saved.profile?.copy(updatedAt = before.profile?.updatedAt))
        assertEquals(ThemeState.SCHOLAR_PAPER, saved.profile?.resolvedThemeState())
        assertEquals(0, saved.habits.first().recentFailures)
        assertEquals("撤销误记未完成：${habit.title}", saved.ledger.first().reason)
        assertEquals(listOf(5, -5, -20), saved.ledger.map { it.delta })
        assertEquals(DebtStatus.REDEEMED, saved.debts.single { it.id == debt.id }.resolvedStatus())
        assertEquals(before.debts, saved.debts.filter { it.resolvedStatus() == DebtStatus.PENDING })
    }

    @Test
    fun editorUpdatesPreviewAndAddsToBench() = runComposeUiTest {
        var saved: HabitRule? = null
        setContent { QiFeiTheme { HabitEditorSheet(HabitRule(), 3, { saved = it }, {}) } }
        onNodeWithText("深度思考（每周2次）").performClick()
        onNodeWithText("每周").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每周完成 2 次 · 每次达标 +5 分，未做到 -5 分")
        onNodeWithText("每月").performScrollTo().performClick()
        onNodeWithTag("habit_count_minus").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每月完成 1 次", substring = true)
        onNodeWithText("自定义天数").performScrollTo().performClick()
        onNodeWithText("30天").performScrollTo().performClick()
        onNodeWithTag("habit_count_plus").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每 30 天完成 2 次 · 每次达标 +5 分，未做到 -5 分")
        onNodeWithTag("habit_days_input").performTextReplacement("366")
        onNodeWithTag("save_habit_button").assertIsNotEnabled()
        onNodeWithTag("habit_days_input").performTextReplacement("14")
        onNodeWithText("严格 ±10").performScrollTo().performClick()
        onNodeWithText("加入备选列表").performClick()
        assertEquals("题/14天", saved?.unit)
        assertEquals(2, saved?.targetValue)
        assertEquals(10, saved?.rewardPoints)
        assertEquals(HabitStatus.BENCH_POOL, saved?.resolvedStatus())
    }

    @Test
    fun certificateErrorInCodeOrMessageNamesFirebaseAndGuestOption() {
        for (error in listOf(FirebaseAuthException("ERROR_INVALID_CERT_HASH", "private"),
            FirebaseAuthException("ERROR_INTERNAL_ERROR", "INVALID_CERT_HASH private"))) {
            val text = googleLoginError(error)
            assertTrue(text.contains("ERROR_INVALID_CERT_HASH"))
            assertTrue(text.contains("签名指纹"))
            assertTrue(text.contains("SHA-1 补登至 Firebase 控制台"))
            assertTrue(text.contains("游客模式"))
            assertFalse(text.contains("private"))
        }
    }

    @Test
    fun reversingOneHabitKeepsAnotherHabitsStreakUntilBothAreUndone() = runBlocking {
        open()
        val initial = repo.loadSnapshotForMigration()
        val sleep = initial.habits.first()
        val thinking = initial.habits.last()
        vm.recordHonestSlip(sleep)
        message()
        vm.recordHabitSuccess(thinking)
        message()
        vm.undoLastHabitAction(sleep.id)
        message()
        val kept = repo.loadSnapshotForMigration()
        assertEquals(85, kept.profile?.ruleScore)
        assertEquals(1, kept.profile?.streakDays)
        assertEquals(initial.profile?.emberCount, kept.profile?.emberCount)
        assertEquals(1, vm.privacySandbox.observeHabitCheckInHistory(thinking.id).first().size)
        vm.undoLastHabitAction(thinking.id)
        message()
        val restored = repo.observeProfile().first()
        assertEquals(initial.profile, restored?.copy(updatedAt = initial.profile?.updatedAt))
        vm.recordHabitSuccess(sleep)
        message()
        assertEquals(1, repo.observeProfile().first()?.streakDays)
    }

    @Test
    fun scoreCeilingReversesOnlyActualPoints() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        for (delta in listOf(100, 18)) {
            repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), delta, "准备高分", "",
                LedgerSourceModule.MANUAL_PLEDGE).getOrThrow()
        }
        open()
        vm.recordHabitSuccess(repo.observeHabits().first().first())
        message()
        assertEquals(200, repo.observeProfile().first()?.ruleScore)
        vm.undoLastHabitAction()
        message()
        assertEquals(198, repo.observeProfile().first()?.ruleScore)
        assertEquals(-2, repo.observeLedger().first().first().delta)
    }

    @Test
    fun signatureComesFromCurrentSignerInsteadOfOldCertificate() {
        val signing = SigningInfo()
        shadowOf(signing).setSignatures(arrayOf(Signature("abc".toByteArray())))
        shadowOf(signing).setPastSigningCertificates(arrayOf(Signature("old".toByteArray())))
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = context.packageName
            signingInfo = signing
        })
        assertEquals("A9:99:3E:36:47:06:81:6A:BA:3E:25:71:78:50:C2:6C:9C:D0:D8:9D",
            getCurrentAppSigningSha1(context))
    }

    @Test
    fun legacyDateUsesHistoricCreditEvenAfterRewardEdit() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = repo.observeHabits().first().first()
        repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), 7, "契约守约打卡：${habit.title}", "",
            LedgerSourceModule.EARLY_SLEEP, updateStreak = true, action = HabitCheckIn(habit.id)).getOrThrow()
        LocalPrivacySandbox(context).markHabitSuccessToday(habit.id, SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
        open()
        withTimeout(5000) { vm.habitsState.first { it is DataState.Success } }
        vm.undoLastHabitAction(habit.id)
        message()
        assertEquals(-7, repo.observeLedger().first().first().delta)
        assertEquals(80, repo.observeProfile().first()?.ruleScore)
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
    }

    @Test
    fun bothPagesOfferUndoAfterTheBannerIsGone() = runComposeUiTest {
        val habit = HabitRule(id = "read", title = "阅读", targetValue = 2, unit = "次/周")
        val now = System.currentTimeMillis()
        val ids = setOf(habit.id)
        val progress = mapOf(habit.id to HabitCadence.fromHabit(habit).progressInCurrentPeriod(listOf(now - 1, now), now))
        val today = mutableStateOf(true)
        val requests = mutableListOf<String>()
        setContent {
            QiFeiTheme {
                if (today.value) {
                    TodayDashboardScreen(
                        UserProfile(), emptyList(), listOf(habit), emptyList(), emptyList(), emptyList(), ids, now, true,
                        onSync = {}, onThink = {}, onSuccess = {}, onSleep = {}, onSlip = {}, onCalibrate = {},
                        onLaunchReforge = {}, onOpenReview = {}, onExercise = {},
                        periodProgress = progress, undoableIds = ids, onUndo = { requests += it }
                    )
                } else {
                    ContractsAndPetScreen(
                        UserProfile(), listOf(habit), emptyList(), emptyList(), emptyList(), null, null, null, false,
                        onRunEarlySleepAudit = {}, onRecordHabitSuccess = {}, onRecordHonestSlip = {},
                        onCreateHabit = { _, _, _, _, _, _, _, _, _, _ -> },
                        onEditHabit = { _, _, _, _, _, _, _, _ -> }, onDeleteHabit = {}, onCheckHabitCalibration = {},
                        onSetHabitStatus = { _, _ -> }, onAuditSpendingUri = { _, _, _ -> },
                        onCreateDebt = { _, _ -> }, onLogDebtProgress = { _, _ -> },
                        onCreateDelayedReview = { _, _, _, _ -> }, onSubmitReviewAnswer = { _, _, _ -> },
                        onApplyCutScale = { _, _ -> }, onApplyShiftBaseline = { _, _, _ -> }, onDismissCalibration = {},
                        completedIds = ids, periodProgress = progress, undoableIds = ids, onUndo = { requests += it }
                    )
                }
            }
        }
        onNodeWithTag("today_list").performScrollToKey("habit_read")
        onNodeWithTag("today_check_read").assertIsNotEnabled()
        onNodeWithText("本周 2/2 次 · 已达标", substring = true).assertExists()
        onNodeWithText("撤销").performClick()
        today.value = false
        onNodeWithTag("contracts_list").performScrollToKey("habit_read")
        onNodeWithText("撤销").performClick()
        assertEquals(listOf("read", "read"), requests)
    }
}
