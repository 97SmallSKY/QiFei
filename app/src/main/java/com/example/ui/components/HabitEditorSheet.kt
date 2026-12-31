package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.app.TimePickerDialog
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.*
import com.example.notify.HabitReminderConfig
import com.example.notify.HabitReminderMode
import com.example.notify.ReminderSettings
import com.example.notify.ReminderSettingsStore
import com.example.ui.screens.displayTarget
import com.example.ui.screens.displayTitle

private data class HabitTemplate(
    val name: String, val label: String, val description: String, val cadence: HabitCadence,
    val type: HabitModuleType = HabitModuleType.DEEP_THINKING
)

private val templates = listOf(
    HabitTemplate("深度思考", "每周2次", "独立推演并完成复述整理",
        HabitCadence(HabitPeriodType.WEEKLY, timesPerPeriod = 2, actionUnit = "题")),
    HabitTemplate("按时吃药", "每天", "按医嘱服药", HabitCadence(HabitPeriodType.DAILY)),
    HabitTemplate("规律早睡", "每天", "娱乐应用累计不超 3 分钟",
        HabitCadence(HabitPeriodType.DAILY), HabitModuleType.EARLY_SLEEP),
    HabitTemplate("运动锻炼", "每周3次", "挑一项喜欢的运动，活动 30 分钟",
        HabitCadence(HabitPeriodType.WEEKLY, timesPerPeriod = 3)),
    HabitTemplate("长文阅读", "每月2次", "读完一篇长文，记下一点收获",
        HabitCadence(HabitPeriodType.MONTHLY, timesPerPeriod = 2)),
    HabitTemplate("阶段复盘", "每14天1次", "回顾进展，写下下一个目标",
        HabitCadence(HabitPeriodType.CUSTOM_DAYS, periodDays = 14)),
    HabitTemplate("控消费", "每周1次", "核对本周支出，控制在预算内",
        HabitCadence(HabitPeriodType.WEEKLY), HabitModuleType.SPENDING_BUDGET)
)

private val types = mapOf(
    HabitCompletionMode.MANUAL to "日常手动习惯（吃药/运动等）",
    HabitCompletionMode.AUTO_DEEP_THINKING to "深度思考（完成思考题自动计次）",
    HabitCompletionMode.AUTO_EARLY_SLEEP to "早睡核验（自动回溯手机使用）",
    HabitCompletionMode.AUTO_DELAYED_REVIEW to "记忆抽查（通过30秒抽查计次）",
    HabitCompletionMode.AUTO_SPENDING_BUDGET to "预算控制（核验账单截图计次）"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HabitEditorSheet(
    habit: HabitRule,
    activeCount: Int,
    onSave: (HabitRule, HabitReminderConfig) -> Unit,
    onDismiss: () -> Unit,
    owner: String = "guest_local"
) {
    val editing = habit.id.isNotEmpty()
    val bench = !editing && activeCount >= 3
    val initial = remember(habit) { HabitCadence.fromHabit(habit) }
    var title by rememberSaveable { mutableStateOf(habit.displayTitle) }
    var description by rememberSaveable {
        mutableStateOf(habit.displayTarget.removePrefix("${initial.formatSummary()} · ")
            .removePrefix("%02d:%02d - 06:30 ".format(habit.sleepCutoffHour, habit.sleepCutoffMinute)))
    }
    var mode by rememberSaveable { mutableStateOf(if (editing) habit.completionMode() else HabitCompletionMode.MANUAL) }
    val (module, domain) = when (mode) {
        HabitCompletionMode.MANUAL -> HabitModuleType.DEEP_THINKING to "日常自律"
        HabitCompletionMode.AUTO_DEEP_THINKING -> HabitModuleType.DEEP_THINKING to "深度思考"
        HabitCompletionMode.AUTO_EARLY_SLEEP -> HabitModuleType.EARLY_SLEEP to "作息节律"
        HabitCompletionMode.AUTO_DELAYED_REVIEW -> HabitModuleType.DELAYED_REVIEW to "记忆巩固"
        HabitCompletionMode.AUTO_SPENDING_BUDGET -> HabitModuleType.SPENDING_BUDGET to "理性消费"
    }
    var period by rememberSaveable { mutableStateOf(initial.periodType) }
    var days by rememberSaveable { mutableStateOf(if (initial.periodDays > 1) initial.periodDays.toString() else "14") }
    var count by rememberSaveable { mutableIntStateOf(initial.timesPerPeriod) }
    var unit by rememberSaveable { mutableStateOf(initial.actionUnit) }
    var rewardText by rememberSaveable { mutableStateOf(if (editing) habit.rewardPoints.toString() else "3") }
    var penalty by rememberSaveable { mutableStateOf(if (editing) habit.penaltyPoints.toString() else "5") }
    var cutoff by rememberSaveable { mutableIntStateOf(habit.sleepCutoffHour * 60 + habit.sleepCutoffMinute) }
    val custom = period == HabitPeriodType.CUSTOM_DAYS
    val numberOfDays = days.toIntOrNull() ?: 0
    val points = penalty.toIntOrNull() ?: 0
    val cadence = HabitCadence(period, if (custom) numberOfDays.coerceIn(2, 365) else 1, count, unit)
    val context = LocalContext.current
    val store = remember(context) { ReminderSettingsStore(context) }
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = ReminderSettings())
    val configs by remember(owner) { store.configs(owner) }.collectAsStateWithLifecycle(initialValue = null)
    val draft = habit.copy(title = title.trim(), moduleType = module.name, unit = cadence.encodeUnit(),
        sleepCutoffHour = cutoff / 60, sleepCutoffMinute = cutoff % 60)
    val defaultReminder = HabitReminderConfig.forHabit(draft, settings)
    var reminderJson by rememberSaveable(mode, period) { mutableStateOf<String?>(null) }
    val reminder = reminderJson?.let { HabitReminderConfig.read(org.json.JSONObject(it)) }
        ?: configs?.get(habit.id)?.takeIf { initial.periodType == period || module == HabitModuleType.EARLY_SLEEP }
        ?: defaultReminder
    val validDays = !custom || numberOfDays in 2..365
    val reward = rewardText.toIntOrNull() ?: 0
    val validPoints = reward in 1..50 && points in 1..50
    val reservedTitle = mode == HabitCompletionMode.MANUAL && module == HabitModuleType.DEEP_THINKING &&
        title.trim() in listOf("深度思考", "每日深度闭关一题")
    val valid = title.isNotBlank() && !reservedTitle && validPoints && validDays && (!editing || configs != null)
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    val gap = Arrangement.spacedBy(8.dp)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).imePadding().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (editing) "编辑习惯" else "新建习惯", Modifier.weight(1f), style = typography.headlineSmall)
                TextButton(onClick = onDismiss) { Text("取消") }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (bench) {
                    Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                        Text("当前已有 $activeCount 个进行中习惯，新习惯将先放入备选列表",
                            Modifier.padding(12.dp), style = typography.bodyMedium)
                    }
                }
                if (!editing) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = gap) {
                        templates.forEach { template ->
                            SuggestionChip(onClick = {
                                reminderJson = null
                                title = template.name
                                description = template.description
                                mode = HabitRule(moduleType = template.type.name, domain = "", title = template.name, unit = template.cadence.actionUnit).completionMode()
                                period = template.cadence.periodType
                                days = if (period == HabitPeriodType.CUSTOM_DAYS) template.cadence.periodDays.toString() else "14"
                                count = template.cadence.timesPerPeriod
                                unit = template.cadence.actionUnit
                                rewardText = "3"
                                penalty = "5"
                                cutoff = 23 * 60 + 30
                            }, label = { Text("${template.name}（${template.label}）") }, shape = CircleShape)
                        }
                    }
                }
                OutlinedTextField(title, { title = it.take(80) }, label = { Text("习惯名称") }, singleLine = true,
                    textStyle = typography.titleLarge, modifier = Modifier.fillMaxWidth().testTag("habit_title_input"))
                if (reservedTitle) Text("请选择深度思考类型，或换一个日常习惯名称。", color = colors.error)
                if (editing) {
                    Text("习惯类型 · ${types[mode] ?: "运动补打卡"}", color = colors.onSurfaceVariant, style = typography.bodyMedium)
                } else {
                    FlowRow(horizontalArrangement = gap) {
                        types.forEach { (type, label) ->
                            FilterChip(mode == type, {
                                mode = type
                                unit = if (type == HabitCompletionMode.AUTO_DEEP_THINKING) "题" else "次"
                            }, label = { Text(label) })
                        }
                    }
                }
                Text("重复频率", style = typography.titleMedium)
                Surface(color = colors.surfaceContainer, shape = CircleShape) {
                    Row(Modifier.fillMaxWidth().padding(4.dp)) {
                        HabitPeriodType.entries.forEachIndexed { index, option ->
                            Surface(onClick = { period = option }, shape = CircleShape,
                                modifier = Modifier.weight(if (index == 3) 1.6f else 1f).heightIn(min = 48.dp),
                                color = if (option == period) colors.primary else colors.surfaceContainer) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(listOf("每天", "每周", "每月", "自定义天数")[index], style = typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                if (custom) {
                    FlowRow(horizontalArrangement = gap) {
                        listOf(3, 7, 14, 30, 60).forEach { n ->
                            FilterChip(numberOfDays == n, { days = n.toString() }, label = { Text("${n}天") })
                        }
                    }
                    OutlinedTextField(days, { days = it.filter(Char::isDigit).take(3) }, singleLine = true,
                        isError = !validDays, label = { Text("每隔 2 到 365 天") }, suffix = { Text("天") },
                        keyboardOptions = numbers, modifier = Modifier.fillMaxWidth().testTag("habit_days_input"))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                    Text("目标次数", Modifier.weight(1f), style = typography.titleMedium)
                    FilledTonalIconButton({ count-- }, enabled = count > 1,
                        modifier = Modifier.size(48.dp).testTag("habit_count_minus")) { Text("−", style = typography.titleLarge) }
                    Text("$count 次", style = typography.titleMedium)
                    FilledTonalIconButton({ count++ }, enabled = count < 100000,
                        modifier = Modifier.size(48.dp).testTag("habit_count_plus")) { Text("+", style = typography.titleLarge) }
                }
                Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                    Text(when {
                        !validDays -> "请填写 2 到 365 之间的天数"
                        !validPoints -> "奖惩分值应在 1 到 50 之间"
                        else -> "${cadence.periodName}完成 $count 次 · 每次达标 +$reward 分，未做到 -$points 分"
                    }, Modifier.padding(16.dp).testTag("habit_preview"), style = typography.titleMedium)
                }
                if (module == HabitModuleType.EARLY_SLEEP) {
                    Text("熄灯时间", style = typography.titleMedium)
                    FlowRow(horizontalArrangement = gap) {
                        listOf(1350, 1380, 1410, 0).forEach { at ->
                            FilterChip(cutoff == at, { cutoff = at },
                                label = { Text("%02d:%02d".format(at / 60, at % 60)) })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ cutoff = (cutoff + 1439) % 1440 }) { Text("− 1 分钟") }
                        Text("%02d:%02d".format(cutoff / 60, cutoff % 60), style = typography.titleLarge)
                        TextButton({ cutoff = (cutoff + 1) % 1440 }) { Text("+ 1 分钟") }
                    }
                    Text("熄灯到早上 06:30，娱乐应用累计不超 ${habit.sleepLimitMinutes} 分钟。", style = typography.bodySmall)
                }
                HabitReminderEditor(draft, reminder, settings.forcedModeEnabled) { reminderJson = it.json().toString() }
                Text("奖惩分值", style = typography.titleMedium)
                FlowRow(horizontalArrangement = gap) {
                    listOf(Triple("轻度", 2, 3), Triple("标准", 3, 5), Triple("严格", 5, 10)).forEach { (label, gain, loss) ->
                        FilterChip(reward == gain && points == loss, {
                            rewardText = gain.toString()
                            penalty = loss.toString()
                        }, label = { Text("$label +$gain / -$loss") })
                    }
                }
                OutlinedTextField(rewardText, { rewardText = it }, label = { Text("达标加分（1 到 50）") },
                    singleLine = true, isError = reward !in 1..50, keyboardOptions = numbers,
                    modifier = Modifier.fillMaxWidth().testTag("habit_reward_input"))
                OutlinedTextField(penalty, { penalty = it }, label = { Text("未做到扣分（1 到 50）") },
                    singleLine = true, isError = points !in 1..50, keyboardOptions = numbers,
                    modifier = Modifier.fillMaxWidth().testTag("habit_penalty_input"))
                OutlinedTextField(description, { description = it.take(120) }, label = { Text("怎样算完成（选填）") },
                    modifier = Modifier.fillMaxWidth().testTag("habit_description_input"))
                Spacer(Modifier.height(4.dp))
            }
            Button(onClick = {
                val keepQuantity = editing && '/' !in habit.unit && period == HabitPeriodType.DAILY && count == 1
                val target = description.trim().ifBlank { cadence.formatSummary() }
                onSave(habit.copy(
                    title = if (title == habit.displayTitle) habit.title else title.trim(),
                    domain = if (editing) habit.domain else domain,
                    moduleType = if (editing) habit.moduleType else module.name, status = if (bench) HabitStatus.BENCH_POOL.name else habit.status,
                    targetDesc = if (module == HabitModuleType.EARLY_SLEEP)
                        "%02d:%02d - 06:30 %s".format(cutoff / 60, cutoff % 60, target).take(120) else target,
                    targetValue = if (keepQuantity) habit.targetValue else count,
                    unit = if (keepQuantity) habit.unit else cadence.encodeUnit(),
                    penaltyPoints = points, rewardPoints = reward,
                    sleepCutoffHour = cutoff / 60, sleepCutoffMinute = cutoff % 60
                ), reminder)
            }, enabled = valid, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 52.dp)
                .testTag("save_habit_button")) {
                Text(when {
                    editing -> "保存修改"
                    bench -> "加入备选列表"
                    else -> "创建习惯"
                })
            }
        }
    }
}

@Composable
private fun HabitReminderEditor(
    habit: HabitRule, config: HabitReminderConfig, forceEnabled: Boolean, change: (HabitReminderConfig) -> Unit
) {
    val context = LocalContext.current
    val gap = Arrangement.spacedBy(8.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("提醒时间", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(config.enabled, { change(config.copy(enabled = it)) })
    }
    if (!config.enabled) return
    if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP) {
        FlowRow(horizontalArrangement = gap) {
            for (minutes in listOf(30, 45, 60, 90)) {
                FilterChip(config.mode == HabitReminderMode.BEFORE_SLEEP_CUTOFF && config.offsetMinutes == minutes,
                    { change(config.copy(mode = HabitReminderMode.BEFORE_SLEEP_CUTOFF, offsetMinutes = minutes)) },
                    label = { Text("提前 $minutes 分钟") })
            }
            FilterChip(config.mode == HabitReminderMode.DAILY_TIMES,
                { change(config.copy(mode = HabitReminderMode.DAILY_TIMES)) }, label = { Text("固定时间") })
        }
    }
    when (config.mode) {
        HabitReminderMode.BEFORE_SLEEP_CUTOFF -> {
            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(config.triggers(habit).first()))
            Text("每天 $time 提醒，随熄灯时间调整。")
        }
        HabitReminderMode.DAILY_TIMES -> {
            FlowRow(horizontalArrangement = gap) {
                config.times.forEachIndexed { index, (hour, minute) ->
                    OutlinedButton({
                        TimePickerDialog(context, { _, h, m ->
                            val times = config.times.toMutableList()
                            times[index] = h to m
                            change(config.copy(times = times.distinct().sortedBy { it.first * 60 + it.second }))
                        }, hour, minute, true).show()
                    }) { Text("%02d:%02d".format(hour, minute)) }
                    if (config.times.size > 1) TextButton({
                        change(config.copy(times = config.times.filterIndexed { i, _ -> i != index }))
                    }) { Text("移除") }
                }
                if (config.times.size < 3) TextButton({
                    val next = listOf(20 to 0, 12 to 0, 8 to 0).first { it !in config.times }
                    change(config.copy(times = (config.times + next).sortedBy { it.first * 60 + it.second }))
                }) { Text("添加时间") }
            }
        }
        HabitReminderMode.WEEKLY_BUFFER, HabitReminderMode.PERIOD_END_BUFFER -> {
            if (config.mode == HabitReminderMode.WEEKLY_BUFFER) {
                FlowRow(horizontalArrangement = gap) {
                    "一二三四五六日".forEachIndexed { i, day ->
                        val value = (i + 1) % 7 + 1
                        FilterChip(config.dayOfWeek == value, { change(config.copy(dayOfWeek = value)) },
                            label = { Text("周$day") })
                    }
                }
            } else {
                val cadence = HabitCadence.fromHabit(habit)
                val max = if (cadence.periodType == HabitPeriodType.MONTHLY) 27 else cadence.periodDays - 1
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ change(config.copy(daysBeforeEnd = config.daysBeforeEnd - 1)) },
                        enabled = config.daysBeforeEnd > 0) { Text("−") }
                    Text("截止前 ${config.daysBeforeEnd} 天")
                    TextButton({ change(config.copy(daysBeforeEnd = config.daysBeforeEnd + 1)) },
                        enabled = config.daysBeforeEnd < max) { Text("+") }
                }
            }
            OutlinedButton({
                TimePickerDialog(context, { _, h, m -> change(config.copy(hour = h, minute = m)) },
                    config.hour, config.minute, true).show()
            }) { Text("%02d:%02d".format(config.hour, config.minute)) }
            Text("本周期已达标时自动跳过。", style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(horizontalArrangement = gap) {
        FilterChip(!config.forced, { change(config.copy(forced = false)) }, label = { Text("普通通知") })
        FilterChip(config.forced, { change(config.copy(forced = true)) }, label = { Text("强制响铃") })
    }
    if (config.forced && !forceEnabled) Text("请在提醒设置中开启强制通知模式，开启前只发普通通知。",
        style = MaterialTheme.typography.bodySmall)
}
