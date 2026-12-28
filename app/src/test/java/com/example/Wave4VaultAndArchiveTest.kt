package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.example.domain.*
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.screens.MultimodalVaultScreen
import com.example.ui.screens.TodayDashboardScreen
import com.example.ui.theme.QiFeiTheme
import com.google.firebase.Timestamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.Date
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class Wave4VaultAndArchiveTest {
    private val card = CrystallizationCard(
        id = "fruit", userId = "private-id", domain = "数学", title = "反例",
        originalStuckPoint = "归纳法", ahaMoment = "边界", finalArticulation = "Proof", tomorrowTeaser = "如何推广？",
        unripeFruit = true, nextReforgeEpochMs = 10
    )
    private val other = CrystallizationCard(id = "other", domain = "历史", title = "丝绸之路")
    private val cards = listOf(card, other)

    @Test
    fun onlyStandaloneWebLinksChangeSource() {
        assertNull(SharedContentParser.parse(null))
        assertNull(SharedContentParser.parse(" \n "))
        assertEquals(MultimodalSourceType.WEB_URL to "HTTPS://example.org/a?q=1",
            SharedContentParser.parse(" HTTPS://example.org/a?q=1\n"))
        for (text in listOf("https://", "https://a.org 说明", "file:///a", "网址 https://b.cn", "文字")) {
            assertEquals(MultimodalSourceType.TEXT_CLIPBOARD to text, SharedContentParser.parse(text))
        }
    }

    @Test
    fun searchIntersectsDomainAndMaturityAndKeepsOrder() {
        assertEquals(cards, CrystalArchiveEngine.filterCards(cards))
        for (term in listOf("归纳", "反例", "边界", " pROof ", "推广", "数学")) {
            assertEquals(listOf(card), CrystalArchiveEngine.filterCards(cards, term, "数学", true))
        }
        assertTrue(CrystalArchiveEngine.filterCards(cards, "推广", "历史").isEmpty())
        assertTrue(CrystalArchiveEngine.filterCards(cards, onlyUnripe = true, domain = "历史").isEmpty())
    }

    @Test
    fun deadlineAndExportAvoidUserIdentifiers() {
        assertEquals("已内化", CrystalArchiveEngine.reforgeStatusLabel(other, 0))
        assertEquals("距重炼 1 分钟", CrystalArchiveEngine.reforgeStatusLabel(card, 9))
        assertTrue(CrystalArchiveEngine.reforgeStatusLabel(card, 10).contains("已到期"))
        assertTrue(CrystalArchiveEngine.reforgeStatusLabel(card.copy(nextReforgeEpochMs = 86_400_000), 0).contains("1 天"))
        val single = CrystalArchiveEngine.exportCardMarkdown(card)
        listOf("## 反例", "归纳法", "边界", "Proof", "如何推广？", "未熟之果").forEach { assertTrue(it in single) }
        assertFalse("private-id" in single)
        val all = CrystalArchiveEngine.exportArchiveMarkdown(cards)
        assertTrue(single in all && "丝绸之路" in all)
    }

    @Test
    fun localDaysIncludeTodayAndThirteenDaysAgoEvenAcrossDst() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val day = java.util.Calendar.getInstance(zone).apply { clear(); set(2026, 2, 9, 0, 0) }
        val now = day.timeInMillis
        day.add(java.util.Calendar.DAY_OF_MONTH, -13)
        val first = day.timeInMillis
        val dated = listOf(first - 1, first, now - 1, now, now, now + 1).map {
            card.copy(createdAt = Timestamp(Date(it)))
        }
        assertEquals(listOf(1) + List(11) { 0 } + listOf(1, 2),
            CrystalArchiveEngine.buildRecentActivityCounts(dated + other, now, zone))
    }

    @Test
    fun shareAndClipboardOnlyPrefillUntilExplicitSubmission() = runComposeUiTest {
        var shared by mutableStateOf<String?>("https://example.org")
        var submissions = 0
        val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        setContent {
            QiFeiTheme {
                MultimodalVaultScreen(emptyList(), false, "", { type, text, _, audio ->
                    assertEquals(MultimodalSourceType.TEXT_CLIPBOARD, type)
                    assertEquals("手写笔记", text)
                    assertNull(audio)
                    submissions++
                }, {}, {}, sharedText = shared, onShareConsumed = { shared = null })
            }
        }
        onNodeWithTag("multimodal_raw_input").assertTextContains("https://example.org")
        onNodeWithText("网页链接").assertIsSelected()
        assertNull(shared)
        clipboard.setPrimaryClip(ClipData.newPlainText("笔记", "手写笔记"))
        onNodeWithTag("vault_clipboard").performScrollTo().performClick()
        onNodeWithText("文字").assertIsSelected()
        onNodeWithTag("vault_pick_image").assertIsEnabled()
        assertEquals(0, submissions)
        onNodeWithTag("multimodal_ingest_button").performScrollTo().performClick()
        assertEquals(1, submissions)
    }

    @Test
    fun filteringDoesNotRestrictWholeArchiveExport() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var opened = ""
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, cards, null, true, {}, { opened = it.id }, { _, _ -> }, {})
            }
        }
        fun find(tag: String): SemanticsNodeInteraction {
            onNodeWithTag("archive_list").performScrollToNode(hasTestTag(tag))
            return onNodeWithTag(tag).performScrollTo()
        }
        find("archive_activity").assertExists()
        find("archive_search").performTextReplacement("proof")
        onNode(hasText("数学") and isNotSelected()).performClick()
        find("archive_unripe").performClick().assertIsSelected()
        find("archive_export").performClick()
        onNodeWithTag("copy_markdown_all").performClick()
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        waitUntil(timeoutMillis = 5000) { clipboard.primaryClip?.getItemAt(0)?.text?.contains("丝绸之路") == true }
        onNodeWithText("关闭").performClick()
        find("reforge_card_fruit").performClick()
        assertEquals("fruit", opened)
        find("note_fruit").performClick()
        onNodeWithTag("share_markdown_fruit").performClick()
        waitUntil(timeoutMillis = 5000) { shadowOf(app).peekNextStartedActivity() != null }
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(CrystalArchiveEngine.exportCardMarkdown(card), send.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun radarChoosesOldestDueReviewAndIgnoresSettledAndFutureItems() = runComposeUiTest {
        val reviews = listOf(DelayedReviewItem(id = "passed", status = "PASSED"),
            DelayedReviewItem(id = "later", unlockEpochMs = Long.MAX_VALUE),
            DelayedReviewItem(id = "due", status = "WAITING", unlockEpochMs = 10))
        var action = ""
        setContent {
            QiFeiTheme {
                TodayDashboardScreen(null, emptyList(), emptyList(), cards, reviews, emptyList(),
                    emptySet(), System.currentTimeMillis(), true, {}, {}, {}, {}, {}, {},
                    onLaunchReforge = { action = it.id }, onOpenReview = { action = it.id }, onExercise = {})
            }
        }
        onNodeWithText("30 秒抽查 · 1 道").assertExists()
        onNodeWithText("去抽查").performClick()
        assertEquals("due", action)
        onNodeWithTag("radar_reforge").performClick()
        assertEquals("fruit", action)
    }

    @Test
    fun incompleteOrAnswerShapedModelOutputCannotBecomeAClue() {
        val service = com.example.data.SocraticAiService()
        val json = org.json.JSONObject().put("title", "运动").put("questionPrompt", "速度如何变化？")
            .put("clueL1", "观察什么？").put("clueL2", "想象一辆车").put("clueL3", "先记录 ___ 再比较")
        assertEquals("运动", service.parseClue(json).title)
        for ((field, text) in listOf("questionPrompt" to "答案是 42？", "clueL3" to "完整推理",
            "title" to "摘要：全文", "anchorRef" to "答案为 3", "clueL1" to "")) {
            assertThrows(IllegalArgumentException::class.java) {
                service.parseClue(org.json.JSONObject(json.toString()).put(field, text))
            }
        }
    }

    @Test
    fun coldAndWarmSharesClearTheLaunchIntentAndPreservePendingText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun share(text: String) = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, share("冷启动")).create()
        assertNull(activity.get().intent.getStringExtra(Intent.EXTRA_TEXT))
        val cold = android.os.Bundle()
        activity.saveInstanceState(cold)
        assertEquals("冷启动", cold.getString("pendingShare"))
        activity.newIntent(share("https://example.org"))
        val warm = android.os.Bundle()
        activity.saveInstanceState(warm)
        assertEquals("https://example.org", warm.getString("pendingShare"))
        assertNull(activity.get().intent.action)
        activity.destroy()
    }

    @Test
    fun consumedShareCannotOverwriteEditsAfterReturningToVault() = runComposeUiTest {
        var shared by mutableStateOf<String?>("浏览器分享")
        var visible by mutableStateOf(true)
        var consumed = 0
        setContent {
            val tabs = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            if (visible) tabs.SaveableStateProvider("vault") {
                QiFeiTheme {
                    MultimodalVaultScreen(emptyList(), false, "", { _, _, _, _ -> }, {}, {},
                        sharedText = shared, onShareConsumed = { consumed++; shared = null })
                }
            }
        }
        onNodeWithTag("multimodal_raw_input").assertTextContains("浏览器分享").performTextReplacement("自己的草稿")
        visible = false
        waitForIdle()
        visible = true
        onNodeWithTag("multimodal_raw_input").assertTextContains("自己的草稿")
        assertEquals(1, consumed)
        shared = "https://example.org/next"
        onNodeWithTag("multimodal_raw_input").assertTextContains("https://example.org/next")
        assertEquals(2, consumed)
    }

    @Test
    fun longArchiveSharesReadableMarkdownWithoutExposingPrivateFiles() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val many = List(30) { card.copy(id = "card$it", finalArticulation = "思考".repeat(1900)) }
        setContent {
            QiFeiTheme { CrystalArchiveScreen(null, many, null, true, {}, {}, { _, _ -> }, {}) }
        }
        onNodeWithTag("archive_export").performClick()
        onNodeWithTag("share_markdown_all").performClick()
        waitUntil(timeoutMillis = 5000) { shadowOf(app).peekNextStartedActivity() != null }
        val chooser = shadowOf(app).nextStartedActivity
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("text/markdown", send.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
        val file = java.io.File(app.cacheDir, "markdown").listFiles().orEmpty().single()
        assertEquals(androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.markdown", file), uri)
        assertEquals(CrystalArchiveEngine.exportArchiveMarkdown(many), file.readText())
        assertThrows(IllegalArgumentException::class.java) {
            androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.markdown",
                java.io.File(app.filesDir, "qifei_private_sandbox/damp_snap.enc"))
        }
    }
}
