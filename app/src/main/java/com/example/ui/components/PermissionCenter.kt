package com.example.ui.components

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CameraFront
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.VoiceRecorderHelper
import com.example.notify.reminderPermissions
import com.example.ui.theme.LocalQiFeiColors
import com.example.update.canRequestPackageInstalls
import com.example.update.openInstallPermissionSettings

fun hasRuntimePermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

internal class VoiceCapture(val recording: Boolean, val bytes: ByteArray?, val toggle: () -> Unit)

/** 导入素材和复述共用录音流程。音频只留在当前输入页，不写入屏幕恢复数据。 */
@Composable
internal fun rememberVoiceCapture(): VoiceCapture {
    val context = LocalContext.current
    val recorder = remember(context) { VoiceRecorderHelper(context) }
    var recording by remember { mutableStateOf(false) }
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    var denied by rememberSaveable { mutableStateOf(false) }

    LifecycleStartEffect(recorder) {
        onStopOrDispose {
            recorder.stopAndDiscard()
            recording = false
        }
    }

    fun start() {
        bytes = null
        recording = recorder.startRecording()
        if (!recording) Toast.makeText(context, "录音未启动，请检查麦克风或改用文字。", Toast.LENGTH_SHORT).show()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else denied = true
    }
    if (denied) {
        PermissionRationaleAndSettingsDialog(
            title = "录音需要麦克风权限",
            purposeExplanation = "点击录音后才使用麦克风。提交时，语音会发送至云端 AI。也可以直接输入文字。",
            settingsHint = "若系统不再弹窗，请前往「应用权限」开启麦克风。",
            showRetryRequest = true,
            onRetryRequest = { permission.launch(Manifest.permission.RECORD_AUDIO) },
            onOpenSettings = { openAppPermissionSettings(context) },
            onDismiss = { denied = false }
        )
    }
    return VoiceCapture(recording, bytes) {
        when {
            recording -> {
                bytes = recorder.stopAndReadBytes()
                recording = false
                if (bytes == null) Toast.makeText(context, "未录到有效语音，请重新录制。", Toast.LENGTH_SHORT).show()
            }
            hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO) -> start()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

fun openAppPermissionSettings(context: Context) {
    val detailIntent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(detailIntent) }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

fun openUsageAccessSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val packageIntent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(packageIntent) }.isSuccess
        if (launched) return
    }
    val generalIntent = EarlySleepBacktrackVerifier.buildUsageAccessSettingsIntent()
    runCatching { context.startActivity(generalIntent) }.onFailure {
        openAppPermissionSettings(context)
    }
}

/**
 * Tracks a permission boolean and automatically re-evaluates it whenever the Activity resumes
 * (e.g., after the user toggles permissions in OPPO ColorOS / Android System Settings).
 */
@Composable
fun rememberLifecyclePermissionState(check: () -> Boolean): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(check()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = check()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return granted
}

@Composable
fun PermissionRationaleAndSettingsDialog(
    title: String,
    purposeExplanation: String,
    settingsHint: String,
    showRetryRequest: Boolean,
    onRetryRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = purposeExplanation,
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = settingsHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onOpenSettings()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("permission_open_settings_button")
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("前往系统设置开启")
            }
        },
        dismissButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (showRetryRequest) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onRetryRequest()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("重新弹窗授权")
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("暂不开启")
                }
            }
        }
    )
}

@Composable
fun UsageAccessGuideDialog(
    onOpenUsageSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.Bedtime,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text("授权「使用情况访问权限」") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "点击「核验昨晚」后，启悱会读取睡眠时段的应用使用时长。启悱不在后台监控，也不读取屏幕内容。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "1. 打开系统设置，选择「启悱」。\n2. 开启「允许访问使用记录」。\n3. 返回启悱，授权状态会自动刷新。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onOpenUsageSettings()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("usage_guide_open_settings_button")
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("前往系统开启")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("稍后再说")
            }
        }
    )
}

@Composable
fun PermissionCenterCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current

    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasUsage = remember(refreshTick) { EarlySleepBacktrackVerifier.hasUsageStatsPermission(context) }
    val hasMic = remember(refreshTick) { hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO) }
    val hasCamera = remember(refreshTick) { hasRuntimePermission(context, Manifest.permission.CAMERA) }
    val canInstall = remember(refreshTick) { canRequestPackageInstalls(context) }

    var showUsageGuide by remember { mutableStateOf(false) }
    var deniedPermissionDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        if (!granted) {
            deniedPermissionDialog = "需要麦克风权限" to "要录制语音素材或复述，请在系统「应用权限」中开启麦克风。"
        }
    }

    val camLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        if (!granted) {
            deniedPermissionDialog = "需要前置相机权限" to "要使用本机相机背景，请在系统「应用权限」中开启相机。背景照片不会上传，自律分达标后自动删除。"
        }
    }

    if (showUsageGuide) {
        UsageAccessGuideDialog(
            onOpenUsageSettings = { openUsageAccessSettings(context) },
            onDismiss = { showUsageGuide = false }
        )
    }

    deniedPermissionDialog?.let { (title, hint) ->
        PermissionRationaleAndSettingsDialog(
            title = title,
            purposeExplanation = "暂不开启也能用文字练习和打卡。",
            settingsHint = hint,
            showRetryRequest = false,
            onRetryRequest = {},
            onOpenSettings = { openAppPermissionSettings(context) },
            onDismiss = { deniedPermissionDialog = null }
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .testTag("permission_center_card")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text("权限与隐私中心", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = "按需开启，随时可在系统设置中撤回。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            ReminderPermissionRows()

            PermissionStatusRow(
                icon = Icons.Filled.SystemUpdate,
                title = "安装应用更新（允许安装未知应用）",
                description = "更新启悱时，系统会请你确认安装。",
                granted = canInstall,
                buttonLabel = "去授权",
                testTag = "perm_row_install_button",
                onAction = { openInstallPermissionSettings(context) }
            )

            PermissionStatusRow(
                icon = Icons.Filled.Bedtime,
                title = "使用情况访问",
                description = "核验睡眠时段的手机使用时长。",
                granted = hasUsage,
                buttonLabel = "去授权",
                testTag = "perm_row_usage_button",
                onAction = { showUsageGuide = true }
            )

            PermissionStatusRow(
                icon = Icons.Filled.Mic,
                title = "麦克风",
                description = "录制素材或复述，提交后发给云端 AI。",
                granted = hasMic,
                buttonLabel = "去授权",
                testTag = "perm_row_mic_button",
                onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )

            PermissionStatusRow(
                icon = Icons.Filled.CameraFront,
                title = "前置相机",
                description = "背景照片只存本机，自律分达标后删除。",
                granted = hasCamera,
                buttonLabel = "去授权",
                testTag = "perm_row_camera_button",
                onAction = { camLauncher.launch(Manifest.permission.CAMERA) }
            )

            PermissionStatusRow(
                icon = Icons.Filled.PhotoLibrary,
                title = "相册选图",
                description = "仅访问你选择的图片，选图后会发送至云端 AI。",
                granted = true,
                grantedLabel = "免授权",
                buttonLabel = "",
                testTag = "perm_row_photo_badge",
                onAction = {}
            )

            OutlinedButton(
                onClick = { openAppPermissionSettings(context) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("open_system_app_settings_button")
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("打开系统权限设置")
            }
        }
    }
}

@Composable
internal fun ReminderPermissionRows() {
    val context = LocalContext.current
    var permissions by remember { mutableStateOf(reminderPermissions(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissions = reminderPermissions(context)
    }
    var requested by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissions = reminderPermissions(context)
    }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    fun openSettings(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            openAppPermissionSettings(context)
        } catch (_: SecurityException) {
            openAppPermissionSettings(context)
        }
    }

    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            ReminderPermissionRow("通知权限", permissions.notifications, "perm_row_notifications") {
                when {
                    Build.VERSION.SDK_INT >= 33 && !permissions.notifications && !requested -> {
                        requested = true
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    Build.VERSION.SDK_INT >= 26 -> openSettings(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                    else -> openAppPermissionSettings(context)
                }
            }
            ReminderPermissionRow("精准闹钟", permissions.exact, "perm_row_exact", Build.VERSION.SDK_INT >= 31) {
                openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))
            }
            ReminderPermissionRow("锁屏全屏强提醒", permissions.fullScreen, "perm_row_full_screen", Build.VERSION.SDK_INT >= 34) {
                openSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri))
            }
        }
    }
}

@Composable
private fun ReminderPermissionRow(title: String, granted: Boolean, tag: String, configurable: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(tag)
            .clickable(enabled = configurable, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Text(
            when {
                !configurable -> "无需授权"
                granted -> "已开启"
                else -> "未开启 · 去授权"
            },
            color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.labelLarge
        )
        if (configurable) {
            Icon(Icons.Filled.ChevronRight, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    grantedLabel: String = "已授权",
    buttonLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    val qiFeiColors = LocalQiFeiColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) qiFeiColors.jadePositive else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (granted) {
                Surface(
                    color = qiFeiColors.jadeContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = qiFeiColors.jadePositive,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = grantedLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = qiFeiColors.jadePositive,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTag)
                        .semantics { contentDescription = "授权$title" }
                ) {
                    Text(buttonLabel)
                }
            }
        }
    }
}
