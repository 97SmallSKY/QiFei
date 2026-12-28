package com.example.notify

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.MainActivity
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent

internal enum class ReminderKind(val title: String) {
    BEDTIME("早睡提醒"), HABIT("晚间习惯提醒"), HABIT_ITEM("习惯提醒"), REVIEW("30 秒记忆抽查"),
    TEST("启悱强制闹铃测试"), TEST_GENTLE("启悱普通通知测试")
}

internal data class Reminder(val kind: ReminderKind, val id: String = "", val reason: String = "") {
    val title get() = kind.title
    val notificationId get() = "${kind.name}:$id".hashCode()

    // Android 区分预约时只比较动作和地址，不比较 extras。每道抽查都有独立地址。
    fun intent(context: Context, target: Class<*>): Intent = Intent(context, target)
        .setData(Uri.Builder().scheme("qifei").authority("reminder").appendPath(kind.name).appendPath(id).build())
        .putExtra("kind", kind.name).putExtra("id", id).putExtra("reason", reason)

    fun mainIntent(context: Context): Intent = intent(context, MainActivity::class.java)
        .setAction(OPEN)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    companion object {
        fun habit(id: String, slot: Int) = Reminder(ReminderKind.HABIT_ITEM, "$id:$slot")

        const val OPEN = "com.example.notify.OPEN"

        // 只用于应用内部的接收器和锁屏页。主界面单独处理外部导航。
        fun from(intent: Intent) = Reminder(
            ReminderKind.valueOf(requireNotNull(intent.getStringExtra("kind"))),
            intent.getStringExtra("id").orEmpty(), intent.getStringExtra("reason").orEmpty()
        )
    }
}

internal fun notifyLog(context: Context, event: DiagnosticEvent) {
    // 重启后，系统可以先启动广播接收器。
    AppDiagnosticLogger.get(context)
    AppDiagnosticLogger.info(event)
}
