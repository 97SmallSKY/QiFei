package com.example.data

import android.content.Context
import androidx.credentials.exceptions.GetCredentialException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal data class DiagnosticEntry(
    val seq: Long, val ts: Long, val level: String, val tag: String, val message: String, val error: String?
) {
    fun json(): JSONObject = JSONObject()
        .put("seq", seq).put("ts", ts).put("level", level).put("tag", tag)
        .put("message", message).put("error", error)
}

// 只提取已知错误码和原因。凭据服务、模型及崩溃异常的原文都可能夹带用户数据。
private fun Throwable.diagnosticSummary(): String {
    val reason = when (this) {
        is FirebaseFirestoreException -> code.name
        is FirebaseAuthException -> errorCode.takeIf { it.matches(Regex("ERROR_[A-Z_]{1,64}")) }
        is GetCredentialException -> {
            val detail = errorMessage?.toString().orEmpty().lowercase()
            when {
                "developer_error" in detail -> "DEVELOPER_ERROR"
                "sha-1" in detail || "sha1" in detail || "signature" in detail || "签名" in detail -> "请核对 SHA-1 签名"
                "invalid credential" in detail || "凭据异常" in detail -> "凭据无效"
                "developer" in detail || "config" in detail || "配置" in detail -> "凭据服务配置错误"
                "network" in detail || "网络" in detail -> "网络不可用"
                "cancel" in detail || "dismiss" in detail || "取消" in detail || "关闭" in detail -> "登录已取消"
                "no credential" in detail -> "没有可用凭据"
                else -> "凭据服务未返回已知原因"
            }
        }
        is SocketTimeoutException -> "连接超时"
        is UnknownHostException -> "域名解析失败"
        else -> null
    }
    val causes = generateSequence(this) { it.cause }.toList()
    val classes = causes.joinToString(" <- ") { it.javaClass.simpleName }
    val location = causes.firstNotNullOfOrNull { cause ->
        cause.stackTrace.firstOrNull { it.className.startsWith("com.example.") && it.lineNumber > 0 }
    }?.let { frame ->
        val file = frame.fileName ?: frame.className.substringAfterLast('.').substringBefore('$') + ".kt"
        "$file:${frame.lineNumber}"
    }
    return listOfNotNull(classes, reason, location).joinToString(" · ").take(300)
}

internal class AppDiagnosticLogger(private val directory: File) {
    private val file = File(directory, "diagnostics.jsonl")
    private val clearedThrough = File(directory, "cleared-through")
    private var sequence: Long? = null
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(io)
    private val revision = MutableStateFlow(0L)
    val entries = revision.map { readRecent(Int.MAX_VALUE) }
    val errors = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    companion object {
        @Volatile private var active: AppDiagnosticLogger? = null

        @Synchronized
        fun get(context: Context): AppDiagnosticLogger {
            val directory = File(context.filesDir, "qifei_logs")
            return active?.takeIf { it.directory == directory } ?: AppDiagnosticLogger(directory).also { active = it }
        }

        @Synchronized
        fun installCrashHandler(context: Context) {
            val logger = get(context)
            val original = Thread.getDefaultUncaughtExceptionHandler()
            if (original is CrashHandler) return
            Thread.setDefaultUncaughtExceptionHandler(CrashHandler(logger, original))
            info(DiagnosticEvent.COLD_START)
        }

        fun info(event: DiagnosticEvent, value: Long? = null) {
            val message = when (event) {
                DiagnosticEvent.GUEST_IMPORTED -> "${event.message} $value 条记录"
                DiagnosticEvent.PRIMARY_END, DiagnosticEvent.FALLBACK_END -> "${event.message}，耗时 $value ms"
                else -> event.message
            }
            active?.enqueue("INFO", event.tag, message)
        }

        fun warn(event: DiagnosticEvent, error: Throwable? = null) {
            active?.enqueue("WARN", event.tag, event.message, error)
        }

        fun error(event: DiagnosticEvent, error: Throwable? = null, operation: OperationType? = null) {
            val message = if (operation == null) event.message else "${event.message} · ${operation.value}"
            active?.enqueue("ERROR", event.tag, message, error)
        }
    }

    private class CrashHandler(
        val logger: AppDiagnosticLogger, val original: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, failure: Throwable) {
            try {
                val crash = DiagnosticEvent.CRASH
                logger.append("ERROR", crash.tag, crash.message, failure.diagnosticSummary())
            } finally {
                original?.uncaughtException(thread, failure)
            }
        }
    }

    private fun enqueue(level: String, tag: String, message: String, error: Throwable? = null) {
        val summary = error?.diagnosticSummary()
        scope.launch { append(level, tag, message, summary) }
    }

    // 崩溃线程必须同步落盘。正常读写在同一个后台队列排队，避免阻塞界面。
    @Synchronized
    private fun append(level: String, tag: String, message: String, error: String?) {
        try {
            directory.mkdirs()
            val seq = lastSequence() + 1
            val entry = DiagnosticEntry(seq, System.currentTimeMillis(), level, tag, message.take(500), error)
            file.appendText("${entry.json()}\n")
            sequence = seq
            if (file.length() > 512 * 1024) {
                val lines = file.readLines()
                file.writeText(lines.drop(lines.size / 2).joinToString("\n", postfix = "\n"))
            }
            revision.value++
            if (level == "ERROR") errors.tryEmit(Unit)
        } catch (_: IOException) {
            // 存储不可写时放弃本条日志，业务与系统崩溃处理照常执行。
        }
    }

    private fun lastSequence(): Long = sequence ?: readEntries().lastOrNull()?.seq
        ?: if (clearedThrough.exists()) clearedThrough.readText().toLong() else 0L

    private fun readEntries(): List<DiagnosticEntry> {
        if (!file.exists()) return emptyList()
        return file.useLines { lines ->
            lines.mapNotNull { line ->
                try {
                    val row = JSONObject(line)
                    DiagnosticEntry(row.getLong("seq"), row.getLong("ts"), row.getString("level"),
                        row.getString("tag"), row.getString("message"), row.optString("error").ifBlank { null })
                } catch (_: JSONException) {
                    // 进程被中止时最后一行可能未写完。
                    null
                }
            }.toList()
        }
    }

    suspend fun readRecent(limit: Int = 200): List<DiagnosticEntry> = withContext(io) {
        synchronized(this@AppDiagnosticLogger) { readEntries().takeLast(limit) }
    }

    suspend fun clear() = withContext(io) {
        synchronized(this@AppDiagnosticLogger) {
            directory.mkdirs()
            // 跨重启保留清空前的序号，否则新日志会被当作已上报。
            clearedThrough.writeText(lastSequence().toString())
            file.writeText("")
            revision.value++
            Unit
        }
    }

    suspend fun exportText(): String = withContext(io) {
        readRecent(Int.MAX_VALUE).joinToString("\n") { it.json().toString() }
    }
}
