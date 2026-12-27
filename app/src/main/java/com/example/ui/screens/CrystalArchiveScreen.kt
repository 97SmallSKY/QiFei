package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.domain.CrystalArchiveEngine
import com.example.domain.CrystallizationCard
import com.example.domain.UserProfile
import com.example.ui.components.PermissionCenterCard
import com.example.ui.theme.LocalQiFeiColors
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CrystalArchiveScreen(
    profile: UserProfile?,
    cards: List<CrystallizationCard>,
    userEmail: String?,
    isGuestMode: Boolean,
    onPromptGoogleSignIn: () -> Unit,
    onLaunchReforge: (CrystallizationCard) -> Unit,
    onStartFromTeaser: (String, String) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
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

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("archive_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Only-ever-growing Lifelong Scholar Monument
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.LocalFireDepartment, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("蓄火里程碑（只增不减）", style = MaterialTheme.typography.titleLarge)
                    }
                    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        BigStat("累计思考", "${profile?.totalThinkMinutes ?: 0} 分钟")
                        BigStat("顿悟结晶", "${profile?.totalEpiphanies ?: 0} 张")
                        BigStat("余温火种", "${profile?.emberCount ?: 0} 颗")
                    }
                    Text(
                        text = "每连续守约 5 天自动积蓄 1 颗「余温火种」，偶遇突发断签时自动消耗保全连胜。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "activity") {
            val ink = qiFeiColors.sealAccent
            val paper = MaterialTheme.colorScheme.surfaceVariant
            Text("近 14 日顿悟蓄火图", style = MaterialTheme.typography.titleMedium)
            Canvas(
                Modifier.fillMaxWidth().height(74.dp).padding(vertical = 8.dp)
                    .testTag("archive_activity").semantics {
                        contentDescription = "近 14 日顿悟张数，从 13 天前到今天：" + counts.joinToString("、")
                    }
            ) {
                val step = size.width / counts.size
                val peak = counts.max().coerceAtLeast(1)
                counts.forEachIndexed { index, count ->
                    val height = if (count == 0) 4.dp.toPx() else 6.dp.toPx() + (size.height - 6.dp.toPx()) * count / peak
                    drawRoundRect(if (count == 0) paper else ink, Offset(step * index, size.height - height),
                        Size(step * 0.78f, height), CornerRadius(3.dp.toPx()))
                }
            }
            Text("13 天前 → 今天 · 共 ${counts.sum()} 张，今天 ${counts.last()} 张", style = MaterialTheme.typography.bodySmall)
        }
        item(key = "filters") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("个人认知结晶馆（${filtered.size} 张）", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() })
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("搜索标题、卡点、顿悟或表述") },
                    modifier = Modifier.fillMaxWidth().testTag("archive_search")
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf(null) + domains) { name ->
                        FilterChip(selected = domain == name, onClick = { domain = name },
                            label = { Text(name ?: "全部领域") }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive_unripe")
                        .toggleable(onlyUnripe, role = Role.Switch) { onlyUnripe = it },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("仅看未熟之果", Modifier.weight(1f))
                    Switch(checked = onlyUnripe, onCheckedChange = null)
                }
                if (cards.isNotEmpty()) MarkdownActions("整馆", "all") {
                    CrystalArchiveEngine.exportArchiveMarkdown(cards)
                }
            }
        }

        if (cards.isEmpty()) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "还没有认知结晶卡。前往「今日闭关」完成一次独立推演与费曼复述，你的原始卡点、顿悟瞬间与明日引子将凝结于此。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            if (filtered.isEmpty()) item {
                TextButton(onClick = { query = ""; domain = null; onlyUnripe = false }) {
                    Text("没有匹配的结晶，清除筛选")
                }
            }
            items(filtered, key = { "card_${it.id}" }) { card ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = card.domain,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            if (card.reforgedCount > 0) {
                                Text("已重炼 ${card.reforgedCount} 次", style = MaterialTheme.typography.labelSmall, color = qiFeiColors.jadePositive)
                            }
                        }

                        Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (card.unripeFruit) {
                            val due = card.nextReforgeEpochMs <= now
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (due) qiFeiColors.sealAccent else qiFeiColors.sealContainer
                            ) {
                                Text("未熟之果 · " + CrystalArchiveEngine.reforgeStatusLabel(card, now),
                                    color = if (due) MaterialTheme.colorScheme.surface else qiFeiColors.sealAccent,
                                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(8.dp))
                            }
                            Button(onClick = { onLaunchReforge(card) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reforge_card_${card.id}")) {
                                Icon(Icons.Filled.Refresh, contentDescription = null)
                                Text(if (due) "立即发起变式重炼" else "提前重炼")
                            }
                        }
                        CrystalSection("原始卡点", card.originalStuckPoint)
                        CrystalSection("顿悟瞬间", card.ahaMoment)
                        CrystalSection("最终表述", card.finalArticulation)

                        MarkdownActions("单卡", card.id) { CrystalArchiveEngine.exportCardMarkdown(card) }
                        HorizontalDivider(color = qiFeiColors.borderSubtle)

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("明日问题引子（蔡格尼克效应）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(card.tomorrowTeaser, style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(
                                    onClick = { onStartFromTeaser(card.domain, card.tomorrowTeaser) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("以此引子开启新闭关")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Unified Permission & Privacy Authorization Center
        item {
            PermissionCenterCard()
        }

        // 5. Account & Cloud Sync / Sign Out
        item {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isGuestMode) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${profile?.displayName ?: "游客学子"}（游客模式）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "当前所有推演、规则分与契约记录均保存在本机；需要多设备云端同步时可随时登录 Google 账号。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onPromptGoogleSignIn,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("prompt_google_sync_button")
                            ) {
                                Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("登录 Google 开启云同步")
                            }
                            OutlinedButton(
                                onClick = onSignOut,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("exit_guest_mode_button")
                            ) {
                                Text("返回登录页")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile?.displayName ?: "书院学子", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(userEmail ?: "Google 云端同步已开启", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = onSignOut,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("sign_out_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("退出登录")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BigStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun MarkdownActions(scope: String, id: String, markdown: () -> String) {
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
