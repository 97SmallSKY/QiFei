package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.R
import com.example.data.VoiceRecorderHelper
import com.example.domain.CrystallizationCard
import com.example.domain.DelayedReviewItem
import com.example.domain.DifficultyTrack
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.ReviewStatus
import com.example.domain.SocraticSession
import com.example.domain.SocraticStarterPrompts
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.domain.reforgeId
import com.example.ui.components.PermissionRationaleAndSettingsDialog
import com.example.ui.components.openAppPermissionSettings
import com.example.ui.theme.EmberGlow
import com.example.ui.theme.LocalQiFeiColors
import com.example.ui.theme.PineInkPrimary
import com.example.ui.theme.ScholarMonoFamily
import com.example.ui.theme.SilkCardSurface
import com.example.ui.theme.WarmCandleAmber
import java.util.Locale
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
    modifier: Modifier = Modifier,
    onSubmitFeynmanWithFocus: (SocraticSession, String, ByteArray?, Int) -> Unit =
        { session, text, audio, _ -> onSubmitFeynman(session, text, audio) },
    reviews: List<DelayedReviewItem> = emptyList(),
    onLaunchReforge: (CrystallizationCard) -> Unit = {},
    onOpenReview: (DelayedReviewItem) -> Unit = {},
    onAbandonSession: ((SocraticSession, Int) -> Unit)? = null
) {
    val waiting = remember(reviews) {
        reviews.filter { it.status == ReviewStatus.READY.name || it.status == ReviewStatus.WAITING.name }
            .sortedBy { it.unlockEpochMs }
    }
    val fruit = remember(cards) { cards.filter { it.unripeFruit }.sortedBy { it.nextReforgeEpochMs } }
    val now by produceState(System.currentTimeMillis(), waiting, fruit) {
        val unlocks = (waiting.map { it.unlockEpochMs } + fruit.map { it.nextReforgeEpochMs }).sorted()
        value = System.currentTimeMillis()
        for (time in unlocks) {
            if (time > value) {
                delay(time - value)
                value = System.currentTimeMillis()
            }
        }
    }
    val reviewsDue = remember(waiting, now) { waiting.count { it.unlockEpochMs <= now } }
    val fruitDue = remember(fruit, now) { fruit.count { it.nextReforgeEpochMs <= now } }
    val unfinished = remember(sessions) { sessions.filter { it.resolvedState() != SocraticState.COMPLETED } }
    // 切出闭关页时，LazyColumn 只保存可见项。单独保留每道未结题的草稿与计时。
    val workspaces = rememberSaveableStateHolder()
    // 两个数据源都会按更新时间排序。保存草稿只改变顺序，选中的题目保持不变。
    val openIds = unfinished.mapTo(linkedSetOf()) { it.id }
    var previousIds by rememberSaveable { mutableStateOf(openIds) }
    var selectedId by rememberSaveable { mutableStateOf(openIds.firstOrNull()) }
    val newSession = unfinished.firstOrNull { it.id !in previousIds }
    val activeSession = when {
        newSession != null -> newSession
        selectedId == null -> null
        else -> unfinished.firstOrNull { it.id == selectedId } ?: unfinished.firstOrNull()
    }
    LaunchedEffect(openIds) {
        (previousIds - openIds).forEach { workspaces.removeState(it) }
        if (newSession != null) workspaces.removeState("new_challenge")
        previousIds = openIds
        selectedId = activeSession?.id
    }
    val qiFeiColors = LocalQiFeiColors.current
    val isDamp = profile?.resolvedThemeState() == ThemeState.DAMP_DARK

    var showPlankL3Dialog by remember(activeSession?.id) { mutableStateOf(false) }
    var pendingHintDraft by remember { mutableStateOf("") }
    var pendingHintStuck by remember { mutableStateOf("") }
    var hintSessionId by rememberSaveable { mutableStateOf<String?>(null) }

    val hintSession = unfinished.firstOrNull { it.id == (hintSessionId ?: activeSession?.id) }
    if (circuitBreakerDialog != null && hintSession != null) {
        AlertDialog(
            onDismissRequest = onDismissCircuitBreaker,
            title = { Text("熔断安抚与防崩建议") },
            text = { Text("「${hintSession.promptTitle}」\n$circuitBreakerDialog") },
            confirmButton = {
                Button(onClick = { onDowngradeBaseline(hintSession) }) {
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
        modifier = modifier.fillMaxSize().testTag("studio_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (unfinished.isNotEmpty()) {
            stickyHeader(key = "session_picker") { _ ->
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        unfinished.forEach { session ->
                            FilterChip(
                                selected = activeSession?.id == session.id,
                                onClick = { selectedId = session.id },
                                label = {
                                    Text(session.promptTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                modifier = Modifier.widthIn(max = 144.dp).testTag("session_${session.id}")
                            )
                        }
                    }
                    TextButton(onClick = { selectedId = null }, enabled = activeSession != null) {
                        Text("+ 新开一题")
                    }
                }
            }
        }

        if (fruitDue + reviewsDue > 0) {
            item(key = "consolidation") {
                Surface(
                    color = qiFeiColors.sealContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().testTag("consolidation_radar")
                ) {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("今日巩固雷达", color = qiFeiColors.sealAccent, style = MaterialTheme.typography.titleSmall)
                        if (fruitDue > 0) TextButton(
                            onClick = { onLaunchReforge(fruit.first()) }, enabled = !aiBusy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("radar_reforge")
                        ) { Text("重炼 $fruitDue 张") }
                        if (reviewsDue > 0) TextButton(
                            onClick = { onOpenReview(waiting.first()) }, enabled = !aiBusy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("radar_review")
                        ) { Text("抽查 $reviewsDue 题") }
                    }
                }
            }
        }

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
            item(key = "new_challenge") {
                workspaces.SaveableStateProvider("new_challenge") {
                    NewChallengeComposer(
                        latestTeaser = cards.firstOrNull()?.tomorrowTeaser,
                        clues = clues,
                        onStartSession = onStartSession
                    )
                }
            }
        } else {
            val linkedClue = clues.firstOrNull { it.id == activeSession.linkedClueId }
            item(key = "workspace_${activeSession.id}") {
                workspaces.SaveableStateProvider(activeSession.id) {
                    ActiveSocraticWorkspace(
                        session = activeSession,
                        linkedClue = linkedClue,
                        aiBusy = aiBusy,
                        onSaveDraft = onSaveDraft,
                        onSaveFeynmanDraft = onSaveFeynmanDraft,
                        onRequestHint = { draft, stuck ->
                            hintSessionId = activeSession.id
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
                        onAbandonSession = onAbandonSession,
                        onSubmitFeynman = { feynmanText, audioBytes, seconds ->
                            onSubmitFeynmanWithFocus(activeSession, feynmanText, audioBytes, seconds)
                        }
                    )
                }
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
                                "${done.domain} · ${done.durationMinutes} 分钟" + if (done.unripeFruit) " · 未熟之果" else " · 独立通关",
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
                            modifier = Modifier.heightIn(min = 48.dp).testTag("mentor_style_toggle")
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
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mentor_style_toggle")
                    )
                }
            }

            // Monotonic lifelong counters + ember shield
            FlowRow(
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
    val domains = SocraticStarterPrompts.byDomain.keys.toList()
    var selectedDomain by rememberSaveable { mutableStateOf(domains.first()) }
    var promptTitle by rememberSaveable { mutableStateOf("") }
    var track by rememberSaveable { mutableStateOf(DifficultyTrack.REGULAR) }
    var selectedClueId by rememberSaveable { mutableStateOf("") }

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
                    onClick = {
                        promptTitle = latestTeaser
                        selectedClueId = ""
                    },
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

            Text("精选开卷示范题", style = MaterialTheme.typography.titleSmall)
            key(selectedDomain) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(SocraticStarterPrompts.byDomain.getValue(selectedDomain)) { question ->
                        val chosen = promptTitle == question
                        Surface(
                            onClick = {
                                promptTitle = question
                                selectedClueId = ""
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = if (chosen) LocalQiFeiColors.current.jadeContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = if (chosen) BorderStroke(1.dp, LocalQiFeiColors.current.jadePositive) else null,
                            modifier = Modifier.width(232.dp)
                        ) {
                            Text(question, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }

            OutlinedTextField(
                value = promptTitle,
                onValueChange = { promptTitle = it.take(200) },
                label = { Text("今日要独立攻克的具体问题") },
                placeholder = { Text("写下你的问题，或点选一道示范题再修改。") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("challenge_prompt_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = track == DifficultyTrack.REGULAR,
                    onClick = { track = DifficultyTrack.REGULAR },
                    label = { Text("常规轨 · 深思", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = track == DifficultyTrack.BASELINE,
                    onClick = { track = DifficultyTrack.BASELINE },
                    label = { Text("保底轨 3–5 分钟", style = MaterialTheme.typography.bodySmall) },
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
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("start_socratic_session_button")
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("落锁闭关")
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
    onAbandonSession: ((SocraticSession, Int) -> Unit)?,
    onSubmitFeynman: (String, ByteArray?, Int) -> Unit
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current
    val state = session.resolvedState()
    val step = when (state) {
        SocraticState.LOCKED -> 0
        SocraticState.ASSESSING_EFFORT -> when {
            session.hintL2.isNotBlank() -> 2
            session.hintL1.isNotBlank() -> 1
            else -> 0
        }
        SocraticState.HINT_L1 -> 1
        SocraticState.HINT_L2 -> 2
        SocraticState.HINT_L3 -> 3
        SocraticState.FEYNMAN_POLISH -> 4
        SocraticState.COMPLETED -> 5
    }

    var draftText by rememberSaveable(session.id) { mutableStateOf(session.draftText) }
    var stuckPoint by rememberSaveable(session.id) { mutableStateOf(session.stuckPoint) }
    var feynmanText by rememberSaveable(session.id) { mutableStateOf(session.feynmanDraft) }
    var draftChanged by remember(session.id) { mutableStateOf(false) }
    var feynmanChanged by remember(session.id) { mutableStateOf(false) }

    // 只累计本题在前台的时间。切题或退到后台时保留未满一秒的部分。
    var focusMillis by rememberSaveable(session.id) { mutableLongStateOf(0L) }
    var paused by rememberSaveable(session.id) { mutableStateOf(false) }
    var startedAt by remember(session.id) { mutableStateOf<Long?>(null) }
    fun elapsedMillis() = focusMillis + (startedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L)
    LifecycleResumeEffect(session.id, paused) {
        if (!paused) startedAt = SystemClock.elapsedRealtime()
        onPauseOrDispose {
            focusMillis = elapsedMillis()
            startedAt = null
        }
    }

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
    var confirmAbandon by remember(session.id) { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (isRecording) {
            voiceRecorder.stopAndDiscard()
            isRecording = false
        }
    }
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

    if (confirmAbandon && onAbandonSession != null) {
        AlertDialog(
            onDismissRequest = { confirmAbandon = false },
            title = { Text("确定放弃本题？") },
            text = {
                Text("「${session.promptTitle}」退堂后无法继续。系统不会透露答案，不生成结晶卡。按规则契约扣 3 分，记入规则分账本。")
            },
            confirmButton = {
                TextButton(
                    enabled = !aiBusy,
                    onClick = {
                        confirmAbandon = false
                        savePendingDrafts()
                        onAbandonSession(session, (elapsedMillis() / 1000).toInt())
                    }
                ) {
                    Text("确认退堂", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAbandon = false }) { Text("继续思考") }
            }
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = qiFeiColors.sealContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (state == SocraticState.ASSESSING_EFFORT) "诚意校验中" else "第 ${step + 1} / 5 步",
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

            SocraticSteps(step, assessing = state == SocraticState.ASSESSING_EFFORT)
            Text(session.promptTitle, style = MaterialTheme.typography.titleLarge)
            if (session.reforgeId != null) {
                Text("请换一个条件或举一个反例，脱离原提示独立推演。", style = MaterialTheme.typography.bodyMedium)
            }
            CandleFocusTimer(
                running = startedAt != null,
                elapsedMillis = ::elapsedMillis,
                onToggle = { paused = !paused }
            )

            if (linkedClue != null && linkedClue.anchorRef.isNotBlank()) {
                Text(
                    text = if (step >= 2 && session.hintL2.isNotBlank()) {
                        "私有线索 · ${linkedClue.anchorRef}"
                    } else {
                        "已绑定私有线索，获得 L2 启发后显示原文位置。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Unlocked tiered hints
            AnimatedVisibility(visible = step >= 1 && session.hintL1.isNotBlank()) {
                HintRevealCard("L1 破盲区 · 反问关键词", session.hintL1)
            }
            AnimatedVisibility(visible = step >= 2 && session.hintL2.isNotBlank()) {
                HintRevealCard("L2 轻类比 · 同构迁移 / 锚点", session.hintL2)
            }
            AnimatedVisibility(visible = step >= 3 && session.hintL3.isNotBlank()) {
                HintRevealCard(
                    if (state == SocraticState.HINT_L3) "L3 留白骨架 · 回到草稿板补全空白" else "L3 留白骨架",
                    session.hintL3, highlightBlanks = true
                )
            }

            if (state != SocraticState.FEYNMAN_POLISH) {
                val effort = remember(draftText, stuckPoint, session.track) {
                    SocraticStateEngine.effortDraftProgress(draftText, stuckPoint, session.resolvedTrack())
                }
                OutlinedTextField(
                    value = draftText,
                    onValueChange = {
                        draftText = it.take(4000)
                        draftChanged = true
                    },
                    label = { Text("独立推演草稿板（AI 缄默期）") },
                    placeholder = { Text("写下你的推演路径、错误猜想或尝试拆解的过程，敷衍输入“不会”会被退回…") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("socratic_draft_input")
                )
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("草稿与卡点", style = MaterialTheme.typography.labelMedium)
                        Text("${effort.currentChars} / ${effort.minChars} 字", style = MaterialTheme.typography.labelMedium)
                    }
                    LinearProgressIndicator(
                        progress = { (effort.currentChars.toFloat() / effort.minChars).coerceAtMost(1f) },
                        color = if (effort.ready) qiFeiColors.jadePositive else EmberGlow,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag("effort_progress")
                    )
                    Text(
                        text = when {
                            effort.ready -> "已达到字数要求，启发前还会校验推演过程。"
                            effort.currentChars < effort.minChars -> "还差 ${effort.minChars - effort.currentChars} 字"
                            else -> "请补充尝试过的一步，或写出具体疑问。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column {
                    Text("常见卡点 · 点选追加", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tags = listOf("概念边界不清", "反例推不出来", "两步推导之间断层", "不知如何拆子问题", "原理懂但不会迁移")
                        val separator = if (stuckPoint.isBlank() || stuckPoint.last() in "、，。\n ") "" else "、"
                        tags.forEach { tag ->
                            val added = tag in stuckPoint
                            FilterChip(
                                selected = added,
                                enabled = !added && stuckPoint.length + separator.length + tag.length <= 1000,
                                onClick = {
                                    stuckPoint += separator + tag
                                    draftChanged = true
                                },
                                label = { Text(tag, style = MaterialTheme.typography.bodySmall) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = stuckPoint,
                    onValueChange = {
                        stuckPoint = it.take(1000)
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
                            enabled = !aiBusy && effort.ready,
                            contentPadding = PaddingValues(8.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("request_hint_button")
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
                        enabled = !aiBusy && state != SocraticState.ASSESSING_EFFORT,
                        contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("enter_feynman_button")
                    ) {
                        Icon(Icons.Filled.Psychology, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("我来复述")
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
                        Text("破悱而发 · 费曼表达打磨区", style = MaterialTheme.typography.titleSmall, color = qiFeiColors.jadePositive)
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
                        contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("feynman_voice_button")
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
                        onClick = {
                            savePendingDrafts()
                            onSubmitFeynman(feynmanText, recordedBytes, (elapsedMillis() / 1000).toInt())
                        },
                        enabled = !aiBusy,
                        contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("submit_feynman_button")
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("提交结晶")
                    }
                }
            }
            if (onAbandonSession != null) {
                TextButton(
                    onClick = { confirmAbandon = true },
                    enabled = !aiBusy,
                    modifier = Modifier.align(Alignment.CenterHorizontally).testTag("abandon_session_button")
                ) {
                    Text("主动退堂（放弃本题）", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CandleFocusTimer(running: Boolean, elapsedMillis: () -> Long, onToggle: () -> Unit) {
    var seconds by remember { mutableIntStateOf((elapsedMillis() / 1000).toInt()) }
    LaunchedEffect(running) {
        do {
            val elapsed = elapsedMillis()
            seconds = (elapsed / 1000).toInt()
            if (running) delay(1000 - elapsed % 1000)
        } while (running)
    }
    val breath = if (running) {
        rememberInfiniteTransition(label = "书案烛火").animateFloat(
            initialValue = 0.8f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Reverse),
            label = "烛光明暗"
        )
    } else null
    val jade = LocalQiFeiColors.current.jadePositive
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
            .padding(horizontal = 12.dp, vertical = 6.dp).testTag("focus_timer"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Canvas(Modifier.size(54.dp)) {
            val unit = size.minDimension / 54
            val light = breath?.value ?: 0.36f
            val center = Offset(27 * unit, 21 * unit)
            val radius = (17f + light * 5 + (seconds / 60f).coerceAtMost(1f) * 4) * unit
            drawCircle(
                Brush.radialGradient(listOf(EmberGlow.copy(alpha = light * 0.6f), Color.Transparent), center, radius),
                radius = radius, center = center
            )
            drawRoundRect(jade, Offset(13 * unit, 44 * unit), Size(28 * unit, 3 * unit), CornerRadius(2 * unit))
            drawRoundRect(WarmCandleAmber, Offset(21 * unit, 29 * unit), Size(12 * unit, 15 * unit), CornerRadius(2 * unit))
            drawLine(SilkCardSurface, Offset(24 * unit, 31 * unit), Offset(24 * unit, 41 * unit), 1.5f * unit)
            drawLine(PineInkPrimary, center, Offset(27 * unit, 30 * unit), 1.5f * unit)
            val flame = Path().apply {
                moveTo(28 * unit, (20 - 14 * light) * unit)
                cubicTo(27 * unit, 15 * unit, 14 * unit, 23 * unit, 27 * unit, 28 * unit)
                cubicTo(36 * unit, 25 * unit, 33 * unit, 16 * unit, 28 * unit, (20 - 14 * light) * unit)
                close()
            }
            drawPath(flame, EmberGlow, alpha = light)
            drawCircle(SilkCardSurface, 3 * unit * light, Offset(27 * unit, 23 * unit))
        }
        Column(Modifier.weight(1f)) {
            Text("烛火专注", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60),
                style = MaterialTheme.typography.headlineMedium, fontFamily = ScholarMonoFamily
            )
        }
        OutlinedButton(onClick = onToggle, modifier = Modifier.testTag("focus_toggle")) {
            Text(if (running) "暂停" else "继续")
        }
    }
}

@Composable
private fun HintRevealCard(title: String, body: String, highlightBlanks: Boolean = false) {
    val hint = remember(body, highlightBlanks) {
        buildAnnotatedString {
            append(body)
            if (highlightBlanks) {
                val blank = SpanStyle(color = PineInkPrimary, background = EmberGlow, fontWeight = FontWeight.Bold)
                Regex("【___】|___").findAll(body).forEach { match ->
                    addStyle(blank, match.range.first, match.range.last + 1)
                }
            }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
            Text(hint, style = MaterialTheme.typography.bodyMedium)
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
                Text("记为未熟之果并申请 L3")
            }
        }
    )
}

@Composable
private fun SocraticSteps(current: Int, assessing: Boolean) {
    val colors = LocalQiFeiColors.current
    val labels = listOf("闭关生愤", "破盲区", "轻类比", "留白骨架", "破悱结晶")
    val pulse = if (assessing) {
        rememberInfiniteTransition(label = "诚意校验").animateFloat(
            initialValue = 0.5f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
            label = "校验中的阶梯"
        )
    } else null
    Row(Modifier.fillMaxWidth().testTag("socratic_steps")) {
        labels.forEachIndexed { index, label ->
            val active = index == current
            val done = index < current
            val status = when {
                done -> "已完成"
                active && assessing -> "校验中"
                active -> "进行中"
                else -> "未解锁"
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val left = if (index <= current) colors.jadePositive else colors.borderSubtle
                        val right = if (done) colors.jadePositive else colors.borderSubtle
                        Spacer(Modifier.weight(1f).height(2.dp).background(if (index == 0) Color.Transparent else left))
                        Spacer(Modifier.weight(1f).height(2.dp).background(if (index == labels.lastIndex) Color.Transparent else right))
                    }
                    if (done) {
                        Icon(
                            Icons.Filled.CheckCircle, contentDescription = null, tint = colors.jadePositive,
                            modifier = Modifier.size(28.dp).background(MaterialTheme.colorScheme.surface, CircleShape)
                        )
                    } else {
                        Box(
                            Modifier.size(28.dp).graphicsLayer { if (active) alpha = pulse?.value ?: 1f }
                                .background(if (active) EmberGlow else MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (index in 1..3) "L$index" else "${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) PineInkPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Text(
                    label, style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = when {
                        done -> colors.jadePositive
                        active -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(top = 4.dp).semantics { stateDescription = status }
                )
            }
        }
    }
}
