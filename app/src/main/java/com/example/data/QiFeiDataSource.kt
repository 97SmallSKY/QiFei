package com.example.data

import com.example.domain.BackgroundPolicy
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.LedgerSourceModule
import com.example.domain.MAX_EPIPHANIES
import com.example.domain.MAX_THINK_MINUTES
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.RuleScoreEngine
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.UserProfile
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow

internal val starterHabits = listOf(
    HabitRule(
        title = "子时前收心早睡", domain = "作息节律", moduleType = HabitModuleType.EARLY_SLEEP.name,
        targetDesc = "23:30 - 06:30 娱乐应用累计不超 3 分钟", targetValue = 3, unit = "分钟"
    ),
    HabitRule(
        title = "每日深度闭关一题", domain = "深度思考",
        targetDesc = "完成独立草稿推演与费曼复述结晶", unit = "题"
    )
)

// 业务记录与账本必须一起保存，避免断网后只留下已完成的题目或已还清的债务。
sealed interface ScoreAction
data class SessionCompletion(val session: SocraticSession, val card: CrystallizationCard) : ScoreAction
data class HabitCheckIn(val habitId: String) : ScoreAction
data class DebtRedemption(val debtId: String, val completedAmount: Int) : ScoreAction
data class NewReview(val item: DelayedReviewItem) : ScoreAction
data class GradedReview(
    val reviewId: String,
    val status: ReviewStatus,
    val userResponse: String,
    val aiFeedback: String
) : ScoreAction

// 用当天第一笔参与连胜的账本编号记录本地日期。游客编号保留随机后缀，迁移时不与云端同日账目冲突。
internal fun ledgerDay(now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Int =
    ((now + zone.getOffset(now)) / 86_400_000L).toInt()

internal fun dailyLedgerId(day: Int) = "day_" + day.toString().padStart(8, '0')

internal fun String.streakDay(): Int? =
    if (startsWith("day_")) removePrefix("day_").substringBefore('_').toIntOrNull() else null

// 两种存储都以写入时读到的档案为准。耗时的模型请求结束时，界面传入的分数可能已经过期。
internal fun UserProfile.settle(
    delta: Int,
    addedThinkMinutes: Int,
    addedEpiphanies: Int,
    updateStreak: Boolean,
    succeededStreak: Boolean,
    daysSinceLast: Int
): Pair<UserProfile, Boolean> {
    val score = RuleScoreEngine.settleScore(ruleScore, delta, punishmentThreshold, resolvedBackgroundPolicy())
    val insights = totalEpiphanies + addedEpiphanies.coerceIn(0, MAX_EPIPHANIES - totalEpiphanies)
    // 同日重复结算和暂定分只改变分数与健康度，不推进墨灵出走或找回的天数。
    val countDay = daysSinceLast > 0
    val petBase = if (daysSinceLast > 1) copy(petLazyStreak = 0, petRecoveryStreak = 0) else this
    val pet = RuleScoreEngine.updatePet(petBase, score.newScore, delta < 0, insights)
    val streak = if (updateStreak && countDay) {
        RuleScoreEngine.updateStreakAndEmbers(streakDays, emberCount, succeededStreak, daysSinceLast - 1)
    } else null
    return copy(
        ruleScore = score.newScore,
        themeState = score.themeState.name,
        backgroundPolicy = score.backgroundPolicy.name,
        danmakuLevel = score.danmakuLevel.name,
        petHealth = pet.petHealth,
        petLevel = pet.petLevel,
        petLazyStreak = if (countDay) pet.petLazyStreak.coerceAtMost(1000) else petLazyStreak,
        petRecoveryStreak = if (countDay) pet.petRecoveryStreak else petRecoveryStreak,
        petRunaway = if (countDay) pet.petRunaway else petRunaway,
        petNote = if (countDay || pet.petLevel > petLevel) pet.petNote else petNote,
        totalThinkMinutes = totalThinkMinutes + addedThinkMinutes.coerceIn(0, MAX_THINK_MINUTES - totalThinkMinutes),
        totalEpiphanies = insights,
        streakDays = streak?.streakDays?.coerceAtMost(10000) ?: streakDays,
        emberCount = streak?.emberCount?.coerceAtMost(1000) ?: emberCount
    ) to score.shouldDestroyLocalSnap
}

// 只有主动退堂通过 updateSession 结束闭关。复述成功走 SessionCompletion，结晶和加分另行保存。
internal fun UserProfile.settleAbandonment(
    session: SocraticSession, minutes: Int, daysSinceLast: Int
): Pair<UserProfile, ScoreLedgerEntry> {
    val (updated, _) = settle(
        delta = -3, addedThinkMinutes = minutes, addedEpiphanies = 0,
        updateStreak = true, succeededStreak = false, daysSinceLast = daysSinceLast
    )
    return updated to ScoreLedgerEntry(
        delta = -3, scoreBefore = ruleScore, scoreAfter = updated.ruleScore,
        reason = "主动退堂：${session.promptTitle.take(40)}",
        evidenceSummary = "本题专注 $minutes 分钟，未生成结晶卡。",
        sourceModule = LedgerSourceModule.SOCRATIC.name
    )
}

internal fun SocraticSession.checkUpdate(fields: Map<String, Any>) {
    val current = resolvedState()
    check(current != SocraticState.COMPLETED) { "闭关已结束，无法再次修改。" }
    val target = fields["state"] ?: return
    // 评估结果、失败回退和超时恢复都只能结束一次仍在进行的评估。
    val allowed = when (target) {
        SocraticState.ASSESSING_EFFORT.name -> SocraticStateEngine.canRequestHint(current)
        SocraticState.LOCKED.name, SocraticState.HINT_L1.name, SocraticState.HINT_L2.name,
        SocraticState.HINT_L3.name -> current == SocraticState.ASSESSING_EFFORT
        SocraticState.FEYNMAN_POLISH.name, SocraticState.COMPLETED.name -> current != SocraticState.ASSESSING_EFFORT
        else -> false
    }
    check(allowed) { "闭关进度已变更，请刷新后重试。" }
}

interface QiFeiDataSource {
    suspend fun ensureUserProfileInitialized(displayName: String?): Result<Unit>

    fun observeProfile(): Flow<UserProfile?>
    fun observeHabits(): Flow<List<HabitRule>>
    fun observeLedger(limit: Int? = 40): Flow<List<ScoreLedgerEntry>>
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
        action: ScoreAction? = null
    ): Result<Boolean>

    suspend fun createHabit(habit: HabitRule): Result<String>
    suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit>
    suspend fun deleteHabit(habitId: String): Result<Unit>

    suspend fun createSession(session: SocraticSession): Result<String>
    suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit>

    suspend fun createCard(card: CrystallizationCard): Result<String>

    suspend fun createClue(clue: MultimodalClue): Result<String>
    suspend fun deleteClue(clueId: String): Result<Unit>

    suspend fun createDebt(debt: PhysicalDebt): Result<String>
    suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit>
}
