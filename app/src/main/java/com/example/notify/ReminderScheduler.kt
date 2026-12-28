package com.example.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.datastore.preferences.core.edit
import com.example.MainActivity
import com.example.data.DiagnosticEvent
import com.example.data.LocalPrivacySandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.domain.DelayedReviewItem
import com.example.domain.HabitCadence
import com.example.domain.HabitPeriodType
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.ReviewStatus
import java.util.Calendar
import kotlinx.coroutines.flow.first

internal fun nextTriggerAtMs(hour: Int, minute: Int, nowMs: Long = System.currentTimeMillis()): Long =
    Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        if (timeInMillis <= nowMs) add(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

internal class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val store = ReminderSettingsStore(context)
    private val local = context.applicationContext.reminderData
    private val bedtime = Reminder(ReminderKind.BEDTIME)
    private val evening = Reminder(ReminderKind.HABIT)

    fun scheduleExactOrFallback(triggerAtMs: Long, pendingIntent: PendingIntent, urgent: Boolean = false): Boolean {
        try {
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                if (urgent) {
                    val show = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE)
                    alarms.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, show), pendingIntent)
                    notifyLog(context, DiagnosticEvent.REMINDER_CLOCK)
                } else {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                    notifyLog(context, DiagnosticEvent.REMINDER_EXACT)
                }
                return true
            }
        } catch (_: SecurityException) {
            // 系统拒绝精准预约时，继续尝试普通定时。
            notifyLog(context, DiagnosticEvent.EXACT_OFF)
        }
        return try {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            notifyLog(context, DiagnosticEvent.REMINDER_FALLBACK)
            true
        } catch (_: SecurityException) {
            notifyLog(context, DiagnosticEvent.REMINDER_DENIED)
            false
        }
    }

    private fun schedule(reminder: Reminder, at: Long, settings: ReminderSettings, delayed: Boolean = false,
                         itemForced: Boolean? = null): Boolean {
        val operation = ReminderAlarmReceiver.trigger(context, reminder, delayed)
        if (!settings.enabled(reminder.kind)) {
            alarms.cancel(operation)
            QiFeiNotificationManager.cancel(context, reminder)
            return false
        }
        return scheduleExactOrFallback(at, operation, if (itemForced == null) settings.urgent(reminder.kind)
            else settings.forcedModeEnabled && itemForced)
    }

    private fun daily(reminder: Reminder, settings: ReminderSettings) {
        val at = if (reminder.kind == ReminderKind.BEDTIME) nextTriggerAtMs(settings.bedtimeHour, settings.bedtimeMinute)
            else nextTriggerAtMs(settings.habitHour, settings.habitMinute)
        schedule(reminder, at, settings)
    }

    suspend fun saveSettings(settings: ReminderSettings): String {
        val old = store.settings.first()
        store.save(settings)
        restore()
        val results = mutableListOf<String>()
        if (settings.autoSyncSystemAlarm && settings.remindersEnabled) {
            if (settings.bedtimeReminderEnabled && (!old.bedtimeReminderEnabled ||
                    settings.bedtimeHour != old.bedtimeHour || settings.bedtimeMinute != old.bedtimeMinute)) {
                results += SystemAlarmBridge.daily(context, settings.bedtimeHour, settings.bedtimeMinute, bedtime.title).message
            }
            if (settings.habitEveningReminderEnabled && (!old.habitEveningReminderEnabled ||
                    settings.habitHour != old.habitHour || settings.habitMinute != old.habitMinute)) {
                results += SystemAlarmBridge.daily(context, settings.habitHour, settings.habitMinute, evening.title).message
            }
        }
        return results.joinToString("。").ifEmpty { "提醒设置已保存" }
    }

    suspend fun reviewSaved(id: String, unlockEpochMs: Long, writeAlarm: Boolean): String {
        val settings = store.settings.first()
        local.edit { it[reviewKey(id)] = unlockEpochMs }
        val review = Reminder(ReminderKind.REVIEW, id)
        schedule(review, unlockEpochMs, settings)
        return if (writeAlarm || (settings.autoSyncSystemAlarm && settings.enabled(ReminderKind.REVIEW))) {
            SystemAlarmBridge.createAt(context, unlockEpochMs, review.title).message
        } else ""
    }

    suspend fun saveHabitReminder(owner: String, id: String, config: HabitReminderConfig?) = withContext(Dispatchers.IO) {
        if (store.configs(owner).first()[id] == config) return@withContext
        store.putConfig(owner, id, config)
        if (local.data.first()[reminderOwner] == owner) restore()
    }

    private fun cancelItem(reminder: Reminder) {
        alarms.cancel(ReminderAlarmReceiver.trigger(context, reminder))
        alarms.cancel(ReminderAlarmReceiver.trigger(context, reminder, true))
        QiFeiNotificationManager.cancel(context, reminder)
    }

    suspend fun updateReminders(
        owner: String?, habits: List<HabitRule>?, completed: Set<String>, reviews: List<DelayedReviewItem>?,
        settingsRestored: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val previous = local.data.first()
        val changed = previous[reminderOwner] != owner
        val now = System.currentTimeMillis()
        val active = habits?.filter { it.resolvedStatus() == HabitStatus.ACTIVE }?.sortedBy { it.id }
        val encoded = active?.let(::encodeActiveHabits)
        val resets = active?.joinToString(",") {
            if (it.id in completed) HabitCadence.fromHabit(it).currentWindowBounds(now).second.toString() else "0"
        }
        val waiting = reviews?.filter { it.resolvedStatus() == ReviewStatus.WAITING }
        val ids = waiting?.mapTo(mutableSetOf()) { it.id }
        val known = previous.reviews()
        val reviewsChanged = waiting != null && (known.keys != ids || waiting.any {
            it.unlockEpochMs > now && known[it.id] != it.unlockEpochMs
        })
        val planChanged = settingsRestored || changed || (active != null && encoded != previous[activeHabitKey])
        if (!planChanged && !reviewsChanged && (active == null || resets == previous[habitResetTimes])) return@withContext
        val removedItems = decodeActiveHabits(previous[activeHabitKey]).filter { old ->
            changed || (active != null && active.none { it.id == old.id })
        }.map { it.id }
        for (id in removedItems) for (slot in 0..2) cancelItem(Reminder.habit(id, slot))
        val removed = previous.reviews().keys.filter { changed || (ids != null && it !in ids) }
        val dropped = previous.snoozes().keys.filter {
            changed || (it.kind == ReminderKind.HABIT_ITEM && it.id.substringBeforeLast(':') in removedItems) ||
                (it.kind == ReminderKind.REVIEW && ids != null && it.id !in ids)
        }
        val cancelled = removed.map { Reminder(ReminderKind.REVIEW, it) }.toMutableList()
        if (changed) cancelled.addAll(listOf(bedtime, evening))
        for (reminder in cancelled) {
            alarms.cancel(ReminderAlarmReceiver.trigger(context, reminder))
            QiFeiNotificationManager.cancel(context, reminder)
        }
        for (reminder in dropped) alarms.cancel(ReminderAlarmReceiver.trigger(context, reminder, true))
        local.edit { prefs ->
            if (changed) {
                prefs.remove(activeHabitKey)
                prefs.remove(reminderOwner)
                prefs.remove(habitResetTimes)
                prefs.remove(sleepCutoff)
                if (owner != null) prefs[reminderOwner] = owner
            }
            for (id in removed) prefs.remove(reviewKey(id))
            for (reminder in dropped) prefs.remove(snoozeKey(reminder))
            if (active != null) {
                prefs[activeHabitKey] = requireNotNull(encoded)
                prefs[habitResetTimes] = requireNotNull(resets)
                val sleep = active.firstOrNull { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }
                if (sleep == null) prefs.remove(sleepCutoff)
                else prefs[sleepCutoff] = sleep.sleepCutoffHour * 60 + sleep.sleepCutoffMinute
            }
            waiting?.forEach { prefs[reviewKey(it.id)] = if (it.unlockEpochMs > now) it.unlockEpochMs else 0L }
        }
        if (owner != null && (planChanged || reviewsChanged)) restore()
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        val settings = store.settings.first()
        val prefs = local.data.first()
        val owner = prefs[reminderOwner] ?: return@withContext
        val configs = store.configs(owner).first()
        val active = decodeActiveHabits(prefs[activeHabitKey])
        // 有独立计划时不再叠加旧版汇总通知。
        if (active.isEmpty()) {
            daily(bedtime, settings)
            daily(evening, settings)
        } else {
            alarms.cancel(ReminderAlarmReceiver.trigger(context, bedtime))
            alarms.cancel(ReminderAlarmReceiver.trigger(context, evening))
        }
        val items = mutableMapOf<Reminder, Boolean>()
        for (habit in active) {
            val config = configs[habit.id] ?: HabitReminderConfig.forHabit(habit, settings)
            val times = config.triggers(habit)
            for (slot in 0..2) {
                val reminder = Reminder.habit(habit.id, slot)
                val time = times.getOrNull(slot)
                if (time == null || !settings.remindersEnabled) cancelItem(reminder)
                else {
                    items[reminder] = config.forced
                    schedule(reminder, time, settings, itemForced = config.forced)
                }
            }
        }
        for ((id, time) in prefs.reviews()) {
            val review = Reminder(ReminderKind.REVIEW, id)
            if (time > 0) schedule(review, time, settings)
            else if (!settings.enabled(ReminderKind.REVIEW)) QiFeiNotificationManager.cancel(context, review)
        }
        for ((reminder, time) in prefs.snoozes()) {
            if ((reminder.kind == ReminderKind.HABIT_ITEM && reminder !in items) ||
                !schedule(reminder, time, settings, delayed = true, itemForced = items[reminder])) {
                local.edit { it.remove(snoozeKey(reminder)) }
            }
        }
    }

    suspend fun snooze(reminder: Reminder, minutes: Int) {
        val settings = store.settings.first()
        val at = System.currentTimeMillis() + minutes * 60_000L
        val forced = if (reminder.kind == ReminderKind.HABIT_ITEM) {
            val (owner, active) = store.active.first()
            val habit = active.find { it.id == reminder.id.substringBeforeLast(':') } ?: return
            val config = store.configs(owner ?: return).first()[habit.id] ?: HabitReminderConfig.forHabit(habit, settings)
            if (!config.enabled) return
            config.forced
        } else null
        if (schedule(reminder, at, settings, delayed = true, itemForced = forced)) {
            local.edit { it[snoozeKey(reminder)] = at }
            notifyLog(context, DiagnosticEvent.REMINDER_SNOOZED)
        }
    }

    suspend fun fire(reminder: Reminder, delayed: Boolean) {
        val settings = store.settings.first()
        val prefs = local.data.first()
        if (!settings.enabled(reminder.kind)) return
        if (delayed) {
            local.edit { it.remove(snoozeKey(reminder)) }
        } else if (reminder.kind == ReminderKind.REVIEW) {
            local.edit { it[reviewKey(reminder.id)] = 0L }
        } else if (reminder.kind == ReminderKind.BEDTIME || reminder.kind == ReminderKind.HABIT) {
            daily(reminder, settings)
        }
        var urgent = settings.urgent(reminder.kind)
        val reason = when (reminder.kind) {
            ReminderKind.HABIT_ITEM -> {
                val owner = prefs[reminderOwner] ?: return
                val id = reminder.id.substringBeforeLast(':')
                val slot = reminder.id.substringAfterLast(':').toInt()
                val active = decodeActiveHabits(prefs[activeHabitKey])
                val habit = active.firstOrNull { it.id == id } ?: return
                val config = store.configs(owner).first()[id] ?: HabitReminderConfig.forHabit(habit, settings)
                val now = System.currentTimeMillis()
                val next = config.triggers(habit, now).getOrNull(slot) ?: return
                if (!delayed) schedule(reminder, next, settings, itemForced = config.forced)
                urgent = settings.forcedModeEnabled && config.forced
                val cadence = HabitCadence.fromHabit(habit)
                val history = LocalPrivacySandbox(context, owner.takeUnless { it == "guest_local" })
                    .observeHabitCheckInHistory(id).first()
                val progress = cadence.progressInCurrentPeriod(history, now)
                val reset = prefs[habitResetTimes]?.split(',')?.getOrNull(active.indexOf(habit))?.toLongOrNull() ?: 0L
                if (cadence.periodType != HabitPeriodType.DAILY && (progress.completed || reset > now)) return
                when (config.mode) {
                    HabitReminderMode.BEFORE_SLEEP_CUTOFF -> {
                        val cutoff = "%02d:%02d".format(habit.sleepCutoffHour, habit.sleepCutoffMinute)
                        val at = Calendar.getInstance()
                        val left = Math.floorMod(habit.sleepCutoffHour * 60 + habit.sleepCutoffMinute -
                            at.get(Calendar.HOUR_OF_DAY) * 60 - at.get(Calendar.MINUTE), 1440)
                        val duration = if (left == 60) "1 小时" else "$left 分钟"
                        if (left in 1..config.offsetMinutes) "距离 $cutoff 熄灯还有 $duration，准备收心休息吧。"
                        else "$cutoff 熄灯，准备收心休息吧。"
                    }
                    HabitReminderMode.DAILY_TIMES -> {
                        val (hour, minute) = config.times[slot]
                        "%s时间到了（%02d:%02d）".format(habit.title, hour, minute)
                    }
                    HabitReminderMode.WEEKLY_BUFFER, HabitReminderMode.PERIOD_END_BUFFER -> {
                        val period = if (config.mode == HabitReminderMode.WEEKLY_BUFFER) "本周" else "本周期"
                        "「${habit.title}」$period" + "已完成 ${progress.doneCount}/${progress.targetCount} 次，" +
                            if (progress.remainingDays == 1) "今天是最后一天。" else "还有 ${progress.remainingDays - 1} 天缓冲时间。"
                    }
                }
            }
            ReminderKind.BEDTIME -> {
                notifyLog(context, DiagnosticEvent.BEDTIME_DUE)
                val cutoff = prefs[sleepCutoff]
                val now = Calendar.getInstance()
                val currentMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                val left = cutoff?.let { Math.floorMod(it - currentMinute, 24 * 60) }
                if (left != null && left in 1..180) "距离熄灯还有 $left 分钟" else "放下手机，准备休息吧。"
            }
            ReminderKind.HABIT -> {
                notifyLog(context, DiagnosticEvent.HABIT_DUE)
                val now = System.currentTimeMillis()
                val count = prefs[habitResetTimes].orEmpty().split(',').count { it.isNotEmpty() && it.toLong() <= now }
                if (count == 0) return
                "你有 $count 个习惯待完成"
            }
            ReminderKind.REVIEW -> {
                notifyLog(context, DiagnosticEvent.REVIEW_DUE)
                "你有 1 个已解锁的抽查，花 30 秒复述一下吧。"
            }
            ReminderKind.TEST_GENTLE -> {
                notifyLog(context, DiagnosticEvent.TEST_DUE)
                "普通通知测试，可滑动清除。"
            }
            ReminderKind.TEST -> {
                notifyLog(context, DiagnosticEvent.TEST_DUE)
                "强制闹铃测试。可以静音、延后或跳过本次。"
            }
        }
        QiFeiNotificationManager.show(context, reminder.copy(reason = reason), urgent, settings)
    }

    suspend fun testGentle(): String {
        val test = Reminder(ReminderKind.TEST_GENTLE, reason = "普通通知测试，可滑动清除。")
        return if (QiFeiNotificationManager.show(context, test, false, store.settings.first())) "已发送普通通知"
            else "请先开启通知权限和普通通知渠道"
    }

    suspend fun testUrgent(): String {
        val permissions = reminderPermissions(context)
        if (!QiFeiNotificationManager.canNotify(context, true, permissions)) return "请先开启通知权限和强制提醒渠道"
        val ok = schedule(Reminder(ReminderKind.TEST), System.currentTimeMillis() + 5_000, store.settings.first())
        return when {
            !ok -> "系统拒绝了定时请求"
            !permissions.exact -> "已预约测试，未授权精准定时，系统会延迟触发"
            !permissions.fullScreen -> "5 秒后提醒，未开启锁屏全屏权限，请点通知进入"
            else -> "已预约 5 秒后的闹铃，请立即锁屏"
        }
    }
}
