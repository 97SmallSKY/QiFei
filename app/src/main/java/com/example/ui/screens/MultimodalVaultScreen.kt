package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextSnippet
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.VoiceRecorderHelper
import com.example.domain.MultimodalClue
import com.example.domain.MultimodalSourceType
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
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current

    var selectedType by remember { mutableStateOf(MultimodalSourceType.TEXT_CLIPBOARD) }
    var rawInput by remember { mutableStateOf("") }
    var anchorHint by remember { mutableStateOf("") }

    val voiceRecorder = remember { VoiceRecorderHelper(context) }
    var isRecording by remember { mutableStateOf(false) }
    var recordedBytes by remember { mutableStateOf<ByteArray?>(null) }

    var showMicDeniedDialog by remember { mutableStateOf(false) }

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
        modifier = modifier.fillMaxSize(),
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
                    Text("多模态「启悱」摄入管道", style = MaterialTheme.typography.titleLarge)
                    Surface(
                        color = qiFeiColors.sealContainer.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "红线原则：严禁直接吐出全文摘要！所有外部素材仅切片转化为「提问素材」与闭关期锁定的三阶延迟线索。",
                            style = MaterialTheme.typography.bodySmall,
                            color = qiFeiColors.sealAccent,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = selectedType == MultimodalSourceType.TEXT_CLIPBOARD,
                                onClick = { selectedType = MultimodalSourceType.TEXT_CLIPBOARD },
                                leadingIcon = { Icon(Icons.Filled.TextSnippet, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("文字/剪贴板") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedType == MultimodalSourceType.AUDIO_VOICE,
                                onClick = { selectedType = MultimodalSourceType.AUDIO_VOICE },
                                leadingIcon = { Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("录音口述") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedType == MultimodalSourceType.WEB_URL,
                                onClick = { selectedType = MultimodalSourceType.WEB_URL },
                                leadingIcon = { Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("网站 URL") }
                            )
                        }
                        item {
                            FilterChip(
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
                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("multimodal_record_voice_button")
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
                        onValueChange = { rawInput = it },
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
                        minLines = if (selectedType == MultimodalSourceType.WEB_URL) 1 else 3,
                        modifier = Modifier.fillMaxWidth().testTag("multimodal_raw_input")
                    )

                    if (selectedType == MultimodalSourceType.VIDEO_TIMESTAMP || selectedType == MultimodalSourceType.WEB_URL) {
                        OutlinedTextField(
                            value = anchorHint,
                            onValueChange = { anchorHint = it },
                            label = {
                                Text(
                                    if (selectedType == MultimodalSourceType.VIDEO_TIMESTAMP)
                                        "精准时间锚点（如 04:18 - 04:55）"
                                    else "关键段落定位词（可选）"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("multimodal_anchor_input")
                        )
                    }

                    if (aiBusy) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(busyMessage.ifBlank { "正在提炼提问素材…" }, style = MaterialTheme.typography.labelMedium)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    Button(
                        onClick = {
                            onIngest(selectedType, rawInput, anchorHint, recordedBytes)
                            rawInput = ""
                            anchorHint = ""
                            recordedBytes = null
                        },
                        enabled = !aiBusy && (rawInput.isNotBlank() || recordedBytes != null),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("multimodal_ingest_button")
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
                        text = "暂无线索素材。粘贴任意文章片段、网页 URL、视频时间锚点或录制口述想法，系统会将其锁入三阶线索库，而非吐出廉价摘要。",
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
                            if (clue.anchorRef.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "锚点 ${clue.anchorRef}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = qiFeiColors.jadePositive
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
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("launch_clue_button_${clue.id}")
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
