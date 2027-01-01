package com.example

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.preferences.core.*
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.domain.*
import com.example.ui.screens.*
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Timestamp
import java.io.File
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class FootprintCalendarAndNotesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val store = JournalAndGoalStore(app)
    private val memo = QuickMemo("m", "读书", MemoMood.CALM, createdAtMs = 10, updatedAtMs = 20)

    @Test
    fun backupAcceptsTitleOnlyAndPreservesLegacyShape() = runBlocking {
        val repo = LocalGuestQiFeiRepository(app)
        repo.ensureUserProfileInitialized("测试").getOrThrow()
        val manager = DataBackupSyncManager(app, repo, store, LocalPrivacySandbox(app))
        store.saveMemo(memo)
        val old = manager.exportBackupJson(manager.snapshot())
        val root = JSONObject(old)
        val row = root.getJSONArray("quickMemos").getJSONObject(0)
        assertFalse(row.has("title"))
        manager.importBackupJson(old, BackupRestoreMode.REPLACE)
        assertEquals(old, manager.exportBackupJson(manager.snapshot()))
        row.put("title", "明日计划").put("content", "").put("updatedAtMs", 21)
        for (mode in listOf(BackupRestoreMode.MERGE, BackupRestoreMode.REPLACE)) {
            manager.importBackupJson(root.toString(), mode)
            val exported = JSONObject(manager.exportBackupJson(manager.snapshot()))
            assertEquals("明日计划", exported.getJSONArray("quickMemos").getJSONObject(0).getString("title"))
            assertEquals(manager.snapshot().journal, JournalAndGoalStore(app).load())
            store.deleteMemo("m")
        }
        row.put("content", "正文")
        for (invalid in listOf(1, true, JSONObject.NULL)) {
            row.put("title", invalid)
            assertThrows(IllegalArgumentException::class.java) { parseBackup(root.toString(), "guest_local") }
        }
    }

    @Test
    fun checklistPreservesIndentAndLegacyPreview() {
        val text = "  # 周末\n  - [X] 买书\n- [ ] 跑步"
        assertEquals("周末", MemoChecklist.displayTitle(memo.copy(content = text)))
        assertEquals("  - [X] 买书\n- [ ] 跑步", MemoChecklist.previewBody(memo.copy(content = text)))
        assertEquals("买书", MemoChecklist.displayTitle(memo.copy(content = "\n  - [X] 买书")))
        assertEquals(text, MemoChecklist.previewBody(memo.copy(title = "计划", content = text)))
        assertEquals("  # 周末\n  - [ ] 买书\n- [ ] 跑步", MemoChecklist.toggleLine(text, 1))
        assertEquals(text, MemoChecklist.toggleLine(text, 3))
        assertEquals(text, MemoChecklist.toggleLine(text, 0))
        assertEquals("读书\n- [ ] ", MemoChecklist.insertPrefix("读书\n", "- [ ] "))
        assertEquals("读书\n## ", MemoChecklist.insertPrefix("读书", "## "))
        assertEquals("> ", MemoChecklist.insertPrefix("", "> "))
    }

    private val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 8, 0) }.timeInMillis
    private val insight = DailySleepInsight("2026-12-28", "23:30", "00:45", 75, true, 1200,
        listOf(AppUsageSummary("video", "抖音", 20, 0)), "22:00–23:30",
        listOf(AppUsageSummary("chat", "微信", 35, 0)), "睡前主要用微信聊天。", morning)
    private val card = CrystallizationCard(id = "fruit", title = "为什么会下雨", domain = "科学",
        ahaMoment = "水汽凝结", finalArticulation = "温度影响饱和度", tomorrowTeaser = "云为何不掉下来",
        createdAt = Timestamp(Date(morning)), unripeFruit = true)

    @Test
    fun sleepFlowIsOwnerScopedAndSkipsOneCorruptDate() = runBlocking {
        val prefs = PreferenceDataStoreFactory.create { File(app.filesDir, "footprint.preferences_pb") }
        val sandbox = LocalPrivacySandbox(app, "reader", prefs)
        val next = insight.copy(dateKey = "2026-12-29")
        sandbox.saveSleepInsight(insight)
        prefs.edit { it[stringPreferencesKey("account_reader:sleep_insight_2026-12-27")] = "{" }
        LocalPrivacySandbox(app, null, prefs).saveSleepInsight(insight.copy(dateKey = "2026-12-26"))
        sandbox.saveSleepInsight(next)
        assertEquals(mapOf(insight.dateKey to insight, next.dateKey to next), sandbox.observeSleepInsights().first())
    }

    @Test
    fun sleepNotesSurviveFreshAuditsAndOnlyAffectTheSelectedDateAndAccount() = runBlocking {
        val prefs = PreferenceDataStoreFactory.create { File(app.filesDir, "sleep_notes.preferences_pb") }
        val local = LocalPrivacySandbox(app, "reader", prefs)
        val guest = LocalPrivacySandbox(app, null, prefs)
        val other = LocalPrivacySandbox(app, "another", prefs)
        val date = insight.dateKey
        local.saveSleepInsight(insight)
        local.saveSleepNote(date, "  赶方案  ")
        local.saveSleepNote("2026-12-27", "字".repeat(201))
        guest.saveSleepNote(date, "游客备注")
        other.saveSleepNote(date, "另一个账号")
        val updated = insight.copy(lastActiveTimeLabel = "00:46", delayMinutes = 76)
        local.saveSleepInsight(updated)

        val reopened = LocalPrivacySandbox(app, "reader", prefs)
        assertEquals(mapOf(date to "赶方案", "2026-12-27" to "字".repeat(200)), reopened.observeSleepNotes().first())
        assertEquals(updated, reopened.sleepInsight(date).first())
        reopened.saveSleepNote(date, "加班到零点")
        assertEquals("加班到零点", local.observeSleepNotes().first()[date])
        reopened.saveSleepNote(date, "  \n ")
        assertEquals(setOf("2026-12-27"), local.observeSleepNotes().first().keys)
        assertEquals(updated, local.sleepInsight(date).first())
        local.restoreCheckIns(emptyMap(), BackupRestoreMode.REPLACE, mapOf(date to "恢复的备注"))
        assertEquals(mapOf(date to "恢复的备注"), reopened.observeSleepNotes().first())
        assertEquals(mapOf(date to "游客备注"), guest.observeSleepNotes().first())
        assertEquals(mapOf(date to "另一个账号"), other.observeSleepNotes().first())
    }

    @Test
    fun localDaysCombineHistoryAndCloudButKeepAllScoreChanges() {
        fun entry(id: String, delta: Int, reason: String, time: Long = morning) =
            ScoreLedgerEntry(id = id, delta = delta, reason = reason, createdAt = Timestamp(Date(time)))
        val entries = listOf(entry("read", 5, "契约守约打卡：阅读"), entry("early", 5, "早睡回溯守约：子时前收心早睡"),
            entry("lost", -3, "没跑步"), entry("slip", -4, "没读书"), entry("undo_slip", 4, "撤销"),
            entry("transfer_1", -1, "转账"), entry("extra", 3, "契约守约打卡：散步"),
            entry("undo_extra", -3, "撤销", morning + 86400000))
        val daily = memo.copy(createdAtMs = morning, updatedAtMs = morning + 86400000)
        val days = CalendarFootprintEngine.aggregate(listOf(HabitRule(id = "read", title = "阅读")),
            mapOf("read" to listOf(morning, morning + 1)), entries, listOf(card),
            listOf(daily, memo.copy(id = "other", createdAtMs = morning - 86400000)), mapOf(insight.dateKey to insight))
        val day = days.getValue("2026-12-28")
        assertEquals("2026-12-28", day.dateKey)
        assertEquals(listOf("阅读", "按时入睡"), day.completedHabits)
        assertEquals(listOf("没跑步"), day.missedItems)
        assertEquals(9, day.netScoreDelta)
        assertEquals(listOf(card), day.cards)
        assertEquals(listOf(daily), day.memos)
        assertEquals("微信（35分钟）", day.sleepInsight!!.preSleepApps.single().description)
        assertTrue(day.hasPositive && day.hasNotes && day.hasMissed && day.hasLedgerActivity)
        assertTrue(day.copy(missedItems = emptyList()).hasMissed)
        assertFalse(days.getValue("2026-12-29").hasMissed)
        assertEquals(-3, days.getValue("2026-12-29").netScoreDelta)
        assertFalse(days.containsKey("2026-12-30"))
        val onlyMemo = days.getValue("2026-12-27")
        assertTrue(onlyMemo.hasNotes)
        assertFalse(onlyMemo.hasPositive || onlyMemo.hasLedgerActivity || onlyMemo.hasMissed)
        assertEquals(CalendarMonthStats(2, 1, 2), CalendarFootprintEngine.monthStats(days, "2026-12"))
        assertEquals(CalendarMonthStats(0, 0, 0), CalendarFootprintEngine.monthStats(days, "2027-01"))
    }

    @Test
    fun leavingPaperEditorSavesTitleMoodAndTask() = runComposeUiTest {
        setContent { QiFeiTheme(ThemeState.DAMP_DARK) { MemoList(store, {}, {}) } }
        onNodeWithTag("memo_fab").performClick()
        onNodeWithTag("memo_save").assertIsNotEnabled()
        onNodeWithTag("memo_title").performTextInput("读书计划")
        onNodeWithTag("memo_content").performTextInput("先看目录")
        onNodeWithTag("memo_tool_todo").performClick()
        onNodeWithTag("memo_content").performTextInput("读第一章")
        onNodeWithTag("memo_tool_mood").performClick()
        onNodeWithTag("memo_mood_INSIGHT").performScrollTo().performClick()
        onNodeWithContentDescription("返回").performClick()
        waitUntil(timeoutMillis = 5000) { store.records.value.quickMemos.isNotEmpty() }
        val saved = runBlocking { JournalAndGoalStore(app).load().quickMemos.single() }
        assertEquals("读书计划", saved.title)
        assertEquals("先看目录\n- [ ] 读第一章", saved.content)
        assertEquals(MemoMood.INSIGHT, saved.mood)
        onNodeWithTag("memo_save").assertDoesNotExist()
    }

    @Test
    fun memoGridSwitchesColumnsAndChecksOriginalLineWithoutOpeningEditor() = runComposeUiTest {
        runBlocking {
            store.saveMemo(memo.copy(content = "计划\n- [ ] 读书"))
            store.saveMemo(memo.copy(id = "two", title = "回顾", tags = listOf("周日")))
        }
        setContent { QiFeiTheme { MemoList(store, {}, {}) } }
        val width = onNodeWithTag("memo_m").fetchSemanticsNode().boundsInRoot.width
        listOf("编辑", "置顶重要", "删除", "复制便签 Markdown", "分享便签").forEach {
            onNodeWithText(it).assertDoesNotExist()
        }
        onNodeWithTag("memo_layout_toggle").performClick()
        assertTrue(onNodeWithTag("memo_m").fetchSemanticsNode().boundsInRoot.width > width)
        onNodeWithTag("memo_task_m_1").performClick()
        waitUntil(timeoutMillis = 5000) { store.records.value.quickMemos.first().content == "计划\n- [x] 读书" }
        onNodeWithTag("memo_save").assertDoesNotExist()
        onNodeWithTag("memo_search").performTextReplacement("回顾")
        onNodeWithTag("memo_m").assertDoesNotExist()
        onNodeWithTag("memo_two").assertExists()
        onNodeWithTag("memo_search").performTextReplacement("周日")
        onNodeWithTag("memo_two").assertExists()
    }

    @Test
    fun readingPageOpensAndStartsNextQuestion() = runComposeUiTest {
        var started = ""
        setContent {
            QiFeiTheme(ThemeState.DAMP_DARK) {
                CrystalArchiveScreen(null, listOf(card), null, true, {}, {},
                    { domain, teaser -> started = domain + teaser }, {})
            }
        }
        onNodeWithTag("note_fruit").performScrollTo().performClick()
        onNode(isDialog()).assertExists()
        onNodeWithTag("copy_markdown_fruit").assertHasClickAction()
        onNodeWithText("核心顿悟").assertExists()
        onNodeWithText(card.finalArticulation).assertExists()
        onNodeWithText("沿此延伸开始思考").performScrollTo().performClick()
        assertEquals("科学云为何不掉下来", started)
        onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun weekOpensSelectedDayAndLinksToSleepNotesAndEditing() = runComposeUiTest {
        runBlocking { store.saveMemo(memo.copy(createdAtMs = morning)) }
        var practiced = ""
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(null, emptyList(), listOf(HabitRule(id = "read", title = "阅读")),
                    listOf(card), emptyList(), emptyList(), emptySet(), morning + 86400000, true,
                    {}, {}, {}, {}, {}, {}, { practiced = it.id }, {}, {}, journal = store,
                    habitHistory = mapOf("read" to listOf(morning)), sleepInsights = mapOf(insight.dateKey to insight))
            }
        }
        onNodeWithTag("week_2026-12-28").performClick()
        onNodeWithText("足迹日历").assertExists()
        onNodeWithText("12月28日 · 周一").assertExists()
        onNodeWithText("本月行动 1 天 · 思考 1 题 · 便签 1 条").assertExists()
        val positions = listOf("预计入睡 00:45 · 晚睡 1 小时 15 分钟", "熄灯后 · 抖音（20分钟）",
            "睡前 1.5 小时 · 22:00–23:30\n微信（35分钟）", insight.briefSummary).map {
            onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot().top
        }
        assertTrue(positions.zipWithNext().all { (first, second) -> first < second })
        onNodeWithText(insight.briefSummary).performScrollTo().assertIsDisplayed()
        onNodeWithText("微信（35分钟）", substring = true).assertExists()
        onNodeWithText("抖音（20分钟）", substring = true).assertExists()
        onNode(hasText("阅读") and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
        onNodeWithText("读书").performScrollTo().performClick()
        onNodeWithTag("memo_title").performTextInput("重读")
        onNodeWithTag("memo_save").performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("重读").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("下个月").performScrollTo().performClick()
        onNodeWithText("2027年1月").assertExists()
        onNodeWithText("回今天").performClick()
        onNodeWithText("这一天没有留下记录").assertExists()
        onNodeWithTag("calendar_2026-12-28").performClick()
        onNodeWithText(card.title).performScrollTo().performClick()
        onNodeWithText("重新练习").performScrollTo().performClick()
        assertEquals("fruit", practiced)
        onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun dismissingBlankAndUnchangedMemosDoesNotWriteAndPinMenuPersists() = runComposeUiTest {
        runBlocking { store.saveMemo(memo) }
        setContent { QiFeiTheme { MemoList(store, {}, {}) } }
        onNodeWithTag("memo_fab").performClick()
        onNodeWithContentDescription("返回").performClick()
        onNodeWithTag("memo_m").performClick()
        onNodeWithContentDescription("返回").performClick()
        waitForIdle()
        assertEquals(listOf(memo), store.records.value.quickMemos)
        onNodeWithContentDescription("更多操作").performClick()
        onNodeWithTag("copy_markdown_m").assertHasClickAction()
        onNodeWithTag("share_markdown_m").assertHasClickAction()
        onNodeWithText("删除").assertHasClickAction()
        onNode(hasText("置顶") and hasAnyAncestor(isPopup())).performClick()
        waitUntil(timeoutMillis = 5000) { store.records.value.quickMemos.single().pinned }
        onNodeWithContentDescription("已置顶").assertExists()
        onNodeWithTag("memo_m").performClick()
        onNodeWithTag("memo_tool_tag").performClick()
        onNodeWithTag("memo_tag_input").performTextInput("#学习 复盘")
        onNodeWithTag("memo_save").performClick()
        waitUntil(timeoutMillis = 5000) { store.records.value.quickMemos.single().tags.size == 2 }
        val saved = runBlocking { JournalAndGoalStore(app).load().quickMemos.single() }
        assertEquals(listOf("学习", "复盘"), saved.tags)
        assertTrue(saved.pinned)
    }

    @Test
    fun sleepEditorOpensOnReportsAndPastEmptyDaysButNotFutureDates() = runComposeUiTest {
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
                    emptySet(), morning + 86_400_000, true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    sleepInsights = mapOf(insight.dateKey to insight))
            }
        }
        onNodeWithTag("week_2026-12-28").performClick()
        onNodeWithText("点击添加备注，记录昨晚熬夜干了什么…").assertExists()
        onNodeWithTag("sleep_insight_card").performScrollTo().performClick()
        onNodeWithText("例如：赶方案、刷视频、看球赛…").assertExists()
        onNodeWithTag("sleep_note_input").performTextReplacement("字".repeat(201))
        onNodeWithTag("sleep_note_input").assertTextContains("字".repeat(200))
        onNodeWithText("取消").performClick()
        onNodeWithTag("sleep_note_input").assertDoesNotExist()
        onNodeWithTag("calendar_2026-12-27").performScrollTo().performClick()
        onNodeWithTag("sleep_insight_card").assertDoesNotExist()
        onNodeWithText("点击添加昨晚入睡/熬夜备注").assertExists()
        onNodeWithTag("sleep_note_entry").performScrollTo().performClick()
        onNodeWithTag("sleep_note_input").assertTextContains("")
        onNodeWithText("取消").performClick()
        onNodeWithText("回今天").performScrollTo().performClick()
        onNodeWithTag("sleep_note_entry").assertHasClickAction()
        onNodeWithTag("calendar_2026-12-30").performScrollTo().performClick()
        onNodeWithTag("sleep_note_entry").assertDoesNotExist()
        onNodeWithTag("sleep_insight_card").assertDoesNotExist()
    }

    @Test
    fun calendarSavesEditsAndDeletesSleepNotesWithoutLosingThemOnAnotherAudit() = runComposeUiTest {
        val local = LocalPrivacySandbox(app, "calendar")
        runBlocking { local.saveSleepInsight(insight) }
        val vm = QiFeiViewModel(app, null, LocalGuestQiFeiRepository(app), privacySandbox = local)
        try {
            setContent {
                QiFeiTheme {
                    TodayDashboardScreen(null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
                        emptySet(), morning, true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                        sleepInsights = vm.sleepInsights.collectAsState().value,
                        sleepNotes = vm.sleepNotes.collectAsState().value, onSaveSleepNote = vm::saveSleepNote)
                }
            }
            onNodeWithTag("today_open_calendar").performClick()
            waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("sleep_insight_card").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("sleep_insight_card").performScrollTo().performClick()
            onNodeWithTag("sleep_note_input").performTextReplacement("  赶方案  ")
            onNodeWithText("保存").performClick()
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("熬夜/入睡备注：赶方案").fetchSemanticsNodes().isNotEmpty() }
            runBlocking { local.saveSleepInsight(insight.copy(lastActiveTimeLabel = "00:47", delayMinutes = 77)) }
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("预计入睡 00:47 · 晚睡 1 小时 17 分钟").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("sleep_insight_card").performScrollTo().performClick()
            onNodeWithTag("sleep_note_input").assertTextContains("赶方案").performTextReplacement("看球赛")
            onNodeWithText("保存").performClick()
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("熬夜/入睡备注：看球赛").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("calendar_2026-12-27").performScrollTo().performClick()
            onNodeWithTag("sleep_note_entry").performScrollTo().performClick()
            onNodeWithTag("sleep_note_input").performTextReplacement("散步")
            onNodeWithText("保存").performClick()
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("熬夜/入睡备注：散步").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("这一天没有留下记录").assertDoesNotExist()
            val reopened = LocalPrivacySandbox(app, "calendar")
            assertEquals(mapOf("2026-12-27" to "散步", insight.dateKey to "看球赛"),
                runBlocking { reopened.observeSleepNotes().first() })
            onNodeWithText("回今天").performScrollTo().performClick()
            onNodeWithTag("sleep_insight_card").performScrollTo().performClick()
            onNodeWithTag("sleep_note_input").assertTextContains("看球赛").performTextClearance()
            onNodeWithText("保存").performClick()
            waitUntil(timeoutMillis = 5000) {
                onAllNodesWithText("点击添加备注，记录昨晚熬夜干了什么…").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(mapOf("2026-12-27" to "散步"), runBlocking { reopened.observeSleepNotes().first() })
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun calendarShowsAnEstimateOnlyWhenSustainedPhoneUseWasRecorded() = runComposeUiTest {
        val onTime = insight.copy(violated = false, lastActiveTimeLabel = "22:50", delayMinutes = 0,
            lateApps = emptyList(), lateActiveSeconds = 0)
        val quiet = onTime.copy(dateKey = "2026-12-27", lastActiveTimeLabel = null, preSleepApps = emptyList(),
            briefSummary = "按时达标（23:30 前无持续使用手机）")
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
                    emptySet(), morning, true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    sleepInsights = mapOf(onTime.dateKey to onTime, quiet.dateKey to quiet))
            }
        }
        onNodeWithTag("today_open_calendar").performClick()
        onNodeWithText("预计入睡 22:50 · 按时入睡").assertExists()
        onNodeWithTag("calendar_2026-12-27").performClick()
        onNodeWithText("目标前已放下手机 · 按时入睡").assertExists()
        onNodeWithText("预计入睡", substring = true).assertDoesNotExist()
    }

    @Test
    fun todayButtonAndPreviewLeadToMorningWithScore() = runComposeUiTest {
        val habit = HabitRule(id = "sleep", moduleType = HabitModuleType.EARLY_SLEEP.name, title = "按时入睡")
        val score = ScoreLedgerEntry(id = "late", delta = -5, reason = "早睡回溯违约：按时入睡",
            createdAt = Timestamp(Date(morning)))
        setContent {
            QiFeiTheme(ThemeState.DAMP_DARK) {
                TodayDashboardScreen(null, emptyList(), listOf(habit), emptyList(), emptyList(), emptyList(),
                    emptySet(), morning, true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    ledger = listOf(score), sleepInsights = mapOf(insight.dateKey to insight))
            }
        }
        onNodeWithTag("today_open_calendar").performClick()
        onNodeWithText("-5 分").assertExists()
        onNodeWithText("预计入睡 00:45 · 晚睡 1 小时 15 分钟").assertExists()
        onNodeWithContentDescription("关闭").performClick()
        onNodeWithTag("today_list").performScrollToNode(hasText(insight.briefSummary))
        onNodeWithText(insight.briefSummary).performClick()
        onNodeWithText("目标 23:30").assertExists()
    }
}
