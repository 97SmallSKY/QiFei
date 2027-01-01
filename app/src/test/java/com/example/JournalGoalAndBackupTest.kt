package com.example

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.example.ai.*
import com.example.data.*
import com.example.domain.*
import com.example.notify.ReminderSettings
import com.example.notify.ReminderSettingsStore
import com.example.ui.screens.*
import com.example.ui.theme.QiFeiTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class JournalGoalAndBackupTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val repo = LocalGuestQiFeiRepository(app)
    private val journal = JournalAndGoalStore(app)
    private val sandbox = LocalPrivacySandbox(app)
    private val backup = DataBackupSyncManager(app, repo, journal, sandbox)
    private val memo = QuickMemo("idea", "先做一个小实验", MemoMood.INSIGHT, tags = listOf("学习"), createdAtMs = 1, updatedAtMs = 1)
    private val goal = LongTermGoal("read", "阅读", "理解作者", createdAtMs = 1, updatedAtMs = 1)

    @Test
    fun insightBackupsKeepGuestAndAccountSeparateMergeNewestTwentyAndRestoreLegacy() = runBlocking {
        val original = backup.snapshot()
        val legacy = original.json()
        assertFalse(legacy.has("aiInsightPrompt"))
        assertFalse(legacy.has("aiInsightHistory"))
        assertEquals(original, parseBackup(legacy.toString(), "guest_local"))
        val card = AiSuggestionCard("memo", "制定清单", "每天一件", "展开说明", AiSuggestionActionType.ADD_MEMO,
            AiSuggestionPayload(memoTitle = "周计划", checklist = listOf("阅读", "运动")))
        val turn = AiInsightTurn("综合复盘", AiInsightReply("锻炼较少", suggestions = listOf(card)))
        fun entry(i: Int) = AiInsightHistoryEntry("id$i", i.toLong(), InsightTimeRange.LAST_7_DAYS,
            listOf(turn), setOf("memo"))
        val account = LocalPrivacySandbox(app, "another")
        account.saveAiInsightPrompt("账号模板")
        account.saveAiInsightEntry(entry(44))
        sandbox.saveAiInsightPrompt("本机提示 {{习惯记录}}")
        for (index in 1..22) sandbox.saveAiInsightEntry(entry(index))
        val local = backup.snapshot()
        assertEquals((22 downTo 3).map(::entry), local.aiInsightHistory)
        assertEquals("本机提示 {{习惯记录}}", local.aiInsightPrompt)
        assertEquals(local, parseBackup(backup.exportBackupJson(local), "guest_local"))
        val remote = original.copy(aiInsightPrompt = "远程提示", aiInsightHistory = listOf(entry(23), entry(22)))
        backup.importBackupJson(remote.json().toString(), BackupRestoreMode.MERGE)
        assertEquals(local.copy(aiInsightHistory = (23 downTo 4).map(::entry)), backup.snapshot())
        backup.importBackupJson(remote.json().toString(), BackupRestoreMode.REPLACE)
        assertEquals(remote, backup.snapshot())
        val bad = remote.json()
        bad.getJSONArray("aiInsightHistory").getJSONObject(0).getJSONArray("turns")
            .getJSONObject(0).getJSONObject("reply").getJSONArray("suggestions")
            .getJSONObject(0).getJSONObject("actionPayload").put("apiKey", "not-an-allowed-field")
        assertThrows(IllegalArgumentException::class.java) { parseBackup(bad.toString(), "guest_local") }
        backup.importBackupJson(legacy.toString(), BackupRestoreMode.MERGE)
        assertEquals(remote, backup.snapshot())
        backup.importBackupJson(legacy.toString(), BackupRestoreMode.REPLACE)
        assertEquals(original, backup.snapshot())
        assertEquals("账号模板", account.aiInsightPrompt.first())
        assertEquals(listOf(entry(44)), account.aiInsightHistory.first())
    }

    @Test
    fun optionalSleepNotesMergeByDateAndKeepOldBackupsStrict() = runBlocking {
        val old = backup.snapshot().json()
        assertFalse(old.has("sleepNotes"))
        val original = parseBackup(old.toString(), "guest_local")
        val local = parseBackup(original.json().put("sleepNotes", JSONObject()
            .put("2026-12-27", "复盘").put("2026-12-28", "本机改过")).toString(), "guest_local")
        val server = original.json().put("serverSyncedAt", "2026-12-31T06:45:00Z")
            .put("sleepNotes", JSONObject().put("2026-12-28", "旧备注").put("2026-12-29", "看球赛"))
        val remote = parseBackup(server.toString(), "guest_local")
        val combined = local.restoredWith(remote, BackupRestoreMode.MERGE).json().getJSONObject("sleepNotes")
        assertEquals(3, combined.length())
        assertEquals("复盘", combined.getString("2026-12-27"))
        assertEquals("本机改过", combined.getString("2026-12-28"))
        assertEquals("看球赛", combined.getString("2026-12-29"))
        assertEquals(remote, local.restoredWith(remote, BackupRestoreMode.REPLACE))
        assertEquals(local, local.restoredWith(original, BackupRestoreMode.MERGE))
        assertEquals(original, local.restoredWith(original, BackupRestoreMode.REPLACE))
        assertEquals(original, parseBackup(old.put("sleepNotes", JSONObject()).toString(), "guest_local"))
        for (invalid in listOf("文本", JSONObject.NULL, JSONObject().put("2026-12-28", 123),
            JSONObject().put("2026-12-28", "长".repeat(201)), JSONObject().put("2026-02-30", "无效日期"),
            JSONObject().put("unknown", "无效字段"))) {
            val raw = server.put("sleepNotes", invalid).toString()
            assertThrows(IllegalArgumentException::class.java) { parseBackup(raw, "guest_local") }
        }
    }

    @Test
    fun restoredSleepNotesPersistWithoutChangingSessionsHabitsOrJournals() = runBlocking {
        repo.createSession(SocraticSession(promptTitle = "已写的标题", draftText = "已有草稿",
            stuckPoint = "卡点", hintL1 = "已得提示", state = "HINT_L1")).getOrThrow()
        val habit = repo.observeHabits().first().first()
        repo.updateHabit(habit.id, mapOf("rewardPoints" to 11, "penaltyPoints" to 17)).getOrThrow()
        sandbox.appendHabitCheckIn(habit.id, 12345L)
        journal.saveMemo(memo)
        journal.saveGoal(goal)
        val before = backup.snapshot()
        val local = before.copy(sleepNotes = mapOf("2026-12-27" to "本机旧日", "2026-12-28" to "本机编辑"))
        val remote = before.copy(sleepNotes = mapOf("2026-12-28" to "远端内容", "2026-12-29" to "看球赛"))
        val raw = remote.json().put("serverSyncedAt", "2026-12-31T06:45:00Z").toString()
        backup.importBackupJson(local.json().toString(), BackupRestoreMode.REPLACE)
        val reopened = DataBackupSyncManager(app, repo, journal, LocalPrivacySandbox(app))
        assertEquals(local, reopened.snapshot())
        reopened.importBackupJson(raw, BackupRestoreMode.MERGE)
        val merged = local.copy(sleepNotes = local.sleepNotes + ("2026-12-29" to "看球赛"))
        assertEquals(merged, backup.snapshot())
        reopened.importBackupJson(before.json().toString(), BackupRestoreMode.MERGE)
        assertEquals(merged, backup.snapshot())
        reopened.importBackupJson(raw, BackupRestoreMode.REPLACE)
        assertEquals(remote, backup.snapshot())
        reopened.importBackupJson(before.json().toString(), BackupRestoreMode.REPLACE)
        assertEquals(before, backup.snapshot())
    }

    @Test
    fun optionalHabitRemindersRoundTripAndOldBackupsStayStrict() = runBlocking {
        val before = backup.snapshot()
        val id = before.data.habits.first().id
        val custom = com.example.notify.HabitReminderConfig(times = listOf(8 to 0, 20 to 0))
        val json = before.copy(habitReminders = mapOf(id to custom)).json()
        backup.importBackupJson(json.toString(), BackupRestoreMode.REPLACE)
        assertEquals(mapOf(id to custom), backup.snapshot().habitReminders)
        val bad = JSONObject(json.toString())
        bad.getJSONObject("habitReminders").getJSONObject(id).put("unknown", 1)
        assertThrows(IllegalArgumentException::class.java) { parseBackup(bad.toString(), "guest_local") }
        json.remove("habitReminders")
        backup.importBackupJson(json.toString(), BackupRestoreMode.REPLACE)
        assertTrue(backup.snapshot().habitReminders.isEmpty())
    }

    @Before
    fun setup() = runBlocking {
        app.backupPreferences.edit { it.clear() }
        app.diagnosticPreferences.edit { it.clear() }
        repo.ensureUserProfileInitialized("测试档案").getOrThrow()
    }

    @Test
    fun journalOrdersPinsAndRestoresEditsReflectionsAndArchives() = runBlocking {
        journal.saveMemo(memo)
        journal.saveMemo(memo.copy(id = "new", updatedAtMs = 20))
        assertEquals("new", journal.records.value.quickMemos.first().id)
        journal.saveMemo(memo.copy(content = "修订", pinned = true))
        assertEquals("修订", journal.records.value.quickMemos.first().content)
        journal.saveMemo(memo.copy(pinned = false))
        assertEquals("new", journal.records.value.quickMemos.first().id)
        journal.deleteMemo("new")
        journal.saveGoal(goal)
        journal.addReflection(goal.id, "重新翻了第一章", ReflectionFeeling.GREAT)
        journal.saveGoal(goal.copy(stage = SoftGoalStage.STEADY, archived = true))
        val reopened = JournalAndGoalStore(app).load()
        assertEquals(journal.records.value, reopened)
        assertEquals(listOf(memo), reopened.quickMemos)
        assertEquals("重新翻了第一章", reopened.longTermGoals.single().reflections.single().note)
        assertTrue(reopened.longTermGoals.single().archived)
        assertFalse(File(app.filesDir, "qifei_journal_store.json.tmp").exists())
        assertTrue(JournalAndGoalStore(app, "other").load().quickMemos.isEmpty())
        journal.deleteGoal(goal.id)
        assertTrue(JournalAndGoalStore(app).load().longTermGoals.isEmpty())
    }

    @Test
    fun softGoalsNeverConsumeSlotsOrAffectScoreDebtOrStreak() = runBlocking {
        repeat(5) { journal.saveGoal(goal.copy(id = it.toString())) }
        repo.createHabit(HabitRule(title = "第三项")).getOrThrow()
        val before = repo.loadSnapshotForMigration()
        assertEquals(3, before.habits.count { it.resolvedStatus() == HabitStatus.ACTIVE })
        journal.addReflection("0", "没做完", ReflectionFeeling.DRIFTING)
        assertEquals(before, repo.loadSnapshotForMigration())
        val week = 7 * 86_400_000L
        assertFalse(goal.needsReflection(week + 1))
        assertTrue(goal.needsReflection(week + 2))
        assertFalse(goal.copy(archived = true).needsReflection(week + 2))
        assertFalse(goal.copy(stage = SoftGoalStage.ACHIEVED).needsReflection(week + 2))
        assertFalse(journal.records.value.longTermGoals.first().needsReflection(System.currentTimeMillis()))
    }

    @Test
    fun fullBackupRoundTripsWithoutCredentialsOrPrivateFiles() = runBlocking {
        val habit = repo.observeHabits().first().first()
        sandbox.appendHabitCheckIn(habit.id, 100)
        val reminderStore = ReminderSettingsStore(app)
        reminderStore.save(ReminderSettings(habitHour = 13, snoozeMinutes = 5))
        journal.saveMemo(memo)
        journal.saveGoal(goal)
        journal.addReflection(goal.id, "行动", ReflectionFeeling.STEADY)
        repo.createSession(SocraticSession(promptTitle = "问题")).getOrThrow()
        repo.createCard(CrystallizationCard(title = "笔记")).getOrThrow()
        repo.createClue(MultimodalClue(title = "素材")).getOrThrow()
        repo.applyRuleScoreChange(repo.observeProfile().first()!!, -5, "记录", "说明", LedgerSourceModule.MANUAL_PLEDGE,
            spawnPhysicalDebtOnViolation = true, action = NewReview(DelayedReviewItem(habitId = habit.id))).getOrThrow()
        File(app.filesDir, "qifei_private_sandbox").mkdirs()
        File(app.filesDir, "qifei_private_sandbox/damp_snap.enc").writeText("private-camera-bytes")
        app.getSharedPreferences("auth", 0).edit().putString("googleToken", "private-google")
            .putString("apiKey", "private-key").apply()
        backup.saveSettings(BackupSettings(tokenOverride = "private-bearer"))
        DiagnosticLogUploader(app).setServer("https://logs.invalid", "private-diagnostic")
        val before = backup.snapshot()
        val raw = backup.exportBackupJson(before)
        listOf("private-", "damp_snap", "token", "apiKey", "Authorization", "migrationOwner").forEach {
            assertFalse(raw.contains(it, ignoreCase = true))
        }
        val root = JSONObject(raw)
        assertEquals(1, root.getInt("schemaVersion"))
        for (key in listOf("ledger", "sessions", "cards", "clues", "debts", "reviews", "quickMemos", "longTermGoals")) {
            assertEquals(1, root.getJSONArray(key).length())
        }
        journal.deleteMemo(memo.id)
        journal.saveMemo(memo.copy(id = "extra"))
        journal.addReflection(goal.id, "新进展", ReflectionFeeling.GREAT)
        sandbox.appendHabitCheckIn(habit.id, 200)
        reminderStore.save(ReminderSettings())
        repo.createHabit(HabitRule(title = "附加项")).getOrThrow()
        repeat(2) { backup.importBackupJson(raw, BackupRestoreMode.MERGE) }
        val merged = backup.snapshot()
        assertEquals(2, merged.journal.quickMemos.size)
        assertEquals(2, merged.journal.longTermGoals.single().reflections.size)
        assertEquals(listOf(100L, 200L), merged.habitCheckIns[habit.id])
        assertEquals(3, merged.data.habits.size)
        assertEquals(ReminderSettings(), merged.reminders)
        backup.importBackupJson(raw, BackupRestoreMode.REPLACE)
        assertEquals(before, backup.snapshot())
        assertEquals(before.data, LocalGuestQiFeiRepository(app).loadSnapshotForMigration())
        assertEquals(before.journal, JournalAndGoalStore(app).load())
        assertEquals("private-bearer", backup.settings.first().tokenOverride)
    }

    @Test
    fun serverTimestampIsOptionalOnlyAtRootAndSurvivesBothRestoreModes() = runBlocking {
        journal.saveMemo(memo)
        journal.saveGoal(goal)
        repo.createSession(SocraticSession(promptTitle = "已有标题", draftText = "原始推导",
            stuckPoint = "保留卡点", hintL1 = "从条件出发", state = SocraticState.HINT_L1.name)).getOrThrow()
        val saved = backup.snapshot()
        val server = saved.json().put("serverSyncedAt", "2026-12-31T06:45:00Z")
        journal.deleteMemo(memo.id)
        journal.saveMemo(memo.copy(id = "local"))
        backup.importBackupJson(server.toString(), BackupRestoreMode.MERGE)
        assertEquals(setOf("idea", "local"), backup.snapshot().journal.quickMemos.map { it.id }.toSet())
        backup.importBackupJson(server.toString(), BackupRestoreMode.REPLACE)
        assertEquals(saved, backup.snapshot())
        assertFalse(backup.snapshot().json().has("serverSyncedAt"))
    }

    @Test
    fun malformedOrIncompleteBackupsNeverChangeExistingData() = runBlocking {
        journal.saveMemo(memo)
        val raw = backup.exportBackupJson(backup.snapshot())
        journal.saveGoal(goal)
        val before = backup.snapshot()
        val invalid = listOf("{", raw + "trailing", "[]", raw.replaceFirst("{", "{\"schemaVersion\":1,"),
            JSONObject(raw).put("serverSyncedAt", 123).toString(),
            JSONObject(raw).put("serverSyncedAt", JSONObject.NULL).toString(),
            JSONObject(raw).put("serverSyncedAt", "iso").put("otherServerField", true).toString(),
            JSONObject(raw).apply { getJSONObject("profile").put("serverSyncedAt", "iso") }.toString(),
            JSONObject(raw).put("schemaVersion", 2).toString(), JSONObject(raw).put("schemaVersion", "1").toString(),
            JSONObject(raw).apply { remove("cards") }.toString(),
            JSONObject(raw).apply { getJSONObject("profile").put("ruleScore", -1) }.toString(),
            JSONObject(raw).apply { getJSONObject("profile").put("userId", "someone") }.toString(),
            JSONObject(raw).apply { getJSONArray("habits").getJSONObject(0).remove("targetDesc") }.toString(),
            JSONObject(raw).apply { getJSONArray("quickMemos").getJSONObject(0).put("pinned", "false") }.toString(),
            JSONObject(raw).apply { getJSONObject("reminders").put("snoozeMinutes", 2) }.toString())
        for (bad in invalid) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { backup.importBackupJson(bad, BackupRestoreMode.REPLACE) } }
            assertEquals(before, backup.snapshot())
        }
    }

    @Test
    fun httpsRequestsUseOneSlotAndNeverForwardCredentials() = runBlocking {
        val requests = mutableListOf<Request>()
        var payload = ""
        var code = 200
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            request.body?.let { payload = Buffer().also(it::writeTo).readUtf8() }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("response")
                .header("Location", "https://another.invalid/").body(payload.toResponseBody()).build()
        }.build()
        val client = DataBackupSyncManager(app, repo, journal, sandbox, http)
        val defaults = client.settings.first()
        assertEquals(60, defaults.syncIntervalMinutes)
        assertEquals("default", defaults.syncSlot)
        assertEquals(BuildConfig.QIFEI_SYNC_BACKUP_URL.isNotBlank(), defaults.autoSyncEnabled)
        val config = BackupSettings(true, 15, "phone_1-a", "https://store.invalid/sync/backup")
        for (bad in listOf(config.copy(syncSlot = "ab"), config.copy(syncSlot = "x".repeat(49)),
            config.copy(syncSlot = "a/b"), config.copy(syncIntervalMinutes = 1), config.copy(endpointOverride = "http://store.invalid"))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.saveSettings(bad) } }
        }
        client.saveSettings(config)
        assertEquals(config, backup.settings.first())
        val logs = DiagnosticLogUploader(app)
        for (host in listOf("other.invalid", "store.invalid:444")) {
            logs.setServer("https://$host/log", "fixture")
            assertFalse(client.syncNowToServer())
        }
        assertTrue(requests.isEmpty())
        logs.setServer("https://store.invalid/log", "fixture")
        journal.saveMemo(memo)
        assertTrue(client.syncNowToServer())
        assertFalse(payload.contains("fixture"))
        journal.deleteMemo(memo.id)
        assertTrue(client.restoreFromServer(BackupRestoreMode.REPLACE))
        assertEquals(memo, journal.records.value.quickMemos.single())
        assertEquals(listOf("PUT", "GET"), requests.map { it.method })
        requests.forEach {
            assertEquals("https://store.invalid/sync/backup?slot=phone_1-a", it.url.toString())
            assertEquals("Bearer fixture", it.header("Authorization"))
        }
        client.saveSettings(config.copy(tokenOverride = "own"))
        code = 307
        assertFalse(client.syncNowToServer())
        assertEquals(3, requests.size)
        assertEquals("Bearer own", requests.last().header("Authorization"))
        code = 503
        assertFalse(client.restoreFromServer(BackupRestoreMode.MERGE))
        assertTrue(client.settings.first().lastSyncStatus.contains("503"))
        assertTrue(client.settings.first().lastSyncEpochMs > 0)
        code = 200
        payload = "{broken"
        assertFalse(client.restoreFromServer(BackupRestoreMode.REPLACE))
        assertEquals(memo, journal.records.value.quickMemos.single())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun automaticSyncDebouncesChangesKeepsItsScheduleAndStopsWhenDisabled() = runBlocking {
        val sandbox = LocalPrivacySandbox(app, "sync_observer")
        val requests = CopyOnWriteArrayList<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(204)
                .message("ok").body("".toResponseBody()).build()
        }.build()
        val manager = DataBackupSyncManager(app, repo, journal, sandbox, http)
        val config = BackupSettings(true, 15, "test", "https://store.invalid/sync/backup", "fixture")
        manager.saveSettings(config)
        val clock = TestCoroutineScheduler()
        val changes = MutableStateFlow(0)
        withTimeout(10_000) {
            val monitor = launch(StandardTestDispatcher(clock)) { manager.monitor(changes) }
            // DataStore 在 IO 线程发布设置，定时协程在测试时钟上执行。
            while (changes.subscriptionCount.value == 0) {
                clock.runCurrent()
                kotlinx.coroutines.delay(10)
            }
            changes.value = 1
            clock.advanceTimeBy(5_000)
            journal.saveMemo(memo)
            clock.advanceTimeBy(14_999)
            assertTrue(requests.isEmpty())
            clock.advanceTimeBy(1)
            clock.runCurrent()
            manager.settings.first { it.lastSyncEpochMs > 0 }
            assertEquals(1, requests.size)
            clock.advanceTimeBy(880_000)
            clock.runCurrent()
            while (requests.size < 2) kotlinx.coroutines.delay(10)
            // 只改入睡备注。推进不到下一个 15 分钟定时点，核对这次上传由备注变更触发。
            sandbox.saveSleepNote("2026-12-28", "赶方案")
            val end = clock.currentTime + 60_000
            while (requests.size < 3 && clock.currentTime < end) {
                clock.advanceTimeBy(1000)
                kotlinx.coroutines.delay(10)
            }
            assertEquals(3, requests.size)
            sandbox.saveAiInsightPrompt("新的复盘提示")
            val promptEnd = clock.currentTime + 60_000
            while (requests.size < 4 && clock.currentTime < promptEnd) {
                clock.advanceTimeBy(1000)
                kotlinx.coroutines.delay(10)
            }
            assertEquals(4, requests.size)
            sandbox.saveAiInsightEntry(AiInsightHistoryEntry("report", 10, InsightTimeRange.ALL,
                listOf(AiInsightTurn("本周复盘", AiInsightReply("保持节奏")))))
            val historyEnd = clock.currentTime + 60_000
            while (requests.size < 5 && clock.currentTime < historyEnd) {
                clock.advanceTimeBy(1000)
                kotlinx.coroutines.delay(10)
            }
            manager.saveSettings(config.copy(autoSyncEnabled = false))
            while (changes.subscriptionCount.value > 0) {
                clock.runCurrent()
                kotlinx.coroutines.delay(10)
            }
            changes.value = 2
            sandbox.saveSleepNote("2026-12-28", "已关闭同步")
            clock.advanceTimeBy(1_000_000)
            monitor.cancel()
            clock.runCurrent()
            monitor.join()
            assertEquals(5, requests.size)
            val payload = Buffer().also(requireNotNull(requests.last().body)::writeTo).readUtf8()
            assertEquals("赶方案", JSONObject(payload).getJSONObject("sleepNotes").getString("2026-12-28"))
            assertEquals("新的复盘提示", JSONObject(payload).getString("aiInsightPrompt"))
            assertEquals("report", JSONObject(payload).getJSONArray("aiInsightHistory").getJSONObject(0).getString("id"))
        }
    }

    @Test
    fun todayOpensMemoEditorAndOnlyPromptsForOverdueActiveGoals() = runComposeUiTest {
        runBlocking {
            journal.saveGoal(goal)
            journal.saveGoal(goal.copy(id = "archived", archived = true))
            journal.saveGoal(goal.copy(id = "finished", stage = SoftGoalStage.ACHIEVED))
        }
        var opened = false
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(UserProfile(), emptyList(), emptyList(), emptyList(), emptyList(),
                    emptyList(), emptySet(), System.currentTimeMillis(), true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    journal = journal, onOpenGoals = { opened = true })
            }
        }
        onNodeWithText("今日待办已完成 0/1").assertExists()
        onNodeWithText("记一笔").performClick()
        onNodeWithTag("memo_content").performTextInput("新的想法")
        onNodeWithTag("memo_tool_mood").performClick()
        onNodeWithTag("memo_mood_INSIGHT").performScrollTo().assertTextEquals("顿悟").performClick()
        onNodeWithText("保存便签").performClick()
        waitUntil(timeoutMillis = 5000) { journal.records.value.quickMemos.isNotEmpty() }
        assertEquals(MemoMood.INSIGHT, journal.records.value.quickMemos.single().mood)
        val prompt = "长期目标 · 有 1 项很久没写反思了，随便记两句？"
        onNodeWithTag("today_list").performScrollToNode(hasText(prompt))
        onNodeWithText(prompt).performClick()
        assertTrue(opened)
    }

    @Test
    fun notesSwitchToMemosAndOpenBackupSettings() = runComposeUiTest {
        runBlocking { journal.saveMemo(memo) }
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, {}, {}, { _, _ -> }, {}, backup = backup)
            }
        }
        onNodeWithText("便签").performClick()
        onNodeWithText(memo.content).assertExists()
        onNodeWithTag("memo_fab").assertContentDescriptionEquals("记一笔").assertHasClickAction()
        onNodeWithTag("archive_settings").performClick()
        onNodeWithTag("archive_backup").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("backup_panel").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("定时同步").assertExists()
        onNodeWithText("从服务器恢复").assertHasClickAction()
        onNodeWithText("导入本地 JSON 文件").assertHasClickAction()
        onNodeWithText("导出本地 JSON 文件").assertHasClickAction()
    }

    @Test
    fun sharedJsonGrantsReadAccessOnlyToTheExportedBackup() = runComposeUiTest {
        runBlocking { journal.saveMemo(memo) }
        // Robolectric 每个用例都有独立的 cacheDir，FileProvider 按 authority 缓存目录。
        val authority = "${app.packageName}.markdown"
        val provider = requireNotNull(app.packageManager.resolveContentProvider(authority, 0))
        FileProvider().attachInfo(app, provider)
        setContent { QiFeiTheme { BackupSyncPanel(backup) {} } }
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("backup_panel").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("分享 JSON 备份").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { shadowOf(app).peekNextStartedActivity() != null }
        val chooser = shadowOf(app).nextStartedActivity
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("application/json", send.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
        val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
        val file = File(app.cacheDir, "backup").listFiles().orEmpty().single()
        assertTrue(file.name.matches(Regex("qifei-backup-[0-9]{8}-[0-9]{4}[.]json")))
        assertEquals(FileProvider.getUriForFile(app, authority, file), uri)
        FileProvider().attachInfo(app, provider)
        assertEquals(memo, parseBackup(file.readText(), "guest_local").journal.quickMemos.single())
    }

    @Test
    fun goalsShowStageAndReflectionSheet() = runComposeUiTest {
        runBlocking { journal.saveGoal(goal) }
        setContent { QiFeiTheme { GoalList(journal, 1) {} } }
        onNodeWithText("长期目标").assertIsSelected()
        onNodeWithText("推进中").assertExists()
        onNodeWithText("写一条反思/评价").performScrollTo().performClick()
        onNodeWithText("有点偏离").performClick()
        onNodeWithTag("reflection_note").performTextInput("换个方法")
        onNodeWithText("保存反思").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { journal.records.value.longTermGoals.single().reflections.isNotEmpty() }
        assertEquals(ReflectionFeeling.DRIFTING, journal.records.value.longTermGoals.single().reflections.single().feeling)
    }
}
