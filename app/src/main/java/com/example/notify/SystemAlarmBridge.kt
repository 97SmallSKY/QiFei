package com.example.notify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.example.data.DiagnosticEvent
import java.util.Calendar

internal enum class SystemAlarmResult(val event: DiagnosticEvent) {
    REQUESTED(DiagnosticEvent.CLOCK_REQUESTED),
    CONFIRM(DiagnosticEvent.CLOCK_CONFIRM),
    OPENED(DiagnosticEvent.CLOCK_OPENED),
    MISSING(DiagnosticEvent.CLOCK_MISSING),
    DENIED(DiagnosticEvent.CLOCK_DENIED);

    val message get() = event.message
}

internal object SystemAlarmBridge {
    fun createSystemAlarm(
        context: Context, hour: Int, minute: Int, label: String,
        daysOfWeek: List<Int> = emptyList(), skipUi: Boolean = true
    ): SystemAlarmResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
        if (daysOfWeek.isNotEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(daysOfWeek))
        if (skipUi) {
            val result = launch(context, intent, SystemAlarmResult.REQUESTED)
            if (result == SystemAlarmResult.REQUESTED) return result
            intent.putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        return launch(context, intent, SystemAlarmResult.CONFIRM)
    }

    fun openSystemAlarms(context: Context) =
        launch(context, Intent(AlarmClock.ACTION_SHOW_ALARMS), SystemAlarmResult.OPENED)

    fun daily(context: Context, hour: Int, minute: Int, label: String) =
        createSystemAlarm(context, hour, minute, label, (Calendar.SUNDAY..Calendar.SATURDAY).toList())

    fun createAt(context: Context, timeMs: Long, label: String): SystemAlarmResult {
        val date = Calendar.getInstance().apply { timeInMillis = timeMs }
        return createSystemAlarm(context, date.get(Calendar.HOUR_OF_DAY), date.get(Calendar.MINUTE), label)
    }

    private fun launch(context: Context, intent: Intent, sent: SystemAlarmResult): SystemAlarmResult {
        val result = try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            sent
        } catch (_: ActivityNotFoundException) {
            SystemAlarmResult.MISSING
        } catch (_: SecurityException) {
            SystemAlarmResult.DENIED
        }
        notifyLog(context, result.event)
        return result
    }
}
