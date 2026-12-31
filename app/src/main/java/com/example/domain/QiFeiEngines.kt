package com.example.domain

import com.example.data.stripMediaAndMarkdownForPlainText
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

// 旧版本新建题目时默认写入 1 分钟，不能算作实际专注时长。
internal val SocraticSession.cloudFocusSeconds: Int
    get() = if (durationMinutes > 1) durationMinutes * 60 else 0

enum class HabitCompletionMode {
    AUTO_EARLY_SLEEP, AUTO_DEEP_THINKING, AUTO_DELAYED_REVIEW, AUTO_SPENDING_BUDGET, MANUAL
}

fun HabitRule.completionMode(): HabitCompletionMode = when (resolvedModuleType()) {
    HabitModuleType.EARLY_SLEEP -> HabitCompletionMode.AUTO_EARLY_SLEEP
    HabitModuleType.DELAYED_REVIEW -> HabitCompletionMode.AUTO_DELAYED_REVIEW
    HabitModuleType.SPENDING_BUDGET -> HabitCompletionMode.AUTO_SPENDING_BUDGET
    HabitModuleType.DEEP_THINKING -> if (domain == "深度思考" || title == "深度思考" ||
        title == "每日深度闭关一题" || unit.startsWith("题")) HabitCompletionMode.AUTO_DEEP_THINKING
        else HabitCompletionMode.MANUAL
    HabitModuleType.PHYSICAL_DEBT -> HabitCompletionMode.MANUAL
}

enum class HabitPeriodType { DAILY, WEEKLY, MONTHLY, CUSTOM_DAYS }

data class PeriodProgress(
    val doneCount: Int, val targetCount: Int, val completed: Boolean,
    val remainingDays: Int, val label: String
)

data class HabitCadence(
    val periodType: HabitPeriodType,
    val periodDays: Int = 1,
    val timesPerPeriod: Int = 1,
    val actionUnit: String = "次",
    private val createdAtMs: Long = 0L
) {
    init {
        require(periodType != HabitPeriodType.CUSTOM_DAYS || periodDays in 2..365)
        require(timesPerPeriod in 1..100000)
    }

    companion object {
        fun fromHabit(habit: HabitRule): HabitCadence {
            val suffix = habit.unit.substringAfterLast('/', "")
            val days = suffix.removeSuffix("天").toIntOrNull()
            val type = when {
                suffix == "天" -> HabitPeriodType.DAILY
                suffix == "周" -> HabitPeriodType.WEEKLY
                suffix == "月" -> HabitPeriodType.MONTHLY
                suffix.endsWith("天") && days != null && days in 2..365 -> HabitPeriodType.CUSTOM_DAYS
                // 旧版的 20 词、3 分钟是一次打卡的工作量。
                else -> return HabitCadence(HabitPeriodType.DAILY, actionUnit = habit.unit.ifBlank { "次" })
            }
            return HabitCadence(type, days ?: 1, habit.targetValue.coerceIn(1, 100000),
                habit.unit.substringBeforeLast('/').ifBlank { "次" },
                if (type == HabitPeriodType.CUSTOM_DAYS) habit.createdAt?.toDate()?.time ?: 0L else 0L)
        }
    }

    val periodName: String get() = when (periodType) {
        HabitPeriodType.DAILY -> "每天"
        HabitPeriodType.WEEKLY -> "每周"
        HabitPeriodType.MONTHLY -> "每月"
        HabitPeriodType.CUSTOM_DAYS -> "每 $periodDays 天"
    }

    fun encodeUnit(): String {
        val suffix = "/" + periodName.removePrefix("每").replace(" ", "")
        return actionUnit.trim().ifBlank { "次" }.take(20 - suffix.length) + suffix
    }

    fun formatSummary() = "$periodName $timesPerPeriod 次"

    // 本地自然日，左闭右开。按日历加天，夏令时切换日也从零点开始。
    fun currentWindowBounds(nowMs: Long): Pair<Long, Long> {
        val date = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        when (periodType) {
            HabitPeriodType.WEEKLY -> date.add(Calendar.DATE, -(date.get(Calendar.DAY_OF_WEEK) + 5).rem(7))
            HabitPeriodType.MONTHLY -> date.set(Calendar.DAY_OF_MONTH, 1)
            HabitPeriodType.CUSTOM_DAYS -> {
                val elapsed = localDay(nowMs) - localDay(createdAtMs)
                date.add(Calendar.DATE, -Math.floorMod(elapsed, periodDays))
            }
            HabitPeriodType.DAILY -> Unit
        }
        val start = date.timeInMillis
        when (periodType) {
            HabitPeriodType.DAILY -> date.add(Calendar.DATE, 1)
            HabitPeriodType.WEEKLY -> date.add(Calendar.DATE, 7)
            HabitPeriodType.MONTHLY -> date.add(Calendar.MONTH, 1)
            HabitPeriodType.CUSTOM_DAYS -> date.add(Calendar.DATE, periodDays)
        }
        return start to date.timeInMillis
    }

    fun progressInCurrentPeriod(timestamps: List<Long>, nowMs: Long): PeriodProgress {
        val (start, end) = currentWindowBounds(nowMs)
        val done = timestamps.count { it in start..nowMs }
        val complete = done >= timesPerPeriod
        val name = when (periodType) {
            HabitPeriodType.DAILY -> "今日"
            HabitPeriodType.WEEKLY -> "本周"
            HabitPeriodType.MONTHLY -> "本月"
            HabitPeriodType.CUSTOM_DAYS -> periodName
        }
        val label = "$name $done/$timesPerPeriod 次" + if (complete) " · 已达标" else ""
        return PeriodProgress(done, timesPerPeriod, complete, localDay(end) - localDay(nowMs), label)
    }
}

private fun localDay(ms: Long) = Math.floorDiv(ms + TimeZone.getDefault().getOffset(ms), 86_400_000L).toInt()

// 只检查启用本地结算后完整结束的周期，从最近一项开始。日历边界沿用进度卡的定义。
internal fun HabitRule.missedPeriods(watermarkMs: Long?, nowMs: Long, checkIns: List<Long>): List<Long> {
    if (watermarkMs == null || resolvedStatus() != HabitStatus.ACTIVE ||
        resolvedModuleType() == HabitModuleType.EARLY_SLEEP) return emptyList()
    val cadence = HabitCadence.fromHabit(this)
    var end = cadence.currentWindowBounds(nowMs).first
    if (end <= watermarkMs) return emptyList()
    val counts = checkIns.asSequence().filter { it in watermarkMs until end }
        .groupingBy { cadence.currentWindowBounds(it).first }.eachCount()
    return buildList {
        while (end > watermarkMs) {
            val start = cadence.currentWindowBounds(end - 1).first
            if (start < watermarkMs) break
            if ((counts[start] ?: 0) < cadence.timesPerPeriod) add(start)
            end = start
        }
    }
}

val HabitRule.sleepLimitMinutes: Int
    get() = if (unit == "分钟") targetValue.coerceIn(1, 30) else 3

/**
 * Pure deterministic domain engines locking QiFei's hard state machine,
 * rule-score / DAMP_DARK punishment policy, MoLing virtual pet rules,
 * and three-stage adaptive goal calibration valve.
 */

data class PunishmentSnapshot(
    val newScore: Int,
    val themeState: ThemeState,
    val backgroundPolicy: BackgroundPolicy,
    val danmakuLevel: DanmakuLevel,
    val pointsNeededToCleanse: Int,
    val shouldDestroyLocalSnap: Boolean
)

data class PetUpdateSnapshot(
    val petHealth: Int,
    val petLevel: Int,
    val petLazyStreak: Int,
    val petRecoveryStreak: Int,
    val petRunaway: Boolean,
    val petNote: String
)

data class StreakUpdateSnapshot(
    val streakDays: Int,
    val emberCount: Int,
    val emberConsumed: Boolean
)

object RuleScoreEngine {
    const val EPIPHANIES_PER_LEVEL = 3
    const val LEVEL_UP_SCORE = 95

    /** 账本从新到旧，每笔结算保留一个点。时间轴从左往右读，最右侧为当前分。 */
    fun buildScoreTimeline(
        ledger: List<ScoreLedgerEntry>,
        currentScore: Int,
        maxPoints: Int = 14
    ): List<Int> {
        if (ledger.isEmpty() || maxPoints <= 1) return listOf(currentScore)
        val points = ledger.take(maxPoints).asReversed().map { it.scoreAfter }
        return if (points.last() == currentScore) points else (points + currentScore).takeLast(maxPoints)
    }

    fun safetyMargin(currentScore: Int, punishmentThreshold: Int = 60): Int =
        currentScore - punishmentThreshold

    val MOCKERY_POOL_LEVEL_1: List<String> = listOf(
        "昨天立的 Flag，今天已经长霉了。",
        "完不成的你，此刻正被潮气包围。",
        "拖延是一场慢性的自我欺骗。",
        "规则分跌破防线，先闭关一题洗掉霉斑吧。",
        "连墨灵都不愿抬头看这份敷衍。"
    )

    val MOCKERY_POOL_LEVEL_2: List<String> = listOf(
        "重度失守！阴暗潮湿态已彻底接管书案。",
        "再多借口也换不回 1 分规则分。",
        "不是目标太难，是你连 3 分钟都不肯真正动脑。",
        "快去完成闭关或体能还债，驱散这片霉绿吧！"
    )

    fun settleScore(
        currentScore: Int,
        delta: Int,
        punishmentThreshold: Int = 60,
        preferredDampBackground: BackgroundPolicy = BackgroundPolicy.FRONT_CAMERA_SNAP
    ): PunishmentSnapshot {
        val clamped = (currentScore + delta).coerceIn(0, 200)
        val margin = safetyMargin(clamped, punishmentThreshold)
        val inDampDark = margin < 0
        val deficit = (-margin).coerceAtLeast(0)
        val themeState = if (inDampDark) ThemeState.DAMP_DARK else ThemeState.SCHOLAR_PAPER
        val bgPolicy = if (inDampDark) {
            if (preferredDampBackground == BackgroundPolicy.NONE) BackgroundPolicy.FRONT_CAMERA_SNAP else preferredDampBackground
        } else {
            BackgroundPolicy.NONE
        }
        val danmaku = when {
            !inDampDark -> DanmakuLevel.NONE
            deficit <= 15 -> DanmakuLevel.MOCKERY_LEVEL_1
            else -> DanmakuLevel.MOCKERY_LEVEL_2
        }
        val wasDamp = currentScore < punishmentThreshold
        return PunishmentSnapshot(
            newScore = clamped,
            themeState = themeState,
            backgroundPolicy = bgPolicy,
            danmakuLevel = danmaku,
            pointsNeededToCleanse = deficit,
            shouldDestroyLocalSnap = wasDamp && !inDampDark
        )
    }

    fun danmakuMessagesFor(level: DanmakuLevel): List<String> = when (level) {
        DanmakuLevel.NONE -> emptyList()
        DanmakuLevel.MOCKERY_LEVEL_1 -> MOCKERY_POOL_LEVEL_1
        DanmakuLevel.MOCKERY_LEVEL_2 -> MOCKERY_POOL_LEVEL_2 + MOCKERY_POOL_LEVEL_1
    }

    fun updatePet(
        profile: UserProfile,
        newScore: Int,
        isViolation: Boolean,
        totalEpiphanies: Int = profile.totalEpiphanies
    ): PetUpdateSnapshot {
        val health = newScore.coerceIn(0, 100)
        return if (isViolation) {
            val lazy = profile.petLazyStreak + 1
            val runaway = profile.petRunaway || lazy >= 3
            val note = when {
                runaway && !profile.petRunaway -> "「纸条」连续偷懒 3 天，墨灵收拾灯笼离家出走了。连续达标 2 天方可找回。"
                runaway -> "墨灵还在外面。再连续达标 2 天，灯光就能引墨灵回家。"
                lazy == 2 -> "墨灵饿得蜷缩在墨砚旁，明天再偷懒，墨灵就要出走了！"
                else -> "墨灵有些沮丧，火光微弱，快通过思考或还债安抚它。"
            }
            PetUpdateSnapshot(
                petHealth = health,
                petLevel = profile.petLevel,
                petLazyStreak = lazy,
                petRecoveryStreak = 0,
                petRunaway = runaway,
                petNote = note
            )
        } else {
            if (profile.petRunaway) {
                val rec = profile.petRecoveryStreak + 1
                val recovered = rec >= 2
                PetUpdateSnapshot(
                    petHealth = health,
                    petLevel = profile.petLevel,
                    petLazyStreak = 0,
                    petRecoveryStreak = if (recovered) 0 else rec,
                    petRunaway = !recovered,
                    petNote = if (recovered) "墨灵嗅着新点亮的烛火回来了！正欢喜地摇着尾巴。" else "寻回进度 $rec/2：明天继续达标，墨灵就会回到书案旁。"
                )
            } else {
                // 每级消耗一组顿悟。后续守约加分不能反复使用同一组顿悟升级。
                val levelUp = newScore >= LEVEL_UP_SCORE && profile.petLevel < 999 &&
                    totalEpiphanies >= profile.petLevel * EPIPHANIES_PER_LEVEL
                val nextLevel = if (levelUp) profile.petLevel + 1 else profile.petLevel
                PetUpdateSnapshot(
                    petHealth = health,
                    petLevel = nextLevel,
                    petLazyStreak = 0,
                    petRecoveryStreak = 0,
                    petRunaway = false,
                    petNote = if (levelUp) "墨灵晋升至 Lv.$nextLevel，灯火愈发明亮！" else "墨灵吃饱了灵感火种，神采奕奕地守在案前。"
                )
            }
        }
    }

    fun updateStreakAndEmbers(
        currentStreak: Int,
        currentEmbers: Int,
        succeededToday: Boolean,
        missedDays: Int = 0
    ): StreakUpdateSnapshot {
        val protectedDays = minOf(missedDays, currentEmbers)
        val remaining = currentEmbers - protectedDays
        val streak = if (missedDays > protectedDays) 0 else currentStreak
        return if (succeededToday) {
            val nextStreak = streak + 1
            val earnedEmber = if (nextStreak > 0 && nextStreak % 5 == 0) 1 else 0
            StreakUpdateSnapshot(
                streakDays = nextStreak,
                emberCount = remaining + earnedEmber,
                emberConsumed = protectedDays > 0
            )
        } else if (remaining > 0) {
            StreakUpdateSnapshot(
                streakDays = streak,
                emberCount = remaining - 1,
                emberConsumed = true
            )
        } else {
            StreakUpdateSnapshot(
                streakDays = 0,
                emberCount = 0,
                emberConsumed = protectedDays > 0
            )
        }
    }
}

sealed interface EffortGateResult {
    data object ReadyForAiAssessment : EffortGateResult
    data class RejectedLocally(val gentleFeedback: String) : EffortGateResult
}

data class EffortProgress(
    val currentChars: Int,
    val minChars: Int,
    val isPerfunctory: Boolean
) {
    val ready: Boolean get() = !isPerfunctory && currentChars >= minChars
}

object ReflectionTimelineHelper {
    const val REFLECTION_DOMAIN = "反思与破局"

    fun isReflectionDomain(domain: String): Boolean = domain == REFLECTION_DOMAIN

    fun daysPondering(createdAtMs: Long, nowMs: Long): Int {
        if (nowMs < createdAtMs) return 1
        // 分别使用两个时刻的本地时差，避免夏令时切换让一天只有 23 或 25 小时。
        val zone = Calendar.getInstance().timeZone
        fun localDay(ms: Long) = Math.floorDiv(ms + zone.getOffset(ms), 86_400_000L)
        return (localDay(nowMs) - localDay(createdAtMs)).toInt() + 1
    }

    private fun timestamp(ms: Long) = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(ms))

    fun formatSessionMeta(createdAtMs: Long?, updatedAtMs: Long?, nowMs: Long): String {
        if (createdAtMs == null) return "草稿自动保存，可随时改天继续"
        val saved = if (updatedAtMs != null && updatedAtMs - createdAtMs >= 60_000L) " · 已自动保存" else ""
        return "始于 ${timestamp(createdAtMs)} · 第 ${daysPondering(createdAtMs, nowMs)} 天$saved"
    }

    private fun appendBlock(currentDraft: String, block: String): String {
        if (currentDraft.isBlank()) return block
        if (currentDraft.length + 2 + block.length > 4000) return currentDraft
        return "$currentDraft\n\n$block"
    }

    fun appendTimestampHeading(currentDraft: String, nowMs: Long): String =
        appendBlock(currentDraft, "### ${timestamp(nowMs)}\n")

    fun appendReflectionTemplate(currentDraft: String, nowMs: Long): String =
        appendBlock(currentDraft, """
            ### ${timestamp(nowMs)} · 反思
            - **我在逃避或害怕什么**：
            - **可能忽略的盲点**：
            - [ ] 明天 15 分钟最小一步：
        """.trimIndent())

    fun stuckPointSuggestions(domain: String): List<String> =
        if (isReflectionDomain(domain)) listOf("害怕失败/被拒", "总想准备好再动", "不知第一步做什么")
        else listOf("概念边界不清", "反例推不出来", "不知从哪开始")
}

object SocraticStarterPrompts {
    val byDomain = mapOf(
        "深度思考" to listOf(
            "两位同学看完同一组实验数据，却得出相反结论，你会怎样找出分歧从哪里开始？",
            "怎样设计一次小实验，分清自己真的学会了，还是只记住了例题？",
            "如果只能收集一条新证据，你会选什么来检验自己最确信的判断？"
        ),
        ReflectionTimelineHelper.REFLECTION_DOMAIN to listOf(
            "一件事一直拖着没做成（如投简历、准备面试），我真正在逃避的那个具体瞬间是什么？",
            "回看最近一次半途而废，是客观难度太高，还是我在用“还没准备好”掩盖对被拒绝的恐惧？",
            "如果把现在卡住的事拆成明天 15 分钟能验证的最小一步，我为什么还是迟迟没动？"
        ),
        "算法与系统" to listOf(
            "抢票时两个人同时选中最后一个座位，怎样判断一次分配是否公平且正确？",
            "怎样构造一个尽量小的迷宫，让每一步都朝出口走的人反而绕远路？",
            "网络中断后，两个设备分别改了同一段笔记，重新联网时怎样处理两份修改？"
        ),
        "语言与表达" to listOf(
            "同一句“我没说他迟到了”，重音放在不同位置会传达哪些意思？",
            "怎样向从没见过海的孩子描述潮汐，并确认孩子理解了你的描述？",
            "把同一条建议分别写给好友和陌生人，你会改动哪些词，为什么？"
        ),
        "经济学与决策" to listOf(
            "社区只有一间空教室，怎样在免费自习和收费课程之间分配开放时间？",
            "排队半小时后发现隔壁也能办理同一业务，你会根据哪些信息决定是否换队？",
            "一座城市打算在高峰时段免收公交车费，你会怎样判断通勤者是否真的受益？"
        ),
        "哲思与写作" to listOf(
            "如果一段记忆被所有朋友否认，你会怎样判断这段经历是否真实？",
            "不用“孤独”二字，怎样通过一张饭桌写出一个人的孤独？",
            "一封出于善意却造成伤害的信，收信人与写信人会如何分别讲述这个故事？"
        )
    )
}

object SocraticStateEngine {

    private val perfunctoryTokens = Regex("不会|不知道|不懂|求答案|直接给答案|没思路|idk|帮我做|答案|[?？!！。，,、]", RegexOption.IGNORE_CASE)

    fun canRevealAnswerDirectly(state: SocraticState): Boolean = false

    fun canRequestHint(state: SocraticState): Boolean =
        state in setOf(SocraticState.LOCKED, SocraticState.HINT_L1, SocraticState.HINT_L2)

    fun nextHintState(current: SocraticState): SocraticState = when (current) {
        SocraticState.LOCKED, SocraticState.ASSESSING_EFFORT -> SocraticState.HINT_L1
        SocraticState.HINT_L1 -> SocraticState.HINT_L2
        SocraticState.HINT_L2 -> SocraticState.HINT_L3
        else -> current
    }

    fun effortDraftProgress(draftText: String, stuckPoint: String, track: DifficultyTrack): EffortProgress {
        val normalized = stripMediaAndMarkdownForPlainText("$draftText\n$stuckPoint").filterNot { it.isWhitespace() }
        return EffortProgress(
            currentChars = normalized.length,
            minChars = if (track == DifficultyTrack.BASELINE) 8 else 15,
            // “不知道如何去重”能描述真实卡点，只有整段都在重复敷衍词时才拦截。
            isPerfunctory = perfunctoryTokens.replace(normalized, "").isEmpty()
        )
    }

    fun preCheckDraftEffort(draftText: String, stuckPoint: String, track: DifficultyTrack): EffortGateResult {
        val progress = effortDraftProgress(draftText, stuckPoint, track)
        if (progress.isPerfunctory) {
            return EffortGateResult.RejectedLocally("「不愤不启」——直接说“不会”无法解锁提示。请至少写下你的初步猜想、尝试拆解的一步，或卡在哪一个具体概念上。")
        }
        if (!progress.ready) {
            return EffortGateResult.RejectedLocally("再多推进一小步（至少 ${progress.minChars} 字），记录下你试过的错误方向或具体卡点，系统才会开启启发。")
        }
        return EffortGateResult.ReadyForAiAssessment
    }

    fun shouldTripCircuitBreaker(failCountAtLevel: Int, frustrationDetected: Boolean): Boolean =
        failCountAtLevel >= 3 || frustrationDetected

    fun computeNextReforgeEpochMs(
        nowEpochMs: Long,
        usedL3OrCircuitBreaker: Boolean,
        previousReforgeCount: Int = 0
    ): Long {
        if (!usedL3OrCircuitBreaker) return 0L
        val days = if (previousReforgeCount == 0) 3L else 7L
        return nowEpochMs + days * 86_400_000L
    }
}

enum class CalibrationAction {
    NONE,
    MOVE_TO_BENCH_POOL,
    TRIGGER_DOWNGRADE_DIAGNOSIS,
    SUGGEST_RATCHET_UP
}

data class CalibrationDiagnosis(
    val action: CalibrationAction,
    val title: String,
    val message: String,
    val cutScaleTarget: Int? = null,
    val shiftedSleepHour: Int? = null,
    val shiftedSleepMinute: Int? = null
)

object GoalCalibrationEngine {

    fun completionRate(habit: HabitRule): Float {
        val total = habit.recentFailures + habit.recentSuccesses
        return if (total == 0) 0f else habit.recentSuccesses.toFloat() / total
    }

    fun checkParallelHabitCap(activeHabitsCount: Int): CalibrationDiagnosis {
        return if (activeHabitsCount >= 3) {
            CalibrationDiagnosis(
                action = CalibrationAction.MOVE_TO_BENCH_POOL,
                title = "防暴走初筛触发",
                message = "当前已有 $activeHabitsCount 个并行活跃习惯。为防止第 3 天全面崩盘，建议将新习惯放入「候补池」，先跑稳核心 1–3 个。"
            )
        } else {
            CalibrationDiagnosis(CalibrationAction.NONE, "", "")
        }
    }

    fun evaluateHabit(habit: HabitRule): CalibrationDiagnosis {
        val total = habit.recentFailures + habit.recentSuccesses
        val completionRate = completionRate(habit)

        // Stage 2: Auto downgrade if >= 3 consecutive/recent failures or 7-day window rate < 40%
        if ((habit.recentFailures >= 3 || total >= 7) && completionRate < 0.40f) {
            val reducedValue = (habit.targetValue * 0.4f).toInt().coerceAtLeast(1)
            val shiftedMinutesTotal = (habit.sleepCutoffHour * 60 + habit.sleepCutoffMinute + 20) % (24 * 60)
            return CalibrationDiagnosis(
                action = CalibrationAction.TRIGGER_DOWNGRADE_DIAGNOSIS,
                title = "目标减压诊断：${habit.title}",
                message = "近期完成率 ${(completionRate * 100).roundToInt()}%，低于 40%。可以把目标降至 $reducedValue ${habit.unit}，也可以先让契约休眠。",
                cutScaleTarget = reducedValue,
                shiftedSleepHour = shiftedMinutesTotal / 60,
                shiftedSleepMinute = shiftedMinutesTotal % 60
            )
        }

        // Stage 3: Ratchet up after 14 days > 85% completion
        if (total >= 14 && completionRate > 0.85f) {
            val increasedValue = (habit.targetValue * 1.2f).toInt().coerceAtLeast(habit.targetValue + 1).coerceAtMost(100000)
            return CalibrationDiagnosis(
                action = CalibrationAction.SUGGEST_RATCHET_UP,
                title = "棘轮爬坡建议：${habit.title}",
                message = "14 天目标检查 · 近期 $total 次记录的完成率为 ${(completionRate * 100).roundToInt()}%，超过 85%。试试把目标从 ${habit.targetValue} 提到 $increasedValue ${habit.unit}。",
                cutScaleTarget = increasedValue
            )
        }

        return CalibrationDiagnosis(CalibrationAction.NONE, "", "")
    }
}

object SharedContentParser {
    fun parse(text: CharSequence?): Pair<MultimodalSourceType, String>? {
        val input = text?.toString()?.trim().orEmpty()
        if (input.isEmpty()) return null
        val url = isWebUrl(input)
        return (if (url) MultimodalSourceType.WEB_URL else MultimodalSourceType.TEXT_CLIPBOARD) to input
    }

    fun isWebUrl(input: String): Boolean {
        if (!input.startsWith("https://", true) && !input.startsWith("http://", true)) return false
        return try {
            java.net.URI(input).host != null
        } catch (_: java.net.URISyntaxException) {
            false
        }
    }
}

internal const val CARD_LINK = "card:"
internal val SocraticSession.reforgeId: String?
    get() = linkedClueId.takeIf { it.startsWith(CARD_LINK) }?.removePrefix(CARD_LINK)

object CrystalArchiveEngine {
    fun filterCards(
        cards: List<CrystallizationCard>,
        keyword: String = "",
        domain: String? = null,
        onlyUnripe: Boolean = false
    ): List<CrystallizationCard> {
        val query = keyword.trim()
        return cards.filter { card ->
            (!onlyUnripe || card.unripeFruit) && (domain == null || domain == card.domain) &&
                (query.isEmpty() || listOf(card.title, card.domain, card.originalStuckPoint,
                    card.ahaMoment, card.finalArticulation, card.tomorrowTeaser).any { it.contains(query, true) })
        }
    }

    fun reforgeStatusLabel(card: CrystallizationCard, nowEpochMs: Long): String {
        if (!card.unripeFruit) return "已内化"
        val remaining = card.nextReforgeEpochMs - nowEpochMs
        if (remaining <= 0) return "已到期 · 待重炼"
        val minutes = (remaining - 1) / 60_000 + 1
        return when {
            minutes >= 1440 -> "距重炼 ${minutes / 1440} 天 ${minutes % 1440 / 60} 小时"
            minutes >= 60 -> "距重炼 ${minutes / 60} 小时 ${minutes % 60} 分钟"
            else -> "距重炼 $minutes 分钟"
        }
    }

    fun exportCardMarkdown(card: CrystallizationCard): String = buildString {
        appendLine("## ${card.title}")
        appendLine()
        appendLine("- 领域：${card.domain}")
        appendLine("- 状态：${if (card.unripeFruit) "未熟之果" else "已内化"} · 已重炼 ${card.reforgedCount} 次")
        for ((label, text) in listOf("原始卡点" to card.originalStuckPoint, "顿悟瞬间" to card.ahaMoment,
            "最终表述" to card.finalArticulation, "明日问题引子" to card.tomorrowTeaser)) {
            append("\n### $label\n\n$text\n")
        }
    }

    fun exportArchiveMarkdown(cards: List<CrystallizationCard>): String =
        cards.joinToString("\n---\n\n", prefix = "# 启悱 · 认知结晶馆（${cards.size} 张）\n\n", transform = ::exportCardMarkdown)

    // 用本地日历划分日期，夏令时切换日并不总是 24 小时。
    fun buildRecentActivityCounts(
        cards: List<CrystallizationCard>,
        nowEpochMs: Long,
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): List<Int> {
        val day = java.util.Calendar.getInstance(timeZone).apply {
            timeInMillis = nowEpochMs
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_MONTH, -13)
        }
        val starts = LongArray(14) {
            day.timeInMillis.also { day.add(java.util.Calendar.DAY_OF_MONTH, 1) }
        }
        val counts = MutableList(14) { 0 }
        for (card in cards) {
            val created = card.createdAt?.toDate()?.time ?: continue
            if (created in starts.first()..nowEpochMs) counts[starts.indexOfLast { it <= created }]++
        }
        return counts
    }
}
