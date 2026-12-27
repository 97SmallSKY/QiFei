package com.example.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.SocraticAiService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AiSettingsPanel(store: AiProviderStore, service: SocraticAiService, onDismiss: () -> Unit) {
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val active by store.active.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var draft by remember { mutableStateOf<AiProfileConfig?>(null) }
    var deleting by remember { mutableStateOf<AiProfileConfig?>(null) }
    var templates by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    // 离开编辑页即丢弃密钥草稿，不进 SavedState，也不把已保存的密钥回填到界面。
    var secret by remember(draft?.id) { mutableStateOf("") }
    val form = draft
    val editing = profiles.any { it.id == form?.id }
    fun perform(action: suspend () -> String) {
        message = ""
        busy = true
        scope.launch {
            try {
                message = action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                message = e.message.orEmpty()
            } catch (e: IllegalStateException) {
                message = e.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    val close: () -> Unit = {
        if (!busy) {
            if (form == null) onDismiss() else {
                draft = null
                message = ""
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (form == null) "AI 引擎设置" else if (editing) "编辑 AI 引擎" else "添加自定义 AI") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("ai_settings"),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                    Text("使用中 · ${active.name}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
                if (form == null) {
                    profiles.forEach { profile ->
                        Row(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                            perform { store.activate(profile.id); "已切换到${profile.name}" }
                        }.testTag("ai_select_${profile.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall)
                                val detail = profile.model.ifEmpty { profile.webUrl }
                                if (detail.isNotEmpty()) Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (profile == active) Icon(Icons.Filled.Check, "使用中", tint = MaterialTheme.colorScheme.primary)
                            if (profile.type != AiProviderType.FIREBASE_DEFAULT) {
                                IconButton({ draft = profile; message = "" }, enabled = !busy) {
                                    Icon(Icons.Filled.Edit, "编辑${profile.name}")
                                }
                                IconButton({ deleting = profile }, enabled = !busy) {
                                    Icon(Icons.Filled.DeleteOutline, "删除${profile.name}")
                                }
                            }
                        }
                    }
                    OutlinedButton({
                        draft = AiProviderStore.templates[1].copy(id = UUID.randomUUID().toString())
                        message = ""
                    }, Modifier.fillMaxWidth(), enabled = !busy) { Text("+ 添加自定义 AI") }
                    TextButton({ perform { store.restoreDefault(); "已恢复内置默认引擎" } }, enabled = !busy) { Text("恢复默认") }
                } else {
                    val web = form.type == AiProviderType.WEB_BRIDGE
                    Box {
                        OutlinedButton({ templates = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("选择类型或套用预设")
                        }
                        DropdownMenu(templates, { templates = false }) {
                            AiProviderStore.templates.forEach { preset ->
                                DropdownMenuItem(text = { Text(preset.name) }, onClick = {
                                    templates = false
                                    secret = ""
                                    message = ""
                                    if (preset.type == AiProviderType.FIREBASE_DEFAULT) perform {
                                        store.restoreDefault()
                                        draft = null
                                        "已恢复内置默认引擎"
                                    } else draft = preset.copy(id = form.id)
                                })
                            }
                        }
                    }
                    Text(when (form.type) {
                        AiProviderType.WEB_BRIDGE -> "网页协同 · 手动复制和粘贴，无需密钥"
                        AiProviderType.GEMINI_API -> "Gemini API · 支持文字、图片和录音"
                        else -> "OpenAI 兼容 API · 支持文字和图片"
                    }, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(form.name, { draft = form.copy(name = it); message = "" },
                        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("引擎名称") })
                    OutlinedTextField(if (web) form.webUrl else form.baseUrl, {
                        if (!web) secret = ""
                        draft = if (web) form.copy(webUrl = it) else form.copy(baseUrl = it)
                        message = ""
                    }, Modifier.fillMaxWidth().testTag("ai_address"), enabled = !busy, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        label = { Text(if (web) "网页地址" else "接口地址（Base URL）") })
                    if (web) {
                        OutlinedButton({ perform { context.openWebAi(form.validated().webUrl) } }, enabled = !busy) { Text("打开测试") }
                    } else {
                        OutlinedTextField(form.model, { draft = form.copy(model = it); message = "" },
                            Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("模型名称") })
                        OutlinedTextField(secret, { secret = it; message = "" },
                            Modifier.fillMaxWidth().testTag("ai_key"), enabled = !busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(), label = { Text("API Key") })
                        Text(if (editing) "留空保留原密钥。更换类型或地址需重新输入。"
                            else "仅在本机加密保存。测试会向填写的地址发送密钥和一道测试题。",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton({ perform { service.testConnection(form, secret).second } }, enabled = !busy) {
                            Text("测试连接")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (busy) LinearProgressIndicator()
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(close, enabled = !busy) { Text(if (form == null) "完成" else "取消") }
                    if (form != null) Button({
                        perform {
                            store.save(form, secret)
                            draft = null
                            if (form.id == active.id) "已更新当前引擎" else "已保存，点击引擎名称切换使用"
                        }
                    }, enabled = !busy) { Text("保存") }
                }
            }
        }
    )
    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除${profile.name}？") },
            text = { Text("本机配置和密钥会一起删除。删除当前引擎后将使用内置默认引擎。") },
            confirmButton = { TextButton({
                deleting = null
                perform { store.delete(profile.id); "已删除引擎" }
            }) { Text("确认删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } }
        )
    }
}
