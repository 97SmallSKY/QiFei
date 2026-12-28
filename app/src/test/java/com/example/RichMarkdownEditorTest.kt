package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.domain.*
import com.example.ui.components.*
import com.example.ui.components.MarkdownBlock.*
import com.example.ui.screens.*
import com.example.ui.theme.QiFeiTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class RichMarkdownEditorTest {
    @Test fun emptyFormattingCannotUnlockHints() {
        val noise = "# ## ###\n> \n- [ ] \n- [x] \n** * ~~ ` ==\n---\n```kt\n```\n![图片](qifei-media://image/abc.jpg)"
        val progress = SocraticStateEngine.effortDraftProgress(noise, "", DifficultyTrack.BASELINE)
        assertEquals(0, progress.currentChars)
        assertFalse(progress.ready)
        assertTrue(SocraticStateEngine.effortDraftProgress(noise, "**不知道**", DifficultyTrack.BASELINE).isPerfunctory)
    }

    @Test fun onlyPrivateMediaNamesAreAccepted() {
        val raw = "![视频|00:15](qifei-media://video/v-1.mp4)"
        assertEquals(NoteMediaItem(NoteMediaKind.VIDEO, "v-1.mp4", "00:15", raw), NoteMediaToken.parse(raw))
        for (bad in listOf("..", ".", "a..b", "../file", "a/b", "/root", "%2e%2e", "a\\file", "file?x")) {
            assertNull(NoteMediaToken.parse("![图片](qifei-media://image/$bad)"))
        }
        assertNull(NoteMediaToken.parse("![图片](https://example.org/a.jpg)"))
        assertEquals(4, countMeaningfulThoughtChars("# **尝试**\n$raw\n- [x] [反例](https://example.org)"))
    }

    @Test fun preservesBlocksAndOriginalMarkdown() {
        val input = "先看目录\n- [ ] 读第一章"
        val blocks = parseMarkdownBlocks(input)
        assertEquals("先看目录", (blocks.first() as Paragraph).text)
        assertFalse((blocks.last() as Todo).checked)
        assertEquals(input, serializeMarkdownBlocks(blocks))
        assertEquals("", (parseMarkdownBlocks("").single() as Paragraph).text)
        val mixed = "# 主\n## 副\n### 小\n- [x] 好\n* 星\n- 点\n3. 数\n> 引\n---\n```kt\n# literal\n\n```\n" +
            "![图片](qifei-media://image/a.jpg)\n![视频|00:15](qifei-media://video/b.mp4)\n![语音](qifei-media://audio/c.m4a)\n"
        val parsed = parseMarkdownBlocks(mixed)
        assertEquals(listOf(1, 2, 3), parsed.filterIsInstance<Heading>().map { it.level })
        assertTrue((parsed[3] as Todo).checked)
        assertEquals(2, parsed.filterIsInstance<Bullet>().size)
        assertEquals(3, (parsed[6] as Numbered).number)
        assertEquals("引", (parsed[7] as Quote).text)
        assertTrue(parsed[8] is Divider)
        assertEquals("# literal\n", (parsed[9] as CodeBlock).code)
        assertEquals(NoteMediaKind.entries, parsed.filterIsInstance<Media>().map { it.kind })
        for (text in listOf(mixed, "先看目录", "  - [X] 完成\n001. item\n", "```\n```", "```js\n未完")) {
            assertEquals(text, serializeMarkdownBlocks(parseMarkdownBlocks(text)))
        }
    }

    @Test fun shortcutsRemoveTheirPrefix() {
        for ((prefix, type) in mapOf("# " to Heading::class, "## " to Heading::class, "- " to Bullet::class,
            "* " to Bullet::class, "1. " to Numbered::class, "> " to Quote::class, "- [ ] " to Todo::class,
            "[] " to Todo::class, "[ ] " to Todo::class, "[x] " to Todo::class)) {
            val block = parseMarkdownBlocks(prefix + "测试").single()
            assertEquals(prefix, type, block::class)
            assertEquals("测试", block.text)
        }
    }

    @Test fun inlineReadingHidesDelimitersWhileEditingKeepsOffsets() {
        val source = "**粗体** *斜体* ~~删除~~ `代码` ==重点== [详情](https://example.org)"
        val clean = buildInlineMarkdownAnnotatedString(source)
        assertEquals("粗体 斜体 删除 代码 重点 详情", clean.text)
        val spans = clean.spanStyles.map { it.item }
        assertEquals(FontWeight.Bold, spans[0].fontWeight)
        assertEquals(FontStyle.Italic, spans[1].fontStyle)
        assertEquals(TextDecoration.LineThrough, spans[2].textDecoration)
        assertEquals(FontFamily.Monospace, spans[3].fontFamily)
        assertNotEquals(Color.Unspecified, spans[4].background)
        assertEquals(TextDecoration.Underline, spans[5].textDecoration)
        val editing = InlineMarkdownVisualTransformation().filter(AnnotatedString(source))
        assertSame(OffsetMapping.Identity, editing.offsetMapping)
        assertEquals(source, editing.text.text)
    }

    @Test fun emptyTasksCannotBeStackedToCountAsThought() {
        for (empty in listOf("- [ ] ".repeat(12), "- [x] ".repeat(12), "---\n".repeat(8), "## ".repeat(8))) {
            assertEquals(empty, 0, countMeaningfulThoughtChars(empty))
        }
        assertEquals("先算 3 > 2，再看 C# 的写法", stripMediaAndMarkdownForPlainText("> 先算 3 > 2，再看 C# 的写法"))
    }
}

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class RichMarkdownUiTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun localAttachmentsArePrivateAndSizeBounded() = runBlocking {
        val store = NoteMediaStore(app)
        val voice = store.saveVoiceBytes(byteArrayOf(1, 2, 3), 12000)!!
        assertEquals("![语音|00:12](qifei-media://audio/${voice.fileName})", voice.markdown)
        val file = store.resolveFile("qifei-media://audio/${voice.fileName}")!!
        assertEquals(File(app.filesDir, "qifei_note_media"), file.parentFile)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        // Robolectric 为每个测试创建新目录，FileProvider 却按进程缓存路径。直接验证打包后的映射。
        app.resources.getXml(R.xml.markdown_paths).use { paths ->
            var found = false
            while (paths.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (paths.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && paths.name == "files-path" &&
                    paths.getAttributeValue(null, "name") == "note_media") {
                    assertEquals("qifei_note_media/", paths.getAttributeValue(null, "path"))
                    found = true
                }
            }
            assertTrue(found)
        }
        assertNull(store.resolveFile("qifei-media://audio/../file"))
        val source = File(app.cacheDir, "photo.jpg")
        source.createNewFile()
        val uri = android.net.Uri.fromFile(source)
        assertNull(store.importImage(uri))
        java.io.RandomAccessFile(source, "rw").use { it.setLength(15L * 1024 * 1024 + 1) }
        assertNull(store.importImage(uri))
        java.io.RandomAccessFile(source, "rw").use { it.setLength(50L * 1024 * 1024 + 1) }
        assertNull(store.importVideo(uri))
        assertEquals(listOf(file), file.parentFile!!.listFiles()!!.toList())
        source.writeBytes(byteArrayOf(1, 2, 3))
        val photo = store.importImage(uri)!!
        assertTrue(photo.fileName.endsWith(".jpg"))
        assertTrue(File(file.parentFile, photo.fileName).readBytes().contentEquals(source.readBytes()))
    }

    @Test fun memoPasteAndReturnKeepSingleInlineTasks() = runComposeUiTest {
        setContent { QiFeiTheme { MemoEditorDialog(JournalAndGoalStore(app), null) {} } }
        val input = onNodeWithTag("memo_content")
        input.performTextInput("- [ ] 读书\n- 目录\n> 引用")
        onAllNodes(isToggleable()).assertCountEquals(1)
        onNodeWithText("- [ ]", substring = true).assertDoesNotExist()
        onNodeWithText("•").assertExists()
        onNodeWithText("引用").assertExists()
        input.performTextInput("\n")
        onNodeWithTag("memo_tool_todo").performClick()
        input.performTextInput("下一步")
        input.performTextInput("\n")
        onAllNodes(isToggleable()).assertCountEquals(3)
        input.performTextInput("\n")
        onAllNodes(isToggleable()).assertCountEquals(2)
    }

    @Test fun draftAndRetellingShareFormattingAndFullScreen() = runComposeUiTest {
        val session = mutableStateOf(SocraticSession(id = "rich"))
        setContent {
            QiFeiTheme {
                SocraticStudioScreen(null, listOf(session.value), emptyList(), emptyList(), false, "", null,
                    {}, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, { _, _, _, _, _ -> }, {}, {},
                    { _, _, _ -> }, { _, _, _ -> })
            }
        }
        for (tag in listOf("socratic_draft_input", "feynman_input")) {
            if (tag == "feynman_input") session.value = session.value.copy(state = SocraticState.FEYNMAN_POLISH.name)
            val input = onNodeWithTag(tag)
            input.performTextReplacement("推".repeat(4001))
            input.assertTextContains("推".repeat(4000))
            input.performTextReplacement("先观察")
            onNodeWithContentDescription("排版").performScrollTo().performClick()
            onNodeWithText("H1").performScrollTo().performClick()
            input.assertTextContains("先观察")
            onNodeWithContentDescription("全屏专注写作").performScrollTo().performClick()
            input.performTextReplacement("再验证")
            onNodeWithContentDescription("退出全屏").performClick()
            input.assertTextContains("再验证")
        }
    }

    @Test fun readingShowsContentAndMissingMediaWithoutMarkup() = runComposeUiTest {
        val card = CrystallizationCard(id = "read", finalArticulation =
            "# 小结\n> **结论**\n![图片](qifei-media://image/missing.jpg)")
        setContent { QiFeiTheme { CrystalNoteDetailDialog(card, { _, _ -> }, {}) {} } }
        onNodeWithText("小结").assertExists()
        onNodeWithText("结论").assertExists()
        onNodeWithText("本机图片未找到", substring = true).assertExists()
        onNodeWithText("qifei-media", substring = true).assertDoesNotExist()
    }

    @Test fun typedShortcutsAndSelectionSaveCanonicalMarkdown() = runComposeUiTest {
        val source = mutableStateOf("")
        setContent { QiFeiTheme { RichMarkdownBlockEditor(source.value, { source.value = it }, "write") } }
        val input = onNodeWithTag("write")
        input.performTextInput("- ")
        onNodeWithText("•").assertExists()
        input.performTextInput("[ ] ")
        input.performTextInput("第一章")
        onNode(isToggleable()).performClick()
        assertEquals("- [x] 第一章", source.value)
        input.performTextInput("\n")
        input.performTextInput("\n")
        input.performTextInput("小结")
        input.performTextInputSelection(androidx.compose.ui.text.TextRange(0, 2))
        onNodeWithContentDescription("排版").performClick()
        onNodeWithText("B 加粗").performScrollTo().performClick()
        assertEquals("- [x] 第一章\n**小结**", source.value)
        input.performTextInputSelection(androidx.compose.ui.text.TextRange(6))
        input.performTextInput("\n")
        input.performTextInput("---")
        input.performTextInput("\n")
        input.performTextInput("```kt")
        input.performTextInput("\n")
        input.performTextInput("val n = 1")
        assertEquals("- [x] 第一章\n**小结**\n---\n```kt\nval n = 1\n```", source.value)
    }

    @Test fun totalLimitIncludesOtherBlocksAndFormatting() = runComposeUiTest {
        val source = mutableStateOf("第一段\n> 引用")
        setContent { QiFeiTheme { RichMarkdownBlockEditor(source.value, { source.value = it }, "write", maxLength = 12) } }
        onNodeWithTag("write").performTextReplacement("一二三四五六七八九")
        assertEquals("第一段\n> 一二三四五六", source.value)
    }

    @Test fun backspaceInAnEmptyListAndContinuingNumbers() = runComposeUiTest {
        val source = mutableStateOf("")
        setContent { QiFeiTheme { RichMarkdownBlockEditor(source.value, { source.value = it }, "write") } }
        val input = onNodeWithTag("write")
        input.performTextInput("3. ")
        input.performTextInput("猜想")
        input.performTextInput("\n")
        assertEquals("3. 猜想\n4. ", source.value)
        input.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Backspace) }
        assertEquals("3. 猜想\n", source.value)
        input.performTextInput("> ")
        input.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Backspace) }
        assertEquals("3. 猜想\n", source.value)
        input.performTextInput("第二行")
        input.performTextInputSelection(androidx.compose.ui.text.TextRange(1))
        input.performTextInput("\n")
        input.performTextInput("行之")
        assertEquals("3. 猜想\n第\n行之二行", source.value)
    }

    @Test fun keyboardDeletionExitsAnEmptyTodoWithoutDeletingPreviousText() = runComposeUiTest {
        val source = mutableStateOf("第一段\n- [ ] ")
        lateinit var view: android.view.View
        setContent {
            view = androidx.compose.ui.platform.LocalView.current
            QiFeiTheme { RichMarkdownBlockEditor(source.value, { source.value = it }, "write") }
        }
        onNodeWithTag("write").performClick()
        runOnIdle {
            val input = view.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            input.deleteSurroundingText(1, 0)
        }
        waitForIdle()
        assertEquals("第一段\n", source.value)
    }

    @Test fun memoPreviewSkipsTaskExamplesInsideCodeAndKeepsSourceLineNumbers() = runComposeUiTest {
        val store = JournalAndGoalStore(app)
        val content = "```md\n- [ ] 示例\n```\n![图片](qifei-media://image/photo.jpg)\n- [ ] **读书**"
        runBlocking { store.saveMemo(QuickMemo("sample", content, MemoMood.CALM,
            createdAtMs = 1, updatedAtMs = 1, title = "计划")) }
        setContent { QiFeiTheme { MemoList(store, {}, {}) } }
        onNodeWithTag("memo_task_sample_1").assertDoesNotExist()
        onNodeWithText("读书").assertExists()
        onNodeWithText("1 图片").assertExists()
        onNodeWithTag("memo_task_sample_4").performClick()
        waitUntil(timeoutMillis = 5000) { store.records.value.quickMemos.single().content.endsWith("- [x] **读书**") }
    }
}
