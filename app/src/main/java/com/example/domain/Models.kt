package com.example.domain

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class SocraticState {
    LOCKED,
    ASSESSING_EFFORT,
    HINT_L1,
    HINT_L2,
    HINT_L3,
    FEYNMAN_POLISH,
    COMPLETED;

    companion object {
        fun fromWire(raw: String?): SocraticState =
            entries.firstOrNull { it.name == raw } ?: LOCKED
    }
}

enum class DifficultyTrack {
    REGULAR,
    BASELINE;

    companion object {
        fun fromWire(raw: String?): DifficultyTrack =
            entries.firstOrNull { it.name == raw } ?: REGULAR
    }
}

enum class MentorStyle {
    STRICT_MASTER,
    PEER_COMPANION;

    companion object {
        fun fromWire(raw: String?): MentorStyle =
            entries.firstOrNull { it.name == raw } ?: STRICT_MASTER
    }
}

enum class ThemeState {
    SCHOLAR_PAPER,
    DAMP_DARK;

    companion object {
        fun fromWire(raw: String?): ThemeState =
            entries.firstOrNull { it.name == raw } ?: SCHOLAR_PAPER
    }
}

enum class BackgroundPolicy {
    NONE,
    FRONT_CAMERA_SNAP,
    FRONT_CAMERA_LIVE;

    companion object {
        fun fromWire(raw: String?): BackgroundPolicy =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

enum class DanmakuLevel {
    NONE,
    MOCKERY_LEVEL_1,
    MOCKERY_LEVEL_2;

    companion object {
        fun fromWire(raw: String?): DanmakuLevel =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

enum class HabitModuleType {
    EARLY_SLEEP,
    DELAYED_REVIEW,
    PHYSICAL_DEBT,
    SPENDING_BUDGET,
    DEEP_THINKING;

    companion object {
        fun fromWire(raw: String?): HabitModuleType =
            entries.firstOrNull { it.name == raw } ?: DEEP_THINKING
    }
}

enum class HabitStatus {
    ACTIVE,
    BENCH_POOL,
    DORMANT;

    companion object {
        fun fromWire(raw: String?): HabitStatus =
            entries.firstOrNull { it.name == raw } ?: ACTIVE
    }
}

enum class LedgerSourceModule {
    SOCRATIC,
    EARLY_SLEEP,
    DELAYED_REVIEW,
    PHYSICAL_DEBT,
    SPENDING_BUDGET,
    PET_RECOVERY,
    MANUAL_PLEDGE;

    companion object {
        fun fromWire(raw: String?): LedgerSourceModule =
            entries.firstOrNull { it.name == raw } ?: SOCRATIC
    }
}

enum class MultimodalSourceType {
    TEXT_CLIPBOARD,
    AUDIO_VOICE,
    WEB_URL,
    VIDEO_TIMESTAMP;

    companion object {
        fun fromWire(raw: String?): MultimodalSourceType =
            entries.firstOrNull { it.name == raw } ?: TEXT_CLIPBOARD
    }
}

enum class ExerciseType {
    SQUATS,
    PUSHUPS,
    PLANK_SECONDS;

    companion object {
        fun fromWire(raw: String?): ExerciseType =
            entries.firstOrNull { it.name == raw } ?: SQUATS
    }
}

enum class DebtStatus {
    PENDING,
    REDEEMED;

    companion object {
        fun fromWire(raw: String?): DebtStatus =
            entries.firstOrNull { it.name == raw } ?: PENDING
    }
}

enum class ReviewStatus {
    WAITING,
    READY,
    PASSED,
    FAILED;

    companion object {
        fun fromWire(raw: String?): ReviewStatus =
            entries.firstOrNull { it.name == raw } ?: READY
    }
}

internal const val MAX_THINK_MINUTES = 10_000_000
internal const val MAX_EPIPHANIES = 1_000_000

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "书院学子",
    val ruleScore: Int = 80,
    val punishmentThreshold: Int = 60,
    val themeState: String = ThemeState.SCHOLAR_PAPER.name,
    val backgroundPolicy: String = BackgroundPolicy.NONE.name,
    val danmakuLevel: String = DanmakuLevel.NONE.name,
    val mentorStyle: String = MentorStyle.STRICT_MASTER.name,
    val emberCount: Int = 1,
    val streakDays: Int = 0,
    val totalThinkMinutes: Int = 0,
    val totalEpiphanies: Int = 0,
    val petHealth: Int = 85,
    val petLevel: Int = 1,
    val petLazyStreak: Int = 0,
    val petRecoveryStreak: Int = 0,
    val petRunaway: Boolean = false,
    val petNote: String = "墨灵正守在书案旁，等待今日第一缕思考微光。",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedThemeState(): ThemeState = ThemeState.fromWire(themeState)
    fun resolvedBackgroundPolicy(): BackgroundPolicy = BackgroundPolicy.fromWire(backgroundPolicy)
    fun resolvedDanmakuLevel(): DanmakuLevel = DanmakuLevel.fromWire(danmakuLevel)
    fun resolvedMentorStyle(): MentorStyle = MentorStyle.fromWire(mentorStyle)

    internal fun normalized(): UserProfile {
        val score = ruleScore.coerceIn(0, 200)
        val threshold = punishmentThreshold.coerceIn(10, 100)
        val policy = RuleScoreEngine.settleScore(score, 0, threshold, resolvedBackgroundPolicy())
        return copy(
            displayName = displayName.trim().ifBlank { "书院学子" }.take(60),
            ruleScore = score,
            punishmentThreshold = threshold,
            themeState = policy.themeState.name,
            backgroundPolicy = policy.backgroundPolicy.name,
            danmakuLevel = policy.danmakuLevel.name,
            mentorStyle = resolvedMentorStyle().name,
            emberCount = emberCount.coerceIn(0, 1000),
            streakDays = streakDays.coerceIn(0, 10000),
            totalThinkMinutes = totalThinkMinutes.coerceIn(0, MAX_THINK_MINUTES),
            totalEpiphanies = totalEpiphanies.coerceIn(0, MAX_EPIPHANIES),
            petHealth = petHealth.coerceIn(0, 100),
            petLevel = petLevel.coerceIn(1, 999),
            petLazyStreak = petLazyStreak.coerceIn(0, 1000),
            petRecoveryStreak = petRecoveryStreak.coerceIn(0, 1000),
            petNote = petNote.take(300)
        )
    }

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "displayName" to displayName,
            "ruleScore" to ruleScore,
            "punishmentThreshold" to punishmentThreshold,
            "themeState" to themeState,
            "backgroundPolicy" to backgroundPolicy,
            "danmakuLevel" to danmakuLevel,
            "mentorStyle" to mentorStyle,
            "emberCount" to emberCount,
            "streakDays" to streakDays,
            "totalThinkMinutes" to totalThinkMinutes,
            "totalEpiphanies" to totalEpiphanies,
            "petHealth" to petHealth,
            "petLevel" to petLevel,
            "petLazyStreak" to petLazyStreak,
            "petRecoveryStreak" to petRecoveryStreak,
            "petRunaway" to petRunaway,
            "petNote" to petNote,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class HabitRule(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val domain: String = "深度学习",
    val moduleType: String = HabitModuleType.DEEP_THINKING.name,
    val status: String = HabitStatus.ACTIVE.name,
    val targetDesc: String = "",
    val targetValue: Int = 1,
    val unit: String = "次",
    val penaltyPoints: Int = 5,
    val rewardPoints: Int = 5,
    val sleepCutoffHour: Int = 23,
    val sleepCutoffMinute: Int = 30,
    val recentFailures: Int = 0,
    val recentSuccesses: Int = 0,
    val calibrationStep: Int = 0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedModuleType(): HabitModuleType = HabitModuleType.fromWire(moduleType)
    fun resolvedStatus(): HabitStatus = HabitStatus.fromWire(status)

    internal fun normalized(): HabitRule = copy(
        title = title.trim().ifBlank { "每日契约" }.take(80),
        domain = domain.trim().ifBlank { "综合" }.take(40),
        moduleType = resolvedModuleType().name,
        status = resolvedStatus().name,
        targetDesc = targetDesc.trim().ifBlank { "完成每日目标" }.take(120),
        targetValue = targetValue.coerceIn(1, 100000),
        unit = unit.trim().ifBlank { "次" }.take(20),
        penaltyPoints = penaltyPoints.coerceIn(1, 50),
        rewardPoints = rewardPoints.coerceIn(1, 50),
        sleepCutoffHour = sleepCutoffHour.coerceIn(0, 23),
        sleepCutoffMinute = sleepCutoffMinute.coerceIn(0, 59),
        recentFailures = recentFailures.coerceIn(0, 1000),
        recentSuccesses = recentSuccesses.coerceIn(0, 1000),
        calibrationStep = calibrationStep.coerceIn(0, 20)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "title" to title,
            "domain" to domain,
            "moduleType" to moduleType,
            "status" to status,
            "targetDesc" to targetDesc,
            "targetValue" to targetValue,
            "unit" to unit,
            "penaltyPoints" to penaltyPoints,
            "rewardPoints" to rewardPoints,
            "sleepCutoffHour" to sleepCutoffHour,
            "sleepCutoffMinute" to sleepCutoffMinute,
            "recentFailures" to recentFailures,
            "recentSuccesses" to recentSuccesses,
            "calibrationStep" to calibrationStep,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class ScoreLedgerEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val delta: Int = 0,
    val scoreBefore: Int = 80,
    val scoreAfter: Int = 80,
    val reason: String = "",
    val evidenceSummary: String = "",
    val sourceModule: String = LedgerSourceModule.SOCRATIC.name,
    val provisional: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedSourceModule(): LedgerSourceModule = LedgerSourceModule.fromWire(sourceModule)

    internal fun normalized(): ScoreLedgerEntry = copy(
        delta = delta.coerceIn(-100, 100),
        scoreBefore = scoreBefore.coerceIn(0, 200),
        scoreAfter = scoreAfter.coerceIn(0, 200),
        reason = reason.trim().ifBlank { "规则结算" }.take(200),
        evidenceSummary = evidenceSummary.take(500),
        sourceModule = resolvedSourceModule().name
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "delta" to delta,
            "scoreBefore" to scoreBefore,
            "scoreAfter" to scoreAfter,
            "reason" to reason,
            "evidenceSummary" to evidenceSummary,
            "sourceModule" to sourceModule,
            "provisional" to provisional,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class SocraticSession(
    @DocumentId val id: String = "",
    val userId: String = "",
    val domain: String = "深度思考",
    val promptTitle: String = "",
    val track: String = DifficultyTrack.REGULAR.name,
    val state: String = SocraticState.LOCKED.name,
    val mentorStyle: String = MentorStyle.STRICT_MASTER.name,
    val draftText: String = "",
    val stuckPoint: String = "",
    val hintL1: String = "",
    val hintL2: String = "",
    val hintL3: String = "",
    val feynmanDraft: String = "",
    val feynmanProbe: String = "",
    val failCountAtLevel: Int = 0,
    val circuitBreakerTripped: Boolean = false,
    val unripeFruit: Boolean = false,
    val nextReforgeEpochMs: Long = 0L,
    val durationMinutes: Int = 1,
    val linkedClueId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedState(): SocraticState = SocraticState.fromWire(state)
    fun resolvedTrack(): DifficultyTrack = DifficultyTrack.fromWire(track)
    fun resolvedMentorStyle(): MentorStyle = MentorStyle.fromWire(mentorStyle)

    internal fun normalized(): SocraticSession = copy(
        domain = domain.trim().ifBlank { "深度思考" }.take(50),
        promptTitle = promptTitle.trim().ifBlank { "今日立题" }.take(200),
        track = resolvedTrack().name,
        state = resolvedState().name,
        mentorStyle = resolvedMentorStyle().name,
        draftText = draftText.take(4000),
        stuckPoint = stuckPoint.take(1000),
        hintL1 = hintL1.take(1500),
        hintL2 = hintL2.take(1500),
        hintL3 = hintL3.take(1500),
        feynmanDraft = feynmanDraft.take(4000),
        feynmanProbe = feynmanProbe.take(1500),
        failCountAtLevel = failCountAtLevel.coerceIn(0, 50),
        nextReforgeEpochMs = nextReforgeEpochMs.coerceAtLeast(0L),
        durationMinutes = durationMinutes.coerceIn(0, 600),
        linkedClueId = linkedClueId.take(128)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "domain" to domain,
            "promptTitle" to promptTitle,
            "track" to track,
            "state" to state,
            "mentorStyle" to mentorStyle,
            "draftText" to draftText,
            "stuckPoint" to stuckPoint,
            "hintL1" to hintL1,
            "hintL2" to hintL2,
            "hintL3" to hintL3,
            "feynmanDraft" to feynmanDraft,
            "feynmanProbe" to feynmanProbe,
            "failCountAtLevel" to failCountAtLevel,
            "circuitBreakerTripped" to circuitBreakerTripped,
            "unripeFruit" to unripeFruit,
            "nextReforgeEpochMs" to nextReforgeEpochMs,
            "durationMinutes" to durationMinutes,
            "linkedClueId" to linkedClueId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class CrystallizationCard(
    @DocumentId val id: String = "",
    val userId: String = "",
    val domain: String = "深度思考",
    val title: String = "",
    val originalStuckPoint: String = "",
    val ahaMoment: String = "",
    val finalArticulation: String = "",
    val tomorrowTeaser: String = "",
    val unripeFruit: Boolean = false,
    val nextReforgeEpochMs: Long = 0L,
    val reforgedCount: Int = 0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    internal fun normalized(): CrystallizationCard = copy(
        domain = domain.trim().ifBlank { "深度思考" }.take(50),
        title = title.trim().ifBlank { "认知结晶" }.take(200),
        originalStuckPoint = originalStuckPoint.trim().ifBlank { "原记录缺少卡点" }.take(1500),
        ahaMoment = ahaMoment.trim().ifBlank { "原记录缺少顿悟" }.take(1500),
        finalArticulation = finalArticulation.trim().ifBlank { "原记录缺少复述" }.take(4000),
        tomorrowTeaser = tomorrowTeaser.trim().ifBlank { "原记录缺少明日引子" }.take(500),
        nextReforgeEpochMs = nextReforgeEpochMs.coerceAtLeast(0L),
        reforgedCount = reforgedCount.coerceIn(0, 50)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "domain" to domain,
            "title" to title,
            "originalStuckPoint" to originalStuckPoint,
            "ahaMoment" to ahaMoment,
            "finalArticulation" to finalArticulation,
            "tomorrowTeaser" to tomorrowTeaser,
            "unripeFruit" to unripeFruit,
            "nextReforgeEpochMs" to nextReforgeEpochMs,
            "reforgedCount" to reforgedCount,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class MultimodalClue(
    @DocumentId val id: String = "",
    val userId: String = "",
    val sourceType: String = MultimodalSourceType.TEXT_CLIPBOARD.name,
    val title: String = "",
    val rawSource: String = "",
    val questionPrompt: String = "",
    val clueL1: String = "",
    val clueL2: String = "",
    val clueL3: String = "",
    val anchorRef: String = "",
    val hesitationNotes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedSourceType(): MultimodalSourceType = MultimodalSourceType.fromWire(sourceType)

    internal fun normalized(): MultimodalClue = copy(
        sourceType = resolvedSourceType().name,
        title = title.trim().ifBlank { "未命名素材" }.take(160),
        rawSource = rawSource.take(3000),
        questionPrompt = questionPrompt.trim().ifBlank { "原记录缺少问题，请重新摄入素材" }.take(1000),
        clueL1 = clueL1.take(1500),
        clueL2 = clueL2.take(1500),
        clueL3 = clueL3.take(1500),
        anchorRef = anchorRef.take(300),
        hesitationNotes = hesitationNotes.take(1500)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "sourceType" to sourceType,
            "title" to title,
            "rawSource" to rawSource,
            "questionPrompt" to questionPrompt,
            "clueL1" to clueL1,
            "clueL2" to clueL2,
            "clueL3" to clueL3,
            "anchorRef" to anchorRef,
            "hesitationNotes" to hesitationNotes,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class PhysicalDebt(
    @DocumentId val id: String = "",
    val userId: String = "",
    val exerciseType: String = ExerciseType.SQUATS.name,
    val baseAmount: Int = 20,
    val completedAmount: Int = 0,
    val interestPercent: Int = 0,
    val status: String = DebtStatus.PENDING.name,
    val reason: String = "",
    val dueEpochMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedExerciseType(): ExerciseType = ExerciseType.fromWire(exerciseType)
    fun resolvedStatus(): DebtStatus = DebtStatus.fromWire(status)

    fun overdueDays(nowEpochMs: Long): Int = if (dueEpochMs > 0L && nowEpochMs > dueEpochMs) {
        ((nowEpochMs - dueEpochMs) / 86_400_000L).toInt().coerceAtLeast(1)
    } else 0

    fun effectiveInterestPercent(nowEpochMs: Long): Int =
        (interestPercent + overdueDays(nowEpochMs) * 10).coerceAtMost(200)

    fun totalRequired(nowEpochMs: Long = System.currentTimeMillis()): Int =
        ((baseAmount * (100 + effectiveInterestPercent(nowEpochMs)) + 99) / 100).coerceAtMost(1000)

    internal fun normalized(): PhysicalDebt = copy(
        exerciseType = resolvedExerciseType().name,
        baseAmount = baseAmount.coerceIn(1, 500),
        completedAmount = completedAmount.coerceIn(0, 1000),
        interestPercent = interestPercent.coerceIn(0, 200),
        status = resolvedStatus().name,
        reason = reason.trim().ifBlank { "违约体能还债" }.take(200),
        dueEpochMs = dueEpochMs.coerceAtLeast(0L)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "exerciseType" to exerciseType,
            "baseAmount" to baseAmount,
            "completedAmount" to completedAmount,
            "interestPercent" to interestPercent,
            "status" to status,
            "reason" to reason,
            "dueEpochMs" to dueEpochMs,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class DelayedReviewItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val habitId: String = "",
    val topic: String = "",
    val promptQuestion: String = "",
    val expectedConcept: String = "",
    val provisionalPoints: Int = 3,
    val unlockEpochMs: Long = 0L,
    val status: String = ReviewStatus.READY.name,
    val userResponse: String = "",
    val aiFeedback: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedStatus(): ReviewStatus = ReviewStatus.fromWire(status)

    internal fun normalized(): DelayedReviewItem = copy(
        habitId = habitId.take(128),
        topic = topic.trim().ifBlank { "概念微抽查" }.take(160),
        promptQuestion = promptQuestion.trim().ifBlank { "请用 30 秒复述核心原理" }.take(800),
        expectedConcept = expectedConcept.take(800),
        provisionalPoints = provisionalPoints.coerceIn(1, 50),
        unlockEpochMs = unlockEpochMs.coerceAtLeast(0L),
        status = resolvedStatus().name,
        userResponse = userResponse.take(1500),
        aiFeedback = aiFeedback.take(1000)
    )

    fun toCreateMap(uid: String): Map<String, Any> = with(normalized()) {
        mapOf(
            "userId" to uid,
            "habitId" to habitId,
            "topic" to topic,
            "promptQuestion" to promptQuestion,
            "expectedConcept" to expectedConcept,
            "provisionalPoints" to provisionalPoints,
            "unlockEpochMs" to unlockEpochMs,
            "status" to status,
            "userResponse" to userResponse,
            "aiFeedback" to aiFeedback,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}
