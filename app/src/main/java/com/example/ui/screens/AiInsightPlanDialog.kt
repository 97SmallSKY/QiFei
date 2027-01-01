package com.example.ui.screens

import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.*
import com.example.domain.HabitCadence
import com.example.domain.HabitModuleType
import com.example.domain.HabitStatus
import com.example.ui.theme.LocalQiFeiColors
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.catch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiInsightPlanDialog(vm: QiFeiViewModel, onDismiss: () -> Unit) {
    val state by vm.aiInsightState.collectAsStateWithLifecycle()
    val savedPrompt by vm.aiInsightPrompt.collectAsStateWithLifecycle()
    val profiles by vm.aiStore.profiles.collectAsStateWithLifecycle()
    val active by vm.aiStore.active.collectAsStateWithLifecycle()
    var engineId by rememberSaveable { mutableStateOf<String?>(null) }
    val engine = profiles.find { it.id == engineId } ?: defaultInsightProfile(profiles, active)
    var engineMenu by remember { mutableStateOf(false) }
    var range by rememberSaveable { mutableStateOf(state.entry?.range ?: InsightTimeRange.LAST_30_DAYS) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<InsightPlaceholder?>(null) }
    var confirming by remember { mutableStateOf<AiSuggestionCard?>(null) }
    var editor by remember { mutableStateOf<String?>(null) }
    val template = editor ?: savedPrompt.orEmpty()
    val records by key(range) {
        produceState<DataState<Map<InsightPlaceholder, InsightSection>>>(DataState.Loading, vm, range) {
            vm.insightSections(range).catch { value = DataState.Error("读取复盘记录失败，请检查网络和本机存储。") }
                .collect { value = DataState.Success(it) }
        }
    }
    val sections = (records as? DataState.Success)?.data.orEmpty()
    val expanded = remember(template, range, sections, state.turns) { state.expandMessage(template, range, sections) }
    val ready = !state.loading && records is DataState.Success && savedPrompt != null
    val colors = MaterialTheme.colorScheme
    val ink = LocalQiFeiColors.current
    val type = MaterialTheme.typography
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val conversation = rememberLazyListState()
    val cards = rememberLazyListState()

    LaunchedEffect(state.entry?.id, state.turns.size, state.pendingLabel) {
        if (state.turns.isNotEmpty()) conversation.scrollToItem(state.turns.lastIndex)
        if (!state.loading) cards.scrollToItem(0)
    }

    fun edit(text: String) {
        editor = text
        vm.saveAiInsightPrompt(text)
    }

    PaperDialog(onDismiss) {
        val focus = LocalFocusManager.current
        val compact = LocalConfiguration.current.screenHeightDp < 600 || WindowInsets.isImeVisible
        fun send(card: AiSuggestionCard? = null) {
            focus.clearFocus()
            val prompt = card?.followUpTemplate(template) ?: template
            val label = card?.title ?: insightTokenPattern.replace(template, "").trim()
                .lineSequence().first().take(32).ifBlank { "综合复盘" }
            val task = if (state.turns.isEmpty() && card?.id != "week") AiTask.INSIGHT_ANALYSIS else AiTask.ACTION_PLAN
            vm.sendAiInsightMessage(label, prompt, range, task, engine.id, sections)
        }

        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AI 复盘与计划", style = if (compact) type.titleMedium else type.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                val name = when {
                    engine.id == AWS_CODEX_PROFILE_ID -> "AWS 自建 AI"
                    engine.type == AiProviderType.FIREBASE_DEFAULT -> "内置 AI"
                    else -> engine.displayName
                }
                Surface(onClick = { engineMenu = true }, enabled = !state.loading, shape = CircleShape,
                    color = ink.jadeContainer, contentColor = ink.jadePositive, modifier = Modifier.testTag("insight_engine")) {
                    Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f, fill = false), style = type.labelLarge, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                }
                DropdownMenu(expanded = engineMenu, onDismissRequest = { engineMenu = false }) {
                    profiles.forEach { profile ->
                        DropdownMenuItem(text = { Text(profile.displayName) },
                            trailingIcon = { if (profile.id == engine.id) Icon(Icons.Filled.Check, "已选") },
                            onClick = { engineId = profile.id; engineMenu = false })
                    }
                }
            }
            TextButton({ showHistory = true }, enabled = !state.loading, contentPadding = PaddingValues(6.dp),
                modifier = Modifier.widthIn(max = 48.dp)) { Text("历史") }
            IconButton(onDismiss) { Icon(Icons.Filled.Close, "关闭复盘") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
            InsightTimeRange.entries.forEach { choice ->
                val selected = range == choice
                Surface(selected = selected, onClick = { range = choice }, enabled = !state.loading, shape = CircleShape,
                    color = if (selected) ink.jadeContainer else colors.background,
                    contentColor = if (selected) ink.jadePositive else colors.onSurfaceVariant,
                    border = if (selected) null else BorderStroke(1.dp, ink.borderSubtle), modifier = Modifier.weight(1f)) {
                    Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                        Text(choice.label, style = type.labelLarge)
                    }
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("insight_reports"), state = conversation,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.turns.isEmpty() && state.pendingLabel == null) item {
                Column(Modifier.padding(vertical = if (compact) 0.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = ink.jadePositive)
                        Text("想先看看哪件事？", style = type.titleLarge)
                    }
                    Text("点建议直接发送，或在下方写问题。点记录名称预览明细，也可以移除不想发送的记录。",
                        color = colors.onSurfaceVariant, style = type.bodyMedium)
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surface) {
                        Column {
                            InsightPlaceholder.entries.forEach { token ->
                                val selected = token.token in template
                                Row(Modifier.fillMaxWidth().clickable(enabled = ready) { preview = token }
                                    .padding(horizontal = 14.dp).heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                        null, Modifier.size(18.dp), tint = if (selected) ink.jadePositive else colors.outline)
                                    Text(token.label, Modifier.weight(1f).padding(start = 10.dp), style = type.bodyMedium)
                                    Text(if (selected) "${sections[token]?.itemCount ?: 0} 条" else "未选",
                                        style = type.labelMedium, color = colors.onSurfaceVariant)
                                    Icon(Icons.Filled.ChevronRight, null, Modifier.size(18.dp), tint = colors.outline)
                                }
                            }
                        }
                    }
                    Text("只有确认应用后，启悱才会修改习惯、目标或便签。", style = type.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
            items(state.turns) { turn ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Surface(Modifier.align(Alignment.End), shape = MaterialTheme.shapes.large, color = ink.jadeContainer) {
                        Text(turn.displayLabel, Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            style = type.titleSmall, color = ink.jadePositive)
                    }
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surface, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(turn.range.label, color = ink.jadePositive, style = type.labelMedium)
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("综合诊断", style = type.titleMedium, fontWeight = FontWeight.Bold)
                                    Text(turn.reply.diagnosis, style = type.bodyMedium)
                                    for ((name, lines) in listOf("亮点" to turn.reply.highlights,
                                        "风险" to turn.reply.risks, "分步计划" to turn.reply.planSteps)) {
                                        if (lines.isEmpty()) continue
                                        Text(name, Modifier.padding(top = 6.dp), style = type.titleSmall,
                                            color = if (name == "风险") ink.sealAccent else ink.jadePositive)
                                        lines.forEachIndexed { i, line ->
                                            Text("${i + 1}. $line", style = type.bodyMedium)
                                        }
                                    }
                                }
                            }
                            Row {
                                TextButton({ clipboard.copyWebPrompt(turn.reply.report()) }) { Text("复制报告") }
                                TextButton({ vm.saveAiInsightReport(turn) }, enabled = !state.loading) { Text("存为便签") }
                            }
                        }
                    }
                }
            }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val error = state.error ?: (records as? DataState.Error)?.message
        val status = error ?: state.pendingLabel?.let { "正在分析 · $it" } ?: state.notice
        if (status != null || !compact) Text(status ?: "待选建议 · 点卡片直接发送", Modifier.padding(horizontal = 16.dp),
            style = type.labelMedium, color = if (error == null) colors.onSurfaceVariant else colors.error)

        LazyRow(Modifier.fillMaxWidth().testTag("insight_cards"), state = cards,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = if (compact) 4.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(state.suggestions, key = { it.id }) { card ->
                val applied = card.id in state.entry?.appliedSuggestionIds.orEmpty()
                Surface(onClick = { send(card) }, enabled = ready, shape = MaterialTheme.shapes.large,
                    shadowElevation = 3.dp, color = colors.surface, border = BorderStroke(1.dp, ink.borderSubtle),
                    modifier = Modifier.width(218.dp).testTag("insight_card_${card.id}")) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 32.dp)) {
                            Text(card.title, Modifier.weight(1f), style = type.titleSmall, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            if (applied) Text("已应用", style = type.labelSmall, color = ink.jadePositive)
                            else if (card.actionPayload != null) {
                                TextButton({ confirming = card }, enabled = ready,
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                    modifier = Modifier.height(if (compact) 36.dp else 44.dp)
                                        .testTag("insight_apply_${card.id}")) { Text("应用") }
                            } else Icon(Icons.Filled.NorthEast, null, Modifier.size(16.dp), tint = ink.jadePositive)
                        }
                        Text(card.summary.ifEmpty { card.followUpPrompt }, style = type.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
        Surface(color = colors.surface, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(bottom = 8.dp)) {
                LazyRow(Modifier.fillMaxWidth().testTag("insight_tokens"),
                    contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(InsightPlaceholder.entries) { token ->
                        val selected = token.token in template
                        FilterChip(selected = selected, onClick = { preview = token }, enabled = ready, shape = CircleShape,
                            label = { Text("${token.token} · ${sections[token]?.itemCount ?: 0}", style = type.labelMedium) },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Filled.Check, "已插入", Modifier.size(14.dp)) }
                            } else null, modifier = Modifier.testTag("insight_token_${token.name}"))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (records is DataState.Loading) "正在读取记录…" else
                        "展开后 ${expanded.text.length} 字" + if (expanded.wasCompressed) " · ${expanded.compressionNote}" else "",
                        Modifier.weight(1f), style = type.labelMedium, color = colors.onSurfaceVariant)
                    TextButton({ editor = DEFAULT_INSIGHT_PROMPT; vm.resetAiInsightPrompt() }, enabled = ready,
                        modifier = Modifier.height(if (compact) 32.dp else 42.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text("恢复默认") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (savedPrompt != null) {
                        val highlight = remember(ink) {
                            VisualTransformation { text ->
                                val builder = AnnotatedString.Builder(text)
                                insightTokenPattern.findAll(text.text).forEach { match ->
                                    builder.addStyle(SpanStyle(color = ink.jadePositive, background = ink.jadeContainer,
                                        fontWeight = FontWeight.Bold), match.range.first, match.range.last + 1)
                                }
                                TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
                            }
                        }
                        OutlinedTextField(template, ::edit, visualTransformation = highlight,
                            placeholder = { Text("写下问题或插入记录") }, textStyle = type.bodyMedium,
                            shape = MaterialTheme.shapes.large, maxLines = if (compact) 2 else 3,
                            modifier = Modifier.weight(1f).testTag("insight_prompt"))
                    }
                    Button({ send() }, enabled = ready && template.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp)) { Text("发送") }
                }
            }
        }
    }

    preview?.let { token ->
        val selected = token.token in template
        val inserted = if (template.isEmpty() || template.endsWith('\n')) template + token.token
            else template + "\n" + token.token
        val result = if (selected) expanded else state.expandMessage(inserted, range, sections)
        val section = result.sections[token]
        AlertDialog(onDismissRequest = { preview = null },
            title = { Text("${token.label} · ${section?.itemCount ?: 0} 条") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (selected) "将发送 ${section?.charCount ?: 0} 字" else "插入后将发送 ${section?.charCount ?: 0} 字",
                        style = type.labelLarge, color = ink.jadePositive)
                    if (result.wasCompressed) Text(result.compressionNote, style = type.labelMedium)
                    SelectionContainer { Text(section?.content.orEmpty(), style = type.bodyMedium) }
                }
            },
            confirmButton = {
                TextButton({
                    edit(if (selected) template.replace(token.token, "") else inserted)
                    preview = null
                }) { Text(if (selected) "从提示词移除" else "插入到提示词") }
            },
            dismissButton = { TextButton({ preview = null }) { Text("关闭") } })
    }

    confirming?.let { card ->
        val habits by vm.habitsState.collectAsStateWithLifecycle()
        val payload = requireNotNull(card.actionPayload)
        var canApply = true
        val description = when (card.actionType) {
            AiSuggestionActionType.ADD_HABIT, AiSuggestionActionType.ADJUST_HABIT -> {
                val add = card.actionType == AiSuggestionActionType.ADD_HABIT
                try {
                    val rule = card.proposedHabit((habits as? DataState.Success)?.data.orEmpty())
                    buildString {
                        append(if (add) "新增习惯" else "调整习惯")
                        append("「${rule.title}」\n${HabitCadence.fromHabit(rule).formatSummary()}")
                        append("\n完成奖励 ${rule.rewardPoints} 分，未完成扣 ${rule.penaltyPoints} 分")
                        if (rule.resolvedModuleType() == HabitModuleType.EARLY_SLEEP) {
                            append("\n目标入睡时间 %02d:%02d".format(Locale.US, rule.sleepCutoffHour, rule.sleepCutoffMinute))
                        }
                        if (add) append(if (rule.resolvedStatus() == HabitStatus.ACTIVE) "\n加入进行中习惯" else "\n加入备选列表")
                        else append("\n原打卡记录和提醒保持不变。")
                    }
                } catch (e: IllegalArgumentException) {
                    canApply = false
                    e.message.orEmpty()
                }
            }
            AiSuggestionActionType.ADD_GOAL -> "新增长期目标「${payload.goalTitle}」\n${payload.goalDescription}"
            AiSuggestionActionType.ADD_MEMO -> "新增便签「${payload.memoTitle}」\n" +
                payload.checklist.joinToString("\n") { "☐ $it" }
            AiSuggestionActionType.ADVICE_ONLY -> ""
        }
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text("确认变更") },
            text = { Text(description, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton({ confirming = null; vm.applyAiSuggestion(card) }, enabled = canApply && !state.loading) {
                    Text("确认应用")
                }
            }, dismissButton = { TextButton({ confirming = null }) { Text("取消") } })
    }

    if (showHistory) {
        val history by vm.aiInsightHistory.collectAsStateWithLifecycle()
        var deleting by remember { mutableStateOf<AiInsightHistoryEntry?>(null) }
        val time = remember { SimpleDateFormat("yyyy/M/d HH:mm", Locale.US) }
        AlertDialog(onDismissRequest = { showHistory = false }, title = { Text("复盘历史") },
            text = {
                if (history.isEmpty()) Text("还没有复盘记录。这里会保留最近 20 次对话。")
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 430.dp).testTag("insight_history_list")) {
                    items(history, key = { it.id }) { entry ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable {
                                vm.loadAiInsightHistory(entry)
                                range = entry.range
                                showHistory = false
                            }.padding(vertical = 12.dp)) {
                                Text(entry.turns.firstOrNull()?.displayLabel.orEmpty(), style = type.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${time.format(Date(entry.createdAtMs))} · ${entry.range.label} · ${entry.turns.size} 轮",
                                    color = colors.onSurfaceVariant, style = type.bodySmall)
                            }
                            IconButton({ deleting = entry }) { Icon(Icons.Filled.DeleteOutline, "删除对话") }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ vm.loadAiInsightHistory(null); showHistory = false }) { Text("新建对话") } },
            dismissButton = { TextButton({ showHistory = false }) { Text("关闭") } })
        deleting?.let { entry ->
            AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这次复盘？") },
                text = { Text("已应用的习惯、目标和便签会保留。") },
                confirmButton = {
                    TextButton({ vm.deleteAiInsightHistory(entry.id); deleting = null }) { Text("确认删除") }
                }, dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
        }
    }
}
