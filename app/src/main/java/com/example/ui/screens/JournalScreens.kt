package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.*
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoSheet(store: JournalAndGoalStore, memo: QuickMemo? = null, dismiss: () -> Unit) {
    var content by rememberSaveable { mutableStateOf(memo?.content.orEmpty()) }
    var mood by rememberSaveable { mutableStateOf(memo?.mood ?: MemoMood.CALM) }
    var pinned by rememberSaveable { mutableStateOf(memo?.pinned == true) }
    var tags by rememberSaveable { mutableStateOf(memo?.tags.orEmpty().joinToString(" ")) }
    val save = rememberSaveAction()
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (memo == null) "记一笔" else "编辑便签", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(content, { content = it }, Modifier.fillMaxWidth().testTag("memo_content"),
                placeholder = { Text("此刻在想什么？") }, minLines = 3, maxLines = 8)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MemoMood.entries.forEach { FilterChip(mood == it, { mood = it }, { Text(it.label) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("置顶重要", Modifier.weight(1f))
                Switch(pinned, { pinned = it })
            }
            OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("标签（可选，逗号或空格分隔）") })
            Button(onClick = {
                val now = System.currentTimeMillis()
                val record = QuickMemo(memo?.id ?: UUID.randomUUID().toString(), content.trim(), mood, pinned,
                    tags.split(Regex("[,，\\s]+")).filter(String::isNotEmpty).distinct(), memo?.createdAtMs ?: now, now)
                save { store.saveMemo(record); dismiss() }
            }, enabled = content.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("保存便签") }
        }
    }
}

@Composable
internal fun MemoList(store: JournalAndGoalStore, onSelect: (Boolean) -> Unit, settings: () -> Unit) {
    val journal by store.records.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberSaveAction()
    edit?.let { id -> MemoSheet(store, journal.quickMemos.find { it.id == id }) { edit = null } }
    remove?.let { id -> DeleteRecord("删除这条便签？", { remove = null }) {
        save { store.deleteMemo(id); remove = null }
    } }
    val records = remember(journal.quickMemos, query, filter) {
        journal.quickMemos.filter { memo ->
            (filter == "全部" || (filter == "置顶重要" && memo.pinned) || filter == memo.mood.label) &&
                (memo.content.contains(query.trim(), true) || memo.tags.any { it.contains(query.trim(), true) })
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("memo_list"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                JournalSegments("思维笔记", "便签", true, Modifier.weight(1f), onSelect)
                IconButton(settings, Modifier.testTag("archive_settings")) { Icon(Icons.Filled.Settings, "设置") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("搜索正文或标签") })
                Button(onClick = { edit = "" }) { Text("+ 记一笔") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("全部", "置顶重要") + MemoMood.entries.map { it.label }).forEach {
                    FilterChip(filter == it, { filter = it }, { Text(it) })
                }
            }
        }
        if (records.isEmpty()) item {
            Text(if (journal.quickMemos.isEmpty()) "记下此刻的心情或灵感。" else "没有匹配的便签",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(records, key = { it.id }) { memo ->
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Badge { Text(memo.mood.label) }
                        if (memo.pinned) Text("已置顶", color = MaterialTheme.colorScheme.primary)
                        Text(stamp(memo.createdAtMs), style = MaterialTheme.typography.labelMedium)
                    }
                    Text(memo.content)
                    val labels = memo.tags.joinToString("  ") { "#$it" }
                    if (labels.isNotEmpty()) Text(labels, color = MaterialTheme.colorScheme.primary)
                    FlowRow {
                        TextButton({ edit = memo.id }) { Text("编辑") }
                        TextButton({ save { store.saveMemo(memo.copy(pinned = !memo.pinned, updatedAtMs = System.currentTimeMillis())) } }) {
                            Text(if (memo.pinned) "取消置顶" else "置顶")
                        }
                        TextButton({ remove = memo.id }) { Text("删除") }
                        MarkdownActions("便签", memo.id) {
                            "## ${memo.mood.label} · ${stamp(memo.createdAtMs)}\n\n${memo.content}\n\n$labels"
                        }
                    }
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
