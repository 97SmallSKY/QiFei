package com.example.notify

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal data class ReminderPermissions(
    val notifications: Boolean,
    val exact: Boolean,
    val fullScreen: Boolean
)

internal fun reminderPermissions(context: Context): ReminderPermissions {
    val notifications = context.getSystemService(NotificationManager::class.java)
    return ReminderPermissions(
        notifications = notifications.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
        exact = Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
        fullScreen = Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
    )
}
