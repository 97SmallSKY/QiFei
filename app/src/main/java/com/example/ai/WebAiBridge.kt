package com.example.ai

import com.example.domain.SocraticState
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout

internal const val WEB_REPLY_TTL_MS = 24 * 60 * 60 * 1000L

internal data class PendingWebReply(
    val sessionId: String,
    val task: AiTask,
    val targetHintLevel: SocraticState?,
    val prompt: String,
    val profileId: String,
    val savedAtMs: Long
)

// 仅在思考提示和复述的调用链中传递。弹窗出现前，先保存实际发给网页的提示词。
internal class WebReplyJournal(
    val onDismiss: () -> Unit,
    val save: suspend (WebAiRequest) -> Long
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WebReplyJournal>
}

internal class WebAiRequest(
    val profile: AiProfileConfig,
    val task: AiTask,
    val prompt: String,
    val attachment: String?,
    val submit: suspend (String) -> Unit,
    val cancel: () -> Unit,
    val restored: Boolean = false
)

// 等待期间保留原调用和状态机所选的目标层级。校验失败仍可在同一弹窗修改回复。
internal class WebAiBridge {
    private val pending = MutableStateFlow<WebAiRequest?>(null)
    val request = pending.asStateFlow()

    suspend fun <T> awaitReply(
        profile: AiProfileConfig, task: AiTask, prompt: String, attachment: String?,
        restored: Boolean = false,
        parse: suspend (String) -> T
    ): T {
        val result = CompletableDeferred<T>()
        val request = WebAiRequest(profile, task, prompt, attachment, submit = { raw ->
            require(raw.trim() != prompt) { "剪贴板中仍是提示词，请复制网页 AI 的回复。" }
            result.complete(parse(raw))
        }, cancel = { result.cancel() }, restored = restored)
        val journal = coroutineContext[WebReplyJournal]
        val savedAt = journal?.save?.invoke(request)
        check(pending.compareAndSet(null, request)) { "请先完成当前网页 AI 任务。" }
        try {
            if (savedAt == null) return result.await()
            return withTimeout(savedAt + WEB_REPLY_TTL_MS - System.currentTimeMillis()) { result.await() }
        } catch (e: CancellationException) {
            if (result.isCancelled || e is TimeoutCancellationException) journal?.onDismiss?.invoke()
            throw e
        } finally {
            pending.value = null
        }
    }
}
