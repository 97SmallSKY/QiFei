package com.example

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.QiFeiDataSource
import com.example.data.ledgerDay
import com.example.domain.CrystallizationCard
import com.example.domain.HabitCadence
import com.example.domain.HabitModuleType
import com.example.domain.DebtStatus
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.PhysicalDebt
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.missedPeriods
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Timestamp
import java.io.IOException
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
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
@OptIn(ExperimentalCoroutinesApi::class)
class AutomaticSettlementTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private lateinit var vm: QiFeiViewModel
    private val habit = HabitRule(id = "read", title = "读书", domain = "日常自律", unit = "次/天",
        targetValue = 2, rewardPoints = 8, penaltyPoints = 5, recentSuccesses = 17, recentFailures = 2,
        createdAt = Timestamp(Date(day(1))))

    private fun day(day: Int, month: Int = 3) = Calendar.getInstance().apply {
        clear()
        set(2026, month - 1, day)
    }.timeInMillis

    @Before
    fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun close() {
        if (::vm.isInitialized) runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
    }

    private suspend fun open(owner: String, source: QiFeiDataSource = repo) {
        if (::vm.isInitialized) vm.viewModelScope.coroutineContext.job.cancelAndJoin()
        vm = QiFeiViewModel(context, "游客", source, privacySandbox = LocalPrivacySandbox(context, owner))
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
    }

    @Test
    fun missedPeriodsCountOnlyClosedLocalCalendarWindowsFromTheBaseline() {
        val history = listOf(day(1), day(2) - 1, day(2), day(4), day(4) + 1)
        assertTrue(habit.missedPeriods(null, day(4), history).isEmpty())
        assertEquals(listOf(day(3), day(2)), habit.missedPeriods(day(1), day(4), history))
        assertTrue(habit.missedPeriods(day(4), day(5) - 1, emptyList()).isEmpty())
        assertTrue(habit.copy(moduleType = "EARLY_SLEEP").missedPeriods(day(1), day(4), emptyList()).isEmpty())
        assertTrue(habit.copy(status = "DORMANT").missedPeriods(day(1), day(4), emptyList()).isEmpty())
        assertTrue(habit.copy(status = "BENCH_POOL").missedPeriods(day(1), day(4), emptyList()).isEmpty())
        assertEquals(listOf(day(9)), habit.copy(unit = "次/周").missedPeriods(
            day(2), day(22), listOf(day(2), day(9) - 1, day(9), day(16))))
        assertEquals(listOf(day(1, 2)), habit.copy(unit = "次/月").missedPeriods(
            day(1, 1), day(1, 3), listOf(day(2, 1), day(31, 1), day(1, 2))))
        assertEquals(listOf(day(7), day(1)), habit.copy(unit = "次/3天").missedPeriods(
            day(1), day(11), listOf(day(1), day(4), day(6), day(10))))
    }

    @Test
    fun upgradePreservesOldHistoryAndChecksOnlyThreeNewestMissesOnceAcrossDevices() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(habit)))
        open("upgraded")
        val disk = vm.privacySandbox
        val history = listOf(day(2, 1), day(8, 2), day(8), day(8) + 1, day(9))
        history.forEach { disk.appendHabitCheckIn(habit.id, it) }
        val before = repo.loadSnapshotForMigration()
        vm.refreshAutomaticPenalties(day(5) + 1000).join()
        assertEquals(before, repo.loadSnapshotForMigration())
        assertEquals(day(5), disk.habitSettledPeriod(habit.id))
        assertNull(LocalPrivacySandbox(context, "different_device").habitSettledPeriod(habit.id))
        vm.refreshAutomaticPenalties(day(10)).join()
        val saved = repo.loadSnapshotForMigration()
        assertEquals(65, saved.profile?.ruleScore)
        assertEquals(setOf(9, 7, 6).map { "miss_read_${ledgerDay(day(it))}" }.toSet(), saved.ledger.map { it.id }.toSet())
        assertEquals(listOf(-5, -5, -5), saved.ledger.map { it.delta })
        assertEquals(3, saved.debts.size)
        assertEquals(habit.copy(recentFailures = 5, updatedAt = saved.habits.single().updatedAt), saved.habits.single())
        assertEquals(day(10), disk.habitSettledPeriod(habit.id))
        assertEquals(history, disk.observeHabitCheckInHistory(habit.id).first())
        assertTrue(disk.habitActions.first().isEmpty())
        assertNull(vm.feedback.value.bannerUndo)
        open("upgraded")
        vm.refreshAutomaticPenalties(day(10)).join()
        assertEquals(saved, repo.loadSnapshotForMigration())
        open("different_device")
        history.forEach { vm.privacySandbox.appendHabitCheckIn(habit.id, it) }
        vm.refreshAutomaticPenalties(day(5)).join()
        vm.refreshAutomaticPenalties(day(10)).join()
        assertEquals(saved, repo.loadSnapshotForMigration())
        assertEquals(day(10), vm.privacySandbox.habitSettledPeriod(habit.id))
    }

    @Test
    fun secondDeviceWithNoLocalHistoryHonorsBothCheckInsEvenAfterTheHabitIsRenamed() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(habit)))
        val now = System.currentTimeMillis()
        val (today, tomorrow) = HabitCadence.fromHabit(habit).currentWindowBounds(now)
        open("reader_tablet")
        vm.refreshAutomaticPenalties(now).join()
        assertEquals(today, vm.privacySandbox.habitSettledPeriod(habit.id))
        open("reader_phone")
        vm.refreshAutomaticPenalties(now).join()
        repeat(2) {
            vm.recordHabitSuccess(habit)
            withTimeout(5000) { vm.pendingHabitOps.first { it.isEmpty() } }
        }
        assertEquals(2, vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().size)
        repo.updateHabit(habit.id, mapOf("title" to "阅读")).getOrThrow()
        val completed = repo.loadSnapshotForMigration()
        assertEquals(96, completed.profile?.ruleScore)
        assertEquals(2, completed.ledger.size)
        open("reader_tablet")
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
        vm.refreshAutomaticPenalties(tomorrow).join()
        val after = repo.loadSnapshotForMigration()
        assertEquals(96, after.profile?.ruleScore)
        assertTrue(after.debts.isEmpty())
        assertEquals(completed, after)
        assertEquals(tomorrow, vm.privacySandbox.habitSettledPeriod(habit.id))
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().isEmpty())
    }

    @Test
    fun transferredStreakDoesNotCountAnUndoneCheckInOrCountTheSameCheckInTwice() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val other = habit.copy(id = "other", targetValue = 1)
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(other, habit)))
        val now = System.currentTimeMillis()
        val (today, tomorrow) = HabitCadence.fromHabit(habit).currentWindowBounds(now)
        open("second_reader")
        vm.refreshAutomaticPenalties(now).join()
        open("first_reader")
        vm.refreshAutomaticPenalties(now).join()
        for (rule in listOf(other, habit)) {
            vm.recordHabitSuccess(rule)
            withTimeout(5000) { vm.pendingHabitOps.first { it.isEmpty() } }
        }
        vm.undoLastHabitAction(other.id)
        withTimeout(5000) { vm.pendingHabitOps.first { it.isEmpty() } }
        assertTrue(repo.observeLedger().first().first().id.startsWith("transfer_"))
        assertEquals(1, vm.privacySandbox.observeHabitCheckInHistory(habit.id).first().size)
        assertTrue(vm.privacySandbox.observeHabitCheckInHistory(other.id).first().isEmpty())

        vm.refreshAutomaticPenalties(tomorrow).join()
        val result = repo.loadSnapshotForMigration()
        assertEquals(78, result.profile?.ruleScore)
        assertEquals(2, result.debts.size)
        assertEquals(setOf("miss_read_${ledgerDay(today)}", "miss_other_${ledgerDay(today)}"),
            result.ledger.filter { it.id.startsWith("miss_") }.map { it.id }.toSet())
        open("second_reader")
        vm.refreshAutomaticPenalties(tomorrow).join()
        assertEquals(result, repo.loadSnapshotForMigration())
    }

    @Test
    fun aVerifiedSessionCountsForBothThinkingGoalsOnAnotherDeviceWithoutExtraLedgerRows() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val first = habit.copy(id = "math", title = "数学推演", unit = "题/天", targetValue = 1)
        val second = first.copy(id = "science", title = "科学推演")
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(first, second)))
        val now = System.currentTimeMillis()
        val tomorrow = HabitCadence.fromHabit(first).currentWindowBounds(now).second
        open("thinking_tablet")
        vm.refreshAutomaticPenalties(now).join()
        open("thinking_phone")
        val session = SocraticSession(promptTitle = "求和", state = "FEYNMAN_POLISH")
        val id = repo.createSession(session).getOrThrow()
        vm.savePassedArticulation(requireNotNull(repo.observeProfile().first()), session.copy(id = id),
            CrystallizationCard(title = session.promptTitle, finalArticulation = "倒排再相加"))
        val before = repo.loadSnapshotForMigration()
        assertEquals(5, before.ledger.single().delta)
        for (goal in before.habits) assertEquals(1, vm.privacySandbox.observeHabitCheckInHistory(goal.id).first().size)
        open("thinking_tablet")
        vm.refreshAutomaticPenalties(tomorrow).join()
        assertEquals(before, repo.loadSnapshotForMigration())
        for (goal in before.habits) {
            assertEquals(tomorrow, vm.privacySandbox.habitSettledPeriod(goal.id))
            assertTrue(vm.privacySandbox.observeHabitCheckInHistory(goal.id).first().isEmpty())
        }
    }

    @Test
    fun anEarlierSessionWithoutGoalsDoesNotBlockSettlementForANewThinkingGoal() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = emptyList()))
        open("before_goal")
        val session = SocraticSession(promptTitle = "求和", state = "FEYNMAN_POLISH")
        val id = repo.createSession(session).getOrThrow()
        vm.savePassedArticulation(requireNotNull(repo.observeProfile().first()), session.copy(id = id),
            CrystallizationCard(title = session.promptTitle, finalArticulation = "倒排再相加"))

        val thinking = habit.copy(title = "数学推演", unit = "题/天", targetValue = 1)
        val goalId = repo.createHabit(thinking).getOrThrow()
        val now = System.currentTimeMillis()
        val (today, tomorrow) = HabitCadence.fromHabit(thinking).currentWindowBounds(now)
        open("after_goal")
        vm.refreshAutomaticPenalties(now).join()
        vm.refreshAutomaticPenalties(tomorrow).join()
        val result = repo.loadSnapshotForMigration()
        assertEquals(listOf(-5, 5), result.ledger.map { it.delta })
        assertEquals("miss_${goalId}_${ledgerDay(today)}", result.ledger.first().id)
        assertEquals(1, result.debts.size)
        assertEquals(tomorrow, vm.privacySandbox.habitSettledPeriod(goalId))
    }

    @Test
    fun legacyCreditWithoutHabitIdDoesNotTriggerAGuessedPenalty() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val single = habit.copy(targetValue = 1)
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(single, single.copy(id = "other"))))
        val now = System.currentTimeMillis()
        val (today, tomorrow) = HabitCadence.fromHabit(single).currentWindowBounds(now)
        open("legacy_credit")
        vm.refreshAutomaticPenalties(now).join()
        repo.applyRuleScoreChange(requireNotNull(repo.observeProfile().first()), 8, "契约守约打卡：读书",
            "完成 1 次 · 每天 1 次 · 读一页", LedgerSourceModule.SOCRATIC).getOrThrow()
        val before = repo.loadSnapshotForMigration()
        vm.refreshAutomaticPenalties(tomorrow).join()
        assertEquals(before, repo.loadSnapshotForMigration())
        assertEquals(today, vm.privacySandbox.habitSettledPeriod(single.id))
        assertEquals(today, vm.privacySandbox.habitSettledPeriod("other"))
    }

    @Test
    fun oldClientsWithoutHabitIdsCannotProveAMissAfterRenamingOrCompletingAThinkingGoal() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val reading = habit.copy(targetValue = 1)
        val thinking = reading.copy(id = "thinking", unit = "题/天", title = "复述")
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(reading, thinking)))
        val now = System.currentTimeMillis()
        val (today, tomorrow) = HabitCadence.fromHabit(reading).currentWindowBounds(now)
        open("older_phone")
        vm.refreshAutomaticPenalties(now).join()
        val profile = requireNotNull(repo.observeProfile().first())
        repo.applyRuleScoreChange(profile, 8, "契约守约打卡：读书", "完成 1 次 · 每天 1 次 · 读一页",
            LedgerSourceModule.SOCRATIC).getOrThrow()
        repo.updateHabit(reading.id, mapOf("title" to "每日阅读")).getOrThrow()
        repo.applyRuleScoreChange(profile, 5, "完成「启悱」闭关结晶：求和", "费曼复述通过，累计专注 +5 分钟",
            LedgerSourceModule.SOCRATIC).getOrThrow()
        val before = repo.loadSnapshotForMigration()
        open("older_phone")
        vm.refreshAutomaticPenalties(tomorrow).join()
        assertEquals(before, repo.loadSnapshotForMigration())
        for (goal in before.habits) assertEquals(today, vm.privacySandbox.habitSettledPeriod(goal.id))

        val dayAfterTomorrow = HabitCadence.fromHabit(reading).currentWindowBounds(tomorrow).second
        vm.refreshAutomaticPenalties(dayAfterTomorrow).join()
        assertEquals(setOf("miss_read_${ledgerDay(tomorrow)}", "miss_thinking_${ledgerDay(tomorrow)}"),
            repo.observeLedger().first().filter { it.id.startsWith("miss_") }.map { it.id }.toSet())
    }

    @Test
    fun unavailableLedgerPreservesTheOldWindowWithoutBlockingNewBaselinesOrOverdueDebts() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val debt = PhysicalDebt(id = "old", dueEpochMs = day(8))
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(
            habits = listOf(habit, habit.copy(id = "new")), debts = listOf(debt)))
        val offline = object : QiFeiDataSource by repo {
            override suspend fun readLedgerWindow(startMs: Long, endMs: Long): Result<List<ScoreLedgerEntry>> =
                Result.failure(IOException("账本暂时不可读"))
        }
        open("offline", offline)
        vm.privacySandbox.saveHabitSettledPeriods(mapOf(habit.id to day(8)))
        vm.refreshAutomaticPenalties(day(9)).join()
        assertEquals(day(8), vm.privacySandbox.habitSettledPeriod(habit.id))
        assertEquals(day(9), vm.privacySandbox.habitSettledPeriod("new"))
        assertEquals(listOf(-2), repo.observeLedger().first().map { it.delta })
        assertEquals(listOf(debt), repo.observeDebts().first())
        open("offline")
        vm.refreshAutomaticPenalties(day(9)).join()
        assertEquals(day(9), vm.privacySandbox.habitSettledPeriod(habit.id))
        assertEquals(listOf(-5, -2), repo.observeLedger().first().map { it.delta })
        assertEquals(2, repo.observeDebts().first().size)
    }

    @Test
    fun returningAfterOneWeekStartsTheDebtClockAtSettlement() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = listOf(habit)))
        open("week_away")
        val now = System.currentTimeMillis()
        val returned = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DATE, 7) }.timeInMillis
        vm.refreshAutomaticPenalties(now).join()
        vm.refreshAutomaticPenalties(returned).join()
        val result = repo.loadSnapshotForMigration()
        assertEquals(65, result.profile?.ruleScore)
        assertEquals(3, result.debts.size)
        assertTrue(result.debts.all { it.dueEpochMs == returned + 48 * 3_600_000L })
        vm.refreshAutomaticPenalties(returned + 24 * 3_600_000L).join()
        assertFalse(repo.observeLedger().first().any { it.id.startsWith("debt_overdue_") })
    }

    @Test
    fun fifteenPointBudgetIsSharedAcrossHabitsAndDiscardsOlderWindows() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val habits = listOf(habit.copy(penaltyPoints = 10), habit.copy(id = "run", penaltyPoints = 10),
            habit.copy(id = "sleep", moduleType = "EARLY_SLEEP"), habit.copy(id = "later", status = HabitStatus.DORMANT.name))
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = habits))
        open("multiple")
        vm.refreshAutomaticPenalties(day(1)).join()
        vm.refreshAutomaticPenalties(day(8)).join()
        val settled = repo.loadSnapshotForMigration()
        assertEquals(listOf(-10, -5), settled.ledger.map { it.delta }.sorted())
        assertEquals(setOf("miss_read_${ledgerDay(day(7))}", "miss_run_${ledgerDay(day(7))}"), settled.ledger.map { it.id }.toSet())
        assertEquals(2, settled.debts.size)
        assertEquals(65, settled.profile?.ruleScore)
        for (id in listOf("read", "run")) assertEquals(day(8), vm.privacySandbox.habitSettledPeriod(id))
        vm.refreshAutomaticPenalties(day(8) + 100).join()
        assertEquals(settled, repo.loadSnapshotForMigration())
    }

    @Test
    fun creationAndReactivationStartAtCurrentPeriodAndDoNotBillInactiveDays() = runBlocking {
        open("reactivated")
        vm.createHabitRule("读书", "日常自律", HabitModuleType.DEEP_THINKING, "读一页", 1,
            "次/3天", sleepCutoffHour = 22, sleepCutoffMinute = 30)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage != null } }
        val created = repo.observeHabits().first().single { it.title == "读书" }
        val start = HabitCadence.fromHabit(created).currentWindowBounds(System.currentTimeMillis()).first
        assertEquals(3, created.rewardPoints)
        assertEquals(5, created.penaltyPoints)
        assertEquals(start, vm.privacySandbox.habitSettledPeriod(created.id))
        vm.clearMessages()
        vm.setHabitStatus(created, HabitStatus.DORMANT)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage != null } }
        vm.privacySandbox.saveHabitSettledPeriods(mapOf(created.id to day(1, 1)))
        val dormant = repo.observeHabits().first().single { it.id == created.id }
        vm.clearMessages()
        vm.setHabitStatus(dormant, HabitStatus.ACTIVE)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage != null } }
        assertEquals(start, vm.privacySandbox.habitSettledPeriod(created.id))
        vm.refreshAutomaticPenalties().join()
        assertTrue(repo.observeLedger().first().isEmpty())
    }

    @Test
    fun overduePenaltyUsesPendingStrictDeadlinesAndDailyCapWithoutCreatingDebt() = runBlocking {
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val owed = listOf(PhysicalDebt(id = "none"), PhysicalDebt(id = "just_due", dueEpochMs = day(5)),
            PhysicalDebt(id = "paid", dueEpochMs = day(2), status = DebtStatus.REDEEMED.name),
            PhysicalDebt(id = "old", dueEpochMs = day(4))) + (1..4).map {
            PhysicalDebt(id = "next_$it", dueEpochMs = day(5) + 1000)
        }
        repo.restoreSnapshot(repo.loadSnapshotForMigration().copy(habits = emptyList(), debts = owed))
        open("overdue")
        vm.refreshAutomaticPenalties(day(5)).join()
        vm.refreshAutomaticPenalties(day(5) + 10_000).join()
        assertEquals(-2, repo.observeLedger().first().single().delta)
        assertEquals("2026-03-05", vm.privacySandbox.lastDebtOverduePenaltyDate.first())
        open("overdue2")
        vm.refreshAutomaticPenalties(day(5) + 10_000).join()
        vm.refreshAutomaticPenalties(day(6)).join()
        vm.refreshAutomaticPenalties(day(6)).join()
        val saved = repo.loadSnapshotForMigration()
        assertEquals(72, saved.profile?.ruleScore)
        assertEquals(listOf("debt_overdue_20260306" to -6, "debt_overdue_20260305" to -2), saved.ledger.map { it.id to it.delta })
        assertEquals(owed, saved.debts)
        assertTrue(vm.privacySandbox.habitActions.first().isEmpty())
        assertNull(vm.feedback.value.bannerUndo)
    }
}
