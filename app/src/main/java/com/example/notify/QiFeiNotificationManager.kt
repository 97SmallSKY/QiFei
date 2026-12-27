package com.example.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.data.DiagnosticEvent
import kotlinx.coroutines.flow.MutableStateFlow

internal object QiFeiNotificationManager {
    private const val GENTLE = "qifei_gentle_reminders"
    private const val URGENT = "qifei_urgent_reminders"
    val activeAlarm = MutableStateFlow<Int?>(null)

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val gentle = NotificationChannel(
            GENTLE, "日常习惯与复习提醒", NotificationManager.IMPORTANCE_DEFAULT
        )
        val urgent = NotificationChannel(
            URGENT, "强制提醒与闹铃 · 需处理", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            vibrationPattern = alarmPattern
            enableVibration(true)
            // 渠道音效无法逐条切换。响铃由全屏页控制，避免仅震动模式下仍有提示音。
            setSound(null, alarmAttributes)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannels(listOf(gentle, urgent))
    }

    fun build(
        context: Context, reminder: Reminder, urgent: Boolean, settings: ReminderSettings
    ): Notification {
        val intent = if (urgent) {
            reminder.intent(context, UrgentReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("forcedVibrateOnly", settings.forcedVibrateOnly)
                .putExtra("snoozeMinutes", settings.snoozeMinutes)
        } else reminder.mainIntent(context)
        val open = PendingIntent.getActivity(
            context, reminder.notificationId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismiss = ReminderAlarmReceiver.action(context, reminder)
        val builder = NotificationCompat.Builder(context, if (urgent) URGENT else GENTLE)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(reminder.title)
            .setContentText(reminder.reason)
            .setContentIntent(open)
            .setAutoCancel(!urgent)
            .setOngoing(urgent)
            .addAction(0, "延后 ${settings.snoozeMinutes} 分钟", ReminderAlarmReceiver.action(context, reminder, settings.snoozeMinutes))
            .addAction(0, "标记已处理", dismiss)
        if (urgent) {
            // Android 14 起，部分常驻通知仍能在解锁后清除。清除通知也要停止后台响铃。
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDeleteIntent(dismiss)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setVibrate(alarmPattern)
                .setFullScreenIntent(open, true)
        } else {
            builder.setDefaults(NotificationCompat.DEFAULT_SOUND)
        }
        return builder.build()
    }

    fun canNotify(context: Context, urgent: Boolean, permissions: ReminderPermissions): Boolean {
        createChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelBlocked = Build.VERSION.SDK_INT >= 26 &&
            manager.getNotificationChannel(if (urgent) URGENT else GENTLE).importance == NotificationManager.IMPORTANCE_NONE
        if (!permissions.notifications || channelBlocked) {
            notifyLog(context, DiagnosticEvent.NOTIFY_BLOCKED)
            return false
        }
        return true
    }

    fun show(context: Context, reminder: Reminder, urgent: Boolean, settings: ReminderSettings): Boolean {
        if (!canNotify(context, urgent, reminderPermissions(context))) return false
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(reminder.notificationId, build(context, reminder, urgent, settings))
        notifyLog(context, if (urgent) DiagnosticEvent.NOTIFY_URGENT_SENT else DiagnosticEvent.NOTIFY_GENTLE_SENT)
        return true
    }

    fun cancel(context: Context, reminder: Reminder) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(reminder.notificationId)
        activeAlarm.compareAndSet(reminder.notificationId, null)
    }
}
