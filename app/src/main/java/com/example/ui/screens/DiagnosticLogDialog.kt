package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEntry
import com.example.data.DiagnosticLogUploader
import com.example.ui.theme.LocalQiFeiColors
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DiagnosticLogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logger = remember { AppDiagnosticLogger.get(context) }
    val uploader = remember { DiagnosticLogUploader(context) }
    val settings by uploader.settings.collectAsStateWithLifecycle(initialValue = null)
    val entries by logger.entries.collectAsStateWithLifecycle(initialValue = emptyList())
    val date = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var confirmClear by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val exportFile = remember { File(context.cacheDir, "qifei_logs/diagnostics.jsonl") }

    fun export(copy: Boolean) {
        scope.launch {
            val text = logger.exportText()
            // 大文件通过只读链接分享，避免跨进程传递超过系统上限的长文本。
            val uri = if (text.length <= 100_000) null else try {
                withContext(Dispatchers.IO) {
                    exportFile.parentFile?.mkdirs()
                    exportFile.writeText(text)
                    FileProvider.getUriForFile(context, "${context.packageName}.markdown", exportFile)
                }
            } catch (_: IOException) {
                feedback = "导出失败，请检查可用空间。"
                return@launch
            }
            if (copy) {
                val clip = if (uri == null) ClipData.newPlainText("排错日志", text)
                    else ClipData.newUri(context.contentResolver, "排错日志", uri)
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                feedback = if (uri == null) "已复制日志" else "日志较长，已复制文件链接"
            } else {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    if (uri == null) putExtra(Intent.EXTRA_TEXT, text)
                    else {
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                context.startActivity(Intent.createChooser(send, "分享排错日志"))
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空本地日志？") },
        text = { Text("尚未上报的记录也会删除。服务器已收到的日志不受影响。") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                scope.launch {
                    try {
                        logger.clear()
                        withContext(Dispatchers.IO) { exportFile.delete() }
                        feedback = "本地日志已清空"
                    } catch (_: IOException) {
                        feedback = "清空失败，请检查存储空间。"
                    }
                }
            }) { Text("确认清空", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
    )

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.imePadding().padding(horizontal = 12.dp).widthIn(max = 600.dp).fillMaxWidth().fillMaxHeight(0.93f),
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("排错日志与远程上报", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                val config = settings ?: return@Column
                val visible = remember(entries, filter) {
                    entries.asReversed().filter {
                        when (filter) {
                            "仅错误" -> it.level == "ERROR"
                            "登录" -> it.tag == "Auth"
                            "AI" -> it.tag == "AI"
                            else -> true
                        }
                    }
                }
                var address by remember(config.endpointOverride) { mutableStateOf(config.endpointOverride) }
                var bearer by remember(config.tokenOverride) { mutableStateOf(config.tokenOverride) }
                val dirty = address.trim() != config.endpointOverride || bearer.trim() != config.tokenOverride
                LazyColumn(
                    Modifier.fillMaxWidth().testTag("diagnostics_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item("status") {
                        val last = if (config.lastSuccessMs == 0L) "暂无成功记录"
                            else "上次成功 ${date.format(Date(config.lastSuccessMs))}"
                        Text("本地 ${entries.size} 条 · $last", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val status = when {
                            config.endpoint.isBlank() -> "请先配置 HTTPS 服务器地址"
                            config.token.isBlank() -> "请先配置上报 Token"
                            else -> config.status
                        }
                        Text(status, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    item("schedule") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("定时自动上报", Modifier.weight(1f))
                            Switch(config.autoUploadEnabled, { scope.launch { uploader.setEnabled(it) } },
                                modifier = Modifier.testTag("diagnostics_auto"))
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            DiagnosticLogUploader.intervals.forEach { interval ->
                                FilterChip(selected = config.uploadIntervalMinutes == interval,
                                    onClick = { scope.launch { uploader.setInterval(interval) } },
                                    label = { Text("$interval 分钟", style = MaterialTheme.typography.labelMedium) })
                            }
                        }
                        Text("自动上报开启时，错误会合并 15 秒后发送。", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起服务器设置" else "自定义服务器与 Token")
                        }
                    }
                    if (expanded) item("server") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("仅填写可信的 HTTPS 地址。留空的字段使用构建配置，默认 Token 也会发送到自定义地址。",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(),
                                label = { Text("服务器地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                singleLine = true)
                            OutlinedTextField(bearer, { bearer = it }, Modifier.fillMaxWidth(),
                                label = { Text("Token") }, visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                            OutlinedButton(onClick = {
                                scope.launch {
                                    uploader.setServer(address, bearer)
                                    expanded = false
                                    feedback = "服务器设置已保存"
                                }
                            }, enabled = dirty) { Text("保存服务器设置") }
                        }
                    }
                    item("actions") {
                        Button(onClick = {
                            uploading = true
                            feedback = null
                            scope.launch {
                                feedback = uploader.uploadPendingNow().message
                                uploading = false
                            }
                        }, enabled = !uploading && !dirty, modifier = Modifier.fillMaxWidth()) {
                            Text(if (uploading) "正在上报…" else "立即上报日志")
                        }
                        if (dirty) Text("请先保存服务器设置", style = MaterialTheme.typography.bodySmall)
                        val padding = PaddingValues(horizontal = 6.dp)
                        FlowRow(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { export(true) }, contentPadding = padding, enabled = entries.isNotEmpty()) { Text("复制日志") }
                            TextButton(onClick = { export(false) }, contentPadding = padding, enabled = entries.isNotEmpty()) { Text("分享日志") }
                            TextButton(onClick = { confirmClear = true }, contentPadding = padding, enabled = entries.isNotEmpty() && !uploading) {
                                Text("清空本地日志", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        feedback?.takeIf { it != config.status || config.endpoint.isBlank() || config.token.isBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                    }
                    item("filters") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf("全部", "仅错误", "登录", "AI").forEach { label ->
                                FilterChip(selected = filter == label, onClick = { filter = label }, label = { Text(label, style = MaterialTheme.typography.labelMedium) })
                            }
                        }
                    }
                    if (visible.isEmpty()) item { Text("暂无匹配的日志", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(visible, key = { it.seq }) { entry -> LogRow(entry, date.format(Date(entry.ts))) }
                }
            }
        }
    }
}

@Composable
private fun LogRow(entry: DiagnosticEntry, time: String) {
    val colors = MaterialTheme.colorScheme
    val tint = when (entry.level) {
        "ERROR" -> colors.error
        "WARN" -> LocalQiFeiColors.current.emberGold
        else -> colors.primary
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = MaterialTheme.shapes.small, color = tint.copy(alpha = 0.12f)) {
                Text(entry.level, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = tint)
            }
            Text(entry.tag, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(time, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
        Text(entry.message, style = MaterialTheme.typography.bodyMedium)
        entry.error?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}
