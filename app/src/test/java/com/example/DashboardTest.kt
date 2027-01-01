package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import com.example.domain.*
import com.example.ui.components.GoogleSignInPromptDialog
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CrystalArchiveScreen
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.example.data.LocalPrivacySandbox
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.example.ui.screens.TodayDashboardScreen
import com.example.ui.theme.QiFeiTheme
import com.google.firebase.Timestamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class DashboardTest {
    @Test
    fun dashboardRefreshesSleepAt0630WithoutMissingEarlierTasksOrMidnight() {
        val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 6, 30) }.timeInMillis
        val midnight = Calendar.getInstance().apply { clear(); set(2026, 11, 29, 0, 0) }.timeInMillis
        val earlier = morning - 10_000
        assertEquals(morning to true, nextDashboardRefresh(morning - 60_000, emptyList()))
        assertEquals(earlier to false, nextDashboardRefresh(morning - 60_000, listOf(earlier)))
        assertEquals(morning to true, nextDashboardRefresh(earlier, listOf(earlier, morning)))
        assertEquals(midnight to false, nextDashboardRefresh(morning, emptyList()))
    }

    @Test
    fun signInPageOffersBothGoogleRoutesAndLocalAccess() = runComposeUiTest {
        FirebaseApp.initializeApp(ApplicationProvider.getApplicationContext())
        setContent { QiFeiTheme { AuthScreen({}, {}) } }
        onNodeWithTag("google_sign_in_button").assertHasClickAction()
        onNodeWithText("通过浏览器登录 Google").assertHasClickAction()
        onNodeWithText("先用游客模式体验").assertHasClickAction()
    }

    @Test
    fun completionDatesStayWithinTheSelectedDayAndAccount() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val local = LocalPrivacySandbox(context)
        val account = LocalPrivacySandbox(context, "reader")
        val ids = listOf("sleep", "read")
        local.markHabitSuccessToday("read", "2026-12-26")
        local.markHabitSuccessToday("sleep", "2026-12-27")
        assertEquals(setOf("sleep"), local.completedHabitIds(ids, "2026-12-27").first())
        assertTrue(local.completedHabitIds(ids, "2026-12-28").first().isEmpty())
        assertTrue(account.completedHabitIds(ids, "2026-12-27").first().isEmpty())
    }

    @Test
    fun todayTracksCompletedWorkAndNeverTreatsAnAbandonedSessionAsSuccess() = runComposeUiTest {
        val now = System.currentTimeMillis()
        var cards by mutableStateOf(emptyList<CrystallizationCard>())
        var completed by mutableStateOf(emptySet<String>())
        var action = ""
        val habits = listOf(
            HabitRule(id = "sleep", title = "早睡", moduleType = HabitModuleType.EARLY_SLEEP.name),
            HabitRule(id = "read", title = "阅读"),
            HabitRule(id = "later", title = "散步", status = HabitStatus.BENCH_POOL.name)
        )
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(
                    UserProfile(), listOf(SocraticSession(id = "quit", state = "COMPLETED", unripeFruit = true)),
                    habits, cards, emptyList(), emptyList(), completed, now, true,
                    onSync = { action = "sync" }, onThink = { action = "start" },
                    onAiInsight = { action = "insight" },
                    onSuccess = { completed += it.id }, onSleep = { action = it.id },
                    onSlip = {}, onCalibrate = {}, onLaunchReforge = {}, onOpenReview = {}, onExercise = {}
                )
            }
        }
        onNodeWithText("AI 复盘").performClick()
        assertEquals("insight", action)
        onNodeWithTag("today_sync").performClick()
        assertEquals("sync", action)
        onNodeWithText("今日待办已完成 0/3").assertExists()
        onNodeWithText("开始思考").performClick()
        assertEquals("start", action)
        onNodeWithText("核验昨晚").performClick()
        assertEquals("sleep", action)
        onNodeWithTag("today_check_read").performScrollTo().performClick()
        onNodeWithTag("today_check_read").assertIsNotEnabled()
        onNodeWithText("散步").assertDoesNotExist()
        onNodeWithText("复习与补打卡").assertDoesNotExist()
        onNodeWithText("今天的事都做完了，安心休息吧。").assertDoesNotExist()
        completed += "sleep"
        cards = listOf(CrystallizationCard(id = "new", createdAt = Timestamp(Date(now))))
        onNodeWithTag("today_list").performScrollToNode(hasText("今天的事都做完了，安心休息吧。"))
        onNodeWithTag("today_list").performScrollToIndex(0)
        onNodeWithText("今日待办已完成 3/3").assertExists()
    }

    @Test
    fun continueWaitsForTheSelectedTopicsPersistedTimeInsteadOfFlashingZero() = runComposeUiTest {
        val seconds = kotlinx.coroutines.flow.MutableSharedFlow<Int>(replay = 1)
        val sessions = listOf(SocraticSession(id = "recent"), SocraticSession(id = "selected", promptTitle = "旧题"))
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(UserProfile(), sessions, emptyList(), emptyList(), emptyList(),
                    emptyList(), emptySet(), System.currentTimeMillis(), true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    lastSessionId = "selected", observeFocus = { session ->
                        assertEquals("selected", session.id)
                        seconds
                    })
            }
        }
        onNodeWithText("旧题").assertExists()
        onNodeWithText("00:00", substring = true).assertDoesNotExist()
        seconds.tryEmit(137)
        onNodeWithText("02:17", substring = true).assertExists()
    }

    @Test
    fun missingLocalFocusFallsBackToMinutesOfTheVisibleUnfinishedSession() = runComposeUiTest {
        val sessions = listOf(SocraticSession(id = "done", state = "COMPLETED", durationMinutes = 20),
            SocraticSession(id = "open", promptTitle = "保留的问题", durationMinutes = 7))
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(UserProfile(), sessions, emptyList(), emptyList(), emptyList(),
                    emptyList(), emptySet(), System.currentTimeMillis(), true, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    lastSessionId = "done", focusSeconds = 1200)
            }
        }
        onNodeWithText("保留的问题").assertExists()
        onNodeWithText("07:00", substring = true).assertExists()
    }

    @Test
    fun continueTargetsTheVisibleSessionAndOnlyOutstandingExercisesAppear() = runComposeUiTest {
        var opened = ""
        val sessions = listOf(SocraticSession(id = "old"), SocraticSession(id = "current", promptTitle = "如何证明？", state = "HINT_L1"))
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(UserProfile(), sessions, emptyList(), emptyList(), emptyList(),
                    listOf(PhysicalDebt(id = "pending"), PhysicalDebt(id = "done", status = "REDEEMED")),
                    emptySet(), System.currentTimeMillis(), true, {}, { opened = it.orEmpty() },
                    {}, {}, {}, {}, {}, {}, { opened = "exercise" }, "current", 75)
            }
        }
        onNodeWithText("第 2/5 步 · 轻提示 · 01:15").assertExists()
        onNodeWithText("继续").performClick()
        assertEquals("current", opened)
        onNodeWithText("运动补打卡 · 1 项").assertExists()
        onNodeWithText("去打卡 +5").performClick()
        assertEquals("exercise", opened)
    }

    @Test
    fun navigationAndPracticeSegmentsChangeSelection() = runComposeUiTest {
        var tab by mutableIntStateOf(0)
        var materials by mutableStateOf(false)
        setContent {
            QiFeiTheme {
                Column {
                    QiFeiNavigation(tab) { tab = it }
                    if (tab == 1) ThinkingSegments(materials) { materials = it }
                }
            }
        }
        onNodeWithText("今日").assertIsSelected()
        onNodeWithText("思考").performClick().assertIsSelected()
        onNodeWithText("练习").assertIsSelected()
        onNodeWithText("素材").performClick().assertIsSelected()
        onNodeWithText("练习").performClick().assertIsSelected()
        onNodeWithText("习惯").performClick().assertIsSelected()
        onNodeWithText("素材").assertDoesNotExist()
        onNodeWithText("笔记").performClick().assertIsSelected()
    }

    @Test
    fun settingsContainPermissionsAndBothGoogleLoginOptions() = runComposeUiTest {
        var prompt by mutableStateOf(false)
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, { prompt = true }, {}, { _, _ -> }, {})
                if (prompt) GoogleSignInPromptDialog("开启云同步", {}, { prompt = false })
            }
        }
        onNodeWithText("账号与云同步").assertDoesNotExist()
        onNodeWithText("权限与隐私中心").assertDoesNotExist()
        onNodeWithTag("archive_settings").performClick()
        onNodeWithText("账号与云同步").assertExists()
        onNodeWithText("权限与隐私中心").assertExists()
        onNodeWithTag("prompt_google_sync_button").performClick()
        onNodeWithText("Google 账号登录").assertIsEnabled()
        onNodeWithText("通过浏览器登录 Google").assertIsEnabled()
        onNodeWithTag("dialog_stay_guest_button").performClick()
        assertFalse(prompt)
    }
}
