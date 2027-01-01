package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DailySleepInsight
import com.example.data.JournalAndGoalStore
import com.example.data.MemoChecklist
import com.example.data.QuickMemo
import com.example.data.SLEEP_NOTE_LIMIT
import com.example.domain.CrystallizationCard
import com.example.domain.HabitRule
import com.example.domain.ScoreLedgerEntry
import com.example.ui.theme.LocalQiFeiColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal data class CalendarDaySummary(
    val dateKey: String,
    val completedHabits: List<String>,
    val missedItems: List<String>,
    val cards: List<CrystallizationCard>,
    val memos: List<QuickMemo>,
    val sleepInsight: DailySleepInsight?,
    val netScoreDelta: Int,
    val hasLedgerActivity: Boolean
) {
    val hasPositive get() = completedHabits.isNotEmpty() || cards.isNotEmpty()
    val hasNotes get() = memos.isNotEmpty() || cards.isNotEmpty()
    val hasMissed get() = missedItems.isNotEmpty() || sleepInsight?.violated == true
}

internal data class CalendarMonthStats(val activeDays: Int, val thoughtCount: Int, val memoCount: Int)

internal object CalendarFootprintEngine {
    fun aggregate(
        habits: List<HabitRule>, habitHistory: Map<String, List<Long>>, ledger: List<ScoreLedgerEntry>,
        cards: List<CrystallizationCard>, memos: List<QuickMemo>, sleepInsights: Map<String, DailySleepInsight>
    ): Map<String, CalendarDaySummary> {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val completed = mutableMapOf<String, MutableSet<String>>()
        for (habit in habits) {
            for (time in habitHistory[habit.id].orEmpty()) {
                completed.getOrPut(format.format(Date(time))) { linkedSetOf() }.add(habit.displayTitle)
            }
        }
        val scores = ledger.filter { it.createdAt != null }.groupBy { format.format(it.createdAt!!.toDate()) }
        val thoughts = cards.filter { it.createdAt != null }.groupBy { format.format(it.createdAt!!.toDate()) }
        val notes = memos.groupBy { format.format(Date(it.createdAtMs)) }
        val ids = ledger.mapTo(hashSetOf()) { it.id }
        val dates = completed.keys + scores.keys + thoughts.keys + notes.keys + sleepInsights.keys
        return dates.associateWith { date ->
            val entries = scores[date].orEmpty()
            val names = completed[date] ?: linkedSetOf()
            val missed = mutableListOf<String>()
            for (entry in entries) {
                if (entry.id.startsWith("undo_") || entry.id.startsWith("transfer_") || "undo_${entry.id}" in ids) continue
                if (entry.delta < 0) missed.add(entry.reason)
                else if (entry.reason.startsWith("契约守约打卡：") || entry.reason.startsWith("早睡回溯守约：")) {
                    names.add(HabitRule(title = entry.reason.substringAfter('：')).displayTitle)
                }
            }
            CalendarDaySummary(date, names.toList(), missed, thoughts[date].orEmpty(), notes[date].orEmpty(),
                sleepInsights[date], entries.sumOf { it.delta }, entries.isNotEmpty())
        }
    }

    fun monthStats(days: Map<String, CalendarDaySummary>, month: String): CalendarMonthStats {
        val records = days.values.filter { it.dateKey.startsWith("$month-") }
        return CalendarMonthStats(records.count { it.hasPositive || it.hasNotes || it.missedItems.isNotEmpty() },
            records.sumOf { it.cards.size }, records.sumOf { it.memos.size })
    }
}

// 暗色主题的金色和青玉色相同，便签用暖色区分。
private val noteDotColor
    @Composable get() = with(LocalQiFeiColors.current) {
        if (isDampDark) lerp(sealAccent, MaterialTheme.colorScheme.onSurface, 0.62f) else emberGold
    }

@Composable
private fun RowScope.DayCell(date: String, today: String, selected: String, day: CalendarDaySummary?,
                             week: Boolean, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalQiFeiColors.current
    val chosen = date == selected
    val tag = if (week) "week_$date" else "calendar_$date"
    Column(Modifier.weight(1f).testTag(tag).clickable { select(date) }.padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val mark = when {
            chosen -> Modifier.background(if (week) colors.primaryContainer else colors.primary, CircleShape)
            date == today -> Modifier.border(1.dp, colors.primary, CircleShape)
            else -> Modifier
        }
        Box(Modifier.size(32.dp).then(mark), contentAlignment = Alignment.Center) {
            Text(date.takeLast(2).toInt().toString(), style = MaterialTheme.typography.titleSmall, color = when {
                chosen -> if (week) colors.onPrimaryContainer else colors.onPrimary
                date > today -> colors.onSurfaceVariant.copy(alpha = 0.65f)
                else -> colors.onSurface
            })
        }
        Row(Modifier.padding(top = 3.dp).height(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (day?.hasPositive == true) Spacer(Modifier.size(4.dp).background(ink.jadePositive, CircleShape))
            if (day?.hasNotes == true) Spacer(Modifier.size(4.dp).background(noteDotColor, CircleShape))
            if (day?.hasMissed == true) Spacer(Modifier.size(4.dp).background(colors.error, CircleShape))
        }
    }
}

@Composable
internal fun WeekFootprintStrip(today: String, days: Map<String, CalendarDaySummary>, select: (String) -> Unit) {
    val week = remember(today) {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val date = Calendar.getInstance().apply { time = format.parse(today)!! }
        date.add(Calendar.DATE, -(date.get(Calendar.DAY_OF_WEEK) + 5).mod(7))
        List(7) { format.format(date.time).also { date.add(Calendar.DATE, 1) } }
    }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            week.forEach { DayCell(it, today, today, days[it], true, select) }
            IconButton({ select(today) }, Modifier.testTag("today_open_calendar")) {
                Icon(Icons.Filled.CalendarMonth, "日历", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

internal fun DailySleepInsight.sleepTimeTitle(inCalendar: Boolean): String {
    val estimate = lastActiveTimeLabel?.let { "预计入睡 $it" } ?: "目标前已放下手机"
    val status = when {
        violated -> "晚睡 ${delayMinutes / 60} 小时 ${delayMinutes % 60} 分钟"
        inCalendar -> "按时入睡"
        else -> "按时达标"
    }
    return if (inCalendar) "$estimate · $status" else "$estimate（$status）"
}

@Composable
internal fun SleepAppUsage(sleep: DailySleepInsight) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodySmall
    if (sleep.lateApps.isNotEmpty()) Text("熄灯后 · " + sleep.lateApps.take(3).joinToString(" · ") { it.description },
        style = style, color = color)
    if (sleep.preSleepApps.isNotEmpty()) Text("睡前 1.5 小时 · ${sleep.preSleepWindowLabel}\n" +
        sleep.preSleepApps.take(3).joinToString(" · ") { it.description }, style = style, color = color)
}

@Composable
internal fun FootprintCalendarDialog(
    today: String, selected: String, days: Map<String, CalendarDaySummary>, journal: JournalAndGoalStore?,
    select: (String) -> Unit, onStartFromTeaser: (String, String) -> Unit,
    onLaunchReforge: (CrystallizationCard) -> Unit, sleepNotes: Map<String, String>,
    onSaveSleepNote: (String, String) -> Unit, dismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalQiFeiColors.current
    val type = MaterialTheme.typography
    val format = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
    val month = selected.take(7)
    val first = remember(month) { Calendar.getInstance().apply { time = format.parse("$month-01")!! } }
    val offset = (first.get(Calendar.DAY_OF_WEEK) + 5).mod(7)
    val count = first.getActualMaximum(Calendar.DAY_OF_MONTH)
    val stats = remember(days, month) { CalendarFootprintEngine.monthStats(days, month) }
    val day = days[selected]
    val sleep = day?.sleepInsight
    val note = sleepNotes[selected].orEmpty()
    var noteDraft by rememberSaveable(selected) { mutableStateOf<String?>(null) }
    var reading by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    fun moveMonth(amount: Int) {
        val date = Calendar.getInstance().apply { time = format.parse(selected)!! }
        date.add(Calendar.MONTH, amount)
        select(format.format(date.time))
    }
    PaperDialog(dismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("足迹日历", Modifier.weight(1f), style = type.titleLarge)
            IconButton(dismiss) { Icon(Icons.Filled.Close, "关闭") }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ moveMonth(-1) }) { Icon(Icons.Filled.ChevronLeft, "上个月") }
                Text("${month.take(4)}年${month.takeLast(2).toInt()}月", style = type.titleMedium)
                IconButton({ moveMonth(1) }) { Icon(Icons.Filled.ChevronRight, "下个月") }
                Spacer(Modifier.weight(1f))
                TextButton({ select(today) }) { Text("回今天") }
            }
            Text("本月行动 ${stats.activeDays} 天 · 思考 ${stats.thoughtCount} 题 · 便签 ${stats.memoCount} 条",
                style = type.bodySmall, color = colors.onSurfaceVariant)
            Column {
                Row {
                    "一二三四五六日".forEach {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(it.toString(), style = type.labelMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
                repeat((offset + count + 6) / 7) { row ->
                    Row {
                        repeat(7) { column ->
                            val number = row * 7 + column - offset + 1
                            if (number in 1..count) {
                                val date = "$month-${number.toString().padStart(2, '0')}"
                                DayCell(date, today, selected, days[date], false, select)
                            } else Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                listOf("达标" to ink.jadePositive, "便签" to noteDotColor, "未达标" to colors.error).forEach { (name, color) ->
                    Spacer(Modifier.size(4.dp).background(color, CircleShape))
                    Text(name, style = type.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = ink.borderSubtle)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(SimpleDateFormat("M月d日 · E", Locale.CHINA).format(format.parse(selected)!!),
                    Modifier.weight(1f), style = type.titleLarge)
                if (day?.hasLedgerActivity == true) {
                    val delta = day.netScoreDelta
                    Text((if (delta > 0) "+" else "") + "$delta 分", Modifier
                        .background(if (delta < 0) ink.sealContainer else ink.jadeContainer, CircleShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                        color = if (delta < 0) colors.error else colors.primary, style = type.labelLarge)
                }
            }
            if (sleep != null || selected <= today) {
                Surface(
                    onClick = { noteDraft = note },
                    modifier = Modifier.fillMaxWidth().testTag(if (sleep != null) "sleep_insight_card" else "sleep_note_entry"),
                    shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sleep != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sleep.sleepTimeTitle(inCalendar = true), Modifier.weight(1f), style = type.titleMedium,
                                    color = if (sleep.violated) colors.error else colors.primary)
                                Text("目标 ${sleep.cutoffLabel}", style = type.labelMedium, color = colors.onSurfaceVariant)
                            }
                            SleepAppUsage(sleep)
                            Text(sleep.briefSummary, style = type.bodyMedium)
                            HorizontalDivider(color = ink.borderSubtle)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Edit, null, Modifier.size(18.dp), tint = colors.primary)
                            Text(when {
                                note.isNotEmpty() -> "熬夜/入睡备注：$note"
                                sleep != null -> "点击添加备注，记录昨晚熬夜干了什么…"
                                else -> "点击添加昨晚入睡/熬夜备注"
                            }, style = type.bodyMedium, color = if (note.isEmpty()) colors.primary else colors.onSurface)
                        }
                    }
                }
            }
            if (day == null && note.isEmpty()) {
                Text("这一天没有留下记录", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 36.dp),
                    color = colors.onSurfaceVariant)
            }
            if (day != null) {
                if (day.completedHabits.isNotEmpty() || day.missedItems.isNotEmpty()) {
                    Text("习惯与行动", style = type.titleMedium)
                    day.completedHabits.forEach {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.CheckCircle, "已完成", Modifier.size(18.dp), tint = ink.jadePositive)
                            Text(it)
                        }
                    }
                    day.missedItems.forEach { Text(it.displayText(), color = colors.error, style = type.bodyMedium) }
                }
                if (day.cards.isNotEmpty()) Text("思维笔记", style = type.titleMedium)
                day.cards.forEach { card ->
                    Surface(onClick = { reading = card.id }, shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Text(card.title.practiceTitle, style = type.titleMedium)
                            Text(card.ahaMoment, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = type.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
                if (day.memos.isNotEmpty()) Text("便签", style = type.titleMedium)
                day.memos.forEach { memo ->
                    Surface(onClick = { editing = memo.id }, shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MoodDot(memo.mood)
                                Text(MemoChecklist.displayTitle(memo), style = type.titleMedium)
                            }
                            val preview = MemoChecklist.previewBody(memo)
                            if (preview.isNotBlank()) Text(preview, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = type.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    noteDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { noteDraft = null },
            title = { Text("入睡/熬夜备注") },
            text = {
                OutlinedTextField(
                    value = draft, onValueChange = { noteDraft = it.take(SLEEP_NOTE_LIMIT) },
                    modifier = Modifier.fillMaxWidth().testTag("sleep_note_input"),
                    label = { Text(selected) },
                    placeholder = { Text("例如：赶方案、刷视频、看球赛…") },
                    supportingText = { Text("${draft.length} / $SLEEP_NOTE_LIMIT") },
                    minLines = 3, maxLines = 6
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveSleepNote(selected, draft)
                    noteDraft = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { noteDraft = null }) { Text("取消") } }
        )
    }
    if (journal != null && editing != null) day?.memos?.find { it.id == editing }?.let {
        MemoEditorDialog(journal, it) { editing = null }
    }
    if (reading != null) day?.cards?.find { it.id == reading }?.let {
        CrystalNoteDetailDialog(it, { domain, teaser -> dismiss(); onStartFromTeaser(domain, teaser) },
            { card -> dismiss(); onLaunchReforge(card) }) { reading = null }
    }
}
