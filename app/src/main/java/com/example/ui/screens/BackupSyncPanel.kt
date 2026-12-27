package com.example.ui.screens

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.*
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun backupName() = "qifei-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json"

@Composable
internal fun BackupSyncPanel(manager: DataBackupSyncManager, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by manager.settings.collectAsStateWithLifecycle(initialValue = null)
    val config = state ?: return
    var server by rememberSaveable { mutableStateOf(false) }
    var slot by rememberSaveable(config.syncSlot) { mutableStateOf(config.syncSlot) }
    var address by remember(config.endpointOverride) { mutableStateOf(config.endpointOverride) }
    var token by remember(config.tokenOverride) { mutableStateOf(config.tokenOverride) }
    var restoreServer by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var mode by rememberSaveable { mutableStateOf(BackupRestoreMode.MERGE) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun perform(action: suspend () -> String) {
        busy = true
        message = ""
        scope.launch {
            try {
                message = action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                message = "文件读写失败，请检查可用空间和文件位置。"
            } catch (_: SecurityException) {
                message = "无法访问文件，请重新选择。"
            } catch (_: IllegalArgumentException) {
                message = "请检查服务器设置或备份版本、内容和账号。"
            } catch (_: IllegalStateException) {
                message = "请等待档案加载或迁移完成。"
            } catch (_: FirebaseFirestoreException) {
                message = "云端读写失败，请检查网络和账号权限。"
            } finally {
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) perform {
            withContext(Dispatchers.IO) {
                val json = manager.exportBackupJson(manager.snapshot())
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                output.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            }
            "已导出 JSON 备份"
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            val raw = withContext(Dispatchers.IO) {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                java.io.InputStreamReader(input, Charsets.UTF_8.newDecoder()).use { it.readText() }
            }
            manager.importBackupJson(raw, mode)
            "已恢复本地备份"
        }
    }

    restoreServer?.let { remote ->
        AlertDialog(onDismissRequest = { restoreServer = null },
            title = { Text(if (remote) "从服务器恢复" else "导入本地 JSON 文件") },
            text = { Text("合并会保留本机档案和提醒，补入缺少的记录。覆盖会替换当前数据，请先导出备份。云端保留已有分账本和累计成果。") },
            confirmButton = {
                BackupRestoreMode.entries.forEach { selected ->
                    TextButton(onClick = {
                        mode = selected
                        restoreServer = null
                        if (remote) perform {
                            if (manager.restoreFromServer(selected)) "恢复成功" else "恢复失败，请查看同步状态。"
                        } else import.launch(arrayOf("application/json", "text/plain"))
                    }) { Text(if (selected == BackupRestoreMode.MERGE) "合并" else "覆盖恢复") }
                }
            },
            dismissButton = { TextButton({ restoreServer = null }) { Text("取消") } })
    }

    val changed = slot != config.syncSlot || address != config.endpointOverride || token != config.tokenOverride
    val canSync = !busy && !changed
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text("数据备份与同步") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("backup_panel"),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val last = if (config.lastSyncEpochMs == 0L) "暂无" else
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(config.lastSyncEpochMs))
            Text("上次同步 $last · ${config.lastSyncStatus}")
            Text("当前槽位 ${config.syncSlot} · 上传会替换同槽位的备份。", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("定时同步", Modifier.weight(1f))
                Switch(config.autoSyncEnabled, { value -> perform {
                    manager.saveSettings(config.copy(autoSyncEnabled = value))
                    "定时同步设置已保存"
                } }, enabled = canSync)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                backupIntervals.forEach { minutes ->
                    FilterChip(config.syncIntervalMinutes == minutes, { perform {
                        manager.saveSettings(config.copy(syncIntervalMinutes = minutes))
                        "同步周期已保存"
                    } }, { Text(if (minutes == 15) "15 分钟" else "${minutes / 60} 小时") }, enabled = canSync)
                }
            }
            OutlinedTextField(slot, { slot = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("同步槽位") },
                isError = !slot.matches(backupSlotPattern), supportingText = { Text("3–48 位字母、数字、下划线或短横线") })
            TextButton({ server = !server }) { Text(if (server) "收起服务器设置" else "自定义服务器地址与 Token") }
            if (server) {
                OutlinedTextField(address, { address = it; token = "" }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("HTTPS 地址，留空使用默认值") })
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Token，留空复用同源日志凭据") }, visualTransformation = PasswordVisualTransformation())
            }
            if (changed) Button(onClick = { perform {
                manager.saveSettings(config.copy(syncSlot = slot, endpointOverride = address.trim(), tokenOverride = token.trim()))
                "服务器和槽位已保存"
            } }, enabled = !busy && slot.matches(backupSlotPattern)) { Text("保存设置") }
            Button({ perform { if (manager.syncNowToServer()) "已上传备份" else "上传失败，请查看同步状态。" } },
                Modifier.fillMaxWidth(), enabled = canSync) { Text("立即同步到服务器") }
            OutlinedButton({ restoreServer = true }, Modifier.fillMaxWidth(), enabled = canSync) { Text("从服务器恢复") }
            HorizontalDivider()
            Text("备份含私人笔记和档案，请妥善保管。抓拍和登录、服务凭据不随备份导出。",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ export.launch(backupName()) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("导出本地 JSON 文件") }
            OutlinedButton({ restoreServer = false }, Modifier.fillMaxWidth(), enabled = !busy) { Text("导入本地 JSON 文件") }
            TextButton({ perform {
                val uri = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "backup").apply { mkdirs() }
                    val named = File(dir, backupName())
                    // 同一分钟内再次分享时，先前授权的文件地址必须继续指向原备份。
                    val file = if (named.createNewFile()) named else File.createTempFile("${named.nameWithoutExtension}-", ".json", dir)
                    file.writeText(manager.exportBackupJson(manager.snapshot()))
                    FileProvider.getUriForFile(context, "${context.packageName}.markdown", file)
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(context.contentResolver, "启悱备份", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "分享 JSON 备份"))
                "已打开系统分享"
            } }, enabled = !busy) { Text("分享 JSON 备份") }
        }
    }, confirmButton = {
        if (busy) LinearProgressIndicator()
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(dismiss) { Text("关闭") }
        }
    })
}
