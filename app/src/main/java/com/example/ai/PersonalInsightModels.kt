package com.example.ai

import com.example.data.DailySleepInsight
import com.example.data.GuestDataSnapshot
import com.example.data.JournalSnapshot
import com.example.data.stripMediaAndMarkdownForPlainText
import com.example.domain.*
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class InsightTimeRange(val label: String, val days: Int?) {
    LAST_7_DAYS("最近 7 天", 7), LAST_30_DAYS("最近 30 天", 30), ALL("全部记录", null)
}

enum class InsightPlaceholder(val token: String, val label: String) {
    HABITS("{{习惯记录}}", "习惯记录"),
    SLEEP("{{睡眠记录}}", "睡眠记录"),
    SCORE_AND_DEBTS("{{自律分与补打卡}}", "自律分与补打卡"),
    THINKING("{{思考记录}}", "思考记录"),
    MEMOS_AND_GOALS("{{便签与目标}}", "便签与目标")
}

const val DEFAULT_INSIGHT_PROMPT = """请根据记录先分析核心问题和亮点，指出风险，再给出 3～6 条具体可执行的待选建议。注明依据，缺少记录时请直说。
{{习惯记录}}
{{睡眠记录}}
{{自律分与补打卡}}
{{思考记录}}
{{便签与目标}}"""

data class InsightSection(val itemCount: Int, val content: String, internal val monthlyContent: String? = null) {
    val charCount get() = content.length
}

data class ExpandedPrompt(
    val text: String, val sections: Map<InsightPlaceholder, InsightSection>,
    val wasCompressed: Boolean = false, val compressionNote: String = ""
)

fun buildInsightSections(
    range: InsightTimeRange, data: GuestDataSnapshot,
    checkIns: Map<String, List<Long>> = emptyMap(),
    sleepInsights: Map<String, DailySleepInsight> = emptyMap(),
    sleepNotes: Map<String, String> = emptyMap(), journal: JournalSnapshot = JournalSnapshot(),
    focusSeconds: Map<String, Int> = emptyMap(), nowMs: Long = System.currentTimeMillis()
): Map<InsightPlaceholder, InsightSection> {
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun date(ms: Long?) = ms?.let { formatter.format(Date(it)) }.orEmpty()
    fun firstDay(days: Int) = date(Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DATE, 1 - days)
    }.timeInMillis)
    val today = date(nowMs)
    val from = range.days?.let(::firstDay).orEmpty()
    val recent = firstDay(30)
    fun String.excerpt() = stripMediaAndMarkdownForPlainText(this).trim().replace('\n', ' ').take(180)

    // 只组装可见业务字段。按日期保留原始明细，同时给“全部记录”准备旧月份统计。
    data class Row(val day: String, val kind: String, val text: String, val count: Int)
    return InsightPlaceholder.entries.associateWith { placeholder ->
        val current = mutableListOf<String>()
        val rows = mutableListOf<Row>()
        fun record(day: String, kind: String, text: String, count: Int = 1) {
            if (day in from..today) rows.add(Row(day, kind, "${day.ifEmpty { "日期未知" }} $text", count))
        }
        when (placeholder) {
            InsightPlaceholder.HABITS -> for (habit in data.habits) {
                val status = when (habit.resolvedStatus()) {
                    HabitStatus.ACTIVE -> "使用中"
                    HabitStatus.BENCH_POOL -> "候补"
                    HabitStatus.DORMANT -> "暂停"
                }
                val times = checkIns[habit.id].orEmpty().filter { it <= nowMs }.map(::date).filter { it >= from }
                val cutoff = if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP)
                    "，目标 %02d:%02d".format(Locale.US, habit.sleepCutoffHour, habit.sleepCutoffMinute) else ""
                current += "${habit.title}（$status）${HabitCadence.fromHabit(habit).formatSummary()}$cutoff，" +
                    "奖励${habit.rewardPoints}分，扣${habit.penaltyPoints}分，打卡${times.size}次"
                times.groupingBy { it }.eachCount().forEach { (day, n) ->
                    record(day, "${habit.title}打卡", "${habit.title} × $n", n)
                }
            }
            InsightPlaceholder.SLEEP -> for (day in sleepInsights.keys + sleepNotes.keys) {
                val sleep = sleepInsights[day]
                val text = buildString {
                    if (sleep != null) {
                        append("预计入睡 ${sleep.lastActiveTimeLabel ?: "未知"}，目标 ${sleep.cutoffLabel}，晚睡${sleep.delayMinutes}分钟")
                        val apps = sleep.lateApps.ifEmpty { sleep.preSleepApps }
                        if (apps.isNotEmpty()) append("，主要应用 " + apps.joinToString("、") { it.description })
                    }
                    sleepNotes[day]?.let { append(" 备注 $it") }
                }
                val kind = when (sleep?.violated) { true -> "晚睡"; false -> "达标"; null -> "备注" }
                record(day, kind, text)
            }
            InsightPlaceholder.SCORE_AND_DEBTS -> {
                data.profile?.let { current += "自律分 ${it.ruleScore}，连胜${it.streakDays}天" }
                for (entry in data.ledger) {
                    val delta = if (entry.delta >= 0) "+${entry.delta}" else entry.delta.toString()
                    record(date(entry.createdAt?.toDate()?.time), if (entry.delta >= 0) "加分" else "扣分",
                        "${entry.reason} $delta 分，余额${entry.scoreAfter}")
                }
                for (debt in data.debts) {
                    val paid = debt.resolvedStatus() == DebtStatus.REDEEMED
                    val status = if (paid) "已还" else "待还"
                    val origin = debt.createdAt?.toDate()?.time ?: (debt.dueEpochMs - 48L * 3_600_000L).takeIf { it > 0 }
                    val at = if (paid) debt.updatedAt?.toDate()?.time ?: origin else nowMs
                    val name = when (debt.resolvedExerciseType()) {
                        ExerciseType.SQUATS -> "深蹲"
                        ExerciseType.PUSHUPS -> "俯卧撑"
                        ExerciseType.PLANK_SECONDS -> "平板支撑（秒）"
                    }
                    val days = debt.overdueDays(at ?: 0L)
                    record(date(origin), status, "$status $name ${debt.completedAmount}/${debt.totalRequired(at ?: 0L)}，逾期${days}天")
                }
            }
            InsightPlaceholder.THINKING -> {
                for (session in data.sessions) {
                    val status = if (session.resolvedState() == SocraticState.COMPLETED) "已完成" else "进行中"
                    val seconds = focusSeconds[session.id] ?: session.cloudFocusSeconds
                    val summary = buildString {
                        append("$status ${session.promptTitle}，专注${seconds / 60}分${seconds % 60}秒")
                        if (session.stuckPoint.isNotBlank()) append("，卡点 ${session.stuckPoint.excerpt()}")
                        if (session.draftText.isNotBlank()) append("，草稿 ${session.draftText.excerpt()}")
                        if (session.feynmanDraft.isNotBlank()) append("，复述草稿 ${session.feynmanDraft.excerpt()}")
                    }
                    record(date((session.updatedAt ?: session.createdAt)?.toDate()?.time), status, summary)
                }
                for (card in data.cards) record(date((card.updatedAt ?: card.createdAt)?.toDate()?.time), "知识卡",
                    "知识卡 ${card.title} · ${card.ahaMoment.ifBlank { card.finalArticulation }.excerpt()}")
                for (review in data.reviews) {
                    val status = when (review.resolvedStatus()) {
                        ReviewStatus.PASSED -> "通过"
                        ReviewStatus.FAILED -> "未通过"
                        ReviewStatus.WAITING -> "待解锁"
                        ReviewStatus.READY -> "待复查"
                    }
                    record(date((review.updatedAt ?: review.createdAt)?.toDate()?.time), "复查$status",
                        "复查 ${review.topic}（$status）${review.aiFeedback.excerpt()}")
                }
            }
            InsightPlaceholder.MEMOS_AND_GOALS -> {
                for (memo in journal.quickMemos) record(date(memo.updatedAtMs), "便签",
                    "便签 ${memo.title} ${memo.content.excerpt()}")
                for (goal in journal.longTermGoals) {
                    val status = if (goal.archived) "已归档" else goal.stage.label
                    record(date(goal.updatedAtMs), "目标", "目标 ${goal.title}（$status）${goal.vision.excerpt()}")
                    for (reflection in goal.reflections) record(date(reflection.createdAtMs), "反思",
                        "${goal.title} · ${reflection.feeling.label} ${reflection.note.excerpt()}")
                }
            }
        }
        rows.sortByDescending { it.day }
        val header = "【${placeholder.label} · ${range.label}】"
        val details = current + rows.map { it.text }
        val content = (listOf(header) + details.ifEmpty { listOf("暂无记录") }).joinToString("\n")
        val monthly = if (range == InsightTimeRange.ALL && rows.any { it.day < recent }) {
            val months = rows.filter { it.day < recent }.groupBy { it.day.take(7).ifEmpty { "日期未知" } }
            val summaries = months.map { (month, items) ->
                val counts = items.groupBy { it.kind }.map { (kind, group) -> "$kind${group.sumOf { it.count }}次" }
                "$month ${counts.joinToString("，")}"
            }
            // 近期明细本身超过上限时，仍能读到月份统计与最近的记录。
            val recentDetails = rows.filter { it.day >= recent }.map { it.text }
            (listOf(header) + current + "更早记录按月汇总" + summaries +
                "最近 30 天明细" + recentDetails.ifEmpty { listOf("暂无记录") }).joinToString("\n")
        } else null
        InsightSection(current.size + rows.sumOf { it.count }, content, monthly)
    }
}

internal val insightTokenPattern = Regex(InsightPlaceholder.entries.joinToString("|") { Regex.escape(it.token) })

fun expandPrompt(
    template: String, sections: Map<InsightPlaceholder, InsightSection>, maxChars: Int = 28_000
): ExpandedPrompt {
    val tokens = sections.keys.associateBy { it.token }
    val counts = insightTokenPattern.findAll(template).mapNotNull { tokens[it.value] }.groupingBy { it }.eachCount()
    val baseLength = template.length - counts.entries.sumOf { (token, n) -> token.token.length * n }
    val total = baseLength + counts.entries.sumOf { (token, n) -> sections.getValue(token).charCount.toLong() * n }
    val selected = sections.toMutableMap()
    var note = ""
    if (total > maxChars) {
        for (key in counts.keys) {
            val section = sections.getValue(key)
            if (section.monthlyContent != null) {
                selected[key] = section.copy(content = section.monthlyContent)
                note = "已保留最近 30 天明细，更早记录按月汇总"
            }
        }
        // 近期明细本身过长时，短段优先完整保留，剩余字数按占位符出现次数均分。
        var budget = (maxChars - baseLength).coerceAtLeast(0)
        var slots = counts.values.sum()
        for (key in counts.keys.sortedBy { selected.getValue(it).charCount }) {
            val section = selected.getValue(key)
            val limit = budget / slots
            if (section.charCount > limit) {
                val excerpt = if (limit == 0) "" else section.content.take(limit - 1) + "…"
                selected[key] = section.copy(content = excerpt)
                note = if (note.isEmpty()) "内容过长，已截取近期明细" else "更早记录按月汇总，超长明细已截取"
            }
            val n = counts.getValue(key)
            budget -= selected.getValue(key).charCount * n
            slots -= n
        }
        if (baseLength > maxChars) note = "提示词超过 ${maxChars} 字，已截取"
    }
    val text = insightTokenPattern.replace(template) { match ->
        tokens[match.value]?.let { selected.getValue(it).content } ?: match.value
    }.take(maxChars)
    return ExpandedPrompt(text, selected, total > maxChars, note)
}

enum class AiSuggestionActionType { ADD_HABIT, ADJUST_HABIT, ADD_GOAL, ADD_MEMO, ADVICE_ONLY }

data class AiSuggestionPayload(
    val habitName: String = "", val periodType: HabitPeriodType? = null, val periodDays: Int? = null,
    val timesPerPeriod: Int? = null, val rewardPoints: Int? = null, val penaltyPoints: Int? = null,
    val sleepCutoff: String = "", val goalTitle: String = "", val goalDescription: String = "",
    val memoTitle: String = "", val checklist: List<String> = emptyList()
) {
    internal fun json() = JSONObject().put("habitName", habitName).put("periodType", periodType?.name)
        .put("periodDays", periodDays).put("timesPerPeriod", timesPerPeriod)
        .put("rewardPoints", rewardPoints).put("penaltyPoints", penaltyPoints).put("sleepCutoff", sleepCutoff)
        .put("goalTitle", goalTitle).put("goalDescription", goalDescription)
        .put("memoTitle", memoTitle).put("checklist", JSONArray(checklist))

    companion object {
        // 只接受启悱支持的变更字段。缺少目标、时间无效或分值越界时保留追问，隐藏应用按钮。
        internal fun read(type: AiSuggestionActionType, json: JSONObject): AiSuggestionPayload? = with(json) {
            fun number(key: String) = if (isNull(key)) null else get(key).toString().toIntOrNull() ?: -1
            val period = HabitPeriodType.entries.find { it.name == text("periodType") }
            val days = if (period == HabitPeriodType.CUSTOM_DAYS) number("periodDays") else null
            val value = AiSuggestionPayload(text("habitName"), period, days,
                number("timesPerPeriod"), number("rewardPoints"), number("penaltyPoints"),
                text("sleepCutoff"), text("goalTitle"), text("goalDescription"), text("memoTitle"), strings("checklist"))
            val valid = when (type) {
                AiSuggestionActionType.ADD_GOAL -> value.goalTitle.isNotBlank()
                AiSuggestionActionType.ADD_MEMO -> value.memoTitle.isNotBlank() && value.checklist.isNotEmpty()
                AiSuggestionActionType.ADVICE_ONLY -> false
                AiSuggestionActionType.ADD_HABIT, AiSuggestionActionType.ADJUST_HABIT -> with(value) {
                    habitName.length in 1..80 && (text("periodType").isEmpty() || period != null) &&
                        (period != HabitPeriodType.CUSTOM_DAYS || periodDays in 2..365) &&
                        (timesPerPeriod == null || timesPerPeriod in 1..100000) &&
                        (rewardPoints == null || rewardPoints in 1..50) && (penaltyPoints == null || penaltyPoints in 1..50) &&
                        (sleepCutoff.isEmpty() || sleepCutoff.matches(Regex("""(?:[01]\d|2[0-3]):[0-5]\d"""))) &&
                        (type == AiSuggestionActionType.ADD_HABIT || period != null || timesPerPeriod != null ||
                            rewardPoints != null || penaltyPoints != null || sleepCutoff.isNotEmpty())
                }
            }
            value.takeIf { valid }
        }
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String).orEmpty().trim()

private fun JSONObject.strings(key: String): List<String> {
    val values = optJSONArray(key) ?: return listOf(text(key)).filter(String::isNotEmpty)
    return (0 until values.length()).mapNotNull { (values.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
}

data class AiSuggestionCard(
    val id: String, val title: String, val summary: String, val followUpPrompt: String,
    val actionType: AiSuggestionActionType = AiSuggestionActionType.ADVICE_ONLY,
    val actionPayload: AiSuggestionPayload? = null
) {
    internal fun json() = JSONObject().put("id", id).put("title", title).put("summary", summary)
        .put("followUpPrompt", followUpPrompt).put("actionType", actionType.name).put("actionPayload", actionPayload?.json())
}

data class AiInsightReply(
    val diagnosis: String, val highlights: List<String> = emptyList(), val risks: List<String> = emptyList(),
    val planSteps: List<String> = emptyList(), val suggestions: List<AiSuggestionCard> = emptyList()
) {
    fun report() = buildString {
        append("综合诊断\n$diagnosis")
        for ((name, items) in listOf("亮点" to highlights, "风险" to risks, "分步计划" to planSteps)) {
            if (items.isEmpty()) continue
            append("\n\n$name")
            items.forEachIndexed { index, item -> append("\n${index + 1}. $item") }
        }
    }

    internal fun json() = JSONObject().put("diagnosis", diagnosis).put("highlights", JSONArray(highlights))
        .put("risks", JSONArray(risks)).put("planSteps", JSONArray(planSteps))
        .put("suggestions", JSONArray(suggestions.map { it.json() }))

    companion object {
        fun read(json: JSONObject, completeSuggestions: Boolean = false): AiInsightReply {
            val items = json.optJSONArray("suggestions") ?: JSONArray()
            val cards = mutableListOf<AiSuggestionCard>()
            for (i in 0 until items.length()) {
                val item = when (val raw = items.opt(i)) {
                    is JSONObject -> raw
                    is String -> JSONObject().put("title", raw)
                    else -> continue
                }
                val summary = item.text("summary")
                val followUp = item.text("followUpPrompt")
                val title = item.text("title").ifBlank { summary }.ifBlank { followUp }.take(16)
                if (title.isBlank()) continue
                val type = AiSuggestionActionType.entries.find { it.name == item.text("actionType") }
                    ?: AiSuggestionActionType.ADVICE_ONLY
                val payload = item.optJSONObject("actionPayload")?.let { AiSuggestionPayload.read(type, it) }
                val id = item.text("id").takeUnless { id -> id.isBlank() || cards.any { it.id == id } }
                    ?: UUID.randomUUID().toString()
                cards += AiSuggestionCard(id, title, summary, followUp.ifBlank { "请把「$title」细化为执行计划。$summary" },
                    if (payload == null) AiSuggestionActionType.ADVICE_ONLY else type, payload)
                if (cards.size == 6) break
            }
            val highlights = json.strings("highlights")
            val risks = json.strings("risks")
            val steps = json.strings("planSteps")
            val diagnosis = json.text("diagnosis").ifBlank {
                (highlights + risks + steps).firstOrNull() ?: cards.firstOrNull()?.title ?: "未提供综合诊断，请补充信息后再试。"
            }
            if (completeSuggestions && cards.size < 3) {
                val followUps = listOf("拆解第一步" to "把第一步拆成今天能完成的小任务",
                    "预判阻碍" to "指出最容易中断的环节，给出应对办法", "安排复查" to "制定一周后的复查标准和时间")
                for ((title, prompt) in followUps) {
                    if (cards.none { it.title == title }) {
                        cards += AiSuggestionCard(UUID.randomUUID().toString(), title, "快捷追问", prompt)
                    }
                    if (cards.size >= 3) break
                }
            }
            return AiInsightReply(diagnosis, highlights, risks, steps, cards)
        }
    }
}

data class AiInsightTurn(
    val displayLabel: String, val reply: AiInsightReply,
    val range: InsightTimeRange = InsightTimeRange.LAST_30_DAYS
)

data class AiInsightHistoryEntry(
    val id: String, val createdAtMs: Long, val range: InsightTimeRange, val turns: List<AiInsightTurn>,
    val appliedSuggestionIds: Set<String> = emptySet()
) {
    internal fun json() = JSONObject().put("id", id).put("createdAtMs", createdAtMs).put("range", range.name)
        .put("turns", JSONArray(turns.map { turn ->
            JSONObject().put("displayLabel", turn.displayLabel).put("range", turn.range.name).put("reply", turn.reply.json())
        })).put("appliedSuggestionIds", JSONArray(appliedSuggestionIds))

    companion object {
        const val LIMIT = 20

        internal fun readAll(items: JSONArray): List<AiInsightHistoryEntry> {
            require(items.length() <= LIMIT)
            val ids = mutableSetOf<String>()
            return List(items.length()) { index ->
                val item = items.getJSONObject(index)
                val id = item.getString("id")
                val created = item.getLong("createdAtMs")
                require(id.isNotBlank() && ids.add(id) && created >= 0)
                val messages = item.getJSONArray("turns")
                val turns = List(messages.length()) { i ->
                    val turn = messages.getJSONObject(i)
                    AiInsightTurn(turn.getString("displayLabel"), AiInsightReply.read(turn.getJSONObject("reply")),
                        InsightTimeRange.valueOf(turn.getString("range")))
                }
                val applied = item.getJSONArray("appliedSuggestionIds")
                AiInsightHistoryEntry(id, created, InsightTimeRange.valueOf(item.getString("range")), turns,
                    List(applied.length(), applied::getString).toSet())
            }
        }
    }
}

internal fun List<AiInsightHistoryEntry>.recentInsights() =
    distinctBy { it.id }.sortedByDescending { it.createdAtMs }.take(AiInsightHistoryEntry.LIMIT)

private val initialInsightCards = listOf(
    AiSuggestionCard("overview", "综合复盘并给建议", "找出亮点和瓶颈", "请综合复盘并提出可执行的建议。"),
    AiSuggestionCard("sleep", "诊断近期熬夜原因", "结合睡前应用和备注", "请根据睡眠记录诊断近期熬夜原因，给出改进建议。"),
    AiSuggestionCard("week", "制定下周习惯计划", "按天安排具体行动", "请根据习惯完成情况制定下周习惯计划。")
)

data class AiInsightUiState(
    val entry: AiInsightHistoryEntry? = null, val loading: Boolean = false, val pendingLabel: String? = null,
    val error: String? = null, val notice: String? = null
) {
    val turns get() = entry?.turns.orEmpty()
    val suggestions get() = turns.lastOrNull()?.reply?.suggestions?.takeIf { it.isNotEmpty() } ?: initialInsightCards
}

// 追问只能携带用户保留的占位符，不执行模型在建议里自行拼入的占位符。
internal fun AiSuggestionCard.followUpTemplate(editor: String): String {
    val selected = InsightPlaceholder.entries.filter { it.token in editor }
    return (listOf(insightTokenPattern.replace(followUpPrompt, "").trim()) + selected.map { it.token }).joinToString("\n")
}

internal fun AiInsightUiState.expandMessage(
    template: String, range: InsightTimeRange, sections: Map<InsightPlaceholder, InsightSection>
): ExpandedPrompt {
    val context = buildString {
        append("时间范围 ${range.label}\n")
        turns.lastOrNull()?.let {
            append("上一轮提问 ${it.displayLabel}\n上一轮报告\n${it.reply.report().take(1600)}\n本轮提问\n")
        }
    }
    val expanded = expandPrompt(template, sections, 28_000 - context.length)
    return expanded.copy(text = context + expanded.text)
}

// 确认页和写入使用同一组值。调整时不改变习惯类型、打卡记录、提醒或未指定的字段。
internal fun AiSuggestionCard.proposedHabit(habits: List<HabitRule>): HabitRule {
    val payload = requireNotNull(actionPayload)
    val newHabit = actionType == AiSuggestionActionType.ADD_HABIT
    val sameName = habits.filter { it.title == payload.habitName }
    val base = if (newHabit) {
        require(sameName.isEmpty()) { "已有同名习惯，请改为调整原习惯。" }
        val status = if (habits.count { it.resolvedStatus() == HabitStatus.ACTIVE } >= 3)
            HabitStatus.BENCH_POOL else HabitStatus.ACTIVE
        val module = if (payload.sleepCutoff.isEmpty()) HabitModuleType.DEEP_THINKING else HabitModuleType.EARLY_SLEEP
        HabitRule(title = payload.habitName, domain = "自律契约", status = status.name,
            moduleType = module.name, rewardPoints = 3)
    } else requireNotNull(sameName.singleOrNull()) { "找不到唯一同名习惯，请核对名称。" }
    require(payload.sleepCutoff.isEmpty() || base.resolvedModuleType() == HabitModuleType.EARLY_SLEEP) {
        "只有早睡习惯可以调整熄灯时间。"
    }
    val original = HabitCadence.fromHabit(base)
    val cadence = original.copy(periodType = payload.periodType ?: original.periodType,
        periodDays = payload.periodDays ?: original.periodDays, timesPerPeriod = payload.timesPerPeriod ?: original.timesPerPeriod)
    val changeCadence = newHabit || cadence != original
    return base.copy(
        targetValue = if (changeCadence) cadence.timesPerPeriod else base.targetValue,
        unit = if (changeCadence) cadence.encodeUnit() else base.unit,
        targetDesc = if (newHabit) cadence.formatSummary() else base.targetDesc,
        rewardPoints = payload.rewardPoints ?: base.rewardPoints, penaltyPoints = payload.penaltyPoints ?: base.penaltyPoints,
        sleepCutoffHour = payload.sleepCutoff.substringBefore(':').toIntOrNull() ?: base.sleepCutoffHour,
        sleepCutoffMinute = payload.sleepCutoff.substringAfter(':').toIntOrNull() ?: base.sleepCutoffMinute
    )
}
