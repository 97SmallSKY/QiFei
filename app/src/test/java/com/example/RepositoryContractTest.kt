package com.example

import com.example.data.DebtRedemption
import com.example.data.GradedReview
import com.example.data.GuestDataSnapshot
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.NewReview
import com.example.data.SessionCompletion
import com.example.data.dailyLedgerId
import com.example.data.ledgerDay
import com.example.data.planHabitImport
import com.example.data.settle
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.MultimodalClue
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.UserProfile
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RepositoryContractTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "guest.json")

    @Test
    fun interruptedImportCanOnlyResumeUnderTheOriginalAccount() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        assertEquals(null, repo.prepareGuestImport("other").getOrThrow())
        val id = repo.createSession(SocraticSession(promptTitle = "数列求和")).getOrThrow()
        assertEquals(id, repo.prepareGuestImport("original").getOrThrow()?.sessions?.single()?.id)
        val reopened = LocalGuestQiFeiRepository(file)
        assertTrue(reopened.prepareGuestImport("other").isFailure)
        assertEquals(id, reopened.prepareGuestImport("original").getOrThrow()?.sessions?.single()?.id)
        assertTrue(reopened.clearLocalGuestFile())
        assertEquals(null, repo.loadSnapshotForMigration().migrationOwner)
    }

    @Test
    fun migrationKeepsDistinctGoalsMapsDuplicatesAndRespectsThreeActiveContracts() {
        val existing = listOf(
            HabitRule(id = "first", title = "早睡"),
            HabitRule(id = "second", title = "阅读", targetValue = 1)
        )
        val third = HabitRule(id = "third", title = "阅读", targetValue = 2)
        val fourth = HabitRule(id = "fourth", title = "复述")
        val snapshot = GuestDataSnapshot(habits = listOf(
            existing.last().copy(id = "sameGoal"), third, fourth, fourth.copy(id = "sameFourth")
        ))
        val first = snapshot.planHabitImport(existing)
        assertEquals(listOf(third, fourth.copy(status = HabitStatus.BENCH_POOL.name)), first.newHabits)
        assertEquals("second", first.references["sameGoal"])
        assertEquals("fourth", first.references["sameFourth"])
        val retry = snapshot.planHabitImport(existing + first.newHabits)
        assertTrue(retry.newHabits.isEmpty())
        assertEquals(first.references, retry.references)
    }

    @Test
    fun editingOneStarterContractIsMeaningfulEvenWithoutOtherRecords() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        assertFalse(repo.loadSnapshotForMigration().hasMeaningfulProgress())
        val id = repo.observeHabits().first().first().id
        repo.updateHabit(id, mapOf("title" to "睡前阅读", "rewardPoints" to 8)).getOrThrow()
        val reloaded = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertTrue(reloaded.hasMeaningfulProgress())
        assertEquals(8, reloaded.habits.single { it.id == id }.rewardPoints)
    }

    @Test
    fun malformedGuestFieldsAreBoundedBeforeMigrationAndScoring() = runBlocking {
        file.writeText("""{"profile":{"userId":"wrong","totalThinkMinutes":2147483647,
            "totalEpiphanies":1000001,"streakDays":10000,"emberCount":1000},
            "habits":[{"id":"bad/id"},{"id":"ok","title":"${"长".repeat(100)}","rewardPoints":5000}],
            "reviews":[{"id":"quiz","provisionalPoints":-10,"unlockEpochMs":-1}]}""")
        val repo = LocalGuestQiFeiRepository(file)
        val snapshot = repo.loadSnapshotForMigration()
        val profile = requireNotNull(snapshot.profile)
        assertEquals("guest_local", profile.userId)
        assertEquals(80, snapshot.habits.single().title.length)
        assertEquals(50, snapshot.habits.single().rewardPoints)
        assertEquals(1, snapshot.reviews.single().provisionalPoints)
        assertEquals(0L, snapshot.reviews.single().unlockEpochMs)
        val fields = UserProfile(totalThinkMinutes = Int.MAX_VALUE, totalEpiphanies = Int.MAX_VALUE).toCreateMap("owner")
        assertEquals(10_000_000, fields["totalThinkMinutes"])
        assertEquals(1_000_000, fields["totalEpiphanies"])
        assertEquals("owner", fields["userId"])
        repo.applyRuleScoreChange(
            profile, 5, "完成", "", LedgerSourceModule.SOCRATIC, addedThinkMinutes = 30,
            addedEpiphanies = 1, updateStreak = true
        ).getOrThrow()
        val saved = requireNotNull(repo.observeProfile().first())
        assertEquals(10_000_000, saved.totalThinkMinutes)
        assertEquals(1_000_000, saved.totalEpiphanies)
        assertEquals(10_000, saved.streakDays)
    }

    @Test
    fun firstObservationRestoresOldSessionsAndGuestCreationsMatchCloudLengths() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val long = "文".repeat(5000)
        val session = SocraticSession(promptTitle = long, draftText = long, hintL1 = long)
        val firstId = repo.createSession(session).getOrThrow()
        repeat(25) { repo.createSession(SocraticSession(promptTitle = "第${it}题")).getOrThrow() }
        val restored = LocalGuestQiFeiRepository(file).observeSessions().first().single { it.id == firstId }
        val fields = session.toCreateMap("owner")
        assertEquals(fields["promptTitle"], restored.promptTitle)
        assertEquals(fields["draftText"], restored.draftText)
        assertEquals(fields["hintL1"], restored.hintL1)
        repo.createClue(MultimodalClue(rawSource = long, questionPrompt = long)).getOrThrow()
        val clue = repo.observeClues().first().single()
        assertEquals(3000, clue.rawSource.length)
        assertEquals(1000, clue.questionPrompt.length)
    }

    @Test
    fun aFailedDiskWriteCannotPublishOrLaterPersistAFalseSuccess() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val before = repo.loadSnapshotForMigration()
        val blockingDirectory = File(folder.root, "guest.json.tmp")
        assertTrue(blockingDirectory.mkdir())
        assertTrue(repo.applyRuleScoreChange(
            requireNotNull(before.profile), -30, "违约", "", LedgerSourceModule.MANUAL_PLEDGE,
            spawnPhysicalDebtOnViolation = true
        ).isFailure)
        assertEquals(before, repo.loadSnapshotForMigration())
        assertTrue(blockingDirectory.delete())
        repo.createSession(SocraticSession()).getOrThrow()
        val reloaded = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertEquals(before.profile, reloaded.profile)
        assertTrue(reloaded.ledger.isEmpty() && reloaded.debts.isEmpty())
    }

    @Test
    fun threeAbandonmentsOnOneDayDeductNinePointsButOnlyCountOneDay() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        repeat(3) {
            val id = repo.createSession(SocraticSession(promptTitle = "第${it + 1}题")).getOrThrow()
            repo.updateSession(id, mapOf("state" to SocraticState.COMPLETED.name)).getOrThrow()
        }
        val saved = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        val pet = requireNotNull(saved.profile)
        assertEquals(71, pet.ruleScore)
        assertEquals(71, pet.petHealth)
        assertEquals(3, saved.ledger.size)
        assertEquals(1, pet.petLazyStreak)
        assertFalse(pet.petRunaway)
    }

    @Test
    fun runawayRequiresThreeConsecutiveDaysAndRecoveryNeedsTwoDistinctDays() = runBlocking {
        val yesterday = dailyLedgerId(ledgerDay() - 1)
        file.writeText("""{"profile":{"petLazyStreak":2},"ledger":[{"id":"${yesterday}_prior","delta":-3}]}""")
        val repo = LocalGuestQiFeiRepository(file)
        val id = repo.createSession(SocraticSession(promptTitle = "推演边界")).getOrThrow()
        repo.updateSession(id, mapOf("state" to SocraticState.COMPLETED.name)).getOrThrow()
        val away = requireNotNull(repo.observeProfile().first())
        assertTrue(away.petRunaway)
        repo.applyRuleScoreChange(away, 3, "暂定分", "", LedgerSourceModule.DELAYED_REVIEW, provisional = true).getOrThrow()
        assertEquals(0, repo.observeProfile().first()?.petRecoveryStreak)
        val first = away.settle(5, 0, 1, true, true, daysSinceLast = 1).first
        assertEquals(1, first.petRecoveryStreak)
        val repeated = first.settle(5, 0, 1, true, true, daysSinceLast = 0).first
        assertTrue(repeated.petRunaway)
        assertEquals(1, repeated.petRecoveryStreak)
        assertTrue(repeated.settle(5, 0, 1, true, true, daysSinceLast = 2).first.petRunaway)
        assertFalse(repeated.settle(5, 0, 1, true, true, daysSinceLast = 1).first.petRunaway)
    }

    @Test
    fun failedAbandonmentKeepsTheDraftAndRetryDeductsOnlyOnce() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val id = repo.createSession(SocraticSession(promptTitle = "数列求和", draftText = "比较相邻项")).getOrThrow()
        val before = repo.loadSnapshotForMigration()
        val fields = mapOf("state" to SocraticState.COMPLETED.name, "unripeFruit" to true, "durationMinutes" to 7)
        val blockingDirectory = File(folder.root, "guest.json.tmp")
        assertTrue(blockingDirectory.mkdir())
        assertTrue(repo.updateSession(id, fields).isFailure)
        assertEquals(before, repo.loadSnapshotForMigration())
        assertEquals(before, LocalGuestQiFeiRepository(file).loadSnapshotForMigration())
        assertTrue(blockingDirectory.delete())
        repo.updateSession(id, fields).getOrThrow()
        assertTrue(repo.updateSession(id, fields).isFailure)
        val saved = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertEquals(SocraticState.COMPLETED, saved.sessions.single().resolvedState())
        assertEquals("主动退堂：数列求和", saved.ledger.single().reason)
        assertEquals(-3, saved.ledger.single().delta)
        assertEquals(77, saved.profile?.ruleScore)
        assertEquals(7, saved.profile?.totalThinkMinutes)
        assertTrue(saved.cards.isEmpty())
    }

    @Test
    fun twoSubmissionsProduceOneCardOneLedgerEntryAndOneReforge() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val profile = requireNotNull(repo.observeProfile().first())
        val original = repo.createCard(CrystallizationCard(title = "原题", unripeFruit = true)).getOrThrow()
        repo.createSession(SocraticSession(
            promptTitle = "变式", linkedClueId = "card:$original", state = SocraticState.FEYNMAN_POLISH.name
        )).getOrThrow()
        val session = repo.observeSessions().first().single()
        val submission = SessionCompletion(session.copy(feynmanDraft = "我的复述"), CrystallizationCard(title = "变式"))
        val results = List(2) { async {
            repo.applyRuleScoreChange(
                profile, 5, "完成", "", LedgerSourceModule.SOCRATIC,
                addedThinkMinutes = 3, addedEpiphanies = 1, action = submission
            )
        } }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertTrue(repo.updateSession(session.id, mapOf("draftText" to "过期草稿")).isFailure)
        val saved = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertEquals(85, saved.profile?.ruleScore)
        assertEquals(1, saved.profile?.totalEpiphanies)
        assertEquals(3, saved.profile?.totalThinkMinutes)
        assertEquals(1, saved.ledger.size)
        assertEquals(2, saved.cards.size)
        assertEquals(1, saved.cards.single { it.id == original }.reforgedCount)
        assertEquals(SocraticState.COMPLETED, saved.sessions.single().resolvedState())
        assertEquals("我的复述", saved.sessions.single().feynmanDraft)
    }

    @Test
    fun aLateCancellationCannotRollBackADeliveredHint() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val id = repo.createSession(SocraticSession(state = SocraticState.ASSESSING_EFFORT.name)).getOrThrow()
        assertTrue(repo.updateSession(id, mapOf("state" to SocraticState.ASSESSING_EFFORT.name)).isFailure)
        repo.updateSession(id, mapOf("state" to SocraticState.HINT_L1.name, "hintL1" to "你的起点是什么？")).getOrThrow()
        assertTrue(repo.updateSession(id, mapOf("state" to SocraticState.LOCKED.name)).isFailure)
        assertTrue(repo.updateSession(id, mapOf("state" to SocraticState.LOCKED.name, "failCountAtLevel" to 1)).isFailure)
        assertTrue(repo.updateSession(id, mapOf("state" to SocraticState.HINT_L2.name, "hintL2" to "晚到的提示")).isFailure)
        assertEquals(SocraticState.HINT_L1, repo.observeSessions().first().single().resolvedState())
    }

    @Test
    fun paidDebtsAndGradedReviewsCannotBeSettledAgain() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val debt = PhysicalDebt(baseAmount = 500, interestPercent = 200)
        assertEquals(1000, debt.totalRequired())
        val id = repo.createDebt(debt).getOrThrow()
        val profile = requireNotNull(repo.observeProfile().first())
        val redemption = DebtRedemption(id, debt.totalRequired())
        val payments = List(2) { async {
            repo.applyRuleScoreChange(profile, 5, "还清", "", LedgerSourceModule.PHYSICAL_DEBT, action = redemption)
        } }.awaitAll()
        assertEquals(1, payments.count { it.isSuccess })
        assertTrue(repo.updateDebt(id, 0, DebtStatus.PENDING).isFailure)
        assertEquals(DebtStatus.REDEEMED, repo.observeDebts().first().single().resolvedStatus())
        for (result in listOf(ReviewStatus.PASSED, ReviewStatus.FAILED)) {
            repo.applyRuleScoreChange(
                profile, 3, "暂定", "", LedgerSourceModule.DELAYED_REVIEW,
                provisional = true, action = NewReview(DelayedReviewItem())
            ).getOrThrow()
            val review = repo.observeReviews().first().first()
            val grade = GradedReview(review.id, result, "复述", "批改")
            val scores = List(2) { async {
                repo.applyRuleScoreChange(
                    profile, if (result == ReviewStatus.PASSED) 3 else -3, "批改", "",
                    LedgerSourceModule.DELAYED_REVIEW, action = grade
                )
            } }.awaitAll()
            assertEquals(1, scores.count { it.isSuccess })
            assertEquals(result, repo.observeReviews().first().first().resolvedStatus())
        }
        val saved = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertEquals(91, saved.profile?.ruleScore)
        assertEquals(5, saved.ledger.size)
        assertEquals(listOf(80, 85, 88, 91, 94), saved.ledger.asReversed().map { it.scoreBefore })
    }

    @Test
    fun creatingAndEnablingContractsConcurrentlyKeepsOnlyThreeActive() = runBlocking {
        val repo = LocalGuestQiFeiRepository(file)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        List(3) { index -> async { repo.createHabit(HabitRule(title = "契约$index")).getOrThrow() } }.awaitAll()
        val habits = repo.observeHabits().first()
        val active = habits.filter { it.resolvedStatus() == HabitStatus.ACTIVE }
        assertEquals(3, active.size)
        repo.updateHabit(active.first().id, mapOf("status" to HabitStatus.DORMANT.name)).getOrThrow()
        val attempts = habits.filter { it.resolvedStatus() == HabitStatus.BENCH_POOL }.map { habit ->
            async { repo.updateHabit(habit.id, mapOf("status" to HabitStatus.ACTIVE.name)) }
        }.awaitAll()
        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(3, repo.observeHabits().first().count { it.resolvedStatus() == HabitStatus.ACTIVE })
    }

    @Test
    fun earlierMigrationCannotDeleteAConcurrentGuestWrite() = runBlocking {
        val writer = LocalGuestQiFeiRepository(file)
        writer.ensureUserProfileInitialized(null).getOrThrow()
        val migration = LocalGuestQiFeiRepository(file)
        val before = migration.loadSnapshotForMigration()
        writer.createSession(SocraticSession(promptTitle = "同步中新增")).getOrThrow()
        assertTrue(before.sessions.isEmpty())
        assertFalse(migration.clearLocalGuestFile())
        assertEquals("同步中新增", migration.loadSnapshotForMigration().sessions.single().promptTitle)
        assertTrue(migration.clearLocalGuestFile())
        assertTrue(writer.loadSnapshotForMigration().sessions.isEmpty())
    }
}
