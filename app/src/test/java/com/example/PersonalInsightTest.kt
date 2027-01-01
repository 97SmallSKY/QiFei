package com.example

import com.example.ai.*
import com.example.data.*
import com.example.domain.*
import com.google.firebase.Timestamp
import java.util.Calendar
import java.util.Date
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PersonalInsightTest {
    @Test
    fun bothInsightTasksReadFencedJsonAndKeepPartialSuggestionsClickable() {
        val raw = """先看记录
            ```json
            {"diagnosis":"睡前阅读太久","risks":["迟到"],"suggestions":[
              {"title":"把手机放到床外","actionType":"ADD_MEMO","actionPayload":{"memoTitle":"关灯","checklist":["放下手机"]}},
              {"summary":"少刷视频","actionType":"UNKNOWN"},
              "今晚提前熄灯"
            ]}
            ```"""
        for (task in listOf(AiTask.INSIGHT_ANALYSIS, AiTask.ACTION_PLAN)) {
            val json = WebAiResponseParser.parse(task, raw)
            assertEquals("睡前阅读太久", json.getString("diagnosis"))
            val answer = AiInsightReply.read(json)
            assertEquals(listOf("迟到"), answer.risks)
            assertEquals(3, answer.suggestions.size)
            assertEquals(AiSuggestionActionType.ADD_MEMO, answer.suggestions.first().actionType)
            assertEquals(listOf("放下手机"), answer.suggestions.first().actionPayload?.checklist)
            assertTrue(answer.suggestions.all { it.title.length <= 16 && it.followUpPrompt.isNotBlank() })
            assertEquals(AiSuggestionActionType.ADVICE_ONLY, answer.suggestions[1].actionType)
            val text = WebAiResponseParser.parse(task, "先定一个小目标，明天再复查。")
            assertTrue(text.getString("diagnosis").contains("小目标"))
            assertTrue(text.getJSONArray("suggestions").length() >= 3)
            val partial = WebAiResponseParser.parse(task, """{"planSteps":["今天练习"],"suggestions":[{},false]}""")
            assertTrue(partial.getString("diagnosis").isNotBlank())
            assertTrue(partial.getJSONArray("suggestions").length() in 3..6)
        }
    }

    @Test
    fun aFollowUpCannotReinsertUnselectedDataOrApplyInvalidChanges() {
        val raw = """{"diagnosis":"调整节奏","suggestions":[
            {"id":"1","title":"第一条建议超过规定的十六个汉字需要缩短","followUpPrompt":"请追问 {{睡眠记录}}",
                "actionType":"ADJUST_HABIT","actionPayload":{"habitName":"睡觉","sleepCutoff":"25:00"}},
            {"id":"1","title":"无效周期","actionType":"ADD_HABIT","actionPayload":{"habitName":"骑行",
                "periodType":"CUSTOM_DAYS","periodDays":1}},
            {"title":"调整","actionType":"ADJUST_HABIT","actionPayload":{"habitName":"阅读","timesPerPeriod":2}},
            "四","五","六","七"
        ]}"""
        val cards = AiInsightReply.read(WebAiResponseParser.parse(AiTask.ACTION_PLAN, raw)).suggestions
        assertEquals(6, cards.size)
        assertEquals(6, cards.map { it.id }.distinct().size)
        assertEquals(16, cards.first().title.length)
        assertTrue(cards.take(2).all { it.actionPayload == null && it.actionType == AiSuggestionActionType.ADVICE_ONLY })
        assertEquals("请追问\n{{习惯记录}}", cards.first().followUpTemplate("只发 {{习惯记录}}"))
        val habit = HabitRule(id = "one", title = "阅读", unit = "次/周", targetValue = 1, rewardPoints = 6)
        assertEquals(habit.copy(targetValue = 2), cards[2].proposedHabit(listOf(habit)))
        assertThrows(IllegalArgumentException::class.java) {
            cards[2].proposedHabit(listOf(habit, habit.copy(id = "two")))
        }
    }

    @Test
    fun overflowInTheLastMonthStillKeepsOlderStatisticsAndTheMostRecentDetails() {
        val memos = List(180) { index ->
            QuickMemo("m$index", "本月摘录" + "甲".repeat(170), MemoMood.CALM,
                createdAtMs = now - 86_400_000, updatedAtMs = now - 86_400_000)
        } + listOf(
            QuickMemo("old", "原文不应出现", MemoMood.CALM, createdAtMs = old, updatedAtMs = old),
            QuickMemo("today", "今天的内容", MemoMood.CALM, createdAtMs = now, updatedAtMs = now)
        )
        val sections = buildInsightSections(InsightTimeRange.ALL, GuestDataSnapshot(),
            journal = JournalSnapshot(memos), nowMs = now)
        val result = expandPrompt("{{便签与目标}}", sections)
        assertTrue(result.wasCompressed)
        assertTrue(result.text.length <= 28_000)
        assertTrue("今天的内容" in result.text)
        assertTrue("2026-10 便签1次" in result.text)
        assertFalse("原文不应出现" in result.text)
        assertEquals(result.text, result.sections.getValue(InsightPlaceholder.MEMOS_AND_GOALS).content)
    }

    private val now = Calendar.getInstance().apply { clear(); set(2027, 0, 1, 12, 0) }.timeInMillis
    private val today = Timestamp(Date(now))
    private val old = now - 90 * 86_400_000L

    @Test
    fun fiveSectionsUseLocalCalendarDatesAndExpandOnlyTokensInTheTemplate() {
        val data = GuestDataSnapshot(
            profile = UserProfile(ruleScore = 82, streakDays = 5),
            habits = listOf(HabitRule(id = "swim", title = "游泳", unit = "次/周", targetValue = 3)),
            ledger = listOf(ScoreLedgerEntry(delta = 2, reason = "读书奖励", createdAt = today),
                ScoreLedgerEntry(delta = -3, reason = "早期扣分", createdAt = Timestamp(Date(old)))),
            debts = listOf(PhysicalDebt(dueEpochMs = now - 86_400_000L),
                PhysicalDebt(status = DebtStatus.REDEEMED.name, createdAt = today)),
            sessions = listOf(SocraticSession(id = "s", promptTitle = "惯性", stuckPoint = "参照系",
                draftText = "速度变化", createdAt = today),
                SocraticSession(promptTitle = "光的折射", feynmanDraft = "光速随介质改变",
                    state = SocraticState.COMPLETED.name, createdAt = today)),
            cards = listOf(CrystallizationCard(title = "实验结论", createdAt = today)),
            reviews = listOf(DelayedReviewItem(topic = "复查动量", updatedAt = today))
        )
        val sleep = DailySleepInsight("2026-12-31", "23:30", "23:55", 25, true, 400,
            listOf(AppUsageSummary("app", "阅读器", 6, 40)), "", emptyList(), "", now)
        val journal = JournalSnapshot(
            listOf(QuickMemo("memo", "明天练习 {{睡眠记录}}", MemoMood.CALM, createdAtMs = now, updatedAtMs = now)),
            listOf(LongTermGoal("goal", "写作", "一周一篇", createdAtMs = old, updatedAtMs = now, reflections = listOf(
                SoftGoalReflection("r", "周末写完", ReflectionFeeling.STEADY, now),
                SoftGoalReflection("old", "过期反思", ReflectionFeeling.STEADY, old))))
        )
        val sections = buildInsightSections(InsightTimeRange.LAST_7_DAYS, data,
            checkIns = mapOf("swim" to listOf(now, now, now - 6 * 86_400_000 - 3_600_000, now - 7 * 86_400_000)),
            sleepInsights = mapOf(sleep.dateKey to sleep), sleepNotes = mapOf(sleep.dateKey to "跨年看书",
                "2027-01-01" to "只有备注", "2026-12-25" to "范围外"),
            journal = journal, focusSeconds = mapOf("s" to 155), nowMs = now)
        assertEquals(5, sections.size)
        sections.forEach { (_, section) ->
            assertTrue(section.itemCount > 0)
            assertEquals(section.content.length, section.charCount)
        }
        val expanded = expandPrompt(DEFAULT_INSIGHT_PROMPT, sections)
        assertFalse(expanded.wasCompressed)
        for (key in listOf("游泳", "每周 3 次", "2026-12-26", "23:55", "23:30", "25分钟", "阅读器",
            "跨年看书", "只有备注", "82", "5天", "读书奖励", "待还", "已还", "逾期1天", "惯性", "参照系",
            "速度变化", "2分35秒", "光的折射", "光速随介质改变", "已完成", "实验结论", "复查动量", "明天练习", "写作", "周末写完")) {
            assertTrue(key, key in expanded.text)
        }
        for (excluded in listOf("2026-12-25", "过期反思", "早期扣分", "范围外")) assertFalse(excluded in expanded.text)
        val memosOnly = expandPrompt("看 {{便签与目标}}", sections).text
        assertTrue("{{睡眠记录}}" in memosOnly)
        assertFalse("跨年看书" in memosOnly)
        assertEquals("单独提问", expandPrompt("单独提问", sections).text)
    }

    @Test
    fun allRecordsKeepRecentDetailsAndSummarizeOldMonthsOnlyWhenNeeded() {
        val memos = List(320) { i ->
            QuickMemo(i.toString(), "旧便签" + "甲乙丙丁".repeat(30), MemoMood.FOCUSED, createdAtMs = old, updatedAtMs = old)
        } + QuickMemo("new", "近期明细", MemoMood.IMPORTANT, createdAtMs = now, updatedAtMs = now)
        val sections = buildInsightSections(InsightTimeRange.ALL, GuestDataSnapshot(),
            journal = JournalSnapshot(memos), nowMs = now)
        val full = expandPrompt("{{便签与目标}}", sections, maxChars = 100_000)
        assertTrue("旧便签" in full.text)
        assertFalse(full.wasCompressed)
        val small = expandPrompt("{{睡眠记录}}", sections)
        assertFalse(small.wasCompressed)
        val prompt = expandPrompt(DEFAULT_INSIGHT_PROMPT, sections)
        assertTrue(prompt.wasCompressed)
        assertTrue(prompt.text.length <= 28_000)
        assertTrue("月" in prompt.compressionNote)
        assertTrue("2026-10" in prompt.text && "320" in prompt.text)
        assertTrue("近期明细" in prompt.text)
        assertFalse("旧便签" in prompt.text)
        assertTrue(prompt.sections.getValue(InsightPlaceholder.MEMOS_AND_GOALS).content in prompt.text)
        val tiny = expandPrompt("{{便签与目标}} {{便签与目标}} {{习惯记录}}", sections, 72)
        assertTrue(tiny.text.length <= 72)
    }
}
