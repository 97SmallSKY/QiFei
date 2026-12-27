package com.example.notify

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.data.DiagnosticEvent
import com.example.ui.theme.QiFeiTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class UrgentReminderActivity : ComponentActivity() {
    private lateinit var reminder: Reminder
    private var muted by mutableStateOf(false)
    private var player: UrgentAlarmPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT < 27) {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        muted = savedInstanceState?.getBoolean("muted") == true
        renderReminder()
        lifecycleScope.launch {
            QiFeiNotificationManager.activeAlarm.first { it == null }
            stopAlarm()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("muted", muted)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        stopAlarm()
        muted = false
        setIntent(intent)
        renderReminder()
    }

    // Android 15 起，获取音频焦点时提醒页面需要位于前台。
    override fun onResume() {
        super.onResume()
        if (!muted && player == null) {
            player = UrgentAlarmPlayer(this).also { it.start(intent.getBooleanExtra("forcedVibrateOnly", false)) }
        }
    }

    override fun onDestroy() {
        stopAlarm()
        super.onDestroy()
        QiFeiNotificationManager.activeAlarm.compareAndSet(reminder.notificationId, null)
    }

    private fun stopAlarm() {
        player?.stop()
        player = null
    }

    private fun complete(snoozeMinutes: Int = 0) {
        stopAlarm()
        ReminderAlarmReceiver.action(this, reminder, snoozeMinutes).send()
        finish()
    }

    private fun renderReminder() {
        val current = Reminder.from(intent)
        reminder = current
        QiFeiNotificationManager.activeAlarm.value = current.notificationId
        val minutes = intent.getIntExtra("snoozeMinutes", 10)
        setContent {
            QiFeiTheme {
                UrgentReminderScreen(
                    reminder = current,
                    snoozeMinutes = minutes,
                    muted = muted,
                    onMute = {
                        stopAlarm()
                        muted = true
                        notifyLog(this, DiagnosticEvent.URGENT_MUTED)
                    },
                    onHandle = {
                        startActivity(current.mainIntent(this))
                        complete()
                    },
                    onSnooze = { complete(minutes) },
                    onSkip = {
                        notifyLog(this, DiagnosticEvent.URGENT_SKIPPED)
                        complete()
                    }
                )
            }
        }
    }
}

@Composable
internal fun UrgentReminderScreen(
    reminder: Reminder,
    snoozeMinutes: Int,
    onMute: () -> Unit,
    onHandle: () -> Unit,
    onSnooze: () -> Unit,
    onSkip: () -> Unit,
    muted: Boolean = false
) {
    BackHandler(onBack = onSkip)
    Surface(color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = onMute, enabled = !muted, modifier = Modifier.align(Alignment.End)) {
                    Text(if (muted) "已静音" else "静音", style = MaterialTheme.typography.titleMedium)
                }
                Column(
                    Modifier.padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(
                            Icons.Outlined.Alarm, contentDescription = null,
                            modifier = Modifier.padding(18.dp).size(40.dp), tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(reminder.title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
                    Text(
                        reminder.reason, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onHandle, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text("立即进入处理", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text("延后 ${snoozeMinutes} 分钟再响铃", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = onSkip) { Text("今日先跳过本次") }
                }
            }
        }
    }
}
