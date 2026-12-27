package com.example.ai

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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

internal fun Context.openWebAi(url: String): String = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    "已请求打开浏览器。"
} catch (_: ActivityNotFoundException) {
    "找不到浏览器，请安装浏览器后重试。"
} catch (_: SecurityException) {
    "系统阻止了打开网页，请检查浏览器设置。"
}

@Composable
internal fun WebAiBridgeSheet(request: WebAiRequest) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val scope = rememberCoroutineScope()
    var copied by rememberSaveable(request) { mutableStateOf(false) }
    var manual by remember(request) { mutableStateOf("") }
    var message by remember(request) { mutableStateOf("") }
    var preview by remember(request) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = request.cancel,
        title = { Text("网页 AI 协同 · ${request.task.title}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(request.profile.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("复制后，在网页粘贴提示词。收到回复后复制全文，切回启悱继续。")
                request.attachment?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                TextButton({ preview = !preview }) { Text(if (preview) "收起提示词" else "查看将复制的内容") }
                if (preview) Text(request.prompt, style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    val clip = ClipData.newPlainText("启悱提示词", request.prompt)
                    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    clipboard.setPrimaryClip(clip)
                    copied = true
                    message = context.openWebAi(request.profile.webUrl)
                }, modifier = Modifier.fillMaxWidth()) { Text("复制提示词并打开网页 AI") }
                OutlinedTextField(manual, { manual = it; message = "" }, minLines = 2, maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("web_ai_reply"), label = { Text("也可以在这里手动粘贴") })
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            OutlinedButton(enabled = copied || manual.isNotBlank(), onClick = {
                val reply = manual.ifBlank { clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty() }
                scope.launch {
                    try {
                        request.submit(reply)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalArgumentException) {
                        message = e.message.orEmpty()
                    } catch (e: IllegalStateException) {
                        message = e.message.orEmpty()
                    }
                }
            }) { Text("粘贴网页 AI 回复并继续") }
        },
        dismissButton = { TextButton(request.cancel) { Text("取消") } }
    )
}
