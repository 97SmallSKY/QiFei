package com.example.data

import com.example.domain.BackgroundPolicy
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.HabitRule
import com.example.domain.LedgerSourceModule
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.UserProfile
import kotlinx.coroutines.flow.Flow

interface QiFeiDataSource {
    suspend fun ensureUserProfileInitialized(displayName: String?): Result<Unit>

    fun observeProfile(): Flow<UserProfile?>
    fun observeHabits(): Flow<List<HabitRule>>
    fun observeLedger(): Flow<List<ScoreLedgerEntry>>
    fun observeSessions(): Flow<List<SocraticSession>>
    fun observeCards(): Flow<List<CrystallizationCard>>
    fun observeClues(): Flow<List<MultimodalClue>>
    fun observeDebts(): Flow<List<PhysicalDebt>>
    fun observeReviews(): Flow<List<DelayedReviewItem>>

    suspend fun updateMentorStyle(style: MentorStyle): Result<Unit>
    suspend fun updateDampBackgroundMode(policy: BackgroundPolicy): Result<Unit>

    suspend fun applyRuleScoreChange(
        currentProfile: UserProfile,
        delta: Int,
        reason: String,
        evidenceSummary: String,
        sourceModule: LedgerSourceModule,
        provisional: Boolean = false,
        addedThinkMinutes: Int = 0,
        addedEpiphanies: Int = 0,
        updateStreak: Boolean = false,
        succeededStreak: Boolean = true,
        spawnPhysicalDebtOnViolation: Boolean = false,
        successfulHabit: HabitRule? = null
    ): Result<Boolean>

    suspend fun createHabit(habit: HabitRule): Result<String>
    suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit>
    suspend fun deleteHabit(habitId: String): Result<Unit>

    suspend fun createSession(session: SocraticSession): Result<String>
    suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit>

    suspend fun createCard(card: CrystallizationCard): Result<String>
    suspend fun updateCard(cardId: String, fields: Map<String, Any>): Result<Unit>

    suspend fun createClue(clue: MultimodalClue): Result<String>
    suspend fun deleteClue(clueId: String): Result<Unit>

    suspend fun createDebt(debt: PhysicalDebt): Result<String>
    suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit>

    suspend fun createDelayedReview(item: DelayedReviewItem): Result<String>
    suspend fun updateDelayedReview(
        reviewId: String,
        status: ReviewStatus,
        userResponse: String,
        aiFeedback: String
    ): Result<Unit>
}
