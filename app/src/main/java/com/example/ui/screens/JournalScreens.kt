package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.*
import com.example.ui.theme.LocalQiFeiColors
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun JournalSegments(first: String, second: String, selected: Boolean, modifier: Modifier = Modifier,
                             onSelect: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier) {
        listOf(first, second).forEachIndexed { index, label ->
            SegmentedButton(selected == (index == 1), { onSelect(index == 1) },
                SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
        }
    }
}

private fun stamp(time: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(time))

@Composable
private fun rememberSaveAction(): (suspend () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    return { save ->
        scope.launch {
            try {
                save()
            } catch (_: IOException) {
                Toast.makeText(context, "保存失败，请检查设备存储。", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun DeleteRecord(message: String, dismiss: () -> Unit, delete: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(message) },
        confirmButton = { TextButton(onClick = delete) { Text("确认删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
internal fun PaperDialog(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding(), content = content)
        }
    }
}

@Composable
internal fun NoteSearch(query: String, change: (String) -> Unit, hint: String, tag: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).background(colors.surfaceContainerLow, RoundedCornerShape(24.dp))
        .heightIn(min = 48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        BasicTextField(query, change, Modifier.weight(1f).testTag(tag).padding(10.dp), singleLine = true,
            cursorBrush = SolidColor(colors.primary), textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    field()
                }
            })
        if (query.isNotEmpty()) IconButton({ change("") }) { Icon(Icons.Filled.Close, "清空搜索") }
    }
}

@Composable
internal fun MoodDot(mood: MemoMood) {
    val ink = LocalQiFeiColors.current
    val colors = MaterialTheme.colorScheme
    val color = when (mood) {
        MemoMood.FOCUSED -> ink.jadePositive
        MemoMood.CALM -> colors.primary.copy(alpha = 0.65f)
        MemoMood.TIRED -> colors.outline
        MemoMood.ANXIOUS -> ink.sealAccent.copy(alpha = 0.7f)
        MemoMood.INSIGHT -> if (ink.isDampDark) colors.onSurface else ink.emberGold
        MemoMood.IMPORTANT -> colors.error
    }
    Spacer(Modifier.size(7.dp).background(color, CircleShape))
}

@Composable
private fun MemoMenu(memo: QuickMemo, pin: (() -> Unit)? = null, delete: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }, Modifier.size(32.dp)) {
            Icon(Icons.Filled.MoreVert, "更多操作", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            if (pin != null) DropdownMenuItem({ Text(if (memo.pinned) "取消置顶" else "置顶") },
                { open = false; pin() })
            MarkdownActions("便签", memo.id, onExported = { open = false }) {
                val heading = if (memo.title.isBlank()) "" else "## ${memo.title}\n\n"
                "${heading}${memo.mood.label} · ${stamp(memo.createdAtMs)}\n\n${memo.content}\n\n" +
                    memo.tags.joinToString("  ") { "#$it" }
            }
            if (delete != null) DropdownMenuItem({ Text("删除", color = MaterialTheme.colorScheme.error) },
                { open = false; delete() })
        }
    }
}

@Composable
private fun TaskLine(match: MatchResult, tag: String, toggle: () -> Unit) {
    val checked = match.groupValues[1] != " "
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, { toggle() }, Modifier.size(32.dp).testTag(tag))
        Text(match.groupValues[2], style = MaterialTheme.typography.bodyMedium,
            color = if (checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (checked) TextDecoration.LineThrough else null,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun MemoSheet(store: JournalAndGoalStore, memo: QuickMemo? = null, dismiss: () -> Unit) {
    MemoEditorDialog(store, memo, dismiss)
}

@Composable
internal fun MemoEditorDialog(store: JournalAndGoalStore, memo: QuickMemo?, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val journal by store.records.collectAsStateWithLifecycle()
    val bodyFocus = remember { FocusRequester() }
    val initial = remember(memo) { memo ?: QuickMemo(UUID.randomUUID().toString(), "", MemoMood.CALM,
        createdAtMs = System.currentTimeMillis(), updatedAtMs = 0) }
    var title by rememberSaveable { mutableStateOf(initial.title) }
    var body by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial.content)) }
    var mood by rememberSaveable { mutableStateOf(initial.mood) }
    var pinned by rememberSaveable { mutableStateOf(initial.pinned) }
    var tags by rememberSaveable { mutableStateOf(initial.tags) }
    var tagInput by rememberSaveable { mutableStateOf("") }
    var panel by rememberSaveable { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    val save = rememberSaveAction()
    val allTags = (tags + tagInput.split(Regex("[,，#\\s]+")).filter { it.isNotBlank() }).distinct()
    val draft = initial.copy(title = title, content = body.text, tags = allTags, mood = mood, pinned = pinned)
    val hasText = title.isNotBlank() || body.text.isNotBlank()
    fun leave() {
        if (!hasText || draft == initial) dismiss()
        else save {
            store.saveMemo(draft.copy(updatedAtMs = System.currentTimeMillis()))
            dismiss()
        }
    }
    fun togglePanel(name: String) {
        if (panel == "标签") {
            tags = allTags
            tagInput = ""
        }
        panel = if (panel == name) "" else name
    }
    PaperDialog(::leave) {
        BackHandler { leave() }
        if (remove) DeleteRecord("删除这条便签？", { remove = false }) {
            save { store.deleteMemo(initial.id); dismiss() }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(::leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Spacer(Modifier.weight(1f))
            IconButton({ pinned = !pinned }) {
                Icon(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                    if (pinned) "取消置顶" else "置顶", tint = if (pinned) colors.primary else colors.onSurfaceVariant)
            }
            MemoMenu(draft, delete = if (memo == null) null else ({ remove = true }))
            TextButton(::leave, Modifier.testTag("memo_save"), enabled = hasText) { Text("保存便签") }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val page = maxHeight
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                val titleStyle = type.headlineSmall.copy(fontWeight = FontWeight.Bold, color = colors.onBackground)
                BasicTextField(title, { title = it }, Modifier.fillMaxWidth().testTag("memo_title").padding(top = 16.dp),
                    singleLine = true, textStyle = titleStyle, cursorBrush = SolidColor(colors.primary),
                    decorationBox = { field ->
                        Box {
                            if (title.isEmpty()) Text("标题", style = titleStyle, color = colors.onSurfaceVariant)
                            field()
                        }
                    })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${stamp(initial.createdAtMs)} · 共 ${title.length + body.text.length} 字",
                        Modifier.weight(1f), style = type.labelMedium, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ togglePanel("心情") }) {
                        MoodDot(mood)
                        Text(mood.label, Modifier.padding(start = 6.dp), style = type.labelLarge)
                    }
                }
                if (tags.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        InputChip(true, { tags = tags - tag }, { Text("#$tag") },
                            trailingIcon = { Icon(Icons.Filled.Close, "移除$tag", Modifier.size(14.dp)) })
                    }
                }
                val tasks = remember(body.text) {
                    body.text.lineSequence().mapIndexedNotNull { i, line ->
                        MemoChecklist.task.matchEntire(line)?.let { i to it }
                    }.take(5).toList()
                }
                tasks.forEach { (i, match) ->
                    TaskLine(match, "editor_task_$i") {
                        body = body.copy(text = MemoChecklist.toggleLine(body.text, i))
                    }
                }
                val style = type.bodyLarge.copy(fontSize = 16.sp, lineHeight = 26.sp, color = colors.onBackground)
                BasicTextField(body, { body = it }, Modifier.fillMaxWidth().padding(top = 12.dp)
                    .heightIn(min = (page - 108.dp).coerceAtLeast(80.dp)).focusRequester(bodyFocus).testTag("memo_content"),
                    textStyle = style, cursorBrush = SolidColor(colors.primary), decorationBox = { field ->
                        Box {
                            if (body.text.isEmpty()) Text("开始写点什么…", style = style, color = colors.onSurfaceVariant)
                            field()
                        }
                    })
            }
        }
        AnimatedVisibility(panel.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                if (panel == "标签") Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(tagInput, { tagInput = it }, Modifier.weight(1f).testTag("memo_tag_input"),
                        singleLine = true, textStyle = type.bodyLarge.copy(color = colors.onBackground),
                        cursorBrush = SolidColor(colors.primary), decorationBox = { field ->
                            Box {
                                if (tagInput.isEmpty()) Text("#添加标签", color = colors.onSurfaceVariant)
                                field()
                            }
                        })
                    TextButton({ tags = allTags; tagInput = "" }) { Text("添加") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (panel == "心情") MemoMood.entries.forEach { option ->
                        FilterChip(mood == option, { mood = option; panel = "" }, { Text(option.label) },
                            Modifier.testTag("memo_mood_$option"), leadingIcon = { MoodDot(option) })
                    }
                    if (panel == "标签") {
                        val common = remember(journal.quickMemos) {
                            journal.quickMemos.flatMap { it.tags }.groupingBy { it }.eachCount()
                                .entries.sortedByDescending { it.value }.take(8).map { it.key }
                        }
                        common.filterNot { it in allTags }.forEach { tag ->
                            SuggestionChip({ tags = tags + tag }, { Text("#$tag") })
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = LocalQiFeiColors.current.borderSubtle)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("待办" to "- [ ] ", "标题" to "## ", "列表" to "- ", "引用" to "> ").forEach { (label, prefix) ->
                TextButton({
                    val inserted = MemoChecklist.insertPrefix(body.text, prefix)
                    body = TextFieldValue(inserted, TextRange(inserted.length))
                    bodyFocus.requestFocus()
                }, Modifier.weight(1f).then(if (label == "待办") Modifier.testTag("memo_tool_todo") else Modifier),
                    contentPadding = PaddingValues(6.dp)) { Text(label) }
            }
            TextButton({ togglePanel("心情") }, Modifier.weight(1.3f).testTag("memo_tool_mood"), contentPadding = PaddingValues(6.dp)) {
                MoodDot(mood)
                Text("心情", Modifier.padding(start = 4.dp))
            }
            TextButton({ togglePanel("标签") }, Modifier.weight(1f).testTag("memo_tool_tag"), contentPadding = PaddingValues(6.dp)) {
                Text("标签")
            }
        }
    }
}

@Composable
internal fun MemoList(store: JournalAndGoalStore, onSelect: (Boolean) -> Unit, settings: () -> Unit) {
    val journal by store.records.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var isGrid by rememberSaveable { mutableStateOf(true) }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberSaveAction()
    edit?.let { id -> MemoSheet(store, journal.quickMemos.find { it.id == id }) { edit = null } }
    remove?.let { id -> DeleteRecord("删除这条便签？", { remove = null }) {
        save { store.deleteMemo(id); remove = null }
    } }
    val records = remember(journal.quickMemos, query, filter) {
        val term = query.trim()
        journal.quickMemos.filter { memo ->
            (filter == "全部" || (filter == "置顶" && memo.pinned) || filter == memo.mood.label) &&
                (memo.title.contains(term, true) || memo.content.contains(term, true) || memo.tags.any { it.contains(term, true) })
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                JournalSegments("思维笔记", "便签", true, Modifier.weight(1f), onSelect)
                IconButton({ isGrid = !isGrid }, Modifier.testTag("memo_layout_toggle")) {
                    Icon(if (isGrid) Icons.Filled.ViewAgenda else Icons.Filled.GridView, if (isGrid) "切换单列" else "切换双列")
                }
                IconButton(settings, Modifier.testTag("archive_settings")) { Icon(Icons.Filled.Settings, "设置") }
            }
            NoteSearch(query, { query = it }, "搜索标题、正文或标签", "memo_search")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("全部", "置顶") + MemoMood.entries.map { it.label }).forEach {
                    FilterChip(filter == it, { filter = it }, { Text(it) })
                }
            }
            if (records.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (journal.quickMemos.isEmpty()) "还没有便签，点右下角 + 记下此刻的想法。" else "没有匹配的便签",
                    color = colors.onSurfaceVariant)
            } else LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(if (isGrid) 2 else 1),
                modifier = Modifier.fillMaxSize().testTag("memo_list"),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalItemSpacing = 12.dp,
                contentPadding = PaddingValues(bottom = 88.dp)
            ) {
                items(records, key = { it.id }) { memo ->
                    MemoCard(memo, { edit = memo.id }, { remove = memo.id }) { updated ->
                        save { store.saveMemo(updated.copy(updatedAtMs = System.currentTimeMillis())) }
                    }
                }
            }
        }
        FloatingActionButton({ edit = "" }, Modifier.align(Alignment.BottomEnd).padding(20.dp).testTag("memo_fab"),
            containerColor = LocalQiFeiColors.current.jadeContainer, contentColor = colors.primary) {
            Icon(Icons.Filled.Add, "记一笔")
        }
    }
}

@Composable
private fun MemoCard(memo: QuickMemo, edit: () -> Unit, remove: () -> Unit, update: (QuickMemo) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(onClick = edit, modifier = Modifier.fillMaxWidth().testTag("memo_${memo.id}"),
        shape = RoundedCornerShape(16.dp), border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = 0.45f)),
        color = if (memo.pinned) colors.primaryContainer.copy(alpha = 0.28f) else colors.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val lines = remember(memo.content) { memo.content.lines() }
            val first = if (memo.title.isBlank()) lines.indexOfFirst { it.isNotBlank() } else -1
            fun check(i: Int) = update(memo.copy(content = MemoChecklist.toggleLine(memo.content, i)))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val task = lines.getOrNull(first)?.let { MemoChecklist.task.matchEntire(it) }
                if (task != null) Checkbox(task.groupValues[1] != " ", { check(first) },
                    Modifier.size(28.dp).testTag("memo_task_${memo.id}_$first"))
                Text(MemoChecklist.displayTitle(memo), Modifier.weight(1f), style = type.titleMedium,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textDecoration = if (task != null && task.groupValues[1] != " ") TextDecoration.LineThrough else null)
                if (memo.pinned) Icon(Icons.Filled.PushPin, "已置顶", Modifier.size(15.dp), tint = colors.primary)
                MemoMenu(memo, { update(memo.copy(pinned = !memo.pinned)) }, remove)
            }
            val preview = lines.asSequence().withIndex().drop(first + 1).filter { it.value.isNotBlank() }.take(5).toList()
            if (preview.any { MemoChecklist.task.matches(it.value) }) {
                Column {
                    preview.forEach { (index, line) ->
                        val match = MemoChecklist.task.matchEntire(line)
                        if (match != null) TaskLine(match, "memo_task_${memo.id}_$index") { check(index) }
                        else Text(line, style = type.bodyMedium, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else if (preview.isNotEmpty()) {
                Text(MemoChecklist.previewBody(memo), style = type.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            if (memo.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                memo.tags.take(2).forEach {
                    Text("#$it", Modifier.background(colors.surfaceVariant, CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
                        style = type.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(SimpleDateFormat("M月d日", Locale.CHINA).format(Date(memo.updatedAtMs)),
                    color = colors.onSurfaceVariant, style = type.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MoodDot(memo.mood)
                    Text(memo.mood.label, style = type.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GoalList(store: JournalAndGoalStore, now: Long, onSelect: (Boolean) -> Unit) {
    val journal by store.records.collectAsStateWithLifecycle()
    var archived by rememberSaveable { mutableStateOf(false) }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    var reflect by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberSaveAction()
    remove?.let { id -> DeleteRecord("删除目标和全部反思？", { remove = null }) {
        save { store.deleteGoal(id); remove = null }
    } }
    edit?.let { id ->
        val goal = journal.longTermGoals.find { it.id == id }
        var title by rememberSaveable { mutableStateOf(goal?.title.orEmpty()) }
        var vision by rememberSaveable { mutableStateOf(goal?.vision.orEmpty()) }
        ModalBottomSheet(onDismissRequest = { edit = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (goal == null) "新目标" else "编辑目标", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("目标") })
                OutlinedTextField(vision, { vision = it }, Modifier.fillMaxWidth(), label = { Text("愿景（可选）") }, minLines = 2)
                Button(onClick = {
                    val time = System.currentTimeMillis()
                    val record = goal?.copy(title = title.trim(), vision = vision.trim(), updatedAtMs = time)
                        ?: LongTermGoal(UUID.randomUUID().toString(), title.trim(), vision.trim(), createdAtMs = time, updatedAtMs = time)
                    save { store.saveGoal(record); archived = record.archived; edit = null }
                }, enabled = title.isNotBlank()) { Text("保存目标") }
            }
        }
    }
    reflect?.let { id ->
        var note by rememberSaveable { mutableStateOf("") }
        var feeling by rememberSaveable { mutableStateOf(ReflectionFeeling.STEADY) }
        ModalBottomSheet(onDismissRequest = { reflect = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("最近怎么样？", style = MaterialTheme.typography.titleLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReflectionFeeling.entries.forEach { FilterChip(feeling == it, { feeling = it }, { Text(it.label) }) }
                }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().testTag("reflection_note"),
                    placeholder = { Text("写下近期行动、感受或自评") }, minLines = 3)
                Button(onClick = { save { store.addReflection(id, note.trim(), feeling); reflect = null } },
                    enabled = note.isNotBlank()) { Text("保存反思") }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("goal_list"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            JournalSegments("每日习惯", "长期目标", true, Modifier.fillMaxWidth(), onSelect)
            Text("弱规则 · 无需天天打卡，不扣自律分，随时记录近况与反思",
                Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ edit = "" }) { Text("+ 新目标") }
                if (archived || journal.longTermGoals.any { it.archived }) {
                    TextButton({ archived = !archived }) { Text(if (archived) "返回当前目标" else "已归档") }
                }
            }
        }
        items(journal.longTermGoals.filter { it.archived == archived }, key = { it.id }) { goal ->
            var expanded by rememberSaveable { mutableStateOf(false) }
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(goal.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        Badge { Text(goal.stage.label) }
                    }
                    val days = (now - goal.lastRecordMs).coerceAtLeast(0) / 86_400_000
                    val latest = goal.reflections.firstOrNull()
                    Text(if (latest == null) "创建 $days 天 · 还没有反思" else "距上次记录 $days 天 · ${latest.feeling.label}",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (latest != null && !expanded) Text(latest.note, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!archived) FilledTonalButton({ reflect = goal.id }) { Text("写一条反思/评价") }
                        TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
                    }
                    if (expanded) {
                        if (goal.vision.isNotEmpty()) Text(goal.vision)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SoftGoalStage.entries.forEach { stage ->
                                FilterChip(goal.stage == stage, { save {
                                    store.saveGoal(goal.copy(stage = stage, updatedAtMs = System.currentTimeMillis()))
                                } }, { Text(stage.label) })
                            }
                        }
                        FlowRow {
                            TextButton({ edit = goal.id }) { Text("编辑") }
                            TextButton({ save { store.saveGoal(goal.copy(archived = !archived, updatedAtMs = System.currentTimeMillis())) } }) {
                                Text(if (archived) "取消归档" else "归档")
                            }
                            TextButton({ remove = goal.id }) { Text("删除") }
                        }
                        goal.reflections.forEach {
                            HorizontalDivider()
                            Text("●  ${stamp(it.createdAtMs)} · ${it.feeling.label}", style = MaterialTheme.typography.labelMedium)
                            Text(it.note)
                        }
                    }
                }
            }
        }
    }
}
