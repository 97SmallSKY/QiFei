package com.example.ui.screens

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.data.countMeaningfulThoughtChars
import com.example.domain.cloudFocusSeconds
import com.example.domain.CrystallizationCard
import com.example.domain.DifficultyTrack
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.ReflectionTimelineHelper
import com.example.domain.SocraticSession
import com.example.domain.SocraticStarterPrompts
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.UserProfile
import com.example.domain.reforgeId
import com.example.ui.components.RichMarkdownBlockEditor
import com.example.ui.components.RichMarkdownViewer
import com.example.ui.components.rememberVoiceCapture
import com.example.ui.theme.LocalQiFeiColors
import java.text.SimpleDateFormat
import java.util.Calendar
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
    requestedSession: String? = null,
    onSessionOpened: () -> Unit = {},
    lastSessionId: String? = null,
    onSessionSelected: (String) -> Unit = {},
    loadFocusSeconds: suspend (SocraticSession) -> Int = { it.cloudFocusSeconds },
    onFocusSaved: (SocraticSession, Int, Boolean) -> Unit = { _, _, _ -> },
    onAbandonSession: ((SocraticSession, Int) -> Unit)? = null,
    pendingWebSessionId: String? = null,
    onResumeWebReply: (SocraticSession) -> Unit = {},
    onResumeAssessment: (SocraticSession) -> Unit = {}
) {
    val unfinished = remember(sessions) { sessions.filter { it.resolvedState() != SocraticState.COMPLETED } }
    // 切题或切换页面后，单独恢复每道题的草稿与计时。
    val workspaces = rememberSaveableStateHolder()
    // 两个数据源都会按更新时间排序。保存草稿只改变顺序，选中的题目保持不变。
    val openIds = unfinished.mapTo(linkedSetOf()) { it.id }
    var previousIds by rememberSaveable { mutableStateOf(openIds) }
    var selectedId by rememberSaveable { mutableStateOf(requestedSession ?: lastSessionId ?: openIds.firstOrNull()) }
    val newSession = unfinished.firstOrNull { it.id !in previousIds }
    val selectedSession = when {
        newSession != null -> newSession
        selectedId == null -> null
        else -> unfinished.firstOrNull { it.id == selectedId } ?: unfinished.firstOrNull()
    }
    val linkedClue = selectedSession?.let { selected -> clues.firstOrNull { it.id == selected.linkedClueId } }
    // 旧版线索题可能超过练习标题的 200 字上限。用户未改题时，页面和模型都使用原问题。
    val question = linkedClue?.questionPrompt
    val activeSession = if (question != null && question.length > 200 &&
        selectedSession.promptTitle == question.take(200)
    ) selectedSession.copy(promptTitle = question) else selectedSession
    LaunchedEffect(openIds) {
        (previousIds - openIds).forEach { workspaces.removeState(it) }
        if (newSession != null) workspaces.removeState("new_challenge")
        previousIds = openIds
        selectedId = activeSession?.id
    }
    LaunchedEffect(requestedSession) {
        if (requestedSession != null) {
            selectedId = requestedSession
            onSessionOpened()
        }
    }
    LaunchedEffect(activeSession?.id) {
        activeSession?.let { onSessionSelected(it.id) }
    }

    var hintSessionId by rememberSaveable { mutableStateOf<String?>(null) }

    val hintSession = unfinished.firstOrNull { it.id == (hintSessionId ?: activeSession?.id) }
    if (circuitBreakerDialog != null && hintSession != null) {
        AlertDialog(
            onDismissRequest = onDismissCircuitBreaker,
            title = { Text("休息一下，换个思路") },
            text = { Text("「${hintSession.promptTitle.practiceTitle}」\n$circuitBreakerDialog", Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                Button(onClick = { onDowngradeBaseline(hintSession) }) {
                    Text("切换快速模式")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCircuitBreaker) {
                    Text("暂歇一下再继续")
                }
            }
        )
    }

    Column(modifier.fillMaxSize().testTag("studio_list").padding(horizontal = 20.dp)) {
        if (!aiBusy && pendingWebSessionId != null) {
            unfinished.firstOrNull { it.id == pendingWebSessionId }?.let { waiting ->
                OutlinedButton(onClick = {
                    selectedId = waiting.id
                    onResumeWebReply(waiting)
                }, modifier = Modifier.fillMaxWidth().testTag("resume_web_reply")) {
                    Text("继续粘贴网页回复 · ${waiting.promptTitle.practiceTitle}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (aiBusy) {
            Text(busyMessage.ifBlank { "正在检查思路…" }, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        var showMenu by remember { mutableStateOf(false) }
        var abandoning by remember { mutableStateOf(false) }
        val controls: @Composable () -> Unit = {
            TextButton(onClick = onToggleMentorStyle, contentPadding = PaddingValues(4.dp),
                modifier = Modifier.testTag("mentor_style_toggle")) {
                Text(if (profile?.resolvedMentorStyle() == MentorStyle.PEER_COMPANION) "温和引导" else "严格点评")
            }
            if (unfinished.isNotEmpty()) Box {
                IconButton(onClick = { showMenu = true }, modifier = Modifier.testTag("session_menu")) {
                    Icon(Icons.Filled.MoreHoriz, "更多练习操作")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false },
                    modifier = Modifier.widthIn(min = 248.dp)) {
                    DropdownMenuItem(text = { Text("新建练习") }, onClick = { selectedId = null; showMenu = false })
                    val dateFormat = remember { SimpleDateFormat("M月d日", Locale.CHINA) }
                    unfinished.forEach { session ->
                        val date = session.createdAt?.let { dateFormat.format(it.toDate()) }
                        val stage = if (session.resolvedState() == SocraticState.FEYNMAN_POLISH) "待复述" else "探索中"
                        val subtitle = listOfNotNull(date, session.domain, stage).joinToString(" · ")
                        DropdownMenuItem(
                            text = {
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    Text(session.promptTitle.practiceTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(subtitle, Modifier.clearAndSetSemantics { stateDescription = subtitle },
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            onClick = { selectedId = session.id; showMenu = false },
                            modifier = Modifier.testTag("session_${session.id}")
                        )
                    }
                    if (activeSession != null && onAbandonSession != null) DropdownMenuItem(
                        text = { Text("放弃本题", color = MaterialTheme.colorScheme.error) },
                        onClick = { abandoning = true; showMenu = false }, enabled = !aiBusy,
                        modifier = Modifier.testTag("abandon_session_button")
                    )
                }
            }
        }
        if (activeSession == null) {
            workspaces.SaveableStateProvider("new_challenge") {
                var domain by rememberSaveable { mutableStateOf(SocraticStarterPrompts.byDomain.keys.first()) }
                val reflection = ReflectionTimelineHelper.isReflectionDomain(domain)
                var questionText by rememberSaveable { mutableStateOf("") }
                var track by rememberSaveable { mutableStateOf(DifficultyTrack.REGULAR) }
                var domainMenu by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            TextButton(onClick = { domainMenu = true }, modifier = Modifier.testTag("domain_menu")) {
                                Text("$domain ▾")
                            }
                            DropdownMenu(expanded = domainMenu, onDismissRequest = { domainMenu = false }) {
                                SocraticStarterPrompts.byDomain.keys.forEach { name ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = { domain = name; domainMenu = false })
                                }
                            }
                        }
                        controls()
                    }
                    Text(if (reflection) "最近卡在哪件事上？" else "今天想弄懂什么问题？", style = MaterialTheme.typography.headlineMedium)
                    OutlinedTextField(questionText, { questionText = it.take(200) },
                        placeholder = {
                            Text(if (reflection) "写下一直没做成的事（如投简历、准备面试），或选下方切口" else "写下问题，或选择下方推荐题")
                        }, minLines = 3,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().testTag("challenge_prompt_input"))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DifficultyTrack.entries.forEach { mode ->
                            FilterChip(selected = track == mode, onClick = { track = mode },
                                label = { Text(if (mode == DifficultyTrack.REGULAR) "常规" else "快速") })
                        }
                    }
                    Button(onClick = { onStartSession(domain, questionText.trim(), track, "") },
                        enabled = questionText.isNotBlank() && !aiBusy, shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("start_socratic_session_button")) {
                        Text(if (reflection) "开始自我反思" else "开始独立思考")
                    }
                    Text("推荐题", Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium)
                    val teaser = cards.firstOrNull { it.domain == domain }?.tomorrowTeaser?.takeIf { it.isNotBlank() }
                    val suggestions = listOfNotNull(teaser) + SocraticStarterPrompts.byDomain.getValue(domain)
                    Surface(shape = MaterialTheme.shapes.large) {
                        Column {
                            suggestions.distinct().take(3).forEach { prompt ->
                                Text(prompt, Modifier.fillMaxWidth().clickable { questionText = prompt.take(200) }.padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        } else {
            workspaces.SaveableStateProvider(activeSession.id) {
                ActiveSocraticWorkspace(
                    session = activeSession, linkedClue = linkedClue, aiBusy = aiBusy,
                    controls = controls, confirmAbandon = abandoning, dismissAbandon = { abandoning = false },
                    loadFocusSeconds = loadFocusSeconds, onFocusSaved = onFocusSaved,
                    onSaveDraft = onSaveDraft, onSaveFeynmanDraft = onSaveFeynmanDraft,
                    onRequestHint = { draft, stuck, plank ->
                        hintSessionId = activeSession.id
                        onRequestHint(activeSession, draft, stuck, linkedClue, plank)
                    },
                    onResumeAssessment = onResumeAssessment.takeUnless { activeSession.id == pendingWebSessionId },
                    onEnterFeynman = { draft, stuck -> onEnterFeynman(activeSession, draft, stuck) },
                    onAbandonSession = onAbandonSession,
                    onSubmitFeynman = { text, audio, seconds ->
                        onSubmitFeynmanWithFocus(activeSession, text, audio, seconds)
                    }
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.ActiveSocraticWorkspace(
    session: SocraticSession,
    controls: @Composable () -> Unit,
    confirmAbandon: Boolean,
    dismissAbandon: () -> Unit,
    loadFocusSeconds: suspend (SocraticSession) -> Int,
    onFocusSaved: (SocraticSession, Int, Boolean) -> Unit,
    linkedClue: MultimodalClue?,
    aiBusy: Boolean,
    onSaveDraft: (SocraticSession, String, String) -> Unit,
    onSaveFeynmanDraft: (SocraticSession, String) -> Unit,
    onRequestHint: (String, String, Boolean) -> Unit,
    onResumeAssessment: ((SocraticSession) -> Unit)?,
    onEnterFeynman: (String, String) -> Unit,
    onAbandonSession: ((SocraticSession, Int) -> Unit)?,
    onSubmitFeynman: (String, ByteArray?, Int) -> Unit
) {
    val qiFeiColors = LocalQiFeiColors.current
    val state = session.resolvedState()
    val reflection = ReflectionTimelineHelper.isReflectionDomain(session.domain)
    val step = session.stepIndex
    var draftText by rememberSaveable(session.id) { mutableStateOf(session.draftText) }
    var stuckPoint by rememberSaveable(session.id) { mutableStateOf(session.stuckPoint) }
    var feynmanText by rememberSaveable(session.id) { mutableStateOf(session.feynmanDraft) }
    var draftChanged by remember(session.id) { mutableStateOf(false) }
    var feynmanChanged by remember(session.id) { mutableStateOf(false) }

    // 只累计本题在前台的时间。切题或退到后台时保留未满一秒的部分。
    val initialSeconds by produceState<Int?>(null, session.id) { value = loadFocusSeconds(session) }
    val initialMillis = (initialSeconds ?: return) * 1000L
    var focusMillis by rememberSaveable(session.id) { mutableLongStateOf(initialMillis) }
    var paused by rememberSaveable(session.id) { mutableStateOf(false) }
    var startedAt by remember(session.id) { mutableStateOf<Long?>(null) }
    // 系统保存界面快照后，计时器仍会写入本机。恢复旧快照时不能丢掉这段时间。
    fun elapsedMillis() = maxOf(focusMillis, initialMillis) + (startedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L)
    LifecycleResumeEffect(session.id, paused) {
        if (!paused) startedAt = SystemClock.elapsedRealtime()
        onPauseOrDispose {
            focusMillis = elapsedMillis()
            startedAt = null
            onFocusSaved(session, (focusMillis / 1000).toInt(), true)
        }
    }

    val savePendingDrafts by rememberUpdatedState {
        if (draftChanged || feynmanChanged) onFocusSaved(session, (elapsedMillis() / 1000).toInt(), true)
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

    DisposableEffect(session.id) {
        onDispose { savePendingDrafts() }
    }

    var showPlank by rememberSaveable(session.id) { mutableStateOf(false) }
    if (showPlank && state == SocraticState.HINT_L2) {
        PlankOverdraftL3Dialog(
            reforgeDays = if (session.reforgeId == null) 3 else 7,
            onRequest = { plank ->
                showPlank = false
                onRequestHint(draftText, stuckPoint, plank)
            },
            onDismiss = { showPlank = false }
        )
    }

    if (confirmAbandon && onAbandonSession != null) {
        AlertDialog(
            onDismissRequest = { dismissAbandon() },
            title = { Text("确定放弃本题？") },
            text = {
                Text("「${session.promptTitle.practiceTitle}」放弃后无法继续。系统不会透露答案，不生成笔记。扣 3 分，记入自律分记录。",
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(
                    enabled = !aiBusy,
                    onClick = {
                        dismissAbandon()
                        savePendingDrafts()
                        onAbandonSession(session, (elapsedMillis() / 1000).toInt())
                    }
                ) {
                    Text("确认放弃", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { dismissAbandon() }) { Text("继续思考") }
            }
        )
    }

    val effort = remember(draftText, stuckPoint, session.track) {
        SocraticStateEngine.effortDraftProgress(draftText, stuckPoint, session.resolvedTrack())
    }
    val enoughDraft = remember(draftText) { countMeaningfulThoughtChars(draftText) >= 8 }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("socratic_steps")) {
            stepNames.forEachIndexed { index, label ->
                val status = when {
                    index < step -> "已完成"
                    index > step -> "未解锁"
                    state == SocraticState.ASSESSING_EFFORT -> "校验中"
                    else -> "进行中"
                }
                Box(Modifier.size(if (index == step) 10.dp else 8.dp)
                    .background(if (index <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .semantics { contentDescription = label; stateDescription = status })
            }
        }
        CandleFocusTimer(startedAt != null, ::elapsedMillis, { onFocusSaved(session, it, false) }) { paused = !paused }
        controls()
    }
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RichMarkdownViewer(session.promptTitle.practiceTitle, Modifier.semantics(mergeDescendants = true) { heading() }, style = MaterialTheme.typography.titleLarge)
            var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { nowMs = System.currentTimeMillis() }
            LaunchedEffect(nowMs) {
                val midnight = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    add(Calendar.DATE, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                delay(midnight.timeInMillis - nowMs)
                nowMs = System.currentTimeMillis()
            }
            val meta = remember(session.createdAt, session.updatedAt, nowMs) {
                ReflectionTimelineHelper.formatSessionMeta(session.createdAt?.toDate()?.time, session.updatedAt?.toDate()?.time, nowMs)
            }
            Text(if (reflection) "${session.domain} · $meta" else meta,
                modifier = Modifier.testTag("session_created_meta"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (state == SocraticState.ASSESSING_EFFORT && !aiBusy && onResumeAssessment != null) {
            OutlinedButton(
                onClick = { onResumeAssessment(session) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("resume_assessment_button")
            ) {
                Text("评估已中断？恢复上次进度")
            }
        }
        if (session.reforgeId != null) {
            Text("试着换一个条件或举一个反例，再独立想一遍。", style = MaterialTheme.typography.bodyMedium)
        }
        if (linkedClue != null && linkedClue.anchorRef.isNotBlank()) {
            Text(
                text = if (step >= 2 && session.hintL2.isNotBlank()) {
                    "素材位置 · ${linkedClue.anchorRef}"
                } else {
                    "获得第二步提示后显示原文位置。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // Unlocked tiered hints
        AnimatedVisibility(visible = step >= 1 && session.hintL1.isNotBlank()) {
            HintRevealCard("轻提示", session.hintL1)
        }
        AnimatedVisibility(visible = step >= 2 && session.hintL2.isNotBlank()) {
            HintRevealCard("举个例子", session.hintL2)
        }
        AnimatedVisibility(visible = step >= 3 && session.hintL3.isNotBlank()) {
            HintRevealCard(
                if (state == SocraticState.HINT_L3) "补全思路 · 回到草稿板补全空白" else "补全思路",
                session.hintL3, highlightBlanks = true
            )
        }

        if (state != SocraticState.FEYNMAN_POLISH) {
            val draftHint = if (reflection) "写下当时发生了什么，以及你的真实感受…" else "写下尝试过的办法和推理过程…"
            ThoughtEditor("思考草稿", draftHint, "socratic_draft_input", draftText, {
                draftText = it
                draftChanged = true
            }, allowAppend = true)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${effort.currentChars} / ${effort.minChars} 字", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = when {
                        effort.ready && !enoughDraft -> "复述前，请在草稿板写满 8 字。"
                        effort.ready -> "字数已达标，获取提示前会检查思路。"
                        effort.currentChars < effort.minChars -> "还差 ${effort.minChars - effort.currentChars} 字"
                        else -> "请补充尝试过的一步，或写出具体疑问。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tags = ReflectionTimelineHelper.stuckPointSuggestions(session.domain)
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
                label = { Text("卡在哪里？") },
                placeholder = {
                    Text(if (reflection) "例如：改了三遍简历，点投递前却关掉了页面…" else "例如：推到第二步时，不知道为什么局部最优不能合并…")
                },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("socratic_stuck_input")
            )

        } else {
            // FEYNMAN_POLISH zone
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("复述整理", style = MaterialTheme.typography.titleSmall, color = qiFeiColors.jadePositive)
                    Text(
                        text = "像讲给朋友听一样，说说你是怎么想通的。AI 会追问没讲清的地方。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (session.feynmanProbe.isNotBlank()) {
                HintRevealCard("AI 追问", session.feynmanProbe)
            }

            val voice = rememberVoiceCapture()
            var recordingNote by remember { mutableStateOf(false) }
            ThoughtEditor("用自己的话复述", "输入 10 至 4000 字，或录音后提交。", "feynman_input", feynmanText, {
                feynmanText = it
                feynmanChanged = true
            }, voiceEnabled = !voice.recording, onRecording = { recordingNote = it })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = voice.toggle,
                    enabled = !recordingNote && (!aiBusy || voice.recording),
                    contentPadding = PaddingValues(8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("feynman_voice_button")
                ) {
                    Icon(
                        if (voice.recording) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            voice.recording -> "停止录音"
                            voice.bytes != null -> "已录语音 ✓"
                            else -> "语音口述"
                        }
                    )
                }

                Button(
                    onClick = {
                        savePendingDrafts()
                        onSubmitFeynman(feynmanText, voice.bytes, (elapsedMillis() / 1000).toInt())
                    },
                    enabled = !aiBusy && !recordingNote && !voice.recording && (countMeaningfulThoughtChars(feynmanText) >= 10 || voice.bytes != null),
                    contentPadding = PaddingValues(8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("submit_feynman_button")
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("提交复述")
                }
            }
        }
    }
    if (state != SocraticState.FEYNMAN_POLISH) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            if (SocraticStateEngine.canRequestHint(state)) {
                OutlinedButton(
                    onClick = {
                        if (state == SocraticState.HINT_L2) showPlank = true
                        else onRequestHint(draftText, stuckPoint, false)
                    },
                    enabled = !aiBusy && effort.ready,
                    shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("request_hint_button")
                ) {
                    Text("要一点提示")
                }
            }

            Button(
                onClick = {
                    savePendingDrafts()
                    onEnterFeynman(draftText, stuckPoint)
                },
                enabled = !aiBusy && state != SocraticState.ASSESSING_EFFORT &&
                    effort.ready && enoughDraft,
                shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("enter_feynman_button")
            ) {
                Text("想通了，去复述")
            }
        }
    }
}

@Composable
private fun CandleFocusTimer(running: Boolean, elapsedMillis: () -> Long, onTick: (Int) -> Unit, onToggle: () -> Unit) {
    var seconds by remember { mutableIntStateOf((elapsedMillis() / 1000).toInt()) }
    LaunchedEffect(running) {
        do {
            val elapsed = elapsedMillis()
            seconds = (elapsed / 1000).toInt()
            if (running) {
                onTick(seconds)
                delay(1000 - elapsed % 1000)
            }
        } while (running)
    }
    Surface(onClick = onToggle, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.testTag("focus_timer")) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocalFireDepartment, if (running) "暂停专注" else "继续专注",
                modifier = Modifier.size(16.dp))
            Text("%02d:%02d".format(Locale.US, seconds / 60, seconds % 60), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ThoughtEditor(
    label: String, placeholder: String, tag: String, value: String, change: (String) -> Unit,
    allowAppend: Boolean = false, voiceEnabled: Boolean = true, onRecording: (Boolean) -> Unit = {}
) {
    var full by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val editor: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            if (allowAppend) Box {
                var expanded by remember { mutableStateOf(false) }
                val context = LocalContext.current
                fun append(result: String) {
                    expanded = false
                    if (result == value) Toast.makeText(context, "草稿最多 4000 字，剩余空间不足", Toast.LENGTH_SHORT).show()
                    else change(result)
                }
                TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("draft_append_menu"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("+ 续记", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text("插入此刻时间") },
                        onClick = { append(ReflectionTimelineHelper.appendTimestampHeading(value, System.currentTimeMillis())) },
                        modifier = Modifier.testTag("draft_insert_timestamp"))
                    DropdownMenuItem(text = { Text("插入反思框架") },
                        onClick = { append(ReflectionTimelineHelper.appendReflectionTemplate(value, System.currentTimeMillis())) },
                        modifier = Modifier.testTag("draft_insert_reflection_template"))
                }
            }
            IconButton({ full = !full }) {
                if (full) Icon(Icons.Default.FullscreenExit, "退出全屏")
                else Icon(Icons.Default.Fullscreen, "全屏专注写作")
            }
        }
        RichMarkdownBlockEditor(value, change, tag, maxLength = 4000, placeholder = placeholder,
            fullPage = full, voiceEnabled = voiceEnabled, onRecording = onRecording)
    }
    if (full) PaperDialog({ full = false }) { editor() }
    else Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column { editor() }
    }
}

@Composable
private fun HintRevealCard(title: String, body: String, highlightBlanks: Boolean = false) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
            RichMarkdownViewer(body, highlightBlanks = highlightBlanks, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PlankOverdraftL3Dialog(
    reforgeDays: Int,
    onRequest: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var running by remember { mutableStateOf(false) }
    var remainingSeconds by rememberSaveable { mutableIntStateOf(20) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { running = false }

    LaunchedEffect(running) {
        while (running && remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds--
        }
        if (running && remainingSeconds == 0) {
            running = false
            onRequest(true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.FitnessCenter, contentDescription = null) },
        title = { Text("第 3 步提示 · 补全思路") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "获得第 3 步提示（L3）后，本题会记为「待重练」，$reforgeDays 天后换题重练。你也可以先做 20 秒平板支撑。",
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
                Text(if (running) "暂停计时" else if (remainingSeconds < 20) "继续计时" else "开始 20 秒平板支撑")
            }
        },
        dismissButton = {
            TextButton(onClick = { onRequest(false) }) {
                Text("记为待重练并申请 L3")
            }
        }
    )
}
