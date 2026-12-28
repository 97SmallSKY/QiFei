package com.example.notify

import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ui.components.ReminderPermissionRows
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderSettingsPanel(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val scheduler = remember(context) { ReminderScheduler(context) }
    val store = remember(context) { ReminderSettingsStore(context) }
    val saved by store.settings.collectAsStateWithLifecycle(initialValue = null)
    val nextReview by store.nextReview.collectAsStateWithLifecycle(initialValue = null)
    val plan by store.active.collectAsStateWithLifecycle(initialValue = null to emptyList())
    val (owner, habits) = plan
    val configs by remember(owner) { store.configs(owner.orEmpty()) }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val settings = saved ?: return
    val reviewAt = nextReview
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography

    fun report(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    fun save(updated: ReminderSettings) {
        scope.launch { report(scheduler.saveSettings(updated)) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("提醒与强制通知", Modifier.weight(1f), style = type.headlineMedium)
                TextButton(onClick = onDismiss) { Text("完成") }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReminderPermissionRows()
                Text("如需精准定时，请开启精准闹钟。Android 14 及以上可单独授权锁屏全屏提醒。",
                    style = type.bodySmall, color = colors.onSurfaceVariant)
                ReminderSwitch("提醒总开关", settings.remindersEnabled) { save(settings.copy(remindersEnabled = it)) }
                ReminderSwitch("强制通知模式", settings.forcedModeEnabled) { save(settings.copy(forcedModeEnabled = it)) }
                Text("普通通知可滑掉。开启强制模式后，选为「强制」的提醒会驻留并强震动，系统允许时会在锁屏上全屏响铃，直到你处理、延后或跳过。",
                    style = type.bodySmall, color = colors.onSurfaceVariant)

                Text("各习惯专属提醒", style = type.titleMedium)
                if (habits.isEmpty()) Text("启用习惯后，可以在这里单独开关提醒。", style = type.bodySmall)
                else Text("在习惯编辑页修改时间。单独预约后不再发送晚间汇总提醒。", style = type.bodySmall)
                if (owner != null) for (habit in habits) {
                    val config = configs[habit.id] ?: HabitReminderConfig.forHabit(habit, settings)
                    val time = SimpleDateFormat("HH:mm", Locale.CHINA)
                    val label = when (config.mode) {
                        HabitReminderMode.BEFORE_SLEEP_CUTOFF -> "熄灯前 ${config.offsetMinutes} 分钟"
                        HabitReminderMode.DAILY_TIMES -> "每天"
                        HabitReminderMode.WEEKLY_BUFFER -> "每周" + "日一二三四五六"[config.dayOfWeek - 1]
                        HabitReminderMode.PERIOD_END_BUFFER -> "截止前 ${config.daysBeforeEnd} 天"
                    }
                    val times = config.copy(enabled = true).triggers(habit).joinToString("、") { time.format(Date(it)) }
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            ReminderSwitch(habit.title, config.enabled) { enabled ->
                                scope.launch { scheduler.saveHabitReminder(owner, habit.id, config.copy(enabled = enabled)) }
                            }
                            Text("$label · $times · " + if (config.forced && settings.forcedModeEnabled) "强制响铃" else "普通通知")
                        }
                    }
                }
                Text("默认提醒偏好", style = type.titleMedium)
                if (habits.isNotEmpty()) Text("早睡和晚间的固定时刻只在没有进行中习惯时生效。", style = type.bodySmall)

                ReminderScene(
                    "早睡提醒", settings.bedtimeReminderEnabled, settings.bedtimeForced,
                    onEnable = { save(settings.copy(bedtimeReminderEnabled = it)) },
                    onForce = { save(settings.copy(bedtimeForced = it)) },
                    onWriteAlarm = {
                        report(SystemAlarmBridge.daily(context, settings.bedtimeHour, settings.bedtimeMinute, ReminderKind.BEDTIME.title).message)
                    }
                ) {
                    ReminderTime(settings.bedtimeHour, settings.bedtimeMinute) { hour, minute ->
                        save(settings.copy(bedtimeHour = hour, bedtimeMinute = minute))
                    }
                }
                ReminderScene(
                    "晚间未完成习惯督促", settings.habitEveningReminderEnabled, settings.habitForced,
                    onEnable = { save(settings.copy(habitEveningReminderEnabled = it)) },
                    onForce = { save(settings.copy(habitForced = it)) },
                    onWriteAlarm = {
                        report(SystemAlarmBridge.daily(context, settings.habitHour, settings.habitMinute, ReminderKind.HABIT.title).message)
                    }
                ) {
                    ReminderTime(settings.habitHour, settings.habitMinute) { hour, minute ->
                        save(settings.copy(habitHour = hour, habitMinute = minute))
                    }
                }
                ReminderScene(
                    "30 秒延迟抽查到点提醒", settings.reviewUnlockReminderEnabled, settings.reviewForced,
                    onEnable = { save(settings.copy(reviewUnlockReminderEnabled = it)) },
                    onForce = { save(settings.copy(reviewForced = it)) },
                    onWriteAlarm = if (reviewAt == null) null else ({
                        // 系统时钟只接收时和分，传入当前分钟会把闹钟排到次日。
                        if (reviewAt / 60_000L <= System.currentTimeMillis() / 60_000L) {
                            report("抽查即将或已经解锁，请在习惯页查看。")
                        } else {
                            report(SystemAlarmBridge.createAt(context, reviewAt, ReminderKind.REVIEW.title).message)
                        }
                    })
                ) {
                    val time = reviewAt?.let { SimpleDateFormat("M 月 d 日 HH:mm", Locale.CHINA).format(Date(it)) }
                    Text(if (time == null) "暂无等待解锁的抽查" else "下次解锁 · $time", style = type.bodyMedium)
                }

                Text("系统闹钟与响铃", style = type.titleMedium)
                ReminderSwitch("自动同步创建手机系统闹钟", settings.autoSyncSystemAlarm) {
                    save(settings.copy(autoSyncSystemAlarm = it))
                }
                Text("启悱会为已开启的提醒请求系统闹钟。修改早睡或晚间时间会请求每日闹钟，保存延迟抽查会请求一次闹钟。部分国行手机需要在系统时钟里确认。修改或删除已有闹钟也请到系统时钟操作。",
                    style = type.bodySmall, color = colors.onSurfaceVariant)
                OutlinedButton(onClick = { report(SystemAlarmBridge.openSystemAlarms(context).message) },
                    modifier = Modifier.fillMaxWidth()) { Text("打开系统时钟查看闹钟") }

                Text("延后时长", style = type.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (minutes in listOf(5, 10, 15)) {
                        FilterChip(selected = settings.snoozeMinutes == minutes,
                            onClick = { save(settings.copy(snoozeMinutes = minutes)) },
                            label = { Text("$minutes 分钟") })
                    }
                }
                ReminderSwitch("仅震动不响铃", settings.forcedVibrateOnly) {
                    save(settings.copy(forcedVibrateOnly = it))
                }
                Text("仅影响启悱的强制提醒，系统时钟仍按手机设置响铃。", style = type.bodySmall, color = colors.onSurfaceVariant)

                Text("实机测试", style = type.titleMedium)
                Text("测试强制闹铃后请立刻锁屏。测试系统闹钟会在手机时钟写入 2 分钟后的闹钟。",
                    style = type.bodySmall, color = colors.onSurfaceVariant)
                OutlinedButton(onClick = { scope.launch { report(scheduler.testGentle()) } },
                    modifier = Modifier.fillMaxWidth().testTag("test_gentle")) { Text("测试普通通知") }
                OutlinedButton(onClick = { scope.launch { report(scheduler.testUrgent()) } },
                    modifier = Modifier.fillMaxWidth().testTag("test_urgent")) { Text("测试强制闹铃（5 秒后触发）") }
                OutlinedButton(onClick = {
                    report(SystemAlarmBridge.createAt(context, System.currentTimeMillis() + 120_000L, "启悱 · 测试闹钟").message)
                }, modifier = Modifier.fillMaxWidth().testTag("test_system_alarm")) { Text("测试创建系统闹钟") }
            }
        }
    }
}

@Composable
private fun ReminderSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ReminderScene(
    title: String, enabled: Boolean, forced: Boolean,
    onEnable: (Boolean) -> Unit, onForce: (Boolean) -> Unit,
    onWriteAlarm: (() -> Unit)?, time: @Composable () -> Unit
) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            ReminderSwitch(title, enabled, onEnable)
            time()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = !forced, onClick = { onForce(false) }, label = { Text("普通") })
                FilterChip(selected = forced, onClick = { onForce(true) }, label = { Text("强制") })
                TextButton(onClick = { onWriteAlarm?.invoke() }, enabled = onWriteAlarm != null) { Text("写入系统闹钟") }
            }
        }
    }
}

@Composable
private fun ReminderTime(hour: Int, minute: Int, onChange: (Int, Int) -> Unit) {
    val context = LocalContext.current
    TextButton(onClick = {
        TimePickerDialog(context, { _, h, m -> onChange(h, m) }, hour, minute, true).show()
    }) {
        Text("每天 %02d:%02d".format(hour, minute), style = MaterialTheme.typography.titleLarge)
        Text("修改时间", Modifier.padding(start = 12.dp))
    }
}
