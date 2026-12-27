package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalPrivacySandbox
import com.example.data.SocraticAiService
import com.example.data.WebPageExtractor
import com.example.domain.SocraticState
import com.example.ui.components.consumeFrontSnap
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaAndModelContractTest {
    @Test
    fun guestAndSignedInUsersCannotReadOrDeleteEachOthersPhotosAndCheckIns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guest = LocalPrivacySandbox(context)
        val alice = LocalPrivacySandbox(context, "alice")
        val bob = LocalPrivacySandbox(context, "bob")
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        guest.setLastSleepAuditDate("2026-12-20")
        guest.saveSnapBitmap(bitmap)
        assertFalse(alice.hasSnap())
        alice.saveSnapBitmap(bitmap)
        alice.markHabitSuccessToday("sleep", "2026-12-27")
        alice.setLastSleepAuditDate("2026-12-26")
        assertNull(bob.loadSnapBitmap())
        assertNull(bob.getHabitSuccessDate("sleep"))
        assertEquals("2026-12-20", guest.lastSleepAuditDate.first())
        bob.saveSnapBitmap(bitmap)
        bitmap.recycle()
        assertTrue(guest.destroyLocalSnap())
        assertTrue(bob.destroyLocalSnap())
        val reopened = LocalPrivacySandbox(context, "alice")
        requireNotNull(reopened.loadSnapBitmap()).recycle()
        assertEquals("2026-12-27", reopened.getHabitSuccessDate("sleep"))
        assertEquals("2026-12-26", reopened.lastSleepAuditDate.first())
        assertTrue(reopened.destroyLocalSnap())
        assertFalse(alice.hasSnap())
    }

    @Test
    fun guestCheckInsFollowMappedHabitsAndNeverReplaceNewerDates() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guest = LocalPrivacySandbox(context)
        val account = LocalPrivacySandbox(context, "alice")
        guest.markHabitSuccessToday("walk", "2026-12-27")
        guest.markHabitSuccessToday("walk-copy", "2026-12-26")
        guest.setLastSleepAuditDate("2026-12-25")
        account.markHabitSuccessToday("steps", "2026-12-24")
        account.setLastSleepAuditDate("2026-12-26")
        val mapped = mapOf("walk" to "steps", "walk-copy" to "steps")
        repeat(2) { account.importGuestCheckIns(mapped) }
        assertEquals("2026-12-27", account.getHabitSuccessDate("steps"))
        assertEquals("2026-12-26", account.lastSleepAuditDate.first())
        assertNull(guest.getHabitSuccessDate("walk"))
        assertNull(guest.getHabitSuccessDate("walk-copy"))
        assertNull(guest.lastSleepAuditDate.first())
    }

    @Test
    fun frontCameraClosesFramesAndReleasesSourceOnSuccessAndConversionFailure() {
        for (fail in listOf(false, true)) {
            val source = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
            val info = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageInfo::class.java)) { _, method, _ ->
                check(method.name == "getRotationDegrees")
                check(!fail) { "invalid frame metadata" }
                90
            }
            var closeCount = 0
            val frame = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageProxy::class.java)) { _, method, _ ->
                when (method.name) {
                    "toBitmap" -> source
                    "getImageInfo" -> info
                    "close" -> closeCount++
                    else -> error(method.name)
                }
            } as ImageProxy
            if (fail) {
                assertThrows(IllegalStateException::class.java) { frame.consumeFrontSnap() }
            } else {
                val processed = frame.consumeFrontSnap()
                assertFalse(processed.isRecycled)
                assertEquals(8, processed.width)
                assertEquals(16, processed.height)
                processed.recycle()
            }
            assertTrue(source.isRecycled)
            assertEquals(1, closeCount)
        }
    }

    @Test
    fun cancellingAnInFlightPageFetchCancelsTheHttpCall() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(chain.call())
            release.await(5, TimeUnit.SECONDS)
            throw IOException("interrupted")
        }.build()
        val job = launch { WebPageExtractor.fetchCleanedText("https://example.org", client) }
        try {
            val call = withTimeout(5000) { entered.await() }
            job.cancel()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
            job.join()
        }
        assertTrue(job.isCancelled)
    }

    @Test
    fun malformedCluesAndSummariesCannotReachStorage() {
        val service = SocraticAiService()
        val clue = JSONObject().put("title", "浮力").put("questionPrompt", "浮力怎样改变？")
            .put("clueL1", "先看哪个量？").put("clueL2", "想想船只").put("clueL3", "比较 ___")
        for ((field, value) in listOf("title" to JSONObject.NULL, "clueL1" to 12, "questionPrompt" to "甲".repeat(200) + "？",
            "anchorRef" to "甲".repeat(301), "clueL2" to "全文总结如下", "hesitationNotes" to "**Summary**: text")) {
            assertThrows(IllegalArgumentException::class.java) {
                service.parseClue(JSONObject(clue.toString()).put(field, value))
            }
        }
    }

    @Test
    fun invalidEffortVerdictsDoNotCountAsFailuresOrUnlockAnswers() {
        val service = SocraticAiService()
        val effort = JSONObject().put("frustrationDetected", false).put("feedback", "请继续推理")
        assertThrows(IllegalArgumentException::class.java) { service.parseEffort(effort, SocraticState.HINT_L1) }
        effort.put("sincere", false).put("hintText", "答案为 42")
        assertEquals("", service.parseEffort(effort, SocraticState.HINT_L1).hintText)
        effort.put("sincere", true)
        for (hint in listOf("The answer is 42 ___", "推导完整", "甲".repeat(1500) + "___")) {
            effort.put("hintText", hint)
            assertThrows(IllegalArgumentException::class.java) { service.parseEffort(effort, SocraticState.HINT_L3) }
        }
        effort.put("hintText", "先求 ___ 再比较")
        assertTrue(service.parseEffort(effort, SocraticState.HINT_L3).sincere)
    }

    @Test
    fun feynmanPassRequiresRealCardFieldsAndFailureRequiresAProbe() {
        val service = SocraticAiService()
        val response = JSONObject().put("clearEnough", false)
        assertThrows(IllegalArgumentException::class.java) { service.parseFeynman(response) }
        response.put("probeQuestion", "为何如此？")
        assertEquals("为何如此？", service.parseFeynman(response).probeQuestion)
        response.put("clearEnough", true).put("ahaMoment", "找到关键变量").put("polishedArticulation", "变量影响速度")
        assertThrows(IllegalArgumentException::class.java) { service.parseFeynman(response) }
        response.put("tomorrowTeaser", "再".repeat(501))
        assertThrows(IllegalArgumentException::class.java) { service.parseFeynman(response) }
        response.put("tomorrowTeaser", "如果速度不变呢？")
        assertEquals("如果速度不变呢？", service.parseFeynman(response).tomorrowTeaser)
    }

    @Test
    fun receiptCannotSettleWithoutAValidAmountAndBudgetDecision() {
        val service = SocraticAiService()
        val response = JSONObject().put("verified", true).put("verdictMessage", "已识别")
            .put("extractedAmountYuan", 42.5)
        assertThrows(IllegalArgumentException::class.java) { service.parseReceipt(response) }
        response.put("withinBudget", false)
        assertFalse(service.parseReceipt(response).withinBudget)
        for (amount in listOf(0, -2, "NaN")) {
            response.put("extractedAmountYuan", amount)
            assertThrows(IllegalArgumentException::class.java) { service.parseReceipt(response) }
        }
    }
}
