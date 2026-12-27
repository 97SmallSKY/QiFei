package com.example.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.data.VoiceRecorderHelper
import com.example.domain.MultimodalClue
import com.example.domain.MultimodalSourceType
import com.example.domain.SharedContentParser
import com.example.ui.components.PermissionRationaleAndSettingsDialog
import com.example.ui.components.openAppPermissionSettings
import com.example.ui.theme.LocalQiFeiColors

@Composable
fun MultimodalVaultScreen(
    clues: List<MultimodalClue>,
    aiBusy: Boolean,
    busyMessage: String,
    onIngest: (MultimodalSourceType, String, String, ByteArray?) -> Unit,
    onLaunchChallengeFromClue: (MultimodalClue) -> Unit,
    onDeleteClue: (String) -> Unit,
    modifier: Modifier = Modifier,
    sharedText: String? = null,
    onShareConsumed: () -> Unit = {},
    onIngestImage: (Uri, String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current

    var selectedType by rememberSaveable { mutableStateOf(MultimodalSourceType.TEXT_CLIPBOARD) }
    var rawInput by rememberSaveable { mutableStateOf("") }
    var anchorHint by rememberSaveable { mutableStateOf("") }

    val voiceRecorder = remember { VoiceRecorderHelper(context) }
    var isRecording by remember { mutableStateOf(false) }
    var recordedBytes by remember { mutableStateOf<ByteArray?>(null) }

    var showMicDeniedDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    fun fillText(text: CharSequence?) {
        val parsed = SharedContentParser.parse(text)
        if (parsed == null) {
            Toast.makeText(context, "没有可填入的文字", Toast.LENGTH_SHORT).show()
            return
        }
        selectedType = parsed.first
        rawInput = parsed.second.take(16000)
        anchorHint = ""
        recordedBytes = null
    }
    LaunchedEffect(sharedText) {
        if (sharedText != null) {
            fillText(sharedText)
            onShareConsumed()
            listState.scrollToItem(0)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onIngestImage(uri, anchorHint)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (isRecording) {
            voiceRecorder.stopAndDiscard()
            isRecording = false
        }
    }
    LaunchedEffect(selectedType) {
        if (selectedType != MultimodalSourceType.AUDIO_VOICE) {
            voiceRecorder.stopAndDiscard()
            isRecording = false
            recordedBytes = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { voiceRecorder.stopAndDiscard() }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (voiceRecorder.startRecording()) isRecording = true
        } else {
            showMicDeniedDialog = true
        }
    }

    if (showMicDeniedDialog) {
        PermissionRationaleAndSettingsDialog(
            title = "需要麦克风权限以录制口述素材",
            purposeExplanation = "麦克风仅用于录制你的模糊灵感与口述片段，帮助 AI 标注犹豫与逻辑卡点；如果不开启，依然可以使用文字、网页 URL 和视频时间锚点摄入。",
            settingsHint = "如果系统未弹出授权提示，请前往系统「应用权限」手动开启「麦克风」，返回即可立即录音。",
            showRetryRequest = true,
            onRetryRequest = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onOpenSettings = { openAppPermissionSettings(context) },
            onDismiss = { showMicDeniedDialog = false }
        )
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().testTag("vault_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("把素材变成问题", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Surface(
                        color = qiFeiColors.sealContainer.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "文字只预填，提交或选图后才会发送至云端 AI。只生成问题和分层线索，不保存相册原图。",
                            style = MaterialTheme.typography.bodySmall,
                            color = qiFeiColors.sealAccent,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                            fillText(clip?.getItemAt(0)?.text)
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("vault_clipboard")
                    ) { Text("读取剪贴板") }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                modifier = Modifier.heightIn(min = 48.dp),
                                selected = selectedType == MultimodalSourceType.TEXT_CLIPBOARD,
                                onClick = { selectedType = MultimodalSourceType.TEXT_CLIPBOARD },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.TextSnippet, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("文字/剪贴板") }
                            )
                        }
                        item {
                            FilterChip(
                                modifier = Modifier.heightIn(min = 48.dp),
                                selected = selectedType == MultimodalSourceType.AUDIO_VOICE,
                                onClick = { selectedType = MultimodalSourceType.AUDIO_VOICE },
                                leadingIcon = { Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("录音口述") }
                            )
                        }
                        item {
                            FilterChip(
                                modifier = Modifier.heightIn(min = 48.dp),
                                selected = selectedType == MultimodalSourceType.WEB_URL,
                                onClick = { selectedType = MultimodalSourceType.WEB_URL },
                                leadingIcon = { Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("网站 URL") }
                            )
                        }
                        item {
                            FilterChip(
                                modifier = Modifier.heightIn(min = 48.dp),
                                selected = selectedType == MultimodalSourceType.VIDEO_TIMESTAMP,
                                onClick = { selectedType = MultimodalSourceType.VIDEO_TIMESTAMP },
                                leadingIcon = { Icon(Icons.Filled.VideoLibrary, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("视频时间锚点") }
                            )
                        }
                    }

                    if (selectedType == MultimodalSourceType.AUDIO_VOICE) {
                        OutlinedButton(
                            onClick = {
                                if (isRecording) {
                                    recordedBytes = voiceRecorder.stopAndReadBytes()
                                    isRecording = false
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        if (voiceRecorder.startRecording()) isRecording = true
                                    } else {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("multimodal_record_voice_button")
                        ) {
                            Icon(if (isRecording) Icons.Filled.Stop else Icons.Filled.Mic, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when {
                                    isRecording -> "正在录音（点击停止并标记犹豫点）…"
                                    recordedBytes != null -> "已录制口述音频（点击重录）"
                                    else -> "点击开始口述模糊想法或卡点"
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = rawInput,
                        onValueChange = { rawInput = it.take(16000) },
                        label = {
                            Text(
                                when (selectedType) {
                                    MultimodalSourceType.TEXT_CLIPBOARD -> "粘贴文章段落、笔记或概念论点"
                                    MultimodalSourceType.AUDIO_VOICE -> "补充文字备注（可选，录音将自动转写抓犹豫点）"
                                    MultimodalSourceType.WEB_URL -> "输入文章网页 URL（后台清洗正文提取论据）"
                                    MultimodalSourceType.VIDEO_TIMESTAMP -> "粘贴 B站/YouTube 字幕片段或视频链接说明"
                                }
                            )
                        },
                        maxLines = 6,
                        minLines = if (selectedType == MultimodalSourceType.WEB_URL) 1 else 3,
                        modifier = Modifier.fillMaxWidth().testTag("multimodal_raw_input")
                    )

                    if (selectedType == MultimodalSourceType.TEXT_CLIPBOARD && rawInput.length > 3500) {
                        Text("本次仅取前 3500 字提问，建议分段提交。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (selectedType != MultimodalSourceType.AUDIO_VOICE) {
                        OutlinedTextField(
                            value = anchorHint,
                            onValueChange = { anchorHint = it.take(300) },
                            label = {
                                Text(
                                    if (selectedType == MultimodalSourceType.VIDEO_TIMESTAMP)
                                        "精准时间锚点（如 04:18 - 04:55）"
                                    else "段落或图片定位词（可选）"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("multimodal_anchor_input")
                        )
                    }

                    OutlinedButton(
                        enabled = !aiBusy && !isRecording,
                        onClick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("vault_pick_image")
                    ) { Text("从相册选图转提问素材") }

                    if (aiBusy) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(busyMessage.ifBlank { "正在提炼提问素材…" }, style = MaterialTheme.typography.labelMedium)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    Button(
                        onClick = {
                            onIngest(selectedType, rawInput, anchorHint,
                                recordedBytes.takeIf { selectedType == MultimodalSourceType.AUDIO_VOICE })
                        },
                        enabled = !aiBusy && !isRecording && (rawInput.isNotBlank() ||
                            selectedType == MultimodalSourceType.AUDIO_VOICE && recordedBytes != null),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("multimodal_ingest_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("转化为提问素材与锁定线索")
                    }
                }
            }
        }

        item {
            Text("私有线索库（${clues.size} 份 · 闭关期按阶释放）", style = MaterialTheme.typography.titleMedium)
        }

        if (clues.isEmpty()) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "还没有素材。可以从浏览器分享一段文字到启悱，或从相册选一张习题图。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(clues, key = { it.id }) { clue ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, qiFeiColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = sourceLabel(clue.resolvedSourceType()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { onDeleteClue(clue.id) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "删除线索",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Text(clue.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "核心提问：${clue.questionPrompt}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (clue.hesitationNotes.isNotBlank()) {
                            Text(
                                text = "口述犹豫/模糊标记：${clue.hesitationNotes}",
                                style = MaterialTheme.typography.bodySmall,
                                color = qiFeiColors.sealAccent
                            )
                        }
                        Text(
                            text = "L1 / L2 / L3 延迟线索已锁封，仅在闭关推演通过诚意度检验后逐阶投喂。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Button(
                            onClick = { onLaunchChallengeFromClue(clue) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("launch_clue_button_${clue.id}")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("以此线索立题闭关")
                        }
                    }
                }
            }
        }
    }
}

private fun sourceLabel(type: MultimodalSourceType): String = when (type) {
    MultimodalSourceType.TEXT_CLIPBOARD -> "文字切片"
    MultimodalSourceType.AUDIO_VOICE -> "语音口述"
    MultimodalSourceType.WEB_URL -> "网页清洗"
    MultimodalSourceType.VIDEO_TIMESTAMP -> "视频锚点"
}
