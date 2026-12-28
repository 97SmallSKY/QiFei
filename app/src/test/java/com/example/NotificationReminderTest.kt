package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Looper
import android.os.Vibrator
import android.provider.AlarmClock
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runEmptyComposeUiTest
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.domain.DelayedReviewItem
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.ReviewStatus
import com.example.notify.QiFeiNotificationManager
import com.example.notify.Reminder
import com.example.notify.HabitReminderConfig
import com.example.notify.HabitReminderMode
import com.example.notify.ReminderAlarmReceiver
import com.example.notify.ReminderKind
import com.example.notify.ReminderScheduler
import com.example.notify.ReminderSettings
import com.example.notify.ReminderSettingsStore
import com.example.notify.SystemAlarmBridge
import com.example.notify.UrgentAlarmPlayer
import com.example.notify.UrgentReminderActivity
import com.example.notify.UrgentReminderScreen
import com.example.notify.nextTriggerAtMs
import com.example.notify.reminderData
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class NotificationReminderTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun resetSettings() {
        runBlocking { context.reminderData.edit { it.clear() } }
    }

    @Test
    fun legacyEveningSwitchDoesNotDisableMedicineOrWeeklyDefaults() = runBlocking {
        val scheduler = ReminderScheduler(context)
        val settings = ReminderSettings(habitEveningReminderEnabled = false)
        scheduler.saveSettings(settings)
        val medicine = HabitRule(id = "med", title = "按时吃药", moduleType = "DEEP_THINKING", unit = "次/天")
        val weekly = medicine.copy(id = "weekly", title = "深度思考", unit = "题/周", targetValue = 2)
        val queue = shadowOf(context.getSystemService(AlarmManager::class.java)!!)
        scheduler.updateReminders("guest_local", listOf(medicine, weekly), emptySet(), emptyList())
        assertEquals(2, queue.scheduledAlarms.size)
        scheduler.saveHabitReminder("guest_local", "med", HabitReminderConfig(enabled = false))
        assertEquals(1, queue.scheduledAlarms.size)
        scheduler.saveSettings(settings.copy(remindersEnabled = false))
        assertTrue(queue.scheduledAlarms.isEmpty())
    }

    @Test
    fun sleepTracksCutoffAndWeeklyAndPeriodRemindersUseCalendarDays() {
        fun at(day: Int, h: Int, m: Int = 0) = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, day, h, m)
        }.timeInMillis
        val monday = at(21, 7)
        val sleep = HabitRule(id = "sleep", moduleType = "EARLY_SLEEP", sleepCutoffHour = 23, sleepCutoffMinute = 30)
        val config = HabitReminderConfig.forHabit(sleep)
        assertEquals(listOf(at(21, 22, 30)), config.triggers(sleep, monday))
        assertEquals(listOf(at(21, 23, 15)), config.triggers(sleep.copy(sleepCutoffHour = 0, sleepCutoffMinute = 15), monday))
        val weekly = HabitRule(id = "think", title = "深度思考", moduleType = "DEEP_THINKING", unit = "题/周", targetValue = 2)
        assertEquals(listOf(at(25, 19)), HabitReminderConfig.forHabit(weekly).triggers(weekly, monday))
        val monthly = weekly.copy(unit = "题/月")
        assertEquals(listOf(at(29, 19)), HabitReminderConfig.forHabit(monthly).triggers(monthly, monday))
        val medicine = HabitRule(id = "med", title = "按时吃药", moduleType = "DEEP_THINKING", unit = "次/天")
        assertEquals(listOf(at(21, 8)), HabitReminderConfig.forHabit(medicine).triggers(medicine, monday))
        val multi = HabitReminderConfig(mode = HabitReminderMode.DAILY_TIMES, times = listOf(8 to 0, 12 to 0, 20 to 0))
        assertEquals(listOf(at(22, 8), at(21, 12), at(21, 20)), multi.triggers(medicine, at(21, 9)))
    }

    @Test
    fun itemAlarmsHaveSeparateSlotsAndSkipCompletedWeeksAtFireTime() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val scheduler = ReminderScheduler(context)
        val goals = listOf(HabitRule(id = "med", title = "按时吃药", moduleType = "DEEP_THINKING", unit = "次/天"),
            HabitRule(id = "think", title = "深度思考", moduleType = "DEEP_THINKING", unit = "题/周", targetValue = 2))
        val config = HabitReminderConfig(times = listOf(8 to 0, 12 to 0, 20 to 0))
        val history = LocalPrivacySandbox(context)
        val now = System.currentTimeMillis()
        history.appendHabitCheckIn("think", now - 1)
        history.appendHabitCheckIn("think", now)
        scheduler.saveHabitReminder("guest_local", "med", config)
        scheduler.updateReminders("guest_local", goals, setOf("think"), emptyList())
        val queue = shadowOf(context.getSystemService(AlarmManager::class.java)!!)
        val items = queue.scheduledAlarms.map { Reminder.from(shadowOf(it.operation).savedIntent) }
            .filter { it.kind == ReminderKind.HABIT_ITEM }
        assertEquals(4, items.distinct().size)
        val scheduled = queue.scheduledAlarms.toList()
        scheduler.updateReminders("guest_local", goals.map { it.copy(recentSuccesses = 1) }, setOf("think"), emptyList())
        assertEquals(scheduled, queue.scheduledAlarms.toList())
        val notifications = context.getSystemService(NotificationManager::class.java)!!
        val weekly = items.single { it.id.startsWith("think:") }
        scheduler.fire(weekly, false)
        assertTrue(notifications.activeNotifications.isEmpty())
        // 调度摘要仍显示 2/2，撤销后的真实进度为 1/2。
        history.removeLastHabitCheckIn("think")
        scheduler.fire(weekly, false)
        assertTrue(notifications.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TEXT)!!.contains("1/2"))
        history.removeLastHabitCheckIn("think")
        scheduler.updateReminders("guest_local", goals, emptySet(), emptyList())
        scheduler.fire(weekly, false)
        assertTrue(notifications.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TEXT)!!.contains("0/2"))
        scheduler.updateReminders(null, null, emptySet(), null)
        assertTrue(queue.scheduledAlarms.isEmpty())
    }

    @Test
    fun dailyTriggerIsStrictlyInTheFutureAndRollsOverAtLocalMidnight() {
        val bedtime = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 31, 23, 15)
        }
        val today = bedtime.timeInMillis
        bedtime.add(Calendar.DAY_OF_MONTH, 1)
        val tomorrow = bedtime.timeInMillis
        val midnight = Calendar.getInstance().apply {
            clear()
            set(2027, Calendar.JANUARY, 1, 0, 0)
        }.timeInMillis
        assertEquals(today, nextTriggerAtMs(23, 15, today - 1))
        assertEquals(tomorrow, nextTriggerAtMs(23, 15, today))
        assertEquals(tomorrow, nextTriggerAtMs(23, 15, today + 1))
        assertEquals(midnight, nextTriggerAtMs(0, 0, midnight - 1))
    }

    @Test
    fun settingsStartWithOptInAlarmsAndPersistEverySwitchAndTime() = runBlocking {
        val store = ReminderSettingsStore(context)
        val defaults = ReminderSettings(
            remindersEnabled = true, forcedModeEnabled = false, autoSyncSystemAlarm = false,
            bedtimeReminderEnabled = true, bedtimeHour = 23, bedtimeMinute = 15, bedtimeForced = true,
            habitEveningReminderEnabled = true, habitHour = 21, habitMinute = 0, habitForced = false,
            reviewUnlockReminderEnabled = true, reviewForced = false,
            forcedVibrateOnly = false, snoozeMinutes = 10
        )
        assertEquals(defaults, store.settings.first())
        val changed = ReminderSettings(
            remindersEnabled = false, forcedModeEnabled = true, autoSyncSystemAlarm = true,
            bedtimeReminderEnabled = false, bedtimeHour = 0, bedtimeMinute = 5, bedtimeForced = false,
            habitEveningReminderEnabled = false, habitHour = 20, habitMinute = 45, habitForced = true,
            reviewUnlockReminderEnabled = false, reviewForced = true,
            forcedVibrateOnly = true, snoozeMinutes = 15
        )
        for (settings in listOf(changed, changed.copy(snoozeMinutes = 5), defaults)) {
            store.save(settings)
            assertEquals(settings, ReminderSettingsStore(context).settings.first())
        }
    }

    @Test
    fun systemClockReceivesLocalTimeLabelRepeatDaysAndSkipUiPreference() {
        val requests = mutableListOf<Intent>()
        val clock = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                requests.add(Intent(intent))
            }
        }
        val days = listOf(Calendar.MONDAY, Calendar.FRIDAY)
        SystemAlarmBridge.createSystemAlarm(clock, 23, 15, "早睡提醒", days)
        val alarm = requests.single()
        assertEquals(AlarmClock.ACTION_SET_ALARM, alarm.action)
        assertEquals(23, alarm.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(15, alarm.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        assertEquals("早睡提醒", alarm.getStringExtra(AlarmClock.EXTRA_MESSAGE))
        assertEquals(days, alarm.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS))
        assertTrue(alarm.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false))
        SystemAlarmBridge.openSystemAlarms(clock)
        assertEquals(AlarmClock.ACTION_SHOW_ALARMS, requests.last().action)
    }

    @Test
    fun blockedSilentAlarmOpensConfirmationAndMissingClockReturnsAnExplanation() {
        val attempts = mutableListOf<Boolean>()
        var installed = true
        val clock = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                val silent = intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, true)
                attempts.add(silent)
                if (!installed) throw ActivityNotFoundException()
                if (silent) throw SecurityException()
            }
        }
        SystemAlarmBridge.createSystemAlarm(clock, 0, 5, "一次抽查")
        assertEquals(listOf(true, false), attempts)
        attempts.clear()
        installed = false
        val result = SystemAlarmBridge.createSystemAlarm(clock, 0, 5, "一次抽查")
        assertEquals(listOf(true, false), attempts)
        assertTrue(result.message.contains("当前设备未找到系统时钟应用"))
    }

    @Test
    fun gentleAndUrgentNotificationsHaveIndependentChannelsAndOnlyAlarmsStayOngoing() {
        QiFeiNotificationManager.createChannels(context)
        val channels = context.getSystemService(NotificationManager::class.java)!!
        val reminder = Reminder(ReminderKind.BEDTIME, reason = "距离熄灯还有 15 分钟")
        val settings = ReminderSettings(forcedModeEnabled = true, snoozeMinutes = 5)
        val gentle = QiFeiNotificationManager.build(context, reminder, false, settings)
        assertEquals("qifei_gentle_reminders", gentle.channelId)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channels.getNotificationChannel(gentle.channelId).importance)
        assertEquals(0, gentle.flags and Notification.FLAG_ONGOING_EVENT)
        assertNull(gentle.fullScreenIntent)

        val urgent = QiFeiNotificationManager.build(context, reminder, true, settings)
        assertEquals("qifei_urgent_reminders", urgent.channelId)
        val channel = channels.getNotificationChannel(urgent.channelId)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertTrue(channel.shouldVibrate())
        assertTrue(urgent.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(Notification.CATEGORY_ALARM, urgent.category)
        assertEquals(Notification.VISIBILITY_PUBLIC, urgent.visibility)
        assertNotNull(urgent.fullScreenIntent)
        assertEquals(UrgentReminderActivity::class.java.name, shadowOf(urgent.fullScreenIntent).savedIntent.component?.className)
        assertTrue(urgent.actions.any { "5 分钟" in it.title })
        assertTrue(urgent.actions.any { "已处理" in it.title })
    }

    @Test
    fun fullScreenIntentOpensTheAlarmWithItsReasonAndAWorkingMuteButton() = runEmptyComposeUiTest {
        val reminder = Reminder(ReminderKind.HABIT, reason = "还有 2 个习惯待完成")
        val settings = ReminderSettings(forcedModeEnabled = true, forcedVibrateOnly = true, snoozeMinutes = 15)
        val notification = QiFeiNotificationManager.build(context, reminder, true, settings)
        val intent = shadowOf(notification.fullScreenIntent).savedIntent
        Robolectric.buildActivity(UrgentReminderActivity::class.java, intent).setup().use {
            onNodeWithText(reminder.title).assertExists()
            onNodeWithText(reminder.reason).assertExists()
            onNodeWithText("延后 15 分钟再响铃").assertExists()
            onNodeWithText("静音").performClick()
            onNodeWithText("已静音").assertExists()
        }
    }

    @Test
    fun alarmScreenDispatchesEachButtonToItsOwnAction() = runComposeUiTest {
        val actions = mutableListOf<String>()
        setContent {
            QiFeiTheme {
                UrgentReminderScreen(
                    reminder = Reminder(ReminderKind.TEST), snoozeMinutes = 5,
                    onMute = { actions.add("mute") }, onHandle = { actions.add("handle") },
                    onSnooze = { actions.add("snooze") }, onSkip = { actions.add("skip") }
                )
            }
        }
        onNodeWithText("静音").performClick()
        onNodeWithText("立即进入处理").performScrollTo().performClick()
        onNodeWithText("延后 5 分钟再响铃").performScrollTo().performClick()
        onNodeWithText("今日先跳过本次").performScrollTo().performClick()
        assertEquals(listOf("mute", "handle", "snooze", "skip"), actions)
    }

    @Test
    fun onlyAudibleAlarmsTakeAudioFocusAndStopReleasesPlaybackAndVibration() {
        val alarm = UrgentAlarmPlayer(context)
        val audio = shadowOf(context.getSystemService(AudioManager::class.java)!!)
        val vibrator = shadowOf(context.getSystemService(Vibrator::class.java)!!)
        alarm.start(vibrateOnly = true)
        assertNull(audio.lastAudioFocusRequest)
        assertTrue(vibrator.isVibrating)
        alarm.stop()
        assertFalse(vibrator.isVibrating)

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(context, uri), ShadowMediaPlayer.MediaInfo(5000, 0))
        lateinit var player: MediaPlayer
        ShadowMediaPlayer.setCreateListener { created, _ -> player = created }
        alarm.start(vibrateOnly = false)
        shadowOf(Looper.getMainLooper()).idle()
        val focus = audio.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioAttributes.USAGE_ALARM, focus.audioAttributes.usage)
        assertTrue(player.isLooping)
        assertTrue(player.isPlaying)
        alarm.stop()
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(player).state)
        assertEquals(focus, audio.lastAbandonedAudioFocusRequest)
        assertFalse(vibrator.isVibrating)
    }

    @Test
    fun notesSettingsExposePermissionsThreeScenesAndDeviceTests() = runComposeUiTest {
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, {}, {}, { _, _ -> }, {})
            }
        }
        onNodeWithTag("archive_settings").performClick()
        for (tag in listOf("perm_row_notifications", "perm_row_exact", "perm_row_full_screen")) {
            onNodeWithTag(tag).assertHasClickAction()
        }
        onNodeWithTag("archive_reminders").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("强制通知模式").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("强制通知模式").assertIsOff()
        onNodeWithText("自动同步创建手机系统闹钟").assertIsOff()
        onAllNodesWithText("写入系统闹钟").assertCountEquals(3)
        for (tag in listOf("test_gentle", "test_urgent", "test_system_alarm")) {
            onNodeWithTag(tag).assertHasClickAction()
        }
    }

    @Test
    fun bothModesFallBackToIdleAlarmsWithoutExactAccessAndUpgradeWhenGranted() {
        val alarms = context.getSystemService(AlarmManager::class.java)!!
        val scheduler = ReminderScheduler(context)
        val pending = PendingIntent.getBroadcast(
            context, 1, Intent("test").setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val time = System.currentTimeMillis() + 60_000
        for (allowed in listOf(false, true)) {
            ShadowAlarmManager.setCanScheduleExactAlarms(allowed)
            for (urgent in listOf(false, true)) {
                scheduler.scheduleExactOrFallback(time, pending, urgent)
                val scheduled = shadowOf(alarms).scheduledAlarms.single()
                assertEquals(time, scheduled.triggerAtMs)
                assertTrue(scheduled.isAllowWhileIdle)
                assertEquals(if (allowed) ShadowAlarmManager.WINDOW_EXACT else ShadowAlarmManager.WINDOW_HEURISTIC,
                    scheduled.windowLengthMs)
                assertEquals(allowed && urgent, scheduled.alarmClockInfo != null)
            }
        }
    }

    @Test
    fun twoReviewsAndSnoozeSurviveRestartWithoutDuplicatingDailyReminders() = runBlocking {
        val alarms = context.getSystemService(AlarmManager::class.java)!!
        val queue = shadowOf(alarms)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val scheduler = ReminderScheduler(context)
        val now = System.currentTimeMillis()
        val first = DelayedReviewItem(id = "first", status = ReviewStatus.WAITING.name, unlockEpochMs = now + 3_600_000)
        val second = first.copy(id = "second", unlockEpochMs = now + 7_200_000)
        val settings = ReminderSettings(forcedModeEnabled = true, reviewForced = true)
        scheduler.saveSettings(settings)
        scheduler.updateReminders("guest_local", emptyList(), emptySet(), listOf(first, second))
        scheduler.snooze(Reminder(ReminderKind.BEDTIME), 15)
        assertEquals(5, queue.scheduledAlarms.size)
        alarms.cancelAll()
        ReminderScheduler(context).restore()
        val restored = queue.scheduledAlarms
        assertEquals(5, restored.size)
        assertEquals(4, restored.count { it.alarmClockInfo != null })
        assertTrue(restored.any { it.triggerAtMs == first.unlockEpochMs })
        assertTrue(restored.any { it.triggerAtMs == second.unlockEpochMs })
        assertTrue(restored.any { it.triggerAtMs in (now + 900_000)..(System.currentTimeMillis() + 900_000) })
        scheduler.updateReminders("guest_local", null, emptySet(), listOf(second))
        assertEquals(4, queue.scheduledAlarms.size)
        scheduler.saveSettings(settings.copy(remindersEnabled = false))
        assertTrue(queue.scheduledAlarms.isEmpty())
        scheduler.saveSettings(settings)
        assertEquals(3, queue.scheduledAlarms.size)
        scheduler.updateReminders(null, null, emptySet(), null)
        assertTrue(queue.scheduledAlarms.isEmpty())
        assertNull(ReminderSettingsStore(context).nextReview.first())
    }

    @Test
    fun onlyUnfinishedActiveHabitsNotifyAndGentleSnoozeNeverBecomesAnAlarm() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val scheduler = ReminderScheduler(context)
        val notifications = context.getSystemService(NotificationManager::class.java)!!
        val habit = Reminder(ReminderKind.HABIT)
        val goals = listOf(HabitRule(id = "active"), HabitRule(id = "bench", status = HabitStatus.BENCH_POOL.name))
        scheduler.updateReminders("guest_local", goals, setOf("active"), emptyList())
        scheduler.fire(habit, false)
        assertTrue(notifications.activeNotifications.isEmpty())
        scheduler.updateReminders("guest_local", goals, emptySet(), emptyList())
        scheduler.fire(habit, false)
        val posted = notifications.activeNotifications.single().notification
        assertEquals("你有 1 个习惯待完成", posted.extras.getString(Notification.EXTRA_TEXT))
        val clicked = shadowOf(posted.actions.first().actionIntent).savedIntent
        assertEquals(10, clicked.getIntExtra("snoozeMinutes", 0))
        QiFeiNotificationManager.cancel(context, habit)
        val gentle = Reminder(ReminderKind.TEST_GENTLE)
        scheduler.snooze(gentle, 5)
        scheduler.fire(gentle, true)
        assertNull(notifications.activeNotifications.single().notification.fullScreenIntent)
    }

    @Test
    fun changingTimesSyncsDailyAlarmsOnceAndReviewWritesOneNonRepeatingAlarm() = runBlocking {
        val requests = mutableListOf<Intent>()
        val clock = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { requests.add(Intent(intent)) }
        }
        val scheduler = ReminderScheduler(clock)
        val enabled = ReminderSettings(autoSyncSystemAlarm = true)
        scheduler.saveSettings(enabled)
        assertTrue(requests.isEmpty())
        val changed = enabled.copy(bedtimeHour = 22, habitMinute = 45)
        scheduler.saveSettings(changed)
        scheduler.saveSettings(changed.copy(forcedModeEnabled = true))
        assertEquals(2, requests.size)
        assertEquals(22, requests.first().getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(45, requests.last().getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        requests.forEach { assertEquals((1..7).toList(), it.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS)) }
        scheduler.reviewSaved("review", System.currentTimeMillis() + 7_200_000, writeAlarm = true)
        assertEquals(3, requests.size)
        assertFalse(requests.last().hasExtra(AlarmClock.EXTRA_DAYS))
        assertEquals(ReminderKind.REVIEW.title, requests.last().getStringExtra(AlarmClock.EXTRA_MESSAGE))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun savingReviewSchedulesRealUnlockTimeWithoutWaitingForAnOpenScreen() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val repository = LocalGuestQiFeiRepository(context)
        val vm = QiFeiViewModel(context, "游客", repository)
        try {
            withTimeout(5000) {
                vm.profileState.first { it is DataState.Success && it.data != null }
                vm.createDelayedReviewCheckIn("抽查", "请复述", "概念", delayHours = 2)
                vm.feedback.first { it.bannerMessage != null }
            }
            val review = repository.observeReviews().first().single()
            val alarms = shadowOf(context.getSystemService(AlarmManager::class.java)!!)
            assertEquals(review.unlockEpochMs, alarms.scheduledAlarms.single().triggerAtMs)
            assertEquals(review.unlockEpochMs, ReminderSettingsStore(context).nextReview.first())
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun broadcastRestoresAlarmsAndUsesTheSnoozeDurationShownOnTheNotification() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val scheduler = ReminderScheduler(context)
        val alarms = context.getSystemService(AlarmManager::class.java)!!
        val notifications = context.getSystemService(NotificationManager::class.java)!!
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        scheduler.updateReminders("guest_local", emptyList(), emptySet(), emptyList())
        alarms.cancelAll()
        context.sendBroadcast(Intent(context, ReminderAlarmReceiver::class.java).setAction(Intent.ACTION_BOOT_COMPLETED))
        shadowOf(Looper.getMainLooper()).idle()
        withTimeout(5000) { while (shadowOf(alarms).scheduledAlarms.size != 2) delay(10) }

        val before = System.currentTimeMillis()
        scheduler.testUrgent()
        assertTrue(shadowOf(alarms).scheduledAlarms.any {
            it.alarmClockInfo != null && it.triggerAtMs in (before + 5000)..(System.currentTimeMillis() + 5000)
        })
        val reminder = Reminder(ReminderKind.TEST)
        scheduler.fire(reminder, false)
        val posted = notifications.activeNotifications.single().notification
        scheduler.saveSettings(ReminderSettings(snoozeMinutes = 5))
        val clickTime = System.currentTimeMillis()
        posted.actions.first().actionIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        withTimeout(5000) {
            while (shadowOf(alarms).scheduledAlarms.none {
                it.alarmClockInfo != null && it.triggerAtMs in (clickTime + 600_000)..(System.currentTimeMillis() + 600_000)
            }) delay(10)
        }
        assertTrue(notifications.activeNotifications.isEmpty())
        scheduler.fire(reminder, true)
        notifications.activeNotifications.single().notification.actions.last().actionIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        withTimeout(5000) { while (notifications.activeNotifications.isNotEmpty()) delay(10) }
    }

    @Test
    fun mergedManifestContainsReminderPermissionsAndNoBannedPermissions() {
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
        val permissions = context.packageManager.getPackageInfo(context.packageName, flags).requestedPermissions.orEmpty().toSet()
        assertTrue(permissions.containsAll(listOf(
            "android.permission.POST_NOTIFICATIONS", "android.permission.SCHEDULE_EXACT_ALARM",
            "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.USE_FULL_SCREEN_INTENT",
            "com.android.alarm.permission.SET_ALARM"
        )))
        for (permission in listOf("BIND_ACCESSIBILITY_SERVICE", "BIND_NOTIFICATION_LISTENER_SERVICE",
            "READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES")) {
            assertFalse(permission, "android.permission.$permission" in permissions)
        }
    }
}
