package com.example.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun ClipboardManager.copyWebPrompt(prompt: String) {
    val clip = ClipData.newPlainText("启悱提示词", prompt)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    setPrimaryClip(clip)
}

internal fun ClipboardManager.readWebReply() = primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

internal suspend fun submitWebReply(raw: String, submit: suspend (String) -> Unit): String? = try {
    submit(raw)
    null
} catch (e: CancellationException) {
    throw e
} catch (e: IllegalArgumentException) {
    e.message ?: "请重新复制网页 AI 回复。"
} catch (e: IllegalStateException) {
    e.message ?: "提交失败，请重试。"
}

@Composable
internal fun WebAiBridgeSheet(request: WebAiRequest) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val scope = rememberCoroutineScope()
    var copied by rememberSaveable(request) { mutableStateOf(request.restored) }
    var manual by remember(request) { mutableStateOf("") }
    var message by remember(request) { mutableStateOf("") }
    var preview by remember(request) { mutableStateOf(false) }
    var mode by rememberSaveable(request) { mutableStateOf(request.profile.webOpenMode) }
    var workspace by remember(request) { mutableStateOf(false) }
    val inside = mode == WebAiOpenMode.IN_APP_WORKSPACE
    val profile = request.profile
    val browser = remember(context, profile.preferredBrowserPackage) {
        WebAiSessionInspector(context).browser(profile.preferredBrowserPackage)?.name ?: "系统浏览器"
    }
    if (workspace) {
        WebAiWorkspaceDialog(request.profile, request.prompt, request.submit) { workspace = false }
    }
    AlertDialog(
        onDismissRequest = request.cancel,
        title = { Text("网页 AI 协同 · ${request.task.title}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (request.restored) Text("已恢复上次请求，可直接粘贴网页回复。")
                if (profile.webUrl.isNotBlank()) {
                    Text("${profile.displayName} · $browser", style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text(if (inside) "应用内工作台 · 与浏览器分开登录" else "复用浏览器登录态，请在网页核对账号。")
                    TextButton({
                        mode = if (inside) WebAiOpenMode.CUSTOM_TABS else WebAiOpenMode.IN_APP_WORKSPACE
                        message = ""
                    }) { Text(if (inside) "切换到浏览器" else "切换到内置工作台") }
                    Text(if (inside) "在网页粘贴提示词，复制回复后点顶部「粘贴并继续」。"
                        else "在网页粘贴提示词。收到回复后复制全文，返回启悱继续。")
                    request.attachment?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                    TextButton({ preview = !preview }) { Text(if (preview) "收起提示词" else "查看将复制的内容") }
                    if (preview) Text(request.prompt, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        clipboard.copyWebPrompt(request.prompt)
                        copied = true
                        manual = ""
                        if (inside) workspace = true
                        else message = WebAiLauncher(context).open(profile.resolvedWebLaunchUrl(), profile.preferredBrowserPackage)
                    }, modifier = Modifier.fillMaxWidth()) { Text("复制提示词并打开网页 AI") }
                    if (isGoogleAiUrl(profile.webUrl)) {
                        TextButton({
                            message = WebAiLauncher(context).open(buildGoogleAccountChooserUrl(profile.webUrl),
                                profile.preferredBrowserPackage)
                        }) { Text("换个 Google 账号打开") }
                    }
                }
                OutlinedTextField(manual, { manual = it; message = "" }, minLines = 2, maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("web_ai_reply"), label = { Text("也可以在这里手动粘贴") })
            }
        },
        confirmButton = {
            Column {
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = copied || manual.isNotBlank(), onClick = {
                    val reply = manual.ifBlank { clipboard.readWebReply() }
                    scope.launch { message = submitWebReply(reply, request.submit).orEmpty() }
                }) { Text("粘贴网页 AI 回复并继续") }
            }
        },
        dismissButton = { TextButton(request.cancel) { Text("取消") } }
    )
}
