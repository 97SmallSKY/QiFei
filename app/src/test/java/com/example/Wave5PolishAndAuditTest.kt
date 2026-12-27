package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.WebPageExtractor
import com.example.domain.*
import com.example.ui.components.DampCleansingValveBanner
import com.example.ui.screens.*
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class Wave5PolishAndAuditTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = LocalGuestQiFeiRepository(context)
    private val model = lazy { QiFeiViewModel(context, "游客", repo) }

    @Before
    fun start() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun stop() {
        if (model.isInitialized()) model.value.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun violationCaptureAndDebtPaymentDestroyThePhotoOnRecovery() = runBlocking {
        val vm = model.value
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        val id = repo.createHabit(HabitRule(title = "复盘", penaltyPoints = 25)).getOrThrow()
        vm.recordHonestSlip(repo.observeHabits().first().single { it.id == id })
        withTimeout(5000) { vm.feedback.first { it.bannerMessage?.contains("已记账") == true } }
        val damp = requireNotNull(repo.observeProfile().first())
        assertEquals(55, damp.ruleScore)
        assertEquals(ThemeState.DAMP_DARK, damp.resolvedThemeState())
        assertEquals(BackgroundPolicy.FRONT_CAMERA_SNAP, damp.resolvedBackgroundPolicy())
        val input = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        vm.onLocalSelfieCaptured(input)
        withTimeout(5000) { vm.feedback.first { it.snapVersion == 1 } }
        val sandbox = File(context.filesDir, "qifei_private_sandbox")
        val encrypted = File(sandbox, "damp_snap.enc")
        assertTrue(encrypted.isFile)
        assertFalse(encrypted.readBytes().take(2) == listOf(0xff.toByte(), 0xd8.toByte()))
        requireNotNull(vm.privacySandbox.loadSnapBitmap()).recycle()
        val debt = repo.observeDebts().first().single()
        vm.logPhysicalDebtProgress(debt, debt.totalRequired())
        withTimeout(5000) { vm.feedback.first { it.bannerMessage?.contains("已驱散") == true } }
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        assertEquals(60, saved.profile?.ruleScore)
        assertEquals(ThemeState.SCHOLAR_PAPER, saved.profile?.resolvedThemeState())
        assertEquals(DebtStatus.REDEEMED, saved.debts.single().resolvedStatus())
        assertTrue(input.isRecycled)
        assertTrue(sandbox.listFiles().orEmpty().isEmpty())
        assertNull(vm.privacySandbox.loadSnapBitmap())
    }

    @Test
    fun webLimitsApplyToUnknownContentLengthAndNonText() {
        val html = "text/html; charset=utf-8".toMediaType()
        val payload = "<style>隐藏</style><p>思考</p>  <script>alert('a')</script>问题"
        assertEquals("思考 问题", WebPageExtractor.cleanedText(payload.toResponseBody(html)))
        val limit = WebPageExtractor.MAX_BYTES
        assertEquals(4000, WebPageExtractor.cleanedText("文".repeat(5000).toResponseBody(html)).length)
        assertEquals(4000, WebPageExtractor.cleanedText("a".repeat(limit.toInt()).toResponseBody(html)).length)
        val chunked = Buffer().write(ByteArray(limit.toInt() + 1)).asResponseBody(html)
        for (body in listOf(chunked, "photo".toResponseBody("image/jpeg".toMediaType()),
            "<script>空</script>".toResponseBody(html), ByteArray(limit.toInt() + 1).toResponseBody(html))) {
            assertThrows(IllegalArgumentException::class.java) { WebPageExtractor.cleanedText(body) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { WebPageExtractor.fetchCleanedText("file:///private") }
        }
    }

    @Test
    fun damagedJsonIsPreservedAndInvalidRowsCannotBreakLazyLists() = runBlocking {
        val file = File(context.filesDir, "damaged.json")
        file.writeText("{invalid")
        LocalGuestQiFeiRepository(file).ensureUserProfileInitialized("游客").getOrThrow()
        assertEquals("{invalid", File(context.filesDir, "damaged.json.damaged").readText())
        file.writeText("""{"cards":[null,{},{"id":"x","createdAtMs":9223372036854775807},{"id":"x"}],
            "debts":[{"id":"safe","baseAmount":0}]}""")
        val snapshot = LocalGuestQiFeiRepository(file).loadSnapshotForMigration()
        assertEquals("x", snapshot.cards.single().id)
        assertEquals(1, snapshot.debts.single().totalRequired())
    }

    @Test
    fun bothThemesKeepCoreActionsAndChartDescriptionsAccessible() = runComposeUiTest {
        var page by mutableIntStateOf(0)
        var requestedReview by mutableStateOf<String?>(null)
        val review = DelayedReviewItem(id = "quiz", topic = "反射", promptQuestion = "光线如何传播？")
        var theme by mutableStateOf(ThemeState.SCHOLAR_PAPER)
        val vm = model.value
        setContent {
            val profile = UserProfile(themeState = theme.name, ruleScore = if (theme == ThemeState.DAMP_DARK) 55 else 80)
            QiFeiTheme(themeState = theme) {
                when (page) {
                    0 -> SocraticStudioScreen(profile, emptyList(), emptyList(), emptyList(), false, "", null,
                        vm::toggleMentorStyle, vm::startSocraticSession, vm::saveSessionDraft, vm::saveFeynmanDraft,
                        vm::requestNextSocraticHint, vm::downgradeSessionToBaseline, vm::dismissCircuitBreaker,
                        vm::enterFeynmanPolish, vm::submitFeynmanArticulation)
                    1 -> MultimodalVaultScreen(emptyList(), false, "", vm::ingestMultimodal, {}, vm::deleteClue,
                        onIngestImage = vm::ingestMultimodalImageUri)
                    2 -> ContractsAndPetScreen(profile, emptyList(), emptyList(), listOf(review), emptyList(),
                        null, null, null, false, vm::runEarlySleepBacktrack, vm::recordHabitSuccess, vm::recordHonestSlip,
                        vm::createHabitRule, vm::editHabitRule, vm::deleteHabitRule, vm::checkHabitCalibration,
                        vm::setHabitStatus, vm::auditSpendingReceiptUri, vm::createPhysicalDebt, vm::logPhysicalDebtProgress,
                        { _, _, _, _ -> }, vm::submitDelayedReviewResponse, vm::applyCalibrationCutScale,
                        vm::applyCalibrationShiftBaseline, vm::dismissCalibrationDialog,
                        requestedReviewId = requestedReview, onReviewOpened = { requestedReview = null })
                    3 -> CrystalArchiveScreen(profile, emptyList(), null, true, {}, vm::launchReforgeFromCard, { _, _ -> }, {})
                    else -> DampCleansingValveBanner(55, 60, BackgroundPolicy.FRONT_CAMERA_SNAP, true, false, {}, {}, {})
                }
            }
        }
        for (mode in ThemeState.entries) {
            theme = mode
            page = 0
            onNodeWithTag("mentor_style_toggle").assertHasClickAction()
            onNodeWithText("直接看答案", substring = true).assertDoesNotExist()
            page = 1
            onNodeWithTag("import_material").performClick()
            onNodeWithTag("vault_pick_image").assertHasClickAction().assertHeightIsAtLeast(48.dp)
            page = 2
            onNodeWithTag("contracts_list").performScrollToKey("waterline")
            onNodeWithContentDescription("安全线 60 分", substring = true).assertExists()
            page = 3
            onNodeWithTag("archive_list").performScrollToKey("activity")
            onNodeWithContentDescription("近 14 日笔记数量", substring = true).assertExists()
        }
        requestedReview = review.id
        page = 2
        onNodeWithText("光线如何传播？").assertExists()
        onNodeWithTag("review_answer_input").assertExists()
        onNodeWithText("稍后再答").performClick()
        waitForIdle()
        assertNull(requestedReview)
        page = 4
        onNodeWithContentDescription("低迷状态警示").assertExists()
        onNodeWithTag("capture_damp_selfie_button").assertDoesNotExist()
        onNodeWithTag("damp_expand").performClick()
        onNodeWithTag("capture_damp_selfie_button").assertHeightIsAtLeast(48.dp)
        onNodeWithTag("toggle_damp_bg_mode_button").assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun startingAndAbandoningReforgeCannotConsumeDueCard() = runBlocking {
        val vm = model.value
        withTimeout(5000) { vm.profileState.first { it is DataState.Success && it.data != null } }
        repo.createCard(CrystallizationCard(title = "数列", unripeFruit = true, nextReforgeEpochMs = 1)).getOrThrow()
        val original = repo.observeCards().first().single()
        vm.launchReforgeFromCard(original)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage?.contains("LOCKED") == true } }
        val session = repo.observeSessions().first().single()
        assertEquals(SocraticState.LOCKED, session.resolvedState())
        assertEquals("card:${original.id}", session.linkedClueId)
        vm.abandonSocraticSession(session)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage?.contains("已退堂") == true } }
        assertEquals(original, repo.observeCards().first().single())
    }

    @Test
    fun guestCancellationPropagatesAndStaleThemeDoesNotEraseSnap() = runBlocking {
        val file = File(context.filesDir, "partial.json")
        file.writeText("""{"profile":{"ruleScore":54,"themeState":"SCHOLAR_PAPER"}}""")
        val local = LocalGuestQiFeiRepository(file)
        val profile = requireNotNull(local.loadSnapshotForMigration().profile)
        assertEquals(ThemeState.DAMP_DARK, profile.resolvedThemeState())
        assertEquals(DanmakuLevel.MOCKERY_LEVEL_1, profile.resolvedDanmakuLevel())
        var returned = false
        val job = launch {
            cancel()
            local.createCard(CrystallizationCard(title = "不应写入"))
            returned = true
        }
        job.join()
        assertFalse(returned)
        assertTrue(LocalGuestQiFeiRepository(file).loadSnapshotForMigration().cards.isEmpty())
    }
}
