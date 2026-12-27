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
import com.example.domain.*
import com.example.ui.screens.displayTarget
import com.example.ui.screens.displayTitle

private data class HabitTemplate(
    val name: String, val label: String, val description: String, val cadence: HabitCadence,
    val type: HabitModuleType = HabitModuleType.DEEP_THINKING
)

private val templates = listOf(
    HabitTemplate("深度思考", "每周2次", "独立推演并完成复述整理",
        HabitCadence(HabitPeriodType.WEEKLY, timesPerPeriod = 2, actionUnit = "题")),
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
    HabitModuleType.DEEP_THINKING to "普通习惯",
    HabitModuleType.EARLY_SLEEP to "早睡核验",
    HabitModuleType.DELAYED_REVIEW to "记忆抽查",
    HabitModuleType.SPENDING_BUDGET to "预算控制"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HabitEditorSheet(
    habit: HabitRule,
    activeCount: Int,
    onSave: (HabitRule) -> Unit,
    onDismiss: () -> Unit
) {
    val editing = habit.id.isNotEmpty()
    val bench = !editing && activeCount >= 3
    val initial = remember(habit) { HabitCadence.fromHabit(habit) }
    var title by rememberSaveable { mutableStateOf(habit.displayTitle) }
    var description by rememberSaveable {
        mutableStateOf(habit.displayTarget.removePrefix("${initial.formatSummary()} · ")
            .removePrefix("%02d:%02d - 06:30 ".format(habit.sleepCutoffHour, habit.sleepCutoffMinute)))
    }
    var module by rememberSaveable { mutableStateOf(habit.resolvedModuleType()) }
    var period by rememberSaveable { mutableStateOf(initial.periodType) }
    var days by rememberSaveable { mutableStateOf(if (initial.periodDays > 1) initial.periodDays.toString() else "14") }
    var count by rememberSaveable { mutableIntStateOf(initial.timesPerPeriod) }
    var unit by rememberSaveable { mutableStateOf(initial.actionUnit) }
    var penalty by rememberSaveable { mutableStateOf(habit.penaltyPoints.toString()) }
    var cutoff by rememberSaveable { mutableIntStateOf(habit.sleepCutoffHour * 60 + habit.sleepCutoffMinute) }
    val custom = period == HabitPeriodType.CUSTOM_DAYS
    val numberOfDays = days.toIntOrNull() ?: 0
    val points = penalty.toIntOrNull() ?: 0
    val cadence = HabitCadence(period, if (custom) numberOfDays.coerceIn(2, 365) else 1, count, unit)
    val validDays = !custom || numberOfDays in 2..365
    val reward = if (editing && points == habit.penaltyPoints) habit.rewardPoints else points
    val valid = title.isNotBlank() && points in 1..50 && validDays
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
                                title = template.name
                                description = template.description
                                module = template.type
                                period = template.cadence.periodType
                                days = if (period == HabitPeriodType.CUSTOM_DAYS) template.cadence.periodDays.toString() else "14"
                                count = template.cadence.timesPerPeriod
                                unit = template.cadence.actionUnit
                                penalty = "5"
                                cutoff = 23 * 60 + 30
                            }, label = { Text("${template.name}（${template.label}）") }, shape = CircleShape)
                        }
                    }
                }
                OutlinedTextField(title, { title = it.take(80) }, label = { Text("习惯名称") }, singleLine = true,
                    textStyle = typography.titleLarge, modifier = Modifier.fillMaxWidth().testTag("habit_title_input"))
                if (editing) {
                    Text("习惯类型 · ${types[module] ?: "运动补打卡"}", color = colors.onSurfaceVariant, style = typography.bodyMedium)
                } else {
                    FlowRow(horizontalArrangement = gap) {
                        types.forEach { (type, label) ->
                            FilterChip(module == type, {
                                module = type
                                unit = "次"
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
                        points !in 1..50 -> "奖惩分值应在 1 到 50 之间"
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
                Text("奖惩分值", style = typography.titleMedium)
                FlowRow(horizontalArrangement = gap) {
                    listOf(3 to "轻度", 5 to "标准", 10 to "严格").forEach { (value, label) ->
                        FilterChip(points == value, { penalty = value.toString() }, label = { Text("$label ±$value") })
                    }
                }
                OutlinedTextField(penalty, { penalty = it.filter(Char::isDigit).take(2) }, label = { Text("自定分值（1 到 50）") },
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
                    moduleType = module.name, status = if (bench) HabitStatus.BENCH_POOL.name else habit.status,
                    targetDesc = if (module == HabitModuleType.EARLY_SLEEP)
                        "%02d:%02d - 06:30 %s".format(cutoff / 60, cutoff % 60, target).take(120) else target,
                    targetValue = if (keepQuantity) habit.targetValue else count,
                    unit = if (keepQuantity) habit.unit else cadence.encodeUnit(),
                    penaltyPoints = points, rewardPoints = reward,
                    sleepCutoffHour = cutoff / 60, sleepCutoffMinute = cutoff % 60
                ))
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
