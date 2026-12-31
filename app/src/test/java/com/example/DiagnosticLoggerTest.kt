package com.example

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.data.DiagnosticEvent.*
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.theme.QiFeiTheme
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class DiagnosticLoggerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val directory = File(context.filesDir, "qifei_logs")
    private val logger = AppDiagnosticLogger.get(context)
    private val requests = CopyOnWriteArrayList<Request>()
    private var code = 200
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        if (code == 0) throw IOException("不应显示原始响应")
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("不应显示原始响应").body("不应显示响应正文".toResponseBody()).build()
    }.build()
    private val uploader = DiagnosticLogUploader(context, logger, client)

    @Before
    fun resetPreferences() {
        runBlocking { context.diagnosticPreferences.edit { it.clear() } }
    }

    @Test
    fun onlyKnownEventsAndCausesReachDiskOrExports() = runBlocking {
        val privateDetail = "草稿全文 笔记正文 person@example.invalid Bearer private-value " +
            "eyJfake.header.payload /qifei_private_sandbox/damp_snap.enc"
        AppDiagnosticLogger.error(REQUEST_FAILED, GetCredentialUnknownException("DEVELOPER_ERROR $privateDetail"))
        AppDiagnosticLogger.warn(NATIVE_FAILED, FirebaseAuthException("ERROR_INVALID_CREDENTIAL", privateDetail))
        AppDiagnosticLogger.error(PRIMARY_NETWORK, IOException(privateDetail))
        val cause = FirebaseFirestoreException(privateDetail, FirebaseFirestoreException.Code.PERMISSION_DENIED)
        handleFirestoreError(IllegalStateException(cause), OperationType.WRITE)
        val entries = logger.readRecent()
        assertEquals(listOf("Auth", "Auth", "AI", "Sync"), entries.map { it.tag })
        assertTrue(entries.first().error.orEmpty().contains("DEVELOPER_ERROR"))
        assertTrue(entries[1].error.orEmpty().contains("ERROR_INVALID_CREDENTIAL"))
        assertTrue(entries[2].error.orEmpty().startsWith("IOException · DiagnosticLoggerTest.kt:"))
        assertTrue(entries.last().error.orEmpty().contains("PERMISSION_DENIED"))
        assertTrue(entries.all { it.ts > 0 && it.message.length <= 500 && it.error.orEmpty().length <= 300 })
        val lines = File(directory, "diagnostics.jsonl").readLines()
        assertEquals(lines.joinToString("\n"), logger.exportText())
        for (sensitive in privateDetail.split(' ')) assertFalse(sensitive in lines.joinToString())
        for (line in lines) {
            assertEquals(setOf("seq", "ts", "level", "tag", "message", "error"), JSONObject(line).keys().asSequence().toSet())
        }
    }

    @Test
    fun initializerFailureIncludesCauseAndFirstAppFrameWithoutRawText() = runBlocking {
        val cause = java.util.regex.PatternSyntaxException("私密草稿", "隐私表达式", 0).apply {
            stackTrace = arrayOf(
                StackTraceElement("android.icu.Regex", "compile", "Regex.java", 7),
                StackTraceElement("com.example.ai.WebAiResponseParser", "<clinit>", "WebAiResponseParser.kt", 36),
                StackTraceElement("com.example.MainActivity", "start", "MainActivity.kt", 100)
            )
        }
        val failure = ExceptionInInitializerError(cause).apply { stackTrace = emptyArray() }
        AppDiagnosticLogger.error(CRASH, failure)
        assertEquals("ExceptionInInitializerError <- PatternSyntaxException · WebAiResponseParser.kt:36",
            logger.readRecent().single().error)
        assertFalse(logger.exportText().contains("隐私表达式"))
    }

    @Test
    fun failedBackupTransfersAlwaysLogAnErrorWithoutResponseOrCredentials() = runBlocking {
        val repo = LocalGuestQiFeiRepository(context)
        repo.ensureUserProfileInitialized(null).getOrThrow()
        val manager = DataBackupSyncManager(context, repo, JournalAndGoalStore(context), LocalPrivacySandbox(context), client)
        manager.saveSettings(BackupSettings(false, endpointOverride = "https://backup.invalid", tokenOverride = "secret-bearer"))
        code = 503
        assertFalse(manager.syncNowToServer())
        code = 0
        assertFalse(manager.restoreFromServer(BackupRestoreMode.MERGE))
        code = 200
        assertFalse(manager.restoreFromServer(BackupRestoreMode.REPLACE))
        val failures = logger.readRecent().filter { it.message == BACKUP_FAILED.message }
        assertEquals(3, failures.size)
        assertTrue(failures.all { !it.error.isNullOrBlank() })
        assertTrue(failures[1].error!!.contains("IOException"))
        assertTrue(failures[2].error!!.contains("IllegalArgumentException"))
        assertFalse(logger.exportText().contains("不应显示"))
        assertFalse(logger.exportText().contains("secret-bearer"))
    }

    @Test
    fun rolloverKeepsNewestHalfAndClearPreservesSequenceAcrossRestart() = runBlocking {
        val file = File(directory, "diagnostics.jsonl")
        AppDiagnosticLogger.info(PRIMARY_START)
        val first = logger.readRecent().single()
        val lineSize = first.json().toString().toByteArray().size + 1
        var bytes = lineSize
        var count = 1
        while (bytes <= 512 * 1024) {
            AppDiagnosticLogger.info(PRIMARY_START)
            bytes += lineSize + (first.seq + count).toString().length - first.seq.toString().length
            count++
        }
        val kept = logger.readRecent(Int.MAX_VALUE)
        assertTrue(file.length() <= 512 * 1024)
        assertEquals((count + 1) / 2, kept.size)
        assertEquals(first.seq + count / 2, kept.first().seq)
        assertEquals(first.seq + count - 1, kept.last().seq)
        assertEquals(kept.takeLast(200), logger.readRecent())
        logger.clear()
        assertEquals("", AppDiagnosticLogger(directory).exportText())
        AppDiagnosticLogger.info(NOTES)
        assertEquals(kept.last().seq + 1, logger.readRecent().single().seq)
        assertEquals(logger.readRecent(), AppDiagnosticLogger(directory).readRecent())
    }

    @Test
    fun crashRecordIsWrittenBeforeDelegatingOnce() = runBlocking {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val failure = IllegalStateException("私人笔记 /qifei_private_sandbox/damp_snap.enc")
        var calls = 0
        try {
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                assertSame(Thread.currentThread(), thread)
                assertSame(failure, error)
                val row = JSONObject(File(directory, "diagnostics.jsonl").readLines().last())
                assertEquals("Crash", row.getString("tag"))
                assertEquals("ERROR", row.getString("level"))
                assertTrue(row.getString("error").startsWith("IllegalStateException · DiagnosticLoggerTest.kt:"))
                calls++
            }
            repeat(2) { AppDiagnosticLogger.installCrashHandler(context) }
            assertEquals(1, logger.readRecent().size)
            requireNotNull(Thread.getDefaultUncaughtExceptionHandler()).uncaughtException(Thread.currentThread(), failure)
            assertEquals(1, calls)
            assertEquals(2, logger.readRecent().size)
            assertFalse("私人笔记" in logger.exportText())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test
    fun overlappingUploadsSendOneAuthenticatedBatchThenOnlyNewEntries() = runBlocking {
        uploader.setServer("https://logs.invalid/collect", "fixture")
        AppDiagnosticLogger.info(PRIMARY_END, 23)
        AppDiagnosticLogger.warn(FALLBACK_START)
        val first = logger.readRecent()
        val secondUploader = DiagnosticLogUploader(context, logger, client)
        listOf(async { uploader.uploadPendingNow() }, async { secondUploader.uploadPendingNow() }).awaitAll()
        val request = requests.single()
        assertEquals("POST", request.method)
        assertEquals("Bearer fixture", request.header("Authorization"))
        val raw = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
        val body = JSONObject(raw)
        assertEquals(setOf("installId", "appVersion", "device", "entries"), body.keys().asSequence().toSet())
        assertEquals(BuildConfig.VERSION_NAME, body.getString("appVersion"))
        assertTrue(body.getString("device").startsWith("Android "))
        assertEquals(2, body.getJSONArray("entries").length())
        assertFalse("fixture" in raw)
        val saved = secondUploader.settings.first()
        assertTrue(saved.installId.matches(Regex("[0-9a-f]{16}")))
        assertEquals(saved.installId, body.getString("installId"))
        assertEquals(first.last().seq, saved.lastUploadedSeq)
        assertTrue(saved.lastSuccessMs > 0)
        assertEquals("已上报 2 条日志到服务器", saved.status)
        AppDiagnosticLogger.info(GUEST_IMPORTED, 3)
        assertTrue(secondUploader.uploadPendingNow().success)
        val delta = JSONObject(Buffer().also { requireNotNull(requests.last().body).writeTo(it) }.readUtf8()).getJSONArray("entries")
        assertEquals(1, delta.length())
        assertEquals(first.last().seq + 1, delta.getJSONObject(0).getLong("seq"))
        assertEquals("没有待上报的新日志", uploader.uploadPendingNow().message)
        assertEquals(2, requests.size)
        assertEquals("已上报 3 条日志到服务器", uploader.uploadPendingNow(forceAll = true).message)
    }

    @Test
    fun insecureEndpointAndFailuresNeverAdvanceTheCursor() = runBlocking {
        AppDiagnosticLogger.info(TODAY)
        val before = uploader.settings.first()
        uploader.setServer("http://logs.invalid", "fixture")
        assertFalse(uploader.uploadPendingNow().success)
        uploader.setServer("https://logs.invalid", "bad\nheader")
        assertFalse(uploader.uploadPendingNow().success)
        assertTrue(requests.isEmpty())
        uploader.setServer("https://logs.invalid", "fixture")
        for (failure in listOf(401, 503, 0)) {
            code = failure
            val result = uploader.uploadPendingNow()
            assertFalse(result.success)
            assertFalse("不应显示" in result.message)
            if (failure != 0) assertTrue("HTTP $failure" in result.message)
            val after = uploader.settings.first()
            assertEquals(before.lastUploadedSeq, after.lastUploadedSeq)
            assertEquals(before.lastSuccessMs, after.lastSuccessMs)
        }
        code = 204
        assertTrue(uploader.uploadPendingNow().success)
        assertEquals(logger.readRecent().single().seq, uploader.settings.first().lastUploadedSeq)
    }

    @Test
    fun automaticUploadsCoalesceErrorsAndStopWhenDisabled() = runBlocking {
        // 只推进定时任务的时钟，避免后台文件写入时测试框架自动跳到下一次上报。
        val testScheduler = TestCoroutineScheduler()
        val initial = uploader.settings.first()
        assertEquals(BuildConfig.QIFEI_LOG_ENDPOINT.isNotBlank(), initial.autoUploadEnabled)
        assertTrue(initial.endpoint == BuildConfig.QIFEI_LOG_ENDPOINT)
        assertTrue(initial.token == BuildConfig.QIFEI_LOG_TOKEN)
        assertEquals(5, initial.uploadIntervalMinutes)
        assertEquals(listOf(1, 5, 15, 30), DiagnosticLogUploader.intervals)
        uploader.setServer("https://logs.invalid", "fixture")
        uploader.setInterval(1)
        uploader.setEnabled(true)
        withTimeout(10_000L) {
            val monitor = launch(UnconfinedTestDispatcher(testScheduler)) { uploader.monitor() }
            logger.errors.subscriptionCount.first { it == 1 }
            AppDiagnosticLogger.error(PRIMARY_FAILED)
            logger.readRecent()
            testScheduler.advanceTimeBy(5_000L)
            repeat(2) { AppDiagnosticLogger.error(PRIMARY_FAILED) }
            val lastError = logger.readRecent().last().seq
            testScheduler.advanceTimeBy(14_999L)
            assertTrue(requests.isEmpty())
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            uploader.settings.first { it.lastUploadedSeq == lastError }
            assertEquals(1, requests.size)
            AppDiagnosticLogger.info(TODAY)
            val lastInfo = logger.readRecent().last().seq
            testScheduler.advanceTimeBy(39_999L)
            assertEquals(1, requests.size)
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            uploader.settings.first { it.lastUploadedSeq == lastInfo }
            assertEquals(2, requests.size)
            uploader.setEnabled(false)
            logger.errors.subscriptionCount.first { it == 0 }
            AppDiagnosticLogger.error(REQUEST_FAILED)
            logger.readRecent()
            testScheduler.advanceTimeBy(300_000L)
            assertEquals(2, requests.size)
            monitor.cancelAndJoin()
        }
    }

    @Test
    fun notesSettingsShowLiveFiltersAndClearConfirmationEvenWhenSyncFails() = runComposeUiTest {
        runBlocking {
            AppDiagnosticLogger.info(NATIVE_START)
            AppDiagnosticLogger.error(PRIMARY_NETWORK, IOException("隐藏内容"))
            logger.readRecent()
        }
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, {}, {}, { _, _ -> }, {}, loadMessage = "无法同步")
            }
        }
        onNodeWithTag("archive_settings").performClick()
        onNodeWithTag("archive_diagnostics").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("diagnostics_list").fetchSemanticsNodes().isNotEmpty() }
        val list = onNodeWithTag("diagnostics_list")
        list.performScrollToKey("status")
        onNodeWithText("本地 2 条", substring = true).assertExists()
        onNodeWithTag("diagnostics_auto").assertHasClickAction()
        list.performScrollToKey("actions")
        onNodeWithText("立即上报日志").assertHasClickAction()
        onNodeWithText("分享日志").assertHasClickAction()
        onNodeWithText("复制日志").assertHasClickAction()
        list.performScrollToKey("filters")
        onNodeWithText("登录").performClick()
        onNodeWithText("开始 Google 原生登录").assertExists()
        onNodeWithText("主模型网络异常").assertDoesNotExist()
        AppDiagnosticLogger.error(REQUEST_FAILED)
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("Google 凭据请求失败").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("仅错误").performScrollTo().performClick().assertIsSelected()
        list.performScrollToNode(hasText("主模型网络异常"))
        onNodeWithText("主模型网络异常").assertExists()
        onNodeWithText("开始 Google 原生登录").assertDoesNotExist()
        list.performScrollToKey("actions")
        onNodeWithText("清空本地日志").performClick()
        onNodeWithText("确认清空").performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("暂无匹配的日志").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("关闭").performClick()
        onNodeWithTag("archive_diagnostics").assertExists()
    }
}
