package com.example.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class WebAiRequest(
    val profile: AiProfileConfig,
    val task: AiTask,
    val prompt: String,
    val attachment: String?,
    val submit: suspend (String) -> Unit,
    val cancel: () -> Unit
)

// 等待期间保留原调用和状态机所选的目标层级。校验失败仍可在同一弹窗修改回复。
internal class WebAiBridge {
    private val pending = MutableStateFlow<WebAiRequest?>(null)
    val request = pending.asStateFlow()

    suspend fun <T> awaitReply(
        profile: AiProfileConfig, task: AiTask, prompt: String, attachment: String?,
        parse: suspend (String) -> T
    ): T {
        val result = CompletableDeferred<T>()
        val request = WebAiRequest(profile, task, prompt, attachment, submit = { raw ->
            require(raw.trim() != prompt) { "剪贴板中仍是提示词，请复制网页 AI 的回复。" }
            result.complete(parse(raw))
        }, cancel = { result.cancel() })
        check(pending.compareAndSet(null, request)) { "请先完成当前网页 AI 任务。" }
        try {
            return result.await()
        } finally {
            pending.value = null
        }
    }
}
