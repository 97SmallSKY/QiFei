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
import com.example.domain.PetUpdateSnapshot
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
        targetDesc = "23:30 - 06:30 娱乐应用累计不超 3 分钟", targetValue = 1, unit = "次/天"
    ),
    HabitRule(
        title = "深度思考", domain = "深度思考",
        targetDesc = "每周 2 次 · 独立推演并完成复述整理", targetValue = 2, unit = "题/周"
    )
)

// 业务记录与账本必须一起保存，避免断网后只留下已完成的题目或已还清的债务。
sealed interface ScoreAction {
    val fixedLedgerId: String? get() = null
}
data class SessionCompletion(val session: SocraticSession, val card: CrystallizationCard) : ScoreAction
class HabitCheckIn(
    val habitId: String,
    val timestampMs: Long = System.currentTimeMillis(),
    override val fixedLedgerId: String? = null
) : ScoreAction {
    internal var alreadyRecorded = false
    // 使用事务实际读到的分数和次数，避免连点时界面还停留在上一笔。
    lateinit var receipt: LastHabitActionUndo
        private set

    internal fun record(habit: HabitRule, base: UserProfile, delta: Int, entryId: String, debtId: String?) {
        receipt = LastHabitActionUndo(
            habitId, habit.title, delta > 0, (base.ruleScore + delta).coerceIn(0, 200) - base.ruleScore,
            base.ruleScore, base.streakDays, base.emberCount,
            PetUpdateSnapshot(base.petHealth, base.petLevel, base.petLazyStreak, base.petRecoveryStreak,
                base.petRunaway, base.petNote),
            timestampMs, debtId, habit.recentSuccesses, habit.recentFailures, entryId
        )
    }
}

data class LastHabitActionUndo(
    val habitId: String, val habitTitle: String, val wasSuccess: Boolean, val deltaApplied: Int,
    val previousScore: Int, val previousStreak: Int, val previousEmbers: Int,
    val previousPetState: PetUpdateSnapshot, val checkinTimestampMs: Long, val spawnedDebtId: String?,
    val previousRecentSuccesses: Int, val previousRecentFailures: Int, val entryId: String,
    val auditDate: String? = null,
    val streakEntryId: String? = entryId.takeIf { it.streakDay() != null },
    val nextSameDay: LastHabitActionUndo? = null
) : ScoreAction {
    // 同一天先完成阅读、再运动，单独撤销阅读时由运动继续占用当天的连胜名额。
    val reversalId get() = if (nextSameDay != null) "transfer_$entryId" else "undo_${streakEntryId ?: entryId}"

    internal fun reverseCount(habit: HabitRule): HabitRule = if (wasSuccess) {
        habit.copy(recentSuccesses = if (previousRecentSuccesses == 1000) habit.recentSuccesses
            else (habit.recentSuccesses - 1).coerceAtLeast(0))
    } else {
        habit.copy(recentFailures = if (previousRecentFailures == 1000) habit.recentFailures
            else (habit.recentFailures - 1).coerceAtLeast(0))
    }

    internal fun reverseProfile(base: UserProfile, latestDay: Int?): Pair<UserProfile, Boolean> {
        val (settled, destroy) = base.settle(-deltaApplied, 0, 0, false, false, 0)
        // 只恢复本次打卡推进的连胜。跨天撤销不能覆盖后来日期的墨灵状态。
        if (latestDay != null && latestDay > ledgerDay(checkinTimestampMs)) return settled to destroy
        val pet = previousPetState
        val restored = settled.copy(
            streakDays = previousStreak, emberCount = previousEmbers,
            petHealth = if (settled.ruleScore == previousScore) pet.petHealth else settled.petHealth,
            petLevel = pet.petLevel, petLazyStreak = pet.petLazyStreak,
            petRecoveryStreak = pet.petRecoveryStreak, petRunaway = pet.petRunaway, petNote = pet.petNote
        )
        if (nextSameDay == null) return restored to destroy
        val (replayed, _) = restored.copy(ruleScore = previousScore).settle(
            nextSameDay.deltaApplied, 0, 0, true, nextSameDay.wasSuccess, 1
        )
        return restored.copy(
            streakDays = replayed.streakDays, emberCount = replayed.emberCount,
            petLevel = replayed.petLevel, petLazyStreak = replayed.petLazyStreak,
            petRecoveryStreak = replayed.petRecoveryStreak, petRunaway = replayed.petRunaway, petNote = replayed.petNote
        ) to destroy
    }
}

data class DebtRedemption(val debtId: String, val completedAmount: Int) : ScoreAction
internal data class OverdueDebtPenalty(val date: String) : ScoreAction {
    override val fixedLedgerId = "debt_overdue_${date.replace("-", "")}"
}

internal fun ScoreAction?.violationDebt(reason: String): PhysicalDebt {
    val settledAt = (this as? HabitCheckIn)?.timestampMs ?: System.currentTimeMillis()
    return PhysicalDebt(reason = reason.take(180), dueEpochMs = settledAt + 48L * 3_600_000L)
}

data class NewReview(val item: DelayedReviewItem) : ScoreAction {
    // 保存成功后用真实记录编号预约抽查，跳转系统时钟前就能完成本机预约。
    internal lateinit var savedId: String
}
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

internal fun sleepLedgerId(day: Int) = "${dailyLedgerId(day)}_sleep"

// 新打卡在账本摘要末尾记录本机打卡时间和习惯编号。标题可改名，入账时间也可能晚于打卡时间。
internal const val CHECK_IN_MARKER = "\n#qifei-checkin:"

internal fun String.withHabitCheckIns(time: Long, habits: List<HabitRule>): String {
    // 空列表表示本次核验没有计入任何习惯，和旧版未记录编号的账目区分开。
    val stamp = "$CHECK_IN_MARKER$time:${habits.joinToString(",") { it.id }}"
    return take(500 - stamp.length) + stamp
}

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
    suspend fun readLedgerWindow(startMs: Long, endMs: Long): Result<List<ScoreLedgerEntry>>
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
