package com.example.notify

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.DiagnosticEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ReminderAlarmReceiver : BroadcastReceiver() {
    internal companion object {
        private const val FIRE = "com.example.notify.FIRE"
        private const val REPEAT = "com.example.notify.REPEAT"
        private const val SNOOZE = "com.example.notify.SNOOZE"
        private const val HANDLED = "com.example.notify.HANDLED"

        fun trigger(context: Context, reminder: Reminder, delayed: Boolean = false) =
            pending(context, reminder, if (delayed) REPEAT else FIRE)

        fun action(context: Context, reminder: Reminder, snoozeMinutes: Int = 0) =
            pending(context, reminder, if (snoozeMinutes > 0) SNOOZE else HANDLED, snoozeMinutes)

        private fun pending(context: Context, reminder: Reminder, action: String, minutes: Int = 0): PendingIntent =
            PendingIntent.getBroadcast(context, reminder.notificationId,
                reminder.intent(context, ReminderAlarmReceiver::class.java).setAction(action).putExtra("snoozeMinutes", minutes),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val scheduler = ReminderScheduler(app)
                when (intent.action) {
                    SNOOZE, HANDLED -> {
                        val reminder = Reminder.from(intent)
                        QiFeiNotificationManager.cancel(app, reminder)
                        if (intent.action == SNOOZE) scheduler.snooze(reminder, intent.getIntExtra("snoozeMinutes", 10))
                        else notifyLog(app, DiagnosticEvent.REMINDER_HANDLED)
                    }
                    FIRE, REPEAT -> scheduler.fire(Reminder.from(intent), intent.action == REPEAT)
                    else -> {
                        notifyLog(app, DiagnosticEvent.REMINDER_RESTORE)
                        scheduler.restore()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
