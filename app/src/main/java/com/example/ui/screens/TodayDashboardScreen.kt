package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.DailySleepInsight
import com.example.data.JournalAndGoalStore
import com.example.R
import com.example.domain.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.flow.Flow

internal val stepNames = listOf("独立思考", "轻提示", "举个例子", "补全思路", "复述整理")

internal val SocraticSession.stepIndex: Int
    get() = when (resolvedState()) {
        SocraticState.LOCKED -> 0
        SocraticState.ASSESSING_EFFORT -> when {
            hintL2.isNotBlank() -> 2
            hintL1.isNotBlank() -> 1
            else -> 0
        }
        SocraticState.HINT_L1 -> 1
        SocraticState.HINT_L2 -> 2
        SocraticState.HINT_L3 -> 3
        SocraticState.FEYNMAN_POLISH, SocraticState.COMPLETED -> 4
    }

@Composable
internal fun TodayDashboardScreen(
    profile: UserProfile?, sessions: List<SocraticSession>, habits: List<HabitRule>,
    cards: List<CrystallizationCard>, reviews: List<DelayedReviewItem>, debts: List<PhysicalDebt>,
    completedIds: Set<String>, now: Long, isGuest: Boolean,
    onSync: () -> Unit, onThink: (String?) -> Unit, onSuccess: (HabitRule) -> Unit,
    onSleep: (HabitRule) -> Unit, onSlip: (HabitRule) -> Unit, onCalibrate: (HabitRule) -> Unit,
    onLaunchReforge: (CrystallizationCard) -> Unit, onOpenReview: (DelayedReviewItem) -> Unit,
    onExercise: () -> Unit, lastSessionId: String? = null, focusSeconds: Int? = null,
    observeFocus: ((SocraticSession) -> Flow<Int>)? = null,
    periodProgress: Map<String, PeriodProgress> = emptyMap(),
    pendingIds: Set<String> = emptySet(),
    undoableIds: Set<String> = emptySet(),
    onUndo: (String) -> Unit = {},
    journal: JournalAndGoalStore? = null,
    onOpenGoals: () -> Unit = {},
    onTool: (HabitTool) -> Unit = {},
    habitHistory: Map<String, List<Long>> = emptyMap(),
    ledger: List<ScoreLedgerEntry> = emptyList(),
    sleepInsights: Map<String, DailySleepInsight> = emptyMap(),
    sleepNotes: Map<String, String> = emptyMap(),
    onSaveSleepNote: (String, String) -> Unit = { _, _ -> },
    onStartFromTeaser: (String, String) -> Unit = { _, _ -> },
    onAiInsight: () -> Unit = {}
) {
    var writing by rememberSaveable { mutableStateOf(false) }
    if (writing && journal != null) MemoSheet(journal) { writing = false }
    val records = journal?.records?.collectAsStateWithLifecycle()?.value
    val goals = records?.longTermGoals.orEmpty()
    val memos = records?.quickMemos.orEmpty()
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
    val days = remember(habits, habitHistory, ledger, cards, memos, sleepInsights) {
        CalendarFootprintEngine.aggregate(habits, habitHistory, ledger, cards, memos, sleepInsights)
    }
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    selectedDate?.let { selected ->
        FootprintCalendarDialog(today, selected, days, journal, { selectedDate = it },
            onStartFromTeaser, onLaunchReforge, sleepNotes, onSaveSleepNote) { selectedDate = null }
    }
    val overdue = goals.count { it.needsReflection(now) }
    val midnight = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val start = midnight.timeInMillis
    midnight.add(Calendar.DAY_OF_MONTH, -1)
    val yesterday = cards.firstOrNull { (it.createdAt?.toDate()?.time ?: 0) in midnight.timeInMillis until start }
    val ongoing = sessions.filter { it.resolvedState() != SocraticState.COMPLETED }
    val current = ongoing.firstOrNull { it.id == lastSessionId } ?: ongoing.firstOrNull()
    // 只有通过复述后才生成笔记。放弃练习也会结束会话，不能算作完成。
    val thought = cards.any { (it.createdAt?.toDate()?.time ?: 0) in start..now }
    val active = habits.filter { it.resolvedStatus() == HabitStatus.ACTIVE }.take(3)
    val reforge = cards.filter { it.unripeFruit && it.nextReforgeEpochMs <= now }.sortedBy { it.nextReforgeEpochMs }
    val quizzes = reviews.filter {
        it.unlockEpochMs <= now && it.resolvedStatus() in listOf(ReviewStatus.READY, ReviewStatus.WAITING)
    }.sortedBy { it.unlockEpochMs }
    val exercises = debts.count { it.resolvedStatus() == DebtStatus.PENDING }
    // 复习和运动完成后隐藏任务行，进度条仍保留今天已完成的数量。
    val finishedExtras = debts.count {
        it.resolvedStatus() == DebtStatus.REDEEMED && it.completedAmount > 0 && (it.updatedAt?.toDate()?.time ?: 0L) in start..now
    } + reviews.count {
        it.resolvedStatus() == ReviewStatus.PASSED && (it.updatedAt?.toDate()?.time ?: 0L) in start..now
    } + cards.count {
        it.reforgedCount > 0 && !it.unripeFruit && (it.updatedAt?.toDate()?.time ?: 0L) in start..now
    }
    val done = finishedExtras + active.count { it.id in completedIds } + if (thought) 1 else 0
    val total = finishedExtras + 1 + active.size + reforge.size + quizzes.size + exercises
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val low = profile?.petRunaway == true || profile?.resolvedThemeState() == ThemeState.DAMP_DARK

    LazyColumn(Modifier.fillMaxSize().testTag("today_list"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("今日", Modifier.weight(1f), style = type.headlineLarge)
                Box {
                    Image(painterResource(if (low) R.drawable.img_pet_moling_moldy_1797652144536
                        else R.drawable.img_pet_moling_happy_1797652145493),
                        if (low) "墨灵需要关心" else "墨灵陪伴中", Modifier.size(38.dp).clip(CircleShape),
                        contentScale = ContentScale.Crop)
                    Box(Modifier.align(Alignment.BottomEnd).size(10.dp).background(if (low) colors.error else colors.primary, CircleShape))
                }
                Spacer(Modifier.width(12.dp))
                FilledTonalButton(onClick = onSync, contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.testTag("today_sync")) {
                    Icon(if (isGuest) Icons.Filled.CloudQueue else Icons.Filled.AccountCircle, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isGuest) "云同步" else "已登录")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(SimpleDateFormat("M月d日 · E", Locale.CHINA).format(Date(now)),
                    Modifier.weight(1f), style = type.bodyMedium, color = colors.onSurfaceVariant)
                TextButton(onAiInsight) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("AI 复盘")
                }
                if (journal != null) TextButton({ writing = true }) { Text("记一笔") }
            }
        }
        item { WeekFootprintStrip(today, days) { selectedDate = it } }
        item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("今日待办已完成 $done/$total", style = type.labelLarge, color = colors.primary)
                Text("自律分 ${profile?.ruleScore ?: "—"}", style = type.labelLarge)
                Text("连胜 ${profile?.streakDays ?: 0} 天", style = type.labelLarge)
            }
            LinearProgressIndicator(progress = { done.toFloat() / total },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        item {
            Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(current?.promptTitle?.practiceTitle ?: if (thought) "今天的思考已完成" else "挑一道题，先自己想一想",
                            style = type.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (current != null) {
                            val seconds = if (observeFocus != null) key(current.id) {
                                remember(current.id, current.durationMinutes) { observeFocus(current) }
                                    .collectAsStateWithLifecycle(initialValue = null).value
                            } else focusSeconds?.takeIf { current.id == lastSessionId } ?: current.cloudFocusSeconds
                            val time = seconds?.let { " · %02d:%02d".format(it / 60, it % 60) }.orEmpty()
                            Text("第 ${current.stepIndex + 1}/5 步 · ${stepNames[current.stepIndex]}$time",
                                style = type.bodySmall)
                        } else if (!thought && !yesterday?.tomorrowTeaser.isNullOrBlank()) {
                            Text("昨日延伸 · ${yesterday.tomorrowTeaser}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = type.bodySmall)
                        }
                    }
                    Button(onClick = { onThink(current?.id) }, shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (current != null) "继续" else if (thought) "再想一题" else "开始思考")
                    }
                }
            }
        }
        items(active, key = { "habit_${it.id}" }) { habit ->
            val mode = habit.completionMode()
            val sleep = mode == HabitCompletionMode.AUTO_EARLY_SLEEP
            val complete = habit.id in completedIds
            var menu by remember { mutableStateOf(false) }
            Surface(shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (mode == HabitCompletionMode.MANUAL) IconButton(enabled = !complete, onClick = { onSuccess(habit) },
                        modifier = Modifier.testTag("today_check_${habit.id}")) {
                        Icon(when {
                            complete -> Icons.Filled.CheckCircle
                            else -> Icons.Outlined.RadioButtonUnchecked
                        }, if (complete) "已打卡" else "完成${habit.displayTitle}", tint = colors.primary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(habit.displayTitle, style = type.titleMedium)
                        mode.hint?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant) }
                        if (sleep && !complete) Text("%02d:%02d 前入睡".format(habit.sleepCutoffHour, habit.sleepCutoffMinute),
                            style = type.bodySmall, color = colors.onSurfaceVariant)
                        periodProgress[habit.id]?.let { HabitProgress(habit, it) }
                        if (habit.id in pendingIds) Text("正在保存…", style = MaterialTheme.typography.bodySmall)
                    }
                    if (habit.id in undoableIds) TextButton(onClick = { onUndo(habit.id) },
                        modifier = Modifier.testTag("today_undo_${habit.id}")) { Text("撤销") }
                    if (!complete && mode != HabitCompletionMode.MANUAL) {
                        VerificationButton(mode, { onSleep(habit) }, { onThink(current?.id) }, onTool)
                    }
                    else if (!complete) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreHoriz, "习惯操作") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("今天没做到 (-${habit.penaltyPoints})") },
                                onClick = { menu = false; onSlip(habit) })
                            DropdownMenuItem(text = { Text("查看调整建议") }, onClick = { menu = false; onCalibrate(habit) })
                        }
                    }
                }
            }
            if (sleep) sleepInsights[today]?.let { insight ->
                Text(insight.briefSummary, Modifier.fillMaxWidth().clickable { selectedDate = today }
                    .padding(horizontal = 14.dp, vertical = 8.dp), style = type.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (reforge.isNotEmpty() || quizzes.isNotEmpty() || exercises > 0) item {
            Text("复习与补打卡", style = type.titleLarge)
            Spacer(Modifier.height(12.dp))
            Surface(shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    if (reforge.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("待重练 · ${reforge.size} 道", Modifier.weight(1f))
                        TextButton(onClick = { onLaunchReforge(reforge.first()) }, modifier = Modifier.testTag("radar_reforge")) { Text("去重练") }
                    }
                    if (quizzes.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("30 秒抽查 · ${quizzes.size} 道", Modifier.weight(1f))
                        TextButton(onClick = { onOpenReview(quizzes.first()) }) { Text("去抽查") }
                    }
                    if (exercises > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("运动补打卡 · $exercises 项", Modifier.weight(1f))
                        TextButton(onClick = onExercise) { Text("去打卡 +5") }
                    }
                }
            }
        }
        if (done == total) item {
            Text("今天的事都做完了，安心休息吧。", color = colors.primary, style = type.titleMedium)
        }
        if (overdue > 0) item {
            TextButton(onClick = onOpenGoals) {
                Text("长期目标 · 有 $overdue 项很久没写反思了，随便记两句？", style = type.bodySmall)
            }
        }
    }
}

internal val HabitCompletionMode.hint: String?
    get() = when (this) {
        HabitCompletionMode.AUTO_EARLY_SLEEP -> "核验昨晚手机使用后自动结算"
        HabitCompletionMode.AUTO_DEEP_THINKING -> "完成思考复述后自动计次"
        HabitCompletionMode.AUTO_DELAYED_REVIEW -> "通过记忆抽查后自动计次"
        HabitCompletionMode.AUTO_SPENDING_BUDGET -> "账单核验通过且未超预算后自动计次"
        HabitCompletionMode.MANUAL -> null
    }

@Composable
internal fun VerificationButton(mode: HabitCompletionMode, sleep: () -> Unit, think: () -> Unit, tool: (HabitTool) -> Unit) {
    when (mode) {
        HabitCompletionMode.AUTO_EARLY_SLEEP -> TextButton(sleep) { Text("核验昨晚") }
        HabitCompletionMode.AUTO_DEEP_THINKING -> TextButton(think) { Text("去思考一题") }
        HabitCompletionMode.AUTO_DELAYED_REVIEW -> TextButton({ tool(HabitTool.REVIEW) }) { Text("去 30 秒抽查") }
        HabitCompletionMode.AUTO_SPENDING_BUDGET -> TextButton({ tool(HabitTool.RECEIPT) }) { Text("去核验账单") }
        HabitCompletionMode.MANUAL -> Unit
    }
}

@Composable
internal fun HabitProgress(habit: HabitRule, progress: PeriodProgress) {
    val cadence = HabitCadence.fromHabit(habit)
    val colors = MaterialTheme.colorScheme
    val daily = cadence.periodType == HabitPeriodType.DAILY
    val custom = cadence.periodType == HabitPeriodType.CUSTOM_DAYS
    val label = when {
        daily && progress.completed -> "今日已完成"
        daily -> progress.label
        custom && !progress.completed -> "${progress.label} · 剩余 ${progress.remainingDays} 天"
        custom -> progress.label
        else -> "${cadence.formatSummary()} · ${progress.label}"
    }
    Surface(shape = MaterialTheme.shapes.small,
        color = if (progress.completed) colors.surfaceContainer else colors.secondaryContainer) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = if (progress.completed) colors.onSurfaceVariant else colors.onSecondaryContainer)
    }
    if (!daily && !progress.completed) LinearProgressIndicator(
        progress = { progress.doneCount.toFloat() / progress.targetCount },
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp)
    )
}
