package com.example

import com.example.domain.BackgroundPolicy
import com.example.domain.CalibrationAction
import com.example.domain.DanmakuLevel
import com.example.domain.DifficultyTrack
import com.example.domain.EffortGateResult
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitRule
import com.example.domain.RuleScoreEngine
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Given-When-Then BDD Acceptance Tests locking QiFei's core business invariants (SPEC.md).
 */
class QiFeiAcceptanceTest {

    @Test
    fun `Given ruleScore 62 threshold 60 When early sleep penalty -5 Then switch to DAMP_DARK with FRONT_CAMERA_SNAP and MOCKERY_LEVEL_1`() {
        // Given
        val currentScore = 62
        val threshold = 60

        // When
        val result = RuleScoreEngine.settleScore(
            currentScore = currentScore,
            delta = -5,
            punishmentThreshold = threshold
        )

        // Then
        assertEquals(57, result.newScore)
        assertEquals(ThemeState.DAMP_DARK, result.themeState)
        assertEquals(BackgroundPolicy.FRONT_CAMERA_SNAP, result.backgroundPolicy)
        assertEquals(DanmakuLevel.MOCKERY_LEVEL_1, result.danmakuLevel)
        assertEquals(3, result.pointsNeededToCleanse)
        assertTrue(RuleScoreEngine.danmakuMessagesFor(result.danmakuLevel).isNotEmpty())
    }

    @Test
    fun `Given user in DAMP_DARK at 57 When completing Socratic session +5 Then cleanse to SCHOLAR_PAPER and destroy local snap`() {
        val result = RuleScoreEngine.settleScore(
            currentScore = 57,
            delta = 5,
            punishmentThreshold = 60
        )

        assertEquals(62, result.newScore)
        assertEquals(ThemeState.SCHOLAR_PAPER, result.themeState)
        assertEquals(BackgroundPolicy.NONE, result.backgroundPolicy)
        assertEquals(DanmakuLevel.NONE, result.danmakuLevel)
        assertTrue(result.shouldDestroyLocalSnap)
    }

    @Test
    fun `Given LOCKED state When user submits perfunctory input Then reject locally and never reveal answer directly`() {
        assertFalse(SocraticStateEngine.canRevealAnswerDirectly(SocraticState.LOCKED))
        val gate = SocraticStateEngine.preCheckDraftEffort("不会", "", DifficultyTrack.REGULAR)
        assertTrue(gate is EffortGateResult.RejectedLocally)

        val validGate = SocraticStateEngine.preCheckDraftEffort(
            "我先尝试把大问题拆成两个子状态，但不知道转移方程如何去重。",
            "状态转移去重卡住",
            DifficultyTrack.REGULAR
        )
        assertTrue(validGate is EffortGateResult.ReadyForAiAssessment)
        assertEquals(SocraticState.HINT_L1, SocraticStateEngine.nextHintState(SocraticState.LOCKED))
        assertEquals(SocraticState.HINT_L2, SocraticStateEngine.nextHintState(SocraticState.HINT_L1))
        assertEquals(SocraticState.HINT_L3, SocraticStateEngine.nextHintState(SocraticState.HINT_L2))
    }

    @Test
    fun `Given repeated failures or frustration When checking circuit breaker Then trip smoothly`() {
        assertFalse(SocraticStateEngine.shouldTripCircuitBreaker(2, false))
        assertTrue(SocraticStateEngine.shouldTripCircuitBreaker(3, false))
        assertTrue(SocraticStateEngine.shouldTripCircuitBreaker(1, true))
    }

    @Test
    fun `Given MoLing pet When lazy 3 consecutive times Then runaway with farewell note and recover after 2 compliant days`() {
        var profile = UserProfile(ruleScore = 80, petHealth = 80, petLazyStreak = 2, petRunaway = false)
        val runawaySnap = RuleScoreEngine.updatePet(profile, newScore = 55, isViolation = true)
        assertTrue(runawaySnap.petRunaway)
        assertEquals(3, runawaySnap.petLazyStreak)

        profile = profile.copy(
            petRunaway = runawaySnap.petRunaway,
            petLazyStreak = runawaySnap.petLazyStreak,
            petRecoveryStreak = 0
        )
        val day1Recovery = RuleScoreEngine.updatePet(profile, newScore = 65, isViolation = false)
        assertTrue(day1Recovery.petRunaway)
        assertEquals(1, day1Recovery.petRecoveryStreak)

        profile = profile.copy(petRecoveryStreak = day1Recovery.petRecoveryStreak)
        val day2Recovery = RuleScoreEngine.updatePet(profile, newScore = 70, isViolation = false)
        assertFalse(day2Recovery.petRunaway)
        assertEquals(0, day2Recovery.petRecoveryStreak)
    }

    @Test
    fun `Given 5-day streak When completing 5th day Then earn 1 ember shield that protects a slip`() {
        val earned = RuleScoreEngine.updateStreakAndEmbers(currentStreak = 4, currentEmbers = 0, succeededToday = true)
        assertEquals(5, earned.streakDays)
        assertEquals(1, earned.emberCount)

        val protectedSlip = RuleScoreEngine.updateStreakAndEmbers(
            currentStreak = earned.streakDays,
            currentEmbers = earned.emberCount,
            succeededToday = false
        )
        assertEquals(5, protectedSlip.streakDays)
        assertEquals(0, protectedSlip.emberCount)
        assertTrue(protectedSlip.emberConsumed)
    }

    @Test
    fun `Given dynamic goal calibration When active exceeds 3 or rate drops below 40 percent or exceeds 85 percent over 14 days Then emit correct valve action`() {
        assertEquals(CalibrationAction.MOVE_TO_BENCH_POOL, GoalCalibrationEngine.checkParallelHabitCap(3).action)

        val struggling = HabitRule(title = "每日背词", targetValue = 50, unit = "词", recentFailures = 5, recentSuccesses = 2)
        val downDiag = GoalCalibrationEngine.evaluateHabit(struggling)
        assertEquals(CalibrationAction.TRIGGER_DOWNGRADE_DIAGNOSIS, downDiag.action)
        assertEquals(20, downDiag.cutScaleTarget)

        val steady = HabitRule(title = "每日背词", targetValue = 20, unit = "词", recentFailures = 1, recentSuccesses = 13)
        val upDiag = GoalCalibrationEngine.evaluateHabit(steady)
        assertEquals(CalibrationAction.SUGGEST_RATCHET_UP, upDiag.action)
        assertEquals(24, upDiag.cutScaleTarget)
    }
}
