package com.example

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.auth.getCurrentAppSigningSha1
import com.example.auth.googleLoginError
import com.example.data.BackupRestoreMode
import com.example.data.QiFeiDataSource
import com.example.data.ScoreAction
import com.example.data.streakSelection
import com.example.data.HabitCheckIn
import com.example.data.LastHabitActionUndo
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
import java.io.InputStream
import java.io.OutputStream
import okio.buffer
import okio.sink
import okio.source
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        // Robolectric 会在不同用例之间复用游客 DataStore。每个用例从独立的打卡历史开始。
        runBlocking { LocalPrivacySandbox(context).restoreCheckIns(emptyMap(), BackupRestoreMode.REPLACE) }
    }

    @After
    fun stop() {
        if (::vm.isInitialized) runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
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
    fun automaticHabitsRejectManualCreditWithoutWritingHistoryOrScore() = runBlocking {
        open()
        val before = repo.loadSnapshotForMigration()
        for (habit in before.habits + listOf(
            HabitRule(id = "review", moduleType = "DELAYED_REVIEW"),
            HabitRule(id = "budget", moduleType = "SPENDING_BUDGET"),
            HabitRule(id = "domain", moduleType = "DEEP_THINKING", domain = "深度思考"),
            HabitRule(id = "legacy", moduleType = "DEEP_THINKING", title = "每日深度闭关一题"),
            HabitRule(id = "unit", moduleType = "DEEP_THINKING", unit = "题/月")
        )) {
            vm.recordHabitSuccess(habit)
            assertTrue(habit.title, vm.feedback.value.errorMessage.orEmpty().contains("不能手动打卡"))
            assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
            vm.clearMessages()
        }
        assertEquals(before, repo.loadSnapshotForMigration())
    }

    @Test
    fun changingOnlyTheSuppliedTypeCannotBypassTheSavedHabit() = runBlocking {
        open()
        val saved = repo.observeHabits().first().single { it.title == "深度思考" }
        vm.habitsState.first { it is DataState.Success && it.data.any { rule -> rule.id == saved.id } }
        vm.recordHabitSuccess(saved.copy(title = "阅读", domain = "日常自律", unit = "次/天"))
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("不能手动打卡"))
        vm.clearMessages()
        vm.runEarlySleepBacktrack(saved.copy(moduleType = "EARLY_SLEEP"))
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("早睡习惯"))
        assertTrue(repo.observeLedger().first().isEmpty())
    }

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

    private suspend fun manual(title: String = "按时吃药", unit: String = "次/天", count: Int = 1): HabitRule {
        val id = repo.createHabit(HabitRule(title = title, domain = "日常自律", moduleType = "DEEP_THINKING",
            unit = unit, targetValue = count)).getOrThrow()
        return repo.observeHabits().first().single { it.id == id }
    }

    private suspend fun passArticulation() {
        val session = SocraticSession(promptTitle = "复述练习", state = SocraticState.FEYNMAN_POLISH.name)
        val id = repo.createSession(session).getOrThrow()
        vm.savePassedArticulation(requireNotNull(repo.observeProfile().first()), session.copy(id = id),
            CrystallizationCard(title = session.promptTitle, finalArticulation = "完整复述"))
    }

    @Test
    fun snapCleanupFailureKeepsTheEarnedProgressAndReportsTheFailure() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), -25, "准备恢复", "",
            LedgerSourceModule.MANUAL_PLEDGE).getOrThrow()
        open()
        val weekly = repo.observeHabits().first().single { it.title == "深度思考" }
        // 用非空目录模拟无法删除的抓拍文件。
        val snap = File(context.filesDir, "qifei_private_sandbox/damp_snap.enc")
        snap.mkdirs()
        File(snap, "occupied").writeText("test")
        passArticulation()
        assertEquals(1, vm.privacySandbox.observeHabitCheckInHistory(weekly.id).first().size)
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("抓拍清理失败"))
        assertEquals(60, repo.observeProfile().first()?.ruleScore)
    }

    @Test
    fun localWriteFailureRestoresOnlyTheFailedGoalAndContinuesCrediting() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val first = repo.createHabit(HabitRule(title = "推演", unit = "题/天", moduleType = "DEEP_THINKING")).getOrThrow()
        val weekly = repo.observeHabits().first().single { it.title == "深度思考" }.id
        val storageFailure = object : LocalPrivacySandbox(context) {
            override suspend fun appendHabitCheckIn(habitId: String, epochMs: Long, action: LastHabitActionUndo?) {
                if (habitId == first) throw java.io.IOException("无法写入打卡时间")
                super.appendHabitCheckIn(habitId, epochMs, action)
            }
        }
        vm = QiFeiViewModel(context, "游客", repo, privacySandbox = storageFailure)
        vm.profileState.first { it is DataState.Success && it.data != null }
        passArticulation()
        val snapshot = repo.loadSnapshotForMigration()
        assertEquals(0, snapshot.habits.single { it.id == first }.recentSuccesses)
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(first).first().isEmpty())
        assertEquals(1, snapshot.habits.single { it.id == weekly }.recentSuccesses)
        assertEquals(1, vm.privacySandbox.observeHabitCheckInHistory(weekly).first().size)
        assertEquals(5, snapshot.ledger.single().delta)
        assertTrue(vm.feedback.value.errorMessage.orEmpty().contains("推演"))
    }

    @Test
    fun passingArticulationAdvancesAllActiveGoalsOnlyUpToQuotaAndScoresOnce() = runBlocking {
        open()
        val extra = repo.createHabit(HabitRule(title = "推演", unit = "题/天", moduleType = "DEEP_THINKING")).getOrThrow()
        val weekly = repo.observeHabits().first().single { it.title == "深度思考" }.id
        repeat(3) {
            val session = SocraticSession(promptTitle = "练习$it", state = SocraticState.FEYNMAN_POLISH.name)
            val id = repo.createSession(session).getOrThrow()
            vm.savePassedArticulation(requireNotNull(repo.observeProfile().first()), session.copy(id = id),
                CrystallizationCard(title = session.promptTitle, finalArticulation = "完整复述"))
            val banner = message()
            if (it < 2) assertTrue(banner.contains("已自动计入深度思考进度"))
        }
        val result = repo.loadSnapshotForMigration()
        assertEquals(3, result.cards.size)
        assertEquals(listOf(5, 5, 5), result.ledger.map { it.delta })
        for ((id, total) in listOf(weekly to 2, extra to 1)) {
            assertEquals(total, result.habits.single { it.id == id }.recentSuccesses)
            assertEquals(total, vm.privacySandbox.observeHabitCheckInHistory(id).first().size)
        }
        assertTrue(vm.privacySandbox.habitActions.first().isEmpty())
    }

    @Test
    fun bothPagesRouteVerifiedHabitsWithoutManualButtons() = runComposeUiTest {
        val choices = listOf("EARLY_SLEEP" to "核验昨晚", "DEEP_THINKING" to "去思考一题",
            "DELAYED_REVIEW" to "去 30 秒抽查", "SPENDING_BUDGET" to "去核验账单")
        val current = mutableStateOf(choices.first())
        val today = mutableStateOf(true)
        setContent {
            val habit = HabitRule(id = "auto", title = "深度思考", moduleType = current.value.first)
            QiFeiTheme {
                if (today.value) TodayDashboardScreen(UserProfile(), emptyList(), listOf(habit), emptyList(),
                    emptyList(), emptyList(), emptySet(), System.currentTimeMillis(), true, {}, {}, { fail() }, {}, {}, {}, {}, {}, {})
                else ContractsAndPetScreen(UserProfile(), listOf(habit), emptyList(), emptyList(), emptyList(),
                    null, null, null, false, {}, { fail() }, {}, { _, _, _, _, _, _, _, _, _, _, _, _ -> },
                    { _, _, _, _, _, _, _, _, _, _ -> }, {}, {}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _ -> },
                    { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _, _ -> }, {})
            }
        }
        for (page in listOf(true, false)) {
            today.value = page
            for (choice in choices) {
                current.value = choice
                onNodeWithTag(if (page) "today_list" else "contracts_list").performScrollToKey("habit_auto")
                onNodeWithText(choice.second).assertHasClickAction()
                onNodeWithTag("today_check_auto").assertDoesNotExist()
                onNodeWithText("完成打卡", substring = true).assertDoesNotExist()
            }
        }
    }

    private fun interceptScore(
        intercept: suspend (ScoreAction?, suspend () -> Result<Boolean>) -> Result<Boolean>
    ) = object : QiFeiDataSource by repo {
        override suspend fun applyRuleScoreChange(
            currentProfile: UserProfile, delta: Int, reason: String, evidenceSummary: String,
            sourceModule: LedgerSourceModule, provisional: Boolean, addedThinkMinutes: Int,
            addedEpiphanies: Int, updateStreak: Boolean, succeededStreak: Boolean,
            spawnPhysicalDebtOnViolation: Boolean, action: ScoreAction?
        ): Result<Boolean> = intercept(action) {
            repo.applyRuleScoreChange(currentProfile, delta, reason, evidenceSummary, sourceModule,
                provisional, addedThinkMinutes, addedEpiphanies, updateStreak, succeededStreak,
                spawnPhysicalDebtOnViolation, action)
        }
    }

    @Test
    fun interruptedCatchUpResumesOnlyMissingLedgerEntriesAndRetainsTheOriginalCap() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(habit)))
        val disk = LocalPrivacySandbox(context, "partial_catchup")
        var submitted = 0
        val source = interceptScore { _, commit ->
            val applied = commit()
            if (++submitted == 2) Result.failure(java.io.IOException("第二笔回执丢失")) else applied
        }
        vm = QiFeiViewModel(context, "游客", source, privacySandbox = disk)
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.refreshAutomaticPenalties(date(3, 1)).join()
        vm.refreshAutomaticPenalties(date(3, 10)).join()
        assertNotNull(vm.feedback.value.errorMessage)
        assertEquals(2, repo.observeLedger().first().size)
        assertEquals(date(3, 1), disk.habitSettledPeriod(habit.id))
        vm.viewModelScope.coroutineContext.job.cancelAndJoin()
        val reopened = LocalGuestQiFeiRepository(context)
        vm = QiFeiViewModel(context, "游客", reopened, privacySandbox = disk)
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.refreshAutomaticPenalties(date(3, 10)).join()
        val result = reopened.loadSnapshotForMigration()
        assertEquals(date(3, 10), disk.habitSettledPeriod(habit.id))
        assertEquals(65, result.profile?.ruleScore)
        assertEquals(3, result.ledger.distinctBy { it.id }.size)
        assertEquals(3, result.debts.size)
        assertEquals(3, result.habits.single().recentFailures)
        assertTrue(disk.habitActions.first().isEmpty())
    }

    @Test
    fun committedCheckInAndUndoCanTakeSixteenSecondsToReturn() = runBlocking {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val waiting = kotlinx.coroutines.channels.Channel<Unit>(1)
        vm = QiFeiViewModel(context, "游客", interceptScore { _, commit ->
            val result = commit()
            waiting.send(Unit)
            delay(16_000)
            result
        })
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            for (checkIn in listOf(true, false)) {
                if (checkIn) vm.recordHabitSuccess(habit) else vm.undoLastHabitAction(habit.id)
                waiting.receive()
                while (vm.pendingHabitOps.value.isNotEmpty()) {
                    dispatcher.scheduler.advanceUntilIdle()
                    delay(5)
                }
                message()
                assertEquals(if (checkIn) 85 else 80, repo.observeProfile().first()?.ruleScore)
                assertEquals(checkIn, vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isNotEmpty())
            }
        }
    }

    @Test
    fun lostCommitResponseIsCheckedAgainstTheOriginalLedgerId() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        vm = QiFeiViewModel(context, "游客", interceptScore { _, commit ->
            commit().getOrThrow()
            Result.failure(java.net.SocketTimeoutException("回执丢失"))
        })
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.recordHabitSuccess(habit)
        message()
        val entry = repo.observeLedger().first().single()
        assertEquals(entry.id, vm.privacySandbox.habitActions.first().single().entryId)
        vm.undoLastHabitAction(habit.id)
        message()
        assertEquals(listOf("undo_${entry.id}", entry.id), repo.observeLedger().first().map { it.id })
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
        assertTrue(vm.privacySandbox.habitActions.first().isEmpty())
    }

    @Test
    fun retryAfterAnUnconfirmedRejectionChecksTheLedgerAndPerformsOneUndo() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        var offline = true
        val source = interceptScore { action, commit ->
            if (offline && action is LastHabitActionUndo) Result.failure(java.io.IOException("网络中断"))
            else commit()
        }
        vm = QiFeiViewModel(context, "游客", object : QiFeiDataSource by source {
            override fun observeLedger(limit: Int?) = if (offline) kotlinx.coroutines.flow.flow<List<ScoreLedgerEntry>> {
                throw java.io.IOException("账本暂不可读")
            } else repo.observeLedger(limit)
        })
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            message()
            vm.undoLastHabitAction(habit.id)
            vm.feedback.first { it.errorMessage != null }
            vm.pendingHabitOps.first { it.isEmpty() }
            assertEquals(1, vm.privacySandbox.habitActions.first().size)
            offline = false
            vm.undoLastHabitAction(habit.id)
            vm.pendingHabitOps.first { it.isEmpty() }
            assertEquals(80, repo.observeProfile().first()?.ruleScore)
            assertTrue(vm.privacySandbox.habitActions.first().isEmpty())
        }
    }

    @Test
    fun subscriptionsStartedDuringCheckInSeeCommitWithoutAnotherWrite() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val serializer = object : Serializer<Preferences> {
            override val defaultValue = PreferencesSerializer.defaultValue
            override suspend fun readFrom(input: InputStream) = PreferencesSerializer.readFrom(input.source().buffer())

            override suspend fun writeTo(t: Preferences, output: OutputStream) {
                writing.complete(Unit)
                release.await()
                val sink = output.sink().buffer()
                PreferencesSerializer.writeTo(t, sink)
                sink.flush()
            }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val store = DataStoreFactory.create(serializer, scope = scope) { File(context.filesDir, "commit.preferences_pb") }
        val disk = LocalPrivacySandbox(context, null, store)
        val time = date(12, 28, 8)
        val action = HabitCheckIn("medicine", time)
        action.record(HabitRule(id = "medicine", title = "吃药"), UserProfile(), 5, "credit", null)
        try {
            withTimeout(5000) {
                val write = launch { disk.appendHabitCheckIn("medicine", time, action.receipt) }
                writing.await()
                // 文件正在替换。此时同时打开单个习惯、首页和撤销列表。
                val single = async(start = CoroutineStart.UNDISPATCHED) {
                    disk.observeHabitCheckInHistory("medicine").first { it.isNotEmpty() }
                }
                val dashboard = async(start = CoroutineStart.UNDISPATCHED) {
                    disk.observeHabitCheckInHistory(listOf("medicine")).first { it.getValue("medicine").isNotEmpty() }
                }
                val undo = async(start = CoroutineStart.UNDISPATCHED) { disk.habitActions.first { it.isNotEmpty() } }
                release.complete(Unit)
                write.join()
                assertEquals(listOf(time), disk.observeHabitCheckInHistory("medicine").first())
                assertEquals(listOf(time), single.await())
                assertEquals(listOf(time), dashboard.await().getValue("medicine"))
                assertEquals("credit", undo.await().single().entryId)
            }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun restartAfterCheckInCommitRestoresTimeAndUndoWithoutScoringAgain() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val committed = CompletableDeferred<Long>()
        vm = QiFeiViewModel(context, "游客", interceptScore { action, commit ->
            commit().getOrThrow()
            committed.complete((action as HabitCheckIn).timestampMs)
            awaitCancellation()
        }, privacySandbox = LocalPrivacySandbox(context, "interruptedCredit"))
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            val time = committed.await()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            val reopened = LocalGuestQiFeiRepository(context)
            val disk = LocalPrivacySandbox(context, "interruptedCredit")
            val entry = reopened.observeLedger().first().single()
            val pending = requireNotNull(disk.pendingHabitWrite()).first
            assertEquals(entry.id, pending.entryId)
            assertEquals(time, pending.checkinTimestampMs)
            vm = QiFeiViewModel(context, "游客", reopened, privacySandbox = disk)
            vm.profileState.first { it is DataState.Success && it.data != null }
            val history = disk.observeHabitCheckInHistory(habit.id)
            assertEquals(listOf(time), history.first { it.isNotEmpty() })
            assertEquals(85, reopened.observeProfile().first()?.ruleScore)
            assertEquals(entry.id, disk.habitActions.first().single().entryId)
            assertNull(disk.pendingHabitWrite())
            vm.undoLastHabitAction(habit.id)
            vm.pendingHabitOps.first { it.isEmpty() }
            assertTrue(history.first().isEmpty())
            assertEquals(80, reopened.observeProfile().first()?.ruleScore)
        }
    }

    private fun failedHistoryWrite(owner: String) = object : LocalPrivacySandbox(context, owner) {
        override suspend fun appendHabitCheckIn(habitId: String, epochMs: Long, action: LastHabitActionUndo?) {
            throw java.io.IOException("打卡历史写入失败")
        }
    }

    @Test
    fun restartAfterHistoryAndReversalFailRestoresTheOriginalCredit() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val offline = interceptScore { action, commit ->
            if (action is LastHabitActionUndo) Result.failure(java.io.IOException("撤销未送达")) else commit()
        }
        vm = QiFeiViewModel(context, "游客", offline, privacySandbox = failedHistoryWrite("failedUndo"))
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            vm.pendingHabitOps.first { it.isEmpty() }
            assertNotNull(vm.feedback.value.errorMessage)
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            val disk = LocalPrivacySandbox(context, "failedUndo")
            vm = QiFeiViewModel(context, "游客", repo, privacySandbox = disk)
            val receipt = disk.habitActions.first { it.isNotEmpty() }.single()
            assertEquals(repo.observeLedger().first().single().id, receipt.entryId)
            assertEquals(listOf(receipt.checkinTimestampMs), disk.observeHabitCheckInHistory(habit.id).first())
            assertEquals(85, repo.observeProfile().first()?.ruleScore)
            assertNull(disk.pendingHabitWrite())
        }
    }

    @Test
    fun restartAfterCompensationCommitDoesNotRestoreCancelledCredit() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val reversed = CompletableDeferred<Unit>()
        val interrupted = interceptScore { action, commit ->
            val result = commit()
            if (action is LastHabitActionUndo) {
                result.getOrThrow()
                reversed.complete(Unit)
                awaitCancellation()
            }
            result
        }
        vm = QiFeiViewModel(context, "游客", interrupted, privacySandbox = failedHistoryWrite("lostUndo"))
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            reversed.await()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            val disk = LocalPrivacySandbox(context, "lostUndo")
            vm = QiFeiViewModel(context, "游客", repo, privacySandbox = disk)
            while (disk.pendingHabitWrite() != null) delay(10)
            assertTrue(disk.observeHabitCheckInHistory(habit.id).first().isEmpty())
            assertTrue(disk.habitActions.first().isEmpty())
            assertEquals(80, repo.observeProfile().first()?.ruleScore)
            assertEquals(listOf(-5, 5), repo.observeLedger().first().map { it.delta })
        }
    }

    @Test
    fun restartBeforeReversalKeepsTheOriginalCreditAndAllowsRetry() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val waiting = CompletableDeferred<Unit>()
        vm = QiFeiViewModel(context, "游客", interceptScore { action, commit ->
            if (action is LastHabitActionUndo) {
                waiting.complete(Unit)
                awaitCancellation()
            }
            commit()
        })
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            message()
            val receipt = vm.privacySandbox.habitActions.first().single()
            vm.undoLastHabitAction(habit.id)
            waiting.await()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            open()
            assertEquals(85, repo.observeProfile().first()?.ruleScore)
            assertEquals(receipt, vm.privacySandbox.habitActions.first().single())
            assertEquals(listOf(receipt.checkinTimestampMs), vm.privacySandbox.observeHabitCheckInHistory(habit.id).first())
            vm.undoLastHabitAction(habit.id)
            message()
            assertEquals(80, repo.observeProfile().first()?.ruleScore)
            assertTrue(vm.privacySandbox.habitActions.first().isEmpty())
        }
    }

    @Test
    fun undoKeepsTheReceiptUntilConfirmationAndReconcilesOnRestart() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val beforeCommit = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val afterCommit = CompletableDeferred<Unit>()
        vm = QiFeiViewModel(context, "游客", interceptScore { action, commit ->
            if (action !is LastHabitActionUndo) commit() else {
                beforeCommit.complete(Unit)
                release.await()
                commit().getOrThrow()
                afterCommit.complete(Unit)
                awaitCancellation()
            }
        })
        withTimeout(5000) {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            message()
            val receipt = vm.privacySandbox.habitActions.first().single()
            val disk = LocalPrivacySandbox(context)
            vm.undoLastHabitAction(habit.id)
            beforeCommit.await()
            assertTrue(vm.pendingHabitOps.value.getValue(habit.id).isEmpty())
            assertEquals(listOf(receipt.checkinTimestampMs), disk.observeHabitCheckInHistory(habit.id).first())
            assertEquals(receipt, disk.habitActions.first().single())
            release.complete(Unit)
            afterCommit.await()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            open()
            disk.habitActions.first { it.isEmpty() }
            assertTrue(disk.observeHabitCheckInHistory(habit.id).first().isEmpty())
            assertEquals(80, repo.observeProfile().first()?.ruleScore)
            assertEquals(2, repo.observeLedger().first().size)
        }
    }

    @Test
    fun optimisticCheckInAndUndoRollBackWhenRepositoryRejectsWrite() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habit = manual()
        val gate = kotlinx.coroutines.channels.Channel<Boolean>()
        val delayed = interceptScore { _, commit ->
            if (gate.receive()) commit() else Result.failure(java.io.IOException("保存失败"))
        }
        vm = QiFeiViewModel(context, "游客", delayed)
        withTimeout(5000) {
            vm.history.first { habit.id in it }
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.recordHabitSuccess(habit)
            assertEquals(1, vm.pendingHabitOps.value.getValue(habit.id).size)
            gate.send(false)
            vm.feedback.first { it.errorMessage != null }
            vm.pendingHabitOps.first { it.isEmpty() }
            assertTrue(vm.history.value.getValue(habit.id).isEmpty())
            assertTrue(repo.observeLedger().first().isEmpty())
            vm.clearMessages()
            vm.recordHabitSuccess(habit)
            gate.send(true)
            message()
            vm.history.first { it.getValue(habit.id).size == 1 }
            vm.undoLastHabitAction(habit.id)
            assertTrue(vm.pendingHabitOps.value.getValue(habit.id).isEmpty())
            gate.send(false)
            vm.feedback.first { it.errorMessage != null }
            vm.pendingHabitOps.first { it.isEmpty() }
            assertEquals(1, vm.history.value.getValue(habit.id).size)
            assertEquals(85, repo.observeProfile().first()?.ruleScore)
            assertEquals(habit.id, vm.privacySandbox.habitActions.first().last().habitId)
            vm.clearMessages()
            vm.undoLastHabitAction(habit.id)
            gate.send(true)
            message()
            assertEquals(80, repo.observeProfile().first()?.ruleScore)
            assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
        }
        Unit
    }

    @Test
    fun streakSelectionSkipsUndoneRedosAndRetainsPriorDay() {
        val today = "day_00020123"
        val yesterday = "day_00020122"
        val redo = "${today}_redo_00000001"
        assertEquals(20123 to today, streakSelection(20123, listOf(today, yesterday), emptySet()))
        assertEquals(20122 to redo, streakSelection(20123, listOf(today, yesterday), setOf("undo_$today")))
        val days = (14 downTo 1).map { "${today}_redo_" + it.toString().padStart(8, '0') } + today
        val undone = days.mapTo(mutableSetOf()) { "undo_$it" }
        assertEquals(20122 to "${today}_redo_00000015", streakSelection(20123, days + yesterday, undone))
        assertEquals(null to "${today}_redo_00000015", streakSelection(20123, days, undone))
        assertEquals(20123 to today, streakSelection(20123, listOf(redo, today), setOf("undo_$today")))
    }

    @Test
    fun weeklyLimitSurvivesReopeningAndUndoRestoresScoreStreakAndQuota() = runBlocking {
        open()
        val habit = manual("运动", "次/周", 2)
        val before = repo.loadSnapshotForMigration()
        assertEquals("每周 2 次", HabitCadence.fromHabit(habit).formatSummary())
        repeat(2) { vm.recordHabitSuccess(habit); message() }
        vm.recordHabitSuccess(habit)
        assertEquals("本周期目标已全部完成！", message())
        val history = vm.privacySandbox.observeHabitCheckInHistory(habit.id)
        assertEquals(2, history.first().size)
        vm.viewModelScope.coroutineContext.job.cancelAndJoin()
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
        assertEquals("撤销误打卡：运动", saved.ledger.first().reason)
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
    fun medicineTemplateOffersEditableReminderAndSavesManualDailyHabit() = runComposeUiTest {
        var saved: HabitRule? = null
        var times = emptyList<Pair<Int, Int>>()
        setContent { QiFeiTheme { HabitEditorSheet(HabitRule(), 1, { rule, reminder ->
            saved = rule
            times = reminder.times
        }, {}) } }
        onNodeWithText("按时吃药（每天）").performScrollTo().performClick()
        onNodeWithText("提醒时间").performScrollTo().assertExists()
        onNodeWithText("08:00").performScrollTo().assertHasClickAction()
        onNodeWithText("添加时间").performScrollTo().performClick()
        onNodeWithText("20:00").assertExists()
        onNodeWithText("创建习惯").performClick()
        assertEquals(listOf(8 to 0, 20 to 0), times)
        assertEquals("按时吃药", saved?.title)
        assertEquals("日常自律", saved?.domain)
        assertEquals("次/天", saved?.unit)
        assertEquals(3, saved?.rewardPoints)
        assertEquals(5, saved?.penaltyPoints)
        assertEquals(HabitCompletionMode.MANUAL, saved?.completionMode())
    }

    @Test
    fun existingHabitPreservesIndependentValuesAndRejectsInvalidAdjustments() = runComposeUiTest {
        val existing = HabitRule(id = "old", title = "跑步", rewardPoints = 7, penaltyPoints = 11,
            recentSuccesses = 20, recentFailures = 3)
        var saved: HabitRule? = null
        setContent { QiFeiTheme { HabitEditorSheet(existing, 1, { rule, _ -> saved = rule }, {}) } }
        val reward = onNodeWithTag("habit_reward_input")
        val penalty = onNodeWithTag("habit_penalty_input")
        reward.assertTextContains("7")
        penalty.assertTextContains("11")
        reward.performTextReplacement("0")
        onNodeWithTag("save_habit_button").assertIsNotEnabled()
        reward.performTextReplacement("51")
        onNodeWithTag("save_habit_button").assertIsNotEnabled()
        reward.performTextReplacement("50")
        penalty.assertTextContains("11")
        onNodeWithText("轻度 +2 / -3").performScrollTo().performClick()
        reward.assertTextContains("2")
        penalty.assertTextContains("3")
        onNodeWithText("标准 +3 / -5").performScrollTo().performClick()
        reward.assertTextContains("3")
        penalty.assertTextContains("5")
        penalty.performTextReplacement("1")
        onNodeWithTag("save_habit_button").performClick()
        assertEquals(3, saved?.rewardPoints)
        assertEquals(1, saved?.penaltyPoints)
        assertEquals(20, saved?.recentSuccesses)
        assertEquals(3, saved?.recentFailures)
    }

    @Test
    fun editorUpdatesPreviewAndAddsToBench() = runComposeUiTest {
        var saved: HabitRule? = null
        setContent { QiFeiTheme { HabitEditorSheet(HabitRule(), 3, { rule, _ -> saved = rule }, {}) } }
        onNodeWithText("深度思考（每周2次）").performClick()
        onNodeWithText("每周").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每周完成 2 次 · 每次达标 +3 分，未做到 -5 分")
        onNodeWithText("每月").performScrollTo().performClick()
        onNodeWithTag("habit_count_minus").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每月完成 1 次", substring = true)
        onNodeWithText("自定义天数").performScrollTo().performClick()
        onNodeWithText("30天").performScrollTo().performClick()
        onNodeWithTag("habit_count_plus").performScrollTo().performClick()
        onNodeWithTag("habit_preview").assertTextContains("每 30 天完成 2 次 · 每次达标 +3 分，未做到 -5 分")
        onNodeWithTag("habit_days_input").performTextReplacement("366")
        onNodeWithTag("save_habit_button").assertIsNotEnabled()
        onNodeWithTag("habit_days_input").performTextReplacement("14")
        onNodeWithText("严格 +5 / -10").performScrollTo().performClick()
        onNodeWithText("加入备选列表").performClick()
        assertEquals("题/14天", saved?.unit)
        assertEquals(2, saved?.targetValue)
        assertEquals(5, saved?.rewardPoints)
        assertEquals(10, saved?.penaltyPoints)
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
        val thinking = manual()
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
        vm.recordHabitSuccess(thinking)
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
        vm.recordHabitSuccess(manual())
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
        val habit = manual()
        repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), 7, "契约守约打卡：${habit.title}", "",
            LedgerSourceModule.SOCRATIC, updateStreak = true, action = HabitCheckIn(habit.id)).getOrThrow()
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
                        onCreateHabit = { _, _, _, _, _, _, _, _, _, _, _, _ -> },
                        onEditHabit = { _, _, _, _, _, _, _, _, _, _ -> }, onDeleteHabit = {}, onCheckHabitCalibration = {},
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
