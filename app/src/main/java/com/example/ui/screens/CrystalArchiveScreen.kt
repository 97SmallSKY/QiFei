package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Troubleshoot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.data.DataBackupSyncManager
import com.example.domain.CrystalArchiveEngine
import com.example.domain.CrystallizationCard
import com.example.domain.UserProfile
import com.example.notify.ReminderSettingsPanel
import com.example.ui.components.PermissionCenterCard
import com.example.ui.theme.LocalQiFeiColors
import com.example.update.AppUpdatePanel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CrystalArchiveScreen(
    profile: UserProfile?,
    cards: List<CrystallizationCard>,
    userEmail: String?,
    isGuestMode: Boolean,
    onPromptGoogleSignIn: () -> Unit,
    onLaunchReforge: (CrystallizationCard) -> Unit,
    onStartFromTeaser: (String, String) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    loadMessage: String? = null,
    backup: DataBackupSyncManager? = null,
    onAiSettings: (() -> Unit)? = null
) {
    val qiFeiColors = LocalQiFeiColors.current
    var query by rememberSaveable { mutableStateOf("") }
    var domain by rememberSaveable { mutableStateOf<String?>(null) }
    var onlyUnripe by rememberSaveable { mutableStateOf(false) }
    val domains = remember(cards) { cards.map { it.domain }.distinct() }
    val filtered = remember(cards, query, domain, onlyUnripe) {
        CrystalArchiveEngine.filterCards(cards, query, domain, onlyUnripe)
    }
    val now by produceState(System.currentTimeMillis(), cards) {
        value = System.currentTimeMillis()
        while (true) {
            delay(60_000)
            value = System.currentTimeMillis()
        }
    }
    val localDay = remember(now) {
        java.util.Calendar.getInstance().apply { timeInMillis = now }.get(java.util.Calendar.DAY_OF_YEAR)
    }
    val counts = remember(cards, localDay) { CrystalArchiveEngine.buildRecentActivityCounts(cards, now) }

    var settings by rememberSaveable { mutableStateOf(false) }
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var reminders by rememberSaveable { mutableStateOf(false) }
    var updates by rememberSaveable { mutableStateOf(false) }
    var export by rememberSaveable { mutableStateOf(false) }
    var memos by rememberSaveable { mutableStateOf(false) }
    var showBackup by rememberSaveable { mutableStateOf(false) }
    if (showBackup && backup != null) {
        BackupSyncPanel(backup) { showBackup = false }
    } else if (reminders) {
        ReminderSettingsPanel(onDismiss = { reminders = false })
    } else if (diagnostics) {
        DiagnosticLogDialog(onDismiss = { diagnostics = false })
    } else if (updates) {
        AppUpdatePanel(onDismiss = { updates = false })
    } else if (settings) AlertDialog(
        onDismissRequest = { settings = false },
        title = { Text("设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("账号与云同步", style = MaterialTheme.typography.titleMedium)
                    if (isGuestMode) {
                        Text("游客档案保存在本机，可单独设置服务器备份。")
                        Button(onClick = { settings = false; onPromptGoogleSignIn() },
                            modifier = Modifier.testTag("prompt_google_sync_button")) { Text("登录 Google 开启云同步") }
                        TextButton(onClick = onSignOut, modifier = Modifier.testTag("exit_guest_mode_button")) { Text("返回登录页") }
                    } else {
                        Text(userEmail ?: "已登录 Google 账号")
                        OutlinedButton(onClick = onSignOut, modifier = Modifier.testTag("sign_out_button")) { Text("退出登录") }
                    }
                }
                if (onAiSettings != null) SettingsEntry("AI 引擎设置", Icons.Filled.Psychology, "archive_ai_settings") {
                    settings = false
                    onAiSettings()
                }
                if (backup != null) SettingsEntry("数据备份与同步", Icons.Filled.IosShare, "archive_backup") { showBackup = true }
                SettingsEntry("提醒与强制通知", Icons.Filled.Notifications, "archive_reminders") { reminders = true }
                SettingsEntry("排错日志与远程上报", Icons.Filled.Troubleshoot, "archive_diagnostics") { diagnostics = true }
                SettingsEntry("检查应用更新", Icons.Filled.SystemUpdate, "archive_updates") { updates = true }
                PermissionCenterCard()
            }
        },
        confirmButton = { TextButton(onClick = { settings = false }) { Text("完成") } }
    )
    if (export) AlertDialog(
        onDismissRequest = { export = false }, title = { Text("导出 Markdown") },
        text = { MarkdownActions("全部笔记", "all") { CrystalArchiveEngine.exportArchiveMarkdown(cards) } },
        confirmButton = { TextButton(onClick = { export = false }) { Text("关闭") } }
    )
    if (memos && backup != null) {
        MemoList(backup.journal, { memos = it }) { settings = true }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("archive_list"),
        contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (backup != null) JournalSegments("思维笔记", "便签", false, Modifier.weight(1f)) { memos = it }
                else Text("思维笔记", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                if (cards.isNotEmpty()) IconButton(onClick = { export = true }, modifier = Modifier.testTag("archive_export")) {
                    Icon(Icons.Filled.IosShare, "导出 Markdown")
                }
                IconButton(onClick = { settings = true }, modifier = Modifier.testTag("archive_settings")) {
                    Icon(Icons.Filled.Settings, "设置")
                }
            }
            if (cards.isNotEmpty()) OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("搜索标题、卡点或复述") }, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("archive_search"))
        }
        if (loadMessage != null) {
            item { Text(loadMessage, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }
        item(key = "activity") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("思考 ${profile?.totalThinkMinutes ?: 0} 分钟", style = MaterialTheme.typography.labelLarge)
                Text("笔记 ${cards.size} 篇", style = MaterialTheme.typography.labelLarge)
                Text("连胜保护 ${profile?.emberCount ?: 0} 次", style = MaterialTheme.typography.labelLarge)
            }
            val ink = MaterialTheme.colorScheme.primary
            val paper = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.fillMaxWidth().height(28.dp).testTag("archive_activity").semantics {
                contentDescription = "近 14 日笔记数量，从 13 天前到今天：" + counts.joinToString("、")
            }) {
                val step = size.width / counts.size
                val peak = counts.max().coerceAtLeast(1)
                counts.forEachIndexed { index, count ->
                    drawCircle(if (count == 0) paper else ink.copy(alpha = 0.35f + 0.65f * count / peak),
                        minOf(5.dp.toPx(), step * 0.4f), Offset(step * (index + 0.5f), size.height / 2))
                }
            }
        }
        if (cards.isNotEmpty()) item(key = "filters") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(selected = domain == null && !onlyUnripe, onClick = { domain = null; onlyUnripe = false },
                        label = { Text("全部") })
                }
                item {
                    FilterChip(selected = onlyUnripe, onClick = { onlyUnripe = !onlyUnripe },
                        label = { Text("待重练") }, modifier = Modifier.testTag("archive_unripe"))
                }
                items(domains) { name ->
                    FilterChip(selected = domain == name, onClick = { domain = if (domain == name) null else name },
                        label = { Text(if (name == "多模态精研") "学习素材" else name) })
                }
            }
        }
        if (cards.isEmpty()) item {
            Text("完成思考并通过复述后，第一篇笔记会自动保存在这里。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (filtered.isEmpty()) item {
            TextButton(onClick = { query = ""; domain = null; onlyUnripe = false }) { Text("没有匹配的笔记，清除筛选") }
        }
        items(filtered, key = { "card_${it.id}" }) { card ->
            var open by rememberSaveable { mutableStateOf(false) }
            Surface(onClick = { open = !open }, shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().testTag("note_${card.id}")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (card.domain == "多模态精研") "学习素材" else card.domain, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        if (card.unripeFruit) Text("待重练", style = MaterialTheme.typography.labelLarge, color = qiFeiColors.sealAccent)
                    }
                    Text(card.title.practiceTitle, style = MaterialTheme.typography.titleLarge)
                    Text(card.ahaMoment, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    if (card.unripeFruit) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(CrystalArchiveEngine.reforgeStatusLabel(card, now).replace("重炼", "重练"),
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { onLaunchReforge(card) }, modifier = Modifier.testTag("reforge_card_${card.id}")) {
                                Text("重新练习")
                            }
                        }
                    }
                    if (open) {
                        HorizontalDivider(thickness = 0.5.dp)
                        CrystalSection("最初卡点", card.originalStuckPoint)
                        CrystalSection("完整复述", card.finalArticulation)
                        CrystalSection("明日延伸问题", card.tomorrowTeaser)
                        TextButton(onClick = { onStartFromTeaser(card.domain, card.tomorrowTeaser) }) { Text("开始思考") }
                        MarkdownActions("此笔记", card.id) { CrystalArchiveEngine.exportCardMarkdown(card) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsEntry(title: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CrystalSection(label: String, content: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(content, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun MarkdownActions(scope: String, id: String, markdown: () -> String) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    fun export(copy: Boolean) {
        coroutineScope.launch {
            val text = withContext(Dispatchers.Default) { markdown() }
            // 大型文集超过 Android 跨进程文本传输容量时，按只读文件交给接收应用。
            val uri = if (text.length <= 100_000) null else try {
                withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "markdown").apply { mkdirs() }
                    val file = File.createTempFile("QiFei-", ".md", dir).apply { writeText(text) }
                    FileProvider.getUriForFile(context, "${context.packageName}.markdown", file)
                }
            } catch (_: IOException) {
                Toast.makeText(context, "导出失败，请检查可用空间。", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (copy) {
                val clip = if (uri == null) ClipData.newPlainText("启悱 · $scope", text)
                    else ClipData.newUri(context.contentResolver, "启悱 · $scope", uri)
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                val message = if (uri == null) "${scope}已复制" else "文集较长，已复制 Markdown 文件"
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } else {
                val send = Intent(Intent.ACTION_SEND).apply {
                    if (uri == null) {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    } else {
                        type = "text/markdown"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(context.contentResolver, "启悱 · $scope", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                context.startActivity(Intent.createChooser(send, "分享${scope} Markdown"))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { export(true) }, modifier = Modifier.testTag("copy_markdown_$id")) {
            Text("复制${scope} Markdown")
        }
        TextButton(onClick = { export(false) }, modifier = Modifier.testTag("share_markdown_$id")) {
            Text("分享$scope")
        }
    }
}
