package com.example.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun readAppInstallTimeMs(context: Context): Long {
    val info = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        return 0L
    } catch (_: SecurityException) {
        return 0L
    }
    return info.lastUpdateTime.takeIf { it > 0L } ?: info.firstInstallTime.takeIf { it > 0L } ?: 0L
}

internal fun formatUpdateTimestamp(epochMs: Long, emptyLabel: String = "未知"): String =
    if (epochMs <= 0L) emptyLabel else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(epochMs))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppUpdatePanel(manager: AppUpdateManager = viewModel(), onDismiss: () -> Unit) {
    val saved by manager.settings.collectAsStateWithLifecycle(initialValue = null)
    val settings = saved ?: return
    val state by manager.uiState.collectAsStateWithLifecycle()
    val busy = state.phase == UpdatePhase.CHECKING || state.phase == UpdatePhase.DOWNLOADING
    val context = LocalContext.current
    val installTimeMs = remember(context) { readAppInstallTimeMs(context) }
    val hasReleaseTime = settings.lastRemotePublishedAtEpochMs > 0L &&
        compareSemanticVersions(settings.lastRemoteVersionName, BuildConfig.VERSION_NAME) == 0
    var expanded by rememberSaveable { mutableStateOf(false) }
    var address by remember(settings.customFeedUrl) { mutableStateOf(settings.customFeedUrl) }
    var token by remember(settings.customToken) { mutableStateOf(settings.customToken) }
    val dirty = address.trim() != settings.customFeedUrl || token.trim() != settings.customToken
    val canCheck = !dirty || settings.sourceMode == UpdateSourceMode.GITHUB
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("检查应用更新", Modifier.weight(1f), style = type.headlineMedium)
                TextButton(onClick = onDismiss) { Text("完成") }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(color = colors.surfaceVariant, shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("当前版本", style = type.labelLarge, color = colors.onSurfaceVariant)
                        Text("v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", style = type.titleLarge)
                        Text("本机安装 · ${formatUpdateTimestamp(installTimeMs)}",
                            style = type.bodySmall, color = colors.onSurfaceVariant)
                        if (hasReleaseTime) {
                            Text("版本发布 · ${formatUpdateTimestamp(settings.lastRemotePublishedAtEpochMs)}",
                                style = type.bodySmall, color = colors.onSurfaceVariant)
                        } else if (BuildConfig.APP_BUILD_TIME_MS > 0L) {
                            Text("应用打包 · ${formatUpdateTimestamp(BuildConfig.APP_BUILD_TIME_MS)}",
                                style = type.bodySmall, color = colors.onSurfaceVariant)
                        }
                        Text("上次检查 · ${formatUpdateTimestamp(settings.lastCheckEpochMs, emptyLabel = "尚未检查")}",
                            style = type.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                state.release?.let { ReleaseDetails(it) }
                Text("更新源", style = type.titleMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    UpdateSourceMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = settings.sourceMode == mode,
                            enabled = !busy,
                            onClick = { manager.setSourceMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, UpdateSourceMode.entries.size),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            icon = {}
                        ) {
                            Text(when (mode) {
                                UpdateSourceMode.AUTO -> "自动优先自建"
                                UpdateSourceMode.SELF_HOSTED -> "自建服务器"
                                UpdateSourceMode.GITHUB -> "GitHub"
                            }, style = type.bodySmall)
                        }
                    }
                }
                if (settings.sourceMode == UpdateSourceMode.AUTO) {
                    Text(
                        if (settings.effectiveFeedUrl.isBlank()) "未配置自建服务器，自动从 GitHub 检查更新。"
                        else "自建服务器不可用时，自动从 GitHub 检查更新。",
                        style = type.bodySmall, color = colors.onSurfaceVariant
                    )
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        value = settings.autoCheckOnStartup, role = Role.Switch, onValueChange = manager::setAutoCheck
                    ).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启动时自动检查更新", Modifier.weight(1f), style = type.titleMedium)
                    Switch(checked = settings.autoCheckOnStartup, onCheckedChange = null)
                }
                if (settings.sourceMode != UpdateSourceMode.GITHUB) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "收起自定义更新地址" else "自定义更新地址")
                    }
                    if (expanded) {
                        OutlinedTextField(
                            value = address, onValueChange = { address = it }, enabled = !busy, singleLine = true,
                            label = { Text("更新地址（可选）") }, placeholder = { Text("https://…/latest.json") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = token, onValueChange = { token = it }, enabled = !busy, singleLine = true,
                            label = { Text("访问令牌（可选）") }, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("直连版已内置更新地址，可留空。请只填可信的 HTTPS 地址。更换地址时请核对令牌，留空会复用日志上报令牌。",
                            style = type.bodySmall, color = colors.onSurfaceVariant)
                        OutlinedButton(onClick = { manager.setServer(address, token) }, enabled = dirty && !busy) {
                            Text("保存更新设置")
                        }
                    }
                    if (dirty) Text("请先保存自定义更新地址和令牌", style = type.bodySmall)
                }
            }
            UpdateAction(state, manager, enabled = canCheck)
            if (!busy && state.release != null) {
                TextButton(
                    onClick = manager::checkNow, enabled = canCheck,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) { Text("立即检查更新") }
            }
        }
    }
}

@Composable
internal fun AppUpdateDialog(state: UpdateUiState, manager: AppUpdateManager = viewModel()) {
    val release = state.release ?: return
    val downloading = state.phase == UpdatePhase.DOWNLOADING
    AlertDialog(
        onDismissRequest = { if (!downloading) manager.dismissDialog() },
        title = { Text("发现新版本") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) { ReleaseDetails(release) }
        },
        confirmButton = {
            Column {
                UpdateAction(state, manager, dialog = true)
                if (!downloading) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = manager::skipVersion) { Text("跳过此版本") }
                        TextButton(onClick = manager::dismissDialog) { Text("稍后再说") }
                    }
                }
            }
        }
    )
}

@Composable
private fun ReleaseDetails(release: RemoteReleaseInfo) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("v${release.versionName}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                Text(release.sourceLabel, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        if (release.publishedAtEpochMs != null && release.publishedAtEpochMs > 0L) {
            Text("发布时间 · ${formatUpdateTimestamp(release.publishedAtEpochMs)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(release.notes.ifBlank { "暂无更新说明" }, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun UpdateAction(state: UpdateUiState, manager: AppUpdateManager, enabled: Boolean = true, dialog: Boolean = false) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val release = state.release
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.phase == UpdatePhase.DOWNLOADING) {
            val progress = state.progress
            val downloaded = state.downloadedBytes / 1048576.0
            if (progress == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("已下载 %.1f MB".format(Locale.CHINA, downloaded), style = type.bodySmall)
            } else {
                val animated by animateFloatAsState(progress, label = "下载进度")
                LinearProgressIndicator(progress = { animated }, modifier = Modifier.fillMaxWidth())
                Text("已下载 %.1f / %.1f MB · %d%%".format(Locale.CHINA, downloaded, state.totalBytes / 1048576.0,
                    state.percent), style = type.bodySmall)
            }
        } else if (!dialog || state.phase != UpdatePhase.AVAILABLE) {
            Text(state.message, style = type.bodyMedium,
                color = if (state.phase == UpdatePhase.FAILED) colors.error else colors.onSurfaceVariant)
        }
        val (label, action) = when (state.phase) {
            UpdatePhase.DOWNLOADING -> "取消下载" to manager::cancelDownload
            UpdatePhase.NEEDS_PERMISSION -> "去授权" to { openInstallPermissionSettings(context) }
            UpdatePhase.READY -> "立即安装" to manager::install
            UpdatePhase.CHECKING -> "正在检查…" to manager::checkNow
            else -> when {
                release == null -> "立即检查更新" to manager::checkNow
                dialog -> "立即下载并安装" to manager::downloadAndInstall
                else -> "下载并安装 v${release.versionName}" to manager::downloadAndInstall
            }
        }
        Button(
            onClick = action, enabled = enabled && state.phase != UpdatePhase.CHECKING,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        ) { Text(label) }
    }
}
