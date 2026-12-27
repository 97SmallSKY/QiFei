package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.R
import com.example.data.VoiceRecorderHelper
import com.example.domain.CrystallizationCard
import com.example.domain.DifficultyTrack
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.ui.components.PermissionRationaleAndSettingsDialog
import com.example.ui.components.openAppPermissionSettings
import com.example.ui.theme.LocalQiFeiColors
import kotlinx.coroutines.delay

@Composable
fun SocraticStudioScreen(
    profile: UserProfile?,
    sessions: List<SocraticSession>,
    clues: List<MultimodalClue>,
    cards: List<CrystallizationCard>,
    aiBusy: Boolean,
    busyMessage: String,
    circuitBreakerDialog: String?,
    onToggleMentorStyle: () -> Unit,
    onStartSession: (domain: String, title: String, track: DifficultyTrack, clueId: String) -> Unit,
    onSaveDraft: (SocraticSession, String, String) -> Unit,
    onSaveFeynmanDraft: (SocraticSession, String) -> Unit,
    onRequestHint: (SocraticSession, String, String, MultimodalClue?, Boolean) -> Unit,
    onDowngradeBaseline: (SocraticSession) -> Unit,
    onDismissCircuitBreaker: () -> Unit,
    onEnterFeynman: (SocraticSession, String, String) -> Unit,
    onSubmitFeynman: (SocraticSession, String, ByteArray?) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSession = remember(sessions) {
        sessions.firstOrNull { it.resolvedState() != SocraticState.COMPLETED }
    }
    val qiFeiColors = LocalQiFeiColors.current
    val isDamp = profile?.resolvedThemeState() == ThemeState.DAMP_DARK

    var showPlankL3Dialog by remember { mutableStateOf(false) }
    var pendingHintDraft by remember { mutableStateOf("") }
    var pendingHintStuck by remember { mutableStateOf("") }

    if (circuitBreakerDialog != null && activeSession != null) {
        AlertDialog(
            onDismissRequest = onDismissCircuitBreaker,
            title = { Text("熔断安抚与防崩建议") },
            text = { Text(circuitBreakerDialog) },
            confirmButton = {
                Button(onClick = { onDowngradeBaseline(activeSession) }) {
                    Text("平滑降级保底轨")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCircuitBreaker) {
                    Text("暂歇一下再继续")
                }
            }
        )
    }

    if (showPlankL3Dialog && activeSession != null) {
        val linkedClue = clues.firstOrNull { it.id == activeSession.linkedClueId }
        PlankOverdraftL3Dialog(
            onCompletedPlank = {
                showPlankL3Dialog = false
                onRequestHint(activeSession, pendingHintDraft, pendingHintStuck, linkedClue, true)
            },
            onUnlockWithoutPlank = {
                showPlankL3Dialog = false
                onRequestHint(activeSession, pendingHintDraft, pendingHintStuck, linkedClue, false)
            },
            onDismiss = { showPlankL3Dialog = false }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Scholar Hearth / Score & Monotonic Stats Banner
        item {
            ScholarHeaderCard(
                profile = profile,
                isDamp = isDamp,
                onToggleMentorStyle = onToggleMentorStyle
            )
        }

        if (aiBusy) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(busyMessage.ifBlank { "苏格拉底引擎推演中…" }, style = MaterialTheme.typography.labelLarge)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        // 2. Active Socratic Hard State Machine OR New Challenge Composer
        if (activeSession == null) {
            item {
                NewChallengeComposer(
                    latestTeaser = cards.firstOrNull()?.tomorrowTeaser,
                    clues = clues,
                    onStartSession = onStartSession
                )
            }
        } else {
            val linkedClue = clues.firstOrNull { it.id == activeSession.linkedClueId }
            item(key = activeSession.id) {
                ActiveSocraticWorkspace(
                    session = activeSession,
                    linkedClue = linkedClue,
                    aiBusy = aiBusy,
                    onSaveDraft = onSaveDraft,
                    onSaveFeynmanDraft = onSaveFeynmanDraft,
                    onRequestHint = { draft, stuck ->
                        val nextState = SocraticStateEngine.nextHintState(activeSession.resolvedState())
                        if (nextState == SocraticState.HINT_L3) {
                            pendingHintDraft = draft
                            pendingHintStuck = stuck
                            showPlankL3Dialog = true
                        } else {
                            onRequestHint(activeSession, draft, stuck, linkedClue, false)
                        }
                    },
                    onEnterFeynman = { draft, stuck -> onEnterFeynman(activeSession, draft, stuck) },
                    onSubmitFeynman = { feynmanText, audioBytes ->
                        onSubmitFeynman(activeSession, feynmanText, audioBytes)
                    }
                )
            }
        }

        // 3. Recent completed sessions quick glance
        val completed = sessions.filter { it.resolvedState() == SocraticState.COMPLETED }.take(3)
        if (completed.isNotEmpty()) {
            item {
                Text("近期已结题闭关", style = MaterialTheme.typography.titleMedium)
            }
            items(completed, key = { it.id }) { done ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = "已结题",
                            tint = qiFeiColors.jadePositive,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(done.promptTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            Text(
                                "${done.domain} · ${done.durationMinutes} 分钟" + if (done.unripeFruit) " · 未熟之果待重炼" else " · 独立通关",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScholarHeaderCard(
    profile: UserProfile?,
    isDamp: Boolean,
    onToggleMentorStyle: () -> Unit
) {
    val qiFeiColors = LocalQiFeiColors.current
    val score = profile?.ruleScore ?: 80
    val threshold = profile?.punishmentThreshold ?: 60
    val mentor = profile?.resolvedMentorStyle() ?: MentorStyle.STRICT_MASTER

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface.copy(alpha = if (isDamp) 0.86f else 1f),
        border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            if (!isDamp) {
                Box(modifier = Modifier.fillMaxWidth().height(112.dp)) {
                    Image(
                        painter = painterResource(id = R.drawable.img_scholar_hearth_1797652145990),
                        contentDescription = "书院书案",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                    Row(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("规则分", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = "$score",
                                    style = MaterialTheme.typography.displayLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = " / 阈值 $threshold",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
                                )
                            }
                        }
                        FilterChip(
                            selected = mentor == MentorStyle.STRICT_MASTER,
                            onClick = onToggleMentorStyle,
                            label = { Text(if (mentor == MentorStyle.STRICT_MASTER) "严师模式" else "同窗模式") },
                            modifier = Modifier.testTag("mentor_style_toggle")
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("当前规则分（失守）", style = MaterialTheme.typography.labelMedium, color = qiFeiColors.sealAccent)
                        Text(
                            text = "$score / 阈值 $threshold",
                            style = MaterialTheme.typography.headlineLarge,
                            color = qiFeiColors.sealAccent
                        )
                    }
                    FilterChip(
                        selected = mentor == MentorStyle.STRICT_MASTER,
                        onClick = onToggleMentorStyle,
                        label = { Text(if (mentor == MentorStyle.STRICT_MASTER) "严师模式" else "同窗模式") },
                        modifier = Modifier.testTag("mentor_style_toggle")
                    )
                }
            }

            // Monotonic lifelong counters + ember shield
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetricMini("累计思考", "${profile?.totalThinkMinutes ?: 0} 分")
                MetricMini("顿悟结晶", "${profile?.totalEpiphanies ?: 0} 次")
                MetricMini("连续守约", "${profile?.streakDays ?: 0} 天")
                MetricMini("余温火种", "${profile?.emberCount ?: 0} 颗")
            }
        }
    }
}

@Composable
private fun MetricMini(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NewChallengeComposer(
    latestTeaser: String?,
    clues: List<MultimodalClue>,
    onStartSession: (String, String, DifficultyTrack, String) -> Unit
) {
    val domains = listOf("深度思考", "算法与系统", "语言与表达", "经济学与决策", "哲思与写作")
    var selectedDomain by remember { mutableStateOf(domains.first()) }
    var promptTitle by remember { mutableStateOf("") }
    var track by remember { mutableStateOf(DifficultyTrack.REGULAR) }
    var selectedClueId by remember { mutableStateOf("") }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, LocalQiFeiColors.current.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.LocalFireDepartment, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("立题定境 · 开启今日闭关", style = MaterialTheme.typography.titleLarge)
            }

            if (!latestTeaser.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    onClick = { promptTitle = latestTeaser },
                    modifier = Modifier.fillMaxWidth().testTag("use_tomorrow_teaser_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("昨日埋下的问题引子（点击直接立题）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(latestTeaser, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(domains) { domain ->
                    FilterChip(
                        selected = selectedDomain == domain,
                        onClick = { selectedDomain = domain },
                        label = { Text(domain) }
                    )
                }
            }

            OutlinedTextField(
                value = promptTitle,
                onValueChange = { promptTitle = it },
                label = { Text("今日要独立攻克的具体问题") },
                placeholder = { Text("例如：为什么分布式共识算法无法同时保证 CAP 三者？") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("challenge_prompt_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = track == DifficultyTrack.REGULAR,
                    onClick = { track = DifficultyTrack.REGULAR },
                    label = { Text("常规轨 · 深度攻克") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = track == DifficultyTrack.BASELINE,
                    onClick = { track = DifficultyTrack.BASELINE },
                    label = { Text("保底轨 · 3-5分钟微思考") },
                    modifier = Modifier.weight(1f)
                )
            }

            if (clues.isNotEmpty()) {
                Text("或绑定已摄入的多模态线索（闭关期锁定）：", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(clues.take(6), key = { it.id }) { clue ->
                        FilterChip(
                            selected = selectedClueId == clue.id,
                            onClick = {
                                selectedClueId = if (selectedClueId == clue.id) "" else clue.id
                                if (selectedClueId.isNotEmpty()) {
                                    promptTitle = clue.questionPrompt
                                }
                            },
                            label = { Text(clue.title.take(14)) }
                        )
                    }
                }
            }

            Button(
                onClick = { onStartSession(selectedDomain, promptTitle, track, selectedClueId) },
                enabled = promptTitle.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("start_socratic_session_button")
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("落锁闭关（进入缄默推演态）")
            }
        }
    }
}

@Composable
private fun ActiveSocraticWorkspace(
    session: SocraticSession,
    linkedClue: MultimodalClue?,
    aiBusy: Boolean,
    onSaveDraft: (SocraticSession, String, String) -> Unit,
    onSaveFeynmanDraft: (SocraticSession, String) -> Unit,
    onRequestHint: (String, String) -> Unit,
    onEnterFeynman: (String, String) -> Unit,
    onSubmitFeynman: (String, ByteArray?) -> Unit
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current
    val state = session.resolvedState()

    var draftText by remember(session.id) { mutableStateOf(session.draftText) }
    var stuckPoint by remember(session.id) { mutableStateOf(session.stuckPoint) }
    var feynmanText by remember(session.id) { mutableStateOf(session.feynmanDraft) }
    var draftChanged by remember(session.id) { mutableStateOf(false) }
    var feynmanChanged by remember(session.id) { mutableStateOf(false) }

    val savePendingDrafts by rememberUpdatedState {
        if (draftChanged) {
            onSaveDraft(session, draftText, stuckPoint)
            draftChanged = false
        }
        if (feynmanChanged) {
            onSaveFeynmanDraft(session, feynmanText)
            feynmanChanged = false
        }
    }
    LaunchedEffect(session.id, draftText, stuckPoint, feynmanText) {
        delay(800L)
        savePendingDrafts()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { savePendingDrafts() }

    val voiceRecorder = remember { VoiceRecorderHelper(context) }
    var isRecording by remember { mutableStateOf(false) }
    var recordedBytes by remember { mutableStateOf<ByteArray?>(null) }

    var showMicDeniedDialog by remember { mutableStateOf(false) }

    DisposableEffect(session.id) {
        onDispose {
            savePendingDrafts()
            voiceRecorder.stopAndDiscard()
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (voiceRecorder.startRecording()) {
                isRecording = true
            }
        } else {
            showMicDeniedDialog = true
        }
    }

    if (showMicDeniedDialog) {
        PermissionRationaleAndSettingsDialog(
            title = "需要麦克风权限以开启语音口述",
            purposeExplanation = "麦克风仅用于在你点击「语音口述」时录制费曼复述音频，帮助捕捉表述中的含糊或跳跃；你也可以直接用文字输入，完全不受影响。",
            settingsHint = "如果系统未弹出授权提示（连续拒绝后会被系统屏蔽），请点击下方前往系统「应用权限」手动开启「麦克风」。",
            showRetryRequest = true,
            onRetryRequest = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onOpenSettings = { openAppPermissionSettings(context) },
            onDismiss = { showMicDeniedDialog = false }
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Hard state machine status ribbon
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = qiFeiColors.sealContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = stateLabel(state),
                        style = MaterialTheme.typography.labelMedium,
                        color = qiFeiColors.sealAccent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = if (session.resolvedTrack() == DifficultyTrack.REGULAR) "常规轨" else "保底轨",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                if (session.unripeFruit) {
                    Text("未熟之果", style = MaterialTheme.typography.labelSmall, color = qiFeiColors.sealAccent)
                }
            }

            Text(session.promptTitle, style = MaterialTheme.typography.titleLarge)

            if (linkedClue != null && linkedClue.anchorRef.isNotBlank()) {
                Text(
                    text = "已绑定多模态私有线索（时间/原文锚点：${linkedClue.anchorRef}，仅在 L2 释放）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Unlocked tiered hints
            AnimatedVisibility(visible = session.hintL1.isNotBlank()) {
                HintRevealCard("L1 破盲区 · 反问关键词", session.hintL1)
            }
            AnimatedVisibility(visible = session.hintL2.isNotBlank()) {
                HintRevealCard("L2 轻类比 · 同构迁移 / 锚点", session.hintL2)
            }
            AnimatedVisibility(visible = session.hintL3.isNotBlank()) {
                HintRevealCard("L3 留白骨架 · 请亲自补全空白", session.hintL3)
            }

            if (state != SocraticState.FEYNMAN_POLISH) {
                // Locked / Hinting draft pad (STRICTLY NO "Show Answer" button!)
                OutlinedTextField(
                    value = draftText,
                    onValueChange = {
                        draftText = it
                        draftChanged = true
                    },
                    label = { Text("独立推演草稿板（AI 缄默期）") },
                    placeholder = { Text("写下你的推演路径、错误猜想或尝试拆解的过程，敷衍输入“不会”会被退回…") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("socratic_draft_input")
                )
                OutlinedTextField(
                    value = stuckPoint,
                    onValueChange = {
                        stuckPoint = it
                        draftChanged = true
                    },
                    label = { Text("我目前卡在哪个具体转折点？") },
                    placeholder = { Text("例如：推到第二步时，不知道为什么局部最优不能合并…") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().testTag("socratic_stuck_input")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    if (SocraticStateEngine.canRequestHint(state)) {
                        val nextLabel = when (SocraticStateEngine.nextHintState(state)) {
                            SocraticState.HINT_L1 -> "请求 L1 启发"
                            SocraticState.HINT_L2 -> "请求 L2 类比"
                            else -> "解锁 L3 留白"
                        }
                        OutlinedButton(
                            onClick = { onRequestHint(draftText, stuckPoint) },
                            enabled = !aiBusy,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("request_hint_button")
                        ) {
                            Icon(Icons.Filled.Lightbulb, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(nextLabel)
                        }
                    }

                    Button(
                        onClick = {
                            savePendingDrafts()
                            onEnterFeynman(draftText, stuckPoint)
                        },
                        enabled = !aiBusy,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("enter_feynman_button")
                    ) {
                        Icon(Icons.Filled.Psychology, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("想通了 · 去助发")
                    }
                }
            } else {
                // FEYNMAN_POLISH zone
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("破悱而发 · 费曼表达打磨区", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                        Text(
                            text = "请像讲给一位外行朋友一样复述你的理解。AI 会专门捕捉含糊、跳跃或词不达意之处并追问。",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (session.feynmanProbe.isNotBlank()) {
                    HintRevealCard("AI 追问（请针对以下模糊点补充说明）", session.feynmanProbe)
                }

                OutlinedTextField(
                    value = feynmanText,
                    onValueChange = {
                        feynmanText = it
                        feynmanChanged = true
                    },
                    label = { Text("用你自己的话完整复述收获") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("feynman_input")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            if (isRecording) {
                                recordedBytes = voiceRecorder.stopAndReadBytes()
                                isRecording = false
                            } else {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    if (voiceRecorder.startRecording()) isRecording = true
                                } else {
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("feynman_voice_button")
                    ) {
                        Icon(
                            if (isRecording) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = "语音复述",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                isRecording -> "停止录音"
                                recordedBytes != null -> "已录语音 ✓"
                                else -> "语音口述"
                            }
                        )
                    }

                    Button(
                        onClick = { onSubmitFeynman(feynmanText, recordedBytes) },
                        enabled = !aiBusy,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("submit_feynman_button")
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("提交打磨结晶")
                    }
                }
            }
        }
    }
}

@Composable
private fun HintRevealCard(title: String, body: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PlankOverdraftL3Dialog(
    onCompletedPlank: () -> Unit,
    onUnlockWithoutPlank: () -> Unit,
    onDismiss: () -> Unit
) {
    var running by remember { mutableStateOf(false) }
    var remainingSeconds by remember { mutableIntStateOf(20) }

    LaunchedEffect(running) {
        while (running && remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds--
        }
        if (running && remainingSeconds == 0) {
            running = false
            onCompletedPlank()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.FitnessCenter, contentDescription = null) },
        title = { Text("L3 留白骨架 · 透支密钥") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "动用 L3 留白骨架会将本题记为「未熟之果」（3 天后变式重炼）。你也可以先完成 20 秒平板支撑作为体能透支密钥！",
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Filled.Timer, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (running) "平板支撑进行中：${remainingSeconds}s" else "平板支撑倒计时：${remainingSeconds}s",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { running = !running },
                modifier = Modifier.testTag("plank_overdraft_start_button")
            ) {
                Text(if (running) "暂停计时" else "开始 20 秒平板支撑")
            }
        },
        dismissButton = {
            TextButton(onClick = onUnlockWithoutPlank) {
                Text("直接记未熟之果解锁")
            }
        }
    )
}

private fun stateLabel(state: SocraticState): String = when (state) {
    SocraticState.LOCKED -> "LOCKED · 闭关生愤"
    SocraticState.ASSESSING_EFFORT -> "ASSESSING · 诚意检验"
    SocraticState.HINT_L1 -> "HINT L1 · 破盲区"
    SocraticState.HINT_L2 -> "HINT L2 · 轻类比"
    SocraticState.HINT_L3 -> "HINT L3 · 留白骨架"
    SocraticState.FEYNMAN_POLISH -> "FEYNMAN · 破悱而发"
    SocraticState.COMPLETED -> "COMPLETED · 结晶蓄火"
}
