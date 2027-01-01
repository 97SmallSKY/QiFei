package com.example.ui.screens

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.CHECK_IN_MARKER
import com.example.data.EarlySleepAuditReport
import com.example.data.JournalAndGoalStore
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.ReceiptAuditResult
import com.example.domain.CalibrationAction
import com.example.domain.CalibrationDiagnosis
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.ExerciseType
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitCompletionMode
import com.example.domain.completionMode
import com.example.domain.HabitCadence
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.PeriodProgress
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.RuleScoreEngine
import com.example.domain.ScoreLedgerEntry
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.domain.sleepLimitMinutes
import com.example.notify.HabitReminderConfig
import com.example.ui.components.HabitEditorSheet
import com.example.ui.components.UsageAccessGuideDialog
import com.example.ui.components.openUsageAccessSettings
import com.example.ui.components.rememberLifecyclePermissionState
import com.example.ui.theme.LocalQiFeiColors
import com.example.viewmodel.DataState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

enum class HabitTool(val label: String) {
    SLEEP("早睡核验"), RECEIPT("账单与转账回执"), REVIEW("30 秒记忆抽查"),
    EXERCISE("运动补打卡"), LEDGER("自律分记录")
}

@Composable
fun ContractsAndPetScreen(
    profile: UserProfile?,
    habits: List<HabitRule>,
    debts: List<PhysicalDebt>,
    reviews: List<DelayedReviewItem>,
    ledger: List<ScoreLedgerEntry>,
    lastSleepAudit: EarlySleepAuditReport?,
    lastReceiptAudit: ReceiptAuditResult?,
    calibrationDialog: Pair<HabitRule, CalibrationDiagnosis>?,
    aiBusy: Boolean,
    onRunEarlySleepAudit: (HabitRule) -> Unit,
    onRecordHabitSuccess: (HabitRule) -> Unit,
    onRecordHonestSlip: (HabitRule) -> Unit,
    onCreateHabit: (String, String, HabitModuleType, String, Int, String, Int, Int, Int, Boolean, HabitReminderConfig, Int) -> Unit,
    onEditHabit: (HabitRule, String, String, Int, String, Int, Int, Int, HabitReminderConfig, Int) -> Unit,
    onDeleteHabit: (String) -> Unit,
    onCheckHabitCalibration: (HabitRule) -> Unit,
    onSetHabitStatus: (HabitRule, HabitStatus) -> Unit,
    onAuditSpendingUri: (Uri, Int, Boolean) -> Unit,
    onCreateDebt: (ExerciseType, Int) -> Unit,
    onLogDebtProgress: (PhysicalDebt, Int) -> Unit,
    onCreateDelayedReview: (String, String, String, Int) -> Unit,
    onSubmitReviewAnswer: (DelayedReviewItem, String, Boolean) -> Unit,
    onApplyCutScale: (HabitRule, Int) -> Unit,
    onApplyShiftBaseline: (HabitRule, Int, Int) -> Unit,
    onDismissCalibration: () -> Unit,
    requestedReviewId: String? = null,
    onReviewOpened: () -> Unit = {},
    modifier: Modifier = Modifier,
    requestedTool: HabitTool? = null,
    onToolOpened: () -> Unit = {},
    completedIds: Set<String> = emptySet(),
    fullLedger: StateFlow<DataState<List<ScoreLedgerEntry>>>? = null,
    periodProgress: Map<String, PeriodProgress> = emptyMap(),
    pendingIds: Set<String> = emptySet(),
    undoableIds: Set<String> = emptySet(),
    onUndo: (String) -> Unit = {},
    onCreateReviewWithAlarm: (String, String, String, Int) -> Unit = onCreateDelayedReview,
    journal: JournalAndGoalStore? = null,
    goalClock: Long = System.currentTimeMillis(),
    requestedGoals: Boolean = false,
    onGoalsOpened: () -> Unit = {},
    onThink: () -> Unit = {},
    sleepSandbox: com.example.data.LocalPrivacySandbox? = null,
    reminderOwner: String = "guest_local",
    onAiInsight: () -> Unit = {}
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current
    val insightDate = remember(goalClock) {
        val end = java.util.Calendar.getInstance().apply {
            timeInMillis = goalClock
            if (get(java.util.Calendar.HOUR_OF_DAY) * 60 + get(java.util.Calendar.MINUTE) < 390)
                add(java.util.Calendar.DATE, -1)
        }
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(end.time)
    }
    val audit = lastSleepAudit?.takeIf {
        it.insight == null || it.insight.dateKey == insightDate
    }
    val insight = remember(sleepSandbox, insightDate) { sleepSandbox?.sleepInsight(insightDate) }
        ?.collectAsStateWithLifecycle(initialValue = null)?.value ?: audit?.insight
    val summary = insight?.briefSummary ?: audit?.summary
    val missed = insight?.violated ?: (audit?.violated == true)

    var goals by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requestedGoals, requestedTool, requestedReviewId, calibrationDialog) {
        if (requestedGoals) {
            goals = true
            onGoalsOpened()
        } else if (requestedTool != null || requestedReviewId != null || calibrationDialog != null) goals = false
    }
    if (goals && journal != null) {
        GoalList(journal, goalClock) { goals = it }
        return
    }

    val activeCount = habits.count { it.resolvedStatus() == HabitStatus.ACTIVE }
    val pendingReviews = remember(reviews) {
        reviews.filter { it.status == ReviewStatus.READY.name || it.status == ReviewStatus.WAITING.name }
    }
    val pendingDebts = remember(debts) { debts.filter { it.resolvedStatus() == DebtStatus.PENDING } }
    val now by produceState(System.currentTimeMillis(), pendingReviews, pendingDebts) {
        value = System.currentTimeMillis()
        while (true) {
            val nextReview = pendingReviews.asSequence().map { it.unlockEpochMs }.filter { it > value }.minOrNull()
            if (nextReview == null && pendingDebts.isEmpty()) break
            // 在抽查解锁时刷新，避免错过最后不足一秒的等待时间。
            delay(if (nextReview == null) 1000L else minOf(1000L, nextReview - value))
            value = System.currentTimeMillis()
        }
    }
    var habitDraftId by rememberSaveable { mutableStateOf<String?>(null) }
    var habitToDelete by remember { mutableStateOf<HabitRule?>(null) }
    var showCreateDebtDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateReviewDialog by rememberSaveable { mutableStateOf(false) }
    var showUsageGuideDialog by rememberSaveable { mutableStateOf(false) }
    var quizId by rememberSaveable { mutableStateOf<String?>(null) }
    val readyReviewId = requestedReviewId?.takeIf { id ->
        pendingReviews.any { it.id == id && it.unlockEpochMs <= now }
    }
    LaunchedEffect(readyReviewId) {
        if (readyReviewId != null) {
            quizId = readyReviewId
            onReviewOpened()
        }
    }
    var budgetLimitInput by rememberSaveable { mutableStateOf("200") }
    val budget = budgetLimitInput.toIntOrNull()?.takeIf { it in 10..100000 }
    // 选图前记录本次预算。转账回执不比较消费金额。
    var requestedBudget by rememberSaveable { mutableStateOf<Int?>(null) }

    val hasUsagePerm = rememberLifecyclePermissionState {
        EarlySleepBacktrackVerifier.hasUsageStatsPermission(context)
    }

    // Zero-permission Android Photo Picker for spending/receipt verification
    val receiptPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onAuditSpendingUri(uri, requestedBudget ?: 0, requestedBudget == null)
        }
    }

    var tool by rememberSaveable { mutableStateOf<HabitTool?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requestedTool) {
        if (requestedTool != null) {
            tool = requestedTool
            onToolOpened()
        }
    }
    if (calibrationDialog != null) {
        val (habit, diag) = calibrationDialog
        AlertDialog(
            onDismissRequest = onDismissCalibration,
            title = { Text(diag.title.displayText()) },
            text = { Text(diag.message.displayText()) },
            confirmButton = {
                if (diag.action == CalibrationAction.TRIGGER_DOWNGRADE_DIAGNOSIS) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        diag.cutScaleTarget?.let { reduced ->
                            Button(onClick = { onApplyCutScale(habit, reduced) }) {
                                Text("降低目标 → $reduced ${habit.unit}")
                            }
                        }
                        if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP && diag.shiftedSleepHour != null && diag.shiftedSleepMinute != null) {
                            OutlinedButton(onClick = { onApplyShiftBaseline(habit, diag.shiftedSleepHour, diag.shiftedSleepMinute) }) {
                                Text("调整时间 → %02d:%02d".format(diag.shiftedSleepHour, diag.shiftedSleepMinute))
                            }
                        }
                        TextButton(onClick = { onSetHabitStatus(habit, HabitStatus.DORMANT) }) {
                            Text("暂时休眠")
                        }
                    }
                } else {
                    diag.cutScaleTarget?.let { up ->
                        Button(onClick = { onApplyCutScale(habit, up) }) {
                            Text("提高目标 → $up ${habit.unit}")
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCalibration) { Text("暂不调整") }
            }
        )
    }

    val habitDraft = when (habitDraftId) {
        null -> null
        "" -> HabitRule(domain = "自律", unit = "次/天")
        else -> habits.firstOrNull { it.id == habitDraftId }
    }
    habitDraft?.let { original ->
        HabitEditorSheet(
            habit = original,
            activeCount = activeCount,
            owner = reminderOwner,
            onSave = { rule, reminder ->
                habitDraftId = null
                if (original.id.isEmpty()) {
                    onCreateHabit(
                        rule.title, rule.domain, rule.resolvedModuleType(), rule.targetDesc, rule.targetValue,
                        rule.unit, rule.penaltyPoints, rule.sleepCutoffHour, rule.sleepCutoffMinute,
                        rule.resolvedStatus() == HabitStatus.BENCH_POOL, reminder, rule.rewardPoints
                    )
                } else {
                    onEditHabit(
                        original, rule.title, rule.targetDesc, rule.targetValue, rule.unit,
                        rule.penaltyPoints, rule.sleepCutoffHour, rule.sleepCutoffMinute, reminder, rule.rewardPoints
                    )
                }
            },
            onDismiss = { habitDraftId = null }
        )
    }

    habitToDelete?.let { habit ->
        AlertDialog(
            onDismissRequest = { habitToDelete = null },
            title = { Text("删除习惯「${habit.displayTitle}」？") },
            text = { Text("删除后无法恢复习惯记录。历史账本和已经结算的自律分会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    habitToDelete = null
                    onDeleteHabit(habit.id)
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { habitToDelete = null }) { Text("取消") } }
        )
    }

    if (showCreateDebtDialog) {
        CreatePhysicalDebtDialog(
            onCreate = { exercise, amount ->
                showCreateDebtDialog = false
                onCreateDebt(exercise, amount)
            },
            onDismiss = { showCreateDebtDialog = false }
        )
    }

    if (showCreateReviewDialog) {
        CreateDelayedReviewDialog(
            onCreate = { topic, question, concept, delayHours, writeAlarm ->
                showCreateReviewDialog = false
                val createReview = if (writeAlarm) onCreateReviewWithAlarm else onCreateDelayedReview
                createReview(topic, question, concept, delayHours)
            },
            onDismiss = { showCreateReviewDialog = false }
        )
    }

    if (showUsageGuideDialog) {
        UsageAccessGuideDialog(
            onOpenUsageSettings = { openUsageAccessSettings(context) },
            onDismiss = { showUsageGuideDialog = false }
        )
    }

    pendingReviews.firstOrNull { it.id == quizId }?.let { item ->
        DelayedMicroQuizDialog(
            item = item,
            aiBusy = aiBusy,
            onSubmit = { answer, timedOut ->
                quizId = null
                onSubmitReviewAnswer(item, answer, timedOut)
            },
            onDismiss = { quizId = null }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("contracts_list"),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (journal != null) item {
            JournalSegments("每日习惯", "长期目标", false, Modifier.fillMaxWidth()) { goals = it }
        }
        item(key = "waterline") { MoLingPetCard(profile, ledger) }
        item(key = "contracts") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("进行中习惯（$activeCount/3）", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { habitDraftId = "" }, modifier = Modifier.testTag("create_habit_button")) {
                    Text("+ 新建习惯")
                }
            }
        }
        val groups = habits.partition { it.resolvedStatus() == HabitStatus.ACTIVE }
        for ((index, group) in listOf(groups.first, groups.second).withIndex()) {
            if (index == 1 && group.isNotEmpty()) {
                item(key = "inactive") {
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("inactive_habits")) {
                        Text("备选列表与休眠习惯（${group.size}）" + if (expanded) " ▴" else " ▾")
                    }
                }
                if (!expanded) continue
            }
            items(group, key = { "habit_${it.id}" }) { habit ->
                val mode = habit.completionMode()
                val active = habit.resolvedStatus() == HabitStatus.ACTIVE
                val complete = habit.id in completedIds
                val rate = (GoalCalibrationEngine.completionRate(habit) * 100).roundToInt()
                val diagnosis = GoalCalibrationEngine.evaluateHabit(habit)
                var menu by remember { mutableStateOf(false) }
                Surface(shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(habit.displayTitle, style = MaterialTheme.typography.titleMedium)
                                if (!complete && habit.displayTarget.isNotBlank()) {
                                    Text(habit.displayTarget.removePrefix("${HabitCadence.fromHabit(habit).formatSummary()} · "),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                periodProgress[habit.id]?.let { HabitProgress(habit, it) }
                                if (habit.id in pendingIds) Text("正在保存…", style = MaterialTheme.typography.bodySmall)
                            }
                            Box {
                                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("habit_menu_${habit.id}")) {
                                    Icon(Icons.Filled.MoreHoriz, "习惯操作")
                                }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    if (active && !complete) DropdownMenuItem(
                                        text = { Text("今天没做到 (-${habit.penaltyPoints})") },
                                        onClick = { menu = false; onRecordHonestSlip(habit) },
                                        modifier = Modifier.testTag("honest_slip_button_${habit.id}"))
                                    DropdownMenuItem(text = { Text("编辑") }, onClick = { menu = false; habitDraftId = habit.id },
                                        modifier = Modifier.testTag("edit_habit_${habit.id}"))
                                    DropdownMenuItem(text = { Text(if (active) "休眠" else "启用") }, onClick = {
                                        menu = false
                                        onSetHabitStatus(habit, if (active) HabitStatus.DORMANT else HabitStatus.ACTIVE)
                                    })
                                    DropdownMenuItem(text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; habitToDelete = habit },
                                        modifier = Modifier.testTag("delete_habit_${habit.id}"))
                                }
                            }
                        }
                        if (active || habit.id in undoableIds) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    mode.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    if (!complete) Text("近期完成率 $rate%", style = MaterialTheme.typography.bodySmall)
                                    if (!complete && diagnosis.action != CalibrationAction.NONE) {
                                        TextButton(onClick = { onCheckHabitCalibration(habit) },
                                            modifier = Modifier.testTag("calibrate_habit_${habit.id}")) { Text("调整建议") }
                                    }
                                }
                                if (habit.id in undoableIds) TextButton(onClick = { onUndo(habit.id) },
                                    modifier = Modifier.testTag("habit_undo_${habit.id}")) { Text("撤销") }
                                if (active && !complete && mode != HabitCompletionMode.MANUAL) {
                                    VerificationButton(mode, {
                                        if (hasUsagePerm) onRunEarlySleepAudit(habit) else tool = HabitTool.SLEEP
                                    }, onThink) { tool = it }
                                } else if (active && !complete) Button(onClick = { onRecordHabitSuccess(habit) },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("habit_success_button_${habit.id}")) {
                                    Text("完成打卡 (+${habit.rewardPoints})")
                                }
                            }
                        } else Text(if (habit.resolvedStatus() == HabitStatus.DORMANT) "休眠" else "备选列表")
                    }
                }
            }
        }
        item(key = "tools") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("核验与工具", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onAiInsight) { Text("AI 复盘") }
            }
            Spacer(Modifier.height(12.dp))
            Surface(shape = MaterialTheme.shapes.large) {
                Column {
                    HabitTool.entries.forEach { entry ->
                        val count = when (entry) {
                            HabitTool.REVIEW -> pendingReviews.count { it.unlockEpochMs <= now }
                            HabitTool.EXERCISE -> pendingDebts.size
                            else -> 0
                        }
                        Row(Modifier.fillMaxWidth().testTag("tool_${entry.name}").clickable { tool = entry }
                            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.label)
                                if (entry == HabitTool.SLEEP && summary != null) {
                                    Text(summary.displayText(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (count > 0) Text("$count", color = MaterialTheme.colorScheme.primary)
                            Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (entry != HabitTool.LEDGER) HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp)
                    }
                }
            }
        }
    }

    val selected = tool ?: return
    Dialog(onDismissRequest = { tool = null }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(selected.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { tool = null }, modifier = Modifier.testTag("close_tool")) { Text("关闭") }
                }
                val history = if (selected == HabitTool.LEDGER) fullLedger?.collectAsStateWithLifecycle()?.value else null
                LazyColumn(Modifier.fillMaxWidth().testTag("tool_list"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (selected == HabitTool.SLEEP) item(key = "sleep_audit") {
                        val sleepHabit = habits.firstOrNull {
                            it.resolvedStatus() == HabitStatus.ACTIVE && it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP
                        }

                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Filled.Bedtime, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("昨晚的手机使用情况", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    Surface(
                                        color = if (hasUsagePerm) qiFeiColors.jadeContainer else qiFeiColors.sealContainer,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = if (hasUsagePerm) "已授权" else "待授权",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (hasUsagePerm) qiFeiColors.jadePositive else qiFeiColors.sealAccent,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                if (summary != null) {
                                    Surface(
                                        color = if (missed) qiFeiColors.sealContainer else qiFeiColors.jadeContainer,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = insight?.sleepTimeTitle(inCalendar = false) ?: summary.displayText(),
                                                style = MaterialTheme.typography.titleMedium,
                                                color = if (missed) qiFeiColors.sealAccent else qiFeiColors.jadePositive
                                            )
                                            if (insight != null) SleepAppUsage(insight)
                                        }
                                    }
                                }
                                insight?.let {
                                    Text("${it.dateKey} · 熄灯后有效使用 ${it.lateActiveSeconds / 60} 分 ${it.lateActiveSeconds % 60} 秒",
                                        style = MaterialTheme.typography.labelMedium)
                                    Text("按手机使用记录估算放下手机的时间，无法判断实际入睡时间。", style = MaterialTheme.typography.bodySmall)
                                }
                                Text(
                                    text = if (sleepHabit != null) {
                                        val cutoff = "%02d:%02d".format(sleepHabit.sleepCutoffHour, sleepHabit.sleepCutoffMinute)
                                        "核对「${sleepHabit.displayTitle}」从 $cutoff 到清晨 06:30 的使用记录。忽略不足 30 秒的使用，累计超过 ${sleepHabit.sleepLimitMinutes} 分钟算未达标。"
                                    } else "启用早睡习惯后，可以在清晨核对昨晚的手机使用记录。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!hasUsagePerm) {
                                    OutlinedButton(
                                        onClick = { showUsageGuideDialog = true },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("open_usage_settings_button")
                                    ) {
                                        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("授权使用记录")
                                    }
                                } else {
                                    Button(
                                        onClick = { sleepHabit?.let(onRunEarlySleepAudit) },
                                        enabled = sleepHabit != null,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("run_sleep_audit_button")
                                    ) {
                                        Text(if (sleepHabit == null) "请先启用早睡习惯" else "核验昨晚")
                                    }
                                }
                            }
                        }
                    }

                    if (selected == HabitTool.RECEIPT) item(key = "receipt_check") {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Filled.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("选取一张截屏", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                }
                                Text(
                                    text = "选图后，应用会把截图发送至云端 AI 核验账单或转账回执。请先遮住姓名、账号等隐私信息。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = budgetLimitInput,
                                    onValueChange = { budgetLimitInput = it.filter(Char::isDigit) },
                                    label = { Text("消费预算（元）") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    isError = budget == null,
                                    supportingText = { Text("消费预算需在 10 至 100000 元之间。") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("receipt_budget_input")
                                )
                                if (lastReceiptAudit != null) {
                                    Surface(
                                        color = if (lastReceiptAudit.withinBudget) qiFeiColors.jadeContainer else qiFeiColors.sealContainer,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "核验结果（¥${lastReceiptAudit.extractedAmountYuan} · ${lastReceiptAudit.categorySummary}）：${lastReceiptAudit.verdictMessage}",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            requestedBudget = budget
                                            receiptPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        },
                                        enabled = !aiBusy && budget != null,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pick_budget_receipt_button")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("核验消费截图")
                                    }
                                    Button(
                                        onClick = {
                                            requestedBudget = null
                                            receiptPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        },
                                        enabled = !aiBusy,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pick_transfer_receipt_button")
                                    ) {
                                        Text("核验转账回执")
                                    }
                                }
                            }
                        }
                    }

                    if (selected == HabitTool.REVIEW) item(key = "review_queue") {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Quiz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(8.dp))
                                    Text("延迟复查 · 30 秒", style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    TextButton(
                                        onClick = { showCreateReviewDialog = true },
                                        modifier = Modifier.testTag("add_delayed_review_button")
                                    ) {
                                        Text("+ 记 50% 暂定分")
                                    }
                                }
                                if (pendingReviews.isEmpty()) {
                                    Text(
                                        text = "暂无待抽查项目。背诵英语或学习新概念时先记 50% 暂定分，间隔后通过 30 秒微抽查转正剩余分数。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    pendingReviews.forEach { rev ->
                                        val remaining = rev.unlockEpochMs - now
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(12.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(rev.topic, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                                    Text("待转正 +${rev.provisionalPoints} 分", style = MaterialTheme.typography.bodySmall)
                                                    if (remaining > 0) {
                                                        Text(
                                                            "记忆巩固中 · 距解锁 ${remainingTime(remaining)}",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    } else {
                                                        Text(rev.promptQuestion, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                    }
                                                }
                                                Spacer(Modifier.width(8.dp))
                                                Button(
                                                    onClick = { quizId = rev.id },
                                                    enabled = !aiBusy,
                                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag("start_review_${rev.id}")
                                                ) {
                                                    Text(if (remaining > 0) "提前自测" else "30 秒抽查")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (selected == HabitTool.EXERCISE) item(key = "debt_pool") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "48 小时免息。逾期每天加 10 个百分点，最高 200%。每还清一笔，自律分 +5。",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { showCreateDebtDialog = true },
                                modifier = Modifier.fillMaxWidth().testTag("create_debt_button")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("新增运动补打卡")
                            }
                        }
                    }
                    if (selected == HabitTool.EXERCISE) items(pendingDebts, key = { "debt_${it.id}" }) { debt ->
                        PhysicalDebtCard(debt, now, onLogDebtProgress)
                    }

                    if (selected == HabitTool.LEDGER) {
                        val entries = (history as? DataState.Success)?.data ?: ledger
                        when (history) {
                            is DataState.Error -> item { Text(history.message.displayText(), color = MaterialTheme.colorScheme.error) }
                            DataState.Loading -> item { Text("正在加载全部记录…") }
                            else -> if (entries.isEmpty()) item { Text("暂无自律分记录") }
                        }
                        items(entries, key = { "ledger_${it.id}" }) { entry ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${entry.scoreBefore} → ${entry.scoreAfter} 分", style = MaterialTheme.typography.labelMedium)
                                        Text(entry.reason.displayText(), style = MaterialTheme.typography.titleSmall)
                                        Text(entry.evidenceSummary.substringBeforeLast(CHECK_IN_MARKER).displayText(),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    val deltaStr = if (entry.delta >= 0) "+${entry.delta}" else "${entry.delta}"
                                    Text(
                                        text = deltaStr,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (entry.delta >= 0) qiFeiColors.jadePositive else qiFeiColors.sealAccent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoLingPetCard(profile: UserProfile?, ledger: List<ScoreLedgerEntry>) {
    val colors = LocalQiFeiColors.current
    val runaway = profile?.petRunaway == true
    val health = profile?.petHealth ?: 85
    val level = profile?.petLevel ?: 1
    val damp = profile?.resolvedThemeState() == ThemeState.DAMP_DARK ||
        (profile != null && profile.ruleScore < profile.punishmentThreshold)
    val mood = when {
        runaway -> "离家出走"
        damp -> "状态低迷"
        health >= RuleScoreEngine.LEVEL_UP_SCORE -> "精神饱满"
        else -> "陪你学习"
    }
    val icon = if (runaway || damp) R.drawable.img_pet_moling_moldy_1797652144536
        else R.drawable.img_pet_moling_happy_1797652145493
    val accent = if (runaway || damp) colors.sealAccent else colors.jadePositive
    val perLevel = RuleScoreEngine.EPIPHANIES_PER_LEVEL
    val progress = ((profile?.totalEpiphanies ?: 0) - (level - 1) * perLevel).coerceIn(0, perLevel)
    val encouragements = remember {
        listOf(
            "灯芯亮了一点。今天想通的那一步，值得记下来。",
            "先歇一小会儿吧。等你回来，我还给你留着灯。",
            "难题可以慢慢想。能说清哪里卡住了，也算往前走了一步。",
            "今天的小约定，做完一件就很好。"
        )
    }
    var messageIndex by rememberSaveable { mutableIntStateOf(-1) }
    val warmth = remember { Animatable(0f) }
    LaunchedEffect(messageIndex) {
        if (messageIndex >= 0) {
            warmth.animateTo(1f, tween(220))
            warmth.animateTo(0f, tween(650))
        }
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth().testTag("moling_pet_card")
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Image(painterResource(icon), "墨灵", contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).graphicsLayer {
                        scaleX = 1f + 0.08f * warmth.value
                        scaleY = scaleX
                    }.clip(RoundedCornerShape(14.dp)))
                Text("墨灵 · $mood", style = MaterialTheme.typography.titleSmall, color = accent)
                if (runaway) {
                    Text(profile.petNote.displayText(), style = MaterialTheme.typography.bodySmall)
                    Text("寻回进度 ${profile.petRecoveryStreak} / 2")
                } else {
                    Text("升级进度 $progress / $perLevel", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { messageIndex = (messageIndex + 1) % encouragements.size }) { Text("安抚") }
                    if (messageIndex >= 0) Text(encouragements[messageIndex], style = MaterialTheme.typography.bodySmall)
                }
            }
            if (profile != null) Column(Modifier.weight(1f)) {
                val surface = MaterialTheme.colorScheme.surface
                val score = profile.ruleScore
                val threshold = profile.punishmentThreshold
                val margin = RuleScoreEngine.safetyMargin(score, threshold)
                val points = remember(ledger, score) { RuleScoreEngine.buildScoreTimeline(ledger, score) }
                val ink = colors.jadePositive
                Column {
                    Text("自律分 $score", color = if (margin < 0 && !colors.isDampDark) colors.sealAccent else ink,
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            margin > 0 -> "高于安全线 +$margin 分"
                            margin < 0 -> "恢复还差 +${-margin} 分"
                            else -> "正好达到安全线"
                        },
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Canvas(
                    modifier = Modifier.fillMaxWidth().height(56.dp).testTag("rule_score_waterline_chart"),
                    contentDescription = "安全线 $threshold 分，自律分从早到晚为 ${points.joinToString("、")}"
                ) {
                    val pad = 9.dp.toPx()
                    val low = minOf(points.min(), threshold) - 4
                    val high = maxOf(points.max(), threshold) + 4
                    fun ordinate(value: Int) = pad + (size.height - 2 * pad) * (high - value) / (high - low)
                    val lastX = size.width - pad
                    if (points.size > 1) {
                        val step = (size.width - 2 * pad) / points.lastIndex
                        val line = Path().apply {
                            moveTo(pad, ordinate(points.first()))
                            for (i in 1..points.lastIndex) lineTo(pad + step * i, ordinate(points[i]))
                        }
                        val area = Path().apply {
                            addPath(line)
                            lineTo(lastX, size.height)
                            lineTo(pad, size.height)
                            close()
                        }
                        drawPath(area, Brush.verticalGradient(listOf(ink.copy(alpha = 0.26f), Color.Transparent)))
                        drawPath(line, ink, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    val waterline = ordinate(threshold)
                    drawLine(
                        colors.sealAccent, Offset(0f, waterline), Offset(size.width, waterline),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                    )
                    val latest = Offset(lastX, ordinate(score))
                    drawCircle(ink.copy(alpha = 0.22f), 9.dp.toPx(), latest)
                    drawCircle(surface, 6.dp.toPx(), latest)
                    drawCircle(ink, 4.dp.toPx(), latest)
                }
                Text("虚线 · 安全线 $threshold 分", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CreateDelayedReviewDialog(
    onCreate: (String, String, String, Int, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var topic by rememberSaveable { mutableStateOf("") }
    var question by rememberSaveable { mutableStateOf("") }
    var concept by rememberSaveable { mutableStateOf("") }
    var delayHours by rememberSaveable { mutableIntStateOf(0) }
    val canCreate = topic.isNotBlank() && question.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("录入延迟复查（先记 50% 暂定分）") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = topic, onValueChange = { topic = it.take(160) },
                    label = { Text("学习主题（最多 160 字）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("review_topic_input")
                )
                OutlinedTextField(
                    value = question, onValueChange = { question = it.take(800) },
                    label = { Text("30 秒抽查题（最多 800 字）") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth().testTag("review_question_input")
                )
                OutlinedTextField(
                    value = concept, onValueChange = { concept = it.take(800) },
                    label = { Text("核对关键词（最多 800 字）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("复查间隔", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (hours in listOf(0, 2, 6, 24)) {
                        FilterChip(
                            selected = delayHours == hours, onClick = { delayHours = hours },
                            label = { Text(if (hours == 0) "立即自测" else "$hours 小时后") }
                        )
                    }
                }
                if (delayHours > 0) {
                    OutlinedButton(
                        onClick = { onCreate(topic, question, concept, delayHours, true) },
                        enabled = canCreate,
                        modifier = Modifier.fillMaxWidth().testTag("create_review_with_alarm")
                    ) { Text("写入系统闹钟") }
                    Text("同时记入 50% 暂定分，保存成功后再创建解锁闹钟。", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(topic, question, concept, delayHours, false) }, enabled = canCreate) {
                Text("记入 50% 暂定分")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun DelayedMicroQuizDialog(
    item: DelayedReviewItem,
    aiBusy: Boolean,
    onSubmit: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var answer by rememberSaveable(item.id) { mutableStateOf("") }
    val deadline = rememberSaveable(item.id) { SystemClock.elapsedRealtime() + 30_000L }
    val secondsLeft by produceState(30, deadline) {
        while (value > 0) {
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            value = ((remaining + 999L) / 1000L).toInt()
            delay(minOf(remaining, 1000L))
        }
    }

    val timedOut = secondsLeft == 0
    val qiFeiColors = LocalQiFeiColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Timer,
                    contentDescription = null,
                    tint = if (timedOut) qiFeiColors.sealAccent else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (timedOut) "30 秒微抽查 · 已超时" else "30 秒微抽查 · 剩余 ${secondsLeft}s",
                    color = if (timedOut) qiFeiColors.sealAccent else MaterialTheme.colorScheme.onSurface
                )
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(item.topic, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(item.promptQuestion, style = MaterialTheme.typography.bodyMedium)
                if (timedOut) {
                    Surface(
                        color = qiFeiColors.sealContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "已超过 30 秒快答窗口（仍可提交作答供 AI 批改并记录复盘）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = qiFeiColors.sealAccent,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = answer,
                    onValueChange = { answer = it.take(1500) },
                    label = { Text("快速复述 / 造句作答（4 至 1500 字）") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth().testTag("review_answer_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(answer, SystemClock.elapsedRealtime() >= deadline) },
                enabled = !aiBusy && answer.trim().length >= 4,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("提交核验转正")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("稍后再答") } }
    )
}

private fun remainingTime(millis: Long): String {
    val minutes = (millis + 59_999L) / 60_000L
    return when {
        millis < 60_000L -> "${(millis + 999L) / 1000L} 秒"
        minutes < 60L -> "$minutes 分"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分"
    }
}

private fun exerciseLabel(type: ExerciseType): String = when (type) {
    ExerciseType.SQUATS -> "深蹲"
    ExerciseType.PUSHUPS -> "俯卧撑"
    ExerciseType.PLANK_SECONDS -> "平板支撑"
}

@Composable
private fun CreatePhysicalDebtDialog(
    onCreate: (ExerciseType, Int) -> Unit,
    onDismiss: () -> Unit
) {
    var type by rememberSaveable { mutableStateOf(ExerciseType.SQUATS) }
    var amount by rememberSaveable { mutableStateOf("20") }
    val unit = if (type == ExerciseType.PLANK_SECONDS) "秒" else "次"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增运动补打卡") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (exercise in ExerciseType.entries) {
                        FilterChip(
                            selected = type == exercise,
                            onClick = { type = exercise },
                            label = { Text(exerciseLabel(exercise)) }
                        )
                    }
                }
                OutlinedTextField(
                    value = amount, onValueChange = { amount = it.filter(Char::isDigit) },
                    label = { Text("目标（1 到 500 $unit）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, modifier = Modifier.fillMaxWidth().testTag("debt_amount_input")
                )
                Text("记入后有 48 小时免息时间，记债时不扣分。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(type, amount.toInt()) }, enabled = amount.toIntOrNull() in 1..500) {
                Text("确认添加")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

internal fun compactGraceDuration(remainingMs: Long): String = if (remainingMs >= 3_600_000L) {
    "${(remainingMs + 1_800_000L) / 3_600_000L}小时"
} else {
    "${((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1)}分钟"
}

internal fun physicalDebtStatus(debt: PhysicalDebt, now: Long): String {
    val originMs = debt.createdAt?.toDate()?.time ?: (debt.dueEpochMs - 48L * 3_600_000L).takeIf { it > 0L }
    val dateLabel = originMs?.let {
        val year = SimpleDateFormat("yyyy", Locale.US)
        val recent = now - it <= 180L * 86_400_000L || year.format(Date(now)) == year.format(Date(it))
        val pattern = if (recent) "M/d" else "yyyy/M/d"
        SimpleDateFormat(pattern, Locale.US).format(Date(it))
    }
    val days = debt.overdueDays(now)
    val status = when {
        days > 0 -> "已逾期${days}天"
        debt.dueEpochMs > 0 -> "${compactGraceDuration(debt.dueEpochMs - now)}免息"
        else -> "未设期限"
    }
    return listOfNotNull(dateLabel, status).joinToString(" ")
}

@Composable
private fun PhysicalDebtCard(debt: PhysicalDebt, now: Long, onLog: (PhysicalDebt, Int) -> Unit) {
    val colors = LocalQiFeiColors.current
    val type = debt.resolvedExerciseType()
    val plank = type == ExerciseType.PLANK_SECONDS
    val unit = if (plank) "秒" else "次"
    val required = debt.totalRequired(now)
    val outstanding = required - debt.completedAmount
    val days = debt.overdueDays(now)
    val window = physicalDebtStatus(debt, now)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, if (days > 0) colors.sealAccent else colors.borderSubtle),
        modifier = Modifier.fillMaxWidth().testTag("debt_card_${debt.id}")
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.FitnessCenter, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(exerciseLabel(type), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("${debt.completedAmount} / $required $unit", style = MaterialTheme.typography.titleSmall)
            }
            LinearProgressIndicator(
                progress = { debt.completedAmount.toFloat() / required },
                modifier = Modifier.fillMaxWidth().height(6.dp)
            )
            Text(window, style = MaterialTheme.typography.labelLarge,
                color = if (days > 0) colors.sealAccent else colors.jadePositive)
            Text(
                "原债 ${debt.baseAmount} $unit · 有效复利 +${debt.effectiveInterestPercent(now)}% · 追加 ${required - debt.baseAmount} $unit",
                style = MaterialTheme.typography.bodySmall
            )
            Text(debt.reason.displayText(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (plank) {
                var accumulatedMs by rememberSaveable { mutableLongStateOf(0L) }
                var startedAt by rememberSaveable { mutableStateOf<Long?>(null) }
                fun elapsedMs() = accumulatedMs + (startedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L)
                // 卡片每秒刷新；停表和记入时再读单调时钟，避免把刷新次数当作运动时长。
                val seconds = (elapsedMs() / 1000L).toInt().coerceAtMost(outstanding)
                Text(
                    "本轮计时 $seconds 秒 · 待还 $outstanding 秒",
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("plank_time_${debt.id}")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (startedAt == null) {
                                startedAt = SystemClock.elapsedRealtime()
                            } else {
                                accumulatedMs = elapsedMs()
                                startedAt = null
                            }
                        },
                        enabled = seconds < outstanding,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("plank_timer_${debt.id}")
                    ) {
                        Text(when {
                            seconds == outstanding -> "本轮达标"
                            startedAt != null -> "暂停计时"
                            accumulatedMs > 0 -> "继续计时"
                            else -> "开始计时"
                        })
                    }
                    Button(
                        onClick = {
                            val increment = (elapsedMs() / 1000L).toInt().coerceAtMost(outstanding)
                            startedAt = null
                            accumulatedMs = 0L
                            onLog(debt, increment)
                        },
                        enabled = seconds > 0,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("save_plank_${debt.id}")
                    ) { Text("记入 $seconds 秒") }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val increment = minOf(5, outstanding)
                    OutlinedButton(
                        onClick = { onLog(debt, increment) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("+$increment 次") }
                    Button(
                        onClick = { onLog(debt, outstanding) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("还清 $outstanding 次") }
                }
            }
        }
    }
}
