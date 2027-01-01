package com.example

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.QiFeiDataSource
import com.example.data.UsageEventSample
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.ui.screens.SocraticStudioScreen
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Timestamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class Wave1SecurityAndLogicTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = LocalGuestQiFeiRepository(context)
    private val viewModel = lazy { QiFeiViewModel(context, "游客", repository) }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        if (viewModel.isInitialized()) viewModel.value.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun snapIsEncryptedAndLegacyFileIsRemoved() {
        val sandbox = LocalPrivacySandbox(context)
        val directory = File(context.filesDir, "qifei_private_sandbox").apply { mkdirs() }
        val legacy = File(directory, "damp_snap.jpg")
        val jpegHeader = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        legacy.writeBytes(jpegHeader)
        assertFalse(sandbox.hasSnap())
        assertNull(sandbox.loadSnapBitmap())
        val bitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val encrypted = sandbox.saveSnapBitmap(bitmap)
        assertFalse(encrypted.readBytes().copyOf(3).contentEquals(jpegHeader))
        assertEquals(File(directory, "damp_snap.enc"), encrypted)
        assertTrue(sandbox.hasSnap())
        assertFalse(legacy.exists())
        assertEquals(32L, File(directory, "damp_snap.key").length())
        val restored = requireNotNull(LocalPrivacySandbox(context).loadSnapBitmap())
        assertEquals(bitmap.width, restored.width)
        assertEquals(bitmap.height, restored.height)
        assertTrue(Color.red(restored.getPixel(4, 4)) > 240)

        legacy.writeBytes(jpegHeader)
        encrypted.inputStream().use { ciphertext ->
            legacy.inputStream().use { plaintext ->
                assertTrue(sandbox.destroyLocalSnap())
                assertTrue(ciphertext.readBytes().all { it == 0.toByte() })
                assertTrue(plaintext.readBytes().contentEquals(ByteArray(jpegHeader.size)))
            }
        }
        assertFalse(sandbox.hasSnap())
        assertNull(sandbox.loadSnapBitmap())
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test
    fun everySnapUsesFreshEncryptionAndTamperingFailsClosed() {
        val sandbox = LocalPrivacySandbox(context)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val first = sandbox.saveSnapBitmap(bitmap).readBytes()
        val encrypted = sandbox.saveSnapBitmap(bitmap)
        val second = encrypted.readBytes()
        assertFalse(first.contentEquals(second))
        second[second.lastIndex] = second.last().inc()
        encrypted.writeBytes(second)
        assertNull(sandbox.loadSnapBitmap())
        encrypted.writeBytes(byteArrayOf())
        assertFalse(sandbox.hasSnap())
        assertTrue(sandbox.destroyLocalSnap())
    }

    private val bedtime = (23 * 60 + 30) * 60_000L
    private val morning = bedtime + 7 * 60 * 60_000L

    private fun audit(vararg events: UsageEventSample) = EarlySleepBacktrackVerifier.computeSleepAuditFromSamples(
        events.toList(), bedtime, morning, context.packageName, 3, "23:30 – 06:30"
    )

    @Test
    fun longestOvernightLockSurvivesClockGlanceThreeMinuteUnlockAndEarlyMorningUse() {
        val cutoff = Calendar.getInstance().apply { clear(); set(2026, 11, 31, 23, 30) }.timeInMillis
        val lock = cutoff + 25 * 60_000L
        val wake = cutoff + 90 * 60_000L
        val end = cutoff + 7 * 3_600_000L
        fun night(unlockedMs: Long) = EarlySleepBacktrackVerifier.computeSleepAuditFromSamples(
            listOf(
                UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, cutoff - 6 * 3_600_000L),
                UsageEventSample("", Event.KEYGUARD_HIDDEN, cutoff - 60_000L),
                UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, cutoff),
                UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, lock),
                UsageEventSample("", Event.KEYGUARD_SHOWN, lock + 2_000),
                UsageEventSample("", Event.SCREEN_INTERACTIVE, lock + 300_000),
                UsageEventSample("com.android.systemui", Event.ACTIVITY_RESUMED, lock + 301_000),
                UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, lock + 302_000),
                UsageEventSample("", Event.KEYGUARD_HIDDEN, wake),
                UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, wake + 1_000),
                UsageEventSample("", Event.KEYGUARD_SHOWN, wake + unlockedMs),
                UsageEventSample("app.news", Event.ACTIVITY_RESUMED, end - 20 * 60_000L)
            ), cutoff, end, context.packageName, 3, "23:30 – 06:30"
        )
        val report = night(180_000L)
        assertEquals(lock, report.lastActiveEpochMs)
        assertEquals("23:55", report.lastActiveTimeLabel)
        assertTrue(report.violated)
        assertEquals(25, report.delayMinutes)
        assertEquals(wake + 180_001, night(180_001L).lastActiveEpochMs)
    }

    @Test
    fun shortLockBeforeSleepDoesNotAbsorbActualBedtimeAndAppsAloneStillUseLastExit() {
        val initial = bedtime - 30 * 60_000L
        val report = audit(
            UsageEventSample("", Event.KEYGUARD_SHOWN, initial),
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, initial + 14 * 60_000L),
            UsageEventSample("", Event.DEVICE_SHUTDOWN, initial + 15 * 60_000L)
        )
        assertEquals(initial + 15 * 60_000L, report.lastActiveEpochMs)
        val fallback = audit(
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample("app.chat", Event.ACTIVITY_PAUSED, bedtime + 600_000L),
            UsageEventSample("", Event.DEVICE_SHUTDOWN, bedtime + 1_200_000L)
        )
        assertEquals(bedtime + 600_000L, fallback.lastActiveEpochMs)
        assertEquals(10, fallback.delayMinutes)
    }

    @Test
    fun shortNightVisitDoesNotUseTheDailyAllowanceAndEarlyWakeCannotMakeDelayNegative() {
        val lock = bedtime - 5 * 60_000L
        val wake = lock + 15 * 60_000L
        val events = listOf(
            UsageEventSample("", Event.KEYGUARD_SHOWN, lock),
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, wake),
            UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, wake + 180_000L)
        )
        val short = EarlySleepBacktrackVerifier.computeSleepAuditFromSamples(
            events, bedtime, morning, context.packageName, 1, "23:30 – 06:30"
        )
        assertEquals(lock, short.lastActiveEpochMs)
        assertEquals(0L, short.totalActiveSeconds)
        assertFalse(short.violated)
        val early = audit(*events.toTypedArray(),
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, morning - 20 * 60_000L))
        assertEquals(lock, early.lastActiveEpochMs)
        assertEquals(1200L, early.totalActiveSeconds)
        assertTrue(early.violated)
        assertEquals(0, early.delayMinutes)
    }

    @Test
    fun repeatedShortWeChatPagesCountAsOneSessionOnBothSidesOfCutoff() {
        val events = buildList {
            for (index in -2 until 10) {
                val page = if (index % 2 == 0) "Inbox" else "Chat"
                val start = bedtime + index * 20_000L
                add(UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, start, page))
                add(UsageEventSample("com.tencent.mm", Event.ACTIVITY_PAUSED, start + 20_000, page))
            }
        }
        val report = audit(*events.toTypedArray())
        assertTrue(report.violated)
        assertEquals(200L, report.totalActiveSeconds)
        assertEquals("微信", report.lateApps.single().appName)
        assertEquals(40, report.preSleepApps.single().seconds)
        assertEquals(0, report.briefWakeupsCount)
        assertEquals(3, report.delayMinutes)
    }

    @Test
    fun slowPageTransitionDoesNotSplitUsageOrCountPausedTime() {
        val report = audit(
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime, "Inbox"),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_PAUSED, bedtime + 20_000, "Inbox"),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime + 22_000, "Chat"),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_PAUSED, bedtime + 42_000, "Chat")
        )
        assertEquals(40L, report.totalActiveSeconds)
        assertEquals(bedtime + 42_000, report.lastActiveEpochMs)
    }

    @Test
    fun lockShutdownAndAppSwitchSeparateShortWeChatVisits() {
        val report = audit(
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample("", Event.KEYGUARD_SHOWN, bedtime + 20_000),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime + 20_000),
            UsageEventSample("", Event.DEVICE_SHUTDOWN, bedtime + 40_000),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime + 40_000),
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, bedtime + 60_000),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, bedtime + 80_000),
            UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, bedtime + 100_000)
        )
        assertEquals(0L, report.totalActiveSeconds)
        assertEquals(5, report.briefWakeupsCount)
    }

    @Test
    fun delayedStopOfPreviousPageDoesNotEndTheNewPage() {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        val usage = shadowOf(context.getSystemService(UsageStatsManager::class.java))
        val cutoff = Calendar.getInstance().apply { clear(); set(2026, 11, 27, 23, 30) }.timeInMillis
        fun page(seconds: Int, type: Int, instance: Int, name: String) {
            usage.addEvent(EventBuilder.buildEvent().setPackage("com.tencent.mm").setClass(name)
                .setInstanceId(instance).setTimeStamp(cutoff + seconds * 1000).setEventType(type).build())
        }
        page(0, Event.ACTIVITY_RESUMED, 1, "Inbox")
        page(60, Event.ACTIVITY_PAUSED, 1, "Inbox")
        page(61, Event.ACTIVITY_RESUMED, 2, "Chat")
        page(62, Event.ACTIVITY_STOPPED, 1, "Inbox")
        page(600, Event.ACTIVITY_PAUSED, 2, "Chat")
        page(601, Event.ACTIVITY_RESUMED, 3, "Chat")
        page(602, Event.ACTIVITY_STOPPED, 2, "Chat")
        page(661, Event.ACTIVITY_PAUSED, 3, "Chat")
        val report = EarlySleepBacktrackVerifier.auditLastNightSleep(context, nowMs = cutoff + 8 * 3600_000L)
        assertEquals(659L, report.totalActiveSeconds)
        assertTrue(report.violated)
        assertEquals("23:41", report.lastActiveTimeLabel)
    }

    @Test
    fun onTimeSleepUsesTheLastSustainedVisitBeforeCutoffAndIgnoresBriefWakeups() {
        val cutoff = Calendar.getInstance().apply { clear(); set(2026, 11, 27, 23, 30) }.timeInMillis
        fun report(vararg events: UsageEventSample) = EarlySleepBacktrackVerifier.computeSleepAuditFromSamples(
            events.toList(), cutoff, cutoff + 7 * 3600_000L, context.packageName, 3, "23:30 – 06:30"
        )
        val last = cutoff - 40 * 60_000L
        val onTime = report(
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, last - 30_000),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_PAUSED, last),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, cutoff + 300_000),
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_PAUSED, cutoff + 310_000)
        )
        assertFalse(onTime.violated)
        assertEquals(last, onTime.lastActiveEpochMs)
        assertEquals("22:50", onTime.lastActiveTimeLabel)
        assertEquals(0, onTime.delayMinutes)
        assertEquals("预计入睡 22:50 · 按时达标。睡前 22:00–23:30 主要使用了微信（30秒）", onTime.insightSummary)
        assertEquals(onTime.insightSummary, onTime.summary)

        val withinAllowance = report(
            UsageEventSample("com.tencent.mm", Event.ACTIVITY_RESUMED, cutoff),
            UsageEventSample("", Event.SCREEN_NON_INTERACTIVE, cutoff + 120_000)
        )
        assertEquals("预计入睡 23:32 · 按时达标。睡前无持续使用记录", withinAllowance.summary)
        assertEquals(0, withinAllowance.delayMinutes)

        val quiet = report()
        assertNull(quiet.lastActiveEpochMs)
        assertNull(quiet.lastActiveTimeLabel)
        assertEquals("按时达标（23:30 前无持续使用手机）", quiet.summary)
    }

    @Test
    fun preSleepAndLateAppsAreClippedNamedAndSummarizedAcrossMidnight() {
        val cutoff = Calendar.getInstance().apply { clear(); set(2026, 11, 27, 23, 30) }.timeInMillis
        val samples = mutableListOf<UsageEventSample>()
        fun session(pkg: String, from: Int, to: Int) {
            samples += UsageEventSample(pkg, Event.ACTIVITY_RESUMED, cutoff + from * 60_000L)
            samples += UsageEventSample(pkg, Event.ACTIVITY_PAUSED, cutoff + to * 60_000L)
        }
        session("tv.danmaku.bili", -110, -52)
        session("com.tencent.mm", -19, 0)
        session("com.android.launcher3", 0, 44)
        session("com.ss.android.ugc.aweme", 44, 72)
        val report = EarlySleepBacktrackVerifier.computeSleepAuditFromSamples(samples, cutoff,
            cutoff + 7 * 3600_000L, context.packageName, 3, "23:30 – 06:30")
        assertEquals("22:00–23:30", report.preSleepWindowLabel)
        assertEquals(listOf("哔哩哔哩", "微信"), report.preSleepApps.map { it.appName })
        assertEquals(38, report.preSleepApps.first().minutes)
        assertEquals("抖音", report.lateApps.single().appName)
        assertEquals(1680L, report.totalActiveSeconds)
        assertEquals(72, report.delayMinutes)
        assertEquals("00:42", report.lastActiveTimeLabel)
        assertEquals("预计入睡 00:42 · 晚睡 1 小时 12 分钟。熄灯后使用了抖音（28分钟）；" +
            "睡前 22:00–23:30 主要使用了哔哩哔哩（38分钟）、微信（19分钟）", report.insightSummary)
        assertEquals(report.insightSummary, report.summary)
    }

    @Test
    fun settledLegacySleepCacheRefreshesOnlyTheReportAndLeavesNewFormatAlone() = runBlocking {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val vm = viewModel.value
        val local = vm.privacySandbox
        val morning = Calendar.getInstance().apply { clear(); set(2027, 0, 1, 7, 0) }.timeInMillis
        val lock = morning - 425 * 60_000L
        val date = "2027-01-01"
        val legacy = requireNotNull(EarlySleepBacktrackVerifier.auditLastNightSleep(context, nowMs = morning).insight)
        local.setLastSleepAuditDate(date)
        local.saveSleepNote(date, "跨年")
        recordUsage(lock - 15 * 60_000L, lock - 60_000L)
        shadowOf(context.getSystemService(UsageStatsManager::class.java)).addEvent(EventBuilder.buildEvent()
            .setPackage("android").setTimeStamp(lock).setEventType(Event.SCREEN_NON_INTERACTIVE).build())
        vm.profileState.first { it is DataState.Success && it.data != null }
        val before = repository.loadSnapshotForMigration()
        for (old in listOf(legacy, legacy.copy(lastActiveTimeLabel = "23:54", briefSummary = "昨晚 23:54"))) {
            local.saveSleepInsight(old)
            vm.refreshSleepInsight(morning).join()
            val fresh = requireNotNull(local.sleepInsight(date).first())
            assertEquals("23:55", fresh.lastActiveTimeLabel)
            assertTrue(fresh.briefSummary.startsWith("预计入睡"))
            assertEquals(before, repository.loadSnapshotForMigration())
            assertEquals("跨年", local.observeSleepNotes().first()[date])
            assertNull(vm.feedback.value.bannerMessage)
            assertNull(vm.feedback.value.errorMessage)
        }
        val cached = requireNotNull(local.sleepInsight(date).first()).copy(capturedAtMs = 42)
        local.saveSleepInsight(cached)
        vm.refreshSleepInsight(morning).join()
        assertEquals(cached, local.sleepInsight(date).first())
    }

    @Test
    fun foregroundSummaryAwardsOnceWithoutOfferingUndo() = runBlocking {
        val access = shadowOf(context.getSystemService(AppOpsManager::class.java))
        access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val habit = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        repository.updateHabit(habit.id, mapOf("rewardPoints" to 7)).getOrThrow()
        val local = LocalPrivacySandbox(context, "silent")
        val vm = QiFeiViewModel(context, "游客", repository, privacySandbox = local)
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.habitsState.first { it is DataState.Success && it.data.isNotEmpty() }
        val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 7, 0) }.timeInMillis
        vm.refreshSleepInsight(morning).join()
        assertNull(local.sleepInsight("2026-12-28").first())
        access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        vm.refreshSleepInsight(morning - 31 * 60_000).join()
        assertNull(local.sleepInsight("2026-12-28").first())
        assertTrue(repository.observeLedger().first().isEmpty())
        vm.refreshSleepInsight(morning - 30 * 60_000).join()
        withTimeout(5000) { vm.refreshSleepInsight(morning).join() }
        val insight = requireNotNull(LocalPrivacySandbox(context, "silent").sleepInsight("2026-12-28").first())
        assertEquals("2026-12-28", insight.dateKey)
        assertEquals(0, insight.delayMinutes)
        assertTrue(insight.briefSummary.contains("按时"))
        assertNull(LocalPrivacySandbox(context, "other").sleepInsight(insight.dateKey).first())
        assertNull(vm.feedback.value.bannerMessage)
        assertNull(vm.feedback.value.errorMessage)
        assertEquals(insight.dateKey, local.lastSleepAuditDate.first())
        assertEquals(7, repository.observeLedger().first().single().delta)
        assertEquals(87, repository.observeProfile().first()?.ruleScore)
        assertEquals(1, repository.observeProfile().first()?.streakDays)
        assertEquals(insight.dateKey, local.getHabitSuccessDate(habit.id))
        assertEquals(1, local.observeHabitCheckInHistory(habit.id).first().size)
        assertTrue(local.habitActions.first().isEmpty())
        vm.undoLastHabitAction(habit.id)
        withTimeout(5000) { vm.feedback.first { it.errorMessage != null || it.bannerMessage != null } }
        assertEquals(87, repository.observeProfile().first()?.ruleScore)
        assertEquals(1, local.observeHabitCheckInHistory(habit.id).first().size)
        vm.viewModelScope.cancel()
    }

    @Test
    fun foregroundViolationSettlesEvenWithCachedReportAndDeduplicatesAcrossDevices() = runBlocking {
        val access = shadowOf(context.getSystemService(AppOpsManager::class.java))
        access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val sleep = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        repository.updateHabit(sleep.id, mapOf("penaltyPoints" to 9)).getOrThrow()
        val vm = viewModel.value
        val second = QiFeiViewModel(context, "游客", repository, privacySandbox = LocalPrivacySandbox(context, "other_device"))
        try {
            val priorActions = listOf(vm, second).associateWith { it.privacySandbox.habitActions.first() }
            for (device in listOf(vm, second)) {
                device.profileState.first { it is DataState.Success && it.data != null }
                device.habitsState.first { it is DataState.Success && it.data.isNotEmpty() }
            }
            val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 6, 30) }.timeInMillis
            recordUsage(morning - 600_000, morning - 300_000)
            access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
            val report = EarlySleepBacktrackVerifier.auditLastNightSleep(context, nowMs = morning)
            assertTrue(report.violated)
            vm.privacySandbox.saveSleepInsight(requireNotNull(report.insight))
            val first = vm.refreshSleepInsight(morning)
            second.refreshSleepInsight(morning).join()
            first.join()
            vm.refreshSleepInsight(morning + 60_000).join()
            val snapshot = repository.loadSnapshotForMigration()
            assertEquals(71, snapshot.profile?.ruleScore)
            assertEquals(1, snapshot.profile?.petLazyStreak)
            assertEquals(-9, snapshot.ledger.single().delta)
            assertEquals(1, snapshot.debts.size)
            assertEquals(1, snapshot.habits.single { it.id == sleep.id }.recentFailures)
            for (device in listOf(vm, second)) {
                assertEquals("2026-12-28", device.privacySandbox.lastSleepAuditDate.first())
                assertTrue(device.privacySandbox.observeHabitCheckInHistory(sleep.id).first().isEmpty())
                assertEquals(priorActions[device], device.privacySandbox.habitActions.first())
                assertNull(device.feedback.value.bannerUndo)
            }
            repository.updateHabit(sleep.id, mapOf("status" to HabitStatus.BENCH_POOL.name)).getOrThrow()
            vm.habitsState.first { state -> state is DataState.Success && state.data.any {
                it.id == sleep.id && it.resolvedStatus() == HabitStatus.BENCH_POOL
            } }
            vm.refreshSleepInsight(morning + 86_400_000).join()
            assertNull(vm.privacySandbox.sleepInsight("2026-12-29").first())
            assertEquals(snapshot.ledger, repository.observeLedger().first())
        } finally {
            second.viewModelScope.cancel()
        }
    }

    @Test
    fun previousReleaseSleepLedgerBlocksASecondSettlementEvenWhenLocalDateIsOlder() = runBlocking {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val original = repository.loadSnapshotForMigration()
        val habit = original.habits.single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        val morning = Calendar.getInstance().apply { clear(); set(2026, 11, 28, 6, 30) }.timeInMillis
        val time = Timestamp(Date(morning + 1000))
        val entry = ScoreLedgerEntry(id = "legacy", delta = -5, scoreBefore = 80, scoreAfter = 75,
            reason = "早睡回溯违约：${habit.title}", sourceModule = LedgerSourceModule.EARLY_SLEEP.name,
            createdAt = time, updatedAt = time)
        val before = original.copy(profile = original.profile!!.copy(ruleScore = 75), ledger = listOf(entry))
        repository.restoreSnapshot(before)
        val vm = viewModel.value
        vm.privacySandbox.setLastSleepAuditDate("2026-12-27")
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.refreshSleepInsight(morning + 2000).join()
        assertEquals(before, repository.loadSnapshotForMigration())
        assertEquals("2026-12-28", vm.privacySandbox.lastSleepAuditDate.first())
    }

    @Test
    fun preWindowUseIsClippedAndStoppedClosesSessionWithoutPause() {
        val report = audit(
            UsageEventSample("app.earlier", Event.ACTIVITY_RESUMED, bedtime - 600_000),
            UsageEventSample("app.earlier", Event.ACTIVITY_PAUSED, bedtime - 60_000),
            UsageEventSample("app.video", Event.ACTIVITY_RESUMED, bedtime - 15_000),
            UsageEventSample("app.video", Event.ACTIVITY_STOPPED, bedtime + 181_000)
        )
        assertEquals(181L, report.totalActiveSeconds)
        assertEquals(0, report.briefWakeupsCount)
        assertEquals("app.video", report.topOffenderPackage)
        assertTrue(report.violated)
    }

    @Test
    fun openSessionEndsAt0630AndExactlyThreeMinutesAreAllowed() {
        val report = audit(
            UsageEventSample("app.video", Event.ACTIVITY_RESUMED, morning - 180_000),
            UsageEventSample("app.later", Event.ACTIVITY_RESUMED, morning)
        )
        assertEquals(180L, report.totalActiveSeconds)
        assertFalse(report.violated)
        assertEquals(0, report.briefWakeupsCount)
    }

    @Test
    fun shortWakeupsSystemPackagesAndSelfDoNotIncreaseUsage() {
        val report = audit(
            UsageEventSample("com.android.systemui", Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample("com.google.android.deskclock", Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample(context.packageName, Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample("app.clock", Event.ACTIVITY_RESUMED, bedtime),
            UsageEventSample("app.clock", Event.ACTIVITY_PAUSED, bedtime + 29_999),
            UsageEventSample("app.clock", Event.ACTIVITY_STOPPED, bedtime + 31_000),
            UsageEventSample("app.chat", Event.ACTIVITY_RESUMED, morning - 30_000)
        )
        assertEquals(30L, report.totalActiveSeconds)
        assertEquals(1, report.briefWakeupsCount)
        assertEquals("app.chat", report.topOffenderPackage)
        assertFalse(report.violated)
    }

    private fun recordUsage(start: Long, end: Long) {
        val usage = shadowOf(context.getSystemService(UsageStatsManager::class.java))
        usage.addEvent(EventBuilder.buildEvent().setPackage("app.video")
            .setTimeStamp(start).setEventType(Event.ACTIVITY_RESUMED).build())
        usage.addEvent(EventBuilder.buildEvent().setPackage("app.video")
            .setTimeStamp(end).setEventType(Event.ACTIVITY_PAUSED).build())
    }

    @Test
    fun repeatedAuditRefreshesReportWithoutSettlingTwice() = runBlocking {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED
        )
        val end = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 6)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis > System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, -1)
        }
        val start = (end.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, 23)
        }.timeInMillis
        recordUsage(start - 5 * 3_600_000L, start + 240_000L)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val habit = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        val vm = viewModel.value
        vm.privacySandbox.setLastSleepAuditDate("2000-01-01")
        val priorActions = vm.privacySandbox.habitActions.first()
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.runEarlySleepBacktrack(habit)
        vm.runEarlySleepBacktrack(habit)
        val first = withTimeout(5_000) {
            vm.feedback.first { it.bannerMessage?.contains("仅刷新报告") == true }
        }
        val report = requireNotNull(first.lastSleepAudit)
        assertEquals(240L, report.totalActiveSeconds)
        assertTrue(report.violated)
        assertEquals(priorActions, vm.privacySandbox.habitActions.first())
        assertNull(first.bannerUndo)
        assertEquals(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(end.time),
            LocalPrivacySandbox(context).lastSleepAuditDate.first())
        val settled = repository.loadSnapshotForMigration()
        assertEquals(75, settled.profile!!.ruleScore)
        assertEquals(1, settled.ledger.size)
        assertEquals(1, settled.debts.size)
        assertEquals(1, settled.habits.single { it.id == habit.id }.recentFailures)

        recordUsage(start + 300_000L, start + 360_000L)
        vm.clearMessages()
        vm.runEarlySleepBacktrack(habit)
        val refreshed = withTimeout(5_000) { vm.feedback.first { it.bannerMessage != null } }
        assertEquals(300L, refreshed.lastSleepAudit!!.totalActiveSeconds)
        assertEquals(settled, repository.loadSnapshotForMigration())
    }

    @Test
    fun deniedUsageAccessDoesNotSettleAndGrantingAccessRewardsOnlyOnce() = runBlocking {
        val access = shadowOf(context.getSystemService(AppOpsManager::class.java))
        access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val habit = repository.observeHabits().first().single { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
        val vm = viewModel.value
        val priorDate = "2000-01-01"
        vm.privacySandbox.setLastSleepAuditDate(priorDate)
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.runEarlySleepBacktrack(habit)
        withTimeout(5_000) { vm.feedback.first { it.errorMessage != null } }
        assertEquals(priorDate, vm.privacySandbox.lastSleepAuditDate.first())
        assertTrue(repository.observeLedger().first().isEmpty())

        access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        vm.runEarlySleepBacktrack(habit)
        withTimeout(5_000) { vm.feedback.first { it.bannerMessage != null } }
        vm.viewModelScope.cancel()
        val reopened = LocalGuestQiFeiRepository(context)
        val next = QiFeiViewModel(context, "游客", reopened)
        try {
            next.profileState.first { it is DataState.Success && it.data != null }
            next.runEarlySleepBacktrack(habit)
            withTimeout(5_000) { next.feedback.first { it.bannerMessage?.contains("仅刷新报告") == true } }
            val snapshot = reopened.loadSnapshotForMigration()
            val profile = requireNotNull(snapshot.profile)
            assertEquals(85, profile.ruleScore)
            assertEquals(1, profile.streakDays)
            assertEquals(1, snapshot.ledger.size)
            assertEquals(1, snapshot.habits.single { it.id == habit.id }.recentSuccesses)
            assertTrue(snapshot.debts.isEmpty())
        } finally {
            next.viewModelScope.cancel()
        }
    }

    @Test
    fun fourthActiveHabitStaysOnBench() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.createHabit(HabitRule(title = "第三项")).getOrThrow()
        val benchId = repository.createHabit(HabitRule(title = "第四项", status = HabitStatus.BENCH_POOL.name)).getOrThrow()
        val vm = viewModel.value
        val habits = vm.habitsState.first { it is DataState.Success }
        val bench = (habits as DataState.Success).data.single { it.id == benchId }
        vm.setHabitStatus(bench, HabitStatus.ACTIVE)
        val feedback = withTimeout(5_000) {
            vm.feedback.first { it.errorMessage != null || it.bannerMessage != null }
        }
        val updated = repository.observeHabits().first()
        assertEquals(3, updated.count { it.resolvedStatus() == HabitStatus.ACTIVE })
        assertEquals(HabitStatus.BENCH_POOL, updated.single { it.id == benchId }.resolvedStatus())
        assertEquals(
            "防暴走初筛生效：同时最多保持 3 个活跃习惯，请先将其他习惯移入休眠态后再启用",
            feedback.errorMessage ?: feedback.bannerMessage
        )
        vm.setHabitStatus(updated.first { it.resolvedStatus() == HabitStatus.ACTIVE }, HabitStatus.DORMANT)
        withTimeout(5_000) {
            vm.habitsState.first { state ->
                state is DataState.Success && state.data.count { it.resolvedStatus() == HabitStatus.ACTIVE } == 2
            }
        }
        vm.setHabitStatus(bench, HabitStatus.ACTIVE)
        val promoted = withTimeout(5_000) {
            repository.observeHabits().first { list -> list.single { it.id == benchId }.resolvedStatus() == HabitStatus.ACTIVE }
        }
        assertEquals(3, promoted.count { it.resolvedStatus() == HabitStatus.ACTIVE })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun draftsSaveAfterIdleAndFlushOnLeavingWorkspace() = runComposeUiTest {
        var session by mutableStateOf(SocraticSession(id = "thinking"))
        var visible by mutableStateOf(true)
        val drafts = mutableListOf<Pair<String, String>>()
        val explanations = mutableListOf<String>()
        setContent {
            if (visible) {
                SocraticStudioScreen(
                    profile = null, sessions = listOf(session), clues = emptyList(), cards = emptyList(),
                    aiBusy = false, busyMessage = "", circuitBreakerDialog = null,
                    onToggleMentorStyle = {}, onStartSession = { _, _, _, _ -> },
                    onSaveDraft = { _, draft, stuck -> drafts.add(draft to stuck) },
                    onSaveFeynmanDraft = { _, text -> explanations.add(text) },
                    onRequestHint = { _, _, _, _, _ -> }, onDowngradeBaseline = {},
                    onDismissCircuitBreaker = {}, onEnterFeynman = { _, _, _ -> },
                    onSubmitFeynman = { _, _, _ -> }
                )
            }
        }
        onNodeWithText("直接看答案").assertDoesNotExist()
        mainClock.autoAdvance = false
        onNodeWithTag("socratic_draft_input").performTextReplacement("尝试归纳")
        mainClock.advanceTimeBy(600)
        onNodeWithTag("socratic_stuck_input").performTextReplacement("边界条件")
        mainClock.advanceTimeBy(600)
        assertTrue(drafts.isEmpty())
        mainClock.advanceTimeBy(300)
        assertEquals(listOf("尝试归纳" to "边界条件"), drafts)
        onNodeWithTag("socratic_draft_input").performTextReplacement("换用反证法")
        visible = false
        mainClock.advanceTimeByFrame()
        assertEquals("换用反证法" to "边界条件", drafts.last())

        mainClock.autoAdvance = true
        session = session.copy(state = SocraticState.FEYNMAN_POLISH.name)
        visible = true
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithTag("feynman_input").performTextReplacement("第一次复述")
        mainClock.advanceTimeBy(900)
        onNodeWithTag("feynman_input").performTextReplacement("补充说明")
        visible = false
        mainClock.advanceTimeByFrame()
        assertEquals(listOf("第一次复述", "补充说明"), explanations)
        assertEquals(2, drafts.size)
    }

    @Test
    fun savedDraftsSurviveReopeningTheGuestRepository() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.createSession(SocraticSession()).getOrThrow()
        val session = repository.observeSessions().first().single()
        val vm = viewModel.value
        vm.saveSessionDraft(session, "先验证最小的两个例子", "递推的起点")
        // 保存方法异步返回。游客仓库写完文件才发布新会话，等到通知再切换阶段和重开仓库。
        withTimeout(5000) { repository.observeSessions().first { it.single().draftText.isNotEmpty() } }
        repository.updateSession(session.id, mapOf("state" to SocraticState.FEYNMAN_POLISH.name)).getOrThrow()
        val polishing = repository.observeSessions().first().single()
        vm.saveFeynmanDraft(polishing, "每次多出一层，所以用上一层的结果推算")
        withTimeout(5000) { repository.observeSessions().first { it.single().feynmanDraft.isNotEmpty() } }
        val saved = repository.loadSnapshotForMigration().sessions.single()
        assertEquals("先验证最小的两个例子", saved.draftText)
        assertEquals("递推的起点", saved.stuckPoint)
        assertEquals("每次多出一层，所以用上一层的结果推算", saved.feynmanDraft)
        assertEquals(saved, LocalGuestQiFeiRepository(context).loadSnapshotForMigration().sessions.single())
    }

    @Test
    fun interruptedAssessmentReturnsToPreviousHintWithoutLosingDraft() = runBlocking {
        val vm = viewModel.value
        repository.createSession(SocraticSession(state = SocraticState.HINT_L1.name)).getOrThrow()
        val session = repository.observeSessions().first().single()
        val draft = "我先按子问题分解题目，写出递推关系后发现有重复计数"
        val interruption = launch(Dispatchers.Unconfined) {
            repository.observeSessions().first { it.single().resolvedState() == SocraticState.ASSESSING_EFFORT }
            vm.viewModelScope.cancel()
        }
        vm.requestNextSocraticHint(session, draft, "边界如何去重", null)
        withTimeout(5_000) {
            interruption.join()
            vm.feedback.first { !it.aiBusy }
        }
        val restored = repository.observeSessions().first().single()
        assertEquals(SocraticState.HINT_L1, restored.resolvedState())
        assertEquals(draft, restored.draftText)
        assertTrue(restored.hintL2.isEmpty())
    }

    @Test
    fun disconnectedSessionWriteCannotLeaveAssessmentBusy() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val requestedStates = mutableListOf<String>()
        val offline = object : QiFeiDataSource by repository {
            override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> {
                requestedStates.add(fields.getValue("state") as String)
                awaitCancellation() // The device queued the write but the server never acknowledged it.
            }
        }
        val vm = QiFeiViewModel(context, "游客", offline)
        try {
            vm.requestNextSocraticHint(
                SocraticSession(id = "offline"), "按当前边界条件推导，我无法证明最后一步等价", "如何验证等价", null
            )
            testScheduler.advanceTimeBy(30_000)
            assertEquals(listOf(SocraticState.ASSESSING_EFFORT.name, SocraticState.LOCKED.name), requestedStates)
            assertFalse(vm.feedback.value.aiBusy)
            assertTrue(vm.feedback.value.errorMessage.orEmpty().isNotBlank())
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
