package com.example

import android.Manifest
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.domain.HabitRule
import com.example.domain.MultimodalClue
import com.example.domain.MultimodalSourceType
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.ThemeState
import com.example.ui.screens.ContractsAndPetScreen
import com.example.ui.screens.MultimodalVaultScreen
import com.example.ui.screens.SocraticStudioScreen
import com.example.ui.theme.LocalQiFeiColors
import com.example.ui.theme.QiFeiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class ScreenRecoveryTest {
    @Composable
    private fun Studio(
        session: SocraticSession,
        busy: Boolean = false,
        clues: List<MultimodalClue> = emptyList(),
        resume: (SocraticSession) -> Unit = {},
        hint: (String, String) -> Unit = { _, _ -> }
    ) {
        QiFeiTheme {
            SocraticStudioScreen(
                profile = null, sessions = listOf(session), clues = clues, cards = emptyList(),
                aiBusy = busy, busyMessage = "", circuitBreakerDialog = null, onToggleMentorStyle = {},
                onStartSession = { _, _, _, _ -> }, onSaveDraft = { _, _, _ -> }, onSaveFeynmanDraft = { _, _ -> },
                onRequestHint = { _, draft, stuck, _, _ -> hint(draft, stuck) },
                onDowngradeBaseline = {}, onDismissCircuitBreaker = {}, onEnterFeynman = { _, _, _ -> },
                onSubmitFeynman = { _, _, _ -> }, onResumeAssessment = resume
            )
        }
    }

    @Test
    fun olderLongQuestionsKeepTheirEndingAndLockedHintsStayHidden() = runComposeUiTest {
        val question = "观察变量的变化，".repeat(26) + "最后应比较哪两个量？"
        val clue = MultimodalClue(id = "source", questionPrompt = question, anchorRef = "私有位置")
        val session = SocraticSession(id = "practice", promptTitle = question.take(200), linkedClueId = clue.id,
            hintL1 = "未解锁的反问", hintL2 = "未解锁的类比", hintL3 = "未解锁的骨架")
        var title by mutableStateOf(session.promptTitle)
        setContent { Studio(session.copy(promptTitle = title), clues = listOf(clue)) }
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        onNode(heading and hasText(question)).assertExists()
        onNodeWithText("私有位置", substring = true).assertDoesNotExist()
        onNodeWithText("未解锁的", substring = true).assertDoesNotExist()
        title = "我想另问一个问题"
        onNode(heading and hasText(title)).assertExists()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_practice").assertTextEquals(title)
        onNodeWithText(question).assertDoesNotExist()
    }

    @Test
    fun pendingWebReplyOffersOneTapPasteInsteadOfResettingTheAssessment() = runComposeUiTest {
        val waiting = SocraticSession(id = "waiting", promptTitle = "标题", state = "ASSESSING_EFFORT")
        var opened: SocraticSession? = null
        setContent {
            QiFeiTheme {
                SocraticStudioScreen(null, listOf(waiting), emptyList(), emptyList(), false, "", null,
                    {}, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _, _, _, _ -> }, {}, {},
                    { _, _, _ -> }, { _, _, _ -> }, pendingWebSessionId = waiting.id, onResumeWebReply = { opened = it })
            }
        }
        onNodeWithTag("resume_assessment_button").assertDoesNotExist()
        onNodeWithTag("resume_web_reply").performClick()
        assertEquals(waiting, opened)
    }

    @Test
    fun interruptedAssessmentRequiresAnExplicitRecoveryRequest() = runComposeUiTest {
        var busy by mutableStateOf(true)
        val session = SocraticSession(id = "effort", state = SocraticState.ASSESSING_EFFORT.name)
        val requests = mutableListOf<SocraticSession>()
        setContent { Studio(session, busy, resume = { requests += it }) }
        onNodeWithTag("resume_assessment_button").assertDoesNotExist()
        busy = false
        onNodeWithTag("resume_assessment_button").assertHeightIsAtLeast(48.dp)
        assertTrue(requests.isEmpty())
        onNodeWithTag("request_hint_button").assertDoesNotExist()
        onNodeWithTag("enter_feynman_button").assertIsNotEnabled()
        onNodeWithTag("resume_assessment_button").performScrollTo().performClick()
        assertEquals(listOf(session), requests)
    }

    @Test
    fun enteringFeynmanNeedsAnActualDraftEvenWhenTheStuckPointMeetsTheEffortThreshold() = runComposeUiTest {
        val session = SocraticSession(id = "effort", stuckPoint = "我还没有想明白为什么两个例子都不满足边界条件。")
        setContent { Studio(session) }
        onNodeWithTag("request_hint_button").assertIsEnabled()
        onNodeWithText("复述前，请在草稿板写满 8 字。", substring = true).assertExists()
        onNodeWithTag("enter_feynman_button").assertIsNotEnabled()
        onNodeWithTag("socratic_draft_input").performTextReplacement("我先试了最小值")
        onNodeWithTag("enter_feynman_button").assertIsNotEnabled()
        onNodeWithTag("socratic_draft_input").performTextReplacement("我先试了最小值和最大值")
        onNodeWithTag("enter_feynman_button").assertIsEnabled()
    }

    @Test
    fun restoredWorkspaceKeepsSecondsWrittenAfterTheUiSnapshot() = runComposeUiTest {
        val session = SocraticSession(id = "active", draftText = "保留原文")
        var localSeconds = 23
        val restoration = StateRestorationTester(this)
        restoration.setContent {
            QiFeiTheme {
                SocraticStudioScreen(null, listOf(session), emptyList(), emptyList(), false, "", null,
                    {}, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _, _, _, _ -> }, {}, {},
                    { _, _, _ -> }, { _, _, _ -> }, loadFocusSeconds = { localSeconds })
            }
        }
        onNodeWithText("00:23").assertExists()
        localSeconds = 137
        restoration.emulateSaveAndRestore()
        onNodeWithText("02:17").assertExists()
        onNodeWithTag("socratic_draft_input").assertTextContains("保留原文")
    }

    @Test
    fun restoringThirdHintDialogKeepsDraftAndExplainsSevenDayReforge() = runComposeUiTest {
        val session = SocraticSession(id = "retry", linkedClueId = "card:first", state = SocraticState.HINT_L2.name)
        val draft = "我先从三个小例子检查归纳关系，但无法排除反例。"
        val submissions = mutableListOf<Pair<String, String>>()
        val restoration = StateRestorationTester(this)
        restoration.setContent { Studio(session, hint = { text, stuck -> submissions += text to stuck }) }
        onNodeWithTag("socratic_draft_input").performTextReplacement(draft)
        onNodeWithTag("socratic_stuck_input").performTextReplacement("没有归纳起点")
        onNodeWithTag("request_hint_button").performClick()
        restoration.emulateSaveAndRestore()
        onNodeWithText("7 天后换题重练", substring = true).assertExists()
        assertTrue(submissions.isEmpty())
        onNodeWithText("记为待重练并申请 L3").performClick()
        assertEquals(listOf(draft to "没有归纳起点"), submissions)
    }

    @Test
    fun activeVoiceRecordingBlocksSubmissionAndRespectsTheSavedDraftLimit() = runComposeUiTest {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val session = SocraticSession(id = "voice", state = SocraticState.FEYNMAN_POLISH.name)
        setContent { Studio(session) }
        val submit = onNodeWithTag("submit_feynman_button")
        submit.assertIsNotEnabled()
        onNodeWithTag("feynman_input").performTextReplacement("推".repeat(4001))
        onNodeWithTag("feynman_input").assertTextContains("推".repeat(4000))
        onNodeWithTag("feynman_input").performTextReplacement("把两个子问题分开计算，再减去重复部分。")
        submit.assertIsEnabled()
        onNodeWithTag("feynman_voice_button").performScrollTo().performClick()
        onNodeWithText("停止录音").assertExists()
        submit.assertIsNotEnabled()
        onNodeWithTag("feynman_voice_button").performClick()
        submit.assertIsEnabled()
    }

    @Test
    fun switchingToVoiceDoesNotSubmitAnInvisibleAnchor() = runComposeUiTest {
        var submitted: String? = null
        setContent {
            QiFeiTheme {
                MultimodalVaultScreen(
                    emptyList(), false, "", { type, _, anchor, _ ->
                        assertEquals(MultimodalSourceType.AUDIO_VOICE, type)
                        submitted = anchor
                    }, {}, {}
                )
            }
        }
        onNodeWithTag("import_material").performClick()
        onNodeWithTag("multimodal_anchor_input").performTextReplacement("其他材料的私有定位词")
        onNodeWithText("语音口述").performScrollTo().performClick()
        onNodeWithTag("multimodal_anchor_input").assertDoesNotExist()
        onNodeWithTag("multimodal_raw_input").performTextReplacement("新的口述备注")
        onNodeWithTag("multimodal_ingest_button").performScrollTo().performClick()
        assertEquals("", submitted)
        onNodeWithTag("import_material").performClick()
        onNodeWithText("文字").performScrollTo().performClick()
        onNodeWithTag("multimodal_anchor_input").assertTextContains("其他材料的私有定位词")
    }

    @Test
    fun contractFormsSurviveRecreationAndInvalidBudgetsCannotLaunchThePicker() = runComposeUiTest {
        val habit = HabitRule(id = "sleep", title = "放下手机", targetDesc = "关灯休息")
        val saved = mutableListOf<Pair<String, String>>()
        val restoration = StateRestorationTester(this)
        restoration.setContent {
            QiFeiTheme {
                ContractsAndPetScreen(
                    profile = null, habits = listOf(habit), debts = emptyList(), reviews = emptyList(), ledger = emptyList(),
                    lastSleepAudit = null, lastReceiptAudit = null, calibrationDialog = null, aiBusy = false,
                    onRunEarlySleepAudit = {}, onRecordHabitSuccess = {}, onRecordHonestSlip = {},
                    onCreateHabit = { _, _, _, _, _, _, _, _, _, _, _, _ -> },
                    onEditHabit = { original, title, _, _, _, _, _, _, _, _ -> saved += original.id to title },
                    onDeleteHabit = {}, onCheckHabitCalibration = {}, onSetHabitStatus = { _, _ -> },
                    onAuditSpendingUri = { _, _, _ -> }, onCreateDebt = { _, _ -> }, onLogDebtProgress = { _, _ -> },
                    onCreateDelayedReview = { _, _, _, _ -> }, onSubmitReviewAnswer = { _, _, _ -> },
                    onApplyCutScale = { _, _ -> }, onApplyShiftBaseline = { _, _, _ -> }, onDismissCalibration = {}
                )
            }
        }
        val list = onNodeWithTag("contracts_list")
        list.performScrollToKey("habit_sleep")
        onNodeWithTag("habit_menu_sleep").performClick()
        onNodeWithTag("edit_habit_sleep").performClick()
        onNodeWithTag("habit_title_input").performTextReplacement("睡前读书")
        restoration.emulateSaveAndRestore()
        onNodeWithTag("habit_title_input").assertTextContains("睡前读书")
        onNodeWithTag("save_habit_button").performClick()
        assertEquals(listOf("sleep" to "睡前读书"), saved)

        list.performScrollToKey("tools")
        onNodeWithTag("tool_REVIEW").performClick()
        onNodeWithTag("add_delayed_review_button").performClick()
        onNodeWithText("6 小时后").performScrollTo().performClick()
        onNodeWithTag("review_topic_input").performTextReplacement("几何")
        restoration.emulateSaveAndRestore()
        onNodeWithTag("review_topic_input").assertTextContains("几何")
        onNodeWithText("6 小时后").assertIsSelected()
        onNodeWithText("取消").performClick()

        onNodeWithTag("close_tool").performClick()
        list.performScrollToKey("tools")
        onNodeWithTag("tool_EXERCISE").performClick()
        onNodeWithTag("create_debt_button").performClick()
        onNodeWithText("平板支撑").performScrollTo().performClick()
        onNodeWithTag("debt_amount_input").performTextReplacement("48")
        restoration.emulateSaveAndRestore()
        onNodeWithText("平板支撑").assertIsSelected()
        onNodeWithTag("debt_amount_input").assertTextContains("48")
        onNodeWithText("取消").performClick()

        onNodeWithTag("close_tool").performClick()
        list.performScrollToKey("tools")
        onNodeWithTag("tool_RECEIPT").performClick()
        val amount = onNodeWithTag("receipt_budget_input")
        for (input in listOf("", "9", "100001")) {
            amount.performTextReplacement(input)
            onNodeWithTag("pick_budget_receipt_button").assertIsNotEnabled()
            onNodeWithTag("pick_transfer_receipt_button").assertIsEnabled()
        }
        amount.performTextReplacement("100000")
        onNodeWithTag("pick_budget_receipt_button").assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTypeKeepsPracticeControlsReadableOnCompactAndWideScreens() = runComposeUiTest {
        var width by mutableStateOf(280.dp)
        setContent {
            val enlarged = Density(LocalDensity.current.density, fontScale = 1.7f)
            CompositionLocalProvider(LocalDensity provides enlarged) {
                Box(Modifier.width(width)) { Studio(SocraticSession(id = "large-type", promptTitle = "验证边界")) }
            }
        }
        for (size in listOf(280.dp, 760.dp)) {
            width = size
            onNodeWithTag("studio_list").assertWidthIsEqualTo(size)
            for (text in listOf("验证边界", "要一点提示", "想通了，去复述", "严格点评")) {
                val results = mutableListOf<TextLayoutResult>()
                onNodeWithText(text, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                val layout = results.single()
                // 语义树中的段落宽度包含行尾未使用的空间。按实际文字边界检查截断。
                assertTrue("$size $text", !layout.didOverflowHeight)
                assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
                for (line in 0 until layout.lineCount) {
                    assertTrue("$size $text", !layout.isLineEllipsized(line))
                    assertTrue("$size $text", layout.getLineLeft(line) >= 0)
                    assertTrue("$size $text", layout.getLineRight(line) <= layout.size.width)
                }
            }
        }
    }

    @Test
    fun bothThemesKeepButtonAndStatusTextReadable() = runComposeUiTest {
        val measured = mutableSetOf<ThemeState>()
        setContent {
            for (mode in ThemeState.entries) QiFeiTheme(mode) {
                val colors = MaterialTheme.colorScheme
                val accent = LocalQiFeiColors.current
                for ((ink, paper) in listOf(
                    colors.onPrimary to colors.primary,
                    colors.primary to colors.surface,
                    colors.primary to colors.primaryContainer,
                    accent.sealAccent to accent.sealContainer,
                    accent.jadePositive to accent.jadeContainer
                )) {
                    val light = maxOf(ink.luminance(), paper.luminance())
                    val dark = minOf(ink.luminance(), paper.luminance())
                    assertTrue("$mode $ink on $paper", (light + 0.05f) / (dark + 0.05f) >= 4.5f)
                }
                measured += mode
            }
        }
        waitForIdle()
        assertEquals(ThemeState.entries.toSet(), measured)
    }
}
