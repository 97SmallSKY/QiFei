package com.example

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.QiFeiDataSource
import com.example.domain.BackgroundPolicy
import com.example.domain.DanmakuLevel
import com.example.domain.DifficultyTrack
import com.example.domain.EffortGateResult
import com.example.domain.LedgerSourceModule
import com.example.domain.MultimodalClue
import com.example.domain.SocraticSession
import com.example.domain.SocraticStarterPrompts
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.ThemeState
import com.example.ui.screens.SocraticStudioScreen
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class Wave2SocraticExperienceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = LocalGuestQiFeiRepository(context)
    private val viewModel = lazy { QiFeiViewModel(context, "游客", repository) }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        if (viewModel.isInitialized()) viewModel.value.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun emptyAndRepeatedRequestsNeverQualifyButReasoningWithADoubtDoes() {
        for (text in listOf(" \n ", "不会", "不 知 道", "IDK", "不会，不知道？求答案！".repeat(2))) {
            val progress = SocraticStateEngine.effortDraftProgress(text, "", DifficultyTrack.REGULAR)
            assertTrue(text, progress.isPerfunctory)
            assertFalse(progress.ready)
            assertTrue(SocraticStateEngine.preCheckDraftEffort(text, "", DifficultyTrack.REGULAR) is EffortGateResult.RejectedLocally)
        }
        val reasoning = SocraticStateEngine.effortDraftProgress(
            "我把路径分成两段，但不知道交界点有没有重复计算", "边界条件", DifficultyTrack.REGULAR
        )
        assertFalse(reasoning.isPerfunctory)
        assertTrue(reasoning.ready)
    }

    @Test
    fun everyStudioDomainOffersDistinctOpenQuestions() {
        val prompts = SocraticStarterPrompts.byDomain
        assertEquals(listOf("深度思考", "反思与破局", "算法与系统", "语言与表达", "经济学与决策", "哲思与写作"), prompts.keys.toList())
        val all = prompts.values.flatten()
        assertEquals(all.size, all.distinct().size)
        prompts.forEach { (domain, questions) ->
            assertTrue(domain, questions.size in 2..3)
            questions.forEach { question ->
                assertTrue(question, question.length in 12..200 && question.endsWith("？"))
                val reflectiveChoice = domain == "反思与破局" && "，是" in question && "，还是" in question
                assertTrue(question, reflectiveChoice || listOf("怎样", "如何", "为什么", "哪些", "什么").any { it in question })
                assertFalse(question, listOf("答案", "解法", "提示", "解析").any { it in question })
            }
        }
    }

    @Test
    fun focusTimeRoundsUpCapsAtTenHoursAndOnlySuccessfulSessionsGetDefaults() {
        assertEquals(1, QiFeiViewModel.focusMinutes(1, DifficultyTrack.REGULAR))
        assertEquals(1, QiFeiViewModel.focusMinutes(60, DifficultyTrack.BASELINE))
        assertEquals(2, QiFeiViewModel.focusMinutes(61, DifficultyTrack.REGULAR))
        assertEquals(600, QiFeiViewModel.focusMinutes(36_001, DifficultyTrack.BASELINE))
        assertEquals(15, QiFeiViewModel.focusMinutes(0, DifficultyTrack.REGULAR))
        assertEquals(5, QiFeiViewModel.focusMinutes(-1, DifficultyTrack.BASELINE))
        assertEquals(0, QiFeiViewModel.focusMinutes(0))
    }

    @Test
    fun draftAndStuckPointShareOneEffortThresholdWithoutWhitespace() {
        for ((track, minimum) in listOf(DifficultyTrack.REGULAR to 15, DifficultyTrack.BASELINE to 8)) {
            val draft = " 我先\n检验 "
            val stuck = "边界是否会重复计入总数".take(minimum - 4)
            val short = SocraticStateEngine.effortDraftProgress(draft, stuck.dropLast(1), track)
            assertEquals(minimum - 1, short.currentChars)
            assertEquals(minimum, short.minChars)
            assertFalse(short.ready)
            val enough = SocraticStateEngine.effortDraftProgress(draft, stuck, track)
            assertEquals(minimum, enough.currentChars)
            assertFalse(enough.isPerfunctory)
            assertTrue(enough.ready)
            assertEquals(EffortGateResult.ReadyForAiAssessment, SocraticStateEngine.preCheckDraftEffort(draft, stuck, track))
        }
    }

    @Test
    fun abandoningRecordsRealTimeAndPenaltyWithoutAwardingACrystal() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.applyRuleScoreChange(
            currentProfile = requireNotNull(repository.observeProfile().first()),
            delta = -18, reason = "准备 62 分的规则分档案", evidenceSummary = "",
            sourceModule = LedgerSourceModule.MANUAL_PLEDGE, addedThinkMinutes = 7
        ).getOrThrow()
        repository.createSession(SocraticSession(promptTitle = "怎样验证边界？", draftText = "检验最小输入")).getOrThrow()
        val session = repository.observeSessions().first().single()
        val vm = viewModel.value
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.abandonSocraticSession(session, 61)
        withTimeout(5_000) { vm.feedback.first { it.bannerMessage != null || it.errorMessage != null } }

        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        val done = saved.sessions.single()
        assertEquals(SocraticState.COMPLETED, done.resolvedState())
        assertTrue(done.unripeFruit)
        assertEquals(2, done.durationMinutes)
        assertEquals("检验最小输入", done.draftText)
        assertTrue(saved.cards.isEmpty())
        val entry = saved.ledger.single { it.sourceModule == LedgerSourceModule.SOCRATIC.name }
        assertEquals(-3, entry.delta)
        assertEquals(62, entry.scoreBefore)
        assertEquals(59, entry.scoreAfter)
        val profile = requireNotNull(saved.profile)
        assertEquals(59, profile.ruleScore)
        assertEquals(9, profile.totalThinkMinutes)
        assertEquals(0, profile.totalEpiphanies)
        assertEquals(ThemeState.DAMP_DARK, profile.resolvedThemeState())
        assertEquals(BackgroundPolicy.FRONT_CAMERA_SNAP, profile.resolvedBackgroundPolicy())
        assertEquals(DanmakuLevel.MOCKERY_LEVEL_1, profile.resolvedDanmakuLevel())
        assertEquals(59, profile.petHealth)
        assertEquals(2, profile.petLazyStreak)
    }

    @Composable
    private fun Studio(
        sessions: List<SocraticSession>,
        clues: List<MultimodalClue> = emptyList(),
        onStart: (String, String, DifficultyTrack, String) -> Unit = { _, _, _, _ -> },
        onSaveDraft: (SocraticSession, String, String) -> Unit = { _, _, _ -> },
        onSubmit: (SocraticSession, String, ByteArray?, Int) -> Unit = { _, _, _, _ -> },
        onAbandon: (SocraticSession, Int) -> Unit = { _, _ -> },
        circuitMessage: String? = null,
        onDowngrade: (SocraticSession) -> Unit = {}
    ) {
        QiFeiTheme {
            SocraticStudioScreen(
                profile = null, sessions = sessions, clues = clues, cards = emptyList(),
                aiBusy = false, busyMessage = "", circuitBreakerDialog = circuitMessage,
                onToggleMentorStyle = {}, onStartSession = onStart,
                onSaveDraft = onSaveDraft, onSaveFeynmanDraft = { _, _ -> },
                onRequestHint = { _, _, _, _, _ -> }, onDowngradeBaseline = onDowngrade,
                onDismissCircuitBreaker = {}, onEnterFeynman = { _, _, _ -> },
                onSubmitFeynman = { _, _, _ -> }, onSubmitFeynmanWithFocus = onSubmit,
                onAbandonSession = onAbandon
            )
        }
    }

    @Test
    fun fiveStepsDistinguishCompletedCurrentAndLockedWithoutAnAnswerOrSkip() = runComposeUiTest {
        var session by mutableStateOf(SocraticSession(id = "steps", promptTitle = "如何验证反例？"))
        setContent { Studio(listOf(session)) }
        val stages = listOf(
            SocraticState.LOCKED, SocraticState.HINT_L1, SocraticState.HINT_L2,
            SocraticState.HINT_L3, SocraticState.FEYNMAN_POLISH
        )
        val labels = listOf("独立思考", "轻提示", "举个例子", "补全思路", "复述整理")
        stages.forEachIndexed { current, state ->
            session = session.copy(state = state.name)
            labels.forEachIndexed { index, label ->
                val status = when {
                    index < current -> "已完成"
                    index == current -> "进行中"
                    else -> "未解锁"
                }
                onNodeWithContentDescription(label).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, status))
            }
            onNodeWithText("直接看答案", substring = true).assertDoesNotExist()
            onNodeWithText("跳过", substring = true).assertDoesNotExist()
        }
        session = session.copy(state = SocraticState.ASSESSING_EFFORT.name, hintL1 = "第一次反问")
        onNodeWithContentDescription("轻提示").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "校验中"))
        onNodeWithTag("request_hint_button").assertDoesNotExist()
    }

    @Test
    fun selectingAStuckPointPreservesWritingAndUpdatesTheHintGate() = runComposeUiTest {
        val session = SocraticSession(id = "draft", stuckPoint = "少算一次")
        setContent { Studio(listOf(session)) }
        onNodeWithTag("request_hint_button").assertIsNotEnabled()
        onNodeWithText("还差 11 字").assertExists()
        onNodeWithText("概念边界不清").performScrollTo().performClick()
        onNodeWithTag("socratic_stuck_input").assertTextContains("少算一次、概念边界不清")
        onNodeWithText("概念边界不清").assertIsNotEnabled()
        onNodeWithText("11 / 15 字").assertExists()
        onNodeWithTag("socratic_draft_input").performTextReplacement("从头计算")
        onNodeWithText("15 / 15 字").assertExists()
        onNodeWithTag("request_hint_button").assertIsEnabled()
        onNodeWithText("直接看答案", substring = true).assertDoesNotExist()
    }

    @Test
    fun thirdHintHighlightsBothBlankFormatsWithoutFillingThemIn() = runComposeUiTest {
        val skeleton = "先检验 ___，然后用【___】说明理由。"
        var session by mutableStateOf(SocraticSession(id = "blanks", hintL3 = skeleton))
        setContent { Studio(listOf(session)) }
        onNodeWithText(skeleton).assertDoesNotExist()
        session = session.copy(state = SocraticState.HINT_L3.name)
        val text = onNodeWithText(skeleton).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(listOf("___", "【___】"), text.spanStyles.map { text.text.substring(it.start, it.end) })
        onNodeWithText("回到草稿板", substring = true).assertExists()
        onNodeWithTag("request_hint_button").assertDoesNotExist()
        onNodeWithText("直接看答案", substring = true).assertDoesNotExist()
    }

    @Test
    fun switchingDomainChangesSuggestionsAndTappingOnlyFillsTheTitle() = runComposeUiTest {
        var started: Pair<String, String>? = null
        setContent { Studio(emptyList(), onStart = { domain, title, _, _ -> started = domain to title }) }
        val first = SocraticStarterPrompts.byDomain.getValue("深度思考").first()
        onNodeWithText(first).assertExists()
        onNodeWithTag("domain_menu").performClick()
        onNodeWithText("算法与系统").performClick()
        onNodeWithText(first).assertDoesNotExist()
        val chosen = SocraticStarterPrompts.byDomain.getValue("算法与系统").first()
        onNodeWithText(chosen).performScrollTo().performClick()
        onNodeWithTag("challenge_prompt_input").assertTextContains(chosen)
        assertEquals(null, started)
        onNodeWithTag("start_socratic_session_button").performScrollTo().performClick()
        assertEquals("算法与系统" to chosen, started)
    }

    @Test
    fun switchingAndOpeningTheComposerRetainDraftsAcrossRepositoryReordering() = runComposeUiTest {
        val first = SocraticSession(id = "first", promptTitle = "第一题")
        val second = SocraticSession(id = "second", promptTitle = "第二题", draftText = "原有草稿")
        var sessions by mutableStateOf(listOf(first, second))
        val saves = mutableListOf<Triple<String, String, String>>()
        setContent {
            Studio(sessions, onSaveDraft = { session, draft, stuck -> saves += Triple(session.id, draft, stuck) })
        }
        onNodeWithTag("socratic_draft_input").performTextReplacement("第一题的推理")
        onNodeWithText("反例推不出来").performScrollTo().performClick()
        onNodeWithTag("socratic_stuck_input").assertTextContains("反例推不出来")
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_second").performClick()
        onNodeWithTag("socratic_draft_input").assertTextContains("原有草稿")
        assertEquals(Triple("first", "第一题的推理", "反例推不出来"), saves.last())
        onNodeWithTag("socratic_draft_input").performTextReplacement("第二题的推理")
        sessions = listOf(second, first)
        waitForIdle()
        sessions = listOf(first, second)
        onNodeWithTag("socratic_draft_input").assertTextContains("第二题的推理")
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("新建练习").performClick()
        onNodeWithTag("challenge_prompt_input").assertExists()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_first").performClick()
        onNodeWithTag("socratic_draft_input").assertTextContains("第一题的推理")
        onNodeWithTag("socratic_stuck_input").assertTextContains("反例推不出来")
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_second").performClick()
        onNodeWithTag("socratic_draft_input").assertTextContains("第二题的推理")
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("新建练习").performClick()
        sessions = listOf(SocraticSession(id = "third", promptTitle = "第三题", draftText = "新立题"), first, second)
        onNodeWithTag("socratic_draft_input").assertTextContains("新立题")
    }

    @Test
    fun coldStartRestoresSelectedTopicAndExactLocalSecondsByAccount() = runBlocking {
        val local = LocalPrivacySandbox(context)
        local.saveSessionFocusSeconds("picked", 137)
        local.saveLastActiveSessionId("picked")
        val reopened = LocalPrivacySandbox(context)
        assertEquals(137, reopened.getSessionFocusSeconds("picked"))
        assertEquals(0, reopened.sessionFocusSeconds("other").first())
        val another = LocalPrivacySandbox(context, "other")
        assertEquals(null, another.lastActiveSessionId().first())
        assertEquals(0, another.getSessionFocusSeconds("picked"))
        val selected = reopened.lastActiveSessionId().first()
        val open = listOf(SocraticSession(id = "newer", promptTitle = "新题目"),
            SocraticSession(id = "picked", promptTitle = "选中的题目", draftText = "旧草稿", durationMinutes = 7))
        val vm = viewModel.value
        runComposeUiTest {
            setContent {
                QiFeiTheme {
                    SocraticStudioScreen(null, open, emptyList(), emptyList(), false, "", null,
                        {}, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _, _, _, _ -> }, {}, {},
                        { _, _, _ -> }, { _, _, _ -> }, lastSessionId = selected,
                        loadFocusSeconds = { vm.sessionFocusSeconds(it).first() },
                        onFocusSaved = vm::saveSessionFocusSeconds)
                }
            }
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("02:17").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("选中的题目").assertExists()
            onNodeWithTag("socratic_draft_input").assertTextContains("旧草稿")
            ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
            onNodeWithTag("focus_timer").performClick()
            onNodeWithText("02:21").assertExists()
        }
        withTimeout(5000) { reopened.sessionFocusSeconds("picked").first { it == 141 } }
        reopened.saveLastActiveSessionId(null)
        assertEquals(null, reopened.lastActiveSessionId().first())
    }

    @Test
    fun secondsAreLocalUntilASyncPointAndFinishingRemovesOnlyThatTimer() = runBlocking {
        repository.ensureUserProfileInitialized(null).getOrThrow()
        val id = repository.createSession(SocraticSession(draftText = "原样保留")).getOrThrow()
        val session = repository.observeSessions().first().single()
        val vm = viewModel.value
        vm.profileState.first { it is DataState.Success && it.data != null }
        val local = vm.privacySandbox
        local.saveLastActiveSessionId(id)
        local.saveSessionFocusSeconds("other", 53)
        vm.saveSessionFocusSeconds(session, 179, false)
        withTimeout(5000) { local.sessionFocusSeconds(id).first { it == 179 } }
        assertEquals(1, repository.observeSessions().first().single().durationMinutes)
        vm.saveSessionFocusSeconds(session, 179, true)
        withTimeout(5000) { repository.observeSessions().first { it.single().durationMinutes == 2 } }
        vm.saveSessionFocusSeconds(session, 40_000, true)
        val saved = withTimeout(5000) { repository.observeSessions().first { it.single().durationMinutes == 600 }.single() }
        assertEquals("原样保留", saved.draftText)
        vm.abandonSocraticSession(saved, 40_000)
        withTimeout(5000) { vm.feedback.first { it.bannerMessage?.contains("退堂") == true } }
        assertEquals(0, local.getSessionFocusSeconds(id))
        assertEquals(null, local.lastActiveSessionId().first())
        assertEquals(53, local.getSessionFocusSeconds("other"))
    }

    @Test
    fun cloudMinutesInitializeAnOngoingSessionButTheDefaultMinuteIsNotTimeSpent() = runComposeUiTest {
        setContent {
            Studio(listOf(SocraticSession(id = "cloud", durationMinutes = 13), SocraticSession(id = "new")))
        }
        onNodeWithText("13:00").assertExists()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_new").performClick()
        onNodeWithText("00:00").assertExists()
    }

    @Test
    fun delayedTimeUpdatesCannotShortenPersistedWorkOrRewriteUserContent() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        val id = repository.createSession(SocraticSession(promptTitle = "保留题目", draftText = "已有草稿",
            stuckPoint = "问题", hintL1 = "提示", state = "HINT_L1", durationMinutes = 3)).getOrThrow()
        val before = repository.observeSessions().first().single()
        repository.updateSession(id, mapOf("durationMinutes" to 17)).getOrThrow()
        repository.updateSession(id, mapOf("durationMinutes" to 8)).getOrThrow()
        val after = LocalGuestQiFeiRepository(context).observeSessions().first().single()
        assertEquals(before.copy(durationMinutes = 17, updatedAt = after.updatedAt), after)
    }

    @Test
    fun timerExcludesPausesAndOtherSessionsWhenSubmittingTheExplanation() = runComposeUiTest {
        val first = SocraticSession(id = "logic", promptTitle = "论证")
        val second = SocraticSession(id = "example", promptTitle = "举例")
        var sessions by mutableStateOf(listOf(first, second))
        var submitted: Pair<String, Int>? = null
        setContent {
            Studio(sessions, onSubmit = { session, _, _, seconds -> submitted = session.id to seconds })
        }
        onNodeWithContentDescription("暂停专注").assertExists()
        onNodeWithText("00:00").assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        onNodeWithTag("focus_timer").performClick()
        onNodeWithText("01:01").assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_example").performClick()
        onNodeWithText("00:00").assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_logic").performClick()
        onNodeWithText("01:01").assertExists()
        onNodeWithTag("focus_timer").performClick()
        waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_example").performClick()
        onNodeWithText("00:10").assertExists()
        sessions = listOf(first.copy(state = SocraticState.FEYNMAN_POLISH.name), second)
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_logic").performClick()
        onNodeWithText("01:05").assertExists()
        onNodeWithTag("feynman_input").performTextReplacement("我先对照两个例子，再检查推理能否反过来。")
        onNodeWithTag("submit_feynman_button").performScrollTo().performClick()
        assertEquals("logic" to 65, submitted)
    }

    @Test
    fun abandoningRequiresConfirmationAndOnlyEndsTheSelectedSession() = runComposeUiTest {
        val first = SocraticSession(id = "first", promptTitle = "第一题")
        val second = SocraticSession(id = "second", promptTitle = "第二题", state = SocraticState.HINT_L2.name)
        var sessions by mutableStateOf(listOf(first, second))
        val exits = mutableListOf<Pair<String, Int>>()
        setContent {
            Studio(sessions, onAbandon = { session, seconds ->
                exits += session.id to seconds
                sessions = listOf(first, session.copy(state = SocraticState.COMPLETED.name, unripeFruit = true))
            })
        }
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_second").performClick()
        waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(24))
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("放弃本题").performClick()
        onNodeWithText("不会透露答案", substring = true).assertExists()
        onNodeWithText("不生成笔记", substring = true).assertExists()
        onNodeWithText("扣 3 分", substring = true).assertExists()
        onNodeWithText("继续思考").performClick()
        assertTrue(exits.isEmpty())
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("放弃本题").performClick()
        onNodeWithText("确认放弃").performClick()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_second").assertDoesNotExist()
        assertEquals(listOf("second" to 24), exits)
        onNodeWithTag("session_first").assertExists()
        onNodeWithText("直接看答案", substring = true).assertDoesNotExist()
    }

    @Test
    fun timerTicksWhileVisibleAndRetainsBothSessionsAcrossTabs() = runComposeUiTest {
        val sessions = listOf(
            SocraticSession(id = "proof", promptTitle = "论证"),
            SocraticSession(id = "case", promptTitle = "举例")
        )
        var showStudio by mutableStateOf(true)
        setContent {
            val tabs = rememberSaveableStateHolder()
            if (showStudio) tabs.SaveableStateProvider("student") { Studio(sessions) }
        }
        onNodeWithText("00:00").assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(12))
        mainClock.advanceTimeBy(1_050)
        onNodeWithText("00:12").assertExists()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_case").performClick()
        onNodeWithText("00:00").assertExists()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        showStudio = false
        waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3))
        showStudio = true
        onNodeWithText("00:05").assertExists()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_proof").performClick()
        onNodeWithText("00:12").assertExists()
    }

    @Test
    fun lateCircuitBreakerOnlyDowngradesTheSessionThatRequestedTheHint() = runComposeUiTest {
        val first = SocraticSession(id = "source", promptTitle = "第一题", draftText = "我把两个子问题分开算，发现中间步骤重复计数。")
        val second = SocraticSession(id = "other", promptTitle = "第二题")
        var message by mutableStateOf<String?>(null)
        var downgraded = ""
        setContent {
            Studio(listOf(first, second), circuitMessage = message, onDowngrade = { downgraded = it.id })
        }
        onNodeWithTag("request_hint_button").performClick()
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_other").performClick()
        onNodeWithTag("socratic_draft_input").assertTextContains("")
        message = "同一层级已连续尝试三次。"
        onNodeWithText("切换快速模式").performClick()
        assertEquals("source", downgraded)
    }

    @Test
    fun privateSourceLocationIsHiddenUntilTheSecondHint() = runComposeUiTest {
        val clue = MultimodalClue(id = "lesson", anchorRef = "第六页第三段")
        var session by mutableStateOf(SocraticSession(id = "source", linkedClueId = clue.id))
        setContent { Studio(listOf(session), clues = listOf(clue)) }
        onNodeWithText(clue.anchorRef, substring = true).assertDoesNotExist()
        session = session.copy(state = SocraticState.HINT_L1.name, hintL1 = "反问")
        onNodeWithText(clue.anchorRef, substring = true).assertDoesNotExist()
        session = session.copy(state = SocraticState.ASSESSING_EFFORT.name)
        onNodeWithText(clue.anchorRef, substring = true).assertDoesNotExist()
        session = session.copy(state = SocraticState.HINT_L2.name, hintL2 = "类比")
        onNodeWithText(clue.anchorRef, substring = true).assertExists()
    }

    @Test
    fun leavingImmediatelyRecordsZeroMinutesAndACompletedSessionCannotBePenalizedAgain() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.createSession(SocraticSession(track = DifficultyTrack.BASELINE.name)).getOrThrow()
        val vm = viewModel.value
        vm.profileState.first { it is DataState.Success && it.data != null }
        vm.abandonSocraticSession(repository.observeSessions().first().single())
        withTimeout(5_000) { vm.feedback.first { it.bannerMessage != null || it.errorMessage != null } }
        val completed = repository.observeSessions().first().single()
        assertEquals(SocraticState.COMPLETED, completed.resolvedState())
        assertEquals(0, completed.durationMinutes)
        vm.abandonSocraticSession(completed, 120)
        val saved = repository.loadSnapshotForMigration()
        assertEquals(0, saved.profile?.totalThinkMinutes)
        assertEquals(-3, saved.ledger.single().delta)
        assertEquals(77, saved.profile?.ruleScore)
        assertTrue(saved.cards.isEmpty())
    }

    @Test
    fun aFailedSessionWriteDoesNotDeductPointsOrRecordTime() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.createSession(SocraticSession(draftText = "先比较两个例子")).getOrThrow()
        val original = repository.loadSnapshotForMigration()
        val storageFailure = object : QiFeiDataSource by repository {
            override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> =
                Result.failure(IOException("无法保存闭关"))
        }
        val vm = QiFeiViewModel(context, "游客", storageFailure)
        try {
            vm.profileState.first { it is DataState.Success && it.data != null }
            vm.abandonSocraticSession(original.sessions.single(), 90)
            withTimeout(5_000) { vm.feedback.first { it.errorMessage != null } }
            assertEquals(original, repository.loadSnapshotForMigration())
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun anUnsubmittedQuestionSurvivesSwitchesButIsClearedAfterStartingASession() = runComposeUiTest {
        val earlier = SocraticSession(id = "earlier", promptTitle = "如何检查推理？")
        var sessions by mutableStateOf(listOf(earlier))
        setContent {
            Studio(sessions, onStart = { domain, title, _, _ ->
                sessions = listOf(SocraticSession(id = "new", domain = domain, promptTitle = title), earlier)
            })
        }
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("新建练习").performClick()
        val question = "怎样判断第一步是否成立？"
        onNodeWithTag("challenge_prompt_input").performTextReplacement(question)
        onNodeWithTag("session_menu").performClick()
        onNodeWithTag("session_earlier").performClick()
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("新建练习").performClick()
        onNodeWithTag("challenge_prompt_input").assertTextContains(question)
        onNodeWithTag("start_socratic_session_button").performScrollTo().performClick()
        onNodeWithText(question).assertExists()
        sessions = listOf(sessions.first().copy(state = SocraticState.COMPLETED.name), earlier)
        onNodeWithText(question).assertDoesNotExist()
        onNodeWithTag("session_menu").performClick()
        onNodeWithText("新建练习").performClick()
        onNodeWithTag("start_socratic_session_button").assertIsNotEnabled()
    }

    @Test
    fun baselineShowsRemainingCharactersAndRejectsRepeatedFillerAtTheLimit() = runComposeUiTest {
        val session = SocraticSession(id = "baseline", track = DifficultyTrack.BASELINE.name)
        setContent { Studio(listOf(session)) }
        val draft = onNodeWithTag("socratic_draft_input")
        val request = onNodeWithTag("request_hint_button")
        draft.performTextReplacement("不会")
        onNodeWithText("还差 6 字", substring = true).assertExists()
        request.assertIsNotEnabled()
        draft.performTextReplacement("不会".repeat(4))
        onNodeWithText("8 / 8 字").assertExists()
        onNodeWithText("请补充尝试过的一步", substring = true).assertExists()
        request.assertIsNotEnabled()
        draft.performTextReplacement("我先比较两个输入")
        request.assertIsEnabled()
    }

    @Test
    fun confirmingAnExitSavesFreshWritingAndSettlesTheTimeShownOnScreen() = runBlocking {
        repository.ensureUserProfileInitialized("游客").getOrThrow()
        repository.createSession(SocraticSession(promptTitle = "怎样找出反例？")).getOrThrow()
        val open = repository.observeSessions().first()
        val vm = viewModel.value
        vm.profileState.first { it is DataState.Success && it.data != null }
        runComposeUiTest {
            setContent { Studio(open, onSaveDraft = vm::saveSessionDraft, onAbandon = vm::abandonSocraticSession) }
            onNodeWithText("00:00").assertExists()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
            onNodeWithTag("focus_timer").performClick()
            onNodeWithText("01:01").assertExists()
            onNodeWithTag("socratic_draft_input").performTextReplacement("我先比较两条最短路径")
            onNodeWithText("反例推不出来").performScrollTo().performClick()
            onNodeWithTag("session_menu").performClick()
            onNodeWithTag("abandon_session_button").performClick()
            onNodeWithText("确认放弃").performClick()
        }
        withTimeout(5_000) { vm.feedback.first { it.bannerMessage != null || it.errorMessage != null } }
        val saved = LocalGuestQiFeiRepository(context).loadSnapshotForMigration()
        val done = saved.sessions.single()
        assertEquals("我先比较两条最短路径", done.draftText)
        assertEquals("反例推不出来", done.stuckPoint)
        assertEquals(SocraticState.COMPLETED, done.resolvedState())
        assertEquals(2, done.durationMinutes)
        assertEquals(2, saved.profile?.totalThinkMinutes)
        assertEquals(-3, saved.ledger.single().delta)
        assertTrue(saved.cards.isEmpty())
    }
}
