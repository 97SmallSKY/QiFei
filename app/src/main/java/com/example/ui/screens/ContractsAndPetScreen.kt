package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.EarlySleepAuditReport
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.ReceiptAuditResult
import com.example.domain.CalibrationAction
import com.example.domain.CalibrationDiagnosis
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.ExerciseType
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.ScoreLedgerEntry
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.ui.components.UsageAccessGuideDialog
import com.example.ui.components.openUsageAccessSettings
import com.example.ui.components.rememberLifecyclePermissionState
import com.example.ui.theme.LocalQiFeiColors
import kotlinx.coroutines.delay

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
    onRecordHonestSlip: (HabitRule) -> Unit,
    onCreateHabit: (String, String, HabitModuleType, String, Int, String, Int, Int, Int, Boolean) -> Unit,
    onSetHabitStatus: (HabitRule, HabitStatus) -> Unit,
    onAuditSpendingUri: (Uri, Int, Boolean) -> Unit,
    onLogDebtProgress: (PhysicalDebt, Int) -> Unit,
    onCreateDelayedReview: (String, String, String) -> Unit,
    onSubmitReviewAnswer: (DelayedReviewItem, String) -> Unit,
    onApplyCutScale: (HabitRule, Int) -> Unit,
    onApplyShiftBaseline: (HabitRule, Int, Int) -> Unit,
    onDismissCalibration: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current

    var showCreateHabitDialog by remember { mutableStateOf(false) }
    var showCreateReviewDialog by remember { mutableStateOf(false) }
    var showUsageGuideDialog by remember { mutableStateOf(false) }
    var activeQuizItem by remember { mutableStateOf<DelayedReviewItem?>(null) }
    var budgetLimitInput by remember { mutableStateOf("200") }
    var isPenaltyTransferMode by remember { mutableStateOf(false) }

    val hasUsagePerm = rememberLifecyclePermissionState {
        EarlySleepBacktrackVerifier.hasUsageStatsPermission(context)
    }

    // Zero-permission Android Photo Picker for spending/receipt verification
    val receiptPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val budget = budgetLimitInput.toIntOrNull()?.coerceIn(10, 100000) ?: 200
            onAuditSpendingUri(uri, budget, isPenaltyTransferMode)
        }
    }

    if (calibrationDialog != null) {
        val (habit, diag) = calibrationDialog
        AlertDialog(
            onDismissRequest = onDismissCalibration,
            title = { Text(diag.title) },
            text = { Text(diag.message) },
            confirmButton = {
                if (diag.action == CalibrationAction.TRIGGER_DOWNGRADE_DIAGNOSIS) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        diag.cutScaleTarget?.let { reduced ->
                            Button(onClick = { onApplyCutScale(habit, reduced) }) {
                                Text("砍规模 → $reduced ${habit.unit}")
                            }
                        }
                        if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP && diag.shiftedSleepHour != null && diag.shiftedSleepMinute != null) {
                            OutlinedButton(onClick = { onApplyShiftBaseline(habit, diag.shiftedSleepHour, diag.shiftedSleepMinute) }) {
                                Text("挪基线 → %02d:%02d".format(diag.shiftedSleepHour, diag.shiftedSleepMinute))
                            }
                        }
                        TextButton(onClick = { onSetHabitStatus(habit, HabitStatus.DORMANT) }) {
                            Text("移入休眠态（集中保主习惯）")
                        }
                    }
                } else {
                    diag.cutScaleTarget?.let { up ->
                        Button(onClick = { onApplyCutScale(habit, up) }) {
                            Text("采纳棘轮爬坡 → $up ${habit.unit}")
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCalibration) { Text("暂不调整") }
            }
        )
    }

    if (showCreateHabitDialog) {
        val activeCount = habits.count { it.resolvedStatus() == HabitStatus.ACTIVE }
        CreateHabitContractDialog(
            activeCount = activeCount,
            onCreate = { title, domain, mod, desc, target, unit, penalty, h, m, bench ->
                showCreateHabitDialog = false
                onCreateHabit(title, domain, mod, desc, target, unit, penalty, h, m, bench)
            },
            onDismiss = { showCreateHabitDialog = false }
        )
    }

    if (showCreateReviewDialog) {
        CreateDelayedReviewDialog(
            onCreate = { topic, q, concept ->
                showCreateReviewDialog = false
                onCreateDelayedReview(topic, q, concept)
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

    if (activeQuizItem != null) {
        DelayedMicroQuizDialog(
            item = activeQuizItem!!,
            aiBusy = aiBusy,
            onSubmit = { ans ->
                val target = activeQuizItem!!
                activeQuizItem = null
                onSubmitReviewAnswer(target, ans)
            },
            onDismiss = { activeQuizItem = null }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Virtual Pet MoLing (墨灵) Card
        item {
            MoLingPetCard(profile = profile)
        }

        // 2. Passive Early Sleep Backtrack Verifier (UsageStatsManager)
        item {
            val sleepHabit = habits.firstOrNull { it.resolvedModuleType() == HabitModuleType.EARLY_SLEEP }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Bedtime, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("早睡习惯 · 次日系统日志回溯取证", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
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
                    Text(
                        text = "不驻留半夜后台，直接调用 UsageStatsManager.queryEvents() 回溯昨晚亮屏记录，过滤 <30 秒看时间，社媒/视频累计 >3 分钟自动判负。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (lastSleepAudit != null) {
                        Surface(
                            color = if (lastSleepAudit.violated) qiFeiColors.sealContainer else qiFeiColors.jadeContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = lastSleepAudit.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (lastSleepAudit.violated) qiFeiColors.sealAccent else qiFeiColors.jadePositive,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (!hasUsagePerm) {
                            OutlinedButton(
                                onClick = { showUsageGuideDialog = true },
                                modifier = Modifier.weight(1f).height(48.dp).testTag("open_usage_settings_button")
                            ) {
                                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("授权使用记录")
                            }
                        }
                        Button(
                            onClick = {
                                if (!hasUsagePerm) {
                                    showUsageGuideDialog = true
                                } else {
                                    val target = sleepHabit ?: HabitRule(
                                        id = "default_sleep",
                                        title = "子时前早睡",
                                        moduleType = HabitModuleType.EARLY_SLEEP.name,
                                        penaltyPoints = 5,
                                        rewardPoints = 5,
                                        sleepCutoffHour = 23,
                                        sleepCutoffMinute = 30
                                    )
                                    onRunEarlySleepAudit(target)
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("run_sleep_audit_button")
                        ) {
                            Text("立即回溯昨晚记录")
                        }
                    }
                }
            }
        }

        // 3. Spending Budget & Cold Account Transfer AI Receipt Verification (Photo Picker)
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("消费预算 & 冷账户转账截屏核验", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = "合规零权限相册选图，由多模态 AI 核验消费账单预算或违约冷账户隔离转账回执。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = budgetLimitInput,
                        onValueChange = { budgetLimitInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("本周/单笔预算红线（元）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                isPenaltyTransferMode = false
                                receiptPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            enabled = !aiBusy,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("pick_budget_receipt_button")
                        ) {
                            Icon(Icons.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("核验消费截屏")
                        }
                        Button(
                            onClick = {
                                isPenaltyTransferMode = true
                                receiptPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            enabled = !aiBusy,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("pick_transfer_receipt_button")
                        ) {
                            Text("转账回执销账")
                        }
                    }
                }
            }
        }

        // 4. Delayed 30-Second Micro-Review Verification Queue
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Quiz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("延迟复查 · 30 秒微抽查转正", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = { showCreateReviewDialog = true },
                            modifier = Modifier.testTag("add_delayed_review_button")
                        ) {
                            Text("+ 记 50% 暂定分")
                        }
                    }
                    val pendingReviews = reviews.filter { it.resolvedStatus() == ReviewStatus.READY || it.resolvedStatus() == ReviewStatus.WAITING }
                    if (pendingReviews.isEmpty()) {
                        Text(
                            text = "暂无待抽查项目。背诵英语或学习新概念时先记 50% 暂定分，间隔后通过 30 秒微抽查转正剩余分数。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        pendingReviews.forEach { rev ->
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
                                        Text("待转正 +${rev.provisionalPoints} 分 · ${rev.promptQuestion}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Button(onClick = { activeQuizItem = rev }) {
                                        Text("30s 抽查")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Physical Debt Redemption Pool (with overdue interest)
        val pendingDebts = debts.filter { it.resolvedStatus() == DebtStatus.PENDING }
        if (pendingDebts.isNotEmpty()) {
            item {
                Text("体能还债池（逾期日息 +10% · 清零戴罪立功 +5 分）", style = MaterialTheme.typography.titleMedium)
            }
            items(pendingDebts, key = { it.id }) { debt ->
                val required = debt.totalRequired()
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = qiFeiColors.sealContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, qiFeiColors.sealAccent.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.FitnessCenter, contentDescription = null, tint = qiFeiColors.sealAccent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "${exerciseLabel(debt.resolvedExerciseType())}：${debt.completedAmount} / $required",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.weight(1f))
                            Text("原债 ${debt.baseAmount}", style = MaterialTheme.typography.labelSmall)
                        }
                        Text(debt.reason, style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(
                            progress = { (debt.completedAmount.toFloat() / required.coerceAtLeast(1)).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onLogDebtProgress(debt, 5) },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) { Text("+5 次") }
                            Button(
                                onClick = { onLogDebtProgress(debt, (required - debt.completedAmount).coerceAtLeast(1)) },
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) { Text("已完成全额清债") }
                        }
                    }
                }
            }
        }

        // 6. Active & Bench Pool Habit Contracts
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("自签契约（活跃 ${habits.count { it.resolvedStatus() == HabitStatus.ACTIVE }}/3）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Button(
                    onClick = { showCreateHabitDialog = true },
                    modifier = Modifier.testTag("create_habit_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("签下契约")
                }
            }
        }

        items(habits, key = { it.id }) { habit ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(habit.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Surface(
                            color = when (habit.resolvedStatus()) {
                                HabitStatus.ACTIVE -> qiFeiColors.jadeContainer
                                HabitStatus.BENCH_POOL -> MaterialTheme.colorScheme.primaryContainer
                                HabitStatus.DORMANT -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = when (habit.resolvedStatus()) {
                                    HabitStatus.ACTIVE -> "活跃"
                                    HabitStatus.BENCH_POOL -> "候补池"
                                    HabitStatus.DORMANT -> "休眠"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(habit.targetDesc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = "奖 +${habit.rewardPoints} / 罚 -${habit.penaltyPoints} · 近期守约 ${habit.recentSuccesses} / 违约 ${habit.recentFailures}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onRecordHonestSlip(habit) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("honest_slip_button_${habit.id}")
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("坦白违约 (-${habit.penaltyPoints})")
                        }
                        if (habit.resolvedStatus() != HabitStatus.ACTIVE) {
                            TextButton(onClick = { onSetHabitStatus(habit, HabitStatus.ACTIVE) }) {
                                Text("启用")
                            }
                        } else {
                            TextButton(onClick = { onSetHabitStatus(habit, HabitStatus.DORMANT) }) {
                                Text("移入休眠")
                            }
                        }
                    }
                }
            }
        }

        // 7. Recent Score Ledger
        if (ledger.isNotEmpty()) {
            item {
                Text("规则分账本（不可篡改审计流）", style = MaterialTheme.typography.titleMedium)
            }
            items(ledger.take(10), key = { it.id }) { entry ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.reason, style = MaterialTheme.typography.titleSmall)
                            Text(entry.evidenceSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun MoLingPetCard(profile: UserProfile?) {
    val qiFeiColors = LocalQiFeiColors.current
    val runaway = profile?.petRunaway == true
    val isDamp = profile?.resolvedThemeState() == ThemeState.DAMP_DARK
    val health = profile?.petHealth ?: 85
    val petRes = if (runaway || isDamp || health < 60) {
        R.drawable.img_pet_moling_moldy_1797652144536
    } else {
        R.drawable.img_pet_moling_happy_1797652145493
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Image(
                painter = painterResource(id = petRes),
                contentDescription = "书院灵兽墨灵",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(92.dp)
                    .clip(RoundedCornerShape(16.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (runaway) "墨灵已出走" else "书院灵兽 · 墨灵 Lv.${profile?.petLevel ?: 1}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.weight(1f))
                    Text("健康 $health%", style = MaterialTheme.typography.labelMedium, color = if (health < 60) qiFeiColors.sealAccent else qiFeiColors.jadePositive)
                }
                LinearProgressIndicator(
                    progress = { (health / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = if (health < 60) qiFeiColors.sealAccent else qiFeiColors.jadePositive
                )
                Text(
                    text = profile?.petNote ?: "墨灵正守在书案旁。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CreateHabitContractDialog(
    activeCount: Int,
    onCreate: (String, String, HabitModuleType, String, Int, String, Int, Int, Int, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val capCheck = remember(activeCount) { GoalCalibrationEngine.checkParallelHabitCap(activeCount) }
    var title by remember { mutableStateOf("") }
    var module by remember { mutableStateOf(HabitModuleType.EARLY_SLEEP) }
    var targetValue by remember { mutableStateOf("20") }
    var unit by remember { mutableStateOf("词") }
    var penalty by remember { mutableStateOf("5") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("提前自签下周契约") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (capCheck.action == CalibrationAction.MOVE_TO_BENCH_POOL) {
                    Surface(color = LocalQiFeiColors.current.sealContainer, shape = MaterialTheme.shapes.small) {
                        Text(capCheck.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("契约名称") },
                    placeholder = { Text("例如：每日背诵核心词根") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = module == HabitModuleType.EARLY_SLEEP, onClick = { module = HabitModuleType.EARLY_SLEEP; unit = "分钟"; targetValue = "3" }, label = { Text("早睡") })
                    FilterChip(selected = module == HabitModuleType.DELAYED_REVIEW, onClick = { module = HabitModuleType.DELAYED_REVIEW; unit = "词"; targetValue = "20" }, label = { Text("延迟复查") })
                    FilterChip(selected = module == HabitModuleType.SPENDING_BUDGET, onClick = { module = HabitModuleType.SPENDING_BUDGET; unit = "元"; targetValue = "200" }, label = { Text("预算") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = targetValue,
                        onValueChange = { targetValue = it.filter(Char::isDigit) },
                        label = { Text("目标值") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = penalty,
                        onValueChange = { penalty = it.filter(Char::isDigit) },
                        label = { Text("违约扣分") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCreate(
                        title.ifBlank { "自律契约" },
                        "自我约束",
                        module,
                        "每日目标 ${targetValue.ifBlank { "1" }} $unit",
                        targetValue.toIntOrNull() ?: 1,
                        unit,
                        penalty.toIntOrNull() ?: 5,
                        23,
                        30,
                        capCheck.action == CalibrationAction.MOVE_TO_BENCH_POOL
                    )
                },
                enabled = title.isNotBlank()
            ) {
                Text(if (capCheck.action == CalibrationAction.MOVE_TO_BENCH_POOL) "放入候补池" else "签下契约")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun CreateDelayedReviewDialog(
    onCreate: (String, String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var topic by remember { mutableStateOf("") }
    var question by remember { mutableStateOf("") }
    var concept by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("录入延迟复查（先记 50% 暂定分）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = topic, onValueChange = { topic = it }, label = { Text("学习主题（如：贝叶斯公式 / 英文词组）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = question, onValueChange = { question = it }, label = { Text("给自己出的 30 秒抽查题") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = concept, onValueChange = { concept = it }, label = { Text("核心要点关键词（供 AI 核对）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(topic, question, concept) }, enabled = topic.isNotBlank() && question.isNotBlank()) {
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
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var answer by remember { mutableStateOf("") }
    var secondsLeft by remember { mutableIntStateOf(30) }

    LaunchedEffect(item.id) {
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft--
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
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    onValueChange = { answer = it },
                    label = { Text("快速复述 / 造句作答") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(answer) },
                enabled = !aiBusy && answer.isNotBlank(),
                modifier = Modifier.height(48.dp)
            ) {
                Text("提交核验转正")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) { Text("稍后再答") } }
    )
}

private fun exerciseLabel(type: ExerciseType): String = when (type) {
    ExerciseType.SQUATS -> "深蹲还债"
    ExerciseType.PUSHUPS -> "俯卧撑还债"
    ExerciseType.PLANK_SECONDS -> "平板支撑还债（秒）"
}
